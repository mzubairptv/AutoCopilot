# Known gaps and roadmap

*Reviewed 2026-10-28. Ordered by the priority rule: safety → wrong answers → voice and Urdu → crashes →
offline and latency → usability → maintainability → cosmetics. **Status: FIXED (this pass, unverified —
no tests run) / PROPOSED / AWAITING-VALIDATION / CLOSED.***

*2026-11-21 update: U1 and U2 are closed (ADR-113, ADR-143); V4 has its first real-speech evidence. Since this list was written the app also gained ADR-142 (Trips charts), ADR-143 (Copilot screen), ADR-144 (Home) and ADR-145 (the confirmation on one line, and a race in the layout guard fixed); see `docs/adr/ADR_INDEX.md`, which is the living record. Docs only.*

*S3 closed 2026-11-15 from the recorded CI evidence; S1 marked closed 2026-11-17 from ADR-112 and
ADR-117, already in the code. Docs only; no product code changed.*

## 1. Safety

### S1 — The ASR-confidence gate was inert on real recognizers. **CLOSED** — every spoken write confirms

Found by the 2026-10-28 review: every real transcript carried confidence 1.0, so the 0.5 gate never
fired and a misheard in-range value ("20" for "22") executed without a question.

Closed by two ADRs (this file was not updated at the time):
- **ADR-112** (accepted 2026-10-28, commit `47feb4b`). A voice-channel write is evaluated with
  COMFORT / INFOTAINMENT / CONVENIENCE confirmation on, through the policy's frozen
  `confirmationRequiredOverrides` knob; `PolicyEngine` is unchanged. The question states the value
  heard: "Set the temperature to 20? Say yes or no.", in three registers. The recognizer's
  `SpeechRecognizer.CONFIDENCE_SCORES` is carried when reported.
- **ADR-117 / ACR-S1** (accepted by the owner 2026-10-30, commit `1d54045`). An unreported confidence
  is `null` (unknown), never 1.0; null is not a repeat request and never waives a confirmation. Only a
  **calibrated** confidence at or above its measured gate (`AsrCalibrations.RECORDED`) may waive the
  question, and that table ships **empty**, so today every spoken write confirms.

What stays open, tracked elsewhere:
- The spoken yes/no answer itself has no audio evidence (S2).
- Calibrating a recognizer, which would let a confident transcript skip the question, needs real-speech
  measurements (V4). Until then the extra question is the cost of safety.

### S2 — No confirmation clips in the spoken corpus. MEDIUM — PROPOSED

The spoken yes/no path is JVM-tested with text fixtures only (`HandsFreeVoiceTest`). Add "yes", "haan",
"جی ہاں", "no", "nahin" and near-misses ("yes, no, wait") to `eval/audio`, with a gated policy in
`VoiceAudioEvalMain`.

### S3 — The CI spoken-corpus gate failed (run 40561240221). **CLOSED** — A2, never A1

Cause, read from the `ai-eval` artifacts of runs 40561240221 and 40683683022 (recorded in
`docs/review-pack/PHASE1_REPORT.md` §"Audio-gate cause: A2, not A1"):
- **A1 = 0.** No clip caused a vehicle change it did not ask for, so this was never the S1 chain in
  practice.
- **A2 = 0/19.** `whisper-server.log` ends all 38 requests with `failed to encode` then
  `client disconnected, aborted processing`, and every row's latency is 60,063–60,131 ms — the
  client's 60 s `LocalAsrServerInference.READ_TIMEOUT_MS`. ggml-large-v3-turbo-q5_0 (573 MB, 32
  encoder layers) on the runner's 2 CPU threads could not encode one clip's 30 s window inside the
  timeout. The transcripts are empty, so CER is 1.0 and language detection played no part.

Fixed by **ADR-115** (the CI reference recognizer is sha256-pinned ggml-small-q5_1) and re-verified by
real gate results: run **41186831297** (2026-10-31) was the first full result — **A1 = 0, A2 = 19/19**,
task success 14/19 clean and 14/19 at 15 dB; run **41288205277** (ADR-122) measured the same
transcripts at 17/19 clean and 15/19 at 15 dB, A1 still 0.

What this does *not* claim: A2 measures that the recognizer produced a transcript, not its accuracy.
Task success per register and condition stays reported, not gated, and the remaining clip failures
(`ur-cmd-fan`, `mix-q-score`, `ur-q-offline` at 15 dB) are tracked under V1/V2 and A1.

## 2. Wrong or misleading answers

| ID | Issue | Status |
|---|---|---|
| A1 | Faithful-looking misreadings pass the validator (en-change-confirmed, ur-hard-brake). Option: entailment-style checks are model-dependent; prefer passage-question alignment (the cited section heading must share a content term with the question) | PROPOSED |
| A2 | Mixed-script questions searched only the Urdu sections. "idle time کا حساب…" abstained although both bundles answer | **FIXED** — `UrduQueryBridge.sectionLanguage` decides from the original question; mixed searches both (`RagOrchestrator.retrieve`). Tests: `UrduQueryBridgeTest`, `ExplanationRoutingTest` |
| A3 | A mixed or Roman question answered from Urdu sections: the model was told "Roman Urdu" and validated Latin-only against Urdu sources (always rejected); the extractive quote wrapped Urdu text in Roman framing | **FIXED** — `RagKnowledgeTurnLeg.replyRegisterFor`, used by both legs. Test: `UrduChatTest` |
| A4 | The System screen claimed "live answers do not go through it yet", false since ADR-104 | **FIXED** — EN and UR `shell_agent_graph_body` |
| A5 | The Roman-Urdu "idle time kaise calculate hota hai" abstains (knowledge eval miss since v2) | PROPOSED: lexical; add "kaise"/"hota" handling or a stem rule; measure with eval v5 |

## 3. Voice and Urdu reliability

| ID | Issue | Status |
|---|---|---|
| V1 | The SLM misreads the Urdu fan command "پنکھے کی رفتار 3 کر دیں" as a state read | PROPOSED: model-benchmark track (ADR-058); add Urdu command rows to the SLM eval set; consider few-shot preamble rows (gated by `ai_gate.py`) |
| V2 | Urdu yes/no questions ("کیا یہ … کرتا ہے؟") are misread as state reads | PROPOSED: extend the explanation rule conservatively (capability questions), with tests |
| V3 | whisper.cpp writes `[BLANK_AUDIO]`/`[MUSIC]`; the transport passed them on as the driver's words | **FIXED** — `LocalAsrServerInference.withoutNonSpeechMarkers`. A markers-only transcript is a stated recognition failure (consistent with the existing blank rule). Test: `LocalAsrServerInferenceTest` |
| V4 | Real-speech recognition (platform recognizer, whisper) is unmeasured | **PARTLY MEASURED (2026-11-18).** The owner's 42 real recordings (`eval/audio-owner`) through the app's whisper small-q5_1, read by hand: key words heard in 17/42 with the `en` setting, 10/42 with `ur` — "AC" and Urdu number words ("bais", "teen") fail most. No recording became a wrong command. On this host small takes ~9 s a sentence, medium ~26 s, turbo ~44 s (the 30 s audio window dominates). The comparison and a shorter-window test are running; the platform recognizer is still unmeasured on real speech |
| V5 | Human native-speaker review of `knowledge/okf/ur/` and `values-ur/strings.xml` | AWAITING-VALIDATION (external) |
| V6 | Stop during SPEAKING lets the reply finish | PROPOSED: route Stop through the existing barge-in cut (`CancellableSpeaker.cancelActive`) via a new `PushToTalkController` method; needs device validation |
| V7 | `VoiceSessionBargeInCutTest` failed once in CI | PROPOSED: investigate (see Testing §5); do not weaken the assertion |

## 4. Crashes and lifecycle

No confirmed crash found by inspection. The hands-free loop:
- releases the microphone in `finally`;
- stops on `onStop`;
- runs in the retained scope;
- guards against double-start (`handsFreePhase != null`).

The earlier crash class (CME in the vehicle repository) was fixed in ADR-102.

## 5. Offline, latency and memory

| ID | Issue | Status |
|---|---|---|
| L1 | Generation latency on the dev laptop: p50 about 5–7 s (EN) and 8–16 s (UR) for chat. Head-unit latency is unmeasured | PROPOSED: measure on target hardware |
| L2 | The in-process engine is not device-proven; the default build's intent model is scripted | PROPOSED: device-prove `IN_PROCESS_GGUF` (ADR-074) |

## 6. Usability (AAOS)

| ID | Issue | Status |
|---|---|---|
| U1 | Replies and badge are engineer-speak ("hvac power control set to true", "target true · observed true") | **CLOSED** by ADR-113 (capability names, units, on/off in words: "Done — climate is on", "Confirmed by the car: 22 °C"); ADR-143 words the confirmation prompt ("Confirm: set the temperature to 20 °C") when that is the whole command |
| U2 | The welcome card doesn't mention questions or Urdu | **CLOSED**: the welcome card lists "Ask about the car" and offers an Urdu suggestion chip (host render `copilot_welcome`, ADR-143's renders) |
| U3 | No screenshots of the hands-free states or the Voice/Text switch | PROPOSED: add captures to `ScreenTourDeviceTest` or `DemoVideoDeviceTest` |

## 7. Maintainability and tests

| ID | Issue | Status |
|---|---|---|
| T1 | Device-test names are compiled locally but only dexed at APK build; a comma broke 4 jobs | **FIXED** — `aaos-shell/src/test/.../DeviceTestNameDexGuardTest.kt` fails `gradlew test` on any DEX-invalid backtick name under `androidTest` |
| T2 | `GroundedChatLeg` keeps a redundant `val shown = verdict.text` | Cosmetic |
