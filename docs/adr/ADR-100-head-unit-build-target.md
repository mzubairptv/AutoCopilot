# ADR-100 — The Android head-unit build: `-Paaos.vehicleSource=OBD_ADAPTER` (Android 12+, OBD-II live data)

**Date:** 2026-10-22
**Amended by:** ADR-137 (ACR-H5, 2026-11-08): this build now runs from Android 10 (minSdk 29), with the legacy BLUETOOTH
permission below Android 12. The Android 12 figures below are this record's original decision.
**Status:** ACCEPTED. Implemented, host-built and linted; guardian **CLEAR TO PROCEED**, and its F1 defect is fixed
(see below). Device
behaviour is owed to the device session.
**Implements:** ACR-H1 (ADR-099), the user's 2026-10-22 decisions, using the adapter from ADR-098.

## Decisions

- **D1 — One build seam, one meaning.**
  - The head-unit build is `-Paaos.vehicleSource=OBD_ADAPTER`, a third member of the existing,
    closed, build-validated seam. It is not a second "target" flag: the property already names the
    vehicle binding, and two flags could disagree.
  - It sets **minSdk 31** (the user's "Android 12+"). The AAOS build stays at 35.
  - `:ui-analytics` drops to minSdk 31, because a library may not require more than its consumer.
  - A RELEASE build keeps `OBD_ADAPTER`, because it is real data. Only SIMULATED is still forced to
    PLATFORM in release.
- **D2 — No `android.car` on a head unit.** The shell binds `ObdLiveVehicleAdapter` and never calls
  `aaosVehicleAdapterFromContext`. The manifest has no `<uses-library android.car>` and no
  automotive feature. The built APK shows minSdk 31, `BLUETOOTH_CONNECT` as its only Bluetooth
  permission (ACR-O1: never legacy), and no required automotive feature.
- **D3 — The link.** `ObdLinkOpener` → `PolicedObdLink(BluetoothObdTransport.open(...))`:
  - the driver's chosen paired adapter;
  - RFCOMM with a 10 s reply deadline, so a hung read becomes an exception, which reads as UNKNOWN;
  - ACR-O1's policy applies three times: in the raw transport, in `PolicedObdTransport`, and in the
    adapter's own allowlist.
  - The graph gets no `obdAdapters` factory. Stored codes travel the live link (ADR-099 D3).
- **D4 — Permission state.** `HeadUnitPermissionState`:
  - `granted` is the live `BLUETOOTH_CONNECT` check for exactly the OBD capability ids, and null
    (unknown, never granted) for everything else;
  - there is no signature path;
  - the protection level is DANGEROUS, and grantability comes from `computeGrantability`.
- **D5 — The live loop** (`runObdLive`), on Dispatchers.IO for the bound graph's life:
  - It waits while no adapter is chosen or the permission is missing.
  - It connects, then polls every 1 s.
  - It retries every 5 s.
  - It rediscovers a link that found no PIDs (ignition off at connect).
  - Cancelling it closes the link, which reads as UNKNOWN.
  - It is retained across recreation and replaced on rebind, like the simulator loop. Every bind
    builds a new adapter, so a closed adapter is never reused, and a closed adapter refuses to
    reconnect anyway.
  - Choosing or forgetting an adapter drops the link so the loop follows the choice. On a head
    unit, a new choice does not read codes until the link is up, so it never states "unreachable"
    for a working adapter.
- **D6 — Driving lock.** The shell already collects `adapter.drivingStateUpdates`, so ACR-H1's
  speed-derived state (with ADR-099's watchdog) drives the lock unchanged. The OBD card's
  parked-only rule follows it.
- **D7 — Voice on Android 12.**
  - Handing the recognizer our captured audio (`EXTRA_AUDIO_SOURCE`) needs Android 13. On API 31–32
    the recognizer would open the microphone itself, outside push-to-talk.
  - So voice is stated unavailable there: "on-device voice input needs Android 13 or later". Typed
    turns work.
- **D8 — Lint at minSdk 31.**
  - `java.nio.file.Path.of` (API 34) is replaced with `Paths.get` (API 26).
  - The API-33 speech extras are documented as gated by D7.
  - The `ObsoleteSdkInt` warning on the AAOS build is suppressed with its reason: one source, two
    minSdks.
- **Adapter hardening from the guardian's re-audit:**
  - after `close()`, `connect()` and `poll()` do nothing;
  - a negative age (the wall clock jumped backwards) counts as stale, never fresh.

## How to build

```text
./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER   # head unit (Android 12+)
./gradlew :aaos-shell:assembleDebug                                     # AAOS (unchanged)
```

## Gates (host)

- **Head-unit variant:** `assembleDebug` OK. APK minSdk 31, targetSdk 35, ARM and x86 native code,
  `VEHICLE_SOURCE = OBD_ADAPTER`. `:aaos-shell:lintDebug` 0 errors (only the intentional
  OldTargetApi warning). `:ui-analytics:lintDebug` 0 issues.
- **AAOS variant:** `assembleDebug` and `assembleDebugAndroidTest` OK, minSdk 35, PLATFORM. Lint on
  both modules: 0 errors (OldTargetApi only).
- **Tests:**
  - `:vehicle-integration` 212/0, `:app` 238/0, `:aaos-shell` JVM 118/0;
  - `ObdHeadUnitTest` (6): the permission answer, loop decisions, policed link, DANGEROUS level, and
    cancel → link closed and UNKNOWN.
- The full multi-module gate was not run (host memory; the user asked to skip full runs).

## Owed to the device session

These need a real Android 12/13 head unit, or a phone, with an ELM327:
- install and launch with no `android.car`;
- permission grant, then pair, then choose;
- live tiles fill in;
- the 5 s parked hold unlocks the rail, and moving locks it;
- pulling the adapter's power reads UNKNOWN within 5 s (a 4 s gap plus one 1 s watchdog tick);
- stored codes read over the shared link;
- voice stated unavailable on Android 12;
- the 4 s gap and 1 s tick measured against a real adapter.

## Guardian follow-up (2026-10-22)

- **F1, fixed: a possible UI freeze on rebind.**
  - `bindGraph` closed the old graph on the main thread. On a head unit that waits on the OBD loop's
    in-flight Bluetooth connect (up to its 10 s deadline), which can freeze the UI (an ANR).
  - The old graph now closes inside the new bind job, on IO, *before* the new construction. That
    keeps I-07's order (release the old connection first).
  - The job starts `ATOMIC` and the close runs `NonCancellable`, so a superseding rebind can never
    skip the close.
  - The injected-graph test seam still closes at once.
- **F2, intended:** a command-policy refusal escaping the live loop crashes the process loudly
  (ADR-091's rule) after the `finally` has closed the link and set UNKNOWN.
- **Tests added:**
  - the watchdog drives the stream to UNKNOWN after a backwards clock jump;
  - a revoked permission makes the loop close a connected link.

  Not added: the close/connect race with a latch, and a build-script text pin. Both are recorded
  for a later pass.
- **Docs:** the lock re-engages within **5 s** (a 4 s gap plus one 1 s tick), which is the
  runbook's pass bound. The stale ADR-098 FEATURES row is corrected.

Gates: `:vehicle-integration` 213/0, `:aaos-shell` 119/0. Lint is 0 errors on both variants
(OldTargetApi only), and `assembleDebugAndroidTest` passes.
