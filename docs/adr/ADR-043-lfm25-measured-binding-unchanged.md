# ADR-043: LFM2.5-1.2B-Instruct measured against the bound gemma-2-2b-it — the swap rule says keep the binding

- **Status:** Accepted (2026-09-19). **No swap.** `LlamaServerInference.MODEL_ID` stays
  `gemma-2-2b-it`; the scorecard gains a second measured candidate row.
- **Introduced by:** the user's model question — *"which one is better to integrate, gemma 2b it
  or LFM2.5 (Liquid AI)?"* — answered under the repo's own discipline: **binding ≠ selection**
  (ADR-030), **§30.7 per-candidate**, benchmark-first.
- **Does NOT need an ACR.** No frozen boundary moves: the production binding is unchanged, the
  harness gained an additive CLI flag, and a measured report was committed.
- **Source:** this record.

## Background

The pre-stated decision rule (from the session plan, before any number existed): *swap the
binding only if LFM2.5-1.2B meets or beats gemma-2-2b-it on tool selection AND improves refusal
outcomes; otherwise record the result and stay bound.*

## What was measured

`LiquidAI/LFM2.5-1.2B-Instruct-GGUF` Q4_K_M — 730,895,168 bytes, sha256 verified against the HF
LFS oid (`b1b3de114215d9507409a662a501a631095a479a419584e8a2ded6304b19b4f5`) — served by the
same llama-server build the committed gemma rows used, on the same `/v1/chat/completions` path,
with the same envelope preamble (iteration 2), the same `json_schema` grammar (iteration 2) and
the same eval row set (version 3, 20 rows). The chat template comes from the GGUF itself (the
engine deliberately never hard-codes one), so LFM2.5 was measured under OUR contract, not under
a ported Gemma template. A three-case smoke probe (tool call / refusal / Roman-Urdu) preceded
the scored run and produced clean, decodable envelopes — including the correct JSON-null refusal
encoding — which is what licensed spending the full run.

Harness change: `RealSlmEvalMain` gained additive `--model-id` / `--quantization` flags
(defaults preserve every existing behaviour and filename). Without them, the candidate's report
would have been named and provenanced `gemma-2-2b-it` — the mislabeled-row shape ADR-034 D2
exists to prevent, and this time caught BEFORE the report, not after.

## The numbers

| Metric | gemma-2-2b-it (bound, set3 run2) | LFM2.5-1.2B-Instruct |
|---|---|---|
| parsed / provider failures | 19 / 1 | 20 / 0 |
| toolSelection correct (of 12) | **11** | 9 |
| L5 accepted | **17** | 11 |
| refusalScored met (of 8) | 0 | 0 |
| latency p50 / max (ms) | 19,275 / 25,060 | **7,152 / 10,102** |
| artifact size | ~1.59 GB | **~0.70 GB** |

Full row-level detail: `slm_eval_LFM2.5-1.2B-Instruct_iter2_grammar2_set3.json` (committed
alongside), and the scorecard's "Second measured candidate" section.

## Decision

**The rule says NO — keep gemma-2-2b-it bound.** Tool selection 9 < 11 (rule condition 1 fails);
refusals 0 = 0 (condition 2 fails; LFM2.5 does not improve the refusal floor, which both models
sit at). The verdict is deliberately NOT "LFM2.5 is worse": it wins the efficiency axes
outright — ~2.7× lower latency on this CPU host and a 56% smaller artifact, which matter for the
RAM-blocked device rungs — and it is the only one of the two families trained natively for tool
calling. But "better candidate" was the user's question and the measured answer under the
platform's gates is: **better efficiency, worse task quality; the quality gates decide, so the
binding stays.**

## Findings worth keeping

1. **The failure modes differ in kind.** LFM2.5's misses route to a WRONG tool —
   `turn on the interior lights` → `set_audio_volume`, `roll down the windows` →
   `set_hvac_temperature` — substitutions the L5 validator catches (fail-closed holds) but which
   are the wrong *shape*: an unsupported request answered as if it were a different request.
   Gemma's misses skew to a provider failure and clarify-gating. Both fail the refusal family
   0/8, confirming ADR-034 D6: the model lever remains unpulled, and this measurement adds a
   second data point that the base-model lever alone does not close the refusal gap.
2. **The schema admits out-of-range scalars** — LFM2.5 emitted `confidence: 100` (type `number`
   satisfies the grammar). A future grammar iteration MAY want `maximum: 1`; recorded as a
   candidate narrowing, not shipped — any narrowing needs the ADR-033 falsification probe.
3. **The `--model-id` flag is now part of the harness's discipline**: any future candidate is
   measured under its own name, or the run is not worth committing.

## What is NOT claimed

- No selection: both scorecard cells stay `OPEN — MODEL BENCHMARK`.
- No SFT verdict: the honest hypothesis this measurement leaves open is that SFT on the planned
  vehicle-tool datasets closes LFM2.5's routing/refusal gap at a fraction of gemma's footprint —
  exactly what the SFT notebook track (planned, ADR-045 draft) would test, with dataset prep
  model-agnostic and the base model a parameter.
- No device claim: latency is a host-CPU figure (the same host that produced gemma's rows, so
  the comparison is internally fair; absolute numbers do not transfer to hardware).

## Validation

- sha256 verified pre-run; smoke probe 3/3 decodable; full set-3 run exit 0 with the report
  committed to `docs/evaluation/`.
- The bound-model tests and §28 demo are untouched (no binding change) — the full gate count is
  the rung-27 record's.
