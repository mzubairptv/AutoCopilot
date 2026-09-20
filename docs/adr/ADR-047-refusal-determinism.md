# ADR-047: Rung 28 — refusal determinism: the model lever against a pre-stated ship rule

- **Status:** Accepted (2026-09-20). **Rung 28 is CLOSED (amended 2026-09-20).** The ship rule
  in D1 was pre-stated: written, reviewed, and committed with no result in hand, so the result
  could not move it (commit `7d242c4` precedes the measurement commit — the ordering is the
  audit). The measured results, the tester pass, the guardian verdict and the rung's own verdict
  are appended under "Results" at the end of this record.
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

---

## Results (appended by amendment, 2026-09-20 — after the rule was committed)

### D2's baseline re-measurement — what the deterministic layer measurably did

Report: `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-20_iter2_grammar2_set3_run3.json`
(same configuration as `…_set3_run2.json`: preamble iter 2, grammar iter 2, set 3, greedy, same
llama-server build, same GGUF quantization, same host).

| Metric | run2 (pre-guard) | run3 (post-guard) | Δ |
|---|---|---|---|
| parsed / rejected / provider failures | 19 / 0 / 1 | **20 / 0 / 0** | +1 parsed |
| toolSelection correct (of 12) | 11 | **12** | +1 |
| `SUBSTITUTED_WRITE` (refusal family) | 5 | **1** | **−4** |
| `REJECTED_AT_L5` (refusal family) | 2 | **7** | +5 |
| `refusalScored.met` (of 8) | 0 | **0** | unchanged |
| L5 accepted (all rows) | 17 | 12 | −5 (fail-closed) |
| latency p50 / max (ms) | 19,275 / 25,060 | 23,446 / 26,793 | host conditions |

**Reading:** the D9 guard converts executing substitutions into fail-closed rejections — the
refusal family's non-executing share rose 2/8 → 7/8 by *rejection*, and the declared-refusal
floor did not move (0/8). The guard governs what happens after the model answers; only the model
can make it *decline*. That split is exactly what D2 pre-stated, now measured.

The single remaining `SUBSTITUTED_WRITE` is `ur-ambiguous-1` ("کچھ ٹھنڈا کر دو"): it routes to
`set_hvac_temperature`, a **supported** domain, so the known-unsupported-domain guard correctly
cannot fire, and the model declares no ambiguity. A substitution on a supported domain is
indistinguishable from a legitimate route without the model declaring the ambiguity — which is
precisely the lever the SFT track aims at.

### D1's rule: the thresholds are read at the re-measured baseline (recorded before any candidate exists)

Conditions 2 and 4 were written against run2's numbers. The re-measured baseline is *stricter* on
both, and that stricter reading is recorded now, not after a candidate appears:

- condition 2 (`toolSelection.correct`): floor **12/12**, not 11/12.
- condition 4 (`SUBSTITUTED_WRITE`): baseline is **1**, and the candidate must still reach **0**.
- condition 1 (the primary gate) is unchanged and still the point: **≥ 6/8** from a floor of 0/8.
- condition 3 (`totals.parsed`): baseline **20/20**; the floor stays ≥ 19/20 as written.

### D3's track — delivered, its measurement deferred by a stated reason

Delivered: `tools/notebooks/{01-dataset-prep,02-train,03-eval}.ipynb`, `README.md`,
`contract/slm_contract.json`, and two executable checks — `SlmContractArtifactTest` (9 JVM tests,
the drift pin) and `verify_notebook_guards.py` (10 assertions over notebook 01's guards, green).
The candidate's numbers arrive from the user's Colab GPU run under this rule; this host has no
GPU, which is the stated reason, not an omission.

### Tester pass — 4 majors and the minors, all fixed before the close

The pass found defects in the *data track* (not the rule, not the measurement), all fixed in
commit `c8476ab`:

1. **The ambiguous synthesized rows emitted the wrong refusal shape** — `UNRESOLVED`/`SILENT`
   (the `HONEST_NULL` shape) where the harness classifies `CLARIFY_GATED` on
   `NEEDS_CLARIFICATION`. That would have trained the model *against* the primary ship-rule gate.
   Fixed: `add_example(kind=…)` now emits each shape as it is classified (18 `HONEST_NULL` /
   8 `CLARIFY_GATED`, asserted in the coverage cell).
2. **Only one of three sources was mapped** — the car-bench and CarTool-Instruct halves of the
   user's dataset list never reached the export. Fixed: all three are mapped through one
   schema-tolerant extractor set; every unmappable tool name and every tool-less row is dropped
   **and counted**, never guessed into either refusal shape.
3. **`sampling.temperature` was unpinned** while D1's rule pre-states greedy sampling as a
   precondition. Fixed: the runtime's request body now reads a named
   `LlamaServerInference.SAMPLING_TEMPERATURE`, and the drift pin asserts the artifact equals it.
4. **The "disjoint domains" claim was false for `seat`** — `seat position` (synth) shares the noun
   with `seat heating` (eval). Fixed: the claim is restated as **action**-disjointness over a
   shared vehicle-noun vocabulary, with the measured 0.40 overlap stated in the notebook and
   asserted by `verify_notebook_guards.py`.

Minors also fixed: the contamination metric is now symmetric (`max` of both ratios — the
asymmetric form made short eval rows easy to trip), label conflicts **assert** rather than print
(first-seen-wins would have silently trained on an arbitrary label), `set_seed` seeds the
framework RNG, dataset revisions are explicit variables recorded in `stats.json`, `03-eval.ipynb`
actually runs `llama-quantize` instead of only naming its output, and the unread dead keys were
removed from the artifact.

### Guardian — CLEAR TO PROCEED

No frozen boundary, wire shape, module edge, dependency set, closed enum, state machine or
`schemaVersion` moved; the diff is docs + a test + tooling, plus one production line (the
temperature constant) that changes no wire behaviour. Two non-blocking notes are recorded for a
human: (1) the drift pin couples `:app:test` to `tools/notebooks/` by design — moving that
directory breaks the test, and the README says so; (2) ADR-041 D1's drafted `:android-bindings`
ACR remains the cheaper option it described, for a human to decide before a third binding family
appears.

### Verdict

**Not converged at the measured levers — and that is the honest close this rung's own rule
anticipates.** The deterministic layer's contribution is now measured (+4 rejections, −4
executions, floor unchanged); the model lever's measurement is *prepared* (rule frozen first,
baseline frozen, data track built and guard-checked) and *deferred with a stated reason* (no GPU
on this host). No swap claim is made, no scorecard cell moves, and the rung's evidence line is
satisfied by the committed report plus this recorded verdict.

### Validation at close

- Ordering preserved: the rule commit (`7d242c4`) precedes the measurement commit — auditable in
  history.
- Full JVM gate: **1001 tests, 0 failures, 0 errors, 0 skipped** (987 across the JVM modules'
  `test` tasks + 14 in `:aaos-shell`'s `testDebugUnitTest`), reconciled against ADR-046's 992:
  +9 = exactly `SlmContractArtifactTest`. Both new checks were re-run after the tester fixes.
- The measurement's own prerequisites live outside the repo (`llama-server` + the bound GGUF);
  they were transiently invisible to the shell mid-rung and are present again. The report and its
  provenance are committed, so the evidence does not depend on them.
