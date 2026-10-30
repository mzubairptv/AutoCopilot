# ADR-115 — The CI reference recognizer is whisper.cpp small-q5_1, not large-v3-turbo-q5_0

**Status:** accepted 2026-10-30. The owner chose it ("Use a smaller whisper model in CI for the audio
gate").
**Kind:** ADR, a change to an evaluation instrument. No frozen boundary moves:
- product code is unchanged, including `LocalAsrServerInference.READ_TIMEOUT_MS` (60 s);
- the A1/A2 gates and their thresholds (TEST_PLAN §6.3) are unchanged.

## Problem

The spoken-corpus gate failed A2 (clean clips transcribed ≥ 80 %) at **0/19** in CI runs 40561240221
and 40683683022. The ai-eval artifacts show the cause:
- `whisper-server.log` ends 38/38 requests with `failed to encode` then `client disconnected`;
- every row's latency is 60,063–60,131 ms, which is the client's 60 s read timeout.

ggml-large-v3-turbo-q5_0 (573 MB, 32 encoder layers, width 1280) on the runner's 2 CPU threads with
no GPU cannot encode one 30-s window in 60 s. A1 (wrong actions) was 0: nothing was heard, so nothing
was done.

## Decision

`.github/scripts/whisper-server.sh` serves **ggml-small-q5_1**:
- 190,085,487 bytes;
- sha256 `ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb`, from Hugging Face's
  LFS pointer;
- verified before use, as before;
- 12 encoder layers, width 768. That is roughly an eighth of large-v3-turbo's encoder compute, and
  well inside 60 s on 2 threads.

The other changes:
- The actions cache key is `whisper-v1.9.2-small-q5_1-ae85e4a9`, so the old model is not restored.
- The eval names the model it measured: `--asr-model=ggml-small-q5_1` in the workflow and as
  `VoiceAudioEvalMain`'s default. Reports are now `audio_eval_ggml-small-q5_1_*.json`.
- `docs/qa/TEST_PLAN.md` §6.3 names the model.

**Why not the alternatives:**
- **ggml-base-q5_1** is faster but much weaker on Urdu. The corpus is 13/19 Urdu-script or mixed.
- **A longer eval-only read timeout** would measure a recognizer the product could never use within
  its own 60 s.
- **A larger runner** is a cost decision outside this repo.

## What this changes in the measurement

- A2 measures whether small-q5_1 produces a transcript, not its accuracy. The CER and per-register
  task success are reported, not gated. They will be small-model numbers and are not comparable
  with large-v3-turbo, which never produced a number on CI.
- The "floors frozen from the first measurement" note in `audio_gate.py` therefore refers to the
  first small-q5_1 run.
- Small is weaker than large on Urdu, so wrong-value mishearings may rise. ADR-112 makes every
  spoken write confirm with the heard value, so A1 should stay 0. The eval's driver says "no" to a
  wrong value.

## Evidence level

Written. The script passes `bash -n`, and the `:app` eval tests pass on the JVM. Whether small-q5_1
beats the timeout on the runner, and what A2 measures, is shown only by the next full CI run (see
`docs/review-pack/PHASE1_REPORT.md`). No whisper model runs on this host.
