# ADR-088 — Real speech in: the platform's on-device recognizer (implements ACR-V1)

**Date:** 2026-10-17
**Status:** ACCEPTED — implemented as an OPT-IN binding, JVM-tested, guardian-cleared after one fix; device behaviour owed to the Firebase batch
**Depends on:** ADR-086 (ACR-V1 accepted), ADR-041 (capture/TTS bindings), ADR-061 (ASR transport seam), ADR-045/057 (push-to-talk seam)
**Does not change:** the default ASR binding (FAKE — ADR-058's benchmark gate, roadmap §30.7)

## Context

The shell has captured real microphone audio since rung 25 (ADR-041) and has spoken replies
through the platform TTS since P7 (ADR-052) — but the speech-to-text step in a default build was
the scripted fixture, which decodes real audio as garbage. The only real engine was a loopback HTTP
server the driver would have to run themselves (ADR-061). The user asked for voice support to be
integrated, everything local, and chose the platform's on-device recognizer (ADR-086 ACR-V1).

## Decisions

- **D1 — `AsrBinding.PLATFORM_ON_DEVICE`** (closed enum, build-validated name). Bound at the
  composition root to `OnDeviceAsrProvider(PlatformOnDeviceAsrInference(...))`. The binding is
  REQUIRED-with-factory: naming it without a `platformAsrFactory` fails at graph construction, not
  at the driver's first press.
- **D2 — the engine seam.** `:app`'s `SpeechRecognitionEngine` (availability, recognize, cancel,
  close) is the TtsEngine pattern for the input half. `PlatformOnDeviceAsrInference` makes every
  decision and is JVM-tested: captured chunks concatenated in order; mixed sample rates refused;
  no recognizer → stated failure (nothing sent); engine error → stated failure naming the language;
  NO_MATCH / SPEECH_TIMEOUT → blank (the provider's no-speech path); no answer within 15 s →
  cancelled and failed; first callback wins; the engine closed after every utterance.
- **D3 — the Android half** (`:aaos-shell` `AndroidSpeechRecognitionEngine`, compiled against the
  real SDK): `SpeechRecognizer.createOnDeviceSpeechRecognizer` only — there is no network
  recognizer path in the class; the session's captured PCM is handed over through
  `RecognizerIntent.EXTRA_AUDIO_SOURCE` (API 33+), so the recognizer never opens the microphone and
  push-to-talk, VAD and barge-in keep their meaning; all calls posted to the main looper (voice
  turns run on `Dispatchers.Default`, so the waiting inference never blocks the looper it needs);
  platform errors mapped to stable names, exception CLASS names only.
- **D4 — language.** Recognition must commit to a language before hearing a word, so the driver's
  chosen language is the input, read per utterance (a change applies to the next press): English →
  `en-US`; Urdu in any register → `ur-PK` (`asrLocaleTagFor`). Today the choice is the chrome
  language; the driver-profile rung that follows supplies it per driver. The locale is chosen
  BEFORE LangID runs (freeze §10 order is ASR → LangID), so code-switched speech under `ur-PK` and a
  Roman-Urdu driver receiving Urdu-script text are unmeasured (EXPERIMENT REQUIRED). An image with no `ur-PK`
  on-device model states the failure instead of recognizing Urdu speech as English.
- **D5 — the manifest** gains the `<queries>` intent for `android.speech.RecognitionService`
  (package visibility, API 30+). No permission is added (RECORD_AUDIO already declared and
  runtime-gated, ADR-048); no INTERNET permission exists or is added; the offline-guarantee guard
  passes unchanged.
- **D6 — opt-in, not the default.** A build selects real speech with
  `-Paaos.asrBinding=PLATFORM_ON_DEVICE`; a build that names nothing keeps the FAKE fixture. The
  first draft of this rung flipped the default; the guardian found that a BLOCKER — roadmap §30.7
  ("never select a production model without benchmarking") and ADR-058 D1/D3 (the user's
  2026-09-26 decision: the fixture stays until a candidate passes WER EN ≤ 0.15 / UR ≤ 0.25,
  p95 ≤ 2 s and an offline trace) — and ACR-V1 accepted the recognizer as a binding, not as a
  default. Reverted; making it the default is a user decision that would supersede ADR-058 with
  the measurement owed. `ShellTransportConfigTest` pins FAKE and the three buildable names.
- **D7 — FIXED (found while wiring): a recognizer failure was shown as "no speech detected".**
  The session set `lastAsrFailure` but returned `NoSpeech`, and the push-to-talk seam mapped that to
  the no-speech line — exactly the conflation the ASR port's contract forbids ("the engine was
  unreachable" and "the driver said nothing" must not be the same outcome). The seam now maps
  no-transcript + a failure to `UiPushToTalkOutcome.RECOGNITION_FAILED`, rendered by its own EN/UR
  line ("voice recognition is not available right now — type your request instead"). This also
  settles ADR-061's owed item that `lastAsrFailure` was never rendered.
- **D8 — FIXED: the failure slot went stale.** It was cleared only just before the ASR call, so a
  press the VAD found silent kept the previous press's failure. It is now cleared at the start of
  every interaction. **Mutation check:** with the clear reverted, exactly the stale-slot test fails.

## Tests (+19)

`PlatformOnDeviceAsrInferenceTest` (10), `PlatformAsrWiringTest` (5: transcribes and runs the
chain; Urdu asks `ur-PK`; no recognizer is stated, never the fixture; no stale failure; binding
without a factory fails at construction), `PushToTalkControllerFactoryTest` (+3),
`PushToTalkStatusLabelTest` (+1), `ShellTransportConfigTest` (default and name set updated, count
unchanged).

## Gates

- `./gradlew test --rerun-tasks --continue`: **1681 tests / 0 failures / 0 errors** — 1662 (ADR-087) + 19
- §28 demo **16/16** (the JVM demo binds no ASR transport — unchanged)
- `:aaos-shell:assembleDebug` and `:aaos-shell:assembleDebugAndroidTest` OK (the Android engine compiles against the real SDK); device tests compiled, **not run**

## Guardian pass (2026-10-17)

BLOCKER found and fixed: D6 (see above). Recorded, not fixed:

- **The low-confidence gate is inert on this binding**, as on `LOCAL_SERVER` (ADR-061):
  `OnDeviceAsrInference` returns text only, so `OnDeviceAsrProvider` stamps confidence 1.0 and
  `VoiceTurnProcessor`'s 0.5 "please repeat" gate cannot fire. Policy, confirmation and
  verification still gate every write. Carrying the platform's `CONFIDENCE_SCORES` through needs
  the `:voice` port to return a result rather than a string — a follow-up for both bindings.
- **Privacy ledger (Phase 0.5):** the utterance's audio crosses into the system recognizer's
  process (accepted by ACR-V1); whether that service is truly offline is ADR-058's offline-trace
  gate and is device-measured.

## Owed to the device batch (Firebase) — not claimed here

- Build: `./gradlew :aaos-shell:assembleDebug -Paaos.asrBinding=PLATFORM_ON_DEVICE`.
- The PCM writer thread can stay blocked if the recognizer never drains or closes its end of the
  pipe, and `close()` may close the write end mid-write — both contained (IOException caught), both
  to be watched on the device.

- Whether the AAOS API-35 image ships an on-device `RecognitionService` at all, and for which
  languages (`en-US`, `ur-PK`) — `AAOS DEPENDENT`. When it does not, the driver sees D7's line.
- `EXTRA_AUDIO_SOURCE` behaviour of the image's recognizer with 16 kHz mono PCM.
- Recognition latency against Phase 0.6's voice budgets.
- The new string's UR-chrome layout floor. The Urdu line is not native-reviewed (appended to the
  review sheet).

## Not changed

No new permission, no new library, no network path, no tool or policy change; ADR-008 untouched.
