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
| `granite_vhal_finetune_kaggle.ipynb` | **Granite 4.0 H 1B (ADR-134) fine-tune for Kaggle, GPU T4 x2 (replaces the Colab notebook, 2026-12-20):** runs in the background with **Save & Run All (Commit)** for up to 12 h, so the laptop can be closed; trains a LoRA on **both** T4s with `torchrun` (DDP; 8 rows per step whatever the GPU count, so checkpoints resume at the same step), `EPOCHS = 1` (~182 steps), a checkpoint uploaded every 40 steps and resumed by the next run (also the Colab runs' checkpoint); data: synthetic rows from the app's VHAL-backed tools in four registers, CarTool-Instruct (MIT, ADR-148), MASSIVE + KVRET refusals/clarifications (ADR-152), every evaluation sentence blocked; memory fixes measured on a T4 (batch 1, Mamba scan chunk 64, gradient checkpointing; no fast Mamba kernels); then merge on CPU, GGUF `Q4_K_M` with llama.cpp `b11539`, upload to the private HF repo `<HF name>/aurocopilot-granite`. `HF_TOKEN` from Kaggle Secrets. Ran on 2026-12-20/21: one epoch on two T4s in 68 min (eval_loss 0.024), GGUF 901,161,760 bytes, sha256 `79c77162…72c2`; scoring stays in the Kotlin harness (section 11). |
| `granite_vhal_finetune_round2_kaggle.ipynb` | **Granite round 2 (2026-12-24), not run yet:** round 1's recipe from the base model, two epochs, its own repository `aurocopilot-granite-round2`, file `granite-4.0-h-1b-vhal-round2-Q4_K_M.gguf`. New category-written rows (ADR-153 D4/D5): fuel/gear/condition → `get_vehicle_state`, fuel used and speed → analytics, Urdu "اے سی + number" → temperature, polite power commands, vague comfort and relative-with-device → "which value?". Synthetic rows 1,019 → 1,366 ("which value?" 71 → 162, Urdu script 196 → 305), generated and conflict-checked on this host. Scored against round 1 on calibration v2 (owed) per its section 11. |
| `granite_vhal_finetune_round3_kaggle.ipynb` | **Granite round 3 (ADR-164), run 2026-12-29, NOT adopted** (61/69 calibration tools, 37/53 refusals; faster than round 2): round 2's recipe with the short five-field answer, 432 rows that answer from a passage (`granite_round3/`), polite fan and volume rows, and no KVRET. Saves to the private repository `aurocopilot-granite-round3`; the file must keep `round3` in its name. |
| `granite_vhal_finetune_round4_kaggle.ipynb` | **Granite round 4 (2026-12-30), not run yet:** round 3's recipe plus rows with a direction and no number ("a bit louder" → ask), look-alike document pairs (`granite_round4/`), missed wording, and the weights with the lowest validation loss are kept. Its rule (section 11) adds `eval/routing/round4_heldout_v1.tsv`, written before the training. Private repository `aurocopilot-granite-round4`; the file must keep `round4` in its name. |
| `granite_vhal_finetune_round4_colab.ipynb` | **The Colab copy of the notebook above (2026-12-31), not run yet:** one T4, a checkpoint every 20 steps, the same rows and the same Hugging Face repository, so a run can move between Colab and Kaggle. Never both at once. |
| `granite_runs/granite_run1_kaggle.ipynb` | **The owner's completed Kaggle run of the notebook above (2026-12-21), outputs kept:** the merge + conversion run (training was done by the run before it and skipped here), GGUF file / bytes / sha256, and the quick look (30/30, not a score). |
| `whisper_small_urdu_cs_finetune_colab.ipynb` | **whisper-small fine-tune for Pakistani Urdu–English speech (ADR-148), for Google Colab (T4):** downloads short clips of `ASLP-lab/UrduSpeech` (code-switched, standard Urdu, Pakistani English) and a small synthetic command set (`ur-IN` voices), blocks every evaluation sentence (fails the run), splits by speaker, trains in **rounds** of about 2–3 hours (one per Colab session: set `ROUND`, Run all; each round adds the next 6 h of speech to the previous round's model, never reusing a clip), stops itself before the time budget, saves checkpoints, models and progress (`roundN/status.txt`) to a private Hugging Face repository (`HF_TOKEN` secret, Write; Drive is not used), compares the original, previous and current round on the same human-checked clips, and exports `ggml-small-urdu-cs-roundN-q5_1.bin` with whisper.cpp v1.9.2. The adoption rule is its last section. Round 1 completed on a T4 on 2026-11-28 (ADR-148). |
| `whisper_small_urdu_cs_finetune_kaggle.ipynb` | **The whisper notebook above, for Kaggle (2026-12-21):** the same cells, with `HF_TOKEN` from Kaggle Secrets, work files in `/tmp`, a 690-min budget, and meant for **Save & Run All (Commit)** in the background. `ROUND = 3` (rounds 1 and 2 ran in Colab; their models are in the same repository). One GPU even on T4 x2, so batches match the earlier rounds. The owner check runs only if the owner attaches the recordings as a private Kaggle dataset (their choice), otherwise it is skipped. Not run yet. |
| `whisper_small_urdu_cs_finetune_kaggle.ipynb`, **round 4 (2026-12-22)** | Round 3 (CER 21.76) was worse than round 2 (19.83), so round 4 **starts from round 2** (`START_FROM = 2`) and changes, together: slices 3+4 (new to round 2's model) plus 25 % replay of slices 1–2; augmented copies (speed 0.9/1.1, generated car rumble / fan hiss at 5–20 dB, background talk from other clips at 10–20 dB; more for Std and EngPk); SpecAugment; the contamination guard no longer drops clips that merely contain "okay" / "yes" / "no"; one spelling per sound in labels (ی/ک, no diacritics; synthetic numbers spoken as words, written as digits); 300 synthetic lines; the training curve and a normalized CER are reported. Test clips and validation speakers unchanged. Stub-tested on this host (guard, labels, augmentation SNRs and lengths); not yet run on Kaggle. Several changes at once: the result shows whether they help together, not which one did. |
| `whisper_rounds/whisper_round4.ipynb` | **Round 4 as run on Kaggle (2026-12-23):** from round 2, 2,000 steps on 17,593 rows (12,547 clips incl. 2,527 replay, 4,813 augmented copies), guard removed 67 (old rule 713). Test CER **19.09** (round 2: 19.83), WER 33.32 (35.07), normalized CER 17.58 (18.39); Std 18.91 (21.21), EngPk 13.26 (13.94), CS 22.76 (22.09). Validation CER swung 27–39 between evaluations while validation loss fell steadily (0.62 → 0.56). Owner check not run in the notebook. Model `round4/ggml-small-urdu-cs-round4-q5_1.bin`, sha256 `ab08911d08082732323108e704a46fe3afc0b4b57e5740f0ac278ad5d43d02d4`. |
| `whisper_round5_partA_download_kaggle.ipynb` | **Whisper round 5, part A (2026-12-31), run this first, Accelerator None:** the clips, noise and synthetic lines of the notebook below, chosen by the same cells, saved as the notebook's output. The first round 5 run spent over four GPU hours on downloads. |
| `whisper_small_urdu_cs_round5_kaggle.ipynb` | **Whisper round 5 (2026-12-23, Set A added 2026-12-29), not run yet:** people reading 60 car commands (a private Kaggle dataset, never in this repository), cut into sentences by `whisper_round5/cut_sentences.py` and three times in training (one clean, two augmented); synthetic lines now write "پر", which the command rules know, not "پہ"; the round-4 notebook plus real noise instead of generated (DEMAND car/bus/metro/street/square/cafeteria, MUSAN noise + music excerpts, RIRS_NOISES small-room echoes cut to 0.25 s), extra read speech (FLEURS Urdu 1.5 h; Common Voice Urdu 2 h only with the `MDC_API_KEY` Kaggle secret, clips never uploaded), and three new test sets never trained on: the same test clips with **held-out** noise at 5/10/15 dB, the FLEURS and Common Voice test splits. `START_FROM = 4`; set 2 if round 4 lost to round 2. Licences in its first cell; DEMAND's Zenodo page names both CC-BY-4.0 and CC-BY-SA-3.0, so treat it as share-alike until decided (`USE_DEMAND`). Stub-tested here (noise bank save/load, augmentation, noisy test set, guard); downloads and training not run. |
| `whisper_set_b_check_colab.ipynb` | **Set B test, Colab, no training (2026-12-29), not run yet:** people who are in no training set, 45 commands, whisper.cpp v1.9.2 `q5_1` with the app's decoding, quiet and with recorded car noise added at 10/5/0 dB (simulated: not a drive); counts sentences understood, "no" heard as "yes" and wrong numbers. People who also recorded Set A, and two computer voices, are shown apart. Recordings are deleted by its last cell and may go to Colab only. |
| `tinyasr_vs_whisper_colab.ipynb` | **TinyASR (Telegram, Apache 2.0, about 30 MB) against round 4, Colab, no training (2027-01-01), not run yet:** Set B and the owner's recordings, quiet and with recorded car noise, through both; sentences understood, "no" heard as "yes", wrong numbers, CPU time and memory. The rule is in its first cell. A first look on the dev host (TinyASR's own WebAssembly build, owner's 42, same key words): 26/42, yes/no 13/15; round 4 has 23 and 12 in ADR-160. Dry-run with stand-in recognizers; the library build and the real models not run there. |
| `whisper_round5/` | `sentences.tsv` (the 105 sentences of the two recording PDFs and their transcripts; `WhisperRound5LabelsTest` reads them with the app's command rules), `cut_sentences.py` (embedded in both notebooks above) and `test_cut_sentences.py`. |
| `whisper_other_models_check_colab.ipynb` | **Other people's Urdu whisper models against ours, Colab (2026-12-28), not run yet:** no training. Fatima6216, abdullah090809, cheetos18 (Roman Urdu) and, once access is granted, Loudness-ai Sukhan (CC-BY-NC, research only), at pinned versions, beside the shipped model and rounds 2 and 4. Table A: the owner's recordings the app's way, every part 2 setting; table B: WER on the 286 test clips of the rounds, with round 4 re-run as a check. Table A decides (the rule is in its first cell). Dry-run here with stand-in tools; the clip choice was checked against the real transcripts (286); downloads, conversion and models not run. |
| `whisper_other_models_check_kaggle.ipynb` | **The notebook above, for Kaggle (2026-12-28), not run yet:** the same tests and scoring; `HF_TOKEN` from Kaggle Secrets, work files in `/tmp`, and the recordings from a **private** Kaggle dataset the owner attaches (it stays in their account until they delete it). Meant for Save & Run All in the background, GPU T4 x2. |
| `whisper_owner_check_colab.ipynb` | **Owner check only, Colab (2026-12-22):** no training; downloads the round models from the private repository, transcribes `eval/audio-owner/*.ogg` (uploaded by hand, deleted at the end, never uploaded anywhere) and prints heard /42, yes/no lost vs base, gate 2, and what each model wrote for file `o38` ("جی نہیں"). The same key-word table as the training notebook. Round 1's model was deleted from the repository by round 3 (it keeps two rounds), so it is skipped if absent. **Part 2 (2026-12-24):** the same recordings through whisper.cpp v1.9.2 and the `q5_1` files the app loads, with the app's decoding (greedy, best-of 2, shortened audio window), changing one setting at a time: language tag `en` / `ur` / `auto`, a car-word hint text, beam 5, the full audio window. **Fixed 2026-12-28, part 2 not yet run to the end:** the build uses 2 jobs (Colab crashed during the build with a bare `-j`); beam size is always passed (`whisper-cli` defaults to 5, the app is greedy) and `-nt` is gone (the app leaves timestamps on); part 1 is off by default, its scores being known (10, 17, 16 of 42). |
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
