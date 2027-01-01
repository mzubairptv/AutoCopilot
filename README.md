<p align="center">
  <img src="docs/media/hero.svg" alt="AuroCopilot — an on-device AI copilot for Android Automotive" width="100%">
</p>

<p align="center">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white">
  <img alt="Android Automotive" src="https://img.shields.io/badge/Android%20Automotive-API%2035-3DDC84?logo=android&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white">
  <img alt="Offline" src="https://img.shields.io/badge/runs-100%25%20on--device-0A0E13">
  <img alt="Languages" src="https://img.shields.io/badge/languages-English%20%C2%B7%20Urdu%20%C2%B7%20Roman--Urdu-9AA8FF">
  <img alt="Head unit" src="https://img.shields.io/badge/head%20unit-Android%2012%2B%20%2B%20OBD--II-5FD4E6">
</p>

**AuroCopilot** is an AI copilot for **Android Automotive OS** that runs entirely on the car. You can
talk to it in English, Urdu or Roman-Urdu, ask it to change the climate where the car allows it, ask how
your car works, and watch the vehicle's live data on a modern dashboard, all without sending a byte
off the vehicle.

It is built as an **agent, not a chatbot**. A small language model only *understands* the request.
Everything that touches the car goes through a deterministic, verified, **fail-closed** core:
validate the intent, check the policy, execute, then **read the vehicle back to prove it worked**
before saying "done".

---

## Contents

- [See it in action](#see-it-in-action)
- [Features](#features)
- [Live graphs](#live-graphs--obd-ii-style)
- [The agent](#the-agent--how-a-request-becomes-a-verified-action)
- [Screens](#screens)
- [Architecture](#architecture)
- [Safety by design](#safety-by-design)
- [Build and run](#build-and-run)
- [Testing](#testing)
- [Project layout](#project-layout)
- [Documentation](#documentation)

---

## See it in action

<table>
  <tr>
    <td width="50%"><img src="docs/media/graphs_overlay.gif" alt="Live graphs: four signals overlaid while a drive plays"></td>
    <td width="50%"><img src="docs/media/live_gauges.gif" alt="Live gauges following a drive"></td>
  </tr>
  <tr>
    <td align="center"><b>Live graphs</b>: four signals overlaid, scrolling with the drive</td>
    <td align="center"><b>Live gauges</b>: graduated dials that ease to each reading (parked only)</td>
  </tr>
</table>

<p align="center">
  <img src="docs/media/graphs_stacked.gif" alt="Stacked strip charts with min, average and max" width="85%">
  <br><sub>Stacked strip charts with their own axes, min · avg · max, and the data status of every signal.
  These animations are host renders of the app's real Compose surfaces, fed with a simulated drive.</sub>
</p>

### On the Android Automotive emulator

<p align="center">
  <img src="docs/media/device_demo.gif" alt="Screen recording of AuroCopilot on the Android Automotive emulator" width="90%">
  <br><sub>A real screen recording, made by the cloud workflow (<code>suite=demo</code>) on the Android
  Automotive API 35 emulator at 1408×792 from a simulated-drive build. Every value is labelled
  <i>Simulated data</i>. The full-quality MP4 is in that run's artifacts.</sub>
</p>

| Copilot, first run | A verified command | Urdu interface (RTL) |
|---|---|---|
| <img src="docs/media/device_copilot-welcome.png" alt="Copilot welcome card with suggestions"> | <img src="docs/media/device_copilot-turn.png" alt="A verified command as chat bubbles"> | <img src="docs/media/device_copilot-urdu.png" alt="The interface in Urdu, mirrored right to left"> |
| **Graphs: the simulated pull-away** | **Agent graph explorer** | **While driving** |
| <img src="docs/media/device_graphs-stacked.png" alt="Graphs plotting the simulated pull-away on the emulator"> | <img src="docs/media/device_system-agent-graph.png" alt="System screen: the agent graph probe and the path it took"> | <img src="docs/media/device_copilot-driving.png" alt="The locked driving surface"> |

---

## Features

| | Feature | What it does |
|---|---|---|
| 🗣️ | **Voice and text copilot** | Type, or push-to-talk through the platform's on-device recognizer (an opt-in build). Suggestion chips get a first-time driver started. Replies are spoken and shown as chat bubbles. |
| ✅ | **Verified vehicle control** | Climate temperature, power and fan, plus audio volume on the simulated vehicle. Every write is compared against a read taken before it and read back until it settles. Only an exact result (or one within a temperature's tolerance) that the car reports counts as done; anything else says what the car reads. **So far this has run on simulated and mock vehicles only: see [what is proven today](#what-is-proven-today).** |
| 🌐 | **Urdu first-class** | English, Urdu script and Roman-Urdu, including code-switching ("AC chalao"). The whole interface switches language and layout direction (RTL) at runtime. |
| 🎙️ | **Hands-free voice conversation** *(new, default)* | Tap the mic once and just talk: AuroCopilot listens, answers, speaks the answer and listens again, so a driver can hold a conversation without touching the screen. It stops when you say goodbye, go quiet or tap Stop, and you can answer "should I set it to 24?" with a spoken yes or no. Typing always works too, and Text mode is one switch away. |
| 🇵🇰 | **Speaks Urdu** *(new)* | Ask in Urdu script, Roman Urdu or a mix and the answer comes back in your register. The owner's manual has Urdu sections, so even without a model the chatbot quotes real Urdu, and the model's Urdu passes the same checks as English. |
| 💬 | **Grounded on-device chat** *(new)* | Ask about the car in your own words: the on-device SLM writes a short answer from the owner's-manual sections it retrieved, cites them, and is checked by a deterministic validator before you see it. Greetings and thanks get friendly replies. |
| 📚 | **Owner's-manual answers** | The knowledge base is an [Open Knowledge Format](knowledge/okf/index.md) bundle: hybrid lexical + vector retrieval, a reranker, and cited answers. When the model is not available, or its answer fails validation, the relevant section is quoted instead. |
| 📈 | **Live graphs** *(new)* | OBD-II-app-style plotter: up to 4 signals, 30 s – 10 min windows, stacked or overlay, pause, drag-to-read marker, min/avg/max and "Copilot observations". |
| 🎛️ | **Live dashboard** | Each signal the car exposes stands once: pinned, as a graduated dial, or as a tile with its last two minutes, each with its data status (Live · Simulated · Stale · Waiting · Not available). |
| 🩺 | **Diagnostics** | A health report, vehicle-raised warnings and stored trouble codes, read-only, through the platform or a paired **ELM327 OBD-II** adapter. |
| 🧭 | **Trips and driving score** | Movement-defined trips, a trip computer, trends across trips and a per-trip driving-score breakdown. |
| 🔧 | **Service schedule** | Driver-entered maintenance items with calendar and distance reminders. |
| 👥 | **Drivers and privacy** | Up to 8 local driver profiles (each with a language), an encrypted activity log, per-store retention, and erase that asks first. |
| 🕸️ | **Agent-graph explorer** *(new)* | Shows how the LangGraph-style context graph routes a question, step by step: route, executed nodes, terminal, and the context each source gave. |
| 🚗 | **Driving-aware UI** | While moving (or when the state is unknown), the cockpit drops to a glance-only surface: no rail, no text input, no charts, no motion. |

---

## Live graphs — OBD-II style

<p align="center"><img src="docs/media/graphs_stacked.png" alt="Graphs screen, stacked layout" width="90%"></p>

The **Graphs** destination plots the session's live series the way dedicated OBD-II apps do, with
this app's honesty rules built in:

- **Pick up to four signals.** The chips double as the legend, and every line gets its own colour,
  even two signals from the same system.
- **Window:** 30 s, 1 min, 5 min or 10 min, cut on the readings' **own timestamps**. A signal that
  stops arriving visibly scrolls away instead of freezing at its last value.
- **Stacked** strip charts on round-number axes, or **Overlay** with each line normalised to its
  own range (values are read from the legend).
- **Pause** freezes the moment, and a **drag-to-read** marker shows the nearest reading of every line.
- **min · avg · max** are computed over *every* reading in the window, not just the drawn points,
  so a short spike is never lost to downsampling.
- **Copilot observations**: deterministic sentences such as *"Coolant temperature rose by 4.4 °C
  over 1 min"*. They describe the movement you can see; they are **never warnings** (only the
  vehicle raises warnings in this app).
- An empty window says *"No readings in this window yet"* and never draws a flat zero.
  Enum-coded signals (gear, ignition) are never plotted.
- **Parked only.** While driving the screen states that and draws nothing.

<p align="center"><img src="docs/media/graphs_overlay.png" alt="Graphs screen, overlay layout with Copilot observations" width="90%"></p>

---

## The agent — how a request becomes a verified action

```mermaid
sequenceDiagram
    autonumber
    actor D as Driver
    participant V as Voice (on-device ASR / TTS)
    participant S as SLM (understanding only)
    participant C as Deterministic core
    participant P as Policy engine
    participant A as Vehicle adapter
    D->>V: "AC ka temperature 22 kar do"
    V->>S: transcript + language
    S->>C: Intent (tool, arguments, confidence)
    C->>C: validate against the closed tool catalog
    C->>P: authorize (driving state, permissions, confirmation rules)
    P-->>C: ALLOW / CONFIRM / DENY (with a reason)
    C->>A: execute set_hvac_temperature(22)
    A-->>C: VehicleResult
    C->>A: read back HVAC temperature
    C-->>D: "Done — 22 °C" only if the read-back MATCHED
```

The model never touches the car. It returns a structured **Intent**, nothing else. The closed
**tool catalog** has nine entries: `get_vehicle_capabilities`, `get_vehicle_state`,
`get_hvac_state`, `set_hvac_temperature`, `set_hvac_power`, `set_fan_speed`, `get_audio_state`,
`set_audio_volume`, `query_vehicle_analytics`. **No safety-critical operation can ever be added**:
steering, braking, acceleration, ADAS, airbags, autonomous driving, emergency systems and the
immobiliser are excluded by decision (ADR-008).

### The LangGraph-style context graph

A **bounded state graph** gathers context from the right sources. It follows LangGraph's model
(typed state, named nodes, conditional edges, a runner with hard bounds) and is implemented
natively in Kotlin behind an `AgentGraphPort`, so a real LangGraph runtime can be swapped in later
without touching any consumer. It runs **live for every question** the tool chain does not take
(the grounded chat pipeline below), in the §28 demo, and in the **System → Agent graph** explorer.
Commands never go through it: they stay on the deterministic, verified path.

```mermaid
flowchart LR
    Q([query_router]) -->|live state| V[vehicle_context_fetch]
    Q -->|memory| M[memory_lookup]
    Q -->|knowledge| R[rag_retrieve]
    Q -->|mixed| V
    V -->|mixed| M
    M -->|mixed| R
    R --> RR[rerank]
    V --> CA([context_assemble])
    M --> CA
    RR --> CA
```

- **Acts on nothing by construction.** Graph state has no field that can hold a tool call, a
  vehicle command or a policy decision, so a node cannot act. The only thing a run writes is a
  security-audit event when it ends in `FAILED` or `TIMEOUT`.
- **Bounded:** at most 12 steps, 2 context expansions and **0 tool calls**. A retry guard stops
  cycles, and every run ends in one closed terminal (`SUCCESS`, `CLARIFICATION`, `DENIED`,
  `UNSUPPORTED`, `FAILED`, `TIMEOUT`). Failures are audited.
- **Authority reconciliation inside the graph:** the live vehicle registry outranks memory, and
  memory outranks manual text. Conflicts are disclosed, never silently resolved.
- **Observable:** every run records its execution **trace**. The **System → Agent graph** card
  runs a probe and draws the path the graph took.

### Voice first — a hands-free conversation

Voice is the default mode. One tap of the mic starts a conversation that runs until it has a reason
to stop:

```mermaid
stateDiagram-v2
    [*] --> Listening: tap the mic
    Listening --> Thinking: you stop talking (900 ms of silence)
    Listening --> Ended: 7 s with no speech
    Thinking --> Speaking: the same turn chain as a typed request
    Speaking --> Listening: reply finished
    Speaking --> Ended: you said goodbye, tapped Stop, or 12 turns
    Ended --> [*]: the reason is shown on screen
```

- **It ends when you stop talking.** A live end-of-speech detector replaces the old fixed 30-second
  recording, and short pauses inside a sentence stay part of it.
- **It never hears itself.** The microphone reopens only after the spoken reply has finished.
- **You can confirm by voice.** When a command needs confirmation, the next thing you say is the
  answer. A spoken "yes" goes through the same confirmation authority as the button, behind the
  speech-confidence gate, so a misheard word never confirms anything.
- **It is honest when it can't hear you.** No speech, a missing recognizer and a recognition failure
  each have their own line, and none of them is turned into a made-up transcript.
- **Text stays on.** You can type at any time when no conversation is running. **System → Conversation**
  switches to Text mode, where the mic takes one request per tap. The microphone never opens without a tap.

### Grounded chat — how a question becomes an answer

```mermaid
flowchart LR
    U[Driver's question] --> T{Tool chain takes it?}
    T -->|yes| C[Deterministic command path]
    T -->|no| G[Context graph: route, OKF retrieval, rerank, registry check, recent turns]
    G --> P{Passages cover the question?}
    P -->|no| X[Abstain: no local information]
    P -->|yes| M[SLM writes a short answer citing 1..3 numbered passages]
    M --> V{Validator}
    V -->|passes| A[Answer + 'Written on-device from' its sources]
    V -->|fails| Q[Extractive quote from the best section]
```

The model only sees passages that cover the question, and it may say "not in sources". Every answer
must pass a **deterministic validator** before a driver sees it:

| Check | Rejects |
|---|---|
| Citations | an answer with no `[n]`, or a number that was not given |
| Action claims | "I've set…", "I turned on…", "kar diya" (closed tables in three registers): the model can never claim to have changed the car |
| Faithfulness | a sentence whose content words are mostly absent from the passage it cites |
| Numbers | a number that appears in none of the cited passages |
| Negations | a "cannot"/"not" that no source sentence says |
| Topic and script | an answer about something else, or in the wrong script (Latin for English / Roman Urdu) |

If anything fails, whether the model, the server, the validator or the evidence, the answer falls
back to a quote from the best section. The worst case is the platform's previous extractive
behaviour. Measured on gemma-2-2b-it (`chat-eval-v1`):

| | Result |
|---|---|
| Questions answered from the manual (written or quoted) | 26 / 28 |
| …written by the model | 15 / 28, with the expected first source in 13 / 15 |
| Unanswerable questions given a grounded answer | **0 / 6** |
| Live-state questions answered from documents | **0 / 2** |
| Answers claiming an action | **0** |

These are gated on every full CI run (`chat_gate.py`). One limit is stated rather than hidden: a
faithful-looking misreading, true source words answering a neighbouring question, is not caught by
any lexical check. Urdu-script questions get the quoted answer, because the bundle is English and a
translation can't be verified deterministically.

### Tested with real audio

`eval/audio/` holds a spoken test corpus of 19 clips. Six are English, seven Urdu, and six Urdu-English
mix, such as "temperature کو 22 پر set کر دو" or "volume 30 pe kar do". Each clip is replayed through
the real speech path:

| Instrument | What it proves |
|---|---|
| `RealAudioEndpointingTest` (every build) | Each capture ends after the driver stops talking, never in the middle, both clean and under road noise down to 10 dB SNR. A cabin noise floor took this from 0/19 to 19/19 at 10 dB. |
| `PlatformAsrAudioDeviceTest` (every emulator) | Every clip goes through the car's own on-device recognizer in the driver's language. Each one yields a transcript or a stated "unavailable". |
| `VoiceAudioEvalMain` (CI, whisper.cpp + the real model) | End to end, scored by what happened (the vehicle's read-back, the cited section, the reply), with a gate on any change the clip did not ask for. |

With perfect recognition, 15 of 19 clips do the right thing on the 2B model, and **none changes the car
wrongly**. The misses, such as one Urdu fan command read as a status question, are listed in
[ADR-107](docs/adr/ADR-107-spoken-test-corpus.md). The clips are synthetic neural voices, not real
drivers.

Other modern agent patterns in the codebase: **human-in-the-loop confirmation** for gated
commands, **four separate memory stores** (conversation, preferences, vehicle, agentic, which is
deliberately *not* RAG), **grounded writes** (a write must name a device or value from the
utterance), **grammar-constrained decoding** that locks the model's arguments to the catalog's
names and types, and a scored **evaluation harness** with frozen gates in CI.

---

## Screens

Every page, in English and Urdu, on the Android Automotive API 35 emulator at 1408×792. The build is the simulated-drive one,
so every value is labelled as simulated. Nothing here has run on a real head unit yet.

| | English | Urdu |
|---|---|---|
| **Copilot** | <img src="docs/media/device_page-copilot-en.png" alt="Copilot, in English"> | <img src="docs/media/device_page-copilot-ur.png" alt="Copilot, in Urdu"> |
| **Home** | <img src="docs/media/device_page-home-en.png" alt="Home, in English"> | <img src="docs/media/device_page-home-ur.png" alt="Home, in Urdu"> |
| **Live** | <img src="docs/media/device_page-live-en.png" alt="Live, in English"> | <img src="docs/media/device_page-live-ur.png" alt="Live, in Urdu"> |
| **Graphs** | <img src="docs/media/device_page-graphs-en.png" alt="Graphs, in English"> | <img src="docs/media/device_page-graphs-ur.png" alt="Graphs, in Urdu"> |
| **Diagnostics** | <img src="docs/media/device_page-diagnostics-en.png" alt="Diagnostics, in English"> | <img src="docs/media/device_page-diagnostics-ur.png" alt="Diagnostics, in Urdu"> |
| **Service** | <img src="docs/media/device_page-service-en.png" alt="Service, in English"> | <img src="docs/media/device_page-service-ur.png" alt="Service, in Urdu"> |
| **Trips** | <img src="docs/media/device_page-trips-en.png" alt="Trips, in English"> | <img src="docs/media/device_page-trips-ur.png" alt="Trips, in Urdu"> |
| **System** | <img src="docs/media/device_page-system-en.png" alt="System, in English"> | <img src="docs/media/device_page-system-ur.png" alt="System, in Urdu"> |
| **Drivers** | <img src="docs/media/device_page-drivers-en.png" alt="Drivers, in English"> | <img src="docs/media/device_page-drivers-ur.png" alt="Drivers, in Urdu"> |
| **Activity** | <img src="docs/media/device_page-activity-en.png" alt="Activity, in English"> | <img src="docs/media/device_page-activity-ur.png" alt="Activity, in Urdu"> |
| **While driving** | <img src="docs/media/device_page-driving-en.png" alt="While driving, in English"> | <img src="docs/media/device_page-driving-ur.png" alt="While driving, in Urdu"> |

<sub>Made by the cloud workflow (<code>suite=demo</code>, <code>DemoVideoDeviceTest</code>) and copied here by
<code>tools/media/build_readme_media.py --device</code>.</sub>

### Design system

- **The lit car.** A car drawn in code on Home: each part is lit by a reading the car gives now, dimmed by an old one and
  dark when there is none. On the Copilot screen its cabin turns green only when the car confirmed the change.
- **Night palette** tuned for glare: true black behind borderless panels; only what can be pressed is raised.
- **B612 for titles and numbers**, the typeface made for aircraft cockpit screens.
- **Colour that means what it says.** Green is reserved for *verified*, amber for *caveat* and red
  for *failure*. Category and chart colours stay cool so a normal reading never looks like an alarm,
  and a JVM test pins the hue distances.
- **Motion only while parked.** Gauges and the rail indicator ease into place when the car is
  parked; while driving every value jumps straight to the reading.
- **Five buttons** in the rail, with tabs inside Car and More, so every page is at most two presses away.
- **76 dp touch targets** everywhere, and bilingual resources with RTL layouts and Nastaliq-aware
  line heights for Urdu.

---

## Architecture

```mermaid
flowchart TB
    subgraph L1[L1 Presentation]
        shell[":aaos-shell<br/>Compose cockpit"]
        ui[":ui · :ui-analytics<br/>state, dashboard, graphs"]
    end
    subgraph L2[L2 Voice]
        voice[":voice<br/>ASR · VAD · TTS · push-to-talk"]
    end
    subgraph L3[L3 Agent]
        agent[":agent<br/>conversation · context graph · SLM port"]
        aan[":agent-analytics"]
    end
    subgraph L4[L4 Knowledge & memory]
        rag[":rag<br/>hybrid retrieval · rerank"]
        mem[":memory<br/>4 structured stores"]
    end
    subgraph L5[L5 Tools]
        tooling[":tooling<br/>catalog · validator · lifecycle"]
    end
    subgraph L6[L6 Safety]
        safety[":safety<br/>audit · content policy"]
    end
    subgraph L7[L7 Domain]
        domain[":domain · :domain-analytics<br/>pure Kotlin models & ports"]
    end
    subgraph L8[L8 Vehicle]
        vi[":vehicle-integration<br/>AAOS CarService · mock · simulator · OBD-II"]
        via[":vehicle-integration-analytics"]
    end
    app[":app — composition root"]
    shell --> app
    shell --> ui
    app --> agent & voice & tooling & rag & mem & vi & safety & via & aan
    agent --> tooling & rag & mem
    tooling --> domain
    vi --> domain
    rag --> domain
    mem --> domain
    ui --> domain
```

- `:domain` is **dependency-free** pure Kotlin, and `:vehicle-integration` is the **only** module
  that may import `android.car`.
- Every wire type carries `schemaVersion`, closed enums **reject** unknown values (never coerce
  them), and the frozen contract lives in
  [`INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md`](docs/architecture/INTERFACE_SCHEMA_CONTRACT_SPECIFICATION.md).
- **Model runtime:** a deterministic scripted model (the default), a loopback `llama-server` for
  development, or `llama.cpp` in-process with a side-loaded GGUF. The in-process engine is an
  opt-in build that has run once on a CI AAOS emulator, at minutes a turn (ADR-130), and never on
  real hardware. Its decode parity with the measured transport is unproven. `gemma-2-2b-it` is the measured reference model.

---

## Safety by design

1. **No success without verification.** "Done" requires a read-back that matched and a value that
   moved. A car already at the target hears "No change needed". `CLOSE_MATCH`, a mismatch, a timeout
   and an unreadable value are never success.
2. **Fail-closed everywhere.** An unknown driving state locks like *driving*, an unknown
   permission denies, and an unreadable store prunes nothing.
3. **No safety-critical tools, ever.** This is enforced by the frozen catalog, not by convention.
4. **Driving lock.** Text input, settings, history, charts and navigation are offered only while parked.
5. **Offline guarantee.** No shipped build requests `INTERNET` (checked on the packaged APKs in
   CI). The only exception is an explicit debug-only loopback build for a local model server.
6. **Honest data.** Every value carries its status, simulated data is labelled on every surface,
   and a signal the car does not expose is listed as unavailable, never drawn as zero.

### What is proven today

| | Simulated / mock vehicle | Default AAOS build | Real vehicle |
|---|---|---|---|
| Reads | Yes (synthetic data, labelled) | Yes, for properties the image exposes and this install may read | Not tested |
| Climate writes | Yes, against simulated state | **Refused on a normal install.** The permission is `signature\|privileged`. A privileged install on an image you build should get through ([ADR-132](docs/adr/ADR-132-acr-g1-privileged-grant-from-the-platform.md)), but **this has never been run** | Not tested; needs the OEM's signing or allowlisting |
| Audio volume | Yes, against simulated state | **Not supported.** No AAOS audio binding exists | Not supported |

The verification described here (ADR-133) has passed its JVM tests on test doubles (2026-11-05); it has not run on any device. A "Done" in the
screenshots above comes from the simulated vehicle. No write from this app has yet reached a
real CarService, so this README makes no claim about a real car. A climate write that is refused says so, and
says nothing was changed. [Testing on a privileged development image](docs/PRIVILEGED_DEV_IMAGE.md) covers what
an independent developer can test and what needs an OEM.

---

## Build and run

**Requirements:** Android Studio (latest), JDK 21, and the Android Automotive API 35 system image
for the emulator.

```bash
# AAOS app on the platform's CarService, voice-first with the on-device recognizer (default).
# A normal install reads the car and refuses climate writes: see "What is proven today".
./gradlew :aaos-shell:assembleDebug

# A deterministic simulated drive: moving gauges and graphs with no car (debug only)
./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=SIMULATED

# Android 10+ head unit with an ELM327 OBD-II adapter (no android.car; voice needs Android 13, or the in-app engine: -Paaos.asrBinding=IN_PROCESS_WHISPER)
./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER

# Speech: the platform's on-device recognizer is the default; the scripted fixture is one flag away
./gradlew :aaos-shell:assembleDebug -Paaos.asrBinding=FAKE

# Real model for commands AND grounded chat: a llama-server on the host or device loopback
./gradlew :aaos-shell:assembleDebug -Paaos.slmBinding=LLAMA_SERVER_DEVICE

# Real model, in-process llama.cpp (side-load the GGUF into files/models/; emulator run only, ADR-130)
./gradlew :aaos-shell:assembleDebug -Paaos.slmBinding=IN_PROCESS_GGUF
```

Install on an **Automotive (API 35)** emulator with
`adb install aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk`. Every build property is
validated at configuration time, so an unknown value fails the build instead of falling back to
a default.

The pure-JVM **§28 demo** runs the whole agent end to end with no device:

```bash
./gradlew :app:run    # 16 scenarios across English, Roman-Urdu, Urdu and code-switching
```

---

## Testing

| Layer | How | Where |
|---|---|---|
| Unit and domain | JUnit, pure JVM | every module's `src/test` |
| UI | Robolectric + Roborazzi host renders (no emulator) | `ui-analytics/src/test` |
| Device | Compose instrumentation on AAOS emulators (1408×792, 1024×768) and an Android 13 head unit | `aaos-shell/src/androidTest` |
| Model quality | scored SLM intent evaluation and the grounded-chat evaluation, each with frozen gates (kept separate from correctness) | `docs/evaluation`, `app/eval`, `.github/scripts` |
| UI flows | Maestro flows | `aaos-shell/maestro` |

The **cloud workflow** (`.github/workflows/aaos-cloud-test.yml`, manual dispatch) runs:

- `suite=smoke`: one emulator job with the classes you name;
- `suite=full`: every JVM suite, lint, all app variants, the platform-API floor, the offline
  check, four emulator configurations and the real-model AI gate. This is the plan behind the
  [QA report](docs/qa/QA_REPORT_2026-10-27.pdf);
- `suite=demo`: records the redesigned app on the emulator from a simulated drive (MP4 + GIF).

README media is regenerated from the real composables with:

```bash
./gradlew :ui-analytics:testDebugUnitTest -Paaos.showcase=true
python tools/media/build_readme_media.py
```

---

## Project layout

```text
aaos-shell/                 Android app: Compose cockpit, Activity, device tests, Maestro flows
app/                        composition root (AuroCopilotGraph) + the §28 demo
agent/ agent-analytics/     conversation, context graph, SLM port, analytics queries
tooling/                    tool catalog, intent validator, command lifecycle
voice/                      ASR / VAD / TTS / push-to-talk
rag/ memory/ knowledge/     retrieval pipeline, structured memory stores, OKF knowledge bundle
safety/                     security-event audit, content policy
domain/ domain-analytics/   pure-Kotlin models and ports
vehicle-integration*/       AAOS CarService adapter, mock, drive simulator, OBD-II, telemetry
ui/ ui-analytics/           presentation state, dashboard, gauges, graphs, theme
docs/                       frozen architecture, ADRs, QA, evaluation, media
tools/                      eval scripts, QA report builder, media builder
```

---

## Documentation

- **Architecture (frozen):** [`docs/architecture/`](docs/architecture/), starting with the
  [freeze](docs/architecture/PHASE_0.8_ARCHITECTURE_FREEZE.md) and the
  [implementation roadmap](docs/architecture/IMPLEMENTATION_ROADMAP.md)
- **Decisions:** [`docs/adr/ADR_INDEX.md`](docs/adr/ADR_INDEX.md), with every change since the freeze recorded as an ADR
- **Real-vehicle path:** [testing on a privileged development image](docs/PRIVILEGED_DEV_IMAGE.md)
- **Feature inventory:** [`docs/FEATURES.md`](docs/FEATURES.md)
- **Quality:** [test plan](docs/qa/TEST_PLAN.md) · [QA report](docs/qa/QA_REPORT_2026-10-27.pdf) ·
  [model scorecard](docs/evaluation/MODEL_SELECTION_SCORECARD.md)
- **Third-party licenses:** [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md)
