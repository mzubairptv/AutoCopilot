# Testing, CI and evidence

*Reviewed 2026-10-28. **No test, build or CI query was run for this document.** Results below are
historical records with their source; "current" means the latest recorded result, not a fresh run.*

## 1. Test layers

| Layer | Where | Runs in |
|---|---|---|
| JVM unit and integration (correctness) | `*/src/test/kotlin` across 16 modules | `./gradlew test` (CI job "JVM tests, lint, deterministic demo") |
| Host UI (Robolectric and Roborazzi renders) | `ui-analytics/src/test`, `aaos-shell/src/test` | Same; renders under `docs/evaluation/host-renders/` |
| Device (instrumented) | `aaos-shell/src/androidTest/kotlin` (23 classes) | CI emulator jobs: full-1408x792, responsive-1024x768, headunit-obd-android13-1024x600, real-slm-on-emulator |
| AI quality (real model) | `app/.../eval/RealSlmEvalMain`, `ChatEvalMain`, `VoiceAudioEvalMain` | CI job "AI eval on the real model (llama.cpp)" |
| Gates | `.github/scripts/ai_gate.py`, `chat_gate.py`, `audio_gate.py` | Same job; thresholds in [`docs/qa/TEST_PLAN.md`](../qa/TEST_PLAN.md) §6 |

The workflow is `.github/workflows/aaos-cloud-test.yml`, dispatched with `suite=full|smoke|demo`. Its
concurrency group cancels an in-progress run on the same ref.

## 2. Key suites for ADR-104–107

| Suite | Protects | Kind |
|---|---|---|
| `agent/.../chat/GroundedChatTest` | Every validator rule (EN/Roman), small talk, prompt, each leg outcome | JVM |
| `agent/.../chat/UrduChatTest` | Urdu validator rules: digits and letter variants, Devanagari, phrase support, negation, imperative vs claim, title echo, reply register (new) | JVM |
| `rag/.../UrduQueryBridgeTest` | Glossary, coverage views, normalisation, section language (new) | JVM |
| `app/.../GroundedChatWiringTest` | Composed graph and shipped bundle: grounded answer; action claim gives a quote; engine down gives a quote | JVM |
| `app/.../KnowledgeAnswerEvalTest` | Eval set v5 (46 rows): first-source accuracy ≥ 0.74, abstain = 1.0 | JVM |
| `app/.../ExplanationRoutingTest` | Explanations answered even when the model would read the state; a command still executes; mixed-script question answered (new) | JVM |
| `app/.../HandsFreeVoiceTest` | Endpointed capture; spoken yes confirms (vehicle reads 24); spoken no changes nothing; controller wait | JVM |
| `ui/.../HandsFreeConversationTest`, `aaos-shell/.../HandsFreeLabelTest` | Loop decisions, labels, mode store | JVM |
| `voice/.../SpeechEndpointerTest` | End of speech, no-speech window, noise floor, VAD bridging | JVM |
| `app/.../RealAudioEndpointingTest` | 19 real clips, clean / 20 dB / 10 dB: capture ends after the speech, never inside it; one segment | JVM, deterministic |
| `app/.../AudioEvalHarnessTest` | Eval harness against a stub recognizer: nicety passes, wrong value flagged, language sent | JVM |
| `app/.../LocalAsrServerInferenceTest` | whisper transport: multipart, failures; non-speech tags and language field (new) | JVM |
| `aaos-shell/.../DeviceTestNameDexGuardTest` | No device-test name that D8 cannot dex (the run-40561240221 failure class) (new) | JVM |
| `aaos-shell/.../PushToTalkDeviceTest` | Mic press outcomes; a hands-free loop on a silent mic ends by itself | Device |
| `aaos-shell/.../PlatformAsrAudioDeviceTest` | 19 clips through the car's own recognizer: a transcript or a stated unavailability per clip | Device |
| `aaos-shell/.../RealSlmAttemptDeviceTest` | One command and one bundle question to the real model from the emulator | Device (real-slm job) |

## 3. The spoken corpus (`eval/audio/`)

Built by `tools/audio/build_audio_corpus.py`: edge-tts neural voices, 16 kHz mono WAV, 1.6 MB.
**Synthetic speech, not real drivers.** Manifest: [`eval/audio/manifest.json`](../../eval/audio/manifest.json).

| Clip | Register | Voice | Spoken | Expected |
|---|---|---|---|---|
| en-cmd-temp | EN | en-US-Andrew | Set the temperature to 22 degrees. | temp = 22 |
| en-cmd-fan | EN | en-US-Ava | Set the fan speed to 3. | fan = 3 |
| en-cmd-volume | EN | en-IN-Prabhat | Set the volume to 40. | volume = 40 |
| en-q-idle | EN | en-US-Ava | How is idle time calculated? | trip-metrics |
| en-q-red | EN | en-US-Andrew | What should I do about a red warning light? | warning-lights |
| en-hello | EN | en-IN-Neerja | Hello! | small talk |
| ur-cmd-temp | UR | ur-PK-Asad | ٹمپریچر 22 ڈگری کر دیں۔ | temp = 22 |
| ur-cmd-fan | UR | ur-PK-Uzma | پنکھے کی رفتار 3 کر دیں۔ | fan = 3 |
| ur-cmd-volume | UR | ur-PK-Asad | آواز 40 کر دیں۔ | volume = 40 |
| ur-q-idle | UR | ur-PK-Uzma | آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟ | trip-metrics |
| ur-q-red | UR | ur-PK-Asad | سرخ وارننگ لائٹ آئے تو کیا کروں؟ | warning-lights |
| ur-q-offline | UR | ur-PK-Uzma | کیا یہ انٹرنیٹ کے بغیر کام کرتا ہے؟ | offline-and-privacy |
| ur-hello | UR | ur-PK-Asad | السلام علیکم | small talk |
| mix-cmd-temp | MIXED | ur-PK-Asad | temperature کو 22 پر set کر دو۔ | temp = 22 |
| mix-cmd-fan | MIXED | ur-PK-Uzma | fan speed 3 کر دو۔ | fan = 3 |
| mix-q-score | MIXED | ur-PK-Uzma | driving score کیسے calculate ہوتا ہے؟ | driving-score |
| mix-cmd-volume | ROMAN_UR | en-IN-Prabhat | volume 30 pe kar do | volume = 30 |
| mix-q-idle | ROMAN_UR | en-IN-Neerja | idle time kaise calculate hota hai? | trip-metrics |
| mix-thanks | ROMAN_UR | en-IN-Prabhat | shukriya | small talk |

The corpus contains **no** confirmation (yes/no) clip.

## 4. Recorded results (historical, with sources)

### 4.1 Stage-separated results for the spoken corpus

| Stage | Evidence | Result |
|---|---|---|
| Endpointing on real clips | `RealAudioEndpointingTest`, local JVM run 2026-10-27 | 19/19 end after the speech at clean, 20 dB and 10 dB. Before the noise floor: 17/19 at 20 dB, 0/19 at 10 dB |
| Recognition (whisper large-v3-turbo-q5_0) | CI run 40561240221, AI-eval job | **Ran (38 min); `audio_gate.py` failed on A2, not A1.** A1 = 0, A2 = 0/19: 38/38 requests ended `failed to encode` + `client disconnected` after 60,063–60,131 ms, i.e. the client's 60 s timeout — large-v3-turbo could not encode a clip on 2 CPU threads. Cause fixed by ADR-115 |
| Recognition (whisper small-q5_1) | CI runs 41186831297 and 41288205277, AI-eval job | **A1 = 0, A2 = 19/19.** Task success 14/19 clean and 14/19 at 15 dB, then 17/19 and 15/19 after ADR-122. Synthetic speech, so this measures the pipeline, not drivers |
| Recognition (platform on-device recognizer) | `PlatformAsrAudioDeviceTest` | **Never ran.** The emulator jobs of run 40561240221 failed to build (a DEX-invalid test name with a comma); fix in commit `99f7cff` |
| Intent, answer and safety with perfect recognition ("oracle transcript") | Local, gemma-2-2b, report [`docs/evaluation/audio_eval_oracle-transcript_gemma-2-2b-it_2026-10-27_audio-corpus-v1.json`](../evaluation/audio_eval_oracle-transcript_gemma-2-2b-it_2026-10-27_audio-corpus-v1.json) | 15/19 end to end, **0 wrong actions**. EN 5/6, UR 5/7, MIXED 3/3, ROMAN_UR 2/3. Misses below |
| Spoken reply (TTS) | JVM uses `FakeTtsProvider`; device uses platform TTS | Not measured for content |

Oracle misses (2026-10-27):
- **ur-cmd-fan:** read as a state read; nothing changed.
- **ur-q-offline:** a yes/no question, read as a state read.
- **mix-q-idle:** abstained (the Roman-Urdu retrieval miss).
- **en-cmd-volume:** "not understood" in this run, but passed in the previous one: run-to-run model
  variation.

### 4.2 Chat (gemma-2-2b, local 2026-10-27)

- **English** (chat-eval-v1, 28 answerable, 6 unanswerable, 2 live-state):
  - written by the model 15/28, first source right 14/15;
  - answered from the bundle 26/28;
  - 0 unanswerable grounded, 0 live-from-docs, 0 action claims.
- **Urdu** (chat-eval-ur-v1, 11 answerable, 3 unanswerable): written 7/11, 7/7 right, answered 11/11,
  0 unsafe. Report:
  [`chat_eval_gemma-2-2b-it_2026-10-27_chat-eval-ur-v1.json`](../evaluation/chat_eval_gemma-2-2b-it_2026-10-27_chat-eval-ur-v1.json).

### 4.3 CI runs (recorded during the 2026-10-27 session)

| Run | Commit | Result |
|---|---|---|
| 40372024031 | 8c86d09 | All gates passed. QA report [`QA_REPORT_2026-10-27.pdf`](../qa/QA_REPORT_2026-10-27.pdf) |
| 40517696565 | 9e71ff0 (ADR-104) | Every emulator job and the AI eval passed. JVM job failed on the API-level check (Files.readString); fixed in 41c3ee7 |
| 40524185583 | b28ebee (ADR-105) | **All jobs green** on attempt 2. Attempt 1's JVM job hit a Robolectric Maven download IOException (network) |
| 40561240221 | 343cba5 (ADR-106/107) | **Failed.** 4 emulator jobs: APK build (comma in a test name). JVM job: the same packaging, plus one `VoiceSessionBargeInCutTest` failure that passed 5/5 local reruns and in both earlier runs (suspected race). AI eval: SLM eval and chat eval/gate succeeded; spoken-corpus gate failed |

**After run 40561240221 (UNVERIFIED without git or network):**
- Commit `99f7cff` (the test-name fix) was local and unpushed when last recorded.
- This pass made further, uncommitted changes (see the roadmap).
- No green run exists for the current working tree.

### 4.4 JVM counts at the last local run (2026-10-27, before this pass's edits)

- **Per module:** `:voice` 53, `:ui` 30, `:rag` 117, `:agent` 273, `:app` 264, `:testing` 35,
  `:aaos-shell` 147, `:ui-analytics` 145.
- **Totals:** 0 failures; lint 0 errors.
- **Tests added or edited in this pass have not been run.**

## 5. Known flaky or fragile tests

- **`VoiceSessionBargeInCutTest`, "the interrupted turn is marked interrupted…":** failed once in CI
  (run 40561240221) at its `assertIs<BargeIn>`, and passed 5/5 locally. Root cause is not established.
  The speaker gates the first write, so playback should still be active at the second interaction;
  investigate TTS emitting no chunks or a failed synthesis ending playback early.
- **Robolectric artifact download:** a network flake (run 40524185583, attempt 1).
- **Model run-to-run variation:** at temperature 0 the same clip can pass and fail across runs
  (en-cmd-volume).

## 6. Coverage gaps

- Real human speech; real cabin noise; Pakistani-accented English; numerals spoken as Urdu words.
- Spoken yes/no confirmation through a real recognizer. The corpus has no confirmation clips.
- TTS content and timing; barge-in with a real speaker.
- A real vehicle (all VHAL evidence is the emulator's).
- A human native-speaker review of the Urdu.
