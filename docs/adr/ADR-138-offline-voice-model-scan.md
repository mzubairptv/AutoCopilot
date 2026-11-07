# ADR-138 — Offline voice on Android 10–12: choosing the whisper model first

**Date:** 2026-11-08
**Status:** In progress. This records the owner's two decisions and the measurement that comes first. It holds no result yet.
**Kind:** a measurement record. The engine itself, whisper.cpp inside the app, is a later ACR in its own ADR.

## Why

The app's speech recognition is the platform's on-device recognizer, which accepts the app's own audio only from Android 13. ADR-135
and ADR-137 took the head-unit builds to Android 10, so on Android 10, 11 and 12 voice is unavailable today, and typing is the
only input. On 2026-11-08 the owner chose to **bundle an offline speech model (whisper.cpp)** so voice works there too, ruling out
Android's recognizer with "prefer offline", which may send audio online. Asked which model, the owner chose to **measure tiny, base
and small on CI first**.

## What is known before the scan

| Model (whisper.cpp, q5_1) | Bytes | sha256 | Evidence on our corpus |
|---|---|---|---|
| tiny | 32,152,673 | `81871056…` | none |
| base | 59,707,625 | `422f1ae4…` | none; ADR-115 expected it to be "much weaker on Urdu", which was never tested |
| small | 190,085,487 | `ae85e4a9…` | CI, ADR-115/127: 19/19 clips transcribed; task success 17/19 clean and 16/19 at 15 dB |

large-v3-turbo (q5_0, 574 MB) could not encode one clip within 60 s on the runner's 2 CPU threads (ADR-115). It is not a
candidate for a head unit.

## The measurement: `suite=asr_scan`

Three runner jobs, one per model. Each runs, unchanged:
- the spoken corpus `eval/audio`, 19 clips, clean and at 15 dB, through `VoiceAudioEvalMain`;
- the 37-clip hold-out `eval/audio-holdout`, unseen when the parser's tables were written, through `ParserShadow`.

`whisper-server.sh` takes `WHISPER_MODEL` from a closed table of the three, each sha256-pinned. The language model stays the bound
Gemma, so only the recognizer differs between jobs and task success compares with earlier runs.

**The rule, stated before any result:**
- **A model qualifies only if** it transcribes every clean clip, its spoken writes cause no wrong action (A1 = 0), and its Urdu-script
  and Roman-Urdu task success is no worse than small's by more than one clip on the clean corpus.
- **Among models that qualify, the smallest wins,** because it must share a 4 GB unit with the language model.
- **Speed on the runner is not a head-unit figure.** The TS7 is reported to be 32-bit ARM, where whisper is slower. Speed is decided
  on a device, not here.
- If nothing smaller qualifies, small stays the choice.

## Owed

- The scan's results, and the choice they give.
- The whisper.cpp engine in the app, with its own ACR: the native build, the model file, memory beside the language model, and its
  binding next to `PLATFORM_ON_DEVICE` for Android 10–12.
- Speed and memory on a real head unit.
