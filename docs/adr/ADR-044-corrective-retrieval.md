# ADR-044: User-directed extension — corrective retrieval (offline-adapted CRAG), measured and held OFF

- **Status:** Accepted (2026-09-19). **Not a ladder rung**: ADR-036's rungs 27–28 are defined
  other work (device proof closure; refusal determinism) and remain planned — this record is
  user-directed extension work landed BETWEEN planned rungs 26 and 27, on the user's explicit
  "add some things in RAG like CRAG" instruction. Nothing is renumbered and no planned rung is
  claimed.
- **Introduced by:** the user's instruction — *"add some things in RAG like CRAG and more"* —
  planned under the session that landed rungs 25–26.
- **Does NOT need an ACR.** Everything stays inside `:rag` behind the module's existing ports;
  the loop reuses the established single-pass pipeline; `RagResult`, `RagQuery` and every other
  cross-module shape are untouched — the correction is carried in the existing `disclosures`
  channel. The `RagOrchestrator` constructor grows two ADDITIVE trailing parameters with
  defaults, by the same source-compatibility rule as ADR-039's reranker parameter.
- **Amends:** nothing frozen; records a measured non-ship decision (the flag stays OFF).
- **Source:** this record.

## Background

CRAG (Corrective Retrieval-Augmented Generation) evaluates whether retrieved evidence can
answer the query; on a weak verdict it rewrites the query and retrieves again, falling back to
a broader source when both fail. The user asked for "CRAG and more" in `:rag`. The web-fallback
half **does not exist here and must not**: the platform is fully local (ADR-005), so the loop is
bounded by the same corpus — one deterministic rewrite-and-re-retrieve, better pass wins, and a
miss that survives both passes is still an explicit §21 NO_RESULTS / LOW_RELEVANCE.

## Decisions

### D1 — The loop is opt-in, additive, and behaviour-preserving by default

`RagOrchestrator.Config.correctiveRetrieval` (default **false**) gates the loop;
`correctiveQualityFloor` (default 0.5) sets the weak-verdict threshold. With the flag off, the
orchestrator's behaviour is byte-identical to rung 26's (asserted by test). The components are
constructor seams with defaults: `RetrievalQualityEvaluator` (a `fun interface` — the CRAG
"retrieval evaluator") and `QueryRewriter` (the CRAG "query rewrite" step).

### D2 — Both defaults are deterministic and model-free

`TokenCoverageQualityEvaluator` scores the share of the query's content terms present in the
evidence texts; `FillerStrippingQueryRewriter` strips a FROZEN a priori filler vocabulary
(English interrogatives/auxiliaries + Roman-Urdu function words — "kya", "mujhe", "batao",
"ke bare mein", …) and re-joins the content terms. The vocabulary is deliberately conservative
(content words can never land in it) and deliberately NOT tuned against the benchmark — the
`QueryCoverageReranker` weights posture again: tuning three knobs over six fixture queries
would fit the fixture, not the problem. A model-backed evaluator is a Phase 0.6 model-benchmark
cell, not a prerequisite.

### D3 — One rewrite, better pass wins, the loser is disclosed

A first pass is weak when its status is non-EVIDENCE or its evaluated quality is below the
floor. The rewrite is attempted ONCE; if it returns the original text there is no second pass;
otherwise both passes are scored and the higher-quality pass wins. Either way the loop writes a
`disclosures` entry naming what was done ("query rewritten to …" / "first pass kept") — the
explicit-degradation channel is the carrier, so no wire shape moves and callers that surface
disclosures surface the correction for free.

### D4 — Measured on both frozen datasets: zero delta, so the flag ships OFF

The pre-stated ship rule (ADR-036 D6's rule-7 gate posture: benchmark-first, ship only on a
measured win) was applied and the measurement went against the loop:

| Dataset | baseline | corrective |
|---|---|---|
| 2026.09-sprint9-fixtures | 1.000 / 0.278 / 0.833 / 0.833 | identical |
| 2026.09-sprint23-paraphrase | 0.333 / 0.389 / 0.167 / 0.167 | identical |

(Recall@3 / Prec@3 / MRR / nDCG@3, production config, k = 3; full table in
`docs/evaluation/EVALUATION_INDEX.md` §"corrective retrieval".)

The reason is structural, not tuning debt: sprint-9 is at retrieval ceiling (nothing to
correct), and the paraphrase dataset was authored so queries share NO content term with their
targets — its failures are out-of-vocabulary, and a filler-stripping rewrite cannot synthesize
synonyms. **The mechanism is landed and proven; the flag is not enabled in the production
wiring.** Re-measurement belongs at dataset scale with a semantic embedding half, where a
weak-but-semantic first pass is the case the evaluator can actually arbitrate — and where the
SFT datasets (nova-iva-toolcalls, CarTool-Instruct, car-bench) will supply real query
distribution instead of fixture-authored headroom.

## What is NOT claimed

- No improvement in retrieval quality on any frozen dataset — the committed numbers are the
  proof that none was achieved, recorded rather than hidden.
- No latency claim in either direction; the loop's cost (one extra evaluate per query, one
  extra pass on weak queries) was not measured because the flag is off.
- No claim that filler stripping is the right rewrite strategy for Urdu script (Arabic-script)
  queries — the tokenizer is script-agnostic, but the frozen vocabulary is Roman-Urdu only.

## Files

**`:rag`** — `CorrectiveRetrieval.kt` (evaluator + rewriter, new);
`RagOrchestrator` (additive params, the loop, `Config` fields);
`RagCorrectiveRetrievalTest` (new: rewriter/evaluator units, loop mechanics over injected
fakes, the two-dataset measured comparison with non-regression + determinism asserts).

**Docs** — `EVALUATION_INDEX.md` (the measured row-set), `ADR_INDEX.md` (this row).

## Validation

- `./gradlew test` — 974, 0 failures, 0 errors at this record's close (delta +8 over the
  rung-26 count of 966: 8 new `:rag` tests). The push-to-talk extension (ADR-045)
  lands on top of it; the full-gate count at ITS close is that record's.
- The two-dataset comparison re-run is deterministic (asserted in the benchmark test).
- `tools/verify-setup.sh` — PASS.
