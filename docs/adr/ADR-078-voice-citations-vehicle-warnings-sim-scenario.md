# ADR-078: Spoken answers cited on screen, vehicle-raised warnings on Diagnostics, a simulator low-fuel scenario, and the cockpit device proofs

> **Amended by [ADR-094](ADR-094-host-closures-platform-property-ids.md) (2026-10-22):** D2's `FUEL_LEVEL_LOW`
> id "287310597" was wrong (0x0305 is ENGINE_RPM's id). The platform value is **287310853**
> (0x11200405). The decision (vehicle-raised warnings only) stands.

- **Status:** Accepted (2026-10-11, the user's direction to "start making other features and complete
  the still-to-do things"). Guardian verdict CLEAR TO PROCEED; F1 (unnamed metric ids in replies) and
  the `aaos.simScenario` pin fixed before commit. **ADR-recordable, not an ACR**: no module
  edge, dependency, manifest permission, spec wire shape, tool entry, policy or authorization path
  moved. The new vehicle binding is read-only TELEMETRY (ADR-070 ACR-E posture); the MVP catalog
  stays at eight tools (ADR-008 untouched).
- **D1 — Spoken answers are cited (closes ADR-075 D3's recorded limit).** `VoiceTurnOutcome.knowledge`
  (additive, default null) carries the delegate's knowledge answer; `VoiceSession.lastKnowledgeSources`
  mirrors the grounded titles exactly as ADR-057's `lastPendingConfirmation` mirrors the pending
  (display-only, cleared by a turn that cited nothing); `UiPushToTalkOutcome.sources` carries plain
  strings across the `:ui` seam only when the press produced a reply. `:aaos-shell` still names no
  `:voice` type, and no execution path changed.
- **D2 — Vehicle-raised warnings only.** `FUEL_LEVEL_LOW` (AOSP 287310597, BOOLEAN, global, read
  permission CAR_ENERGY — already declared) is bound read-only. Diagnostics gains a Warnings section
  built by the pure `warningLines`: one line per DISCOVERED warning signal (Reported / Not reported /
  No current value + its data status); a stale reading is not a current fact; a car that offers no
  warning signal is stated as such, never as "no warnings". **The app applies no threshold of its own
  to a real car** — no "coolant above X" claim exists anywhere.
- **D3 — Simulator scenario.** `DriveScenario` (closed: STANDARD, LOW_FUEL — moves only the initial
  simulated fuel level) selected at build time by `-Paaos.simScenario` (debug; the release variant is
  always PLATFORM, so the scenario is inert there). The simulated car raises its own warning below
  15 % — a simulation constant, because the simulator plays the platform; every value stays SIMULATED.
- **D4 — Cockpit device proofs written** (ADR-076 owed list): every vehicle destination renders while
  parked; a PLATFORM build shows no simulated status; a selected vehicle destination yields to the
  conversation surface while driving. Plus Maestro flow `08_low_fuel_warning.yaml`. **Not run** — the
  host had 0.9 GB free RAM, below what the AAOS emulator needs.
- **D5 — Measured and rejected:** plural folding in `RagTokenizer` left the knowledge eval at 26/35
  (it gained three rows and lost three) and the RAG matrix unchanged, so it was reverted. Recorded so
  it is not retried blind; a real improvement needs the semantic embedding cell (ADR-039, OPEN).
- **D6 — Replies name every vehicle signal (guardian F1).** `MetricLabels.forMetric` names all
  fifteen vehicle metric ids — seven had fallen through to the raw id (engine load, throttle, the
  three climate signals, volume, and the new low-fuel warning), so a status reply could say
  "FUEL_LEVEL_LOW off". `MetricLabelsCoverageTest` enumerates `MetricIds` and fails on any unnamed id.
  Also discharges ADR-076 D5's "no low-fuel scenario" deviation and ADR-072's "scenario hooks not built".
- **Owed (device window):** run `CockpitDeviceTest`, Maestro flows 01–08, layout floors with the
  five-item rail; AAOS DEPENDENT: confirm the image publishes `FUEL_LEVEL_LOW` and that CAR_ENERGY
  grants it (if not published, the surface states "offers no warning signals" — the intended outcome).
- **DATA REQUIRED:** six new Urdu strings on the native-review addendum.
- **Gates:** `./gradlew test --rerun-tasks` 1527/0/0 (was 1518); `:app:run` 16/16; verify-setup PASS;
  androidTest compiles.
