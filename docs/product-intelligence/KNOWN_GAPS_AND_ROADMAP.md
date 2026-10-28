# Known gaps and roadmap

*Reviewed 2026-10-28. Ordered by the priority rule: safety → wrong answers → voice and Urdu → crashes →
offline and latency → usability → maintainability → cosmetics. **Status: FIXED (this pass, unverified —
no tests run) / PROPOSED / AWAITING-VALIDATION.***

## 1. Safety

### S1 — The ASR-confidence gate is inert on real recognizers. HIGH — PROPOSED

- **Evidence.** Every real transcript gets confidence 1.0
  (`voice/.../OnDeviceAsrProvider.kt:117`, stated in its KDoc). The gate is
  `VoiceTurnProcessor.DEFAULT_MIN_ASR_CONFIDENCE = 0.5` (`agent/.../VoiceTurnProcessor.kt:193`).
- **Impact.**
  - A misheard value executes when it is in range and its class needs no confirmation (COMFORT).
  - Spoken confirmations (ADR-105 D5) lean on this same gate. A misheard answer must still be exactly
    a closed-table yes/no word, which limits but does not remove the risk.
  - The reply states the value read back, so the error is audible, not silent.
- **Recommendation (a product decision, not made silently here):**
  1. Wire the platform recognizer's `SpeechRecognizer.CONFIDENCE_SCORES` (available on the
     `onResults` bundle) into `Transcription.confidence`.
  2. Until a calibrated confidence exists, require confirmation for **voice-originated** writes, or at
     least for spoken confirmations. The policy has a confirmation-class override
     (`PolicyConfiguration.confirmationRequiredOverrides`).
- **Validation.** The CI audio gate's A1 (wrong actions under noise); new real-speech clips with near
  numbers (20 vs 22).

### S2 — No confirmation clips in the spoken corpus. MEDIUM — PROPOSED

The spoken yes/no path is JVM-tested with text fixtures only (`HandsFreeVoiceTest`). Add "yes", "haan",
"جی ہاں", "no", "nahin" and near-misses ("yes, no, wait") to `eval/audio`, with a gated policy in
`VoiceAudioEvalMain`.

### S3 — The CI spoken-corpus gate failed (run 40561240221). HIGH — AWAITING-VALIDATION

The cause is UNVERIFIED:
- A1 would mean a real wrong action;
- A2 would mean whisper transcribed under 80 %.

Next: read `audio-gate.md` and `audio-eval.log` from that run's `ai-eval` artifact. If A1, it is the S1
chain in practice. If A2, check whisper-server's `language` handling and the `[BLANK_AUDIO]` output
(now stripped; see V3).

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
| V4 | Real-speech recognition (platform recognizer, whisper) is unmeasured | AWAITING-VALIDATION: push `99f7cff`; run `suite=full`; read `PlatformAsrAudioDeviceTest` logcat (`ASR_AUDIO\|…`) and the audio gate |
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
| U1 | Replies and badge are engineer-speak ("hvac power control set to true", "target true · observed true"), also in the Urdu chrome | PROPOSED: a per-capability display-name table in `TurnResponder` and the badge, in three registers. It touches the pinned wording tests and the frozen wording contract; needs a careful rung |
| U2 | The welcome card doesn't mention questions or Urdu | PROPOSED: add a "Ask about the car" line and an Urdu suggestion chip |
| U3 | No screenshots of the hands-free states or the Voice/Text switch | PROPOSED: add captures to `ScreenTourDeviceTest` or `DemoVideoDeviceTest` |

## 7. Maintainability and tests

| ID | Issue | Status |
|---|---|---|
| T1 | Device-test names are compiled locally but only dexed at APK build; a comma broke 4 jobs | **FIXED** — `aaos-shell/src/test/.../DeviceTestNameDexGuardTest.kt` fails `gradlew test` on any DEX-invalid backtick name under `androidTest` |
| T2 | `GroundedChatLeg` keeps a redundant `val shown = verdict.text` | Cosmetic |
