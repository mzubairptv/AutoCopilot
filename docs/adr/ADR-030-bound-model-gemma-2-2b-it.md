# ADR-030: The bound SLM is `gemma-2-2b-it` Q4_K_M (replacing `gemma-3n-E2B-it`)

- **Status:** Accepted (2026-09-13)
- **Introduced by:** user direction — "use Gemma 2 2B IT Q4_K_M and replace the current model"
- **Supersedes (in part):** ADR-028 D2's bound-artifact choice (`gemma-3n-E2B-it`). ADR-028's
  seam decisions (D1 the `OnDeviceLlmInference` seam, D3 the engine split, D5 the fake default)
  are untouched and remain in force.
- **Source:** this record

## Background

ADR-028 D2 bound the BASE `gemma-3n-E2B-it` Q4_K_M GGUF (~2.79 GB) at the
`LocalModelProvider` port as the project's first real model. That row is the scorecard's only
MEASURED SLM entry (13/13 decode validity, 13/13 L5, 10/11 tool selection, 0/2 honest
refusal, p50 25.1 s on a CPU host).

Two facts prompted revisiting the choice:

1. **Footprint.** 2.79 GB is a large artifact for the eventual on-device criterion. A
   smaller model at the same task shape is materially easier to package and run, especially
   where host or device memory is constrained.
2. **Host constraint (this machine).** The dev host has **7.4 GB of physical RAM with
   ~1 GB free**. A 2.79 GB model plus an AAOS emulator plus Android does not fit, which
   blocked the planned device rung outright. Halving the artifact is a direct mitigation.

`gemma-2-2b-it` Q4_K_M is **~1.59 GB** — roughly half — at a comparable parameter class
(2.6B dense, versus Gemma 3n E2B's 2B "effective"). It is instruction-tuned, ships a chat
template in the GGUF, and carries the same Gemma license family as the model it replaces.

## Decisions

### D1 — The bound artifact becomes `gemma-2-2b-it` Q4_K_M

- **Repo / file:** `lmstudio-community/gemma-2-2b-it-GGUF` / `gemma-2-2b-it-Q4_K_M.gguf`
- **Size:** 1,708,582,752 bytes
- **sha256:** `e0aee85060f168f0f2d8473d7ea41ce2f3230c1bc1374847505ea599288a7787`

Pinned in all three fetchers (`tools/eval/download_eval_model.py`,
`download_eval_model_parallel.py`, `fetch_eval_model.sh`), each of which verifies the sha256
against the Hugging Face LFS oid and refuses a truncated artifact.

### D2 — The swap is confined to one constant; the engine is untouched

`LlamaServerInference.MODEL_ID` was the only model-specific value in the engine path.
Because the chat template is read from the GGUF itself (never hand-rolled — ADR-028 D2's
failure class), the swap does **not** touch the prompt preamble, the JSON-schema grammar,
`SlmOutputDecoder`, `StructuredGenerationParser`, the provider shell, or any wire shape.
`MODEL_ID` is sent verbatim to llama-server, which matches it against the `-m`/`--alias` it
was started with, so a mismatched server fails closed with a structured AI_ERROR rather than
silently answering from the wrong model.

Two derived strings were made **model-derived rather than hardcoded**, so a future swap
cannot leave a stale name behind:

- the eval report filename is now `build/eval/slm_eval_<MODEL_ID>.json` (was a hardcoded
  `slm_base_e2b_it_eval.json`), and the report's provenance block records the quantization;
- the demo transcript's rung label reads `MODEL_ID` directly.

> **Amended by ADR-032 D2 (additive):** the filename now also carries the *prompt* iteration —
> `slm_eval_<MODEL_ID>_iter<N>.json`. Making it model-derived closed the hole a *model* swap could
> fall through; ADR-032 closed the identical hole for the *prompt*, which had already swallowed
> iteration 3's regression report.

### D3 — This is a BINDING change, not a model selection

**No benchmark has been run for `gemma-2-2b-it`.** Roadmap §30.7 ("never select a production
model without benchmarking") and the scorecard's own decision rule are untouched: the SLM
selection cell still reads `OPEN — MODEL BENCHMARK`, and the Sprint 15 E2B row is retained
as historical evidence rather than overwritten. The scorecard carries a new section stating
the change and the exact procedure to fill the row.

Stated plainly: the platform now *binds* Gemma 2 2B; it has not *chosen* it.

### D4 — The paused SFT track (ADR-024) is now aimed at a superseded base

ADR-024's corpus generator, Colab/Kaggle notebooks and the NaN-loss diagnosis are all built
on **Gemma 3n**. With the runtime bound to Gemma 2 2B, that track targets a base the
platform no longer uses. This ADR **records** the mismatch and does **not** resolve it:
resuming SFT requires a human decision about which base to train against, and possibly a
re-run of the dataset/format pinning ADR-024 D1 established. The notebooks and
`GEMMA3N_NAN_DIAGNOSIS.md` are deliberately left untouched — they are a truthful record of
work done against Gemma 3n.

> **Resolved (2026-09-14 — ADR-031).** The human decision D4 was waiting on was made:
> **remove** the track rather than re-point it. The Gemma 3n generator, notebook track and
> NaN-loss diagnosis are deleted from the repository; this ADR's "Not touched
> (intentionally)" impact list is therefore historical. Also per ADR-031, the bound model
> has now been **benchmarked**, which upgrades this ADR's D3 posture from "BOUND, not
> SELECTED" to a measured candidate row — the selection cell itself stays `OPEN`, exactly as
> §30.7 requires.

## Impact

- **Changed:** `app/.../engine/LlamaServerInference.kt` (MODEL_ID + KDoc),
  `app/.../eval/RealSlmEvalMain.kt` (model-derived report filename, provenance, KDoc),
  `app/.../demo/DemoMain.kt` (model-derived rung label), the three eval fetchers,
  `tools/notebooks/README.md` (runbook), `docs/evaluation/MODEL_SELECTION_SCORECARD.md`,
  `docs/adr/ADR_INDEX.md`.
- **Not changed:** the `OnDeviceLlmInference` seam, `OnDeviceSlmProvider`, the prompt
  preamble, the grammar, the decoder, the validator, every wire shape, the frozen
  architecture, and the deterministic-fake default (ADR-028 D5). No new module edge.
- **Not touched (intentionally):** `docs/adr/ADR-024-...`, `docs/evaluation/GEMMA3N_NAN_DIAGNOSIS.md`,
  `data/language/generate_sft_dataset.py`, and the Gemma 3n notebooks — see D4.

## Migration / Risk / Validation

- **Migration:** none for code — one constant. Operators must re-download the model and
  restart llama-server with the new GGUF; the old E2B artifact is no longer referenced.
- **Risk — unbenchmarked swap (medium, accepted and recorded).** A 2B-class model may
  degrade tool routing and refusal behaviour relative to the measured E2B row. Mitigation:
  the scorecard row is explicitly marked NOT YET BENCHMARKED, and the harness is one command
  away. This is a *deliberate* acceptance of an unmeasured binding, not an oversight.
- **Risk — a live llama-server running the old model (low).** `MODEL_ID` is sent verbatim, so
  a stale server produces a fail-closed AI_ERROR, never a wrong-model answer.
- **Risk — SFT track drift (low, recorded).** See D4.
- **Validation:** `./gradlew test` stays green (the swap touches no tested contract); the
  Gradle gate is unaffected because the engine is never exercised by it. The benchmark is
  the outstanding validation, and it is explicitly pending.
