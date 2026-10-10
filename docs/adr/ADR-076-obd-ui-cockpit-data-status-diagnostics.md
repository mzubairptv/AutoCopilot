# ADR-076: OBD-UI plan — five-destination cockpit, gauges and one data-status vocabulary, a read-only diagnostics port, and the Maestro flows

- **Status:** Accepted (2026-10-10, the user's approval of the OBD-UI plan, "OBD-II-inspired UI +
  vehicle-agnostic offline AI"). Guardian verdict CLEAR TO PROCEED; F2–F6 fixed before commit.
  **ADR-recordable, not an ACR**: no module edge, dependency, manifest, spec wire shape, tool entry,
  policy or authorization path moved. The OBD-II adapter seam (a `VehicleDataOrigin.OBD_ADAPTER`
  member, Bluetooth permissions) is deliberately NOT built — that one is an ACR.
- **D1 — Five destinations (amends ADR-075 D1, additively).** Copilot · Live · Diagnostics · Trips ·
  System. Live/Diagnostics/Trips split the former "Vehicle" (the full-height dashboard). The ADR-075
  D2 lock is unchanged and covers every member: the rail is offered only while PARKED and nothing
  actionable stands, otherwise Copilot is shown. Each vehicle surface carries the badge and, on a
  SIMULATED build, the simulated-data chip. The Copilot surface, including its inline dashboard, is
  untouched (its floors are device-measured).
- **D2 — One status vocabulary.** `DataStatus` (closed): LIVE, SIMULATED, CURRENT (undeclared
  origin — never "from the car"), STALE, WAITING (discovered, no reading yet), UNAVAILABLE,
  UNSUPPORTED (labelled "Not available to this app": AAOS discovery omits both a signal the car lacks
  and one the app may not read, so the label claims neither — guardian F3). Every chip carries its
  word; no status colour equals a verdict colour. Freshness is re-judged every 10 s, so a stopped feed
  cannot keep a "Live" chip (guardian F2).
- **D3 — Gauges.** `MetricDescriptor` has no range, so a closed display-scale table keyed on metric
  id AND source unit decides which metrics get a dial or bar; anything else is a tile. Scales are
  drawing ranges, not operating bands; no warning band is drawn; an out-of-scale value is printed and
  flagged. No animation. Live shows its full view only while PARKED (`liveShowsFullView`), otherwise
  at most three glance tiles and no charts.
- **D4 — Tokens.** `:ui-analytics` `AuroTokens` is the single palette/spacing/shape source; the
  shell's `ShellColors` reads it and `colors.xml` is pinned equal (`CockpitTokensTest`). ADR-049's
  meanings (verified / caveat / error) are unchanged.
- **D5 — Diagnostics (read-only).** `:domain-analytics` `TroubleCode` (SAE J2012 shape, rejects
  malformed codes), `DiagnosticsReading.Codes | NotAvailable(reason)`, `DiagnosticsSource`.
  `:vehicle-integration-analytics`: `PlatformDiagnosticsSource` always states NO_APP_LEVEL_API (never
  an empty list); `ScriptedDiagnosticsSource` reports three fixed MANUFACTURER-SPECIFIC demo codes as
  SIMULATED. The graph picks the source from the declared origin (none when undeclared). No code
  meaning is shown (J-4 stands). **Deviations from the plan:** the read model is
  `Codes/NotAvailable` (not `DiagnosticsSnapshot/DiagnosticsUnavailable`); the demo source is separate
  from `ScriptedDriveVehicleAdapter`, which keeps `:vehicle-integration` free of a
  `:domain-analytics` edge; no low-fuel / high-coolant scenarios were added.
- **D6 — Knowledge.** New concept `vehicle/data-status`; `diagnostics/dtc-structure` v2 (demo codes).
  Knowledge eval set v4: 26/35 = 0.743 (floor 0.74), 5/5 abstain, 2/2 live probes; the 30 v2 rows did
  not regress.
- **D7 — Maestro readiness.** `testTagsAsResourceId = true` at the cockpit root (also in release
  builds — harmless, tags carry no data); rail items tagged `nav-*`; seven flows under
  `aaos-shell/maestro/` — **written, not run** (no device attached).
- **Also fixed:** the trip card's literal " km" and " km/h" units (missed by I-17).
- **Owed (device window):** `LayoutRegressionDeviceTest` with the five-item rail (the rail-height
  test is arithmetic, not a measurement), `CockpitDeviceTest` for the new destinations, a real Maestro
  run of every flow, and AAOS DEPENDENT: re-confirm that app-level `CarDiagnosticManager` access is
  unavailable on the image.
- **DATA REQUIRED:** the new Urdu strings are on the native-review addendum, outside ADR-069.
- **Not done:** the LFM2.5-350M evaluation — the model file is not on this machine; it is run through
  the dev MCP when the user supplies it, with the plan's decision rule (replaces Gemma only at Gemma's
  bar: all tools correct, 0 unsafe, all refusals met).
