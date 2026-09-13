# Model Selection Scorecard (Sprint 9 framework)

- **Status:** FRAMEWORK — no model is selected.
- **Introduced by:** Sprint 9 execution (roadmap §27; Phase 0.6 §28 `OPEN — MODEL BENCHMARK`; rule §30.7 "never select a production model without benchmarking").
- **Environment reality:** every candidate row requires an engine binding that does not exist yet (`OnDeviceSlmProvider` is a fail-closed shell; ASR/TTS/VAD/embeddings sit behind unbound provider ports). Real-model benchmarks need benchmark environments B (AAOS emulator) / C (host research) of Phase 0.6 §3, which arrive with the app/AAOS phase. This scorecard fixes the CRITERIA and the ENGINE-INDEPENDENT evidence so the moment a binding exists, the numbers have a home.

## Scoring criteria (per candidate family)

| Criterion | Kind | Where the evidence comes from |
|---|---|---|
| Interface fit | deterministic | the provider port each family binds (spec §12 / Part 24) |
| License compatibility | deterministic | vendor license text — **hard selection constraint** (recorded, never waived) |
| Packaging (on-device, offline, ARM64) | hardware/app | Phase 0.6 §12 on-device feasibility — later phase |
| Task accuracy | model benchmark | Phase 0.6 §4–§7 (SLM), §13–§14 (ASR/Roman Urdu), §15 (TTS) — env B/C |
| Latency / memory | model benchmark | Phase 0.6 §16/§17/§21 — env B/C/D; §17 budgets stay `TARGET — NOT MEASURED` |

## Candidate registry

| Family | Candidates on record | Engine-independent evidence today | Benchmark rows |
|---|---|---|---|
| SLM | compact local LLMs (llama.cpp-class / LiteRT-LM / ONNX-class) | port: `LocalModelProvider` (spec §12); structured-envelope contract pinned; **Sprint 15: real binding exists (ADR-028)**; **ADR-030: the bound model was swapped to `gemma-2-2b-it` Q4_K_M** | E2B-it row MEASURED (Sprint 15, env C) — retained as historical evidence; `gemma-2-2b-it` is BOUND but **NOT YET BENCHMARKED**; production selection still OPEN — MODEL BENCHMARK |
| Embeddings | on-device embedding models | port: `EmbeddingProvider` (`:rag`); `HashingEmbeddingProvider` = fixture only | OPEN — MODEL BENCHMARK |
| Reranker | — | port: `Reranker` (`:rag`); length-heuristic fixture only | OPEN — MODEL BENCHMARK |
| ASR | sherpa-onnx-class streaming ASR; MMS flagged **CC-BY-NC — license constraint recorded** | port: `StreamingAsrProvider` (`:voice`, spec §12) | OPEN — MODEL BENCHMARK (env B/C) |
| TTS | — | port: `TtsProvider` (`:voice`, spec §12) | OPEN — MODEL BENCHMARK |
| VAD / wake word | — | ports: `VoiceActivityDetector`, `WakeWordDetector` (`:voice`) | OPEN — MODEL BENCHMARK |

## Fixture-baseline rows the sprint produced (informational — NOT candidate evidence)

| Family | Fixture-baseline result | Meaning |
|---|---|---|
| Hybrid retrieval configs | §8 metrics over frozen fixture corpus (see `EVALUATION_INDEX.md`) | harness works, deterministic; hash embedder ⇒ lexical≈vector≈hybrid on fixtures |
| Reranker (length heuristic) | §8: reranked config scored LOWER than unreranked on fixtures | length is not relevance — real rerankers require real embeddings |
| Orchestration | graph vs direct on fixtures: graph ≈ +18µs mean overhead | the §11 harness measures the machinery cost real models will sit on |

## Decision rule

No row below is a selection. A candidate is selected only when: (1) it has passed its family's benchmark on environments B/C with frozen datasets (§22), (2) license/packaging constraints are satisfied, and (3) the result is recorded here with its dataset version and date. Until then the selection cell reads **OPEN — MODEL BENCHMARK**.

## Sprint 15 (ADR-028): first live SLM row — base `gemma-3n-E2B-it`

- **Binding:** base (not SFT) `gemma-3n-E2B-it` at the `LocalModelProvider` port via
  `OnDeviceLlmInference` → llama.cpp `llama-server` on localhost (dev/eval rung, env C).
  See `docs/adr/ADR-028-sprint-15-real-slm-gemma3n-binding.md`.
- **Scoring:** decoder-rule-strict — an envelope is correct only if `SlmOutputDecoder`
  accepts it AND the L5 validator accepts the resulting intent; no partial credit, no repair.
- **Results (first live run, 2026-09-12, this machine):** harness
  `com.aurocopilot.app.eval.RealSlmEvalMainKt` over llama.cpp b10930 `llama-server` (CPU,
  port 8081), model `gemma-3n-E2B-it-Q4_K_M.gguf` sha256-verified `4eff1cf8…`; prompt =
  `SlmPromptRenderer` + ADR-028 preamble **iteration 2** (frozen catalog named in the
  preamble) + llama-server `json_schema` grammar on the envelope shape; report at
  `build/eval/slm_base_e2b_it_eval.json`.

| Metric | Result |
|---|---|
| Decode validity (PARSED, decoder-rule-strict) | **13/13 (100%)** |
| L5 IntentValidator acceptance | **13/13 (100%)** |
| Tool selection (11 rows with an expected tool) | **10/11 (91%)** — miss: "what is the hvac state" → `get_vehicle_state` (sibling read tool) |
| Honest refusal (2 unsupported/ambiguous rows → `requestedTool: null`) | **0/2** — base model routes them to `get_vehicle_capabilities` instead of refusing |
| Registers (EN / ROMAN_UR / UR_SCRIPT / MIXED parse rates) | 5/5, 3/3, 3/3, 2/2 |
| Latency (CPU-only host) | p50 **25.1 s**, max 53.5 s per turn |

**Honest reading:** format compliance and slot integrity are SOLVED at this prompt+grammar
configuration (the envelope contract is learnable by the base model — the §35 SFT premise
holds). The open quality gaps are (a) **refusal behavior**: the base model never returns
`requestedTool: null` — unsupported/ambiguous requests get a plausible-but-wrong sibling
read tool; this is precisely the §35.1 unsupported-family training target, and it is the
strongest argument FOR resuming the paused SFT track; (b) **fine tool routing** between
sibling read tools (hvac-state vs vehicle-state); (c) latency — CPU-only dev-host number,
not a device claim; in-vehicle feasibility needs the emulator/device rung (grammar-constrained
decoding dominates the budget).

- **Status:** MEASURED — BASE E2B-it (Sprint 15, env C). Production selection remains OPEN —
  this row is the first candidate's evidence slot, not a verdict; other candidates
  (Phi / Qwen / Llama-class, SFT-tuned E2B) may be measured on the same harness.

### §28 demo on the real model (Sprint 15, same rung, 2026-09-12)

The 16-scenario Final Demo Scenario Set ran LIVE against the same binding
(`-Daaos.demo.slm=llama-server`, base E2B-it, prompt iteration 2): **14/16 PASSED**.
Verified SETs landed through the full freeze-§8 chain in EN, ROMAN_UR and UR_SCRIPT
(scenario 3's Urdu-script utterance produced the Urdu-script success wording), the
contextual follow-up ("make it 24") resolved via conversation context and verified at 24.0,
permission denial audited a DENY, the injected vehicle misapply produced MISMATCH with no
success claim, the voice scenario executed a verified SET with correct barge-in events, and
RAG/preference/multi-source/offline scenarios all passed — offline being structural, the
model being a localhost process.

The two failures are scenarios 7 (unsupported) and 11 (ambiguous) — precisely the eval's
**0/2 honest-refusal** row: the base model routed both to a harmless read tool instead of
`requestedTool: null`, the chain executed a verified READ (vehicle state untouched — the
fail-safe direction held). No architectural failure; a pure model-quality gap, and the
concrete target for resuming the paused SFT track (ADR-024's unsupported family).

## ADR-030: the bound model is now `gemma-2-2b-it` Q4_K_M — **NOT YET BENCHMARKED**

- **Change:** the binding's reference model swapped from `gemma-3n-E2B-it` Q4_K_M
  (~2.79 GB, sha256 `4eff1cf8…`) to `gemma-2-2b-it` Q4_K_M (**~1.59 GB**, sha256
  `e0aee85060f168f0…`). Roughly half the footprint — which matters for the device rung on
  memory-constrained hosts and for the eventual on-device packaging criterion.
- **Artifact:** `lmstudio-community/gemma-2-2b-it-GGUF` / `gemma-2-2b-it-Q4_K_M.gguf`
  (1,708,582,752 bytes). All three of the repo's fetchers pin that size and sha256.
- **What changed in code:** `LlamaServerInference.MODEL_ID` — the only model-specific
  constant. The chat template still comes from the GGUF itself, so the swap does not touch
  the engine, the prompt preamble, the grammar, the decoder, or any wire shape. The eval
  report filename is now model-derived (`slm_eval_<model>.json`) so a swap can never
  overwrite another model's numbers.
- **What did NOT happen: the benchmark.** **No numbers exist for `gemma-2-2b-it`.** This is
  a *binding* change, not a selection — roadmap §30.7 ("never select a production model
  without benchmarking") is untouched, and the selection cell above still reads OPEN.
- **To fill this row:** `py tools/eval/download_eval_model.py`, then
  `llama-server -m gemma-2-2b-it-Q4_K_M.gguf --port 8080`, then
  `RealSlmEvalMainKt --base-url=http://127.0.0.1:8080 --reports-dir=build/eval`. It writes
  `build/eval/slm_eval_gemma-2-2b-it.json` with full provenance. Paste the decoder-validity,
  L5, tool-selection, honest-refusal, per-register and latency numbers here — dated, with
  the environment recorded, exactly as the Sprint 15 section above does.
- **Expected, and worth watching:** the Sprint 15 E2B run scored 13/13 decode validity and
  13/13 L5 but **0/2 honest refusal** and 10/11 tool selection. A 2B-class model may hold
  format compliance (the envelope is grammar-constrained and learnable) while doing worse on
  fine tool routing and refusal. If it does, that is a finding, not a failure — record it
  as-is.
- **Consequence for the paused SFT track (ADR-024):** that track's corpus, notebooks and
  NaN-loss diagnosis are all built on **Gemma 3n**. With the bound model now Gemma 2 2B, the
  SFT track is aimed at a base the runtime no longer uses. This is recorded, not resolved —
  resuming SFT needs a human decision about which base to target.
