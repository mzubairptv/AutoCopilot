# AuroCopilot — handoff for a new engineer or AI assistant

*Written 2026-10-28 by static inspection of the repository. No build, test, emulator, git or network
command was run for this document. CI facts are records from the 2026-10-27 session, cited by run id.
Anything needing a live check is marked UNVERIFIED.*

## 1. What it is

AuroCopilot is a **voice-first, fully local in-car assistant for Android Automotive OS** (not Android
Auto). It does three things:
- **Acts.** It changes a closed set of comfort controls: cabin temperature 16–30 °C, climate power, fan
  0–7, volume 0–100. It says "done" only after the vehicle reads the value back.
- **Answers.** It answers questions from an owner's-manual knowledge bundle, with citations.
- **Shows.** It displays trips, driving score, gauges, graphs, diagnostics and driver profiles.

It works in English, Roman Urdu and Urdu script, including mixed speech. A small model (gemma-2-2b-it)
understands requests and can write answers, but **the model never acts**: a deterministic, fail-closed
chain validates, authorises, executes and verifies. The architecture is frozen (`docs/architecture/`);
changes to frozen boundaries need an ACR.

## 2. Hard constraints future changes must keep

- `:domain` has no dependencies.
- `:vehicle-integration` is the only `android.car` importer.
- `:aaos-shell` is the only Android (AGP) module; `:app` is the composition root.
- **No safety-critical tool can exist** (ADR-008). The 8-tool catalog is frozen (spec §3.1).
- The SLM output is an `Intent` only. The chat model's free text never feeds the command path (ACR-C1).
- No success wording without verification. `CLOSE_MATCH` is a caveat, not a success.
- Closed enums reject unknown values and never coerce them.
- Every wire type carries `schemaVersion`.
- **Offline.** The release build has no INTERNET permission. Model and ASR engines are on-device or on
  loopback only.
- **Gated writes.** `docs/architecture/**` and `docs/adr/**` are gated in Claude Code. Each feature rung
  gets its own ADR and an index row in `docs/adr/ADR_INDEX.md`.
- Project rules: [`CLAUDE.md`](../../CLAUDE.md) and [`AGENTS.md`](../../AGENTS.md).

## 3. Repository map (what to open first)

| Area | Path |
|---|---|
| Composition root | `app/src/main/kotlin/com/aurocopilot/app/AuroCopilotGraph.kt`. Bindings: chat generator `:1074`, knowledge leg `:1088`, ASR `:1301`, voice session `:1331` |
| Turn spine | `agent/.../conversation/CommandTurnProcessor.kt`. `runTurn :391`: small talk, explanation pre-route (`:419`), model, route, knowledge legs |
| Chat | `agent/.../chat/`: `GroundedChatLeg.kt`, `GroundedAnswerValidator.kt` (`validate :137`), `ChatPrompt.kt`, `SmallTalk.kt` |
| Extractive knowledge | `agent/.../conversation/RagKnowledgeTurnLeg.kt`: `isQuestion`, `isLiveStateQuestion`, `isExplanationQuestion`, `replyRegisterFor` |
| Retrieval | `rag/.../RagOrchestrator.kt` (language-filtered hybrid retrieval, corrective pass), `UrduQueryBridge.kt` (glossary, coverage, section language) |
| Knowledge | `knowledge/okf/` (EN), `knowledge/okf/ur/` (UR). Both compile into `aaos-shell/src/main/assets/okf/knowledge.okf.json`; regenerate with `OKF_REGENERATE=1` and the `ShippedKnowledgeBundleTest` |
| Voice | `voice/.../VoiceSession.kt` (`interaction :153`, `runAsrTurn :325`, `speak :373`), `SpeechEndpointer.kt`, `EnergyVoiceActivityDetector.kt`, `OnDeviceAsrProvider.kt` |
| Engines | `app/.../engine/`: `AndroidAudioCapture`, `LocalAsrServerInference` (whisper), `PlatformOnDeviceAsrInference`, `LlamaServerTextGeneration`, `InProcessGgufInference` |
| Shell | `aaos-shell/.../AuroCopilotActivity.kt` (hands-free loop `:1251`), `AuroCopilotScreen.kt`, `CockpitScreen.kt` (10 destinations), `HandsFree.kt`, `AndroidSpeechRecognitionEngine.kt` |
| Commands and verification | `tooling/` (`MvpToolCatalog`, `CommandExecutor`), `agent/.../respond/TurnResponder.kt` |
| Evals | `app/.../eval/`: `RealSlmEvalMain`, `ChatEvalMain` (EN + Urdu rows), `VoiceAudioEvalMain` (+ `--oracle-asr`), `AudioClips` |
| Spoken corpus | `eval/audio/` (19 WAVs + `manifest.json`), built by `tools/audio/build_audio_corpus.py` |
| CI | `.github/workflows/aaos-cloud-test.yml`. Scripts: `llama-server.sh`, `whisper-server.sh`, `ai_gate.py`, `chat_gate.py`, `audio_gate.py` |

Deeper references: [architecture](ARCHITECTURE_AND_DATA_FLOWS.md) · [features and screens](FEATURES_AND_SCREENS.md) ·
[AI, voice, Urdu, safety](AI_VOICE_URDU_AND_SAFETY.md) · [testing and evidence](TESTING_CI_AND_EVIDENCE.md) ·
[roadmap](KNOWN_GAPS_AND_ROADMAP.md) · [`docs/FEATURES.md`](../FEATURES.md) · [`docs/adr/ADR_INDEX.md`](../adr/ADR_INDEX.md) ·
[`docs/qa/TEST_PLAN.md`](../qa/TEST_PLAN.md)

## 4. How a turn works (one paragraph per path)

- **Command.** The utterance is normalised. A small-talk table match returns a fixed reply. Otherwise
  the SLM produces an Intent envelope (grammar-constrained).
  - The validator checks the catalog and ranges; policy checks permissions, driving state and the
    confirmation class.
  - The executor writes through the `VehicleAdapter`, the value is read back, and the
    `VerificationRecord` drives the wording ("Done — …" only if VERIFIED).
- **Confirmation.** It returns a token; Yes/No buttons, or the next spoken utterance, go to
  `processConfirmation` (consume-once).
- **Question.**
  - An explanation question (how/why/what does it mean, in three registers; no digit or command word)
    is answered from the bundle **before** the model.
  - Other questions reach the knowledge leg only when the model chose no command.
  - The chat leg runs the context graph, then retrieval (language-matched), then the coverage gate
    (≤ 3 passages), the prompt, generation and the validator; any failure gives the extractive quote.
  - The default build has no generator, so it always quotes.
- **Voice.**
  - VOICE mode (the default) runs a hands-free loop: capture with live end-of-speech and a noise
    floor, VAD, the recognizer (platform by default, told ur-PK or en-US), language ID, the same spine,
    then TTS. It waits for the reply to end, then listens again.
  - It stops on Stop, silence, a failure, a goodbye, 12 turns, or the app leaving the foreground.
  - TEXT mode is one press, one request. Typing always works.

## 5. Status by feature (evidence level)

| Feature | Evidence |
|---|---|
| Verified comfort commands, confirmation, driving lock, RTL Urdu chrome | JVM, emulator. `docs/media/device_copilot-*.png` (real AAOS emulator) |
| Grounded chat EN (ADR-104) | JVM; CI real-model eval passed (run 40517696565). Local: 15/28 written, 14/15 right, 0 unsafe |
| Urdu chat (ADR-106) | JVM; local real-model 11/11 answered, 7/11 written with 7/7 right, 0 unsafe; CI chat gate succeeded (run 40561240221) |
| Hands-free voice (ADR-105) | JVM; emulator silent-mic proof (run 40524185583 all green) |
| Endpointing on real clips with noise (ADR-107) | JVM: 19/19 at clean, 20 dB and 10 dB |
| Real speech recognition | **UNVERIFIED.** The whisper CI run's gate failed (cause unread); the platform-recognizer device test never ran (build failure, fixed in `99f7cff`) |
| Perfect-recognition end to end | Local oracle: 15/19, 0 wrong actions |
| In-process model on device | Not proven |
| Real car | **Never** |
| Human native-speaker review of the Urdu | **Never.** The 2026-10-01 review was agent-performed |

## 6. Repository state at handoff (UNVERIFIED without git)

- **Last recorded CI** is run 40561240221 on `343cba5`, which failed:
  - the emulator APK build (comma in a test name);
  - a suspected race in `VoiceSessionBargeInCutTest`;
  - the spoken-corpus gate.
- **`99f7cff`** (the rename) was committed locally and not pushed.
- **This pass changed files without committing** (§8). Nothing has been built or tested since.

## 7. Top known issues (full list in the roadmap)

1. **S1 — CLOSED.** Every spoken write now asks first and states the value it heard (ADR-112); an
   unreported confidence is unknown and never waives that question, and only a calibrated one could
   (ADR-117 / ACR-S1; the calibration table ships empty). Still open: audio evidence for the spoken
   yes/no (S2).
2. **S3 — CLOSED (2026-11-15).** The gate failed on A2, not A1: large-v3-turbo could not encode a
   clip inside the 60 s timeout (38/38 requests aborted, A2 = 0/19, A1 = 0). ADR-115 moved CI to
   small-q5_1; run 41186831297 measured A1 = 0, A2 = 19/19.
3. **V1/V2.** The SLM misreads Urdu commands and yes/no questions as state reads (read-only, so nothing
   wrong changes).
4. **A1.** Faithful-looking misreadings pass the validator (en-change-confirmed, ur-hard-brake).
5. **U1 — CLOSED** (ADR-113): replies and the badge name the capability and its value in words.
6. **V5.** The Urdu bundle and strings need a human native review.
7. **V6.** Stop doesn't cut a reply in progress.

## 8. What the 2026-10-28 pass changed (not yet built or tested)

| File | Change |
|---|---|
| `rag/.../UrduQueryBridge.kt` | `sectionLanguage(question)`: UR, EN, or both for Urdu script with English words |
| `rag/.../RagOrchestrator.kt` | The language is decided from the original question, not the glossary-augmented text; mixed questions search both bundles |
| `agent/.../conversation/RagKnowledgeTurnLeg.kt` | `replyRegisterFor`: a mixed or Roman question answered from an Urdu source answers in Urdu script (framing, safety line, reply language) |
| `agent/.../chat/GroundedChatLeg.kt` | Uses `replyRegisterFor` for the prompt and validation register |
| `app/.../engine/LocalAsrServerInference.kt` | Strips whisper's `[BLANK_AUDIO]`-style non-speech tags |
| `aaos-shell/src/main/res/values{,-ur}/strings.xml` | Agent-graph card text no longer claims answers bypass it |
| Tests | `UrduQueryBridgeTest` (+1), `UrduChatTest` (+1), `ExplanationRoutingTest` (+1), `LocalAsrServerInferenceTest` (+2), new `DeviceTestNameDexGuardTest` |
| Docs | This folder, `docs/product-intelligence/` |

## 9. Recommended next tasks (in order)

1. **Validate this pass.**
   - Run `./gradlew test :aaos-shell:lintDebug :aaos-shell:assembleDebugAndroidTest`. Watch
     especially `ExplanationRoutingTest`'s mixed-question test, which relies on retrieval ranking
     across both bundles, and `KnowledgeAnswerEvalTest` (floors 0.74 and 1.0).
   - Commit, push with `99f7cff`, and run `suite=full`.
2. **Read the evidence:** logcat `ASR_AUDIO|…` from `PlatformAsrAudioDeviceTest` (V4). The audio gate
   itself is closed (run 41186831297: A1 = 0, A2 = 19/19).
3. **S2:** add spoken yes/no confirmation clips to the corpus and gate them. S1 itself is closed
   (ADR-112, ADR-117).
4. **Fix V2/V1** with eval-gated changes (an explanation-rule extension; Urdu command rows in the SLM eval).
5. **U1** display names in replies and the badge (touches the pinned wording tests; do it as its own rung).
6. Get the human native review (V5), device-prove the in-process engine (L2), and capture screenshots of
   the hands-free states (U3).

## Instructions for the Next ChatGPT Session

- Treat this handoff and the linked repository documents as your starting context.
- Before relying on a claim, verify it in the cited source file or report. **Line numbers drift; search
  for the symbol.** The authoritative sources are the code, `docs/adr/`, `docs/qa/TEST_PLAN.md` and
  `docs/evaluation/`.
- **Do not propose features that already exist.** Grounded chat, Urdu chat, hands-free voice, spoken
  confirmation, the noise-floor endpointer, explanation routing, the spoken corpus and the CI gates are
  all implemented.
- Keep the evidence levels distinct: written test ≠ passing test ≠ emulator-verified ≠ hardware-validated.
  Do not call anything "passing" without a recorded run.
- Respect the frozen architecture. Never let model output bypass the validator, policy and verification
  chain, and never weaken a confirmation or a gate to improve a metric.
- Work the highest-impact unresolved items first: V4 (real speech: whisper small heard the owner's key words in 17/42; choose and speed up the recogniser), then S2
  (spoken confirmation clips), then V1/V2 and A1. S1 and S3 are closed; do not reopen them.
