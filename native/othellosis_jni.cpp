/*
 * OTHELLOSIS — Android JNI Bridge for Othello Sensei (libui.so)
 *
 * Seluruh simbol dan struktur data mengikuti file asli borassi/othello-sensei:
 *   - engine/main/ui.h
 *   - engine/main/bindings.h
 *   - engine/utils/types.h
 *
 * Prinsip keamanan & kejujuran:
 *   - Tidak ada logika catur, tidak ada evaluasi/engine tiruan.
 *   - Semua pemanggilan C++ dibungkus try/catch dan mutex agar tidak crash.
 *   - Callback dijalankan aman dari thread latar native melalui RAII JVM Attach.
 *   - Nilai BitPattern (uint64_t) dikirim sebagai string hex 16 karakter agar tidak
 *     kehilangan presisi di JavaScript (dan tanpa sintaks BigInt).
 *   - Catatan verifikasi:
 *       1) Sudut pandang tanda (+/-) Annotations.eval saat midgame wajib diuji
 *          terhadap posisi nyata pada build pertama.
 *       2) Pemetaan nomor kotak 0..63 terhadap A1..H8 (board.cpp mencetak 63->0)
 *          wajib diuji dengan tes posisi pembukaan f5 pada build pertama.
 */

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <iomanip>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "ui.h"
#include "bindings.h"
#include "../utils/types.h"

#define LOG_TAG "OthellosisJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* g_vm = nullptr;

std::mutex g_lifecycle_mutex;   // Serialisasi MainInit dan MainDelete
std::mutex g_api_mutex;         // Melindungi akses g_engine_ptr dan pemanggilan API Main
std::mutex g_callback_mutex;    // Melindungi g_plugin_ref & methodID

void* g_engine_ptr = nullptr;
std::string g_last_error;

std::atomic<bool> g_callbacks_enabled{false};
jobject g_plugin_ref = nullptr;
jmethodID g_mid_set_board = nullptr;
jmethodID g_mid_update_annotations = nullptr;
jmethodID g_mid_update_timers = nullptr;
jmethodID g_mid_send_message = nullptr;

void SetLastError(const std::string& msg) {
    g_last_error = msg;
    LOGE("%s", msg.c_str());
}

std::string JStringToStd(JNIEnv* env, jstring jstr) {
    if (!jstr) return std::string();
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return std::string();
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

std::string BitPatternToHex(BitPattern value) {
    std::ostringstream oss;
    oss << std::hex << std::nouppercase << std::setfill('0') << std::setw(16)
        << static_cast<uint64_t>(value);
    return oss.str();
}

std::string JsonEscape(const char* input) {
    if (!input) return std::string();
    std::string out;
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(input); *p; ++p) {
        switch (*p) {
            case '\\': out += "\\\\"; break;
            case '"':  out += "\\\""; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (*p < 0x20) {
                    char buf[7];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", *p);
                    out += buf;
                } else {
                    out += static_cast<char>(*p);
                }
        }
    }
    return out;
}

std::string JsonDouble(double v) {
    if (!std::isfinite(v)) return "null";
    std::ostringstream oss;
    oss << std::setprecision(10) << v;
    return oss.str();
}

const char* ProvenanceName(enum AnnotationsProvenance p) {
    switch (p) {
        case EVALUATE:        return "EVALUATE";
        case BOOK:            return "BOOK";
        case EVALUATE_MIXED:  return "EVALUATE_MIXED";
        case CHILD_EVALUATE:  return "CHILD_EVALUATE";
        case CHILD_BOOK:      return "CHILD_BOOK";
        case CHILD_MIXED:     return "CHILD_MIXED";
        case GAME_OVER:       return "GAME_OVER";
        default:              return "UNKNOWN";
    }
}

std::string AnnotationToJson(const struct Annotations* ann) {
    if (!ann) return "null";
    std::ostringstream oss;
    oss << "{";
    oss << "\"valid\":" << (ann->valid ? "true" : "false");
    oss << ",\"moves\":[";
    int n_moves = ann->num_moves;
    if (n_moves < 0) n_moves = 0;
    if (n_moves > 8) n_moves = 8;
    for (int i = 0; i < n_moves; ++i) {
        if (i > 0) oss << ",";
        oss << static_cast<int>(ann->moves[i]);
    }
    oss << "]";
    oss << ",\"num_moves\":" << n_moves;
    oss << ",\"black_turn\":" << (ann->black_turn ? "true" : "false");
    oss << ",\"depth\":" << ann->depth;
    oss << ",\"depth_no_pass\":" << ann->depth_no_pass;
    oss << ",\"eval\":" << JsonDouble(ann->eval);
    oss << ",\"leaf_eval\":" << JsonDouble(ann->leaf_eval);
    oss << ",\"eval_best_line\":" << JsonDouble(ann->eval_best_line);
    oss << ",\"median_eval\":" << ann->median_eval;
    oss << ",\"median_eval_best_line\":" << ann->median_eval_best_line;
    oss << ",\"provenance\":" << static_cast<int>(ann->provenance);
    oss << ",\"provenance_name\":\"" << ProvenanceName(ann->provenance) << "\"";
    oss << ",\"prob_lower_eval\":" << JsonDouble(ann->prob_lower_eval);
    oss << ",\"prob_upper_eval\":" << JsonDouble(ann->prob_upper_eval);
    oss << ",\"proof_number_lower\":" << JsonDouble(ann->proof_number_lower);
    oss << ",\"disproof_number_upper\":" << JsonDouble(ann->disproof_number_upper);
    oss << ",\"lower\":" << static_cast<int>(ann->lower);
    oss << ",\"upper\":" << static_cast<int>(ann->upper);
    oss << ",\"weak_lower\":" << static_cast<int>(ann->weak_lower);
    oss << ",\"weak_upper\":" << static_cast<int>(ann->weak_upper);
    oss << ",\"seconds\":" << JsonDouble(ann->seconds);
    // uint64_t dikirim sebagai string agar tidak melebihi batas integer aman JS (2^53 - 1)
    oss << ",\"descendants_evaluating_this\":\"" << static_cast<uint64_t>(ann->descendants_evaluating_this) << "\"";
    oss << ",\"descendants\":\"" << static_cast<uint64_t>(ann->descendants) << "\"";
    oss << ",\"descendants_book\":\"" << static_cast<uint64_t>(ann->descendants_book) << "\"";
    oss << ",\"missing\":" << JsonDouble(ann->missing);
    oss << ",\"num_thor_games\":" << ann->num_thor_games;
    oss << ",\"num_example_thor_games\":" << ann->num_example_thor_games;
    oss << ",\"thor_winning_percentage\":" << JsonDouble(ann->thor_winning_percentage);
    oss << ",\"during_analysis\":" << (ann->during_analysis ? "true" : "false");
    oss << ",\"modified\":" << (ann->modified ? "true" : "false");
    oss << "}";
    return oss.str();
}

// Helper RAII agar thread latar C++ (std::async) aman memanggil balik JVM/Kotlin
class JniEnvScope {
 public:
    JniEnvScope() : env_(nullptr), attached_(false) {
        if (!g_vm) return;
        jint status = g_vm->GetEnv(reinterpret_cast<void**>(&env_), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            if (g_vm->AttachCurrentThread(&env_, nullptr) == JNI_OK) {
                attached_ = true;
            } else {
                env_ = nullptr;
            }
        } else if (status != JNI_OK) {
            env_ = nullptr;
        }
    }
    ~JniEnvScope() {
        if (attached_ && g_vm) {
            g_vm->DetachCurrentThread();
        }
    }
    JNIEnv* get() const { return env_; }
 private:
    JNIEnv* env_;
    bool attached_;
};

void ClearJavaException(JNIEnv* env, const char* where) {
    if (env && env->ExceptionCheck()) {
        LOGE("Exception Java saat callback %s", where);
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

void AndroidSetBoard(struct BoardUpdate b) {
    std::lock_guard<std::mutex> lock(g_callback_mutex);
    if (!g_callbacks_enabled.load() || !g_plugin_ref || !g_mid_set_board) return;

    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env) return;

    std::string p_hex = BitPatternToHex(b.player);
    std::string o_hex = BitPatternToHex(b.opponent);
    jstring jp = env->NewStringUTF(p_hex.c_str());
    jstring jo = env->NewStringUTF(o_hex.c_str());
    if (jp && jo) {
        env->CallVoidMethod(
            g_plugin_ref,
            g_mid_set_board,
            jp,
            jo,
            static_cast<jboolean>(b.black_turn ? JNI_TRUE : JNI_FALSE),
            static_cast<jint>(b.last_move),
            static_cast<jboolean>(b.handle_game_over ? JNI_TRUE : JNI_FALSE)
        );
        ClearJavaException(env, "onNativeSetBoard");
    }
    if (jp) env->DeleteLocalRef(jp);
    if (jo) env->DeleteLocalRef(jo);
}

void AndroidUpdateAnnotations(unsigned int thread_id, bool finished, int move) {
    std::lock_guard<std::mutex> lock(g_callback_mutex);
    if (!g_callbacks_enabled.load() || !g_plugin_ref || !g_mid_update_annotations) return;

    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env) return;

    env->CallVoidMethod(
        g_plugin_ref,
        g_mid_update_annotations,
        static_cast<jint>(thread_id),
        static_cast<jboolean>(finished ? JNI_TRUE : JNI_FALSE),
        static_cast<jint>(move)
    );
    ClearJavaException(env, "onNativeUpdateAnnotations");
}

void AndroidUpdateTimers(double t1, double t2) {
    std::lock_guard<std::mutex> lock(g_callback_mutex);
    if (!g_callbacks_enabled.load() || !g_plugin_ref || !g_mid_update_timers) return;

    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env) return;

    env->CallVoidMethod(
        g_plugin_ref,
        g_mid_update_timers,
        static_cast<jdouble>(std::isfinite(t1) ? t1 : 0.0),
        static_cast<jdouble>(std::isfinite(t2) ? t2 : 0.0)
    );
    ClearJavaException(env, "onNativeUpdateTimers");
}

void AndroidSendMessage(const char* const msg) {
    if (!msg) return;
    LOGI("Sensei: %s", msg);
    std::lock_guard<std::mutex> lock(g_callback_mutex);
    if (!g_callbacks_enabled.load() || !g_plugin_ref || !g_mid_send_message) return;

    JniEnvScope scope;
    JNIEnv* env = scope.get();
    if (!env) return;

    jstring jmsg = env->NewStringUTF(msg);
    if (jmsg) {
        env->CallVoidMethod(g_plugin_ref, g_mid_send_message, jmsg);
        ClearJavaException(env, "onNativeSendMessage");
        env->DeleteLocalRef(jmsg);
    }
}

void ClearCallbackState(JNIEnv* env) {
    g_callbacks_enabled.store(false);
    std::lock_guard<std::mutex> lock(g_callback_mutex);
    if (g_plugin_ref && env) {
        env->DeleteGlobalRef(g_plugin_ref);
    }
    g_plugin_ref = nullptr;
    g_mid_set_board = nullptr;
    g_mid_update_annotations = nullptr;
    g_mid_update_timers = nullptr;
    g_mid_send_message = nullptr;
}

}  // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    g_vm = vm;
    LOGI("OthellosisJNI dimuat");
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetConstants(JNIEnv* env, jobject /*thiz*/) {
    std::ostringstream oss;
    oss << "{"
        << "\"passMove\":" << static_cast<int>(PassMove())
        << ",\"startingPositionMove\":" << static_cast<int>(kStartingPositionMove)
        << ",\"setupBoardMove\":" << static_cast<int>(SetupBoardMove())
        << ",\"noMove\":" << static_cast<int>(NoMove())
        << "}";
    return env->NewStringUTF(oss.str().c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeInit(
    JNIEnv* env,
    jobject thiz,
    jstring j_evals_path,
    jstring j_book_path,
    jstring j_thor_path,
    jstring j_saved_path,
    jstring j_xot_path) {
    std::lock_guard<std::mutex> lifecycle_lock(g_lifecycle_mutex);

    try {
        // Jika sudah aktif, hentikan & bersihkan instance lama terlebih dahulu
        void* old_ptr = nullptr;
        {
            std::lock_guard<std::mutex> api_lock(g_api_mutex);
            if (g_engine_ptr) {
                Stop(g_engine_ptr);
                old_ptr = g_engine_ptr;
                g_engine_ptr = nullptr;
            }
        }
        if (old_ptr) {
            g_callbacks_enabled.store(false);
            MainDelete(old_ptr);
            ClearCallbackState(env);
        }

        // Daftarkan callback method IDs pada thread yang ter-attach sebelum MainInit
        jclass cls = env->GetObjectClass(thiz);
        if (!cls) {
            SetLastError("Gagal membaca kelas plugin Kotlin.");
            return JNI_FALSE;
        }
        jmethodID m_board = env->GetMethodID(cls, "onNativeSetBoard", "(Ljava/lang/String;Ljava/lang/String;ZIZ)V");
        jmethodID m_ann   = env->GetMethodID(cls, "onNativeUpdateAnnotations", "(IZI)V");
        jmethodID m_timer = env->GetMethodID(cls, "onNativeUpdateTimers", "(DD)V");
        jmethodID m_msg   = env->GetMethodID(cls, "onNativeSendMessage", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);

        if (!m_board || !m_ann || !m_timer || !m_msg) {
            ClearJavaException(env, "GetMethodID");
            SetLastError("Method callback Kotlin tidak cocok dengan tanda tangan JNI.");
            return JNI_FALSE;
        }

        {
            std::lock_guard<std::mutex> cb_lock(g_callback_mutex);
            g_plugin_ref = env->NewGlobalRef(thiz);
            g_mid_set_board = m_board;
            g_mid_update_annotations = m_ann;
            g_mid_update_timers = m_timer;
            g_mid_send_message = m_msg;
            g_callbacks_enabled.store(true);
        }

        std::string evals = JStringToStd(env, j_evals_path);
        std::string book  = JStringToStd(env, j_book_path);
        std::string thor  = JStringToStd(env, j_thor_path);
        std::string saved = JStringToStd(env, j_saved_path);
        std::string xot   = JStringToStd(env, j_xot_path);

        if (evals.empty()) {
            ClearCallbackState(env);
            SetLastError("Path file evals wajib diisi (data pola evaluasi offline).");
            return JNI_FALSE;
        }

        // MainInit akan memanggil NewGame() -> AndroidSetBoard() secara sinkron
        void* ptr = MainInit(
            evals.data(),
            book.data(),
            thor.data(),
            saved.data(),
            xot.data(),
            AndroidSetBoard,
            AndroidUpdateAnnotations,
            AndroidUpdateTimers,
            AndroidSendMessage
        );

        if (!ptr) {
            ClearCallbackState(env);
            SetLastError("MainInit mengembalikan null.");
            return JNI_FALSE;
        }

        {
            std::lock_guard<std::mutex> api_lock(g_api_mutex);
            g_engine_ptr = ptr;
            g_last_error.clear();
        }
        LOGI("Othello Sensei berhasil diinisialisasi.");
        return JNI_TRUE;
    } catch (const std::exception& e) {
        ClearCallbackState(env);
        SetLastError(std::string("Exception C++ saat MainInit: ") + e.what());
        return JNI_FALSE;
    } catch (...) {
        ClearCallbackState(env);
        SetLastError("Exception C++ tidak dikenal saat MainInit.");
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeDelete(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lifecycle_lock(g_lifecycle_mutex);
    void* ptr = nullptr;
    {
        std::lock_guard<std::mutex> api_lock(g_api_mutex);
        if (g_engine_ptr) {
            try {
                Stop(g_engine_ptr);
            } catch (...) {
                LOGW("Exception saat Stop sebelum MainDelete.");
            }
            ptr = g_engine_ptr;
            g_engine_ptr = nullptr;
        }
    }
    g_callbacks_enabled.store(false);
    if (ptr) {
        try {
            MainDelete(ptr);
        } catch (const std::exception& e) {
            LOGE("Exception saat MainDelete: %s", e.what());
        } catch (...) {
            LOGE("Exception tidak dikenal saat MainDelete.");
        }
    }
    ClearCallbackState(env);
    LOGI("Othello Sensei dimatikan.");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeIsInitialized(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    return g_engine_ptr != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetLastError(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    return env->NewStringUTF(g_last_error.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeSetEvaluateParams(
    JNIEnv* env, jobject /*thiz*/,
    jint lower, jint upper, jstring j_max_positions,
    jdouble max_time_first_eval, jdouble max_time_next_evals,
    jdouble max_time_analysis, jdouble max_time_play,
    jdouble error_play, jdouble max_error_move_play,
    jint n_threads, jdouble delta,
    jboolean approx, jboolean use_book, jboolean reevaluate_during_analysis,
    jint thor_max_games, jint thor_start_year, jint thor_end_year,
    jint sensei_action, jboolean evaluate_only_starting_position) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) {
        SetLastError("Engine belum aktif.");
        return JNI_FALSE;
    }
    if (sensei_action < SENSEI_INACTIVE || sensei_action > SENSEI_PLAYS_BOTH) {
        SetLastError("Nilai sensei_action tidak valid.");
        return JNI_FALSE;
    }
    if (n_threads < 1 || n_threads > 8) {
        SetLastError("n_threads harus di antara 1 dan 8.");
        return JNI_FALSE;
    }
    try {
        std::string max_pos_str = JStringToStd(env, j_max_positions);
        NVisited max_pos = max_pos_str.empty()
            ? static_cast<NVisited>(0)
            : static_cast<NVisited>(std::strtoull(max_pos_str.c_str(), nullptr, 10));

        struct EvaluateParams params{};
        params.lower = static_cast<int>(lower);
        params.upper = static_cast<int>(upper);
        params.max_positions = max_pos;
        params.max_time_first_eval = std::max(0.05, static_cast<double>(max_time_first_eval));
        params.max_time_next_evals = std::max(0.05, static_cast<double>(max_time_next_evals));
        params.max_time_analysis = std::max(0.05, static_cast<double>(max_time_analysis));
        params.max_time_play = std::max(0.05, static_cast<double>(max_time_play));
        params.error_play = std::max(0.0, static_cast<double>(error_play));
        params.max_error_move_play = std::max(0.0, static_cast<double>(max_error_move_play));
        params.n_threads = static_cast<int>(n_threads);
        params.delta = std::max(0.5, static_cast<double>(delta));
        params.approx = (approx == JNI_TRUE);
        params.use_book = (use_book == JNI_TRUE);
        params.reevaluate_during_analysis = (reevaluate_during_analysis == JNI_TRUE);
        params.thor_filters.max_games = static_cast<int>(thor_max_games);
        params.thor_filters.start_year = static_cast<int>(thor_start_year);
        params.thor_filters.end_year = static_cast<int>(thor_end_year);
        params.sensei_action = static_cast<enum SenseiAction>(sensei_action);
        params.evaluate_only_starting_position = (evaluate_only_starting_position == JNI_TRUE);

        SetEvaluateParams(g_engine_ptr, &params);
        return JNI_TRUE;
    } catch (const std::exception& e) {
        SetLastError(std::string("Exception SetEvaluateParams: ") + e.what());
        return JNI_FALSE;
    } catch (...) {
        SetLastError("Exception tidak dikenal pada SetEvaluateParams.");
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeNewGame(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { NewGame(g_engine_ptr); return JNI_TRUE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception NewGame."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativePlayMove(
    JNIEnv* /*env*/, jobject /*thiz*/, jint square, jboolean automatic) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    if (!((square >= 0 && square <= 63) || square == static_cast<jint>(kPassMove))) {
        SetLastError("Nomor kotak PlayMove di luar rentang 0..63 atau kPassMove (64).");
        return JNI_FALSE;
    }
    try {
        return PlayMove(g_engine_ptr, static_cast<int>(square), automatic == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception PlayMove."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativePasteSequence(
    JNIEnv* env, jobject /*thiz*/, jstring j_seq) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    std::string seq = JStringToStd(env, j_seq);
    if (seq.empty()) return JNI_FALSE;
    try { return PasteSequence(g_engine_ptr, seq.data()) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception PasteSequence."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativePasteBoard(
    JNIEnv* env, jobject /*thiz*/, jstring j_board) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    std::string board = JStringToStd(env, j_board);
    if (board.empty()) return JNI_FALSE;
    try { return PasteBoard(g_engine_ptr, board.data()) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception PasteBoard."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetSequence(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return env->NewStringUTF("");
    try {
        char* seq = GetSequence(g_engine_ptr);
        return env->NewStringUTF(seq ? seq : "");
    } catch (...) {
        return env->NewStringUTF("");
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeUndo(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { return Undo(g_engine_ptr) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception Undo."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeRedo(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { return Redo(g_engine_ptr) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception Redo."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeSetCurrentMove(
    JNIEnv* /*env*/, jobject /*thiz*/, jint move_index) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { return SetCurrentMove(g_engine_ptr, static_cast<int>(move_index)) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception SetCurrentMove."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeToLastImportantNode(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { return ToLastImportantNode(g_engine_ptr) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception ToLastImportantNode."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeEvaluate(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { Evaluate(g_engine_ptr); return JNI_TRUE; }
    catch (const std::exception& e) { SetLastError(std::string("Exception Evaluate: ") + e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception tidak dikenal saat Evaluate."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeAnalyze(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { Analyze(g_engine_ptr); return JNI_TRUE; }
    catch (const std::exception& e) { SetLastError(std::string("Exception Analyze: ") + e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception tidak dikenal saat Analyze."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeResetAnalyzedGame(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { ResetAnalyzedGame(g_engine_ptr); return JNI_TRUE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception ResetAnalyzedGame."); return JNI_FALSE; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeStop(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return;
    try { Stop(g_engine_ptr); }
    catch (const std::exception& e) { SetLastError(e.what()); }
    catch (...) { SetLastError("Exception Stop."); }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetCurrentAnnotationsJson(
    JNIEnv* env, jobject /*thiz*/, jint thread_id) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return env->NewStringUTF("null");
    try {
        struct Annotations* ann = GetCurrentAnnotations(g_engine_ptr, static_cast<int>(thread_id));
        std::string json = AnnotationToJson(ann);
        return env->NewStringUTF(json.c_str());
    } catch (const std::exception& e) {
        SetLastError(std::string("Exception GetCurrentAnnotations: ") + e.what());
        return env->NewStringUTF("null");
    } catch (...) {
        return env->NewStringUTF("null");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetStartAnnotationsJson(
    JNIEnv* env, jobject /*thiz*/, jint thread_id) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return env->NewStringUTF("null");
    try {
        struct Annotations* ann = GetStartAnnotations(g_engine_ptr, static_cast<int>(thread_id));
        std::string json = AnnotationToJson(ann);
        return env->NewStringUTF(json.c_str());
    } catch (...) {
        return env->NewStringUTF("null");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetChildrenEvaluationsJson(
    JNIEnv* env, jobject /*thiz*/, jint thread_id) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return env->NewStringUTF("[]");
    try {
        struct Annotations* ann = GetCurrentAnnotations(g_engine_ptr, static_cast<int>(thread_id));
        if (!ann || !ann->valid) return env->NewStringUTF("[]");
        std::ostringstream oss;
        oss << "[";
        int idx = 0;
        for (struct Annotations* child = ann->first_child;
             child != nullptr && idx < 64;
             child = child->next_sibling) {
            if (idx > 0) oss << ",";
            oss << AnnotationToJson(child);
            ++idx;
        }
        oss << "]";
        return env->NewStringUTF(oss.str().c_str());
    } catch (const std::exception& e) {
        SetLastError(std::string("Exception GetChildrenEvaluations: ") + e.what());
        return env->NewStringUTF("[]");
    } catch (...) {
        return env->NewStringUTF("[]");
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeSetSquare(
    JNIEnv* /*env*/, jobject /*thiz*/, jint square, jint color) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr || square < 0 || square > 63) return JNI_FALSE;
    try {
        if (color == -1) SetBlackSquare(g_engine_ptr, static_cast<int>(square));
        else if (color == 1) SetWhiteSquare(g_engine_ptr, static_cast<int>(square));
        else SetEmptySquare(g_engine_ptr, static_cast<int>(square));
        return JNI_TRUE;
    } catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception SetSquare."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeInvertTurn(JNIEnv* /*env*/, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { InvertTurn(g_engine_ptr); return JNI_TRUE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception InvertTurn."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeGetGameToSaveJson(JNIEnv* env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) {
        return env->NewStringUTF("{\"success\":false,\"game\":\"\",\"error\":\"Engine belum aktif.\"}");
    }
    try {
        struct SaveGameOutput out{};
        GetGameToSave(g_engine_ptr, &out);
        out.game[sizeof(out.game) - 1] = '\0';
        out.error[sizeof(out.error) - 1] = '\0';
        std::ostringstream oss;
        oss << "{"
            << "\"success\":" << (out.success ? "true" : "false")
            << ",\"game\":\"" << JsonEscape(out.game) << "\""
            << ",\"error\":\"" << JsonEscape(out.error) << "\""
            << "}";
        return env->NewStringUTF(oss.str().c_str());
    } catch (const std::exception& e) {
        std::ostringstream oss;
        oss << "{\"success\":false,\"game\":\"\",\"error\":\"" << JsonEscape(e.what()) << "\"}";
        return env->NewStringUTF(oss.str().c_str());
    } catch (...) {
        return env->NewStringUTF("{\"success\":false,\"game\":\"\",\"error\":\"Exception GetGameToSave.\"}");
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeOpenGame(
    JNIEnv* env, jobject /*thiz*/, jstring j_path) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    std::string path = JStringToStd(env, j_path);
    if (path.empty()) return JNI_FALSE;
    try { Open(g_engine_ptr, path.data()); return JNI_TRUE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception Open."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeSetCountingTime(
    JNIEnv* /*env*/, jobject /*thiz*/, jboolean value) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    try { SetCountingTime(g_engine_ptr, value == JNI_TRUE); return JNI_TRUE; }
    catch (...) { return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeSetFileSources(
    JNIEnv* env, jobject /*thiz*/, jobjectArray j_folders) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr || !j_folders) return JNI_FALSE;
    try {
        jsize count = env->GetArrayLength(j_folders);
        std::vector<std::string> storage;
        std::vector<char*> ptrs;
        storage.reserve(static_cast<size_t>(count));
        ptrs.reserve(static_cast<size_t>(count));
        for (jsize i = 0; i < count; ++i) {
            jstring s = static_cast<jstring>(env->GetObjectArrayElement(j_folders, i));
            storage.push_back(JStringToStd(env, s));
            if (s) env->DeleteLocalRef(s);
        }
        for (auto& str : storage) {
            ptrs.push_back(str.data());
        }
        SetFileSources(g_engine_ptr, static_cast<int>(ptrs.size()), ptrs.data());
        return JNI_TRUE;
    } catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception SetFileSources."); return JNI_FALSE; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_othellosis_app_OthellosisSenseiPlugin_nativeReloadSourceUi(
    JNIEnv* env, jobject /*thiz*/, jstring j_file) {
    std::lock_guard<std::mutex> api_lock(g_api_mutex);
    if (!g_engine_ptr) return JNI_FALSE;
    std::string file = JStringToStd(env, j_file);
    if (file.empty()) return JNI_FALSE;
    try { return ReloadSourceUi(g_engine_ptr, file.c_str()) ? JNI_TRUE : JNI_FALSE; }
    catch (const std::exception& e) { SetLastError(e.what()); return JNI_FALSE; }
    catch (...) { SetLastError("Exception ReloadSourceUi."); return JNI_FALSE; }
}
