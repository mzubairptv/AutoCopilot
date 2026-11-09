// ACR-H6 (ADR-140): the JNI bridge behind com.aurocopilot.app.engine.NativeWhisperEngine.Jni.
//
// One job: given a model file and 16 kHz mono float samples, return the transcript under the settings the CI ASR scan measured
// through whisper-server (ADR-138, run 42413480910): greedy with best_of 2, no carried-over context, the driver's language named.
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

std::string to_string(JNIEnv * env, jstring s) {
    if (s == nullptr) return {};
    const char * chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_aurocopilot_app_engine_NativeWhisperEngine_00024Jni_nativeLoad(JNIEnv * env, jclass, jstring jpath) {
    const std::string path = to_string(env, jpath);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context * ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    if (ctx == nullptr) {
        LOGE("whisper model load failed");
        return 0;
    }
    return reinterpret_cast<jlong>(ctx);
}

// Bytes, not a Java string: a segment can be cut mid-character, and JNI's strings are modified UTF-8.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_aurocopilot_app_engine_NativeWhisperEngine_00024Jni_nativeTranscribe(
        JNIEnv * env, jclass, jlong handle, jfloatArray jsamples, jstring jlanguage, jint threads) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr || jsamples == nullptr) return nullptr;

    const jsize count = env->GetArrayLength(jsamples);
    std::vector<float> samples(count);
    env->GetFloatArrayRegion(jsamples, 0, count, samples.data());

    const std::string language = to_string(env, jlanguage);
    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.greedy.best_of = 2;
    params.no_context = true;
    params.translate = false;
    params.detect_language = false;
    params.language = language.empty() ? "auto" : language.c_str();
    params.n_threads = threads;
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
}

extern "C" JNIEXPORT void JNICALL
Java_com_aurocopilot_app_engine_NativeWhisperEngine_00024Jni_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx != nullptr) whisper_free(ctx);
}
