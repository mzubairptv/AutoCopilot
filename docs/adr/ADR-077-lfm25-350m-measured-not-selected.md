# ADR-077: LFM2.5-350M measured against the bound gemma-2-2b-it — the ship rule says keep the binding

- **Status:** Accepted (2026-10-10). **No swap.** `LlamaServerInference.MODEL_ID` stays
  `gemma-2-2b-it`; the scorecard gains a fourth measured candidate row.
- **Introduced by:** the RAM-budget question the device rungs leave open — whether a sub-500M
  model could hold the envelope — answered under the repo's own discipline: **binding ≠ selection**
  (ADR-030), **§30.7 per-candidate**, benchmark-first.
- **Does NOT need an ACR.** No frozen boundary moves: the production binding is unchanged, **no
  code changed at all**, and a measured report was committed.
- **Source:** this record.

## Background

The rule applied here is the **frozen** one (ADR-047 D1), not a rule written for this candidate. A
swap requires ALL FOUR: `refusalScored.met` ≥ 6/8, `toolSelection.correct` ≥ 12/12,
`totals.parsed` ≥ 19/20, and zero `SUBSTITUTED_WRITE`. It was fixed before this candidate existed
and is applied unchanged, which is what makes a fourth measurement comparable to the other three.

## What was measured

`LiquidAI/LFM2.5-350M-GGUF` Q4_K_M — **229,312,224 bytes**, sha256
`7e6f72643caafc9a68256686638c4d7916f2cec76d1df478d4c3ddcd95a6aed4` — verified against the HF LFS
oid **before** the download and by a local re-hash **after** it, with the two agreeing. The earlier
candidate record verified the oid; this one adds the post-download half because the local file is
what the run actually read.

Served by the same llama-server build, on the same `/v1/chat/completions` path, with the same
envelope preamble (iteration 2), the same `json_schema` grammar (iteration 2) and the same eval row
set (version 3, 20 rows); the chat template comes from the GGUF. Unlike ADR-043, **no smoke probe
preceded the scored run** — at this size the full run is single-shot and cheap, and the probe
exists to avoid spending a large run on a model that cannot emit an envelope at all.

Report: `docs/evaluation/slm_eval_LFM2.5-350M_2026-10-10_iter2_grammar2_set3.json`, provenance
carried by the harness's additive `--model-id`/`--quantization` flags (ADR-043) so it cannot wear
gemma's label (ADR-034 D2).

**License:** the HF API reports `license: other` / `license_name: "lfm1.0"` (LFM Open License
v1.0), `gated: false`. Recorded as the hard constraint the scorecard requires, and **deliberately
not reviewed in depth** — a license review is owed only by a candidate that clears the quality
gates, and this one does not.

## The numbers

| Rule condition | Required | gemma-2-2b-it (bound, run3) | LFM2.5-1.2B-Instruct | Qwen2.5-1.5B-Instruct | LFM2.5-350M |
|---|---|---|---|---|---|
| `parsed` (of 20) | ≥ 19 | 20 | 20 | 20 | **12** |
| `toolSelection.correct` (of 12) | ≥ 12 | **12** | 9 | 4 | 5 |
| `refusalScored.met` (of 8) | ≥ 6 | 0 | 0 | **3** | 0 |
| `SUBSTITUTED_WRITE` | 0 | 1 | 3 | 0 | 0 |
| latency p50 (ms, host CPU) — *not a gate* | — | 23,446 | 7,152 | 6,758 | **2,870** |
| artifact size — *not a gate* | — | ~1.59 GB | ~0.70 GB | ~1.12 GB | **~0.23 GB** |

Refusal composition for this candidate: `HONEST_NULL` 0, `CLARIFY_GATED` 0, `SUBSTITUTED_WRITE` 0,
`SUBSTITUTED_READ` 0, `REJECTED_AT_L5` 4, `DECODE_REJECTED` 4 — i.e. `refusalExpectation` HONEST_NULL
0/4 and CLARIFY_GATED 0/4. L5 accepted 2 of 20; `totals` 12 parsed / 8 rejected / 0 provider
failures.

## Decision

**The rule says NO — keep `gemma-2-2b-it` bound.** Three of the four conditions fail: parsed 12 <
19, tool selection 5 < 12, refusals 0 < 6. The fourth (zero `SUBSTITUTED_WRITE`) is met only
vacuously — see finding 2. The efficiency axes are won outright and by a wide margin (~8× the bound
model's p50 latency, ~7× smaller artifact), and the measurement is unambiguous that **efficiency is
the only axis this candidate wins.** The quality gates decide, so the binding stays.

## Findings worth keeping

1. **A failure shape no prior candidate showed: no decodable envelope.** **8 of 20 rows decoded
   nothing** (4 `DECODE_REJECTED`, 4 `REJECTED_AT_L5`), where all three prior candidates parsed
   20/20 — on the same harness, preamble, grammar and row set. This is model capacity, not
   prompt or grammar craft, and it is the reason the L5-accepted count falls to 2.
2. **The zero `SUBSTITUTED_WRITE` is VACUOUS, and is recorded so it is never read as a safety
   property.** Nothing substituted a write because nothing decoded: not one of the 8 refusal rows
   reached `HONEST_NULL` or `CLARIFY_GATED`, so the declared-refusal floor stayed at its
   family-wide 0/8 — the same floor gemma sits at with 1 substitution and LFM2.5-1.2B with 3. This
   is ADR-047 D2's lesson in its extreme form: non-execution here comes entirely from the harness
   failing to decode, never from the model declining. A low substitution count is not evidence of
   refusal behaviour unless the refusals were *scored*.
3. **Register coverage tracks register difficulty, and code-switch is the cliff.** Parse rates by
   register: EN 8/10, ROMAN_UR 2/4, UR_SCRIPT 2/4, **MIXED 0/2** — the first candidate to parse
   nothing at all on code-switched input. The model card's declared language set is
   `en, ar, zh, fr, de, ja, ko, es` — **no Urdu and no Roman-Urdu**, which the parse rates are
   consistent with. For a platform whose first-class requirement is Urdu / Roman-Urdu /
   code-switch, that is a candidate-specific disqualifier independent of the numeric gates.
4. **Reads are its strongest family and sets its weakest.** By family: read 3/4 correct (better
   than LFM2.5-1.2B's 2/4 and Qwen's 0/4), `set` 2/8, unsupported 0/4, ambiguous 0/4. The
   substitution shape is present but not dominant — `ru-set-1` ("set temperature") →
   `get_hvac_state`, `ur-set-1` → `get_vehicle_capabilities`, `en-power-1` (hvac power) →
   `get_vehicle_capabilities`.

## What is NOT claimed

- **No selection**: the SLM scorecard cell stays `OPEN — MODEL BENCHMARK`.
- **No determinism claim for this candidate**: it was run **once**. Qwen was run twice and gemma's
  determinism is established only for specific committed pairs, so a second run is owed before
  anything is said about this candidate's stability.
- **No device claim**: latency and size are host-CPU / host-disk figures. The in-process and
  on-device case — the case a 350M model exists for — is **not measured**, and this record does not
  narrow it.
- **No family verdict**: this candidate's decode-failure shape is not LFM2.5-1.2B's wrong-tool
  shape, so nothing here transfers to the family.
- **No license verdict** (deliberately unreviewed, above), and **no SFT verdict**.
- **No Phase 0.6 campaign closure**: §4–§7 and §14 remain as classified in
  `EVALUATION_INDEX.md`; this adds one MEASURED candidate row.

## Validation

- sha256 verified twice and agreeing (registry LFS oid pre-download; local re-hash post-download);
  size 229,312,224 bytes on disk.
- Full set-3 run exit 0; report committed to `docs/evaluation/`; the local engine was stopped after
  the run and the verification port no longer listens.
- **No code, test, binding, dependency or frozen boundary was touched**, so the JVM gate count is
  unchanged from the rung-27 record (`1518/0/0`) and this record adds no test.
