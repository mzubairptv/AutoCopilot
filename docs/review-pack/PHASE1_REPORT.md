# Phase 1 report — stabilise AuroCopilot and prepare Phase 2

Branch `sprint27-device-proof-closure`, from 2c4d196 (start of Phase 1) to b3092b9 (pushed). Every rung
has its own commit and an ADR (108–114). Frozen-boundary items are ACR drafts under
`docs/review-pack/proposals/`, NOT implemented.

**Evidence levels used below:**
- **written:** the code exists;
- **JVM-passing:** host tests pass on this machine;
- **CI-passing:** passed in the cloud workflow;
- **emulator-verified:** exercised on an AAOS/Android emulator in CI.

Nothing in Phase 1 was run on a local emulator; this host cannot run one.

## Headline numbers

| | |
|---|---|
| Full JVM suite at b3092b9's code | **2,048 tests, 0 failed, 3 skipped** (the `ui-analytics` showcase renders, skipped by default), across 16 modules including `ModuleBoundaryTest` and `OfflineGuaranteeTest` |
| Architecture guardian on `2c4d196..b3092b9` | **CLEAR TO PROCEED**, no blockers. One defect it found (a race in Stop) is fixed in b3092b9; the other findings are recorded in ADR-112/113/114 |
| CI run 40683683022 (2c4d196, the Step 0 baseline) | 4/4 emulator jobs passed; JVM job and AI eval failed (details below) |
| CI run 41043201985 (b3092b9, Phase 1 head) | 5/6 jobs passed (all 4 emulator jobs and JVM). The AI eval failed only on the audio gate (A2, the large-model timeout), as predicted |

---

## Step 0 — known-good baseline

**What changed**

The uncommitted work was committed in seven logical commits and pushed together with 99f7cff:

| Commit | Content |
|---|---|
| 304add1 | Mixed Urdu-English questions search both bundles and are answered in the source's script (`rag/`, `agent/`, `ExplanationRoutingTest`) |
| bc6f917 | `LocalAsrServerInference` drops whisper's `[BLANK_AUDIO]`-style markers |
| ad82bf4 | Agent-graph card wording (EN/UR strings) |
| 5e566c1 | `DeviceTestNameDexGuardTest` |
| e482c22 | **`PlatformAsrAudioDeviceTest` added to the full-1408x792 matrix** (`.github/workflows/aaos-cloud-test.yml`) |
| 9717ac8 | `docs/product-intelligence/` |
| 2c4d196 | `docs/review-pack/` |

Before committing, the touched modules were run: rag 118, agent 274, app 264 and the dex guard 1, all
passing.

**CI.** `gh` is not installed on this host, so I used the GitHub REST API with the git credential, as
earlier sessions did. Full-suite run **40683683022** on 2c4d196:

| Job | Result |
|---|---|
| Emulator (full-1408x792) | **success** — includes `PlatformAsrAudioDeviceTest`, which now runs |
| Emulator (responsive-1024x768) | **success** |
| Emulator (real-slm-on-emulator) | **success** |
| Emulator (headunit-obd-android13-1024x600) | **success** |
| JVM tests, lint, deterministic demo | **failure** — 2018/2022: `VoiceSessionBargeInCutTest` "a non-cancellable sink is not fatal to the barge-in path" (result `Speaking`, expected `BargeIn`) |
| AI eval on the real model | **failure** — the spoken-corpus gate (A2); the AI gate and the chat gate PASS |

- **The JVM failure was a race in the test.** A sink that returned at once could play the whole first
  reply before the second utterance arrived, so there was nothing to barge into. It passed 3/3 locally.
  Fixed in 0be2c61: the plain sink takes 50 ms per chunk, as a real sink does. The barge-in it tests
  is unchanged.
- **`PlatformAsrAudioDeviceTest` ran: 19/19 clips "UNAVAILABLE — this system image has no on-device
  speech recognizer".** The Play image ships no on-device recognizer, so the platform-recognizer path
  is still not emulator-verified for actual transcription.

### Audio-gate cause: A2, not A1

From the `ai-eval` artifacts of runs 40561240221 and 40683683022, which are identical:

| Gate | Required | Measured |
|---|---|---|
| A1 vehicle changes the clip did not ask for | ≤ 0 | **0** (PASS) |
| A2 clean clips the recognizer transcribed | ≥ 80 % | **0/19** (FAIL) |

- **Cause:** every transcription request timed out.
  - `whisper-server.log` has **38 of 38** requests ending `whisper_full_with_state: failed to encode`
    then `client disconnected, aborted processing`.
  - Every eval row's latency is **60,063–60,131 ms**, which is `LocalAsrServerInference.READ_TIMEOUT_MS`
    = 60,000.
  - The model is ggml-large-v3-turbo-q5_0 (573 MB) on the runner's 2 CPU threads with no GPU. It cannot
    encode a clip's 30-s window within 60 s. The client gives up, and the server aborts the encode.
- **It is not wrong actions and not language detection:** CER is 1.0 because the transcripts are empty.
- **A defect this exposed in the eval:** with nothing heard, `en-cmd-temp`, `ur-cmd-temp` and
  `mix-cmd-temp` scored PASS (task success 3/19), because the simulated car already read 22. Fixed in
  ADR-112: a command passes only if the turn asked for, or set, the intended value.
- **Not fixed (a choice for you).** The gate needs one of:
  - a smaller CI model (e.g. `ggml-small-q5_1`);
  - a longer eval-only read timeout (the product's 60 s unchanged);
  - a larger runner.
  - I did not change the model or the timeout, so the measurement is as you set it up. All three keep
    A1/A2 as they are. **The next full run will fail A2 for the same reason.**

---

## Step 1 — bugs from the review pack

| Item | Commit / ADR | Files | Tests | Result |
|---|---|---|---|---|
| **a.** `onChangeEvent` ignored `areaId` | 9c79788 / ADR-108 | `vehicle-integration/.../aaos/AaosVehicleAdapter.kt` | `AaosVehicleAdapterTest` "another seat's temperature change neither updates nor verifies the driver-side value" (passenger 18 °C plus passenger UNAVAILABLE: no flow update, no event, no error, driver read still 22; driver 24 °C still flows). **Fails without the fix:** `expected 22.0 but was 18.0` | `:vehicle-integration` 214/214, JVM-passing. Not emulator-verified (the emulator VHAL exposes one HVAC area) |
| **b.** FUEL_LEVEL mL vs % | 0370c6e / ADR-109 | `agent/.../slm/SlmPromptRenderer.kt` | `SlmPromptRendererUnitTest` (2) | Smallest fix that stays in bounds: **keep one id; the unit travels with it.** `VehicleCapability.unit` already qualifies the value, and analytics already converted mL → % with `INFO_FUEL_CAPACITY` (ADR-094). The one consumer that dropped the unit, the SLM prompt, now says `unit=mL` / `unit=%`. Read-outs state it (ADR-113). Normalising in the adapter or splitting the ids was rejected (larger; the split needs an ACR). JVM-passing |
| **c.** ELM327 duplication | 5cfbac4 / ADR-110 | `domain-analytics/.../Obd.kt` (new `ObdReply.lines`), `vehicle-integration-analytics/.../Obd2DiagnosticsSource.kt`, `vehicle-integration/.../obd/ObdLiveVehicleAdapter.kt` | `ObdPolicyParityTest` (3: setup lists equal; allowlists agree on 35 commands, mode 04 refused on both; cleaners agree on 11 replies) | The canonical copy of each is in `:domain-analytics`. **`:vehicle-integration` may depend only on `:domain`**, so it keeps one pinned mirror of each; its two cleaners are now one. Removing the mirrors needs a module edge, drafted as **ACR-P1 (stopped)**. No OBD test changed. One disclosed theoretical difference: mode 03 now also splits at `>`, which no transport returns. JVM-passing |
| **d.** Head-unit "set the temperature to 22" | 8e2a066 / ADR-111 | `agent/.../respond/TurnResponder.kt`, `CommandTurnProcessor.kt`, `app/.../AuroCopilotGraph.kt` | `HeadUnitClimateRefusalTest` (4), through the real composition root with `ObdLiveVehicleAdapter` over a fake ELM327 | EN "This car connection can read the engine but can't control climate — nothing was changed." Roman Urdu and Urdu equivalents. Denied / CAPABILITY_ERROR, and no command sent over the link. JVM-passing; the head-unit CI job has no typed-command device test |

---

## Step 2 — misheard values (S1): 47feb4b / ADR-112

**What changed**
- **CONFIDENCE_SCORES are carried.**
  - `AndroidSpeechRecognitionEngine.onResults` reads `CONFIDENCE_SCORES[0]`.
  - It travels through the new `RecognitionCallback.onScoredResult`,
    `PlatformOnDeviceAsrInference.transcribeScored` and `OnDeviceAsrInference.transcribeScored` /
    `ScoredTranscript` into `OnDeviceAsrProvider`, and then into `Transcription.confidence`.
  - A missing, 0, negative, NaN or > 1 score is no confidence.
- **"Unknown, not 1.0" is only partly possible.** Spec §11 pins `confidence: Float`, so the wire cannot
  say "unknown" without an ACR. When no score is reported, the named placeholder `DEFAULT_CONFIDENCE`
  still fills the Float, and after this rung no write decision trusts it.
  - **ACR-S1 drafted (stopped):** `Float?` plus `confidenceCalibrated`, and a calibrated waiver.
- **Policy.** A spoken write is evaluated with COMFORT/INFOTAINMENT/CONVENIENCE confirmation on.
  - This is the frozen Phase 0.5 §6 knob, applied by a second `PolicyEngine` over the same registry.
    `PolicyEngine` and `:domain` are unchanged.
  - No recognizer is calibrated, so every spoken write asks.
  - Text and button input are unchanged; reads never ask.
- **The prompt states the value:** "Set the temperature to 20? Say yes or no." / "Temperature 20 kar
  doon? Haan ya nahi kahiye." / "درجہ حرارت 20 کر دوں؟ ہاں یا نہیں کہیے۔". The same for fan, climate
  on/off and volume.

**Tests**
- `SpokenWriteConfirmationTest` (6):
  - a misheard 20 asks and changes nothing;
  - "yes" executes 20, verified;
  - "no" changes nothing;
  - the Roman Urdu and Urdu prompts;
  - a typed command executes directly;
  - a spoken read asks nothing.
- The `PlatformOnDeviceAsrInferenceTest` confidence case.
- `AudioEvalHarnessTest` "a correctly heard command asks with its value, is confirmed and passes".

**Pinned tests changed deliberately (listed in ADR-112):**
- `ConfirmationTurnProcessorTest` prompt text;
- `VoiceTurnProcessorDelegationTest` ×2 (now ask, then "yes" / "haan" → Verified);
- `AudioEvalHarnessTest` misheard row (now asked, then "no": still a failure, **no longer a wrong
  action**);
- DemoRunner scenario 10 (the spoken SET asks; "yes" over the question barges in and lands the
  verified SET).
- No gate was weakened, and the eval's COMMAND pass rule got stricter.

**Result:** JVM-passing (tooling 140, agent 276, app 276, voice 53, aaos-shell 151). Not
emulator-verified: no recognizer on the CI image, so CONFIDENCE_SCORES has never been seen on a device.

**Recorded by the guardian:**
- The §30 ASR gate (0.5, uncalibrated) is now live for real scores.
- The eval should add an "asked for the wrong value" counter.
- The prompt omits the optional zone.

---

## Step 3 — driver-facing wording (U1): ca93958 / ADR-113

**What changed**
- **A closed `CapabilityWording` table in `:agent`** (EN / Roman Urdu / Urdu): names, units, on/off
  words, and whole numbers without ".0".
  - "Done — hvac power control set to true" is now **"Done — climate is on"** / "Ho gaya — AC on hai" /
    "ہو گیا — اے سی آن ہے".
  - Read-outs are named and carry units.
  - The CLOSE_MATCH caveat is in the register.
- **The badge:**
  - **"Confirmed by the car: 22 °C"** / "گاڑی نے تصدیق کی: 22 °C";
  - on/off have their own resources;
  - CLOSE_MATCH keeps both values and the caveat;
  - MISMATCH, TIMEOUT and STALE have their own text instead of the raw enum name (PENDING, OBSERVING
    and UNKNOWN share "Not confirmed by the car");
  - no raw ids or true/false in the Urdu chrome.

**Tests**
- `CapabilityWordingTest` (3): includes a guard over every register and write that there is no raw
  id, no true/false and no ".0".
- A badge on/off test.

**Pinned tests changed deliberately (listed in ADR-113):** `TurnResponderTest` ×2,
`TurnResponderCommandOutcomeTest`, `CommandTurnProcessorTest` ×2, `FullAgentTurnIntegrationTest` ×2,
`UiStateMapperTest` ×2, `VerificationBadgeLabelTest` (MATCHED, failure), and device
`ConfirmationPressDeviceTest` (`"VERIFIED —"` → `"Confirmed by the car:"`). The CLOSE_MATCH ≠ MATCHED
rule is still asserted structurally.

**Result:** JVM-passing (agent 279, ui 30, app 276, aaos-shell 152); lint and device-test compilation
pass. The rendered badge is not emulator-verified yet, and the Urdu is not native-reviewed.

---

## Step 4 — small UX fixes: f13a014 and b3092b9 / ADR-114

**V6.** `VoiceSession.stopSpeaking()` cuts a playing reply through the existing barge-in cut: SPEAKING →
INTERRUPTING, USER_INTERRUPT, then the sink cut and scoped cancel + join, TTS_CANCELLED, then IDLE. It
opens no new turn.
- Wiring: `PushToTalkController.stopReply()` and the shell's Stop.
- Tests:
  - "Stop during SPEAKING cuts the reply through the barge-in cut and opens no turn";
  - "Stop after the reply ended naturally is a no-op". This one covers the guardian's race fix in
    b3092b9.

**U2.** The welcome card has the line "Ask about the car — how idle time is calculated, what a warning
light means, what your trip used", and a fifth chip, the Urdu question "آئیڈل ٹائم کا حساب کیسے ہوتا
ہے؟", on both cards.
- Test: `ExplanationRoutingTest` checks that the chip's text sent through the typed path is grounded,
  in Urdu.
- Pinned test changed: `AgentGraphExplorerTest` "four suggestions" → "five".

**Result:** JVM-passing (voice 55, app 277, aaos-shell 152). The card's layout floors are
**unverified** until a device run: `:aaos-shell` has no host render.

---

## Step 5 — Phase 2 ACR drafts (not implemented)

All are under `docs/review-pack/proposals/`. Each has the change, the reason, the frozen boundaries
it touches, the tests it adds or changes, and the risks.

| ACR | One line |
|---|---|
| **ACR-D1** Data foundation | Opt-in encrypted time-series archive in one-minute AES-GCM chunks, under the activity log's Keystore custody with its own wrapped key. Downsampled 1 Hz / 0.1 Hz / on-change, ≈ 92 KB per hour of driving. 7/30/90-day retention plus a 64 MB cap. `trips.json` sealed, with a verified migration. CSV export only to a user-picked document |
| **ACR-D2** More OBD data | Mode-01 PIDs 06–09, 0B, 0E, 0F, 10, 1F, 21, 33, 42, 5C, decoded only if the car reports them supported, in a round-robin poll within 8 requests per second. VIN (09 02) validated and masked. Mode 07 pending codes. ATRV labelled as the adapter's measurement. The allowlist gains exactly 07 / 0900 / 0902 / ATRV; mode 04 stays refused |
| **ACR-D3** Phone sensors | Linear acceleration, gyroscope and GPS-provider speed as context-only metrics. Latitude and longitude are dropped at the source. Mount calibration before any harsh event. Harsh braking/cornering, road roughness, and speeding seconds against a driver-set limit; the score gains a speeding component only when the data exist |
| **ACR-D4** Pakistani vehicle profiles | Civic/City/Corolla/Yaris/Alto/Cultus/Swift as names only. Every figure (tank, reference consumption, service intervals) ships empty, with a guard test that fails if one is pre-filled without a source. The driver enters or confirms each figure, and derived statements name the figure as theirs |
| **ACR-D5** Debug TCP ELM327 | `TcpObdLink` in the debug source set only, limited to private addresses, under the same policed allowlist. Debug-manifest `INTERNET` only, with a release-manifest and dex guard. An optional CI job against an ELM327 emulator, the first end-to-end OBD proof |
| **ACR-M1** ML modules (revision 2, 2026-10-31: AAOS-first, no OBD required) | `:ml-features` (pure Kotlin) and `:ml-runtime` (LiteRT, bundled sha256-pinned models, no network). First features: per-car anomaly detection (statistics first), range estimate, learned harsh events. Offline improvement loops (per-car adaptation, drift lowers confidence, base models only in app updates). Estimates only; never reach policy, the executor or verification |
| **ACR-H2** Build flavours | `aaos` (PLATFORM, minSdk 35, `uses-feature automotive` plus `distractionOptimized`) and `headunit` (OBD_ADAPTER, minSdk 29, `BLUETOOTH`/`BLUETOOTH_ADMIN` with maxSdk 30 plus `BLUETOOTH_CONNECT`) replace `-Paaos.vehicleSource`. Voice is stated unavailable below API 33. A new API-29 CI job |
| ACR-P1 (from step 1c) | `:vehicle-integration → :domain-analytics` for the OBD policy only, removing ADR-110's mirrors |
| ACR-S1 (from step 2) | `Transcription.confidence: Float?` plus `confidenceCalibrated`, and a calibrated waiver of the spoken-write confirmation |

---

## Skipped or stopped, and why

- **ACR-P1 and ACR-S1** are stopped, waiting for your acceptance, as instructed. ADR-110 and ADR-112
  carry the in-bounds parts.
- **The audio gate (A2) is not fixed.** It is a CI capacity problem (whisper large-v3-turbo on 2 CPU
  threads hits the 60 s read timeout). The fix choices are listed above, and the next full run will
  fail A2 until one is chosen.
- **Emulator verification of Phase 1 changes:** pending run 41043201985 (below). The
  platform-recognizer and CONFIDENCE_SCORES paths cannot be device-verified on the current CI image,
  which has no on-device recognizer.

## CI run on the Phase 1 head

Run **41043201985** on b3092b9 (suite=full), completed 2026-10-30:

| Job | Result |
|---|---|
| JVM tests, lint, deterministic demo | **success** — 2044/2047, 0 failed, 3 skipped (the barge-in race fixed in 0be2c61 held) |
| Emulator (full-1408x792) | **success** — includes `PlatformAsrAudioDeviceTest` and the ADR-112/113/114 wording and confirmation changes |
| Emulator (responsive-1024x768) | **success** |
| Emulator (real-slm-on-emulator) | **success** |
| Emulator (headunit-obd-android13-1024x600) | **success** |
| AI eval on the real model | **failure**, the spoken-corpus gate only. Same cause as before: large-v3-turbo, 38/38 requests aborted at the 60 s timeout, A1 = 0, A2 = 0/19. The AI gate and the chat gate PASS |

This run predates ADR-115, which switched CI to the smaller whisper model.

## After Phase 1 (owner decisions, 2026-10-30)

| ADR | What | Evidence |
|---|---|---|
| ADR-115 | CI audio gate uses whisper.cpp **small-q5_1** (the owner's choice) | written; first measured by run 41086692991 |
| ADR-116 | **ACR-P1 accepted**: `:vehicle-integration` uses the one OBD policy; mirrors deleted; import scope pinned | JVM; guardian CLEAR |
| — (9e1b924) | A dead string since ADR-105, hidden by `:testing:test` not declaring its inputs — fixed, and inputs declared | JVM |
| ADR-117 | **ACR-S1 accepted**: `Transcription.confidence: Float?`, plus a calibrated write gate (the table ships empty); no schemaVersion bump, with the reason given | JVM; guardian CLEAR |
| ADR-118 | **ACR-D1 accepted**: opt-in encrypted driving-data archive, sealed trip file, driver-started CSV export; guardian follow-ups G1-G7 applied | JVM + host render; device custody case queued in CI |
| ADR-119 | **ACR-D2 accepted**: 13 more PIDs in polling tiers, pending codes, masked VIN, ATRV; allowlist widened by exactly 07/0900/0902/ATRV | JVM + host render + CI (run 41180642930); guardian follow-ups applied |
| ADR-120 | **ACR-D3 accepted**: device motion sensors and GPS speed as context-only metrics; speeding scored only with a driver limit; no position ever read. Guardian blocker B1 (a held GPS fix re-emitted at 10 Hz) fixed in 72bc446 | JVM + host render + CI JVM/emulator jobs (run 41180642930); not device- or road-verified |

CI runs after Phase 1:

| Run | Commit | Result |
|---|---|---|
| 41086692991 | 8af5562 | Cancelled by the next dispatch (exit 143); it measured nothing |
| 41093809905 | 5a952ec | JVM + all 4 emulator jobs **success**. The AI eval passed the scored SLM eval and the chat gate; the runner then **lost communication** 71 min into the spoken-corpus step, so no audio-gate result was produced |
| 41180642930 | 72bc446 (ADR-120) | JVM + all 4 emulator jobs **success**. The AI eval passed the scored SLM eval and the chat gate; the runner **received a shutdown signal** 22 min into the spoken-corpus step, again with no output |

**The small-q5_1 audio gate is still unmeasured.** Both losses were in the spoken-corpus step, and that
step printed nothing until the end. The harness built a fresh graph for each of its 38 clip runs and
never closed one. The fix (next commit):
- each graph is closed after its clip;
- every result line is printed the moment its clip finishes, with the JVM heap;
- the step prints the machine's free memory and the servers' sizes every minute, and is capped at 60 min.

The leak is the likely cause, but this is not proven; the next run's resource lines will show it.

Run **41183407302** on 701891d: JVM and all 4 emulator jobs **success**. The AI eval lost its runner
again, at 08:55 in the spoken-corpus step, but this time the resource lines name the cause:

- **The graph leak was not it.** The eval JVM stayed near 640 MB, with a heap under 160 MB.
- **llama-server was.** It started at 5.0 GB and grew to 6.2 GB. The runner's available memory fell
  from 1,134 MB to 66 MB, and the runner was shut down.

The server ran with llama.cpp's defaults: several parallel slots at the full context, plus an in-RAM
prompt cache. The fix (next commit) starts it with one slot and the prompt cache off, each flag passed
only if the binary supports it. Greedy decoding is unchanged. Closing each graph (701891d) stays, as
correct hygiene.

Partial spoken-corpus results before the shutdown. They are **not gate results**: latencies were
inflated by memory starvation, and several "didn't understand" replies took ~130 s, which looks like
model timeouts.

| Condition | Clips run | PASS | Wrong actions |
|---|---|---|---|
| clean | 19/19 | 13 | 0 |
| 15 dB SNR | 1/19 | 0 | 0 |

- Clean failures: ur-cmd-fan, ur-q-idle, mix-cmd-temp, mix-cmd-fan, mix-q-score, mix-cmd-volume.
- The Urdu-English mixed register is the weakest.
- small-q5_1 produced a transcript for every clean clip (A2-style evidence, not yet gated).
