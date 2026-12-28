// The in-app decoder: greedy, grammar-constrained, and the same text as a plain token-by-token decode, sooner.
//
// No JNI and no Android here, so tools/native/decoder_parity.cpp runs this exact code on a CI runner against the
// plain loop it replaced. Three things save time, and none of them may change an answer:
//
// 1. PREFIX REUSE. Every envelope prompt opens with the same ~410 tokens. Their state is saved once and restored,
//    rather than decoded again. A hybrid model (Granite 4.0 H: attention plus Mamba) cannot rewind its recurrent
//    state, so this is a saved copy, never a rewind. Nothing of an earlier turn's own text is in it: the copy is taken
//    at the point where two prompts stop being equal, and is used only when the new prompt starts with those tokens.
// 2. CHECKED DRAFTS. The envelope is mostly fixed text. The tokens that earlier envelopes agree come next are decoded
//    in one batch, and the model's own greedy choice is then read at each position. A draft token is kept only where
//    it IS that choice; at the first difference the state goes back and the model's token is used. A draft is a guess
//    about speed. It never decides anything.
// 3. GRAMMAR SECOND. The best token is checked against the grammar on its own, and the whole vocabulary is filtered
//    only when it fails. The allowed token with the highest score is the same one either way.
//
// Batches of another size can round differently in the last bits, so "the same text" is measured, not assumed.
#pragma once

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <deque>
#include <memory>
#include <string>
#include <vector>

#include "llama.h"

namespace aurocopilot {

using Tokens = std::vector<llama_token>;

struct DecodeStats {
    int prompt_tokens = 0;
    int reused_tokens = 0;
    int output_tokens = 0;
    int drafted_tokens = 0;
    int accepted_tokens = 0;
    int64_t prompt_ms = 0;
    int64_t output_ms = 0;
};

inline int64_t now_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

inline bool tokenize(const llama_vocab * vocab, const std::string & text, bool special, Tokens & out) {
    const int32_t n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, special, special);
    if (n <= 0) return false;
    out.resize(n);
    return llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), out.data(), n, special, special) >= 0;
}

inline bool tokenize_prompt(const llama_vocab * vocab, const std::string & prompt, Tokens & out) {
    if (!tokenize(vocab, prompt, true, out)) return false;
    // A template that writes the opening token itself would otherwise get two.
    const llama_token bos = llama_vocab_bos(vocab);
    if (out.size() >= 2 && out[0] == bos && out[1] == bos) out.erase(out.begin());
    return true;
}

class Decoder {
public:
    Decoder(llama_context * ctx) : ctx_(ctx), model_(llama_get_model(ctx)), vocab_(llama_model_get_vocab(model_)) {
        recurrent_ = llama_model_is_hybrid(model_) || llama_model_is_recurrent(model_);
        // A sliding-window cache may already have dropped what a rollback needs, so such a model is never drafted for.
        can_draft_ = llama_model_n_swa(model_) == 0;
    }

    // Decodes and saves the part [a] and [b] share, and remembers [drafts] as envelopes to guess from.
    bool warm_up(const std::string & a, const std::string & b, const std::vector<std::string> & drafts) {
        for (const auto & draft : drafts) {
            Tokens tokens;
            if (tokenize(vocab_, draft, false, tokens)) remember(tokens);
        }
        Tokens left, right;
        if (!tokenize_prompt(vocab_, a, left) || !tokenize_prompt(vocab_, b, right)) return false;
        const size_t shared = common_prefix(left, right);
        // The last shared token may join differently with a real request's first letters.
        if (shared < MIN_PREFIX + 2) return false;
        llama_memory_clear(memory(), true);
        return decode(left, 0, shared - 2) && save_prefix(left, shared - 2);
    }

    // The model's greedy answer to [prompt]. [grammar] may be null (free text) and stays the caller's.
    bool complete(const Tokens & prompt, llama_sampler * grammar, int max_tokens, std::string & text, DecodeStats & stats) {
        stats = DecodeStats();
        const int64_t started = now_ms();
        if (prompt.empty() || !feed(prompt, grammar != nullptr, stats)) return false;
        const int64_t fed = now_ms();
        stats.prompt_tokens = (int) prompt.size();
        stats.prompt_ms = fed - started;

        Tokens out;
        size_t past = prompt.size();
        int useless_drafts = 0;
        llama_token token;
        if (!choose(-1, grammar, token)) return false;
        while (!llama_vocab_is_eog(vocab_, token) && (int) out.size() < max_tokens) {
            out.push_back(token);
            const size_t room = (size_t) max_tokens - out.size();
            if (room == 0) break;
            Tokens draft;
            if (grammar != nullptr && can_draft_ && useless_drafts < MAX_USELESS_DRAFTS) draft = propose(out, room);
            if (draft.size() < MIN_DRAFT) {
                if (llama_decode(ctx_, llama_batch_get_one(&token, 1)) != 0) return false;
                past += 1;
                kept_batches_.push_back(1);
                if (!choose(-1, grammar, token)) return false;
                continue;
            }

            if (recurrent_ && !save_checkpoint()) return false;
            Tokens batch_tokens = {token};
            batch_tokens.insert(batch_tokens.end(), draft.begin(), draft.end());
            if (!decode_all_logits(batch_tokens, past)) return false;
            size_t accepted = 0;
            while (true) {
                if (!choose((int32_t) accepted, grammar, token)) return false;
                if (accepted == draft.size() || token != draft[accepted]) break;
                out.push_back(token);
                accepted += 1;
            }
            stats.drafted_tokens += (int) draft.size();
            stats.accepted_tokens += (int) accepted;
            useless_drafts = accepted == 0 ? useless_drafts + 1 : 0;
            // An ending needs no rollback: the next prompt clears the memory first.
            if (accepted < draft.size() && !llama_vocab_is_eog(vocab_, token) && !roll_back(batch_tokens, past, accepted + 1)) {
                return false;
            }
            past += 1 + accepted;
            // After an ending the unused draft tokens are still in the state, so they are listed as they were decoded.
            kept_batches_.push_back(llama_vocab_is_eog(vocab_, token) ? batch_tokens.size() : 1 + accepted);
        }
        if (grammar != nullptr && !out.empty() && llama_vocab_is_eog(vocab_, token)) remember(out);
        stats.output_tokens = (int) out.size();
        stats.output_ms = now_ms() - fed;
        text.clear();
        last_output_ = out;
        return append_text(out, text);
    }

    // For the parity check: the tokens of the last answer.
    const Tokens & last_output() const { return last_output_; }
    // For the parity check: the sizes of the batches that make up the model's present state, in order. Rolled-back
    // tokens are not in it. A plain decode of the same tokens in these batches must give exactly the same scores.
    const std::vector<size_t> & kept_batches() const { return kept_batches_; }

private:
    static constexpr size_t MIN_PREFIX = 64;
    static constexpr size_t MIN_DRAFT = 3;
    static constexpr size_t MAX_DRAFT = 24;
    static constexpr size_t MAX_MATCH = 8;
    static constexpr size_t MIN_MATCH = 2;
    static constexpr size_t MAX_REMEMBERED = 32;
    static constexpr int MAX_USELESS_DRAFTS = 2;

    llama_context * ctx_;
    const llama_model * model_;
    const llama_vocab * vocab_;
    bool recurrent_ = false;
    bool can_draft_ = false;
    Tokens prefix_;
    std::vector<uint8_t> prefix_state_;
    Tokens last_prompt_;
    Tokens last_output_;
    std::vector<size_t> kept_batches_;
    std::vector<uint8_t> checkpoint_;
    std::deque<Tokens> remembered_;
    std::vector<llama_token_data> candidates_;

    llama_memory_t memory() const { return llama_get_memory(ctx_); }

    static size_t common_prefix(const Tokens & a, const Tokens & b) {
        const size_t n = std::min(a.size(), b.size());
        size_t i = 0;
        while (i < n && a[i] == b[i]) ++i;
        return i;
    }

    // Decodes tokens [begin, end); only the last one's scores are kept.
    bool decode(const Tokens & tokens, size_t begin, size_t end) {
        if (begin >= end) return false;
        return llama_decode(ctx_, llama_batch_get_one(const_cast<llama_token *>(tokens.data() + begin), (int32_t) (end - begin))) == 0;
    }

    bool decode_all_logits(const Tokens & tokens, size_t position) {
        llama_batch batch = llama_batch_init((int32_t) tokens.size(), 0, 1);
        for (size_t i = 0; i < tokens.size(); ++i) {
            batch.token[i] = tokens[i];
            batch.pos[i] = (llama_pos) (position + i);
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = 1;
        }
        batch.n_tokens = (int32_t) tokens.size();
        const bool ok = llama_decode(ctx_, batch) == 0;
        llama_batch_free(batch);
        return ok;
    }

    bool save_prefix(const Tokens & tokens, size_t length) {
        prefix_.clear();
        prefix_state_.resize(llama_state_seq_get_size(ctx_, 0));
        if (prefix_state_.empty() ||
            llama_state_seq_get_data(ctx_, prefix_state_.data(), prefix_state_.size(), 0) != prefix_state_.size()) {
            prefix_state_.clear();
            return false;
        }
        prefix_.assign(tokens.begin(), tokens.begin() + (long) length);
        return true;
    }

    // Puts [prompt] into the model, from the saved prefix when it starts with it. Only envelope prompts teach the
    // prefix: the chat leg's instructions are another text, and one saved copy is what the memory budget allows.
    bool feed(const Tokens & prompt, bool envelope, DecodeStats & stats) {
        llama_memory_clear(memory(), true);
        kept_batches_.clear();
        size_t start = 0;
        if (!prefix_.empty() && prefix_.size() < prompt.size() && common_prefix(prefix_, prompt) == prefix_.size()) {
            if (llama_state_seq_set_data(ctx_, prefix_state_.data(), prefix_state_.size(), 0) != 0) {
                start = prefix_.size();
            } else {
                prefix_.clear();
                llama_memory_clear(memory(), true);
            }
        }
        stats.reused_tokens = (int) start;
        if (start > 0) kept_batches_.push_back(start);
        if (start == 0 && envelope) {
            const size_t shared = std::min(common_prefix(last_prompt_, prompt), prompt.size() - 1);
            if (shared >= MIN_PREFIX) {
                if (!decode(prompt, 0, shared)) return false;
                save_prefix(prompt, shared);  // a failure costs the next turn its speed, not this one its answer
                start = shared;
                kept_batches_.push_back(shared);
            }
        }
        if (envelope) last_prompt_ = prompt;
        kept_batches_.push_back(prompt.size() - start);
        return decode(prompt, start, prompt.size());
    }

    // The highest-scoring token the grammar allows, which the grammar then moves past.
    bool choose(int32_t index, llama_sampler * grammar, llama_token & chosen) {
        const float * logits = llama_get_logits_ith(ctx_, index);
        if (logits == nullptr) return false;
        const int32_t n = llama_vocab_n_tokens(vocab_);
        chosen = (llama_token) (std::max_element(logits, logits + n) - logits);
        if (grammar == nullptr) return true;
        llama_token_data one = {chosen, logits[chosen], 0.0f};
        llama_token_data_array only = {&one, 1, -1, false};
        llama_sampler_apply(grammar, &only);
        if (one.logit == -INFINITY) {
            candidates_.resize(n);
            for (int32_t i = 0; i < n; ++i) candidates_[i] = {i, logits[i], 0.0f};
            llama_token_data_array all = {candidates_.data(), candidates_.size(), -1, false};
            llama_sampler_apply(grammar, &all);
            float best = -INFINITY;
            for (size_t i = 0; i < all.size; ++i) {
                if (all.data[i].logit > best) {
                    best = all.data[i].logit;
                    chosen = all.data[i].id;
                }
            }
            if (best == -INFINITY) return false;
        }
        if (!llama_vocab_is_eog(vocab_, chosen)) llama_sampler_accept(grammar, chosen);
        return true;
    }

    bool save_checkpoint() {
        checkpoint_.resize(llama_state_seq_get_size_ext(ctx_, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY));
        return !checkpoint_.empty() &&
               llama_state_seq_get_data_ext(ctx_, checkpoint_.data(), checkpoint_.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) ==
                       checkpoint_.size();
    }

    // Leaves only the first [keep] of the tokens decoded at [position]. Recurrent state cannot drop its newest tokens,
    // so it goes back to the checkpoint and the kept ones are decoded again.
    bool roll_back(const Tokens & tokens, size_t position, size_t keep) {
        if (!recurrent_) return llama_memory_seq_rm(memory(), 0, (llama_pos) (position + keep), -1);
        if (llama_state_seq_set_data_ext(ctx_, checkpoint_.data(), checkpoint_.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == 0) {
            return false;
        }
        return llama_memory_seq_rm(memory(), 0, (llama_pos) position, -1) && decode(tokens, 0, keep);
    }

    void remember(const Tokens & envelope) {
        const auto same = std::find(remembered_.begin(), remembered_.end(), envelope);
        if (same != remembered_.end()) remembered_.erase(same);
        remembered_.push_back(envelope);
        if (remembered_.size() > MAX_REMEMBERED) remembered_.pop_front();
    }

    // What comes next in EVERY remembered envelope that matches the longest run of [out]'s last tokens. It stops
    // where they differ, which is where the model has something to decide (the tool, a value).
    Tokens propose(const Tokens & out, size_t room) const {
        size_t longest = 0;
        std::vector<std::pair<const Tokens *, size_t>> matches;
        for (const Tokens & envelope : remembered_) {
            for (size_t next = 1; next < envelope.size(); ++next) {
                const size_t limit = std::min({MAX_MATCH, next, out.size()});
                size_t run = 0;
                while (run < limit && envelope[next - 1 - run] == out[out.size() - 1 - run]) ++run;
                const bool from_the_start = run == out.size() && run == next;
                if (run < longest || (run < MIN_MATCH && !from_the_start)) continue;
                if (run > longest) matches.clear();
                longest = run;
                matches.emplace_back(&envelope, next);
            }
        }
        Tokens draft;
        const size_t limit = std::min(MAX_DRAFT, room);
        while (!matches.empty() && draft.size() < limit) {
            const size_t offset = draft.size();
            const auto & [first, at] = matches.front();
            if (at + offset >= first->size()) break;
            const llama_token token = (*first)[at + offset];
            const bool agreed = std::all_of(matches.begin(), matches.end(), [&](const auto & match) {
                return match.second + offset < match.first->size() && (*match.first)[match.second + offset] == token;
            });
            if (!agreed) break;
            draft.push_back(token);
        }
        return draft;
    }

    bool append_text(const Tokens & tokens, std::string & text) const {
        char piece[256];
        for (const llama_token token : tokens) {
            const int32_t length = llama_token_to_piece(vocab_, token, piece, sizeof(piece), 0, false);
            if (length < 0) return false;
            text.append(piece, (size_t) length);
        }
        return true;
    }
};

}  // namespace aurocopilot
