# ADR-039: The retrieval engine becomes real — fitted baselines, a paraphrased dataset, and the first measured embedding candidate

- **Status:** Accepted (2026-09-19)
- **Introduced by:** user direction — *"we need to move forward with 8GB only… our goal is to finish
  this application end to end"*, and, on the fork this rung presented, **"Real implementations +
  MEASURE a candidate"** (over harness-only, or build-the-adapter-but-do-not-run-it).
- **Resolves:** ADR-036 **D6** — rung 23's three-part shape: real implementations behind the
  existing ports, a benchmark harness with the provenance discipline the SLM harness paid for, and
  the scorecard cells left **OPEN**. All three delivered; D3 is the measurement.
- **Amends:** ADR-036 (rung 23 marked LANDED; see D7). Nothing renumbered.
- **Source:** this record

## Background

### Three gaps, each of which hid the others

1. **The production embedding provider was a content hash.** `AuroCopilotGraph` bound
   `HashingEmbeddingProvider` — whose own KDoc calls it *"a DEVELOPMENT/TEST STUB, NOT a production
   embedding model"*. Terms were mapped into buckets by `hashCode` with a sign bit, so unrelated
   texts collided at arbitrary similarity and genuine overlap got no advantage.
2. **The `Reranker` port had no implementation AND no consumer.** Nothing in the tree implemented
   it, and `RagOrchestrator` did not accept one — so even a correct implementation could never
   reach a production retrieval path. The port was decoration.
3. **The benchmark could not discriminate.** With a hash for an embedder, the scorecard recorded
   *"hash embedder ⇒ lexical≈vector≈hybrid on fixtures"* and *"reranked config scored LOWER than
   unreranked"* — the reranker in that suite sorted by text **length**.

The three compound: a hash embedder makes every dense configuration measure the same, so the
harness appears to show "hybrid is fine" while the dense half contributes nothing; and the one
reranker that existed made ranking worse, which reads as evidence that reranking is harmful rather
than that length is not relevance.

### The dataset problem — found before the fix, not after

The Sprint-9 fixture corpus has a property that matters more than its size: **its queries share
their vocabulary with their target documents** (`"set the temperature to 22"` → a document
beginning `"Set the temperature to 22 degrees…"`). On that dataset lexical retrieval scores
Recall@3 = 1.000 and MRR = 0.833 — **at ceiling**. A dense half can therefore only ever look equal
or worse there, which is exactly what the first matrix run showed: all four configurations,
identical.

Measuring an embedding model on a dataset with no headroom measures nothing. So the rung needed a
dataset where the retriever that matches *terms* fails and the retriever that matches *meaning* can
succeed — and the new dataset is a **new version**, not an edit, per ADR-034 D2.

## Decisions

### D1 — The real implementations are model-free, and the cells stay OPEN

Two new `:rag` implementations, both deterministic and both model-free:

- **`TermVectorEmbeddingProvider`** — the classic vector-space model: a vocabulary and an idf table
  **fitted from the corpus**, terms weighted `log-tf × idf`, L2-normalized. Its KDoc states what it
  is not, and the statement is load-bearing: it has no notion of synonymy, its dimensionality is
  its vocabulary, and **because it weights the same term statistics BM25 weights it cannot separate
  from lexical retrieval by construction**. That is a mathematical property, not a tuning outcome.
- **`QueryCoverageReranker`** — scores by two signals fusion order cannot see: **coverage** (the
  share of distinct query terms present) and **proximity** (the smallest span containing all
  matched terms). Weights are 0.6 / 0.3 / 0.1, **fixed a priori from the stated principle and not
  tuned against any benchmark set** — tuning three weights over six queries would fit the fixture,
  not the problem.

Neither is a model selection. `MODEL_SELECTION_SCORECARD.md`'s Embeddings and Reranker rows stay
`OPEN — MODEL BENCHMARK`, and the reports say so in their provenance block. What changed is that
the pipeline no longer runs on a stub: it runs on measured baselines a benchmarked model must beat.

### D2 — `2026.09-sprint23-paraphrase`: a new versioned dataset, authored for headroom

Eight documents, six queries, **no content term shared between a query and its target**, with a
lexical decoy beside each target so that a lexical match lands on the *wrong* document rather than
merely missing — that distinguishes "matched the wrong thing" from "matched nothing".

The dataset carries its own `version` and `governance` map in code, so every runner prints them with
its numbers (ADR-034's lesson: the row set moves every denominator without touching the model).

**A stated expectation, recorded before the measurement.** The dataset's KDoc pre-commits to what a
lexical system must do here: *"must fail most of these queries — as must BM25. A purely lexical
system scoring at or near chance here is the expected and correct result, and it is the baseline a
real embedding candidate has to beat."* That prediction **held** (see D3). A second prediction, made
in the conversation that set this rung's scope — that the instruction-tuned candidate would score
poorly — **did not**, and D3 records that against it rather than quietly dropping it.

### D3 — THE MEASUREMENT, including a prediction this record is wrong about

`gemma-2-2b-it` Q4_K_M (~1.63 GB) served by llama.cpp in embeddings mode (`--embeddings
--pooling mean`), 2304 dimensions, measured through `:app`'s opt-in runner. **k = 3.**

**Dataset `2026.09-sprint23-paraphrase` — where headroom exists:**

| config | embedding | reranker | recall@3 | prec@3 | MRR | nDCG@3 |
|---|---|---|---|---|---|---|
| lexical-only | n/a | none | 0.333 | 0.389 | **0.056** | 0.105 |
| dense-only | hash (fixture) | none | 0.333 | 0.056 | 0.056 | 0.105 |
| dense-only | term-vector (fitted) | none | 0.667 | 0.167 | 0.167 | 0.315 |
| dense-only | **llama-server gemma-2-2b-it** | none | **0.833** | 0.222 | **0.472** | **0.605** |
| hybrid | term-vector (fitted) | none | 0.333 | 0.389 | 0.056 | 0.105 |
| hybrid | **llama-server gemma-2-2b-it** | none | **0.833** | 0.222 | **0.472** | **0.605** |
| hybrid+reranker | term-vector (fitted) | query-coverage | 0.500 | 0.444 | 0.222 | 0.272 |
| hybrid+reranker | **llama-server gemma-2-2b-it** | query-coverage | **0.833** | 0.222 | **0.556** | **0.605** |

**Dataset `2026.09-sprint9-fixtures` — in-vocabulary, at ceiling:**

| config | embedding | recall@3 | prec@3 | MRR | nDCG@3 |
|---|---|---|---|---|---|
| lexical-only | n/a | 1.000 | 0.278 | 0.833 | 0.833 |
| dense-only | hash (fixture) | 1.000 | 0.278 | 0.833 | 0.833 |
| dense-only | term-vector (fitted) | 1.000 | 0.278 | 0.833 | 0.833 |
| dense-only | llama-server gemma-2-2b-it | 0.833 | 0.222 | 0.667 | 0.667 |
| hybrid | term-vector (fitted) | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid | llama-server gemma-2-2b-it | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid+reranker | term-vector (fitted) | 1.000 | 0.278 | 0.833 | 0.833 |
| hybrid+reranker | llama-server gemma-2-2b-it | 1.000 | 0.278 | 0.833 | 0.833 |

**Six findings, in order of how much they change what we believed:**

1. **The prediction that the candidate would score poorly is REFUTED.** A generation model used as
   an embedder is the best configuration in the paraphrase table by a wide margin: MRR 0.472–0.556
   against 0.056 for lexical and 0.167 for the fitted baseline; Recall@3 0.833 against 0.333 and
   0.667; nDCG@3 0.605 against 0.105 and 0.315. The prediction was made before the run and this
   record states it failed. **What this does NOT mean:** it is not a selection (one candidate, two
   small fixture datasets), it says nothing about real corpora, and the comparison is against
   *lexical* baselines — a purpose-built retrieval model would presumably do better. The cell stays
   `OPEN`.
2. **The hash stub is the worst dense half in the table, measurably.** Precision@3 0.056 against
   0.167 (fitted) and 0.222 (candidate), on the dataset built to expose exactly this. The scorecard's
   *"hash embedder ⇒ lexical ≈ vector ≈ hybrid"* is replaced by a table in which the axes move.
3. **Fusion can HURT on out-of-vocabulary queries.** `hybrid · term-vector` scores MRR 0.056 —
   *identical to lexical-only* — while `dense-only · term-vector` scores 0.167. Fusing a lexical
   list whose confident answers are decoys dilutes the dense ranking. The candidate is immune
   (`hybrid` = `dense-only`, exactly 0.472), so this is a property of the *weak* dense half, not of
   fusion itself. Recorded because "hybrid is the default architectural direction" (§5/§27 DECIDED)
   is a design choice, not a universal win.
4. **The reranker regression is repaired, and now measured as a gain.** On sprint-9,
   `hybrid+reranker` now equals `hybrid` (0.833 / 0.278 / 0.833 / 0.833) where the length heuristic
   scored **lower** (0.833 / 0.222 / 0.583 / 0.667). On paraphrase it *improves*: the candidate's
   MRR rises 0.472 → 0.556, the fitted baseline's 0.167 → 0.222.
5. **On in-vocabulary queries the model adds nothing.** Every configuration with any dense half sits
   at ceiling on sprint-9, and the candidate *alone* is worse there (0.667 vs 0.833 MRR), though
   equal once fused. Dense retrieval's value here is paraphrase handling, not in-vocabulary lookup —
   which is what §5's "why both" said, now with numbers.
6. **The measurement is byte-reproducible.** A second full run produced a report `diff`-identical to
   the first. The harness's determinism claim therefore covers the model path, not only the JVM one.

### D4 — The two runners are verified to agree, not assumed to

The JVM matrix (`:rag` test) and the model-backed runner (`:app`) share one dataset artifact and one
metrics implementation, and their shared rows were **compared**: every row they have in common
matches to the printed precision, on both dataset versions. That is the property that makes the
candidate's number comparable to the baselines beside it.

It also produced the rung's own demonstration of ADR-034's lesson. The first matrix run and the first
eval run disagreed on `lexical-only` (MRR 0.222 vs 0.056) — not from a bug, but because the fixture
had been **corrected between the two runs**. Changing one document's wording moved every number in
the file while the model, the harness and the configuration were untouched. Nothing about that is
visible from a metric; only the dataset `version` in the report makes it legible.

### D5 — Two defects this change introduced, both found by the gates, both fixed

1. **A new crash path.** With `HashingEmbeddingProvider`, `embed` always returned a fixed-length
   vector, so *"providers always produce a usable vector"* was an invariant nothing had to state. A
   fitted provider has no such guarantee: a corpus whose text is entirely non-word characters
   tokenizes to nothing, the vocabulary is empty, every vector comes back empty, and
   `VectorIndex.build`'s `require(embedded.isNotEmpty())` turns a documented **lexical-only
   degradation into an exception thrown during ingestion**. Fixed by `fitOrNull`, which binds
   `null` — the representation `:rag` already uses for "no provider", and which
   `KnowledgeCorpus.ingest` already answers by building no vector index. Pinned by a test at the
   component and at the composition root.
2. **A silent source-compatibility break.** `reranker` was first added as `RagOrchestrator`'s third
   parameter, which renumbered the positional arguments of existing callers; the compiler caught two
   of them immediately. An optional parameter inserted before an existing one is a source-compat
   break, so it moved **last**. Recorded because `:rag`'s constructor is called from other modules
   and the next additive parameter will face the same choice.

### D6 — The `Reranker` port gains its first consumer

`RagOrchestrator` now accepts an optional `reranker` (default `null`, preserving fusion order
exactly) and passes it to both `HybridRetriever` constructions, so the port is a seam rather than
decoration. `AuroCopilotGraph` binds `QueryCoverageReranker`.

Binding it in production is supported by the measurement in D3 — neutral where there is no lexical
evidence, a gain where there is — and by the fact that it is deterministic and model-free. It is
**not** the reranker cell being filled: the cell is about a cross-encoder that scores query and
passage jointly, and nothing lexical substitutes for that.

### D7 — Rung 23 landed; the ladder is amended, not renumbered

ADR-036's rung 23 row records what was delivered and the gate it met (`./gradlew test` + committed
reports). Rungs 24–28 are untouched, and no rung was renumbered. The evidence-first ordering this
record's own amendment note is part of ADR-036 D2's principle holds: rung 23 needed no emulator and
no device, and ran entirely on the JVM plus one local model load.

## Files

- **New in `:rag`:** `TermVectorEmbeddingProvider.kt` (fitted baseline + `fitOrNull`),
  `QueryCoverageReranker.kt`, `RetrievalMetrics.kt` (§8 metrics, extracted so both runners share one
  implementation), `RagBenchmarkDatasets.kt` (the two versioned datasets).
- **Changed in `:rag`:** `RagOrchestrator` (optional trailing `reranker`, D6).
- **New in `:app`:** `engine/LlamaServerEmbeddingProvider.kt` (the opt-in candidate adapter,
  fail-closed), `eval/RagEmbeddingEvalMain.kt` (the model-backed runner + report writer).
- **Changed in `:app`:** `AuroCopilotGraph` (binds the fitted provider and the reranker; provider
  table updated), `demo/DemoMain` (the model-seam label no longer calls RAG "mocked").
- **Changed in `:rag` tests:** `RagRetrievalMetricsBenchmarkTest` now consumes the shared versioned
  dataset instead of carrying a private copy — two copies of "the same" corpus is how a benchmark
  stops being comparable while still passing. Its four committed values are asserted, not printed,
  so a future drift fails.
- **New in `:rag`/`:app` tests:** `TermVectorEmbeddingProviderTest` (8), `QueryCoverageRerankerTest`
  (6), `RagEmbeddingAndRerankerMatrixTest` (2), `RagWiringTest` (4).
- **Committed reports:** `docs/evaluation/rag_eval_llama-server-gemma-2-2b-it_2026-09-19_rr-query-coverage_{sprint9-fixtures,sprint23-paraphrase}_k3.json`.
- **Unchanged:** every frozen boundary, every wire shape, every module dependency edge, `:domain`,
  and the `ModuleBoundaryTest` guards — including the offline guard, which is why the model adapter
  lives in `:app` and not in `:rag`.

## Migration / Risk / Validation

**Migration:** none. Defaults are unchanged in every observable way: an unbound reranker preserves
fusion order, the metrics reproduce their committed values, and the demo runs 16/16.

**Risks, and how they are contained:**

| Risk | Containment |
|---|---|
| A fixture result is read as a model selection | D1/D3 — the cells stay OPEN, and both the report provenance and this record say so; the comparison is against lexical baselines, not against a retrieval model |
| The paraphrase dataset drifts into sharing terms with its targets | A guard test asserts zero shared **content** terms (function words excluded, with the reason stated); a leakage fix is a new version by construction |
| The sprint-9 dataset drifts and invalidates committed numbers | Its four values are asserted in the suite and its query/target overlap is itself asserted |
| Two runners measure "the same" thing and disagree | D4 — shared dataset artifact, shared metrics, and the shared rows were compared |
| An unbound-provider crash returns | D5 — `fitOrNull` + tests at the component and composition root |
| The candidate's number is reused as a different configuration's | Report filenames carry provider, reranker, dataset version and k; a rerun is byte-identical so `diff` is a valid check |
| Fusion is assumed always-better | D3 finding 3 — it measurably hurts a weak dense half, recorded against §5's default direction |

**Validation** — every number produced by running the command on the final tree:

| Gate | Result |
|---|---|
| `./gradlew test` | **888 tests, 0 failures, 0 errors** (868 at rung 22 + 20: `:rag` 37→53, `:app` 54→58) |
| The §28 demo (`:app:run`) | **16/16 scenarios pass** on the deterministic rung |
| `RagEmbeddingEvalMain` | exit 0; two reports written; a re-run `diff`-identical |
| Cross-runner agreement | verified row-by-row on both dataset versions (D4) |
| Sprint-9 committed values | reproduced exactly in the refactored suite |

**Audit pass (read-only, run by the same session because this host has no subagent mechanism; the
roles were kept separate rather than collapsed).** Findings, classified with the Phase 0.7 §21
vocabulary:

- **Blocker, fixed (in this record's own work).** The empty-vocabulary crash path — a fitted provider
  introduced a failure mode the fixed-length stub made impossible. See D5(1).
- **Blocker, fixed (in this record's own work).** The positional-parameter break, caught by the
  compiler rather than review. See D5(2).
- **Blocker, fixed (fixture integrity).** The paraphrase guard failed on first run and was right to:
  `"the glass is misting over"` shared **`glass`** with its target document. That is a genuine
  content leak which would have made the dataset quietly easier than it claimed to be. Fixed in the
  fixture, and the guard was also corrected for over-strictness — it was counting the function word
  `the`, which is not a content match.
- **Non-blocking, flagged.** The paraphrase dataset is **fixture-authored** and six queries deep. It
  demonstrates that the harness can discriminate; it says nothing about retrieval quality on real
  documents. Phase 0.6 §22's corpora remain `DATA REQUIRED`, and no number here should be quoted
  outside that boundary.
- **Non-blocking, flagged.** `LlmServerEmbeddingProvider` was validated against **one** llama.cpp
  build. ADR-033's lesson applies verbatim: this project has already been burned once by assuming a
  server honoured a field it silently dropped, so the adapter's behaviour on another build is
  unverified.
- **Adversarial check on the frozen smells (Phase 0.7 §19).** None engaged: no LLM reaches a vehicle
  API, RAG remains a knowledge source and never a live-state source (it touches no vehicle data), no
  vector memory is used for fixed-schema preferences, no LangGraph or AAOS import enters `:domain`,
  no permission logic sits in the SLM, no success claim precedes verification, no unbounded loop, and
  **no network dependency was added to the core runtime** — the offline guard is green and the model
  adapter lives in `:app` behind an explicit `main`, never on the CI path.
- **Rule 7 check.** No model was selected. A candidate was *measured*, which is what rule 7 requires
  before any selection could be contemplated.

**Not claimed.** No model selection, for the embedding or the reranker port. No semantic capability
from the fitted provider, which is lexical by construction. No real-corpus retrieval quality — both
datasets are fixtures. No env B/D measurements; no emulator was used for this rung, deliberately
(ADR-036 D2's evidence-first ordering). The `VectorIndex` similarity floor remains
provider-specific and uncalibrated for a real embedding model — the runs pass `-1f` to disable
filtering precisely so no invented floor flatters a result, and calibrating it belongs to the rung
that selects a model. And the streaming/device rungs remain open at 25–28.
