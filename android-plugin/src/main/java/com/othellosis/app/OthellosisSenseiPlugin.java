package com.othellosis.app;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Debug;
import android.content.pm.PackageInfo;
import android.os.PowerManager;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Capacitor Native Plugin (Java murni) untuk menghubungkan OTHELLOSIS ke engine
 * Othello Sensei asli (libui.so melalui libothellosis_jni.so).
 */
@CapacitorPlugin(name = "OthellosisSensei")
public class OthellosisSenseiPlugin extends Plugin {
    private static boolean nativeLoaded = false;
    private static String nativeLoadError = "";

    static {
        try {
            System.loadLibrary("ui");
            System.loadLibrary("othellosis_jni");
            nativeLoaded = true;
        } catch (UnsatisfiedLinkError e) {
            nativeLoaded = false;
            nativeLoadError = e.getMessage() != null ? e.getMessage() : "UnsatisfiedLinkError";
        }
    }

    private final ExecutorService engineExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "OthellosisSenseiEngine"));
    private GameDatabaseHelper gameDb;
    private volatile int lastThreadId = 0;
    private volatile String currentEvalsFile = "";
    private volatile String currentBookFile = "";
    private volatile String currentThorFile = "";
    private volatile String currentSavedDir = "";
    private volatile String currentXotDir = "";
    private volatile String lastAssetSummary = "";

    // --- 29 deklarasi JNI (cocok 1-1 dengan native/othellosis_jni.cpp) ---
    private native String nativeGetConstants();
    private native boolean nativeInit(String evalsPath, String bookPath, String thorPath, String savedGamesPath, String xotPath);
    private native void nativeDelete();
    private native boolean nativeIsInitialized();
    private native String nativeGetLastError();
    private native boolean nativeSetEvaluateParams(
        int lower,
        int upper,
        String maxPositions,
        double maxTimeFirstEval,
        double maxTimeNextEvals,
        double maxTimeAnalysis,
        double maxTimePlay,
        double errorPlay,
        double maxErrorMovePlay,
        int nThreads,
        double delta,
        boolean approx,
        boolean useBook,
        boolean reevaluateDuringAnalysis,
        int thorMaxGames,
        int thorStartYear,
        int thorEndYear,
        int senseiAction,
        boolean evaluateOnlyStartingPosition
    );
    private native boolean nativeNewGame();
    private native boolean nativePlayMove(int square, boolean automatic);
    private native boolean nativePasteSequence(String sequence);
    private native boolean nativePasteBoard(String board);
    private native String nativeGetSequence();
    private native boolean nativeUndo();
    private native boolean nativeRedo();
    private native boolean nativeSetCurrentMove(int moveIndex);
    private native boolean nativeToLastImportantNode();
    private native boolean nativeEvaluate();
    private native boolean nativeAnalyze();
    private native boolean nativeResetAnalyzedGame();
    private native void nativeStop();
    private native String nativeGetCurrentAnnotationsJson(int threadId);
    private native String nativeGetStartAnnotationsJson(int threadId);
    private native String nativeGetChildrenEvaluationsJson(int threadId);
    private native boolean nativeSetSquare(int square, int color);
    private native boolean nativeInvertTurn();
    private native String nativeGetGameToSaveJson();
    private native boolean nativeOpenGame(String path);
    private native boolean nativeSetCountingTime(boolean value);
    private native boolean nativeSetFileSources(String[] folders);
    private native boolean nativeReloadSourceUi(String file);

    @Override
    public void load() {
        super.load();
        gameDb = new GameDatabaseHelper(getContext());
    }

    @Override
    protected void handleOnPause() {
        super.handleOnPause();
        if (nativeLoaded && nativeIsInitialized()) {
            engineExecutor.execute(this::nativeStop);
        }
    }

    @Override
    protected void handleOnDestroy() {
        if (nativeLoaded) {
            try {
                engineExecutor.execute(this::nativeDelete);
                engineExecutor.shutdown();
                engineExecutor.awaitTermination(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                engineExecutor.shutdownNow();
            }
        }
        if (gameDb != null) {
            gameDb.close();
        }
        super.handleOnDestroy();
    }

    // --- 4 callback dipanggil balik dari C++ JNI ---
    @SuppressWarnings("unused")
    public void onNativeSetBoard(String playerHex, String opponentHex, boolean blackTurn, int lastMove, boolean handleGameOver) {
        JSObject payload = new JSObject();
        payload.put("playerHex", playerHex);
        payload.put("opponentHex", opponentHex);
        payload.put("blackTurn", blackTurn);
        payload.put("lastMove", lastMove);
        payload.put("handleGameOver", handleGameOver);
        notifyListeners("onSetBoard", payload);
    }

    @SuppressWarnings("unused")
    public void onNativeUpdateAnnotations(int threadId, boolean finished, int move) {
        lastThreadId = threadId;
        JSObject payload = new JSObject();
        payload.put("threadId", threadId);
        payload.put("finished", finished);
        payload.put("move", move);
        notifyListeners("onUpdateAnnotations", payload);
    }

    @SuppressWarnings("unused")
    public void onNativeUpdateTimers(double t1, double t2) {
        JSObject payload = new JSObject();
        payload.put("t1", t1);
        payload.put("t2", t2);
        notifyListeners("onUpdateTimers", payload);
    }

    @SuppressWarnings("unused")
    public void onNativeSendMessage(String message) {
        JSObject payload = new JSObject();
        payload.put("message", message);
        notifyListeners("onEngineMessage", payload);
    }

    // --- Salin aset offline APK assets/sensei/ ke internal storage (otomatis segar saat APK baru dipasang) ---
    private long readLongFile(File file) {
        if (file == null || !file.exists() || file.length() == 0L) return -1L;
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] buf = new byte[64];
            int n = in.read(buf);
            if (n <= 0) return -1L;
            return Long.parseLong(new String(buf, 0, n, StandardCharsets.UTF_8).trim());
        } catch (Exception ignored) {
            return -1L;
        } finally {
            if (in != null) {
                try { in.close(); } catch (IOException ignored) {}
            }
        }
    }

    private void writeLongFile(File file, long value) {
        FileOutputStream out = null;
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            out = new FileOutputStream(file);
            out.write(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        } finally {
            if (out != null) {
                try { out.close(); } catch (IOException ignored) {}
            }
        }
    }

    private void syncBundledAssets(File baseDir) throws IOException {
        long apkTime = 0L;
        try {
            PackageInfo pi = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
            apkTime = pi.lastUpdateTime;
        } catch (Exception ignored) {
            apkTime = 0L;
        }
        File stampFile = new File(baseDir, ".apk_update_time");
        boolean forceOverwrite = (apkTime > 0L && readLongFile(stampFile) != apkTime);

        String[] bundled = getContext().getAssets().list("sensei");
        if (bundled != null && bundled.length > 0) {
            copyAssetTree("sensei", baseDir, forceOverwrite);
        }
        if (apkTime > 0L && forceOverwrite) {
            writeLongFile(stampFile, apkTime);
        }
    }

    private void copyAssetTree(String assetSubPath, File target, boolean forceOverwrite) throws IOException {
        String[] children = getContext().getAssets().list(assetSubPath);
        if (children == null || children.length == 0) {
            if (forceOverwrite || !target.exists() || target.length() == 0L) {
                File parent = target.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                InputStream in = getContext().getAssets().open(assetSubPath);
                OutputStream out = new FileOutputStream(target);
                try {
                    byte[] buf = new byte[8192];
                    int len;
                    while ((len = in.read(buf)) > 0) {
                        out.write(buf, 0, len);
                    }
                } finally {
                    in.close();
                    out.close();
                }
            }
            return;
        }
        if (!target.exists()) {
            target.mkdirs();
        }
        for (String name : children) {
            copyAssetTree(assetSubPath + "/" + name, new File(target, name), forceOverwrite);
        }
    }

    private String summarizeDir(File dir) {
        File[] items = dir.listFiles();
        if (items == null || items.length == 0) return "(kosong)";
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (File f : items) {
            if (f.getName().startsWith(".")) continue;
            if (shown >= 12) {
                sb.append(", ...");
                break;
            }
            if (shown > 0) sb.append(", ");
            if (f.isDirectory()) {
                File[] sub = f.listFiles();
                int cnt = sub != null ? sub.length : 0;
                sb.append(f.getName()).append("/(").append(cnt).append(" file)");
            } else {
                sb.append(f.getName()).append("(").append(f.length()).append("B)");
            }
            shown++;
        }
        return sb.length() == 0 ? "(kosong)" : sb.toString();
    }

    private String buildDiagInfo() {
        String evalInfo;
        if (currentEvalsFile.isEmpty()) {
            evalInfo = "(kosong)";
        } else {
            File ef = new File(currentEvalsFile);
            evalInfo = currentEvalsFile + " (ada=" + ef.exists() + ", ukuran=" + ef.length() + "B)";
        }
        return " | [DIAG] evals=" + evalInfo
            + " | book=" + (currentBookFile.isEmpty() ? "(kosong)" : currentBookFile)
            + " | thor=" + (currentThorFile.isEmpty() ? "(nonaktif)" : currentThorFile)
            + " | saved=" + currentSavedDir
            + " | xot=" + currentXotDir
            + " | isi=" + lastAssetSummary;
    }

    private File findFirstDataFile(File dir, String keyword, boolean isBook) {
        File[] items = dir.listFiles();
        if (items == null) return null;
        for (File f : items) {
            if (f.isDirectory()) {
                File nested = findFirstDataFile(f, keyword, isBook);
                if (nested != null) return nested;
            } else if (f.isFile() && f.length() > 1024L) {
                String lower = f.getName().toLowerCase();
                if (lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".json")) {
                    continue;
                }
                if (lower.contains(keyword) || (isBook && lower.endsWith(".bk"))) {
                    return f;
                }
            }
        }
        return null;
    }

    private boolean hasNonEmptyFile(File dir) {
        File[] items = dir.listFiles();
        if (items == null) return false;
        for (File f : items) {
            if (f.isFile() && f.length() > 0L) return true;
        }
        return false;
    }

    private boolean checkNative(PluginCall call) {
        if (!nativeLoaded) {
            call.reject("Library native libothellosis_jni.so gagal dimuat: " + nativeLoadError);
            return false;
        }
        return true;
    }

    private void runBool(PluginCall call, Callable<Boolean> action) {
        runBool(call, action, false);
    }

    private void runBool(PluginCall call, Callable<Boolean> action, boolean includeDiag) {
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> {
            try {
                boolean ok = Boolean.TRUE.equals(action.call());
                if (ok) {
                    call.resolve(new JSObject().put("ok", true));
                } else {
                    String err = nativeGetLastError();
                    String msg = (err != null && !err.isEmpty()) ? err : "Operasi engine mengembalikan false.";
                    if (includeDiag) msg += buildDiagInfo();
                    call.reject(msg);
                }
            } catch (Exception e) {
                String msg = "Error engine: " + e.getMessage();
                if (includeDiag) msg += buildDiagInfo();
                call.reject(msg);
            }
        });
    }

    // --- Plugin Methods ---
    @PluginMethod
    public void getEngineStatus(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("nativeLoaded", nativeLoaded);
        ret.put("nativeLoadError", nativeLoadError);
        ret.put("initialized", nativeLoaded && nativeIsInitialized());
        ret.put("lastError", nativeLoaded ? nativeGetLastError() : nativeLoadError);
        ret.put("lastThreadId", lastThreadId);
        ret.put("evalsFile", currentEvalsFile);
        ret.put("bookFile", currentBookFile);
        ret.put("thorFile", currentThorFile);
        ret.put("savedDir", currentSavedDir);
        ret.put("xotDir", currentXotDir);
        ret.put("assetSummary", lastAssetSummary);
        JSArray abis = new JSArray();
        for (String abi : Build.SUPPORTED_ABIS) {
            abis.put(abi);
        }
        ret.put("supportedAbis", abis);
        call.resolve(ret);
    }

    @PluginMethod
    public void init(PluginCall call) {
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> {
            long tStart = System.nanoTime();
            try {
                File baseDir = new File(getContext().getFilesDir(), "sensei");
                if (!baseDir.exists()) baseDir.mkdirs();

                syncBundledAssets(baseDir);

                File savedDir = new File(baseDir, "saved");
                File xotDir = new File(baseDir, "xot");
                File thorDir = new File(baseDir, "thor");
                if (!savedDir.exists()) savedDir.mkdirs();
                if (!xotDir.exists()) xotDir.mkdirs();
                if (!thorDir.exists()) thorDir.mkdirs();

                String evalsName = call.getString("evalsFileName", "");
                String bookName = call.getString("bookFileName", "");

                File evalsFile = (evalsName != null && !evalsName.isEmpty())
                    ? new File(baseDir, evalsName)
                    : findFirstDataFile(baseDir, "eval", false);
                File bookFile = (bookName != null && !bookName.isEmpty())
                    ? new File(baseDir, bookName)
                    : findFirstDataFile(baseDir, "book", true);

                String evalsPath = (evalsFile != null && evalsFile.exists()) ? evalsFile.getAbsolutePath() : "";
                File fallbackBookDir = new File(baseDir, "book");
                if (!fallbackBookDir.exists()) fallbackBookDir.mkdirs();
                File fallbackBookFile = new File(fallbackBookDir, "empty.bk");
                if (bookFile == null || !bookFile.exists()) {
                    if (!fallbackBookFile.exists()) {
                        try { fallbackBookFile.createNewFile(); } catch (IOException ignored) {}
                    }
                    bookFile = fallbackBookFile;
                }
                String bookPath = (bookFile != null && bookFile.exists()) ? bookFile.getAbsolutePath() : "";
                // WTHOR dinonaktifkan sementara untuk mengisolasi error Evaluate (code: 2)
                String thorPath = "";
                String savedPath = savedDir.getAbsolutePath().endsWith("/")
                    ? savedDir.getAbsolutePath()
                    : savedDir.getAbsolutePath() + "/";
                String xotPath = xotDir.getAbsolutePath().endsWith("/")
                    ? xotDir.getAbsolutePath()
                    : xotDir.getAbsolutePath() + "/";

                currentEvalsFile = evalsPath;
                currentBookFile = bookPath;
                currentThorFile = thorPath;
                currentSavedDir = savedPath;
                currentXotDir = xotPath;
                lastAssetSummary = summarizeDir(baseDir);

                if (evalsPath.isEmpty()) {
                    call.reject(
                        "File data evaluasi offline (evals) belum ditemukan di folder assets/sensei/ pada APK. "
                        + "Taruh file evals asli dari borassi/othello-sensei ke folder assets-offline/ di GitHub lalu jalankan ulang Actions."
                        + buildDiagInfo()
                    );
                    return;
                }

                boolean ok = nativeInit(evalsPath, bookPath, thorPath, savedPath, xotPath);
                if (!ok) {
                    call.reject("Gagal inisialisasi Othello Sensei: " + nativeGetLastError() + buildDiagInfo());
                    return;
                }

                int requestedThreads = call.getInt("nThreads", 2);
                int defaultThreads = Math.max(1, Math.min(4, requestedThreads));
                boolean hasRealBook = !bookPath.isEmpty() && !bookPath.endsWith("empty.bk");
                boolean useBookReq = Boolean.TRUE.equals(call.getBoolean("useBook", hasRealBook));
                boolean useBook = useBookReq && hasRealBook;

                nativeSetEvaluateParams(
                    -64, 64, "0",
                    3.0, 3.0, 3.0, 3.0,
                    0.0, 0.0,
                    defaultThreads, 6.0,
                    false, useBook, false,
                    0, 0, 3000,
                    2, // SENSEI_EVALUATES
                    false
                );

                double initMs = (System.nanoTime() - tStart) / 1_000_000.0;
                JSONObject constants = new JSONObject(nativeGetConstants());
                JSObject ret = new JSObject();
                ret.put("initialized", true);
                ret.put("initTimeMs", initMs);
                ret.put("evalsPath", evalsPath);
                ret.put("bookLoaded", !bookPath.isEmpty());
                ret.put("thorLoaded", !thorPath.isEmpty());
                ret.put("passMove", constants.getInt("passMove"));
                ret.put("startingPositionMove", constants.getInt("startingPositionMove"));
                ret.put("setupBoardMove", constants.getInt("setupBoardMove"));
                ret.put("noMove", constants.getInt("noMove"));
                call.resolve(ret);
            } catch (Exception e) {
                call.reject("Error saat init: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void setEvaluateParams(PluginCall call) {
        if (!checkNative(call)) return;
        int lower = call.getInt("lower", -64);
        int upper = call.getInt("upper", 64);
        String maxPositions = call.getString("maxPositions", "0");
        double maxTimeFirstEval = call.getDouble("maxTimeFirstEval", 3.0);
        double maxTimeNextEvals = call.getDouble("maxTimeNextEvals", 3.0);
        double maxTimeAnalysis = call.getDouble("maxTimeAnalysis", 3.0);
        double maxTimePlay = call.getDouble("maxTimePlay", 3.0);
        double errorPlay = call.getDouble("errorPlay", 0.0);
        double maxErrorMovePlay = call.getDouble("maxErrorMovePlay", 0.0);
        int nThreads = Math.max(1, Math.min(4, call.getInt("nThreads", 2)));
        double delta = call.getDouble("delta", 6.0);
        boolean approx = Boolean.TRUE.equals(call.getBoolean("approx", false));
        boolean useBook = Boolean.TRUE.equals(call.getBoolean("useBook", !currentBookFile.isEmpty()))
            && !currentBookFile.isEmpty();
        boolean reevaluate = Boolean.TRUE.equals(call.getBoolean("reevaluateDuringAnalysis", false));
        int thorMaxGames = call.getInt("thorMaxGames", 0);
        int thorStartYear = call.getInt("thorStartYear", 0);
        int thorEndYear = call.getInt("thorEndYear", 3000);
        int senseiAction = call.getInt("senseiAction", 2);
        boolean onlyStart = Boolean.TRUE.equals(call.getBoolean("evaluateOnlyStartingPosition", false));

        runBool(call, () -> nativeSetEvaluateParams(
            lower, upper, maxPositions != null ? maxPositions : "0",
            maxTimeFirstEval, maxTimeNextEvals, maxTimeAnalysis, maxTimePlay,
            errorPlay, maxErrorMovePlay, nThreads, delta,
            approx, useBook, reevaluate,
            thorMaxGames, thorStartYear, thorEndYear,
            senseiAction, onlyStart
        ));
    }

    @PluginMethod public void newGame(PluginCall call) { runBool(call, this::nativeNewGame); }
    @PluginMethod public void undo(PluginCall call) { runBool(call, this::nativeUndo); }
    @PluginMethod public void redo(PluginCall call) { runBool(call, this::nativeRedo); }
    @PluginMethod public void toLastImportantNode(PluginCall call) { runBool(call, this::nativeToLastImportantNode); }
    @PluginMethod public void evaluate(PluginCall call) { runBool(call, this::nativeEvaluate, true); }
    @PluginMethod public void analyze(PluginCall call) { runBool(call, this::nativeAnalyze, true); }
    @PluginMethod public void resetAnalyzedGame(PluginCall call) { runBool(call, this::nativeResetAnalyzedGame); }
    @PluginMethod public void invertTurn(PluginCall call) { runBool(call, this::nativeInvertTurn); }

    @PluginMethod
    public void stop(PluginCall call) {
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> {
            nativeStop();
            call.resolve(new JSObject().put("ok", true));
        });
    }

    @PluginMethod
    public void playMove(PluginCall call) {
        int square = call.getInt("square", -1);
        boolean automatic = Boolean.TRUE.equals(call.getBoolean("automatic", false));
        runBool(call, () -> nativePlayMove(square, automatic));
    }

    @PluginMethod
    public void setCurrentMove(PluginCall call) {
        int idx = call.getInt("moveIndex", 0);
        runBool(call, () -> nativeSetCurrentMove(idx));
    }

    @PluginMethod
    public void pasteSequence(PluginCall call) {
        String seq = call.getString("sequence", "");
        runBool(call, () -> nativePasteSequence(seq != null ? seq : ""));
    }

    @PluginMethod
    public void pasteBoard(PluginCall call) {
        String board = call.getString("board", "");
        runBool(call, () -> nativePasteBoard(board != null ? board : ""));
    }

    @PluginMethod
    public void getSequence(PluginCall call) {
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> call.resolve(new JSObject().put("sequence", nativeGetSequence())));
    }

    @PluginMethod
    public void setSquare(PluginCall call) {
        int square = call.getInt("square", -1);
        int color = call.getInt("color", 0);
        runBool(call, () -> nativeSetSquare(square, color));
    }

    @PluginMethod
    public void setCountingTime(PluginCall call) {
        boolean value = Boolean.TRUE.equals(call.getBoolean("value", true));
        runBool(call, () -> nativeSetCountingTime(value));
    }

    @PluginMethod
    public void setFileSources(PluginCall call) {
        if (!checkNative(call)) return;
        JSArray arr = call.getArray("folders");
        if (arr == null) {
            call.reject("Parameter folders wajib diisi.");
            return;
        }
        String[] folders = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            folders[i] = arr.optString(i, "");
        }
        runBool(call, () -> nativeSetFileSources(folders));
    }

    @PluginMethod
    public void reloadSourceUi(PluginCall call) {
        String file = call.getString("file", "");
        runBool(call, () -> nativeReloadSourceUi(file != null ? file : ""));
    }

    @PluginMethod
    public void getCurrentAnnotations(PluginCall call) {
        if (!checkNative(call)) return;
        int tid = call.getInt("threadId", lastThreadId);
        engineExecutor.execute(() -> call.resolve(new JSObject().put("json", nativeGetCurrentAnnotationsJson(tid))));
    }

    @PluginMethod
    public void getStartAnnotations(PluginCall call) {
        if (!checkNative(call)) return;
        int tid = call.getInt("threadId", lastThreadId);
        engineExecutor.execute(() -> call.resolve(new JSObject().put("json", nativeGetStartAnnotationsJson(tid))));
    }

    @PluginMethod
    public void getChildrenEvaluations(PluginCall call) {
        if (!checkNative(call)) return;
        int tid = call.getInt("threadId", lastThreadId);
        engineExecutor.execute(() -> call.resolve(new JSObject().put("json", nativeGetChildrenEvaluationsJson(tid))));
    }

    @PluginMethod
    public void getGameToSave(PluginCall call) {
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> {
            try {
                call.resolve(new JSObject(nativeGetGameToSaveJson()));
            } catch (Exception e) {
                call.reject("Gagal membaca hasil simpan game: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void openGame(PluginCall call) {
        String path = call.getString("path", "");
        runBool(call, () -> nativeOpenGame(path != null ? path : ""));
    }

    @PluginMethod
    public void shutdown(PluginCall call) {
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> {
            nativeDelete();
            call.resolve(new JSObject().put("ok", true));
        });
    }

    // --- SQLite Offline Game Storage ---
    @PluginMethod
    public void saveGameToDb(PluginCall call) {
        engineExecutor.execute(() -> {
            try {
                long id = gameDb.saveGame(call.getData());
                call.resolve(new JSObject().put("id", id));
            } catch (Exception e) {
                call.reject("Gagal menyimpan game ke SQLite: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void listGamesFromDb(PluginCall call) {
        int limit = call.getInt("limit", 100);
        engineExecutor.execute(() -> {
            try {
                JSONArray games = gameDb.listGames(limit);
                call.resolve(new JSObject().put("games", new JSArray(games.toString())));
            } catch (Exception e) {
                call.reject("Gagal membaca daftar game: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void loadGameFromDb(PluginCall call) {
        long id = call.getLong("id", -1L);
        engineExecutor.execute(() -> {
            try {
                JSONObject game = gameDb.getGame(id);
                if (game == null) call.reject("Game tidak ditemukan.");
                else call.resolve(new JSObject(game.toString()));
            } catch (Exception e) {
                call.reject("Gagal memuat game: " + e.getMessage());
            }
        });
    }

    @PluginMethod
    public void deleteGameFromDb(PluginCall call) {
        long id = call.getLong("id", -1L);
        engineExecutor.execute(() -> call.resolve(new JSObject().put("deleted", gameDb.deleteGame(id))));
    }

    // --- Telemetri Perangkat Nyata untuk Benchmark ---
    @PluginMethod
    public void getDeviceMetrics(PluginCall call) {
        Debug.MemoryInfo memInfo = new Debug.MemoryInfo();
        Debug.getMemoryInfo(memInfo);

        Intent batteryIntent = getContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int rawTemp = batteryIntent != null ? batteryIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) : -1;
        double tempC = rawTemp / 10.0;

        int thermalStatus = -1;
        PowerManager pm = (PowerManager) getContext().getSystemService(Context.POWER_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && pm != null) {
            thermalStatus = pm.getCurrentThermalStatus();
        }

        boolean hasNetwork = false;
        boolean networkCheckOk = false;
        try {
            ConnectivityManager cm = (ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && cm != null) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(cm.getActiveNetwork());
                hasNetwork = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                networkCheckOk = true;
            }
        } catch (SecurityException ignored) {
            hasNetwork = false;
            networkCheckOk = false;
        }

        JSObject ret = new JSObject();
        ret.put("totalPssMb", memInfo.getTotalPss() / 1024.0);
        ret.put("nativePssMb", memInfo.nativePss / 1024.0);
        ret.put("dalvikPssMb", memInfo.dalvikPss / 1024.0);
        ret.put("batteryTempC", tempC);
        ret.put("thermalStatus", thermalStatus);
        ret.put("cpuCoresReported", Runtime.getRuntime().availableProcessors());
        ret.put("hasInternetCapability", hasNetwork);
        ret.put("networkCheckAvailable", networkCheckOk);
        ret.put("androidSdk", Build.VERSION.SDK_INT);
        ret.put("deviceModel", Build.MANUFACTURER + " " + Build.MODEL);
        call.resolve(ret);
    }
}
