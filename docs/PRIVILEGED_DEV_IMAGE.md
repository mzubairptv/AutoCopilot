# Running climate writes on a privileged development image

**What this is.** How to give AuroCopilot `CONTROL_CAR_CLIMATE` legitimately, on an AAOS image you build
and own, so the real write path can be tested. It is not a deployment path. A commercial vehicle's OEM
decides this, and nothing here works on one.

**State (2026-11-04).** Nothing below has been run. Since
[ADR-132](adr/ADR-132-acr-g1-privileged-grant-from-the-platform.md) the app's policy gate follows what Android
actually granted, so a provisioned install should pass it. That is written, not observed.

## Why a normal install cannot do this

| Fact | Source |
|---|---|
| `CONTROL_CAR_CLIMATE`, `CAR_CONTROL_AUDIO_VOLUME` and `CAR_CONTROL_AUDIO_SETTINGS` are `signature\|privileged` | AOSP `packages/services/Car/service/AndroidManifest.xml`, android15-release (read by hand-decoding base64: confirm with the command at the end) |
| Such a permission is granted only to an APK signed with the platform key, or a priv-app the image allowlists | AOSP privileged-permission allowlist docs; repo: feasibility report §2 |
| `getPropertyList()` leaves out what the caller may not access, without an error | `CarPropertyManager` reference |

The APK already declares the permission (`aaos-shell/src/main/AndroidManifest.xml`). Declaring it grants
nothing on its own, and no code here tries to get around that.

## Step 0: an image you can provision

You need an image whose system partition or platform key is yours. AOSP documents this build for an AAOS
virtual device (`source.android.com/docs/automotive/start/avd/android_virtual_device`):

```bash
. build/envsetup.sh && lunch sdk_car_x86_64-userdebug && m -j32
emulator &
```

- That page's example branch is `android12L-release`. The shell's `minSdk` is 35, so you need an Android 15
  branch. Newer branches may also change the `lunch` target's form: check what `lunch` lists.
- An AOSP build needs a large machine. Check `source.android.com/docs/setup/start/requirements` first.
- A stock SDK image will probably not work. The repo measured the API-35 image as a `user` build (ADR-062)
  whose CarService denies this app (ADR-038 D3). If `adb root` is refused, use another image.

## Step 1: choose one route

Use a PLATFORM debug build: `./gradlew :aaos-shell:assembleDebug`.
The APK is `aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk`.

The adb, `emulator` and `apksigner` commands below are standard tooling from general knowledge. The pages
read for this guide do not cover root or remounting, so expect to adjust them for your image.

### Route A: platform-signed (no system-partition write)

Sign with **your image's** platform key, which a default AOSP dev build keeps in
`build/make/target/product/security/`. Never commit a key, and never use another party's key.

```bash
adb uninstall com.aurocopilot.aaos
apksigner sign --key platform.pk8 --cert platform.x509.pem --out aurocopilot-platform.apk aaos-shell-debug.apk
adb install aurocopilot-platform.apk
```

### Route B: priv-app with an allowlist

The allowlist is `aaos-shell/provisioning/privapp-permissions-aurocopilot.xml`. A test keeps it equal to the
manifest's privileged permissions.

**Install the allowlist with the APK.** AOSP: "If privileged permissions are not granted, the device won't
boot" on an enforcing image. The allowlist also grants only for apps on its own partition.

```bash
emulator -writable-system &
adb uninstall com.aurocopilot.aaos
adb root && adb remount          # may ask for a reboot; then run both again
adb shell mkdir -p /system/priv-app/AuroCopilot
adb push aaos-shell-debug.apk /system/priv-app/AuroCopilot/AuroCopilot.apk
adb push aaos-shell/provisioning/privapp-permissions-aurocopilot.xml /system/etc/permissions/
adb reboot
```

If the app or the manifest's privileged permissions change, update the XML in the same step.

## Step 2: prove the grant before anything else

```bash
adb shell dumpsys package com.aurocopilot.aaos | grep -E "CONTROL_CAR_CLIMATE|CAR_ENGINE_DETAILED"   # want granted=true
adb logcat -d | grep "not in privapp-permissions"                                                    # want nothing
```

`granted=false` means the image did not grant it. Stop there: no code change is the right fix.

## Step 3: measure the vehicle's properties

The catalog binds climate writes to one area, `SEAT_ROW_1_LEFT` (`0x0001`), a value never measured on a real
image, and the reference VHAL's HVAC areas are unconfirmed here. Read them from the image:

```bash
adb shell cmd car_service help                         # find the exact property subcommands on this build
# then read the config and value of HVAC_POWER_ON, HVAC_FAN_SPEED and HVAC_TEMPERATURE_SET
```

If your image exposes other areas, the app discovers the capability as unsupported and refuses
(`AaosVehicleAdapter.requireWritableArea`). Correcting the catalog is then a recorded change. Row 1 left is
also not the driver's seat in a right-hand-drive car, so one fixed area is a limit of the current catalog.

## Step 4: test the write

1. Read each property with `cmd car_service`, outside the app, and note the value.
2. Type "turn on the AC" with the AC off. Expect "Done", the badge and an activity entry.
3. Read the property again with `cmd car_service`. It must agree with the reply.
4. Repeat the same command. Expect "No change needed", because the AC is already on.
5. Change a value from outside with `cmd car_service` while a command runs, and confirm no false success.
6. Measure how long each property takes to settle. The windows in `VerificationSettleProfiles` are placeholders
   (1 to 3 seconds, OPEN — EXPERIMENT REQUIRED). A window that is too short shows as "I couldn't confirm" on a write
   that did work, and the measurement should replace the value through a recorded change.

## What each environment can prove

| Question | Mock or simulator | Provisioned dev image | Requires OEM access |
|---|---|---|---|
| The chain and its wording are correct | Yes | Yes | |
| The adapter's real `setProperty` / `getProperty` calls work | No | Yes | |
| CarService and VHAL accept the write and return the value | No | Yes, on a reference VHAL's stored values | |
| Which areas a given vehicle exposes | No | That image only | Each vehicle |
| An actuator physically changed | No | No: an emulator has no actuator | Yes |
| A grant on a production vehicle | No | No | Yes: signing or allowlisting by the OEM |
| Vendor properties, and any certification an OEM requires | No | No | Yes |

**Nothing from the first two columns is evidence of real-vehicle readiness.**

## Audio volume

Not supported on AAOS in this app, and not claimed.

- There is no binding, deliberately (`AaosCapabilityCatalog`). AAOS volume is not a VHAL property.
- `setGroupVolume`, `getGroupVolume`, `getGroupMaxVolume` and `getVolumeGroupIdForUsage` are absent from the
  public `CarAudioManager` reference, which lists only `isAudioFeatureEnabled` and the volume-callback
  registration. Whether a build may call them needs checking against the platform's API annotations.
- `CAR_CONTROL_AUDIO_VOLUME` is `signature|privileged`, so it needs the same provisioning as climate.
- Whether `AudioManager.setStreamVolume` changes anything on an AAOS car, and whether its read-back would mean
  anything, is unconfirmed: the docs read for this guide do not say. Test it on a provisioned image before
  relying on it.
- A binding also needs a design decision. The catalog's volume is 0 to 100 with `EXACT_MATCH`, but a volume
  group has its own index range, so 30 may have no exact equivalent.

## Confirm the tiers yourself

The tier facts above came from reading base64 by hand. This confirms them:

```bash
curl -s "https://android.googlesource.com/platform/packages/services/Car/+/refs/heads/android15-release/service/AndroidManifest.xml?format=TEXT" \
  | base64 -d | grep -A2 -E "CONTROL_CAR_CLIMATE|CAR_CONTROL_AUDIO_(VOLUME|SETTINGS)"
```
