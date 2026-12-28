// Does the app's faster decoder give the same answers as the plain loop it replaced?
//
//   decoder_parity <model.gguf> <prompts dir> <shard> <shards> [threads]
//
// The prompts dir is written by com.aurocopilot.app.eval.DecoderParityPrompts: the app's own system text, schema,
// warm-up requests, drafts and rendered prompts. Each prompt is answered twice, by [plain] (the loop as it was: one
// batch, one token at a time, grammar over the whole vocabulary first) and by aurocopilot::Decoder.
//
// A batch of another size rounds differently, so where the model's two best choices are almost level, either may win.
// Three measurements tell that from a fault (limits written before the first run that used them):
//  - SAVED STATE: the scores after a restored prefix must equal, bit for bit, those after decoding the same prefix.
//  - MARGIN: at the first differing token, how far apart the plain loop scored the two. Over MAX_MARGIN is a fault.
//  - CONTROL: the plain loop again with only its prompt cut in two. Its own disagreements are the rounding's share.
// The run fails on a state that is not equal, a margin over the limit, or no rows.
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <sstream>

#include "chat.h"
#include "json-schema-to-grammar.h"
#include "json.h"

#include "aurocopilot_decoder.h"

namespace fs = std::filesystem;
using aurocopilot::Tokens;

static std::string read(const fs::path & path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) throw std::runtime_error("cannot read " + path.string());
    std::stringstream out;
    out << in.rdbuf();
    return out.str();
}

static std::string render(const common_chat_templates * templates, const std::string & system, const std::string & user, const std::string & schema) {
    common_chat_templates_inputs inputs;
    common_chat_msg system_msg, user_msg;
    system_msg.role = "system";
    system_msg.content = system;
    user_msg.role = "user";
    user_msg.content = user;
    inputs.messages = {system_msg, user_msg};
    inputs.json_schema = schema;
    inputs.use_jinja = true;
    inputs.add_generation_prompt = true;
    return common_chat_templates_apply(templates, inputs).prompt;
}

static constexpr float MAX_MARGIN = 0.5f;

static bool plain(llama_context * ctx, const llama_vocab * vocab, Tokens tokens, const std::string & grammar, int max_tokens, std::string & out,
                  Tokens & chosen, size_t cut = 0) {
    chosen.clear();
    llama_memory_clear(llama_get_memory(ctx), true);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_grammar(vocab, grammar.c_str(), "root"));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
    if (cut > 0 && llama_decode(ctx, llama_batch_get_one(tokens.data(), (int32_t) cut)) != 0) return false;
    if (llama_decode(ctx, llama_batch_get_one(tokens.data() + cut, (int32_t) (tokens.size() - cut))) != 0) return false;
    char piece[256];
    out.clear();
    for (int i = 0; i < max_tokens; ++i) {
        llama_token token = llama_sampler_sample(sampler.get(), ctx, -1);
        chosen.push_back(token);
        if (llama_vocab_is_eog(vocab, token)) break;
        const int32_t length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length < 0) return false;
        out.append(piece, length);
        if (llama_decode(ctx, llama_batch_get_one(&token, 1)) != 0) return false;
    }
    return true;
}

static std::vector<float> scores(llama_context * ctx, const llama_vocab * vocab) {
    const float * logits = llama_get_logits_ith(ctx, -1);
    return std::vector<float>(logits, logits + llama_vocab_n_tokens(vocab));
}

// Replays the plain loop up to the first token where the answers part, and returns its score for its own choice minus its
// score for the other one.
static float margin(llama_context * ctx, const llama_vocab * vocab, Tokens prompt, const Tokens & expected, const Tokens & got, size_t & at) {
    at = 0;
    while (at < expected.size() && at < got.size() && expected[at] == got[at]) ++at;
    // The decoder does not list its ending token, the plain loop does.
    const llama_token other = at < got.size() ? got[at] : llama_vocab_eos(vocab);
    if (at >= expected.size()) return INFINITY;
    llama_memory_clear(llama_get_memory(ctx), true);
    if (llama_decode(ctx, llama_batch_get_one(prompt.data(), (int32_t) prompt.size())) != 0) return INFINITY;
    for (size_t i = 0; i < at; ++i) {
        llama_token token = expected[i];
        if (llama_decode(ctx, llama_batch_get_one(&token, 1)) != 0) return INFINITY;
    }
    const auto s = scores(ctx, vocab);
    return s[expected[at]] - s[other];
}

int main(int argc, char ** argv) try {
    if (argc < 5) {
        std::cerr << "usage: decoder_parity <model.gguf> <prompts dir> <shard> <shards> [threads]\n";
        return 2;
    }
    const fs::path dir = argv[2];
    const int shard = std::stoi(argv[3]), shards = std::stoi(argv[4]);
    const int threads = argc > 5 ? std::stoi(argv[5]) : 4;
    const int max_tokens = std::stoi(read(dir / "max_tokens.txt"));

    llama_backend_init();
    llama_log_set([](ggml_log_level level, const char * text, void *) { if (level >= GGML_LOG_LEVEL_WARN) fputs(text, stderr); }, nullptr);
    llama_model * model = llama_model_load_from_file(argv[1], llama_model_default_params());
    if (model == nullptr) throw std::runtime_error("model load failed");
    const llama_vocab * vocab = llama_model_get_vocab(model);
    auto new_context = [&] {
        llama_context_params params = llama_context_default_params();
        params.n_ctx = params.n_batch = (uint32_t) std::stoi(read(dir / "context_tokens.txt"));
        params.n_threads = params.n_threads_batch = threads;
        llama_context * ctx = llama_init_from_model(model, params);
        if (ctx == nullptr) throw std::runtime_error("context init failed");
        return ctx;
    };
    llama_context * plain_ctx = new_context();
    llama_context * fast_ctx = new_context();
    const auto templates = common_chat_templates_init(model, "");
    const std::string system = read(dir / "system.txt"), schema = read(dir / "schema.json");
    const std::string grammar = json_schema_to_grammar(common_json::parse(schema));

    std::vector<std::string> drafts;
    std::ifstream draft_lines(dir / "drafts.txt");
    for (std::string line; std::getline(draft_lines, line);) if (!line.empty()) drafts.push_back(line);

    aurocopilot::Decoder decoder(fast_ctx);
    int64_t started = aurocopilot::now_ms();
    const bool warmed = decoder.warm_up(render(templates.get(), system, read(dir / "warm_a.txt"), schema),
                                        render(templates.get(), system, read(dir / "warm_b.txt"), schema), drafts);
    printf("PARITY|WARM_UP|ok=%d|ms=%lld|hybrid=%d\n", warmed, (long long) (aurocopilot::now_ms() - started), llama_model_is_hybrid(model));

    std::vector<fs::path> files;
    for (const auto & entry : fs::directory_iterator(dir / "prompts")) files.push_back(entry.path());
    std::sort(files.begin(), files.end());
    int rows = 0, different = 0, never_reused = 0, control_different = 0, over_limit = 0, state_checks = 0, state_unequal = 0;
    float worst_margin = 0, worst_noise = 0;
    std::vector<int64_t> plain_ms, fast_ms, prompt_ms, output_ms;
    long drafted = 0, accepted = 0;
    for (size_t i = 0; i < files.size(); ++i) {
        if ((int) (i % shards) != shard) continue;
        Tokens tokens;
        if (!aurocopilot::tokenize_prompt(vocab, render(templates.get(), system, read(files[i]), schema), tokens)) return 2;
        std::string expected, got, control;
        Tokens expected_tokens, control_tokens;
        started = aurocopilot::now_ms();
        if (!plain(plain_ctx, vocab, tokens, grammar, max_tokens, expected, expected_tokens)) throw std::runtime_error("plain decode failed");
        plain_ms.push_back(aurocopilot::now_ms() - started);
        aurocopilot::DecodeStats stats;
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(llama_sampler_init_grammar(vocab, grammar.c_str(), "root"), llama_sampler_free);
        started = aurocopilot::now_ms();
        if (!decoder.complete(tokens, sampler.get(), max_tokens, got, stats)) got = "(decode failed)";
        fast_ms.push_back(aurocopilot::now_ms() - started);
        prompt_ms.push_back(stats.prompt_ms);
        output_ms.push_back(stats.output_ms);
        rows += 1;
        drafted += stats.drafted_tokens;
        accepted += stats.accepted_tokens;
        if (stats.reused_tokens == 0) never_reused += 1;
        const bool same = got == expected;
        if (!same) different += 1;
        printf("PARITY|ROW|%s|same=%d|plainMs=%lld|fastMs=%lld|promptMs=%lld|outputMs=%lld|prompt=%d|reused=%d|output=%d|drafted=%d|accepted=%d\n",
               files[i].filename().string().c_str(), same, (long long) plain_ms.back(), (long long) fast_ms.back(), (long long) stats.prompt_ms,
               (long long) stats.output_ms, stats.prompt_tokens, stats.reused_tokens, stats.output_tokens, stats.drafted_tokens, stats.accepted_tokens);
        size_t at = 0;
        if (!same) {
            const float gap = margin(plain_ctx, vocab, tokens, expected_tokens, decoder.last_output(), at);
            worst_margin = std::max(worst_margin, gap);
            if (gap > MAX_MARGIN) over_limit += 1;
            printf("PARITY|DIFFERENT|%s|token=%zu|margin=%.4f\n  plain: %s\n  fast:  %s\n", files[i].filename().string().c_str(), at, gap, expected.c_str(), got.c_str());
        }
        const size_t cut = (size_t) stats.reused_tokens;
        if (cut > 0) {
            if (!plain(plain_ctx, vocab, tokens, grammar, max_tokens, control, control_tokens, cut)) throw std::runtime_error("control decode failed");
            if (control != expected) {
                control_different += 1;
                const float gap = margin(plain_ctx, vocab, tokens, expected_tokens, control_tokens, at);
                printf("PARITY|CONTROL|%s|token=%zu|margin=%.4f|sameAsFast=%d\n", files[i].filename().string().c_str(), at, gap, control == got);
            }
            if (!same || rows % 4 == 1) {
                Tokens copy = tokens;
                auto decode = [&](llama_context * ctx, size_t begin, size_t end) {
                    if (llama_decode(ctx, llama_batch_get_one(copy.data() + begin, (int32_t) (end - begin))) != 0) throw std::runtime_error("state check failed");
                };
                llama_memory_clear(llama_get_memory(plain_ctx), true);
                decode(plain_ctx, 0, copy.size());
                const auto whole = scores(plain_ctx, vocab);
                llama_memory_clear(llama_get_memory(plain_ctx), true);
                decode(plain_ctx, 0, cut);
                std::vector<uint8_t> state(llama_state_seq_get_size(plain_ctx, 0));
                if (llama_state_seq_get_data(plain_ctx, state.data(), state.size(), 0) != state.size()) throw std::runtime_error("state save failed");
                decode(plain_ctx, cut, copy.size());
                const auto direct = scores(plain_ctx, vocab);
                llama_memory_clear(llama_get_memory(plain_ctx), true);
                if (llama_state_seq_set_data(plain_ctx, state.data(), state.size(), 0) == 0) throw std::runtime_error("state restore failed");
                decode(plain_ctx, cut, copy.size());
                state_checks += 1;
                if (scores(plain_ctx, vocab) != direct) state_unequal += 1;
                for (size_t t = 0; t < whole.size(); ++t) worst_noise = std::max(worst_noise, std::fabs(whole[t] - direct[t]));
            }
        }
        fflush(stdout);
    }
    auto median = [](std::vector<int64_t> v) { std::sort(v.begin(), v.end()); return v.empty() ? 0LL : (long long) v[v.size() / 2]; };
    printf("PARITY|SUMMARY|rows=%d|different=%d|neverReused=%d|plainP50=%lld|fastP50=%lld|promptP50=%lld|outputP50=%lld|drafted=%ld|accepted=%ld\n",
           rows, different, never_reused, median(plain_ms), median(fast_ms), median(prompt_ms), median(output_ms), drafted, accepted);
    printf("PARITY|CAUSE|worstMargin=%.4f|overLimit=%d|stateChecks=%d|stateUnequal=%d|worstCutNoise=%.4f|controlDifferent=%d\n", worst_margin,
           over_limit, state_checks, state_unequal, worst_noise, control_different);
    // Zero rows prove nothing, so they are a failure too.
    return rows > 0 && state_checks > 0 && over_limit == 0 && state_unequal == 0 ? 0 : 1;
} catch (const std::exception & e) {
    std::cerr << "decoder_parity: " << e.what() << "\n";
    return 2;
}
