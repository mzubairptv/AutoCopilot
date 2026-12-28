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
#include <dlfcn.h>

#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"
#include "chat.h"
#include "json-schema-to-grammar.h"
#include "json.h"

#include "aurocopilot_decoder.h"

#define LOG_TAG "aurocopilot_llm"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

struct Engine {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    int n_ctx = 0;
    // ADR-139: the GGUF's chat template, parsed once at load by the code llama-server uses.
    common_chat_templates_ptr templates;
    // How the tokens are produced: prefix reuse and checked drafts, with the answer a plain decode gives.
    std::unique_ptr<aurocopilot::Decoder> decoder;
};

std::string to_string(JNIEnv * env, jstring s) {
    if (s == nullptr) return {};
    const char * chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

// ADR-139: render [system, user] with the assistant turn opened, exactly as llama-server renders a chat completion: its
// own common_chat_templates_apply with Jinja on, the messages and the JSON schema set, every other input at the server's
// default. Run 42404992444 measured the built-in template below against it on Gemma: 10/15 against 13/15 on set 5, and
// the three reads the app had lost. Gemma has no system role, and the two merge the preamble differently.
bool render_chat_like_server(const common_chat_templates * templates, const std::string & system, const std::string & user,
                             const std::string & schema, std::string & out) {
    if (templates == nullptr) return false;
    try {
        common_chat_templates_inputs inputs;
        common_chat_msg system_msg;
        system_msg.role = "system";
        system_msg.content = system;
        common_chat_msg user_msg;
        user_msg.role = "user";
        user_msg.content = user;
        inputs.messages = {system_msg, user_msg};
        inputs.json_schema = schema;
        inputs.use_jinja = true;
        inputs.add_generation_prompt = true;
        out = common_chat_templates_apply(templates, inputs).prompt;
        return !out.empty();
    } catch (const std::exception & e) {
        LOGE("jinja chat template failed: %s", e.what());
        return false;
    } catch (...) {
        LOGE("jinja chat template failed");
        return false;
    }
}

// The legacy built-in template: kept only as the fallback when a GGUF's Jinja template cannot be rendered, so such a model
// still answers rather than failing every turn. The fallback is logged, because its scores are not the server's.
bool render_chat_builtin(const llama_model * model, const std::string & system, const std::string & user, std::string & out) {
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

bool render_chat(const Engine * engine, const std::string & system, const std::string & user, const std::string & schema, std::string & prompt) {
    if (render_chat_like_server(engine->templates.get(), system, user, schema, prompt)) {
        static std::once_flag logged;
        std::call_once(logged, [] { LOGI("chat template: jinja (as llama-server)"); });
        return true;
    }
    if (render_chat_builtin(engine->model, system, user, prompt)) {
        LOGE("chat template: built-in fallback (not the server's rendering)");
        return true;
    }
    LOGE("chat template failed");
    return false;
}

// The CPU code comes as one library per chip family (CMakeLists.txt). ggml asks each what it needs, and loads the best one
// this chip can run. They sit beside this library, which is why the build keeps them as files on the device.
bool load_cpu_backend() {
#ifdef GGML_BACKEND_DL
    Dl_info self;
    if (dladdr(reinterpret_cast<const void *>(&load_cpu_backend), &self) == 0 || self.dli_fname == nullptr) return false;
    const std::string path = self.dli_fname;
    const size_t slash = path.rfind('/');
    if (slash == std::string::npos) return false;
    ggml_backend_load_all_from_path(path.substr(0, slash).c_str());
#endif
    ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (cpu == nullptr) return false;
    std::string features;
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(cpu);
    auto get = reinterpret_cast<ggml_backend_get_features_t>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_get_features"));
    for (ggml_backend_feature * f = get ? get(reg) : nullptr; f != nullptr && f->name != nullptr; ++f) {
        features += std::string(features.empty() ? "" : ",") + f->name;
    }
    LOGI("CPU_BACKEND|features=%s", features.c_str());
    return true;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeLoad(
        JNIEnv * env, jclass, jstring jpath, jint contextTokens, jint threads) {
    static std::once_flag backend_once;
    static bool cpu_ready = false;
    std::call_once(backend_once, [] {
        cpu_ready = load_cpu_backend();
        llama_backend_init();
    });
    if (!cpu_ready) {
        LOGE("no CPU backend for this chip was found beside the library");
        return 0;
    }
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
    auto * engine = new Engine{model, ctx, contextTokens, nullptr, std::make_unique<aurocopilot::Decoder>(ctx)};
    try {
        engine->templates = common_chat_templates_init(model, "");
    } catch (...) {
        LOGE("chat templates could not be parsed; the built-in template will be used");
    }
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeComplete(
        JNIEnv * env, jclass, jlong handle, jstring jsystem, jstring juser, jstring jschema, jint maxTokens) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return nullptr;
    const llama_vocab * vocab = llama_model_get_vocab(engine->model);

    // ADR-104: an EMPTY schema means free text (the grounded chat leg) - no grammar is applied.
    const std::string schema = to_string(env, jschema);
    const std::string system = to_string(env, jsystem);
    const std::string user = to_string(env, juser);

    std::string prompt;
    if (!render_chat(engine, system, user, schema, prompt)) return nullptr;

    std::string grammar;
    if (!schema.empty()) {
        try {
            grammar = json_schema_to_grammar(common_json::parse(schema));
        } catch (...) {
            LOGE("schema to grammar failed");
            return nullptr;
        }
    }

    aurocopilot::Tokens tokens;
    if (!aurocopilot::tokenize_prompt(vocab, prompt, tokens)) return nullptr;
    if ((int) tokens.size() + maxTokens > engine->n_ctx) {
        LOGE("prompt + budget exceeds the context");
        return nullptr;
    }

    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(nullptr, llama_sampler_free);
    if (!grammar.empty()) {
        sampler.reset(llama_sampler_init_grammar(vocab, grammar.c_str(), "root"));
        if (sampler == nullptr) {
            LOGE("grammar sampler init failed");
            return nullptr;
        }
    }

    // A fresh conversation every call: the Kotlin side owns context, and no turn's own text carries to the next.
    std::string out;
    aurocopilot::DecodeStats stats;
    if (!engine->decoder->complete(tokens, sampler.get(), maxTokens, out, stats)) return nullptr;
    // Counts and times only, never what was said (Phase 0.5 section 22).
    LOGI("DECODE|prompt=%d|reused=%d|output=%d|drafted=%d|accepted=%d|promptMs=%lld|outputMs=%lld", stats.prompt_tokens,
         stats.reused_tokens, stats.output_tokens, stats.drafted_tokens, stats.accepted_tokens, (long long) stats.prompt_ms,
         (long long) stats.output_ms);
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    if (bytes == nullptr) return nullptr;
    env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return bytes;
}

// Decodes and saves the part every envelope prompt shares, before the first request needs it. The two sample requests
// differ only in what a driver would say. The drafts are guesses the model checks, so a wrong one costs time only.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeWarmUp(
        JNIEnv * env, jclass, jlong handle, jstring jsystem, jstring juserA, jstring juserB, jstring jschema, jobjectArray jdrafts) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return JNI_FALSE;
    const std::string system = to_string(env, jsystem);
    const std::string schema = to_string(env, jschema);
    std::string a, b;
    if (!render_chat(engine, system, to_string(env, juserA), schema, a) || !render_chat(engine, system, to_string(env, juserB), schema, b)) {
        return JNI_FALSE;
    }
    std::vector<std::string> drafts;
    const jsize count = jdrafts == nullptr ? 0 : env->GetArrayLength(jdrafts);
    for (jsize i = 0; i < count; ++i) {
        auto draft = (jstring) env->GetObjectArrayElement(jdrafts, i);
        drafts.push_back(to_string(env, draft));
        env->DeleteLocalRef(draft);
    }
    const int64_t started = aurocopilot::now_ms();
    const bool ok = engine->decoder->warm_up(a, b, drafts);
    LOGI("WARM_UP|ok=%d|ms=%lld", ok ? 1 : 0, (long long) (aurocopilot::now_ms() - started));
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aurocopilot_app_engine_NativeGgufEngine_00024Jni_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return;
    engine->decoder.reset();    // before the context it decodes with
    engine->templates.reset();  // before the model it was read from
    if (engine->ctx) llama_free(engine->ctx);
    if (engine->model) llama_model_free(engine->model);
    delete engine;
}
