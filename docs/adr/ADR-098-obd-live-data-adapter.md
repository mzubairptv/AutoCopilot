# ADR-098 — A read-only OBD-II live-data VehicleAdapter (head-unit rung, part 1)

**Date:** 2026-10-22
**Status:** ACCEPTED. Implemented and tested; guardian **CLEAR TO PROCEED**. Its four fix-before-wiring
items are applied (section "Guardian fixes" below).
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
- **D3 — Reads never wait on Bluetooth, and never serve an old value as current** (as fixed below).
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

## Guardian fixes (2026-10-22, before any wiring)

The guardian found four gaps that would have become blockers at the wiring rung. All four are fixed
and tested:

1. **Failures reported (ADR-019 D1).** A PID that answers NO DATA, or a malformed or short reply,
   puts one VEHICLE_ERROR on `subscriptionErrors` when it starts failing, and again only after it
   has recovered. Before, it was dropped silently.
2. **No stale replay.** The value streams no longer replay, so a late subscriber is never handed an
   old sample that the provider would stamp as current.
3. **Grants computed (spec §4).**
   - `grantableToThisApp` comes from an injected `PermissionState` through `computeGrantability`.
     It is no longer hard-coded `true`.
   - The protection level is injected: DANGEROUS by default (BLUETOOTH_CONNECT on API 31+), NORMAL
     only for a legacy-permission build, which still needs an ACR.
4. **Reads never wait on I/O.** There is a separate I/O lock and state lock, and no I/O runs under
   the state lock. A test blocks a poll mid-send and reads in under 1 s. Before, one lock could hold
   a read for about 80 s.

Also fixed: a command-policy refusal (`IllegalArgumentException`) from the transport is rethrown
loudly, not reported as UNREACHABLE (ADR-091's rule). There are new tests for `executeCommand`'s
`errorRef`.

## Open for the user (the wiring rung cannot proceed without them)

1. **Graph origin.** Should an OBD-backed head-unit graph declare `OBD_ADAPTER`? That amends
   ADR-091 D4 and the KDoc. The alternative is a new origin member. Either way it needs an ACR.
   Declaring such a graph `PLATFORM` would misstate the source.
2. **Driving state.** Under ADR-062 it stays UNKNOWN forever on a head unit. ADR-091 D6 makes OBD
   actions parked-only, so the driver could never even choose the adapter. The options are:
   - an ACR against ADR-062, for example a fresh speed reading of 0 held for N seconds counts as
     PARKED;
   - a setup path outside the drive-locked surfaces.
3. **Legacy `BLUETOOTH`** (with `maxSdkVersion` 30) for Android 10–11. ACR-O1 says "never legacy",
   so this needs an amendment.
4. **minSdk 35 → 29** for the head-unit target, in `:aaos-shell` and `:ui-analytics`. On-device
   voice needs API 31+ (ACR-V1), so voice would be a stated failure on Android 10–11.

Gates after the fixes: ObdLiveVehicleAdapterTest 19/0, `:vehicle-integration` 202/0 and
`:vehicle-integration-analytics` 129/0.
