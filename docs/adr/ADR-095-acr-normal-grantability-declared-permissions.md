# ADR-095 — ACR accepted: a NORMAL permission is grantable only when held; outside temperature and the charge port declared; the shell's grants finally derived from the platform

> **D3 superseded by ADR-132 (ACR-G1, 2026-11-04):** this is the "separate decision" D3 named. The signature tier now
> derives from `checkPermission` too.

**Date:** 2026-10-22
**Status:** ACCEPTED. The ACR (drafted by the guardian in ADR-094) was accepted by the user on
2026-10-22 ("solve both of these problems"). It is implemented and gated, and the guardian returned
**CLEAR TO PROCEED**. Device proofs are owed.
**Amends:**
- contract spec §4 (NORMAL rule), with notes in Phase 0.2 and the feasibility report;
- ADR-066 D2 (one narrow classifier exception);
- ADR-094 and ADR-084 (CAR_POWERTRAIN tier);
- Phase 0 Refinement and feasibility-report tier rows (notes).

## The ACR (freeze §15)

- **Change.**
  - Spec §4: NORMAL → `true iff runtimePermissionState.granted(capability.id) == true; unknown →
    false` (it was "always true").
  - Declare `android.car.permission.CAR_EXTERIOR_ENVIRONMENT` and `CAR_ENERGY_PORTS` (both NORMAL
    in AOSP's car-service manifest; android13/14/15-release and main agree, fetched 2026-10-22).
- **Reason.** Two NORMAL bindings (outside temperature, EV charge port) reported grantable but
  could never be read: their permissions were not declared.
- **Problem with the frozen architecture.** §4 assumed every NORMAL permission is declared.
- **Impact.**
  - `computeGrantability` and `classifyPermissionDenial` change their NORMAL arm. The signature is
    unchanged: better than the draft's "declared-permissions input", because the shell's
    `granted()` already answers "is it held", which for a NORMAL permission means "is it declared".
  - Two manifest lines; reads only (neither is a CONTROL_* permission, and no write binding uses
    them).
- **Migration.** A NORMAL capability whose permission is not held now fails closed. On SIMULATED,
  FAKE and the mock rungs nothing changes:
  - every simulator and mock capability is held under their permission states;
  - SIMULATED builds now pass `GrantAllPermissions` explicitly, since the simulator is not the car.
- **Risk.** Low; the change moves toward fail-closed.
- **Validation.**
  - JVM: NORMAL is grantable only when held (`VehicleCapabilityTest`, `DenyReasonTest`, the AAOS
    adapter and vendor discovery tests).
  - `CarPermissionManifestTest`: every binding's read permission is declared, and every declared car
    permission has an AOSP tier.
  - Device: owed.

## Decisions beyond the ACR text

- **D1 — a second bug fixed: the shell answered "granted" for every capability.**
  - **What was wrong.** `PlatformShellPermissionState` was asked about capability ids
    ("VEHICLE_SPEED") but looked them up in a table keyed by permission strings, never matched, and
    returned `true`. So on a PLATFORM build every capability, including the DANGEROUS CAR_SPEED and
    CAR_ENERGY ones, was reported granted whatever the real grant. ADR-052 P7's derivation never
    ran.
  - **The fix.**
    - `AaosCapabilityCatalog.Binding` carries a required `readPermission`, from the platform's
      PropertyPermissionMapping.
    - `AaosPermissions` holds the permission constants and the AOSP tier table. A binding whose
      `protectionLevel` contradicts its permission's tier fails at construction.
    - The shell derives `granted()` from `checkPermission(readPermission)`.
    - A capability the catalog does not bind is UNKNOWN; it used to be "granted".
    - `CarPermissionProtection` is deleted.
- **D2 — CAR_POWERTRAIN is NORMAL (ADR-094 corrected).** AOSP's car-service manifest declares it
  normal on every branch checked. ADR-094 had gear and ignition signature|privileged, based on the
  2026-10-03 manifest note from the same session that mis-read the property ids. Gear and ignition
  are readable by a normal install.
- **D3 — the signature tier is unchanged.** `systemSignedOrOemAllowlisted` stays `null` (ADR-052
  D4, ADR-066 F3). A `checkPermission` derivation would be sound, but it would reverse that recorded
  decision, which this ACR did not cover. It is a candidate for a separate decision.
- **D4 — "not held" at NORMAL is reported as `PERMISSION_NOT_DECLARED`** (ADR-066 D2, amended
  narrowly). An install-time permission is held iff declared, so not-held is provably not-declared.
  `PERMISSION_NOT_GRANTED` would tell the driver to grant it in Settings, which is impossible for a
  NORMAL permission. This is the classifier's one adapter-side answer, and `DenyReasonTest` pins it
  to NORMAL only.

## Guardian (2026-10-22): CLEAR TO PROCEED

**Fixed:**
- F1, by keeping ADR-052 D4 (D3 above);
- F2 (D4 above);
- F3: tier notes in the Phase 0 Refinement and feasibility report, ADR-084 and ADR-094;
- F4: stale KDoc and comments in the shell, the adapter and tests; unused fixture grants removed;
- F5: the `aaos-permission-tiers` agent prompt on all four hosts, and `FEATURES.md`;
- F6: the runbook.

**Recorded, not fixed:**
- F7: `readPermission` also gates the HVAC writes, correct today. A future writable binding with a
  different write permission needs a `writePermission` field.
- The shell's permission state reads `AaosCapabilityCatalog.DEFAULT` separately from the adapter's
  catalog instance; they are the same object today.
- The shell has no runtime request path for CAR_SPEED or CAR_ENERGY. This predates this ADR.

## Gates

- **Before the guardian fixes**, the full set ran and passed:
  - `./gradlew test --rerun-tasks --continue`: **1837 / 0 / 0**. That is 1836 − 2 (the deleted
    `CarPermissionProtectionTest`) + 3 (`CarPermissionManifestTest`); other tests were updated in
    place.
  - scripted demo **16/16**;
  - `assembleDebug` and `assembleDebugAndroidTest`: OK;
  - `lintDebug`, all modules: 0 errors;
  - `verify-setup`: PASS; `git diff --check`: clean.
- **After the guardian fixes**, the affected suites passed: `:domain`, `:vehicle-integration`,
  `:tooling`, `:aaos-shell` unit tests and `:app`. `verify-setup` passed too.
- **The full re-run was NOT completed.** Claude Code stopped it because the host ran critically low
  on memory, and the user chose to skip it ("skip this"). The post-fix full suite, demo, APK builds
  and lint are therefore **not re-confirmed** for this commit; the next rung's gate covers them.

## Owed to the device session

- Outside temperature and the charge port read where the image publishes them.
- Gear and ignition read on a debug-signed install.
- CAR_SPEED and CAR_ENERGY show as denied until they are granted (the derivation now actually runs).
