# ADR-082: Fuel-efficiency formula fix, the vehicle's own range and oil level, per-signal code tables

- **Status:** Accepted (2026-10-12; the user's direction to continue with more features). ADR-recordable,
  not an ACR: no module edge, dependency, manifest permission, wire-spec field, tool or authorization path
  changed. Both new bindings are read-only telemetry (ADR-070 ACR-E), and their permissions (`CAR_ENERGY`,
  `CAR_ENGINE_DETAILED`) were already declared. The guardian audit returned CLEAR TO PROCEED.
- **D1 — Rolling efficiency formula fix.** `DeterministicAnalyticsEngine.rollingEfficiency` averaged the
  fuel rate (or battery power) over every window sample but speed over moving samples only. So it divided
  idle-diluted litres by a moving-only distance and understated consumption whenever the car idled
  (half the real figure for a half-idle window). Both are now averaged over the same samples. A window
  whose mean speed is at or below idle states nothing. The trip-level kdoc now names the duration term the
  code always applied. Mutation-checked: restoring the old filter fails the new engine test.
- **D2 — The vehicle's own range.** `RANGE_REMAINING` (AOSP 0x11600308, FLOAT metres, `CAR_ENERGY`
  dangerous) is bound read-only in `AaosCapabilityCatalog`, mapped by `AdapterVehicleDataProvider`, shown
  in km (`displayNumber` "m"), and stated by the narrator in the reader's distance unit. The app never
  estimates range. The carStubs note corrects an earlier wrong id recorded for it, so its absence on the
  stock image was never measured for the right property. AOSP may declare it READ_WRITE, and the binding
  deliberately narrows it to read-only (audit DC-4; confirm on the image).
- **D3 — The vehicle's own oil level.** `ENGINE_OIL_LEVEL` (AOSP 0x11400303, INT `VehicleOilLevel`,
  `CAR_ENGINE_DETAILED` signature|privileged) is bound read-only and is **expected to be denied on a
  debug-signed install**. The UI then lists it as not available to this app. CRITICALLY_LOW and LOW are a
  vehicle-raised warning ("Low engine oil"); NORMAL and HIGH are not raised; ERROR, an unknown code or a
  non-integer is "no current value", never clear. This is the vehicle's own classification, not an app
  threshold, so ADR-078 D2 holds.
- **D4 — `ENGINE_FUEL_RATE` (L/h).** A metric id and a provider binding, with **no AAOS property**: on a
  PLATFORM build it is absent and no L/100km is computed. Only the simulator publishes it.
- **D5 — Simulator.** `ScriptedDriveVehicleAdapter` publishes range (remaining fuel ÷ 0.14 %/km), fuel rate
  (speed × 0.07 L/km on a stated 50 L simulated tank, 0 while parked) and oil level. The new
  `DriveScenario.LOW_OIL` is accepted by `-Paaos.simScenario`. A simulated trip now fills its fuel
  consumption; it is 7.0 L/100km by construction, shown under the SIMULATED chip.
- **D6 — Per-signal code tables (bug fix).** Every code-valued tile was decoded with the gear table, so
  ignition ON (code 4) read "R". The closed `CodeTable` is now per metric (gear, ignition, oil). Gear and
  ignition got display names; the host render had shown the raw ids `GEAR_SELECTION` / `IGNITION_STATE`.
  A reflection test requires a display name for every vehicle signal id.
- **Fixed after the guardian audit:**
  - **DC-1:** the spoken roll-up said "engine oil level 1 code". Code signals are now said as words from
    closed per-register tables (EN, Roman-Urdu, Urdu script), and an unknown code is "unrecognised".
  - **DC-2:** narrator tests now assert range in km and the oil level as a word.
  - **DC-3:** a non-integer or NaN code is no longer truncated into a neighbouring name, on the tile or in
    `GearLabels`.
  - Three doc nits: the stale kdoc, a misplaced catalog comment, and the helper's opt-down list.
- **Recorded, not fixed:**
  - **DC-5:** ON_CHANGE warnings such as oil level and low fuel go STALE after 5 minutes, and the line
    drops to "no current value". This fails closed but can hide a persistent warning. It predates this
    rung (ADR-078) and is a device-pass item.
  - **DC-6:** no test asserts the denied outcome for oil specifically; that relies on the generic
    grantability tests.
  - **DC-7:** pre-existing. `ENGINE_RPM` is bound DANGEROUS, while the manifest comment says it needs
    `CAR_ENGINE_DETAILED`; this needs a separate rung.
  - The narrator's trend path never reaches range (`trendMetricFor` returns only RPM or speed).
- **Privacy:** no new store; nothing persisted beyond the existing trip history.
- **Owed to a device window:**
  - measure on the image whether `RANGE_REMAINING` / `ENGINE_OIL_LEVEL` are exposed;
  - confirm oil is denied on a debug-signed install;
  - check the access mode of `RANGE_REMAINING`;
  - check warning staleness on ON_CHANGE properties.
- **Strings:** EN and UR for 17 UI labels, plus the narrator's Roman-Urdu and Urdu code words. All are
  appended to `docs/urdu-native-review-2026-10-01.md` and **none is native-reviewed** (transliterations
  such as "آن", "لاک" and "ایکسیسری" especially).
- **Gates:**
  - `./gradlew test --rerun-tasks --continue`: 1609/0/0 (1596 + 13);
  - `:app:run`: 16/16;
  - assembleDebug and assembleDebugAndroidTest: built, not run;
  - `:ui-analytics:lintDebug`: 0 errors, 4 pre-existing PluralsCandidate warnings;
  - verify-setup: PASS; `git diff --check`: clean.
- **Renders:** `docs/evaluation/host-renders/2026-10-12-fuel-range-oil/` (host renders, not an AAOS
  display).
