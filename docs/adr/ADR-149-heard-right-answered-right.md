# ADR-149 — Two questions heard right, now answered right

**Status:** accepted 2026-11-22. The owner asked for it first in the order "1 first then 2 then 3 then 4" (item 1: find
out why two correctly heard questions got the wrong answer). **Kind:** ADR, amending ADR-107 D5 (the explanation-question
rule). No ACR: freeze §6 freezes that the RAG pipeline has a rerank step, not how the baseline reranker scores (Phase 0.4
keeps the reranker `OPEN — MODEL BENCHMARK`); no module edge, import, wire type, tool, policy or permission changes.

## Problem

ADR-147's `asr_scan` run <https://github.com/mzubairptv/AutoCopilot/actions/runs/44873110562> (small-q5_1) failed four
clean clips; two of them were heard almost exactly and failed after the recognizer. Both reproduce on the host by sending
the exact transcripts through the real composition root, with the model forced to the measured state read:

| Clip | Heard | Before |
|---|---|---|
| `ur-q-offline` | "کیا یہ انٹرنٹ کے بغیر کام کرتا ہے؟" (CER 0.04; 0.00 at 15 dB) | a vehicle-state readout: not an explanation question under ADR-107 D5 (a yes/no question), so the model's state read answered it. English "Does it work without internet?" did the same. |
| `mix-q-idle` | "How is the idle time calculated?" | cited "What AuroCopilot can do" instead of trip metrics; without "the" it was right |

## Decisions

- **D1 — The baseline reranker covers content terms, not function words.** `QueryCoverageReranker` scores coverage and
  proximity over `FillerStrippingQueryRewriter.contentTerms(query)` — the existing frozen filler set, used unchanged — and
  falls back to every token when only filler remains. The set's own rule is that a function word "says nothing about
  relevance"; corrective retrieval and the knowledge leg's citation gate already scored with it. No weight moves.
- **D2 — The bundle's index page is never cited** (`AuroCopilotGraph.describeSection`, OKF type `index`). It says how the
  knowledge base is organised, nothing about the car or the app. Once "can" and "you" stopped counting, "can you open the
  sunroof" was cited from it on the word "Open" (Open Knowledge Format) instead of keeping the unsupported reply — the
  full gate caught this (`KnowledgeTurnWiringTest`). **Cited, not retrieved:** the page can still reach the agent graph and the
  model's context through `RagKnowledgeSourceAdapter`; only the knowledge turn's citation skips it. A meta question
  ("what does your knowledge base cover?") no longer quotes it and abstains or cites another page. The rule sits in the
  composition root's chunk-to-citation lookup; a citable-category rule in the leg, or a flag on the chunk in `:rag`,
  would be the better home if more page types need it (guardian, second pass).
- **D3 — ADR-107 D5 is amended: questions about working offline are explanation questions.** English "does it/this
  work", "will it work", "can it work"; the words "offline", "internet", "انٹرنیٹ", "انٹرنٹ" (both spellings the
  recognizer writes) and "آف لائن". The exclusions are unchanged and still come first: a digit, a command word or a
  live-state marker disqualifies the utterance, the leg holds no tool, and only a grounded answer is taken. Urdu and Roman
  Urdu "کام کرتا ہے / kaam karta hai" are **not** added on their own: they have any subject ("کیا اے سی کام کرتا ہے؟"
  asks whether the AC works), so they would have sent questions about the car's parts to the documents (guardian F3).
- **D4 — One English sentence added to `knowledge/okf/app/offline-and-privacy.md`:** "AuroCopilot works without the
  internet." It restates the sentence before it ("needs no internet connection") and claims nothing new; the Urdu section
  already had the equivalent. Bundle regenerated (`OKF_REGENERATE=1`, `ShippedKnowledgeBundleTest`).

## Honesty about the measurement

- Both fixes come from these two clips' failures, so the next `asr_scan` result for `ur-q-offline` and `mix-q-idle` is
  weaker evidence than a clip the change never saw. `eval/audio-holdout/` has no offline or idle-time question today.
- The English sentence (D4) was written so a plain English question clears the knowledge leg's lexical coverage gate
  (content terms "work, without, internet": 1 of 3 matched before, 2 of 3 after; there is no stemming). It is not in the
  spoken corpus. The Urdu sentence "آرو کوپائلٹ انٹرنیٹ کے بغیر کام کرتا ہے۔" nearly repeats clip `ur-q-offline` and has
  been in the corpus since the commit that created it (343cba5); that existing overlap is disclosed here.
- **The RAG matrix moved, on one dataset.** `RagEmbeddingAndRerankerMatrixTest`'s printed table (k = 3), before → after:

  | Dataset | Row | recall@3 | prec@3 | MRR | nDCG@3 |
  |---|---|---|---|---|---|
  | sprint9 fixtures | every row | unchanged (1.000 / 0.278 / 0.833 / 0.833) | | | |
  | sprint23 paraphrase | hybrid+reranker, hash | 0.333 → 0.167 | 0.389 → 0.333 | 0.167 → 0.000 | 0.167 → 0.000 |
  | sprint23 paraphrase | hybrid+reranker, term-vector | 0.500 → 0.333 | 0.444 → 0.389 | 0.222 → 0.056 | 0.272 → 0.105 |

  The paraphrase set shares **no content term** between a query and its target by construction, so the old reranker's
  gain there came from function words alone; after D1 the reranker is neutral on it (equal to hybrid without it). This is
  recorded as a measured change, not called an improvement. No pinned assertion depends on these values. Urdu-script
  function words (`UrduQueryBridge`) are still counted by the reranker; widening the set is left to a measured change.

## Proofs

- Host, through the real composition root (model forced to the state read): both `ur-q-offline` spellings and English
  answered from `app/offline-and-privacy`; "How is the idle time calculated?" from `analytics/trip-metrics`, the same as
  without "the"; "کیا اے سی کام کرتا ہے؟", "AC kaam karta hai?" and "does the fan work?" not answered from documents.
- Tests: `ExplanationRoutingTest` +3 (the heard questions; the offline words never take a command; a part working is not
  an offline question), `QueryCoverageRerankerTest` +1 (a filler word does not change the ranking). Falsified: with D1
  reverted, 1 `:rag` and 1 `:app` test fail.
- Gates, 2026-11-22: `./gradlew test --rerun-tasks --no-build-cache --continue` **2587 tests, 0 failed, 3 skipped**;
  `:app:run` 16/16; `:aaos-shell:assembleDebug` built; `verify-setup.sh` PASS; `git diff --check` clean. (A stopped
  background build left an empty Gradle build-cache entry for `:rag`; the gate ran without the cache.)
- Guardian: CLEAR TO PROCEED (F3 fixed by D3's wording; F5, F8 done; F2, F6 recorded above). Second, focused pass over
  D2 and the F3 fix: CLEAR TO PROCEED; the matrix change needs recording, not the owner's decision.

## CI result (2026-11-22)

`asr_scan` run <https://github.com/mzubairptv/AutoCopilot/actions/runs/45036580162> at `3aea11c`, small-q5_1, all three
jobs green: `ur-q-offline` and `mix-q-idle` **PASS** clean and at 15 dB. Task success **17/19 clean** (ADR-147's run:
15/19) and 17/19 at 15 dB (16/19); Urdu script 6/7 clean and 7/7 at 15 dB; Roman Urdu 3/3; wrong actions 0. Still
failing, all recognizer spelling: `ur-q-idle` clean ("عیدل طیم", ain and toe for alif and te — it passes at 15 dB, where
it is heard "آیدل ٹائم"), `mix-q-score` both ("ڈائیونگ", "کلکیالٹ") and `mix-cmd-fan` at 15 dB ("فن سپیٹ ٹین"). These
are the fine-tuning notebook's job (ADR-148). As stated above, these two clips are weaker evidence than unseen ones.

## Not claimed

No device run of this change yet. Other phrasings of an offline
question ("will it need data", "kya net chahiye") are not covered.
