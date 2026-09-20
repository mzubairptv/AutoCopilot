# `tools/notebooks/` — the SFT/data track (ADR-047 D3)

The supervised-fine-tuning track for the **bound** `gemma-2-2b-it`, re-aimed at the bound base
by ADR-047 D3 (ADR-036 D11's rule; ADR-031's removal is reversed *for the bound base* — the
deleted ADR-024 generator targeted `gemma-3n-E2B-it` and re-running it against a superseded base
was never a shortcut).

## The files

| File | What it is |
|---|---|
| `contract/slm_contract.json` | **The single source of truth** for the training/inference contract: model id, envelope preamble, decode schemas, prompt template, tool catalog, sampling. The runtime reads its Kotlin constants; the notebooks read this file; `app/src/test/.../SlmContractArtifactTest.kt` asserts every value is **equal** — the pin that makes a Python-side drift a red test instead of a silent train/serve mismatch. |
| `01-dataset-prep.ipynb` | Ingests the three sources (`Senthi1Kumar/nova-iva-toolcalls-v0.2`, `autoharness/CarTool-Instruct`, `johanneskirmayr/car-bench-dataset`), inspects their schemas (never assumes), maps onto the 8-tool catalog + envelope, dedupes, deconflicts, synthesizes refusal coverage over domains **disjoint** from the eval rows, runs the contamination guard, exports `train.jsonl`/`val.jsonl` + `stats.json`. |
| `02-train.ipynb` | QLoRA SFT of `gemma-2-2b-it` on Colab/T4. The system message is the contract's preamble, the user message is the contract's rendered prompt, the assistant message is the envelope — training format = inference format, asserted in-notebook. |
| `03-eval.ipynb` | Merges the adapter, converts to GGUF (f16 → Q4_K_M), and prints the **host** harness command. It scores nothing. |

## The rules the notebooks encode

1. **Contamination:** no eval row, no eval-row text, no paraphrase may enter training. The
   20 eval utterances are a blocklist in notebook 01; the guard asserts zero overlap and zero
   ≥80%-token near-duplicates, and fails the run, not just a warning.
2. **Scoring is single-sourced in the Kotlin harness** (`RealSlmEvalMain`). A notebook-side score
   would be a second opinion; a divergence is a defect in the notebook by definition.
3. **The ship rule is ADR-047 D1** — `refusalScored.met ≥ 6/8` AND `toolSelection.correct ≥ 11/12`
   AND `totals.parsed ≥ 19/20` AND zero `SUBSTITUTED_WRITE`, all on the identical harness
   configuration. Any miss = stay bound, recorded. The candidate is measured against the baseline
   **re-run at the current code state** (ADR-047 D2), never against an old report.
4. **The candidate is measured under its own name** (`--model-id=`), or the run is not committed
   (ADR-034 D2 / ADR-043).

## Colab runbook

1. Upload `contract/slm_contract.json` (or clone the repo) → run `01-dataset-prep.ipynb`
   (CPU runtime is fine). **Read the schema printout** in cell 4 and confirm the two extractor
   functions in cell 5 match the sources' actual fields before trusting the export.
2. Switch to a **T4 GPU** runtime; accept the `google/gemma-2-2b-it` license on HF; run
   `02-train.ipynb`. Watch the format-equality assert — if it fires, stop; the template changed.
3. Run `03-eval.ipynb` on the GPU runtime; download `gemma-2-2b-it-sft-Q4_K_M.gguf`.
4. On the dev host: serve the candidate (`llama-server … --port 8083 --load-mode mlock`), build
   the harness (`.\gradlew.bat :app:installDist`), and run the printed command. Commit the report
   to `docs/evaluation/` on the next run axis (delete-then-copy), then apply the ADR-047 D1 rule
   and amend ADR-047 with the verdict — swap or stay bound, either way recorded.

## Honest limits

- These notebooks were **not executed on the dev host** (no GPU; the SFT run is a Colab job by
  design). Their correctness rests on the in-notebook asserts and the drift pin, not on a run
  that has happened here. The first real execution will find whatever that finds — and the asserts
  are written to fail loudly rather than silently produce a mis-shaped dataset.
- The three sources' schemas are inspected at run time; the default extractors cover common
  field shapes, and the mapping table is deliberately explicit (an unmappable foreign tool name is
  **dropped and counted**, never guessed into the catalog).
- The synthesized refusal examples are **generated, not measured**: they teach the refusal shape
  on domains the eval set never names. Whether they move `refusalScored.met` is exactly what the
  candidate measurement decides — no claim is made here.
