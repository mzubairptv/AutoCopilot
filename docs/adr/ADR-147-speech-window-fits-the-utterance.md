# ADR-147 — The speech encoder's window fits the utterance

**Status:** accepted 2026-11-21. Follows the owner's "follow your suggested order" (step 2: finish the speech comparison and
improve recognition). The shipped model stays whisper small-q5_1 (ADR-138); which model to ship is the owner's decision.
**Kind:** ADR, amending ADR-140 D3's Settings row (the in-app engine's decoding settings). No ACR: no frozen boundary, wire
type, module edge, permission or dependency changes. The JNI signature is internal to the `:app` ↔ `:whisper-native` pair.

## Problem

whisper encodes a full 30 s window (1500 frames of 20 ms) for every utterance, even a 2 s command. The owner's 42 real
recordings (1–3.3 s each), run on this host through whisper.cpp v1.9.2 with the app's decoding (greedy, best_of 2, no
context, language named, 4 threads), measured — correctness hand-scored on whether the key words were heard, approximate,
one speaker, both the `en` and `ur` settings:

| Model, window | Heard (of 42) | Median per sentence (host x86) |
|---|---|---|
| small-q5_1, 1500 | 20 | 9.4 s |
| small-q5_1, 768 | ~21 | 2.1 s |
| small-q5_1, 512 | ~22 | 1.4 s |
| small-q5_1, 256 | ~23 (repeated phrases) | 0.7 s |
| medium-q5_0, 1500 | 27 | 26.3 s |
| medium-q5_0, 512 | ~25 | 4.1 s |
| medium-q5_0, 256 | ~27 (frequent repeats) | 2.1 s |
| large-v3-turbo-q5_0, 1500 | 21 | 43.8 s |

A shorter window was 6–13x faster with no fewer sentences heard; below 512 frames whisper began repeating phrases.

## Decisions

- **D1 — The window is the utterance's frames + 64, never below 512 (10 s), never above 1500 (30 s)**
  (`InProcessWhisperInference.whisperAudioContext`). It covers the audio up to 30 s (the margin is silence; the mel past
  the audio is zero-padded); beyond 30 s it is whisper's own default, as before.
- **D2 — The native bridge passes it as `audio_ctx`**, and falls back to whisper's full window when the value exceeds the
  loaded model's own window (`whisper_model_n_audio_ctx`), so a side-loaded model with a smaller window fails safe.
- **D3 — The server binding sends the same window** (`audio_ctx` per request, 16 kHz audio only), so whisper-server — CI's
  `asr_scan` and the spoken-corpus eval — measures what the app runs. This changes the `LOCAL_SERVER` binding too, by
  intent: one setting everywhere.
- **D4 — ADR-140 D3's Settings row is amended**: "as the CI scan measured through whisper-server" now includes the window.
  ADR-138's qualifying figures were measured at 1500 frames; the next `asr_scan` re-measures them at this window.

## Fixed after the guardian audit (CLEAR TO PROCEED)

F1 parity (D3 instead of two settings); F3 the KDoc states what is true (covers the audio up to 30 s, the measurement is
host-measured, hand-scored and one speaker); the native clamp against the model's window; F5 a test's expected/actual order.

## Recorded, not fixed (owed)

- **ADR-138's rule is not yet re-met at the new window** — every clean clip transcribed, A1 = 0, Urdu-script task success
  within one clip. The `asr_scan` run on the synthetic corpus is that check; this ADR states its result only once read.
- Speed on a head unit (32-bit ARM) is unmeasured; the host is x86 with 4 threads. whisper pads the encoder context to a
  multiple of 256, so a 9 s utterance may cost nearer the 768-frame figure.
- The in-app path with a per-call window on one reused whisper state is exercised first by `InProcessWhisperDeviceTest`
  in the next `info-only-android10` run.
- medium-q5_0 at 512 heard "26" as "20" once; spoken writes still confirm and state the value heard (ADR-112, ADR-125).

## Proofs

- Tests: `InProcessWhisperInferenceTest` (+2: the window's arithmetic and that the engine is handed it),
  `LocalAsrServerInferenceTest` (+1: the window is sent when given, none otherwise).
- Gates on this host, 2026-11-21, after the audit fixes: `./gradlew test --rerun-tasks --continue` **2583 tests, 0 failed,
  3 skipped** (2580 after ADR-146 + 3); `:app:run` 16/16; `:aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest`
  built (not installed); `verify-setup.sh` PASS; `git diff --check` clean. The native library is built by CI, not this host.
