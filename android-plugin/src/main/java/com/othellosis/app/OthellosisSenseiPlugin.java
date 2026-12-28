package com.othellosis.app;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Debug;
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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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

    // --- Salin aset offline APK assets/sensei/ ke internal storage ---
    private void copyAssetTreeIfMissing(String assetSubPath, File target) throws IOException {
        String[] children = getContext().getAssets().list(assetSubPath);
        if (children == null || children.length == 0) {
            if (!target.exists() || target.length() == 0L) {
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
            copyAssetTreeIfMissing(assetSubPath + "/" + name, new File(target, name));
        }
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
        if (!checkNative(call)) return;
        engineExecutor.execute(() -> {
            try {
                boolean ok = Boolean.TRUE.equals(action.call());
                if (ok) {
                    call.resolve(new JSObject().put("ok", true));
                } else {
                    String err = nativeGetLastError();
                    call.reject(err != null && !err.isEmpty() ? err : "Operasi engine mengembalikan false.");
                }
            } catch (Exception e) {
                call.reject("Error engine: " + e.getMessage());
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

                String[] bundled = getContext().getAssets().list("sensei");
                if (bundled != null && bundled.length > 0) {
                    copyAssetTreeIfMissing("sensei", baseDir);
                }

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
                String bookPath = (bookFile != null && bookFile.exists()) ? bookFile.getAbsolutePath() : "";
                String thorPath = hasNonEmptyFile(thorDir) ? thorDir.getAbsolutePath() : "";

                if (evalsPath.isEmpty()) {
                    call.reject(
                        "File data evaluasi offline (evals) belum ditemukan di folder assets/sensei/ pada APK. "
                        + "Taruh file evals asli dari borassi/othello-sensei ke folder assets-offline/ di GitHub lalu jalankan ulang Actions."
                    );
                    return;
                }

                currentEvalsFile = evalsPath;
                currentBookFile = bookPath;

                boolean ok = nativeInit(evalsPath, bookPath, thorPath, savedDir.getAbsolutePath(), xotDir.getAbsolutePath());
                if (!ok) {
                    call.reject("Gagal inisialisasi Othello Sensei: " + nativeGetLastError());
                    return;
                }

                int requestedThreads = call.getInt("nThreads", 2);
                int defaultThreads = Math.max(1, Math.min(4, requestedThreads));
                boolean useBookReq = Boolean.TRUE.equals(call.getBoolean("useBook", !bookPath.isEmpty()));
                boolean useBook = useBookReq && !bookPath.isEmpty();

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
        boolean useBook = Boolean.TRUE.equals(call.getBoolean("useBook", !currentBookFile.isEmpty()));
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
    @PluginMethod public void evaluate(PluginCall call) { runBool(call, this::nativeEvaluate); }
    @PluginMethod public void analyze(PluginCall call) { runBool(call, this::nativeAnalyze); }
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
