# `tools/notebooks/` — the SFT/data track (ADR-047 D3)

The supervised-fine-tuning track for the **bound** `gemma-2-2b-it`, re-aimed at the bound base
by ADR-047 D3 (ADR-036 D11's rule; ADR-031's removal is reversed *for the bound base* — the
deleted ADR-024 generator targeted `gemma-3n-E2B-it` and re-running it against a superseded base
was never a shortcut).

## The files

| File | What it is |
|---|---|
| `contract/slm_contract.json` | **The single source of truth** for the training/inference contract: model id, envelope preamble, decode schemas, prompt template, tool catalog, sampling. The runtime reads its Kotlin constants; the notebooks read this file; `app/src/test/.../SlmContractArtifactTest.kt` asserts every value is **equal** — the pin that makes a Python-side drift a red test instead of a silent train/serve mismatch. **The artifact lives outside the Gradle build** and the test reaches it by a repo-root walk (`user.dir` → `settings.gradle.kts` sentinel, the repo's established convention). Moving or deleting `tools/` therefore breaks `:app:test` **by design** — the failure is the pin doing its job, not a build defect. |
| `01-dataset-prep.ipynb` | Ingests all three sources (`Senthi1Kumar/nova-iva-toolcalls-v0.2`, `autoharness/CarTool-Instruct`, `johanneskirmayr/car-bench-dataset`), inspects their schemas (never assumes), maps onto the 8-tool catalog + envelope, dedupes, **asserts** on label conflicts, synthesizes refusal coverage, runs the contamination guard, exports `train.jsonl`/`val.jsonl` + `stats.json`. |
| `02-train.ipynb` | QLoRA SFT of `gemma-2-2b-it` on Colab/T4. The system message is the contract's preamble, the user message is the contract's rendered prompt, the assistant message is the envelope — training format = inference format, asserted across a sample of examples. |
| `03-eval.ipynb` | Merges the adapter, converts to GGUF (f16 → Q4_K_M), and prints the **host** harness command. It scores nothing. |
| `granite_vhal_finetune_colab.ipynb` | **Granite 4.0 H 1B (ADR-134) for Google Colab or Kaggle (auto-detected; Kaggle runs up to 12 h in the background), in one self-contained notebook:** trains `EPOCHS = 1` (182 steps, ~2.2 h on a T4: no fast Mamba kernels) over as many sessions as it takes, resuming from the checkpoint uploaded every 40 steps; generates a synthetic dataset from the app's VHAL-backed tools in four registers, adds real VHAL-property rows from `autoharness/CarTool-Instruct` (MIT, pinned, mapped onto the app's tools; ADR-148), adds "not supported" and "which value?" rows from MASSIVE 1.1 (`ur-PK` + `en-US`, CC-BY-4.0) and KVRET (Stanford in-car dialogues via ConvLab, **licence not stated**, switch `USE_KVRET`), both pinned on Hugging Face and capped so refusals stay near 29 % (section 6c), blocks every evaluation sentence (set 5, calibration, spoken corpus, hold-out), trains a LoRA on a T4 GPU, saves to a private Hugging Face repository (`HF_TOKEN` secret, Write) and resumes from it after a disconnect, and exports a Q4_K_M GGUF with llama.cpp `b11539`. The rule for adopting the result is in its last section. Never run on a GPU; its data cells were dry-run on CPU. It embeds the contract, so regenerate it if the prompt or grammar changes. |
| `whisper_small_urdu_cs_finetune_colab.ipynb` | **whisper-small fine-tune for Pakistani Urdu–English speech (ADR-148), for Google Colab (T4):** downloads short clips of `ASLP-lab/UrduSpeech` (code-switched, standard Urdu, Pakistani English) and a small synthetic command set (`ur-IN` voices), blocks every evaluation sentence (fails the run), splits by speaker, trains in **rounds** of about 2–3 hours (one per Colab session: set `ROUND`, Run all; each round adds the next 6 h of speech to the previous round's model, never reusing a clip), stops itself before the time budget, saves checkpoints, models and progress (`roundN/status.txt`) to a private Hugging Face repository (`HF_TOKEN` secret, Write; Drive is not used), compares the original, previous and current round on the same human-checked clips, and exports `ggml-small-urdu-cs-roundN-q5_1.bin` with whisper.cpp v1.9.2. The adoption rule is its last section. Round 1 completed on a T4 on 2026-11-28 (ADR-148). |
| `whisper_rounds/whisper_round1.ipynb`, `whisper_round2.ipynb`, `whisper_round3.ipynb` | **Ready-to-run copies of the whisper notebook above with `ROUND` preset to 1, 2 and 3** (the owner's request), identical to it in every other cell. Upload one to Colab and Run all. Regenerate them whenever the main notebook changes: they are copies, not separate notebooks. **`whisper_round1.ipynb` and `whisper_round2.ipynb` are now the owner's completed runs of 2026-12-19, outputs kept (ADR-151)**: their code is the cfeef41 notebook unchanged (round 2's run skipped the owner check, which round 3 covers); to run either again, regenerate it from the main notebook with `ROUND` set and outputs cleared. |
| `verify_notebook_guards.py` | **Dev-host check (no GPU, no network, stdlib only):** `py verify_notebook_guards.py` executes notebook 01's pure-logic cells with the loader/Colab cells stubbed and asserts the guards behave as documented — the contamination threshold (including the `turn on the wipers` 0.75 case), both refusal shapes (18 `HONEST_NULL` / 8 `CLARIFY_GATED`), that no ambiguous row answers with `SILENT`, and the `0.40` seat-overlap claim the notebook's own comment makes. Self-cleaning: it restores the contract copy and removes the `sft_data/` it writes. Run it after editing notebook 01 — it is the only executable check on the notebook's guards on this host. |

## The rules the notebooks encode

1. **Contamination:** no eval row, no eval-row text, no paraphrase may enter training. The
   20 eval utterances are a blocklist in notebook 01; the guard asserts zero overlap and zero
   ≥80%-token near-duplicates (symmetric ratio — `max(|A∩B|/|A|, |A∩B|/|B|)`), and fails the run.
2. **Refusal coverage is synthesized in both shapes, and they are not collapsed:** unsupported →
   `null` tool + `UNRESOLVED`/`SILENT` (the `HONEST_NULL` shape); ambiguous →
   `null` tool + `NEEDS_CLARIFICATION`/`ASK_CLARIFICATION` (the `CLARIFY_GATED` shape — the
   harness classifies on `NEEDS_CLARIFICATION`). Teaching an ambiguous request to answer with
   silence would train *against* the primary ship-rule gate.
3. **The synthesizer's disjointness claim is action-disjointness, not vocabulary-disjointness:**
   the unsupported domains are sunroof / wipers / door locks / mirrors / trunk / seat *position*;
   the eval set names interior lights / windows / seat *heating*. `seat position` shares the noun
   with the eval row's `seat heating` — different requests, and the near-duplicate guard scores it
   0.40, well under threshold. Stated plainly so a reviewer re-checks rather than trusts the word
   "disjoint".
4. **Scoring is single-sourced in the Kotlin harness** (`RealSlmEvalMain`). A notebook-side score
   would be a second opinion; a divergence is a defect in the notebook by definition.
5. **The ship rule is ADR-047 D1** — `refusalScored.met ≥ 6/8` AND `toolSelection.correct ≥ 11/12`
   (re-measured baseline 12 — read the stricter value, ADR-047 D2) AND `totals.parsed ≥ 19/20` AND
   zero `SUBSTITUTED_WRITE` (re-measured baseline 1), all on the identical harness configuration.
   Any miss = stay bound, recorded.
6. **The candidate is measured under its own name** (`--model-id=`), or the run is not committed
   (ADR-034 D2 / ADR-043).

## Colab runbook

1. Upload `contract/slm_contract.json` (or clone the repo) → run `01-dataset-prep.ipynb`
   (CPU runtime is fine). **Read the schema printout** in cell 4 and the drop counters in cell 5:
   the extractors try known field names, and every unmappable tool name or tool-less row is
   dropped **and counted** rather than guessed. Confirm the counts before trusting the export.
2. Switch to a **T4 GPU** runtime; accept the `google/gemma-2-2b-it` license on HF; run
   `02-train.ipynb`. Watch the format-equality assert — if it fires, stop; the template changed.
3. Run `03-eval.ipynb` on the GPU runtime; download `gemma-2-2b-it-sft-Q4_K_M.gguf`.
4. On the dev host: serve the candidate (`llama-server … --port 8083 --load-mode mlock`), build
   the harness (`.\gradlew.bat :app:installDist`), and run the printed command. Commit the report
   to `docs/evaluation/` on the next run axis (delete-then-copy), then apply the ADR-047 D1 rule
   and amend ADR-047 with the verdict — swap or stay bound, either way recorded.

## Reproducibility

- The split seed is fixed (`20260920`), and `02-train.ipynb` calls `set_seed` so LoRA init and
  dropout draws are seeded too — two runs of the same notebook produce the same adapter.
- **The source datasets are not yet pinned to commit SHAs**: `NOVA_REVISION` / `CARBENCH_REVISION`
  default to `'main'` and are recorded as such in `stats.json`. A frozen training set needs a
  frozen source — set both to the SHAs you pick (cell 4 prints the resolved revision) before a run
  whose result you intend to commit.
- `CarTool-Instruct` is cloned at `--depth 1` from `main`; pin the clone commit the same way.

## Honest limits

- These notebooks were **not executed on the dev host** (no GPU; the SFT run is a Colab job by
  design). Their correctness rests on the in-notebook asserts and the drift pin (8 JVM tests,
  green), not on a run that has happened here. The first real execution will find whatever that
  finds — and the asserts are written to fail loudly rather than silently produce a mis-shaped
  dataset.
- The three sources' schemas are inspected at run time; the extractors cover common field shapes
  and count every drop. The mapping table is deliberately explicit: an unmappable foreign tool
  name is dropped, never guessed into the catalog.
- The synthesized refusal examples are **generated, not measured**: they teach the refusal shapes
  on requests the eval set never names. Whether they move `refusalScored.met` is exactly what the
  candidate measurement decides — no claim is made here.
