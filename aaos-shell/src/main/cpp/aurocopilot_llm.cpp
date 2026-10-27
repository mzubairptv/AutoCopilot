// Plan Phase 2 (J-1): the JNI bridge behind com.aurocopilot.app.engine.NativeGgufEngine.Jni.
//
// One job: given the system preamble, the rendered user prompt and the response JSON schema,
// produce the model's envelope text under the SAME decode contract the measured llama-server
// transport uses — the GGUF's own chat template, a grammar converted from the schema by
// llama.cpp's own json_schema_to_grammar (what llama-server does with its `json_schema` field),
// and greedy sampling. Everything else (parsing, validation, policy, verification) stays in
// Kotlin, on the fail-closed path. Errors return 0 / null; the Kotlin side states them.

#include <jni.h>
#include <android/log.h>

#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"
#include "json-schema-to-grammar.h"
#include "json.h"

#define LOG_TAG "aurocopilot_llm"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int n_ctx = 0;
};

std::string to_string(JNIEnv * env, jstring s) {
    if (s == nullptr) return {};
    const char * chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

// Apply the model's own chat template to [system, user] with the assistant turn opened.
bool render_chat(const llama_model * model, const std::string & system, const std::string & user, std::string & out) {
    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl == nullptr) return false;
    llama_chat_message msgs[2] = {{"system", system.c_str()}, {"user", user.c_str()}};
    std::vector<char> buf(system.size() + user.size() + 1024);
    int32_t n = llama_chat_apply_template(tmpl, msgs, 2, true, buf.data(), (int32_t) buf.size());
    if (n < 0) return false;
    if (n > (int32_t) buf.size()) {
        buf.resize(n);
        n = llama_chat_apply_template(tmpl, msgs, 2, true, buf.data(), (int32_t) buf.size());
        if (n < 0) return false;
    }
    out.assign(buf.data(), n);
    return true;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeLoad(
        JNIEnv * env, jclass, jstring jpath, jint contextTokens, jint threads) {
    static std::once_flag backend_once;
    std::call_once(backend_once, [] { llama_backend_init(); });
    const std::string path = to_string(env, jpath);
    llama_model_params mparams = llama_model_default_params();
    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (model == nullptr) {
        LOGE("model load failed");
        return 0;
    }
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (uint32_t) contextTokens;
    cparams.n_batch = (uint32_t) contextTokens;
    cparams.n_threads = threads;
    cparams.n_threads_batch = threads;
    llama_context * ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        LOGE("context init failed");
        llama_model_free(model);
        return 0;
    }
    auto * engine = new Engine{model, ctx, contextTokens};
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeComplete(
        JNIEnv * env, jclass, jlong handle, jstring jsystem, jstring juser, jstring jschema, jint maxTokens) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return nullptr;
    const llama_vocab * vocab = llama_model_get_vocab(engine->model);

    std::string prompt;
    if (!render_chat(engine->model, to_string(env, jsystem), to_string(env, juser), prompt)) {
        LOGE("chat template failed");
        return nullptr;
    }

    // ADR-104: an EMPTY schema means free text (the grounded chat leg) - no grammar is applied.
    const std::string schema = to_string(env, jschema);
    std::string grammar;
    if (!schema.empty()) {
        try {
            grammar = json_schema_to_grammar(common_json::parse(schema));
        } catch (...) {
            LOGE("schema to grammar failed");
            return nullptr;
        }
    }

    // Tokenize (first call sizes the buffer).
    int32_t n = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> tokens(n);
    if (llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(), n, true, true) < 0) return nullptr;
    const llama_token bos = llama_vocab_bos(vocab);
    if (tokens.size() >= 2 && tokens[0] == bos && tokens[1] == bos) tokens.erase(tokens.begin());
    if ((int) tokens.size() + maxTokens > engine->n_ctx) {
        LOGE("prompt + budget exceeds the context");
        return nullptr;
    }

    // A fresh conversation every call: the Kotlin side owns context; nothing carries between turns.
    llama_memory_clear(llama_get_memory(engine->ctx), true);

    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (!grammar.empty()) {
        llama_sampler * g = llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
        if (g == nullptr) {
            LOGE("grammar sampler init failed");
            return nullptr;
        }
        llama_sampler_chain_add(sampler.get(), g);
    }
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());

    if (llama_decode(engine->ctx, llama_batch_get_one(tokens.data(), (int32_t) tokens.size())) != 0) return nullptr;

    std::string out;
    char piece[256];
    for (int i = 0; i < maxTokens; ++i) {
        llama_token tok = llama_sampler_sample(sampler.get(), engine->ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        int32_t len = llama_token_to_piece(vocab, tok, piece, sizeof(piece), 0, false);
        if (len < 0) return nullptr;
        out.append(piece, len);
        if (llama_decode(engine->ctx, llama_batch_get_one(&tok, 1)) != 0) return nullptr;
    }
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    if (bytes == nullptr) return nullptr;
    env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return bytes;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return;
    if (engine->ctx) llama_free(engine->ctx);
    if (engine->model) llama_model_free(engine->model);
    delete engine;
}
