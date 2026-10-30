# ACR-H2 — Build flavours "aaos" and "headunit" replace the `-P aaos.vehicleSource` switch

**Status:** DRAFT, waiting for the owner's decision. Not implemented.
**Owner decisions applied:**
- flavours `aaos` and `headunit` replace the `-P vehicleSource` switch;
- the head unit gets minSdk 29 with legacy Bluetooth permissions;
- automotive metadata (`distractionOptimized`, `uses-feature automotive`) goes on the aaos flavour
  only.

## Change

1. **One flavour dimension, `target`, in `aaos-shell/build.gradle.kts`.** It replaces
   `transportProperty("aaos.vehicleSource", …)` and the `minSdk = if (OBD_ADAPTER) 31 else 35` branch.

   | Flavour | Vehicle binding | minSdk / targetSdk | Notes |
   |---|---|---|---|
   | `aaos` | PLATFORM (`AaosVehicleAdapter`) | 35 / 35 | Automotive API-35 image |
   | `headunit` | OBD_ADAPTER (`ObdLiveVehicleAdapter`) | **29** / 35 | Android 10+ head units |

   - SIMULATED stays a **debug-only** option inside each flavour (`-Paaos.simulated=true`), as today.
   - The `BuildConfig` field `VEHICLE_SOURCE` is set per flavour, so the composition root's choice
     is compile-time, as now.
2. **Automotive metadata, aaos flavour only** (`src/aaos/AndroidManifest.xml`):
   - `<uses-feature android:name="android.hardware.type.automotive" android:required="true"/>`;
   - `<meta-data android:name="distractionOptimized" android:value="true"/>` on the activity;
   - the car-permission declarations used today.
   - The headunit manifest has none of these, so the app installs on ordinary Android head units.
3. **Bluetooth on minSdk 29 (headunit flavour):**
   - API 29–30: `BLUETOOTH` + `BLUETOOTH_ADMIN`, both with `maxSdkVersion="30"`, and no location
     (the app connects to an already-paired adapter and never discovers, so `ACCESS_FINE_LOCATION`
     is not needed);
   - API 31+: `BLUETOOTH_CONNECT` (runtime), as now.
   - `ObdBluetooth` branches on `SDK_INT` for the permission check only. The RFCOMM code is the same.
4. **What does not work below Android 13 (API 33) on the headunit flavour:**
   - **Voice input.** The platform recognizer needs `EXTRA_AUDIO_SOURCE` (ADR-100). It is stated
     unavailable, as on 31–32 today.
   - **Other API-30+ calls** must be audited and gated. The known one is `Files.readString`, already
     removed (41c3ee7).
5. **CI.**
   - The matrix builds `assembleAaosDebug` and `assembleHeadunitDebug`.
   - The `headunit-obd-android13-1024x600` job becomes the headunit flavour.
   - A new API-29 job, `headunit-android10`, runs `MockRungDeviceTest` and `BluetoothPermissionDeviceTest`.

## Frozen boundaries touched

- **The packaging decisions of ADR-091 / ADR-099 / ADR-100:** how a build picks its vehicle source,
  and the head-unit minimum SDK (31 → 29).
- **Permissions** (`CarPermissionManifestTest`, `BluetoothPermissionDeviceTest`): legacy Bluetooth
  permissions on one flavour.
- **The AAOS packaging posture** (driving-state port: `distractionOptimized`, the privileged-app
  notes). It is added on one flavour only.
- **The composition root's** `require(dataOrigin …)` invariants (ADR-099): the same rules, now fed
  by the flavour.

## Tests it adds or changes

- `FlavourManifestTest` (merged-manifest checks per flavour):
  - aaos has `uses-feature automotive required=true` and `distractionOptimized`;
  - headunit has neither, and has `BLUETOOTH`/`BLUETOOTH_ADMIN` with `maxSdkVersion=30` plus
    `BLUETOOTH_CONNECT`;
  - neither has `INTERNET` (ACR-D5's debug exception aside).
- `CarPermissionManifestTest`: split per flavour.
- `BluetoothPermissionDeviceTest`: an API-29 case (install-time grant, no runtime prompt).
- `ApiLevelGuardTest`: the lint `NewApi` check at minSdk 29 for the headunit flavour, with no
  suppressions added in this rung.
- `ObdWiringTest` / `HeadUnitClimateRefusalTest`: unchanged, but run against the headunit flavour's
  configuration.
- Changed: every CI step and doc that passes `-Paaos.vehicleSource`. The implementing ADR lists them.

## Risks

- **API 29–32 behaviour differences** (Bluetooth permission model, foreground-service rules,
  `PendingIntent` mutability). The API-29 CI job is the guard; no real Android 10 head unit has been
  tested.
- **Two flavours double the build and test matrix time** (≈ 3.5 runner-hours for a full run today).
  The smoke suite runs one flavour per push, and full runs both.
- **Lint at minSdk 29 may surface many `NewApi` findings** in code written for 31/35. Each one is a
  real fix or a gated call, never a blanket suppression.
- **Store and installation.** A headunit APK without `uses-feature automotive` must not be installed
  on AAOS by mistake. The package names differ by flavour (`applicationIdSuffix ".headunit"`).
