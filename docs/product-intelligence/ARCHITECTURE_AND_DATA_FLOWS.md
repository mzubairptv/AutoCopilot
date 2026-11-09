# Architecture and data flows

*Reviewed 2026-10-28 by static inspection. Line numbers are as of this pass and drift as code changes;
search for the symbol if a line moved. The binding architecture is [`docs/architecture/`](../architecture/)
(frozen at Phase 0.8); this document describes the code as it stands.*

## 1. Modules and dependency direction

Sixteen Gradle modules ([`settings.gradle.kts`](../../settings.gradle.kts)). Rules from
[`CLAUDE.md`](../../CLAUDE.md):
- `:domain` has no dependencies.
- `:vehicle-integration` is the **only** importer of `android.car`.
- `:aaos-shell` is the only module that applies AGP; `:app` is the composition root.

```mermaid
flowchart TB
  shell[":aaos-shell — Activity, Compose screens, platform ASR/TTS engines"] --> app
  app[":app — AuroCopilotGraph (composition root), engines, evals"] --> agent & voice & tooling & vi & rag & memory & safety & ui & uia & via & aga
  ui[":ui — presentation state, seams (PushToTalkController, HandsFreeConversation)"] --> agent
  uia[":ui-analytics — dashboard Compose"] --> dana & ui
  voice[":voice — VoiceSession, VAD, SpeechEndpointer, ASR/TTS ports"] --> agent
  agent[":agent — CommandTurnProcessor spine, chat leg, context graph, SLM port"] --> tooling & rag & memory & safety & domain
  aga[":agent-analytics"] --> agent & dana
  tooling[":tooling — frozen 8-tool catalog, validator, executor, verification"] --> domain
  rag[":rag — OKF bundle, hybrid retrieval, rerank, corrective loop, UrduQueryBridge"] --> domain
  memory[":memory — 4 stores, at-rest encryption"] --> domain
  safety[":safety — audit log, content policy"] --> domain
  vi[":vehicle-integration — Mock / AAOS (android.car) / simulator / OBD adapters"] --> domain
  via[":vehicle-integration-analytics — trips, score, telemetry"] --> dana
  dana[":domain-analytics"] --> domain
```

## 2. Startup and lifecycle

1. **`AuroCopilotActivity.onCreate`**
   (`aaos-shell/.../AuroCopilotActivity.kt:697`) does three things:
   - It restores the mic-permission state.
   - It reads the chrome language and the conversation mode (ADR-105, default VOICE) from
     SharedPreferences.
   - If no graph exists, it calls `bindGraph()` (`:842`) off the main thread.
2. **`bindGraph`** builds `AuroCopilotGraph`
   (`app/.../AuroCopilotGraph.kt:168`) with the real adapter, the OKF bundle asset, platform TTS,
   `pushToTalkHeld` (real mic), `captureEnded`, the ASR binding and the SLM binding. The bindings come
   from `BuildConfig` (Gradle `-Paaos.*`, validated at configuration time in `aaos-shell/build.gradle.kts`).
3. **State lives in a retained `ShellSession` ViewModel** (`aaos-shell/.../ShellSession.kt`), so a
   configuration change keeps the graph, in-flight turns and a hands-free loop.
   - `onCleared` cancels the scope and closes the graph, which releases CarService.
   - `onStop` stops a running hands-free conversation (`AuroCopilotActivity.kt:1317`).

## 3. The turn spine (every text or voice turn)

`CommandTurnProcessor` (`agent/.../conversation/CommandTurnProcessor.kt`): `process` (`:194`) →
`runTurn` (`:391`):

```mermaid
flowchart TD
  U[utterance, normalised] --> ST{small talk? closed table}
  ST -- yes --> STR[fixed reply · no model]
  ST -- no --> EX{explanation question? ADR-107 D5<br/>how/why/what does it mean · کیسے/مطلب · kaise/matlab<br/>no digit, no command word, not live state}
  EX -- yes --> KO[knowledge leg; take only a GROUNDED answer]
  KO -- grounded --> KR[answer + sources]
  KO -- not grounded --> M
  EX -- no --> M[SLM → Intent envelope (grammar-constrained)]
  M --> V[IntentValidator · closed catalog · ranges]
  V --> P[Policy · permissions · confirmation needed?]
  P -- confirm --> C[PendingConfirmation token · Yes/No · spoken answer]
  P -- execute --> E[Executor → VehicleAdapter]
  E --> R[read back → VerificationRecord]
  R --> W[TurnResponder: 'Done' only if MATCHED and moved; otherwise what the car reads, never success]
  V -- no command --> AN[analytics leg] --> K2[knowledge leg allowAbstain]
```

- **Small talk:** `runTurn` around `:401`.
- **Explanation pre-route:** `:419`.
- **Knowledge leg:** `knowledgeOutcomeFor` (`:529`) runs at the no-command exits.
- **Routing:** `route` (`:581`).
- **Confirmation:** `processConfirmation` (`:254`) consumes the registry token; anything that isn't a
  yes/no re-drives the full chain.
- **The SLM never reaches the vehicle.** It produces an `Intent` only (spec §12). Executing anything
  requires the validator, policy, executor and verification in sequence.

## 4. Grounded chat and knowledge (ADR-104, ADR-106)

```mermaid
flowchart LR
  Q[question] --> LG{GroundedChatLeg<br/>agent/.../chat/GroundedChatLeg.kt}
  LG -- no generator (default build) --> X[RagKnowledgeTurnLeg — extractive quote]
  LG --> G[MultiSourceAgentGraph — route → vehicle / memory / OKF retrieval → rerank → registry reconciliation]
  G --> RAG[RagOrchestrator.retrieve<br/>sectionLanguage(original) · retrievalText · hybrid BM25+vectors · corrective pass]
  RAG --> COV[coverage ≥ 0.5 in the better view: as written / glossary English]
  COV --> REG[reply register = script of the sources for mixed / Roman questions]
  REG --> PR[ChatPromptBuilder — numbered passages, rules]
  PR --> GEN[TextGenerationPort — llama-server / in-process]
  GEN --> VAL[GroundedAnswerValidator.validate]
  VAL -- accepted --> A[answer + 'Written on-device from' sources]
  VAL -- rejected / abstained / transport error --> X
```

| Step | Code |
|---|---|
| Graph | `AuroCopilotGraph.kt:1057` (`agentGraph`) |
| Chat generator selected by `SlmBinding` | `:1074`; FAKE gives none |
| Knowledge leg wiring | `:1088` |
| Retrieval entry | `rag/.../RagOrchestrator.kt` `retrieve`. Section language comes from `UrduQueryBridge.sectionLanguage(original)`: UR, EN, or both for mixed questions. Urdu function words are stripped and glossary terms appended (`UrduQueryBridge.retrievalText`). Retrievers are cached per language |
| Coverage | `UrduQueryBridge.coverage` (two views); used by `TokenCoverageQualityEvaluator` and `GroundedChatLeg` |
| Reply register | `RagKnowledgeTurnLeg.replyRegisterFor`: a mixed or Roman question answered from an Urdu section is answered in Urdu script (added in this pass) |
| Validator | `agent/.../chat/GroundedAnswerValidator.kt:137` `validate` |

The validator checks, in order:
1. NOT_IN_SOURCES (the model abstained);
2. normalisation, including Urdu digits and letter variants;
3. a leading title echo is dropped;
4. empty answer, prompt leak, URL;
5. action claim (`containsActionClaim`, `:129`);
6. script (`scriptMatches`, `:248`);
7. citations present and in range;
8. per sentence:
   - unsupported negation (`negationLicensed`, `:217`);
   - unsupported number;
   - word support (≥ 0.6 EN, ≥ 0.5 Roman Urdu and Urdu);
   - for Urdu, phrase support (`phraseSupport`, `:231`, ≥ 0.5);
9. on-topic.

## 5. Voice (ADR-105, ADR-107)

```mermaid
sequenceDiagram
  participant D as Driver
  participant A as AuroCopilotActivity
  participant C as PushToTalkController (:ui seam, :app impl)
  participant S as VoiceSession (:voice)
  participant M as AndroidAudioCapture + SpeechEndpointer
  participant R as ASR (platform / whisper)
  participant T as CommandTurnProcessor
  D->>A: tap Mic (VOICE mode)
  A->>A: startHandsFreeConversation (phase LISTENING)
  loop until Stop / silence / failure / goodbye / 12 turns
    A->>C: beginPushToTalk (Dispatchers.Default)
    C->>S: pushToTalk
    S->>M: capture() — ends on 900 ms silence after speech, 7 s no speech, noise floor from first 300 ms
    M-->>A: captureEnded → phase THINKING
    S->>S: VAD (pause-bridged) → first segment
    S->>R: transcribe (language = driver setting)
    R-->>S: text (confidence fixed 1.0 — see safety doc)
    S->>T: process, or processConfirmation if a pending confirmation is held
    T-->>S: reply (+ knowledge / pending)
    S->>S: speak → TTS playback job
    A->>C: awaitReplySpoken (phase SPEAKING)
  end
  A->>A: stop label stated (HandsFreeStop)
```

| Piece | Code |
|---|---|
| Loop | `AuroCopilotActivity.startHandsFreeConversation` (`:1251`) |
| Loop decision | `ui/.../HandsFreeConversation.kt` |
| Single press (TEXT mode) | `beginPushToTalk` (`:1206`) |
| Capture | `app/.../engine/AndroidAudioCapture.kt` (endpointer factory, `onCaptureEnded`, 30 s bound) |
| Endpointer | `voice/.../SpeechEndpointer.kt` |
| VAD | `voice/.../EnergyVoiceActivityDetector.kt` (`maxPauseChunks` is 8 for a real mic, 0 for fixtures; selected at `AuroCopilotGraph.kt:1331`) |
| Session | `VoiceSession`: `interaction` (`:153`), `runAsrTurn` (`:325`, where spoken confirmations route), `speak` (`:373`), `bargeIn` (`:275`), `awaitSpeechEnd` (`:242`) |
| ASR binding | `AuroCopilotGraph.kt:1301`. PLATFORM_ON_DEVICE (default) uses `PlatformOnDeviceAsrInference` and `aaos-shell/.../AndroidSpeechRecognitionEngine.kt` (on-device recognizer, PCM through EXTRA_AUDIO_SOURCE, API 33+). LOCAL_SERVER uses `LocalAsrServerInference` (multipart WAV plus `language`). IN_PROCESS_WHISPER (ADR-140, opt-in) uses `InProcessWhisperInference` over JNI. FAKE uses the text fixture |

## 6. Vehicle command authorisation

```mermaid
flowchart LR
  I[Intent from SLM] --> CAT{in frozen 8-tool catalog? spec §3.1, ADR-008 no safety-critical tool}
  CAT -- no --> REF[refused, stated]
  CAT --> RNG{arguments in range / grounded in utterance}
  RNG -- no --> REF
  RNG --> POL{policy: permissions · driving state · confirmation class}
  POL -- needs confirmation --> TOK[token, consume-once, expiry] --> ANS{yes / no / other}
  ANS -- yes --> EXE
  ANS -- other --> RECHAIN[treated as a new request]
  POL -- allowed --> EXE[execute] --> RB[read back]
  RB --> VS{VERIFIED / CLOSE_MATCH / MISMATCH / NO_RESPONSE}
  VS --> RESP[wording follows the verification state only]
```

The tool catalog lives in `tooling/` (`MvpToolCatalog.kt`, `CommandExecutor.kt`). The wording rules
live in `agent/.../respond/TurnResponder.kt`; "set to" is built at `:242` from the capability id. The
SLM's text never becomes a command: only the validated `Intent` can.

## 7. Persistence and configuration

| What | Where |
|---|---|
| Memory: conversation, preference, vehicle, agentic | Encrypted under an AndroidKeyStore key (ADR-040). Every scope starts revoked (§20) |
| Trip history, maintenance, dashboard pins, drivers, retention | JSON files in `filesDir`. The activity log is sealed (ADR-092) |
| Preferences | Chrome language, conversation mode (`aurocopilot.voice`/`conversation_mode`), OBD adapter |
| Build bindings | `-Paaos.slmBinding`, `-Paaos.asrBinding` (default `PLATFORM_ON_DEVICE` since ADR-105), `-Paaos.vehicleSource` (PLATFORM / SIMULATED / OBD_ADAPTER / INFO_ONLY) |
