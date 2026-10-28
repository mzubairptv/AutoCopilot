# Product brief — AuroCopilot

*Reviewed 2026-10-28 by static inspection; see [README](README.md) for the evidence vocabulary.*

## Problem

Drivers in Pakistan and similar markets speak English, Urdu, and, most of the time, a mix of the two.
In-car assistants either need the cloud, understand only English, or act on whatever a language model
outputs. AuroCopilot is an **agent, not a chatbot**, as frozen in
[`PHASE_0_REFINEMENT.md` §2](../architecture/PHASE_0_REFINEMENT.md):
- it understands a request in any of three registers;
- it executes only a closed set of comfort actions through a deterministic, verified chain;
- it answers questions about the car only from a local manual;
- it works with no network at all.

## Users and use cases

- **The driver, hands busy, eyes on the road.** Voice is the default mode (ADR-105).
  - "set the temperature to 22", "fan speed 3 کر دو", "آواز 40 کر دیں".
  - "what does an amber warning light mean?", "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟".
  - "hello", "shukriya".
- **The driver parked:** dashboards (Live, Graphs, Diagnostics, Trips, Service) and driver profiles.
- **An OEM or integrator** evaluating a local-AI architecture: the System screen and the eval records.

## Platform

- **AAOS shell:** the module `:aaos-shell`. Its build sets minSdk 35, and it binds `android.car`
  through the `:vehicle-integration` boundary only.
- **Android 12+ head-unit build:** a second flavour that reads the vehicle through a paired ELM327 OBD-II
  adapter (ADR-100), with minSdk 31.
- **SIMULATED build:** a deterministic drive simulator for demos (ADR-072). Every surface states
  SIMULATED DATA.
- Android Auto (phone projection) is **not** a target.

## Core features (evidence level in brackets)

| Feature | Status |
|---|---|
| Comfort commands (temperature 16–30 °C, climate power, fan 0–7, volume 0–100) with read-back verification; "done" only when the vehicle reports the value | Implemented, JVM-tested, emulator-verified (device_copilot-turn.png) |
| Confirmation (§13.2) with a token registry, consume-once; Yes/No buttons; spoken yes/no (ADR-105) | Implemented, JVM-tested. The spoken path has no real-recognizer evidence |
| Grounded chat: SLM-written answers from cited manual sections, deterministic validator, extractive fallback (ADR-104) | Implemented, JVM-tested, CI real-model eval (run 40517696565 AI eval success) |
| Urdu chat: Urdu manual sections, language-matched retrieval, Urdu-aware validator (ADR-106) | Implemented, JVM-tested, local real-model eval; CI chat gate in run 40561240221 recorded success |
| Hands-free voice loop, live end-of-speech, cabin noise floor (ADR-105/107) | Implemented, JVM-tested; one emulator proof on a silent mic (run 40524185583) |
| Speech recognition: platform on-device recognizer by default; whisper.cpp over loopback as an option | Implemented. Real-speech recognition: **UNVERIFIED** (see Testing) |
| Small talk in three registers from closed tables | Implemented, JVM-tested |
| Analytics: trips, driving score, gauges, graphs, diagnostics, service schedule, profiles, activity log, retention | Implemented, JVM- and host-render-tested, emulator captures in `docs/media` |
| Memory: four stores, all off by default, encrypted at rest | Implemented, JVM- and emulator-tested (earlier rungs) |

## Offline and local guarantees (the actual boundaries)

| Component | Where it runs | Network? | When unavailable |
|---|---|---|---|
| Turn chain, policy, verification, small talk, extractive answers | In process | None | Not applicable: always available |
| Intent and chat model (default build) | Scripted `FakeSlmProvider`, which matches only demo phrases | None | Unscripted requests get "not understood"; questions still get extractive answers |
| Intent and chat model (`LLAMA_SERVER_DEVICE`) | llama-server on the device or host **loopback** (ACR-I1: debug variant only gains INTERNET for loopback) | Loopback only | MODEL_FAILURE is audited, the reply is "not understood", and chat falls back to the extractive quote |
| Intent and chat model (`IN_PROCESS_GGUF`) | llama.cpp via JNI, GGUF side-loaded | None | Not device-proven (ADR-074) |
| Speech recognition (default `PLATFORM_ON_DEVICE`) | `SpeechRecognizer.createOnDeviceSpeechRecognizer` | None | A stated "speech recognition failed"; never a fixture fallback |
| Speech recognition (`LOCAL_SERVER`) | whisper-server on loopback | Loopback only | A stated failure |
| TTS | Platform `TextToSpeech` | None | The reply is shown as text (§30) |
| Knowledge bundle | APK asset, compiled at build time | None | The bundle ships with the app |

The release build has no INTERNET permission, and CI's "release APK requests INTERNET" check guards
this (see the CI workflow). The model GGUF is not in the APK.

## Languages

- **UI chrome:** EN and UR resources. The UR strings were reviewed by the coding agent on 2026-10-01,
  **not by a human native speaker**; see [`docs/urdu-native-review-2026-10-01.md`](../urdu-native-review-2026-10-01.md).
- **Replies:** EN, Roman Urdu and Urdu script.
  - Command replies use templates in `agent/.../respond/TurnResponder.kt`.
  - Knowledge answers are model-written or quoted.
- **Knowledge:** 13 English concepts plus 13 agent-translated Urdu concepts (`knowledge/okf/ur/`). They
  are **not native-reviewed**.

## Release readiness (evidence-based)

| Area | Assessment |
|---|---|
| Deterministic core and safety chain | Strong. Frozen architecture, extensive JVM gates, emulator proofs |
| Default build as a voice product | **Not ready.** The default intent model is scripted. A real deployment needs a real-model binding, and the in-process engine is not device-proven |
| Speech recognition quality (EN/UR/mix) | **Unmeasured** on real speech and real recognizers. CI's first whisper run failed its gate for reasons not yet read (UNVERIFIED) |
| Urdu content | Machine-quality, unreviewed. Needs a human native-speaker pass |
| Real vehicle | **Never run in a car.** All vehicle evidence is from the AAOS emulator's VHAL, the mock adapter, or the simulator |

Bottom line: a well-engineered prototype with an unusually strong safety and verification core. It is
not a production voice product until real-speech recognition is measured, the Urdu is reviewed, a real
model binding is device-proven, and it has run on hardware.
