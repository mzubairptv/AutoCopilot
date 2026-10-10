# ADR-072: Plan phase 5 — the drive simulator, the declared data origin, and simulated history kept apart 

- **Status:** Accepted (2026-10-10, the user's decision to file it as drafted, recorded in the build session). Implemented in commit 99e3085; guardian verdict CLEAR TO PROCEED. **ADR-recordable, not an ACR**: no module edge, wire shape, tool, policy path or frozen port moved (guardian audits). Where this record states a READING of a frozen text, the user's acceptance of this ADR is the acceptance of that reading.
- **D1 — Simulator.** `ScriptedDriveVehicleAdapter`: deterministic 10-minute loop, consistent telemetry
  at 1 Hz, climate/audio via the mock (verified against simulated state), telemetry read-only,
  safety levels never less strict than the AAOS catalog.
- **D2 — Origin at the binding.** Closed `VehicleDataOrigin { PLATFORM, SIMULATED }`; the graph takes a
  declared `dataOrigin` (null = undeclared, nothing labelled) and **refuses** a simulator bound without
  SIMULATED. No `VehicleState` provenance field (that would be an ACR).
- **D3 — Separate history.** A SIMULATED graph keeps its own trip file (`*.simulated.json`), enforced
  in the graph — the guardian's blocker (demo trips loading as real history after a reinstall).
- **D4 — Build-time selection, debug only.** `-Paaos.vehicleSource` (default PLATFORM; unknown values
  fail configuration); **release is always PLATFORM**. No runtime toggle (would be an ACR-class
  change: a switch that could turn a simulation into a claimed measurement).
- **D5 — ADR-062 D1 reading (asks for acceptance).** D1's "never inferred from gear or speed" forbids
  inferring the PLATFORM's driving state. In a simulation the simulator is the only owner of that
  state, so it reports PARKED only in gear P (a stop at a light stays DRIVING, as AAOS IDLING does).
  Residual case recorded: a sideloaded DEBUG simulated build on a real head unit — the platform still
  blocks the activity while moving because the shell declares no `distractionOptimized`.
- **D6 — Labelling.** A SIMULATED DATA chip in the existing badge row (no new row: layout floors);
  grounded analytics answers carry a per-register suffix.
- **Recorded deviations from plan G:** command replies and their TTS keep the frozen wording (no
  "demo" suffix); `DiagnosticsSnapshot` and scenario hooks not built; no UI/device test yet proves
  the chip renders; four new Urdu strings are outside the ADR-069 sign-off (listed in the review
  sheet addendum).
