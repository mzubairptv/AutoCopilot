# ADR-098 — A read-only OBD-II live-data VehicleAdapter (head-unit rung, part 1)

**Date:** 2026-10-22
**Status:** ACCEPTED. Implemented and tested; the guardian audits this commit.
**Decision source:** the user asked to make the app work on "both AAOS + infotainment systems". They
chose **Android head units**: aftermarket and OEM Android 10–13 dash units, with vehicle data from a
paired OBD-II Bluetooth adapter. This record is the adapter. The build target that wires it into the
shell is the next rung.

## Context

A head unit has no `android.car`, so the AAOS adapter cannot run there. ACR-O1 already admits an
OBD-II adapter, read-only and policed by `ObdCommandPolicy`, whose read-only modes include 01
(current data). Until now only mode 03 (stored codes) was used.

## Decisions

- **D1 — `ObdLiveVehicleAdapter` in `:vehicle-integration`** (`…/obd/`), where adapters live.
  - Pure JVM: no `android.car` and no Android import.
  - **No new module edge.** The adapter declares its own `ObdLink` / `ObdLinkOpener`. The shell plugs
    in `:domain-analytics`' `PolicedObdTransport`, so ACR-O1's policy applies.
  - The adapter also keeps its own allowlist (the AT setup list and `01[0-9A-F]{2}`). The policy is
    enforced twice, and a command outside the allowlist throws loudly.
- **D2 — Discovery is the car's answer.**
  - Mode 01 PIDs 00, 20 and 40 return supported-PID masks. Masks from several ECUs are OR-ed.
  - The adapter asks the next range only when the car says it may.
  - Only supported PIDs that are in the decode table become capabilities:
    - 04 load;
    - 05 coolant;
    - 0C RPM;
    - 0D speed (km/h → **m/s**);
    - 11 throttle;
    - 2F fuel %;
    - 46 ambient;
    - 5E fuel rate.

    The SAE J1979 formulas are used. Capability ids are the analytics metric ids, so the existing
    `MetricBindings.DEFAULT` binds them. There is **no second table**.
  - OBD fuel is already a percentage, so it reads as-is, never through the mL-of-capacity path.
- **D3 — Reads never block, and never serve an old value as current.**
  - `getProperty` serves the last polled sample only while it is under 10 s old. An older sample is
    a VEHICLE_ERROR, and `getVehicleState` marks it STALE.
  - `poll()` does the Bluetooth I/O off the main thread.
  - A malformed or short reply, or `NO DATA`, is no reading, never a guessed value.
  - A lost link closes the line and emits VEHICLE_ERROR on `subscriptionErrors`.
- **D4 — Read-only.** `setProperty` and `executeCommand` return REPORTED_FAILURE with
  CAPABILITY_ERROR. No climate or volume capability exists, so those tools are refused by
  discovery.
- **D5 — Driving state stays UNKNOWN.**
  - ADR-062's port contract forbids inferring driving state from speed or gear, and a head unit has
    no platform driving-state service.
  - UNKNOWN is the restrictive member, so on a head unit the shell behaves **as if moving**: the
    rail stays hidden and charts are suppressed.
  - A speed-derived PARKED would need an ACR against ADR-062. That is **for the user to decide**.
- **D6 — Link states are distinct:** NO_ADAPTER_CHOSEN, CONNECTED, PERMISSION_NEEDED (a
  SecurityException), UNREACHABLE and UNREADABLE (setup answered `?`).

## Not in this rung

- The shell build target (`aaos.target` HEADUNIT), minSdk, manifest and legacy Bluetooth
  permissions, and the polling loop's lifecycle.
- Media volume via Android's audio service.
- Device proof against a real ELM327 (owed to the device session).

## Tests

- `ObdLiveVehicleAdapterTest` (13):
  - discovery, decode formulas and units;
  - the allowlist (every sent command);
  - stale refusal;
  - NO DATA / short replies;
  - read-only writes;
  - UNKNOWN driving state;
  - the link states;
  - lost-link error emission;
  - 40-range discovery;
  - two-ECU masks.
- `ObdLiveAnalyticsTest` (2): the provider binds speed (m/s) and fuel (% as-is) through
  `PolicedObdTransport`, and every command the adapter can send passes `ObdCommandPolicy`.

## Gates

- `:vehicle-integration` 196/0 and `:vehicle-integration-analytics` 129/0.
- The full multi-module gate was not run (host memory; the user asked to skip full runs). No other
  module changed.
