# AuroCopilot — product intelligence

> Written 2026-10-28 by static inspection of the repository (source, docs, tests, screenshots, recorded
> reports). **No build, test, emulator, git or network command was run for this pass.** Statements about
> CI runs come from records made earlier in the same development session and are marked as such; anything
> that would need a live check is marked **UNVERIFIED**.

AuroCopilot (repository `AuroCopilot`, GitHub `SaadInnovates/AutoCopilot`) is a voice-first, fully local
in-car assistant for **Android Automotive OS**. It reads and changes a small, fixed set of comfort
controls (cabin temperature, climate power, fan speed, audio volume), always reading the value back
before it says "done". It answers questions from an owner's-manual knowledge bundle with citations, and
it shows trip analytics and vehicle status, in English, Roman Urdu and Urdu script. A small language
model (gemma-2-2b-it) understands requests and can write answers. The model never acts on the car: a
deterministic, fail-closed chain decides and verifies every action.

## Read in this order

| # | Document | What it gives you |
|---|---|---|
| 1 | [CHATGPT_HANDOFF.md](CHATGPT_HANDOFF.md) | Everything in one place, for a new engineer or AI assistant. Start here. |
| 2 | [PRODUCT_BRIEF.md](PRODUCT_BRIEF.md) | Goals, scope, features, offline boundaries, and release readiness from evidence |
| 3 | [ARCHITECTURE_AND_DATA_FLOWS.md](ARCHITECTURE_AND_DATA_FLOWS.md) | Modules, the turn spine, chat, voice and command flows, with file:line references |
| 4 | [FEATURES_AND_SCREENS.md](FEATURES_AND_SCREENS.md) | Feature catalog, the ten screens, a screenshot index, and the evidence level of each |
| 5 | [AI_VOICE_URDU_AND_SAFETY.md](AI_VOICE_URDU_AND_SAFETY.md) | Model, retrieval, validator, Urdu, voice pipeline, and command safety boundaries |
| 6 | [TESTING_CI_AND_EVIDENCE.md](TESTING_CI_AND_EVIDENCE.md) | Test inventory, the audio corpus, CI jobs, and recorded results, history kept separate |
| 7 | [KNOWN_GAPS_AND_ROADMAP.md](KNOWN_GAPS_AND_ROADMAP.md) | Prioritised findings (safety first), what this pass fixed, and what needs validation |

## Authoritative sources these documents summarise (they win on conflict)

- **The frozen architecture**: [`docs/architecture/`](../architecture/), with the freeze in
  [`PHASE_0.8_ARCHITECTURE_FREEZE.md`](../architecture/PHASE_0.8_ARCHITECTURE_FREEZE.md). The project
  rules are in [`CLAUDE.md`](../../CLAUDE.md) and [`AGENTS.md`](../../AGENTS.md).
- **Decisions**: [`docs/adr/ADR_INDEX.md`](../adr/ADR_INDEX.md). The four most recent rungs:
  - [ADR-104](../adr/ADR-104-grounded-on-device-chat.md): grounded chat
  - [ADR-105](../adr/ADR-105-hands-free-voice-conversation.md): hands-free voice
  - [ADR-106](../adr/ADR-106-urdu-grounded-chat.md): Urdu chat
  - [ADR-107](../adr/ADR-107-spoken-test-corpus.md): spoken test corpus
- **Feature inventory**: [`docs/FEATURES.md`](../FEATURES.md)
- **Test plan and gates**: [`docs/qa/TEST_PLAN.md`](../qa/TEST_PLAN.md). QA reports:
  [`docs/qa/QA_REPORT_2026-10-27.pdf`](../qa/QA_REPORT_2026-10-27.pdf), with its campaign data in
  [`campaign-2026-10-27.json`](../qa/campaign-2026-10-27.json).
- **Evaluation records**: [`docs/evaluation/`](../evaluation/) (SLM, RAG, chat, Urdu chat and audio
  reports). Device notes are in [`docs/evaluation/device/`](../evaluation/device/).
- **Screenshots**: [`docs/media/`](../media/) holds real AAOS emulator captures (`device_*.png`) and host
  renders. [`docs/evaluation/host-renders/`](../evaluation/host-renders/) holds dated Roborazzi renders,
  each folder with its own README.
- **Knowledge bundle**: [`knowledge/okf/`](../../knowledge/okf/) (English) and
  [`knowledge/okf/ur/`](../../knowledge/okf/ur/) (Urdu). Both compile into
  `aaos-shell/src/main/assets/okf/knowledge.okf.json`.
- **Spoken corpus**: [`eval/audio/manifest.json`](../../eval/audio/manifest.json), with 19 WAV clips.
- **Product README**: [`README.md`](../../README.md)

## Evidence vocabulary used throughout

| Label | Meaning |
|---|---|
| **Implemented** | The code exists, as read in this pass |
| **JVM-tested** | A JVM test asserts it; the pass/fail record cited comes from the session in which it was run |
| **Emulator-verified** | An instrumented test or capture on an AAOS emulator in CI (Google's API-35 image) |
| **CI-verified** | A recorded CI run, cited by its run id |
| **Hardware-validated** | Run in a real car. **Nothing in this repository is hardware-validated.** |
| **UNVERIFIED** | Could not be checked without running a command |
