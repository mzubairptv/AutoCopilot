// Does the app's faster decoder give the same answers as the plain loop it replaced?
//
//   decoder_parity <model.gguf> <prompts dir> <shard> <shards> [threads]
//
// The prompts dir is written by com.aurocopilot.app.eval.DecoderParityPrompts: the app's own system text, schema,
// warm-up requests, drafts and rendered prompts. Each prompt is answered twice, by [plain] (the loop as it was: one
// batch, one token at a time, grammar over the whole vocabulary first) and by aurocopilot::Decoder.
//
// The two can part without a fault: a batch of another size rounds differently, and where the model's best choices are
// close, either may win. What must hold exactly is REPLAY: decoding the prompt and the answer plainly, in the batches the
// decoder says its state is made of, gives bit-for-bit the scores the decoder's own context holds. That covers the saved
// prefix, the drafts and every rollback. The run fails on one unequal score, or on no rows.
//
// (Run 52310838339 used a margin limit of 0.5 instead and failed it on 3 of 9 differences. Cutting the plain loop's own
// prompt in two moved scores by up to 3.9 and gave the same changed answer for 7 of the 9, so a margin cannot tell.)
// CONTROL is kept: how often the plain loop disagrees with itself when only its prompt is cut in two.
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

static bool plain(llama_context * ctx, const llama_vocab * vocab, Tokens tokens, const std::string & grammar, int max_tokens, std::string & out, size_t cut = 0) {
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
    int rows = 0, different = 0, never_reused = 0, controls = 0, control_different = 0, replays = 0, replay_unequal = 0;
    std::vector<int64_t> plain_ms, fast_ms, prompt_ms, output_ms;
    long drafted = 0, accepted = 0;
    for (size_t i = 0; i < files.size(); ++i) {
        if ((int) (i % shards) != shard) continue;
        Tokens tokens;
        if (!aurocopilot::tokenize_prompt(vocab, render(templates.get(), system, read(files[i]), schema), tokens)) return 2;
        std::string expected, got, control;
        started = aurocopilot::now_ms();
        if (!plain(plain_ctx, vocab, tokens, grammar, max_tokens, expected)) throw std::runtime_error("plain decode failed");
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
        printf("PARITY|ROW|%s|same=%d|plainMs=%lld|fastMs=%lld|promptMs=%lld|outputMs=%lld|prompt=%d|reused=%d|output=%d|drafted=%d|accepted=%d\n",
               files[i].filename().string().c_str(), same, (long long) plain_ms.back(), (long long) fast_ms.back(), (long long) stats.prompt_ms,
               (long long) stats.output_ms, stats.prompt_tokens, stats.reused_tokens, stats.output_tokens, stats.drafted_tokens, stats.accepted_tokens);
        if (!same) {
            different += 1;
            printf("PARITY|DIFFERENT|%s\n  plain: %s\n  fast:  %s\n", files[i].filename().string().c_str(), expected.c_str(), got.c_str());
        }
        // The fast context still holds the state after the last batch. One more token, the same in both, reads it out.
        Tokens state = tokens;
        state.insert(state.end(), decoder.last_output().begin(), decoder.last_output().end());
        size_t kept = 0;
        for (const size_t batch : decoder.kept_batches()) kept += batch;
        if (kept <= state.size()) {
            llama_memory_clear(llama_get_memory(plain_ctx), true);
            size_t begin = 0;
            for (const size_t batch : decoder.kept_batches()) {
                if (llama_decode(plain_ctx, llama_batch_get_one(state.data() + begin, (int32_t) batch)) != 0) throw std::runtime_error("replay failed");
                begin += batch;
            }
            llama_token probe = tokens.back();
            if (llama_decode(plain_ctx, llama_batch_get_one(&probe, 1)) != 0 || llama_decode(fast_ctx, llama_batch_get_one(&probe, 1)) != 0) {
                throw std::runtime_error("replay probe failed");
            }
            replays += 1;
            if (scores(plain_ctx, vocab) != scores(fast_ctx, vocab)) {
                replay_unequal += 1;
                printf("PARITY|REPLAY_UNEQUAL|%s|batches=%zu\n", files[i].filename().string().c_str(), decoder.kept_batches().size());
            }
        }
        const size_t cut = (size_t) stats.reused_tokens;
        if (cut > 0 && rows % 2 == 1) {
            if (!plain(plain_ctx, vocab, tokens, grammar, max_tokens, control, cut)) throw std::runtime_error("control decode failed");
            controls += 1;
            if (control != expected) control_different += 1;
        }
    }
    auto median = [](std::vector<int64_t> v) { std::sort(v.begin(), v.end()); return v.empty() ? 0LL : (long long) v[v.size() / 2]; };
    printf("PARITY|SUMMARY|rows=%d|different=%d|neverReused=%d|plainP50=%lld|fastP50=%lld|promptP50=%lld|outputP50=%lld|drafted=%ld|accepted=%ld\n",
           rows, different, never_reused, median(plain_ms), median(fast_ms), median(prompt_ms), median(output_ms), drafted, accepted);
    printf("PARITY|CAUSE|replays=%d|replayUnequal=%d|controls=%d|controlDifferent=%d\n", replays, replay_unequal, controls, control_different);
    // Too few replays prove nothing, so they are a failure too.
    return rows > 0 && replays * 2 >= rows && replay_unequal == 0 ? 0 : 1;
} catch (const std::exception & e) {
    std::cerr << "decoder_parity: " << e.what() << "\n";
    return 2;
}
