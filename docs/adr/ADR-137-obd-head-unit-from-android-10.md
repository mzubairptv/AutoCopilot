# ADR-137 — ACR-H5: the OBD-II head-unit build runs from Android 10

**Date:** 2026-11-08
**Status:** Accepted. ACR-H5 was **approved explicitly by the owner on 2026-11-08**, in answer to a question that described this
scope. It rests on no standing approval.
**Amends:** ADR-100, which set the head-unit build (`-Paaos.vehicleSource=OBD_ADAPTER`) at minSdk 31.
**Related:** ADR-135, the INFO_ONLY build, already at minSdk 29.

## Why

The owner asked for the app to run from Android 10 onward. INFO_ONLY already does, but it has no car data. The OBD-II build, which
reads the car through a paired ELM327 adapter, started at Android 12 for one reason: `BLUETOOTH_CONNECT` exists only from API 31.
On Android 10 and 11, the same paired-device connection is covered by the legacy `BLUETOOTH` permission.

## The ACR

| | |
|---|---|
| **Change** | OBD_ADAPTER minSdk goes from 31 to 29. The OBD_ADAPTER build alone merges `src/obdLegacyBluetooth/AndroidManifest.xml`, which declares `android.permission.BLUETOOTH` with `maxSdkVersion="30"`. `BLUETOOTH_CONNECT` is unchanged for Android 12 and later. |
| **Reason** | Android 10 and 11 head units are common among aftermarket units, and the owner wants them supported with car data. |
| **Problem solved** | The OBD build installs and connects on API 29 and 30. |
| **Impact** | `bluetoothPermissionFor(sdk)` picks the permission by level, and every check and the request use it. Below 31 the permission is granted at install, so `bluetoothBlocked()` is false and nothing is asked at run time. Voice input below Android 13 is unavailable on this build too (as on INFO_ONLY), because the platform recognizer takes the app's audio only from 33. |
| **Not changed** | No `BLUETOOTH_ADMIN`, no scan permission, no INTERNET. ACR-O1's command policy and the read-only OBD posture are untouched. No other build declares the legacy permission. |
| **Migration** | None. Builds on Android 12 and later declare and ask exactly what they did. |
| **Risk** | A normal permission cannot be revoked by the driver, so on Android 10 and 11 the card's "Allow Bluetooth" state never appears. Bluetooth stacks on cheap head units vary, and nothing here has touched a real adapter. |
| **Validation** | `LegacyBluetoothPermissionTest`, `ShellTransportConfigTest` (minSdk table), `InfoOnlyShellTest` (voice rule), `DeviceTestNameDexGuardTest`, and the gates below. |

## Device tests at minSdk 29

DEX before format 040 refuses a space in a name, and the shared device tests used spaced backtick names (ADR-135). Every name in the
24 shared files now has underscores in place of spaces. Every name was plain ASCII, and CI refers to tests by class only, so nothing
that names them changed. `DeviceTestNameDexGuardTest` now holds every device-test folder to DEX 035. INFO_ONLY keeps its own folder.

## Gates (2026-11-08, on the owner's PC)

| Gate | Result |
|---|---|
| OBD_ADAPTER `assembleDebug` | built; aapt2: `minSdkVersion:'29'`, `BLUETOOTH maxSdkVersion='30'`, `BLUETOOTH_CONNECT`, no INTERNET |
| OBD_ADAPTER `assembleDebugAndroidTest` | built |
| OBD_ADAPTER `lintDebug` | 0 errors, no `NewApi`, no `MissingPermission` |
| `:aaos-shell:testDebugUnitTest`, OBD_ADAPTER / INFO_ONLY / PLATFORM | 181/0 each |
| INFO_ONLY APK | minSdk 29; no legacy `BLUETOOTH` |
| Default `assembleDebugAndroidTest` | built |
| `./gradlew test --continue` (default) | 2473 tests, 0 failed, 3 opt-in skips |
| OBD build on an API 29 or 30 emulator, or a real adapter | **not run** |

## Fixed after the guardian audit (2026-11-08)

- **M1:** the adapter's capabilities now report the protection level of the permission that opens the link: DANGEROUS on Android
  12+, NORMAL below it (`bluetoothProtectionFor`). A missing legacy grant reads "not declared", never "grant it in Settings".
- **M2:** CI's platform-API check tests the head-unit APK and its device-test APK at minSdk 29, not 31.
- **M3:** the voice rule's KDoc now says what the code does. On the OBD build it also covers Android 12, where the driver used to be
  asked for the microphone and then told voice was unavailable; now nothing is asked. That narrows behaviour and fails closed.
- Stale comments and the connect error message now name the permission by Android level. ADR-100 carries an "Amended by" line.
- **Recorded, not fixed:** no `cancelDiscovery()` before connecting, because it needs a scan or admin permission that was not
  approved. If another app is discovering, the connect may be slow or fail within its 10 s deadline (HARDWARE DEPENDENT). No CI
  step yet runs aapt2 on the OBD APK to pin its permissions.

After the fixes: OBD_ADAPTER shell tests 181/0, lint 0 errors; default shell tests 181/0; `verify-setup.sh` PASS.

## Owed

- The OBD build on an Android 10 emulator. CI's head-unit job runs it on Android 13.
- A real ELM327 adapter on an Android 10 or 11 unit.
- Voice on Android 10–12: the owner chose an offline whisper.cpp engine in the app. That is its own rung, with its own ACR.
