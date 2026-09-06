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
| SLM | compact local LLMs (llama.cpp-class / LiteRT-LM / ONNX-class) | port: `LocalModelProvider` (spec §12); structured-envelope contract pinned | OPEN — MODEL BENCHMARK (env C) |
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
