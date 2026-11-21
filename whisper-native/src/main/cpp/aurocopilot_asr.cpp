// ACR-H6 (ADR-140): the JNI bridge behind com.aurocopilot.app.engine.NativeWhisperEngine.Jni.
//
// One job: given a model file and 16 kHz mono float samples, return the transcript under the settings the CI ASR scan measures
// through whisper-server (ADR-138): greedy with best_of 2, no carried-over context, the driver's language named, and since
// ADR-147 an encoder window sized to the utterance — sent to whisper-server per request too, so CI measures this setting.
// Everything else (the voice session, confirmation, policy) stays in Kotlin on the fail-closed path. Errors return 0 / null;
// the Kotlin side states them.

#include <jni.h>
#include <android/log.h>

#include <string>
#include <vector>

#include "whisper.h"

#define LOG_TAG "aurocopilot_asr"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// False when the JVM could not supply the characters: an exception is then pending, and the caller must return at once.
bool to_string(JNIEnv * env, jstring s, std::string & out) {
    out.clear();
    if (s == nullptr) return true;
    const char * chars = env->GetStringUTFChars(s, nullptr);
    if (chars == nullptr) return false;
    out.assign(chars);
    env->ReleaseStringUTFChars(s, chars);
    return true;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_aurocopilot_app_engine_NativeWhisperEngine_00024Jni_nativeLoad(JNIEnv * env, jclass, jstring jpath) {
    // ADR-140 (guardian M2): a C++ exception crossing into the JVM kills the process, and loading can run out of address space on a
    // 32-bit unit. Everything here is caught and reported as a failed load.
    try {
        std::string path;
        if (!to_string(env, jpath, path)) return 0;
        whisper_context_params cparams = whisper_context_default_params();
        cparams.use_gpu = false;
        whisper_context * ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
        if (ctx == nullptr) {
            LOGE("whisper model load failed");
            return 0;
        }
        return reinterpret_cast<jlong>(ctx);
    } catch (...) {
        LOGE("whisper model load threw");
        return 0;
    }
}

// Bytes, not a Java string: a segment can be cut mid-character, and JNI's strings are modified UTF-8.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_aurocopilot_app_engine_NativeWhisperEngine_00024Jni_nativeTranscribe(
        JNIEnv * env, jclass, jlong handle, jfloatArray jsamples, jstring jlanguage, jint threads, jint audio_ctx) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr || jsamples == nullptr) return nullptr;

    // ADR-140 (guardian M2): see nativeLoad. Any allocation or engine exception is a failed transcription, never a crash.
    try {
        const jsize count = env->GetArrayLength(jsamples);
        std::vector<float> samples(count);
        env->GetFloatArrayRegion(jsamples, 0, count, samples.data());

        std::string language;
        if (!to_string(env, jlanguage, language)) return nullptr;
        whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
        params.greedy.best_of = 2;
        params.no_context = true;
        params.translate = false;
        params.detect_language = false;
        params.language = language.empty() ? "auto" : language.c_str();
        params.n_threads = threads;
        // ADR-147: the encoder window in 20 ms frames, sized by the caller to the utterance. 0 (whisper's full window)
        // when the caller asks for none, or for more than this model's own window (whisper_full would refuse it).
        const int model_ctx = whisper_model_n_audio_ctx(ctx);
        params.audio_ctx = (audio_ctx > 0 && audio_ctx <= model_ctx) ? audio_ctx : 0;
        params.print_progress = false;
        params.print_realtime = false;
        params.print_timestamps = false;
        params.print_special = false;

        if (whisper_full(ctx, params, samples.data(), count) != 0) {
            LOGE("whisper_full failed");
            return nullptr;
        }

        std::string out;
        const int segments = whisper_full_n_segments(ctx);
        for (int i = 0; i < segments; ++i) {
            const char * text = whisper_full_get_segment_text(ctx, i);
            if (text != nullptr) out += text;
        }
        jbyteArray bytes = env->NewByteArray((jsize) out.size());
        if (bytes == nullptr) return nullptr;
        env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
        return bytes;
    } catch (...) {
        LOGE("whisper transcription threw");
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_aurocopilot_app_engine_NativeWhisperEngine_00024Jni_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr) return;
    try {
        whisper_free(ctx);
    } catch (...) {
        LOGE("whisper free threw");
    }
}
