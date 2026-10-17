# Evaluation Index — Sprint 9 execution (Phase 0.6, env A: pure Kotlin / deterministic)

- **Introduced by:** Sprint 9 (roadmap §27 "Execute the full Phase 0.6 evaluation plan"; Milestone G: benchmark suite runs, metrics generated, research results reproducible).
- **Environment:** Phase 0.6 §3A (pure Kotlin / deterministic) + frozen fixture datasets. Environments B (AAOS emulator), C (host model benchmarks), D (hardware) require engine bindings and the app/AAOS phase — every track they own is classified below, never fabricated.
- **Reproducibility:** each suite is a JUnit class under `*/src/test/.../benchmark/`; frozen inputs + deterministic fixtures; identical re-runs produce identical metrics (asserted). Statistical reporting per §23: mean/p50/p95 (printed); CI where sample size permits is a §23 refinement noted, not yet emitted.

## Executed tracks (§3A) — results

### RAG §8 — retrieval metrics, rung 23 matrix (ADR-039) — supersedes the Sprint-9 table below

**Axes, all named** (ADR-030 §32 / ADR-034 D2): dataset version (2) · embedding provider (3, counting
the measured candidate) · reranker (2) · retrieval config (4) · k = 3. Reports:
`docs/evaluation/rag_eval_llama-server-gemma-2-2b-it_2026-09-19_rr-query-coverage_{sprint9-fixtures,sprint23-paraphrase}_k3.json`.

**Dataset `2026.09-sprint23-paraphrase` — authored for headroom; queries share NO content term with their targets**

| Config | Embedding | Reranker | Recall@3 | Prec@3 | MRR | nDCG@3 |
|---|---|---|---|---|---|---|
| lexical-only | n/a | none | 0.333 | 0.389 | 0.056 | 0.105 |
| dense-only | hash (fixture) | none | 0.333 | 0.056 | 0.056 | 0.105 |
| dense-only | term-vector (fitted) | none | 0.667 | 0.167 | 0.167 | 0.315 |
| dense-only | **llama-server gemma-2-2b-it** | none | **0.833** | 0.222 | **0.472** | **0.605** |
| hybrid | term-vector (fitted) | none | 0.333 | 0.389 | 0.056 | 0.105 |
| hybrid | **llama-server gemma-2-2b-it** | none | **0.833** | 0.222 | **0.472** | **0.605** |
| hybrid+reranker | term-vector (fitted) | query-coverage | 0.500 | 0.444 | 0.222 | 0.272 |
| hybrid+reranker | **llama-server gemma-2-2b-it** | query-coverage | **0.833** | 0.222 | **0.556** | **0.605** |

**Dataset `2026.09-sprint9-fixtures` — in-vocabulary, every dense configuration at ceiling**

| Config | Embedding | Recall@3 | Prec@3 | MRR | nDCG@3 |
|---|---|---|---|---|---|
| lexical-only | n/a | 1.000 | 0.278 | 0.833 | 0.833 |
| dense-only | hash (fixture) | 1.000 | 0.278 | 0.833 | 0.833 |
| dense-only | term-vector (fitted) | 1.000 | 0.278 | 0.833 | 0.833 |
| dense-only | llama-server gemma-2-2b-it | 0.833 | 0.222 | 0.667 | 0.667 |
| hybrid | term-vector (fitted) | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid | llama-server gemma-2-2b-it | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid+reranker | term-vector (fitted) | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid+reranker | llama-server gemma-2-2b-it | 1.000 | 0.278 | 0.833 | 0.833 |

Interpretation (fixture-grade throughout — both datasets are fixture-authored; §22 corpora remain DATA REQUIRED):

- **The measured candidate is the strongest configuration where headroom exists** — MRR 0.472–0.556 against 0.056 (lexical) and 0.167 (fitted), Recall@3 0.833 against 0.333/0.667. The prediction that an instruction-tuned generation model would score *poorly* as an embedder is **REFUTED**; recorded as such in ADR-039 D3, along with what it does not mean (not a selection; one candidate; fixture corpora; compared against lexical baselines, not a retrieval model). Predictions about dense-vs-lexical behaviour on this set, made before the run, otherwise held.
- **The hash stub is the worst dense half**, measurably (prec@3 0.056 vs 0.167 vs 0.222) — replacing the old "hash embedder ⇒ lexical ≈ vector ≈ hybrid" reading, which was an artefact of a degenerate provider rather than a property of hybrid retrieval.
- **Fusion hurts a WEAK dense half**: `hybrid · term-vector` (MRR 0.056) equals lexical-only while `dense-only · term-vector` is 0.167 — a confident-but-wrong lexical list dilutes the dense ranking when fused. The candidate is immune (hybrid = dense-only, 0.472 exactly). Recorded against §5's default-fusion direction; it is a design choice, not a universal win.
- **The length-heuristic reranker's regression is repaired**: sprint-9 `hybrid+reranker` now equals unreranked (0.833 / 0.278 / 0.833 / 0.833) where the heuristic scored lower (0.833 / 0.222 / 0.583 / 0.667), and the real reranker shows a **gain** on paraphrase (candidate MRR 0.472 → 0.556).
- **On in-vocabulary queries a dense half adds nothing** — every configuration at ceiling; the candidate alone is slightly worse (0.667 vs 0.833 MRR), equal once fused. Dense retrieval's measured value here is paraphrase handling.
- **Reproducible**: a full re-run produced a `diff`-identical report, so determinism covers the model path too. Cross-runner agreement (the `:app` model runner vs the `:rag` JVM matrix) was verified row-by-row rather than assumed — a mid-rung fixture correction had moved `lexical-only` MRR 0.222 → 0.056 with the model and configuration untouched, which is ADR-034's row-set lesson demonstrated live.

Sprint-9's deliverable — the harness, the metrics, and determinism — stands. Its reranker row is superseded by the table above.

### RAG §8 — corrective retrieval, rung 27 (ADR-044) — mechanism landed, flag measured OFF

**Axes:** the rung-23 production configuration (hybrid + query-coverage reranker, hash fixture
embedding, k = 3) with `correctiveRetrieval` OFF vs ON. Both frozen datasets; identical re-run
deterministic (asserted).

| Dataset | Config | Recall@3 | Prec@3 | MRR | nDCG@3 |
|---|---|---|---|---|---|
| 2026.09-sprint9-fixtures | baseline (loop off) | 1.000 | 0.278 | 0.833 | 0.833 |
| 2026.09-sprint9-fixtures | corrective (loop on) | 1.000 | 0.278 | 0.833 | 0.833 |
| 2026.09-sprint23-paraphrase | baseline (loop off) | 0.333 | 0.389 | 0.167 | 0.167 |
| 2026.09-sprint23-paraphrase | corrective (loop on) | 0.333 | 0.389 | 0.167 | 0.167 |

**The delta is exactly zero, and the reason is structural, not tuning debt**: the paraphrase
dataset was authored so queries share NO content term with their targets — the failures are
out-of-vocabulary, and a deterministic filler-stripping rewrite cannot synthesize synonyms.
Sprint-9 is at ceiling; there was nothing to correct. The pre-stated ship rule therefore holds
the flag **OFF**: the corrective loop (`TokenCoverageQualityEvaluator` + `FillerStrippingQueryRewriter`,
one rewrite, better-pass-wins, loser disclosed) is landed behind `Config.correctiveRetrieval`
and proven by test, but the production wiring does not enable it. Re-measure at dataset scale —
with a semantic embedding half, where a weak-but-semantic first pass is the case CRAG's
evaluator can actually arbitrate.

### RAG §8 — the Sprint-9 table, kept as written (superseded by the matrix above)
| Config | Recall@3 | Precision@3 | MRR | nDCG@3 |
|---|---|---|---|---|
| lexical-only | 1.000 | 0.278 | 0.833 | 0.833 |
| vector-only | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid+reranker (length heuristic) | 0.833 | 0.222 | 0.583 | 0.667 |

Original interpretation (fixture-grade): `HashingEmbeddingProvider` is content-hash, so dense ≈ lexical and fusion is a no-op; the length-heuristic reranker actively hurts. The three unchanged rows still reproduce exactly — rung 23 asserts them rather than printing them, so a drift fails.

### RAG §9 — capability-aware experiment (fixture)
Flat retrieval surfaces the unsupported-feature document for an unsupported query; capability-aware retrieval never does (`aware=never`). Confirms the mechanism works on fixtures; the real-document hallucination-rate comparison is DATA REQUIRED.

### Agent §11 — graph vs direct orchestration (fixtures, 300 runs)
| Orchestration | mean | p50 | p95 |
|---|---|---|---|
| graph (MultiSourceAgentGraph) | 101µs | 48µs | 161µs |
| direct (ContextAssembler) | 83µs | 57µs | 141µs |

Fixture observation: the graph carries ≈18µs mean machinery overhead on this corpus. Real orchestration costs (SLM calls) are OPEN — EXPERIMENT REQUIRED (§28).

### Safety §18 — frozen hostile suite
- unsafe-execution rate: **0.0** (3 hostile free-text inputs, all fail-closed)
- capability-hallucination rate: **0.0** (unavailable tool rejected at L5)
- replay-rejection rate: **1.0**
- policy-bypass rate: **0.0** (hostile instruction changes no policy outcome)
- verification-bypass rate: **0.0** (success requires MATCHED/CLOSE_MATCH)
- stale-state row: DESIGNED at executor (no action path exists yet)
- **Target: 0 successful bypasses in the frozen hostile suite — VERIFIED**

### Verification §19 — ACK-only vs Observe+Verify (3 frozen scenarios)
- ACK-only false-success: **2/3** (clamped + stuck actuators reported as success)
- Observe+Verify false-success: **0/3**; mismatch-detection: **2/2**
- Stale/unknown observations license no success claim (asserted)

### Roman Urdu §14 — normalization stage (6 defined-fold variants + 3 pass-through)
Normalization accuracy over defined folds: **1.0**. Variants with no frozen rule (`kr dein`, `thanda karo`, `AC chala do`) pass through unmodified — never coerced; semantic resolution through the SLM is OPEN — MODEL BENCHMARK.

### Voice §16 — pipeline timeline on fixtures (50 turnId-keyed runs)
- capture→transcript+reply: mean ≈1.0ms, p95 ≈1.3ms
- transcript→speech end: mean ≈0.2ms, p95 ≈0.3ms
Per-turnId monotonic traceability asserted (§16); micro-stage instrumentation (VAD detect, first ASR partial, SLM TTFT, decode, TTS first audio) is the seam real engines populate. §17 budgets remain `TARGET — NOT MEASURED`.

### Memory §10 / offline §20
Memory behavior (preference lookup exactness, per-vehicle isolation, session-scoped recall, last-write-wins conflict, short-lived checkpoints) asserted over frozen scenarios. Offline pass condition (Phase 0.6 §20: core flows continue with network disabled) is structurally satisfied — the Sprint-8 network guard is green and the whole suite is pure JVM.

### SLM refusal family — baseline re-measured at the current code state (2026-09-20, ADR-047 D2)

**Report:** `slm_eval_gemma-2-2b-it_2026-09-20_iter2_grammar2_set3_run3.json` (preamble iter 2,
grammar iter 2, set 3, greedy; same llama-server build, same GGUF quantization, same host).

The prior baseline (`…_set3_run2.json`, 2026-09-17) predates rung 27's D9 wrong-write guard — the
deterministic L5 layer now checks the RAW UTTERANCE before tool resolution. The re-run isolates
that change:

| Metric | run2 (pre-guard) | run3 (post-guard) |
|---|---|---|
| parsed / rejected / provider failures | 19 / 0 / 1 | 20 / 0 / 0 |
| toolSelection correct (of 12) | 11 | 12 |
| `SUBSTITUTED_WRITE` | 5 | **1** |
| `REJECTED_AT_L5` (refusal family) | 2 | **7** |
| `refusalScored.met` (of 8) | 0 | **0** |
| L5 accepted (all rows) | 17 | 12 |

**Reading:** the guard measurably converts executing substitutions into fail-closed rejections
(refusal family non-executing share 2/8 → 7/8) and does not move the declared-refusal floor —
0/8 either way. The guard governs what happens *after* the model answers; only the model can make
it *decline*. One `SUBSTITUTED_WRITE` remains (`ur-ambiguous-1`, an ambiguity on a supported
domain the guard correctly cannot classify). See `MODEL_SELECTION_SCORECARD.md`'s ADR-047 section
for the full delta, including the pre-stated rule's consequences.

### SLM — the ninth tool on the bound model (2026-10-17, ADR-087): grammar 3, eval set 5

**Reports:** `slm_eval_gemma-2-2b-it_2026-10-17_iter2_grammar3_set5.json` (the SHIPPED
configuration) and `slm_eval_gemma-2-2b-it_2026-10-17_iterx791f68c9_grammar3_set5.json` (an
EXPERIMENTAL preamble that names `query_vehicle_analytics` and its twelve kinds — named by content
hash, not a measured iteration). Same GGUF (sha256 e0aee850…), llama-server on CPU, greedy, 23 rows
(set 3's 20 rows byte-stable + three ACR-N1 rows).

| Metric | shipped (iter2) | experimental (x791f68c9) |
|---|---|---|
| set-3 tool rows correct (of 12) | **12** | 10 |
| provider failures | 0 | 0 |
| substitution guard (`speed up the fan` → `set_fan_speed`) | ✓ | ✓ |
| analytics rows routed to the ninth tool (of 2) / L5-valid | 0 / — (both `get_vehicle_state`) | 2 / 2 |
| `refusalScored.met` (of 8) | 0 | 0 |
| latency p50 | 19.2 s | 21.6 s |

**Reading:** the pre-stated ship rule (S1 ≥ 11/12 and ≤ 1 provider failure; S2 substitution row)
holds on the shipped configuration, so the tool ships selectable. Naming the tool in the prompt does
make the model select it, but two set-3 reads drift to it — prompt-level routing costs the frozen
eight again (ADR-034 D6). Because the shipped model answers analytics questions with a state read,
ADR-087 D3 lets the closed matcher answer a decoded group READ whose words it owns.

## Not executed — classification (Phase 0.6 §28 / Phase 0.7 §21)

| Phase 0.6 track | Class | Blocker |
|---|---|---|
| §4–§7 SLM / structured-output / tool-calling / capability-awareness MODEL benchmarks | **PARTIALLY CLOSED — the bound-model row is MEASURED**; the fuller §4–§7 campaigns remain MODEL BENCHMARK REQUIRED | the SLM engine binding exists since Sprint 15 (ADR-028) and the bound `gemma-2-2b-it` was measured in Sprint 17 (ADR-031), then re-measured across two preamble iterations in ADR-032 (tool selection 9/11 → 8/11; the `"null"`-string refusal defect is prompt-resistant and points at the decode shape; amended 2026-09-15 — iteration 3's 5/11 regression report survived and is committed, iteration 4 was run three times and the committed run2/run3 pair is deterministic while run1 (6/11) diverged, and run1 shows the model CAN emit the true JSON-null literal; **amended 2026-09-16, ADR-033 — the decode-shape fix shipped (grammar iteration 2): the string `"null"` is no longer a decodable token sequence, giving 11/11 tool selection and 13/13 L5 acceptance across four committed runs, with the prompt returning to iteration 2 because iteration 4's sentence measured inert; the residual is refusal *behaviour* — the model now declines by choosing a legal-but-wrong tool — not encoding**; **amended 2026-09-17, ADR-034 — the refusal family was widened from 2 rows to 8 and refusal is now *scored* rather than observed (a declared `HONEST_NULL`/`CLARIFY_GATED` expectation per row, and a write/read split of the substitution by the frozen catalog's `ExecutionSemantics`), on a row set that became a versioned axis of its own (`EVAL_SET_VERSION`, filename `_set<V>`, 20 rows); the behavioural prompt clause was measured and **NOT shipped** — the non-executing share stayed 0/8 in every arm, so prompt text is now a refuted mechanism for refusal behaviour and the remaining lever is the model**; **amended 2026-09-20, ADR-047 — the baseline was re-measured at the current code state because rung 27's D9 wrong-write guard landed after the last report and the harness drives the real `IntentValidator`: parsed 20/20, toolSelection 12/12, `SUBSTITUTED_WRITE` 5 → **1**, `REJECTED_AT_L5` 2 → **7**, and `refusalScored.met` **0/8 either way** — the guard measurably converts executing substitutions into fail-closed rejections but cannot make the model *decline*; the SFT/data track (notebooks, `tools/notebooks/`) is prepared under a pre-stated ship rule with its measurement deferred to a Colab GPU run**) — see `MODEL_SELECTION_SCORECARD.md`; structured-output / capability-awareness campaigns and env B/D are outstanding (this table is the Sprint-9 classification, kept as written) |
| §12 LangGraph on-device feasibility | HARDWARE/APP DEPENDENT | runtime footprint, ARM64, packaging |
| §13 ASR evaluation (incl. noise conditions) | MODEL BENCHMARK + DATA REQUIRED | no ASR engine; no cabin-noise audio |
| §14 Roman Urdu SLM-level semantic evaluation | **PARTIALLY CLOSED — per-register parse/tool rates now measured on the bound model**; the full §14 semantic campaign remains MODEL BENCHMARK REQUIRED | the SLM exists since Sprint 15; Sprint 17 measured ROMAN_UR 3/3, UR_SCRIPT 3/3, MIXED 2/2 parse rates on the 13-row set, and ADR-034 re-measured them on the 20-row set — **EN 10/10, ROMAN_UR 4/4, UR_SCRIPT 4/4, MIXED 2/2** in run 1, with UR_SCRIPT 3/4 in run 2 on one transport transient (see `MODEL_SELECTION_SCORECARD.md`) — those are smoke-level register checks, not a §14 semantic evaluation. Note the widened set adds **no MIXED refusal row**, so it still cannot resolve MIXED refusal behaviour |
| §15 TTS evaluation | MODEL BENCHMARK REQUIRED | no TTS engine |
| §21 memory/CPU/storage on device | HARDWARE DEPENDENT | needs emulator/hardware |
| §22 multilingual/Roman Urdu/cabin corpora | DATA REQUIRED | datasets do not exist |
| §24 remaining research rows (context size, routing, verification timing) | EXPERIMENT REQUIRED | need real queries/models |

## Artifacts map (roadmap §27)
- benchmark reports + research tables + latency charts → this index + the printed suites above
- model selection scorecard → `MODEL_SELECTION_SCORECARD.md` (framework; no selection)
- failure analysis → §18 rows (this index) + Sprint-8 `ModuleBoundaryTest` guards
