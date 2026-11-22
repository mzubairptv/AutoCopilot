# ADR-150 — ACR-W1: an offline wake word, "Hey Copilot" (opt-in build, off by default)

**Status:** accepted 2026-11-22. **ACR-W1 accepted by the owner** in this session ("Accept"), after the owner's
"wait we are going to use only offline things in our app" and the choice of sherpa-onnx over openWakeWord and
microWakeWord. **Kind:** ACR + ADR. It reverses two accepted lines of ADR-105 ("the microphone never opens without a
tap"; "no wake word: the §23 wake gate stays off") for one opt-in build only. Phase 0.3 §2.1/§23 already allow an
optional, config-gated wake word with push-to-talk as the guaranteed baseline, so no frozen boundary moves.

## The change record (ACR-W1)

| | |
|---|---|
| **Change** | New closed Gradle property `aaos.wakeWord` = `OFF` (default) or `SHERPA_KWS`. The SHERPA_KWS build adds sherpa-onnx v2.0.1 (Apache-2.0) from its release AAR, fetched at **build** time and checked against SHA-256 `a8d09d1d…0ee7`, plus a side-loaded English keyword model. A switch, **off by default** and remembered on the device, lets the app listen for "Hey Copilot" while it is in the foreground and idle. |
| **Why** | The owner wants to start a request without touching the screen, fully offline. |
| **What it reverses** | ADR-105's "the microphone never opens without a tap" and "no wake word", for the SHERPA_KWS build with the switch on. |
| **Impact** | One build property and BuildConfig field; one AAR (sherpa-onnx + onnxruntime native libraries for arm64, armv7, x86, x86_64) in SHERPA_KWS builds only; one card on the Copilot surface in those builds; no module edge; no new permission (`RECORD_AUDIO` already declared); the default build is unchanged. |
| **Risk** | False wakes and missed wakes in cabin noise; battery; the first SHERPA_KWS build needs network; the keyword model's licence. |
| **Validation owed** | False-accept / false-reject, noise and power measured (Phase 0.3's "Wake word: evaluate" list, Phase 0.6) before the switch could ever default on — **MODEL BENCHMARK REQUIRED**; a device proof that push-to-talk still works with the switch on; a device proof that the microphone is released when the app leaves the foreground. |

## Decisions

- **D1 — Engine: sherpa-onnx's keyword spotter.** Open-vocabulary: the phrase is written as the model's own word
  pieces, `▁HE Y ▁CO P IL O T @HEY_COPILOT`, computed with the model's `bpe.model` (every piece is in `tokens.txt`;
  its shipped "HEY SIRI" line tokenizes identically), so no training is needed. Rejected: openWakeWord (its pre-trained
  models are CC BY-NC-SA, non-commercial), microWakeWord (needs a trained model per phrase), Porcupine (online
  access-key check — against the offline rule).
- **D2 — The model is side-loaded**, like the speech and language models: `files/models/kws/` holds
  `sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile`'s int8 encoder, decoder, int8 joiner and
  `tokens.txt` (about 5 MB). Never in the APK, never downloaded by the app. A missing file is named on the card.
- **D3 — Seams.** `:voice` gains `StreamingWakeWordEngine` and the pure `WakeWordListener` (listens only while
  allowed, resets on pause, 2 s cooldown, refuses non-16 kHz audio). `:app` gains `WakeWordLoop` (the microphone loop),
  `KeywordSpotterEngine` and `WakeWordService`, so the shell binds an engine **without a new edge to `:voice`**. The
  shell picks one of two `WakeWordEngines` factories by source set; only the SHERPA_KWS one names the engine's classes.
  The batch `WakeWordDetector` seam and the session's `WAKE_WORD` trigger are untouched.
- **D4 — A wake only starts the normal voice turn.** It calls the same path as a press of the mic: voice availability,
  hands-free or push-to-talk, the one turn chain, spoken confirmation, policy, verification. A wake changes nothing
  in the car by itself.
- **D5 — The microphone is shared, never doubled.** The loop listens only while the shell is idle (no turn in flight,
  no hands-free conversation, no pending confirmation, no press held) and **releases the recorder the moment it is
  not**. A press while it holds the microphone waits for it to let go (one 100 ms chunk at most), then captures.
- **D6 — Foreground only**, with the rest of the microphone (ADR-105's rule): listening starts in `onStart` and stops
  in `onStop`. Audio is transient: each 100 ms chunk is dropped after the listener has seen it; nothing is stored,
  logged or sent (Phase 0.5 §19).
- **D7 — The card always says what the microphone is doing**: off; the missing model file; a stated failure;
  needs microphone permission; heard "Hey Copilot"; paused; listening, on this device only. EN and UR (9 strings, in
  the Urdu review log, not native-reviewed).

## Fixed after the guardian audit (ARCHITECTURE BLOCKER found, then fixed)

- **F1 (blocker):** the first draft kept the wake recorder open during a press or a conversation (it read and dropped
  chunks), which could silence push-to-talk on a device that allows one capture, and the card said "paused" while the
  microphone was open. Fixed by D5; the tests pin that the recorder is released the moment the app is busy and that a
  busy app never opens it at all. The re-audit found one window left (a press during the engine's first load, before
  the loop's first idle check): closed by checking idle before the microphone opens.
- **F3:** after a wake the shell checks idle again (a press in the same instant wins), and the wake word does not
  open the microphone at all where voice input is unavailable on the device.
- **F5:** an engine that finishes loading after the app was stopped is closed, not lost. The first fix could not run
  (a cancelled caller discards an uncancellable block's result); the re-audit caught it, and the keep-or-close
  decision now happens inside that block under the lock the stop path takes.
- **F3 note:** the "voice unavailable" reason has its own sentence in both languages instead of an English detail.
- **F6:** the sherpa-onnx API use was checked against the pinned AAR's classes (`javap`): no change needed.
- **F7:** the build-time download has connect and read timeouts.
- **F2:** this ACR, accepted by the owner.

## Recorded, not fixed

- **F4:** a push-to-talk turn ends before its spoken reply has finished, so the reply can reach the engine; the
  cooldown and the engine's threshold are the only guard, unmeasured. Stated in `WakeWordListener`'s KDoc.
- **F8, licences:** sherpa-onnx is Apache-2.0 and the AAR bundles onnxruntime (MIT), whose notice must ship. The
  keyword model was trained on GigaSpeech; its own terms are **not verified** — settle before any distribution.
- **F9:** the status is shown on the Copilot surface; on other surfaces only the system's microphone indicator shows
  that the app is listening.
- **F10:** three wake seams now exist (`WakeWordDetector`, `StreamingWakeWordEngine`, `KeywordSpotterEngine`); none is
  Phase 0 Refinement's `WakeWordProvider.listen()` shape.
- **F11:** the card is on the Copilot surface; its layout floors in the SHERPA_KWS build (including 1024x768) are
  unmeasured. The Switch and its label are not merged into one accessibility node.
- English keyword model only: an Urdu or Roman-Urdu wake phrase would need another model.

## Proofs

- Tests: `WakeWordListenerTest` 6, `WakeWordLoopTest` 6 (the release on busy, a busy app never opens the microphone,
  failures stated, the recorder released on every path), `WakeWordStatusTest` 7 (every card state; the factory matches
  the build, run in both the OFF and SHERPA_KWS builds).
- The SHERPA_KWS APK builds on this host: the AAR is fetched, its SHA-256 matches, and `libsherpa-onnx-jni.so` and
  `libonnxruntime.so` are packaged for arm64-v8a and armeabi-v7a (and x86/x86_64). The default APK carries neither.
- Gates on this host, 2026-11-22, after every fix: `./gradlew test --rerun-tasks --no-build-cache --continue` **2606
  tests, 1 failed, 3 skipped**: the one failure is `ObdLiveVehicleAdapterTest` "B3 - the STREAM goes UNKNOWN when
  polling stops" (a timing test, 10 s, in a module this change does not touch), which passed 3 of 3 runs alone — a
  flake under load, recorded rather than retried away. The previous full run (before the re-audit fixes) was 2604, 0
  failed. `:app:run` 16/16; default APK and test APK built; `lintDebug` 0 errors; the SHERPA_KWS APK built;
  `verify-setup.sh` PASS; `git diff --check` clean.
- Guardian: ARCHITECTURE BLOCKER (F1) on the first pass; fixed; re-audit CLEAR TO PROCEED, its two gaps (F1 window, F5)
  then closed as above.
- **Not run on any device or emulator.** No wake has been heard by a real microphone yet.
