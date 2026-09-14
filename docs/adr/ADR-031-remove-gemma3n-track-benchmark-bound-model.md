# ADR-031: The Gemma 3n track is removed, and the bound `gemma-2-2b-it` is benchmarked

- **Status:** Accepted (2026-09-14)
- **Introduced by:** user direction — "identify the current sprint and complete the SLM
  integration part, remove the previous parts, we are now going for gemma 2 b it model and
  integrate it for now"
- **Supersedes:** the *artifacts* of ADR-024 (its decisions stand as written)
- **Resolves:** ADR-030 D4 (the recorded-but-unresolved SFT-base mismatch)
- **Amends:** ADR-028 (the Gemma 3n artifacts it references no longer exist), ADR-030 D3
  (BOUND-but-unmeasured → BOUND-and-measured)
- **Source:** this record

## Background

Two threads were left open when Sprint 17 (ADR-030) closed:

1. **The track pointed the wrong way.** ADR-030 D4 recorded that ADR-024's SFT track — its
   dataset generator, Colab/Kaggle notebooks and NaN-loss diagnosis — is built on **Gemma 3n**,
   while the runtime had just been re-bound to **Gemma 2 2B**. D4 explicitly deferred the
   resolution to a human: resume against a new base, or drop the track.
2. **The bound model was unmeasured.** ADR-030 D3 stated plainly that the swap was a *binding*,
   not a *selection*, and that no numbers existed for `gemma-2-2b-it`. Roadmap §30.7 and the
   scorecard's `OPEN — MODEL BENCHMARK` cell were left untouched, correctly.

The human resolved (1) as **remove** rather than re-point, and asked for (2) to be closed by
actually running the harness — i.e. to finish the SLM integration rung rather than leave it
half-verified.

## Decisions

### D1 — The Gemma 3n track is deleted from the repository

Removed at the user's direction:

| Removed | What it was |
|---|---|
| `tools/notebooks/Gemma3N_4B_AAOS_Conversational.ipynb` | Colab T4 fine-tuning notebook |
| `tools/notebooks/Gemma3N_4B_AAOS_Conversational_kaggle.ipynb` | Kaggle twin |
| `tools/notebooks/build_kaggle_nb.py` | generator for the Kaggle twin |
| `tools/notebooks/_archive/` (3 patch scripts) | one-shot patches that produced them |
| `docs/evaluation/GEMMA3N_NAN_DIAGNOSIS.md` | the NaN-loss root-cause write-up |
| `data/language/generate_sft_dataset.py` | the corpus generator (ADR-024 D1/D2/D3) |
| `docs/evaluation/slm_base_e2b_it_eval_2026-09-12.json` | the E2B measured report |

**What survives, and why:** every *decision* those artifacts implemented — byte-pinned
runtime prompt format (ADR-024 D1), expansion-not-duplication sizing (D2), speaker-disjoint
splits + frozen-test governance (D3), the coverage matrix (D4) — remains valid for any future
SFT track regardless of base model, and remains on record in ADR-024. The removed files are
recoverable from git history (last present in `92255fe`).

**Runbook relocated, not deleted.** `tools/notebooks/README.md` was mostly Gemma 3n track
documentation, but it also carried the *bound model's* runbook (download → verify → start
llama-server → demo → eval). That part is still needed, so it moved to `tools/eval/README.md`
and the rest was dropped. All in-tree pointers were repointed
(`LlamaServerInference`, `RealSlmEvalMain`, `download_eval_model.py`), so no doc reference
dangles.

**Accepted information loss (recorded, not hidden).** The NaN-loss diagnosis was prose derived
from a GPU run — its *findings* are summarized in ADR-024 D5's correction note and the
generator's fix pattern survives in git history, but the detailed write-up is not in HEAD.
Anyone resuming SFT now has one more thing to re-derive than they did yesterday. That is the
cost of the removal, stated rather than discovered later.

### D2 — The bound model is benchmarked, and the row is filled

The harness (`RealSlmEvalMainKt`, decoder-rule-strict, never the Gradle gate) ran live against
the bound artifact:

- **Artifact:** `gemma-2-2b-it-Q4_K_M.gguf`, 1,708,582,752 bytes, sha256
  `e0aee85060f168f0f2d8473d7ea41ce2f3230c1bc1374847505ea599288a7787` — **verified on the
  measuring machine** before the run.
- **Environment:** llama.cpp build 10930 (commit 56381e407), CPU x86_64, 6 threads,
  `n_ctx=2048`, this same host class as the E2B row it replaces (so the comparison is like
  for like).
- **Result:** 13/13 PARSED, 10/13 L5-accepted, 9/11 tool selection, **0/2 honest refusal**,
  registers 5/5 · 3/3 · 3/3 · 2/2, latency p50 21.4 s / max 23.6 s.
- **Artifact committed:** `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter2.json`; the
  reading and the findings live in `MODEL_SELECTION_SCORECARD.md`. (Written as
  `slm_eval_gemma-2-2b-it_2026-09-14.json` at the time — ADR-032 D2 made the report filename
  prompt-derived, `slm_eval_<model>_iter<N>.json`, because this run is preamble **iteration 2**
  and the old name could not distinguish it from a later iteration's numbers.)

The E2B row and its report were **replaced** rather than retained (D1). The scorecard states
that plainly and compares the two runs in its findings, so the replacement is legible rather
than silent.

### D3 — The benchmark is evidence, not a selection

The selection cell still reads `OPEN — MODEL BENCHMARK`. §30.7's rule is per-candidate:
measuring the bound model fills *its* row, it does not close the family. Other candidates
(Phi / Qwen / Llama-class, or a fine-tuned variant of this base) may be measured on the same
harness, and the decision rule in the scorecard is unchanged.

### D4 — The `"null"`-string finding is recorded; the prompt is deliberately NOT changed

The run surfaced a precise defect: on three rows the model emitted `"requestedTool": "null"` —
the JSON **string** — instead of JSON `null`, i.e. it declines to pick a tool but mis-encodes
the decline. All three failed closed (the L5 validator rejects the unknown tool name), so it is
a correctness gap at the model boundary, not a safety gap.

The obvious fix is a deterministic prompt change (say "JSON null, not the string \"null\"" in
the preamble). **It is not applied in this ADR on purpose**: applying it without a re-run would
leave the published numbers describing a prompt configuration that no longer exists. Prompt
change + re-run is a separate, explicitly-decided piece of work — recorded here as the
highest-value next step, not smuggled into this one.

## Impact

- **Removed:** the seven file groups listed in D1 (plus the now-empty `data/` and
  `tools/notebooks/` trees).
- **Added:** `tools/eval/README.md` (the bound model's runbook),
  `docs/evaluation/slm_eval_gemma-2-2b-it_2026-09-14_iter2.json` (the measured report).
- **Changed:** `docs/evaluation/MODEL_SELECTION_SCORECARD.md` (measured row replaced, findings
  added), `docs/adr/ADR-024/028/030` (additive supersession/amendment notes only — no frozen
  decision text rewritten), `docs/adr/ADR_INDEX.md`, `GETTING_STARTED.md`,
  `docs/evaluation/EVALUATION_INDEX.md` (SLM row), and three in-tree pointers to the moved
  runbook.
- **Not changed:** the `OnDeviceLlmInference` seam, `OnDeviceSlmProvider`, the prompt preamble,
  the grammar, the decoder, the validator, every wire shape, the frozen architecture, and the
  deterministic-fake default (ADR-028 D5). **No new module edge.** No code change was needed
  to benchmark: the binding ADR-030 installed was already the right one.

## Migration / Risk / Validation

- **Migration:** none in code. Operators already use the pinned `gemma-2-2b-it` GGUF; the
  removed artifacts were never on the runtime path.
- **Risk — information loss in-tree (low, accepted).** See D1: the NaN-diagnosis prose leaves
  HEAD but stays in git history and in ADR-024's correction note.
- **Risk — a single measured candidate read as a selection (low).** Mitigated by the status
  line, the registry row and the decision rule in the scorecard all saying otherwise.
- **Risk — the `"null"` defect persists because the fix is deferred (medium, accepted and
  recorded).** It fails closed, so the exposure is degraded refusal UX, not unsafe execution.
- **Validation:** `./gradlew test` green (the removals touch no compiled path; the three
  pointer edits are KDoc/docstring only); the live harness run itself on the sha256-verified
  bound artifact; §28 demo on the bound model recorded in the scorecard.
