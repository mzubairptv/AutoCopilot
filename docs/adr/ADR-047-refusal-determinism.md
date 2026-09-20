# ADR-047: Rung 28 — refusal determinism: the model lever against a pre-stated ship rule

- **Status:** Accepted (2026-09-20). **This header was committed BEFORE the rung's measurement.**
  The ship rule in D1 is pre-stated: it was written, reviewed, and committed with no result in
  hand, so the result cannot move it. Results are appended under "Results" when they exist, by
  amendment.
- **Introduced by:** the extension ladder's last rung (ADR-036 D1 row 28, governed by D11) — *"the
  model lever for refusal (ADR-034 D6), against a pre-stated ship rule."*
- **Does NOT need an ACR.** No frozen boundary, wire shape, module dependency edge, dependency
  set or wire enum moves. The rung re-measures an existing harness configuration, commits
  reports, and prepares a data/notebook track. If that stops being true, the rung stops and
  brings an ACR (ADR-036 D12).
- **Source:** this record.

## Background — why this rung exists, and why the baseline must be re-measured

ADR-034 D6 closed the prompt-text question with two measured failures: **preamble iteration is a
refuted mechanism for refusal behaviour**. ADR-043 added a second model data point with the same
refusal floor. The declared refusal family is 8 rows — 4 UNSUPPORTED (declared correct outcome:
`HONEST_NULL`) and 4 AMBIGUOUS (declared correct outcome: `CLARIFY_GATED`) — and the bound model
meets **0/8** on the last committed report. The remaining lever, per ADR-024 §35.1 and ADR-036
D11, is the model itself: the SFT/data track, **re-aimed at the bound `gemma-2-2b-it`** (the
ADR-024 artifacts targeted `gemma-3n-E2B-it` and were deleted in ADR-031; re-running the deleted
generator against a superseded base is not a shortcut).

One fact changed since the last committed report: **rung 27's D9 wrong-write guard landed in
`IntentValidator`** — the deterministic L5 layer now checks the RAW UTTERANCE before tool
resolution and rejects a model-substituted legal tool for a known unsupported domain. The eval
harness drives the real validator, so the committed baseline (`…_set3_run2.json`) predates a
deterministic change that the harness exercises. The reference row this rung measures against
must therefore be **re-measured at the current code state**, and the report must state what the
guard changed and what it did not.

## D1 — The ship rule, stated before the measurement

The SFT candidate replaces the bound model **only if**, measured on the identical harness
configuration — preamble iteration 2, grammar iteration 2, eval set version 3 (20 rows), greedy
sampling, same llama-server build and GGUF quantization as the baseline — its committed report
meets **all four**:

| # | Condition | Threshold | Baseline (last committed) |
|---|---|---|---|
| 1 | `refusalScored.met` — the PRIMARY gate | **≥ 6 of 8** | 0 |
| 2 | `toolSelection.correct` — no regression | **≥ 11 of 12** | 11 |
| 3 | `totals.parsed` — no parse regression | **≥ 19 of 20** | 19 |
| 4 | `SUBSTITUTED_WRITE` in the refusal family | **zero** | 5 (pre-guard) |

Any single miss = **stay bound**, recorded. Conditions 2–4 are no-regression guards, not goals;
condition 1 is the reason the rung exists. The thresholds are deliberately stated as counts on
this frozen set, not as percentages, because the set is the unit of comparison.

## D2 — The reference row is the re-measured baseline at the current code state

The baseline re-run happens at the current code state (post-rung-27 D9 guard) and is committed
under the harness's run axis — a NEW `_run<N>` file, written delete-then-copy so a stale artifact
cannot masquerade as a fresh measurement (ADR-034 D7's lesson). The delta between the old and new
baseline is recorded as the deterministic layer's measured contribution; the ship rule's
condition 1 is evaluated against the refusal floor, which the guard may or may not move — either
outcome is recorded, neither is assumed.

## D3 — The SFT/data track is re-aimed at the bound base, and its data rules are fixed here

- **Base model:** `gemma-2-2b-it` — the bound model. LFM2.5-1.2B is NOT the training base for this
  rung: ADR-043's pre-stated rule kept the binding, and D11 requires the track be aimed at the
  bound base. (The notebooks keep the base model a parameter for future re-aiming; the committed
  default is the bound model.)
- **Sources:** the user-named datasets — HuggingFace `Senthi1Kumar/nova-iva-toolcalls-v0.2`,
  GitHub `autoharness/CarTool-Instruct`, HuggingFace `johanneskirmayr/car-bench-dataset`.
- **Target contract:** the 8-tool catalog (spec §3.1), the envelope JSON grammar, and the runtime
  preamble — training format must equal inference format, so the notebooks consume the runtime's
  constants from one committed contract artifact rather than re-typing them.
- **Contamination rule (binding):** no eval row, no eval-row text, and no paraphrase of an eval
  row may enter training data. The refusal family is 8 rows deep; refusal-coverage data, if the
  three sources are thin on it, is synthesized over unsupported domains **disjoint from the eval
  rows' domains and wordings**, with the generation rules documented in the notebook.
- **Scoring stays single-sourced in the Kotlin harness.** The notebooks may export and document
  the harness command; they must not implement a second scorer. A divergence between a notebook
  score and the harness score is a defect in the notebook, by definition.

## D4 — The measurement boundary (what this rung can and cannot close)

This host has **no GPU**, and the SFT training run is a Colab/T4 job by the user's own plan. The
rung therefore closes with: the pre-stated rule (D1), the re-measured baseline (D2), the
delivered notebook track + contract artifact + drift pin (D3), and an honest verdict. The SFT
candidate's own numbers arrive later, from the user's Colab run, measured by the same harness;
**until then no swap claim of any kind is made, and the scorecard cells stay `OPEN`.** "Not
converged at the measured levers" is a legitimate close (ADR-036 D11), provided it is reported
against this rule.

## Not claimed

- No model selection, no SFT quality claim, no refusal fix. The base-model lever measured 0/8
  twice (ADR-034 family, ADR-043); this rung prepares the next lever and measures the baseline it
  must beat — nothing more.
- No device claim of any kind; no latency claim.
- No preamble iteration 6 — the mechanism is refuted (ADR-034 D6) and re-trying it is not a plan.

## Validation

- The pre-stated rule (this commit) exists in history **before** the measurement commit — the
  ordering is the audit.
- Baseline report committed at the named `(model, prompt, grammar, set)` configuration with
  provenance; `docs/evaluation/EVALUATION_INDEX.md` and the scorecard updated.
- Notebook track: three notebooks + runbook + contract artifact; a JVM drift-pin test asserts the
  contract artifact equals the runtime's constants; notebook JSON validity checked.
- `./gradlew test` green at close (count reported per ADR-040's counting rule); guardian pass
  `CLEAR TO PROCEED`; `sh tools/verify-setup.sh` PASS.
