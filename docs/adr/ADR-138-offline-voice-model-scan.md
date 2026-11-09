# ADR-138 — Offline voice on Android 10–12: choosing the whisper model first

**Date:** 2026-11-08
**Status:** Scan done (run 42413480910, 2026-11-07). By the rule stated first, **whisper small-q5_1** is the model to build around. The
engine itself is not built.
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

## Result: run 42413480910

Run <https://github.com/SaadInnovates/AutoCopilot/actions/runs/42413480910> at `076308e`. All three jobs passed. Task success counts the
whole app (recognizer, rules and the bound Gemma) on 19 clips:

| | tiny-q5_1 (32 MB) | base-q5_1 (60 MB) | small-q5_1 (190 MB) |
|---|---|---|---|
| Transcribed, clean | 19/19 | 19/19 | 19/19 |
| Wrong actions, clean and 15 dB | 0, 0 | 0, 0 | 0, 0 |
| **Task success, clean** | 9/19 | 13/19 | **17/19** |
| Task success, 15 dB | 10/19 | 14/19 | 17/19 |
| English, clean | 6/6 | 6/6 | 6/6 |
| **Urdu script, clean** | 1/7 | 3/7 | **6/7** |
| **Roman Urdu, clean** | 2/3 | 3/3 | 3/3 |
| Mixed, clean | 0/3 | 1/3 | 2/3 |
| Character error, Urdu script | 0.272 | 0.288 | 0.167 |
| Hold-out and corpus, parser correct / missed / wrong | 42 / 38 / 0 | 44 / 38 / 0 | 56 / 25 / 0 |
| Recognizer peak RSS on the runner | 137 MiB | 194 MiB | 423 MiB |

**By the rule:** all three transcribe every clean clip and cause no wrong action. On Urdu script, small scores 6/7. Base (3/7) and tiny
(1/7) are each more than one clip worse, so neither qualifies. **Small stays the choice.** ADR-115's expectation that base is much
weaker on Urdu is now measured.

**Limits:**
- These are a runner's CPU and synthetic clips.
- The mixed clips' character error is high for every model (0.68 to 0.78), and task success there is 2/3 at best.
- The latency in these reports is not the recognizer's: a clip the recognizer mishears falls through to the language model on the
  runner, which is why tiny looks slowest (81 s median against small's 7 s). It says nothing about recognizer speed.
- Memory beside a language model has not been measured in the app. Granite's in-app run (ADR-134) gives the other half.

## Owed

- The whisper.cpp engine in the app, with its own ACR: the native build, the model file, memory beside the language model, and its
  binding next to `PLATFORM_ON_DEVICE` for Android 10–12.
- Speed and memory on a real head unit.
