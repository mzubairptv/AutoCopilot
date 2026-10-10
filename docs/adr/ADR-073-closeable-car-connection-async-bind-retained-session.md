# ADR-073: Plan phase 1 — one closeable CarService connection, an asynchronous bind, and a retained shell session

- **Status:** Accepted (2026-10-10, the user's decision to file it as drafted, recorded in the build session). Implemented in commit 869fd3c; guardian verdict CLEAR TO PROCEED. **ADR-recordable, not an ACR**: no module edge, wire shape, tool, policy path or frozen port moved (guardian audits). Where this record states a READING of a frozen text, the user's acceptance of this ADR is the acceptance of that reading.
- **D1 — Connection reuse (I-20).** The factory built a new `Car` per operation and disconnected none.
  Now one `AaosCarConnection` per adapter over the application context, reusing a liveness-checked
  `Car` (`isConnected`) and replacing a dead one — read as keeping ADR-062 D2 / ADR-068's "never a
  cached STALE handle" contract. Two new stub methods (`Car.isConnected`, `Car.disconnect`) are public
  API but **not yet dexdump-verified** against the API-35 jar — the device session must confirm.
- **D2 — Teardown (I-07, ADR-063 D5's owed item).** `AaosVehicleAdapter : AutoCloseable` unregisters
  its callbacks and releases the connection; `AuroCopilotGraph.close()`; the frozen `VehicleAdapter`
  port is unchanged (capability check, not a port member).
- **D3 — Retained session (I-06).** `ShellSession` (a ViewModel; no new dependency) owns the graph,
  turns, pending confirmations and the turn scope, so day/night / locale / font-scale recreation keeps
  them; `onCleared` is the only place the graph closes.
- **D4 — Async bind (I-05).** Construction runs on Default in a companion function that cannot capture
  the Activity; turn entries wait for an in-flight bind. The rung-27 injection seam stays synchronous.
- **D6 — Proof seam.** `AuroCopilotActivity.isBindSettled` + androidTest `awaitBindSettled()`, applied to
  the launch and memory-card layout floors and the "Stored turns: 0" proof, so they measure the BOUND
  surface. A superseded or cancelled construction is closed via `constructUnlessSuperseded`
  (`withContext` across a dispatcher switch drops a cancelled caller's result — mutation-checked test).
- **D5 — One bind at a time.** A generation token supersedes an in-flight bind (a Reconnect double-tap
  or a test injection right after launch); a superseded or cancelled construction closes the graph it
  built. The wait is visible (IN_FLIGHT, which also disables the controls).
- **Amends (wording, not boundaries):** ADR-062 D2 ("same per-operation resolution pattern" → per
  operation, over one liveness-checked connection); ADR-068 D1 (the bind is no longer parked in
  `onCreate`, and a press during an in-flight bind waits instead of stating `VehicleNotBound`);
  **discharges ADR-063 D5** (listener unregistration "owed and named"). Side effect recorded:
  `unregisterCallback` previously reached a brand-new `Car`'s manager that never held the callback.
- **No new dependency** (`lifecycle-viewmodel` 2.9.4 arrives through `activity-compose`; plan J-7's
  expected dependency did not materialise).
- **AAOS DEPENDENT, to verify in the device window:** `Car.isConnected`/`disconnect` descriptors
  (dexdump); connection counts (`dumpsys activity services`); CarService-crash behaviour now that the
  handle is created over the application context (AOSP may kill the process rather than finish the
  Activity — the client is torn down either way, never left stale).
- **Not claimed:** no device run — the async launch, the recreation behaviour and the connection
  reuse are JVM-proven only; deferred to the plan's Phase 8 device window (host RAM: 0.89 GB free).
  Device proofs the guardian named as sensitive to bind timing: `ConfirmationPressDeviceTest`,
  `PushToTalkDeviceTest`, `LayoutRegressionDeviceTest` (pending-confirmation, launch and memory-card
  floors), `ShellOnDeviceProofTest` ("Stored turns: 0" passes trivially before the bind lands).
