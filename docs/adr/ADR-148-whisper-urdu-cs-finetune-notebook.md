# ADR-148 — A Colab notebook to fine-tune whisper-small on Pakistani Urdu–English speech

**Status:** accepted 2026-11-21. The owner asked for it ("hme fine tuning krni pre gi, prepare a notebook ... dataset you
have to find yourself (urdu english mix)"). **Kind:** ADR, tooling only. No app code, wire type, module edge, permission or
dependency changes; the shipped model stays small-q5_1 (ADR-138, ADR-147) until the adoption rule below is met.

## Why

On the owner's 42 recordings (ADR-147's table) every model size missed "AC" said in Roman Urdu, Urdu number words
("bais", "bees", "teen"), "brake" and "door". That is an accent and code-switching gap, which fine-tuning addresses.

## Decisions

- **D1 — Data found and checked on 2026-11-21:** `ASLP-lab/UrduSpeech` (89.4 h Urdu–English code-switched, 59.2 h
  standard Pakistani Urdu, 7.3 h Pakistani-accented English; Urdu-script transcripts; CC-BY-4.0 per its card body; 101 GB,
  so the notebook downloads only short clips up to an hour budget). Optional: `google/fleurs` `ur_pk` (skipped if it does
  not load). Rejected: CS-FLEURS (non-commercial, no confirmed Urdu pair), SpecDox (gated), HiACC (Hinglish, non-commercial).
- **D2 — A small synthetic in-car set**, edge-tts `ur-IN` voices only (the eval corpora use `ur-PK` and `en-*`), values
  the owner's recordings never use, capped at 15 % of training.
- **D3 — The contamination guard fails the run:** the 100 sentences of the spoken corpus, its hold-out and the owner's
  recordings are blocked on exact match or ≥ 0.8 symmetric token overlap (this folder's rule). Dry-run on this host: it
  blocks the eval sentences and 60 of 390 sampled synthetic rows that were near-copies of them.
- **D4 — Speaker-disjoint validation/test split**, asserted.
- **D5 — Output in the app's format:** ggml, `q5_1`, whisper.cpp v1.9.2 (the version the app links), with a SHA-256.
- **D6 — The adoption rule, fixed before any result:** lower test-speaker CER than base; more owner sentences heard with no
  yes/no regression; ADR-138's `asr_scan` rule (A1 = 0); no more than 10 % slower at ADR-147's window. Adoption is a new ADR.

## Fixed after the owner's first Colab run (2026-11-21)

The owner's run stopped with an error (text not shared). Checked against the real repository (73,728 files) and Colab:
- the synthetic-voice cell used `asyncio.get_event_loop().run_until_complete`, which fails under Colab's running loop —
  edge-tts now runs as a command, and ffmpeg writes 16 kHz mono WAV;
- **682 clip names repeat across corpus folders**, so a name-only lookup could pair a clip with another transcript — a clip
  is now found only in its own transcript's `audio/` folder (case-insensitive: 2,165 files end in `.WAV`);
- clips were fetched one request at a time — now 16 in parallel, with retry on a rate limit, resuming what is on disk;
- the quantiser's target is `whisper-quantize` in v1.9.2, not `quantize`;
- the test set is now the dataset's own human-checked `benchmark/` folder (`ground_truth`), an equal share of each part;
  validation stays speaker-held-out;
- the Hugging Face token is read from a Colab secret (`HF_TOKEN`), never from a cell.
The data cells (listing, transcript reading, clip lookup, download, guard, split) were dry-run on this host against the
real repository with a tiny budget: clips resolved and downloaded, the guard ran, the split asserted.

## Rounds, progress and a time budget (2026-11-21, the owner's request)

The owner's first run was still downloading after 1 h 14 min (43 h of audio, about 30,000 files) and asked for runs of at
most 2–3 hours, trained progressively, with visible progress. The whisper notebook is now **one round per session**:
- `ROUND` is the only setting changed between sessions. Round 1 starts from `openai/whisper-small`; round N from round
  N-1's model on Drive (it refuses to start if that model is absent). Each round trains on the next **6 h** of speech
  (CS 70 % / Std 22 % / EngPk 8 %), about 5,000 clips, at most 800 steps.
- Every clip has a fixed place in a fixed shuffle, so **no clip is used in two rounds** (dry-run: rounds 1, 2 and 3 share
  0 clips). 1,528 duplicate listings in the transcript files are dropped first; without that, rounds 1 and 2 shared 50.
- Validation speakers (240 clips) are chosen once from a fixed seed and never trained in any round (dry-run: 0 leaked).
  The test set is the same 300 human-checked benchmark clips every round (100 per part), so rounds are comparable.
- Short-clip data available (≤ 10 s, after duplicates): CS 23.6 h, Std 26.1 h, EngPk 3.3 h — about 6 rounds of CS.
- **Time budget:** training stops itself, saving, when the session reaches `SESSION_MINUTES - RESERVE_MINUTES`
  (165 − 35 min), leaving time to test and convert. Every stage prints `[minutes] round N: …` and appends it to
  `roundN/status.txt` on Drive. A round already trained skips to testing after a disconnect.
- Every round tests the original, the previous round and this round on the same clips, keeps `progress.json`, writes
  `ggml-small-urdu-cs-roundN-q5_1.bin`, and prints a summary for Claude. Old checkpoints are deleted once a round's
  model is saved; only the last two rounds' models are kept on Drive.
- FLEURS was dropped (time; it was optional).

The Granite notebook (ADR-134) got the same monitoring: stage lines to `status.txt` on Drive, a time-budget stop
(150 − 30 min), and batch 4 × accumulation 2 (the same 8 rows per update, half the GPU memory). Its data is 1,163
synthetic rows built in the notebook (dry-run on this host), so it needs no rounds.

## Granite gets real VHAL data: CarTool-Instruct (2026-11-21, the owner's request)

The owner asked that the Granite notebook use a VHAL dataset. Searched 2026-11-21: no dataset of VHAL commands in the
app's own format exists. The closest real one is [`autoharness/CarTool-Instruct`](https://huggingface.co/datasets/autoharness/CarTool-Instruct)
(MIT, 9,509 English rows, revision `f7e28ff1…` pinned), generated from real Android VHAL property definitions by the
CarToolForge authors (the reference app of the property-bridge port); every answer is a VHAL property call. Section 6b of
the Granite notebook maps it onto the app's tools: HVAC temperature/fan/power writes, HVAC reads to `get_hvac_state`,
fuel/battery/range/speed/tyre reads to `get_vehicle_state`, and writes to properties the app does not control to the
"not supported" refusal. Dropped, never guessed: seat- or side-specific sentences (875; the dataset's HVAC rows target
one seat and the app's tools have none), multi-call requests mixing actions (2,200), calls with no app tool (587), values
not said or out of range, and sentences whose answer would differ from a synthetic row's. Refusals are capped at 150.
Dry-run on this host with the real file: **341 CarTool rows kept** (150 refusals, 161 reads, 31 writes) beside 1,019
synthetic rows; refusals are 19 % of all rows (uncapped at 300 they were 27 %). The evaluation blocklist applies to them.
Considered and not used: CAR-bench (MIT, but 100 multi-step agent tasks), nova-iva-toolcalls (gated, licence "other").

## Fixed after the owner's first round-1 T4 run (2026-11-27, commit cf104fb)

The owner sent the run notebook. Download (24 min), synthesis (after the owner's own patch cells), the guard (train
4,814, validation 206, test 286) and feature extraction finished; the run stopped at the label-length filter
(`Filtering labels 0/4814`, no error text saved). Fixed:
- **Out of memory at the filter:** the features (~4.6 GB for the train split) were kept in RAM, and the row-wise filter
  decoded 1,000 feature matrices at a time into Python lists. Features are now written to the VM's disk, and the
  448-token check reads only the labels column.
- **Every synthetic line failed:** the service now refuses edge-tts 6.1.18. Pinned 7.3.1, which worked in the owner's
  patch cell. It runs with the notebook's own Python, with retries, a WAV check and the real clip length, 4 lines at a
  time. The owner's three patch cells were folded into the original cell.
- **142 clips lost to HTTP errors** at 16 download threads, likely Hugging Face's rate limit. Now 8 threads, growing
  back-off and one slower retry pass capped at 15 minutes; the error code is printed.
- **Not reached, fixed in advance:** non-reentrant gradient checkpointing with `use_cache` off; `processing_class`
  in place of the deprecated `tokenizer`; `-100` padding in predictions decoded as pad; resume can read the Trainer's
  RNG state under torch ≥ 2.6 (`weights_only`); testing reads features as tensors; the owner check frees GPU memory
  between models; conversion fills `max_length` in config.json (newer transformers saves it to
  `generation_config.json`) and the tokenizer's `vocab.json` / `added_tokens.json` from the base model.
Checked here: every cell's syntax. The local test of the features cell could not run because the package install timed
out on this host. Training, testing and conversion have still never run on a GPU.

## Round 1 completed on a T4 (2026-11-28)

The owner sent the run notebook (`whisper_small_urdu_cs_finetune_colab_FIXED.ipynb`, the cf104fb notebook plus one added
cell that raised `SESSION_MINUTES` to 215; not kept in the repository, at the owner's request). Every cell ran; 104 min in this session. Training resumed from a step-200
checkpoint left on Drive by an earlier session that disconnected.
- **Data:** transcripts CS 23.7 h, Std 26.2 h, EngPk 3.3 h (1,528 duplicate listings dropped); round clips 5,053 (6.0 h),
  validation 240 from 18 speakers, test 300. Download 24.8 min at 8 threads: 32 clips missed, all 32 recovered on the
  retry pass. Synthetic commands 150, 0 failed. The guard removed 281; **train 4,922, validation 234, test 286**.
- **Training:** 800 of 800 steps (batch 16, about 2.6 epochs of the round), 57 min for the resumed part on the T4; the best
  checkpoint by validation CER was loaded at the end.

| Step | Train loss | Val loss | Val WER | Val CER |
|---|---|---|---|---|
| 400 | 0.426 | 0.662 | 58.2 | 43.1 |
| 600 | 0.428 | 0.642 | 58.7 | 45.6 |
| 800 | 0.312 | 0.645 | 56.0 | 41.5 |

- **Test (the 286 human-checked benchmark clips, HF fp16, greedy, language `urdu`):**

| Model | CER | WER |
|---|---|---|
| openai/whisper-small | 92.69 | 116.29 |
| round 1 | **24.67** | **40.60** |

- **Converted:** `ggml-small-urdu-cs-round1-q5_1.bin`, SHA-256
  `84896718356bcb44d261ea8e82d73092214482f885aac0991ec28c12317ea1d5`, on the owner's Drive (`aurocopilot_whisper/round1/`).
- **The model was lost (found 2026-11-30):** the owner's Drive has only `round1/split.json` and `status.txt`; `final/`,
  `train_info.json`, `model.sha256` and the `.bin` never reached it, although the notebook read them back on the VM.
  Likely cause: the Drive filled up (checkpoints ~3 GB each, deleted ones kept in Trash) and the Drive mount dropped
  uploads without an error; the notebook also never flushed Drive before the session ended. Fixed: a 10 GB free-space
  check at the start and `drive.flush_and_unmount()` at the end. **Round 1 is to be re-run**; the numbers above stand as
  the record of what that run measured.
- **Re-run attempt, 2026-12-01:** `round1/final/config.json` was on Drive but no weights file, so the notebook took the
  round as trained, skipped training and failed at testing (`no file named … model.safetensors`). The free-space check
  printed 114.6 GB on a 15 GB account, so Colab does not report Drive's quota and the check was removed. Fixed: a model
  (and a checkpoint to resume from) counts only if its weights file (> 100 MB) is on Drive; an incomplete `final/` is
  deleted and the round trains again. The same run measured the base model per part for the first time:
  **CS 55.24, Std 48.97, EngPk 221.81 CER** (overall 92.69). The overall figure is mostly the English clips transcribed
  with the language forced to `urdu`; the base on Urdu speech is about 50 CER, not 93.
- **Owner check:** skipped, because the recordings were not uploaded to `aurocopilot_whisper/owner/`.
- **Adoption (D6):** gate 1 (lower test CER than base) is met. Gates 2 (owner recordings), 3 (`asr_scan`, A1 = 0) and
  4 (speed) are not measured, so the model is **not adopted**. The shipped model stays small-q5_1.

**What these numbers do not show.** The test CER is in-domain: it comes from the same corpus and the same transcription
style as the training data. It is scored on raw text, with no normalisation, and with the language forced to `urdu` even
for the 100 Pakistani-English clips. So part of the drop from 92.69 is the model learning the corpus's script and
punctuation, not only hearing better. The base model's WER above 100 means it inserted extra words, which points to
repetition or wrong-script output. Validation loss stopped improving after step 600 while training loss kept falling, so
more steps on the same 6 h would add little. New data (round 2) is the next step. The owner's in-car sentences, the
app's own use, have not been heard by this model at all.

**Notebook changes after this run:** the test cell also scores each part (CS / Std / EngPk) and writes every test
transcript to `roundN/test_outputs.json`. The base model is re-tested once so its per-part numbers exist. A log filter
drops the thousands of repeated "Trainer.tokenizer is now deprecated" lines. Every code cell's syntax was checked on
this host; the changed cells have not run on a GPU.

## Not claimed

Round 1 completed on a T4 on 2026-11-28 (above); round 2 and the owner check have not run. The hour budget, steps and the
synthetic share are starting points. The dataset's file layout is inspected by the notebook at run time, not assumed;
if it differs, the notebook stops with an assertion rather than guessing. UrduSpeech transcripts are model-generated and
validated by their authors, not by this project. The owner's recordings are not in git and are uploaded to the owner's own
Drive only if they choose to run section 8b.
