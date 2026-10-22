# ADR-084: The telemetry rung landed — the EV energy set as context-only bindings, `DrivingContext.gear`'s first real source, the ONE shared bitmask decoder, and named unit conversions (ACR-070 ACR-E executed)

> **Amended by [ADR-097](ADR-097-gear-codes-platform-values.md) (2026-10-22):** the platform jar's
> VehicleGear is N 1, R 2, **P 4**, D 8, so the seed value 4 below is PARK; this ADR's "REVERSE (PARK is
> 8)" correction was itself built on the shifted UI table, now fixed.

> **Amended by ADR-095 (2026-10-22):** CAR_POWERTRAIN (gear) is a NORMAL permission in AOSP — the gear source is readable by a normal install.

> **Amended by [ADR-094](ADR-094-host-closures-platform-property-ids.md) (2026-10-22):**
> - Item 5's rule "image-MEASURED constants stay authoritative (ids move between levels)" is
>   WITHDRAWN: VHAL ids do not move, and the "measured" ids were dumpsys rows matched to wrong names.
>   ENGINE_RPM, FUEL_LEVEL, GEAR_SELECTION, IGNITION_STATE and FUEL_LEVEL_LOW are now the platform's values.
> - Item 2: `DrivingContext.gear`'s source read IMPACT_DETECTED (0x11400330) until ADR-094; it now reads
>   GEAR_SELECTION (0x11400400), which is CAR_POWERTRAIN (signature|privileged), so a debug-signed install
>   states the gear as unknown. Its only consumer is the SLM prompt context; nothing gates on it.
> - D4's clamp of an EV battery percentage is replaced by refusal (one rule with the analytics provider).

**Date:** 2026-10-14 · **Status:** Accepted (implementation record — ACR-E was accepted in
[ADR-070](ADR-070-port-acrs-accepted.md); this rung executes it)

## The settled field list (ACR-E: "settled at the telemetry rung's ADR")

Four EV properties as vendor context bindings (`AaosCapabilityCatalog.vendorContextBindings`,
all `contextOnly = true`, category `ENERGY`, every id transcribed from AOSP car-lib
android-10.0.0_r40 with the tier from Car.java KDoc / the car-lib manifest — verified, never
guessed):

| Field (capability id) | AOSP value | Raw unit | Tier (verified source) |
|---|---|---|---|
| `EV_BATTERY_LEVEL` | 291504905 | Wh | DANGEROUS (PERMISSION_ENERGY, Car.java doc) |
| `EV_CHARGE_PORT_CONNECTED` | 287310603 | bool | NORMAL (PERMISSION_ENERGY_PORTS, Car.java doc) |
| `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE` | 291504908 | mW | DANGEROUS (PERMISSION_ENERGY, Car.java doc) |
| `INFO_EV_BATTERY_CAPACITY` | 291504390 | Wh | NORMAL (CAR_INFO, manifest-verified master + android-10) |

Plus `ENV_OUTSIDE_TEMPERATURE` (291505923, Wh — see the correction) and the telemetry
catalog (`RANGE_REMAINING`, `FUEL_LEVEL_LOW`, gear, ignition, oil) unchanged from ADR-082.

## What landed

1. **The EV read path** — bindings through `getCapabilities()` and the same
   `requireBinding -> requireExposed -> read` gate; the fake VHAL plays a charging scenario
   (109.5 kWh on a 150 kWh pack, port connected, +6 kW = 6,000,000 mW) so the JVM suite proves reads
   end-to-end; a vehicle WITHOUT the EV group discovers all four as `supported = false` and
   reads fail closed — the API-35 image's real posture, "no live source ships absent, not
   defaulted", machine-proved.
2. **`DrivingContext.gear`'s first real source** (discharges ADR-054 D2's recorded null):
   `AuroCopilotGraph.adapterDrivingContext()` gains the GEAR read as the SECOND independent
   read, same per-read fail rules (binds only when discovery reports GEAR_SELECTION present
   and readable; a refused read erases only the gear; no capability = no read). The RAW VHAL
   enum code rides verbatim — labelling is the presentation layer's job via the
   unknown-rejecting `GearLabels` decode table, an unrecognised code never coerces into a
   neighbouring gear. The context is produced when any read says something
   (real speed / real gear / mode ≠ UNKNOWN).
3. **THE ONE shared bitmask decoder** (`AaosAreaDecoders`, `:vehicle-integration`): the
   three-source reconciliation (AndroidAutomotive's table with its 512 gap FIXED, aaos-monitor's
   single-zone shape, CarToolForge's decoder+validator pairing so they can never drift).
   Complete VehicleAreaSeat table (9 bits), a combined mask decodes to joined labels in
   ascending bit order, ZERO decodes to an honest empty list, and an unknown bit is a typed
   rejection naming the bit — never a neighbouring seat, never blank (spec §0).
4. **Named EV unit conversions** (`EvUnits`, `:ui-analytics`): the Wh→kWh and mW→kW steps
   are named functions with one test per conversion, source unit in the test name
   (ACR-E's rule); `batteryPercent` divides by the
   RUNTIME capacity — 0/negative/NaN capacity is a typed rejection (the AndroidAutomotive
   `MAX_WH` defect corrected: capacity is a runtime read, never a compile-time divisor), and
   the mW→kW step is sign-preserving (a negative rate is DISCHARGING, never abs()'d into
   charging speed). Clamp semantics named: above-nominal clamps to 100, negative to 0.
5. **A caught-and-corrected transcription error** (the rung's own verification sweep): the
   Rung-1 `ENV_OUTSIDE_TEMPERATURE = 291504901` value came from an API-reference snippet —
   WRONG; the primary sources (android-10.0.0_r40 AND master googlesource) pin
   **291505923 (0x11600703)**, while 291504901 is android-10's ENGINE_RPM value. The stub
   correction is recorded in-code with the Wh lesson: image-MEASURED constants stay
   authoritative for image-exposed properties (ids move between levels); only never-measured
   ids bind to the AOSP value. Tier for the outside-temperature permission re-verified:
   NORMAL (CAR_EXTERIOR_ENVIRONMENT, manifest-verified master + android-10 + CTS).

## Validation

- `./gradlew test --rerun-tasks` **BUILD SUCCESSFUL** (the full repo JVM gate). +17 new
  falsification tests: 5 `AaosAreaDecodersTest` + 4 `EvTelemetryDiscoveryTest` in
  `:vehicle-integration`, 5 `EvUnitsTest` in `:ui-analytics`, 3 new gear-wiring tests in
  `:app`'s `DrivingContextWiringTest`. Two tester-pass findings found and fixed before the
  gate: an operator-precedence bug in the decoder's rejection message (the format call bound
  to the wrong string) and a test-double parameter ordering that broke the pre-rung
  trailing-lambda call sites.
- Guardian checks hold: no `:domain` change this rung (the additive wire field
  `DrivingContext.gear` predates the rung); android.car imports stay confined
  (`:stub`s build-time-only); all four EV entries machine-checked OUT of the
  tool-addressable view (the ninth-tool guard has a test); closed enums reject unknowns;
  every accepted field names its source binding while unit metadata carries the RAW unit.

## What is NOT claimed (device owed — Firebase Test Lab batch)

- No EV property has been measured on any image here; the EV-image re-verify (does the
  Polestar/EV emulator group publish these ids? do the tiers match?) is Firebase-batch work.
- `PARKING_BRAKE_ON` remains unbound (tier unverified) — expansion candidate on record.
- Signal-relevance tables (the substitution pattern's state→included-fields rule) are NOT
  claimed — they ride the context-assembly rung when a consumer exists.
- The `Sprint3TestSupport` fake-VHAL seed comment labelled GEAR 4 as PARK; the value is
  VehicleGear.REVERSE (PARK is 8) — comment corrected, no behavior change. *(Wrong: 4 is PARK — see
  the ADR-097 amendment above.)*
