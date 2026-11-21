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

## Not claimed

The notebook has never completed on a GPU; its syntax, its guard and its data cells were checked here. The hour budget, steps and the
synthetic share are starting points. The dataset's file layout is inspected by the notebook at run time, not assumed;
if it differs, the notebook stops with an assertion rather than guessing. UrduSpeech transcripts are model-generated and
validated by their authors, not by this project. The owner's recordings are not in git and are uploaded to the owner's own
Drive only if they choose to run section 8b.
