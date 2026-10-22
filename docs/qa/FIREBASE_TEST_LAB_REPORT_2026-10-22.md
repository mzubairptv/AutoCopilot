# Firebase Test Lab QA report — 2026-10-22

**Overall: BLOCKED.** No cloud test was run. The Google Cloud CLI (`gcloud`) is not installed on this
host, so authentication, project selection, the device catalog and every Test Lab run were
impossible. No AAOS test and no standard-Android test has passed or failed. Both are **not run**.

## 1. Repository state (step 1)

- **Branch:** `sprint27-device-proof-closure`
- **HEAD:** `aee3671`
- **Working tree:** clean before and after this QA pass. The only files added are build outputs,
  which are git-ignored, and this report.
- Nothing was reset, cleaned, switched, committed or pushed. No local emulator was started.

## 2. Build results (step 2)

| Artifact | Command | Result | minSdk / targetSdk | Path |
|---|---|---|---|---|
| AAOS app (debug) | `./gradlew :aaos-shell:assembleDebug` | **BUILT** | 35 / 35 | `aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk` (33 MB) |
| Instrumentation APK | `./gradlew :aaos-shell:assembleDebugAndroidTest` | **BUILT** | — | `aaos-shell/build/outputs/apk/androidTest/debug/aaos-shell-debug-androidTest.apk` (2.9 MB) |
| Head-unit app (debug, ADR-100) | `./gradlew :aaos-shell:assembleDebug -Paaos.vehicleSource=OBD_ADAPTER` | **BUILT** | 31 / 35 | copied to `aaos-shell/build/outputs/apk/headunit/aaos-shell-headunit-debug.apk` |

- Test runner: `androidx.test.runner.AndroidJUnitRunner`.
- Launcher: `com.aurocopilot.aaos.AuroCopilotActivity`, with a standard `LAUNCHER` category.
- The app requires no automotive feature.
- **Instrumented tests:** 19 classes, 59 `@Test` methods, under `aaos-shell/src/androidTest/`.
  - **Minimal cloud smoke candidate:** `com.aurocopilot.aaos.MockRungDeviceTest`. It has 4 tests,
    uses the mock vehicle rung, and needs no CarService and no emulator control.
  - **Not cloud-suitable:** `FakeVhalDeviceTest` / `FakeVhalHarness`, `DemoTranscriptDeviceTest` and
    `KeystoreCustodyDeviceTest`. They need emulator-only facilities (adb/root, VHAL injection).

## 3. Cloud tooling (steps 3–5)

- **`gcloud`:** NOT INSTALLED. It was searched for on the Bash and PowerShell PATHs and in the
  standard install folders under `%LOCALAPPDATA%\Google`, `Program Files\Google` and
  `Program Files (x86)\Google`.
- **Authentication, project and Test Lab access:** not checkable without `gcloud`.
- **`gcloud firebase test android models list`:** not runnable. So whether Test Lab offers a genuine
  **Android Automotive OS** device is **UNVERIFIED** here. To my knowledge its catalog lists phones
  and tablets and no AAOS targets, but that is not evidence. The catalog must be checked (§6).
- **Billing:** nothing was enabled, upgraded or created. No charges are possible from this pass.

## 4. Tests run (steps 6–8)

None, so there are no Firebase result links. There were no failures to diagnose and no fixes.

## 5. Issues found

None in the app. The only blocker is the missing cloud tooling.

## 6. What you need to do (manual, one time)

1. **Install the Google Cloud CLI for Windows:** https://cloud.google.com/sdk/docs/install. Then
   reopen the terminal.
2. **Sign in.** This opens a browser, so run it yourself. In Claude Code you can type it with a `!`
   prefix:
   `! gcloud auth login`
3. **Pick a Firebase project on the Spark (no-cost) plan.** Create one in the Firebase console if
   needed, and do **not** upgrade it to Blaze. Then run:
   `! gcloud config set project <your-project-id>`
4. **Open Test Lab once in the Firebase console** for that project. This enables the Testing and
   Tool Results APIs and sets up the results storage. If any screen asks for billing, stop: that is
   outside the free route.
   - Spark limits apply, as published by Firebase: a small daily number of virtual- and
     physical-device tests. Check the current figures on the Firebase pricing page.

When that is done, the run continues from step 4:

```text
# AAOS check: look for a genuine Automotive target. Phones and tablets are NOT AAOS.
gcloud firebase test android models list --format="table(id,manufacturer,name,form,formFactor,supportedVersionIds.list())"

# Only if a genuine AAOS model exists (API 35, as the AAOS build needs):
gcloud firebase test android run --type instrumentation \
  --app aaos-shell/build/outputs/apk/debug/aaos-shell-debug.apk \
  --test aaos-shell/build/outputs/apk/androidTest/debug/aaos-shell-debug-androidTest.apk \
  --test-targets "class com.aurocopilot.aaos.MockRungDeviceTest" \
  --device model=<AAOS_MODEL>,version=35,orientation=landscape --timeout 5m

# Otherwise, ONE supplementary STANDARD-ANDROID smoke (not an AAOS test), using the head-unit build:
gcloud firebase test android run --type robo \
  --app aaos-shell/build/outputs/apk/headunit/aaos-shell-headunit-debug.apk \
  --device model=<PHONE_OR_TABLET_MODEL>,version=<31..35>,orientation=landscape --timeout 3m
```

## 7. Recommended AAOS route if Test Lab has no AAOS target

Test Lab cannot prove AAOS behaviour on a phone. The viable AAOS-specific routes are:
- the Android Studio **Automotive (API 35)** emulator, on a host with enough RAM, or in the planned
  **Firebase Studio** session;
- a real AAOS head unit or developer kit.

The AAOS owed list, plus the head-unit (OBD-II) list, is in `docs/DEVICE_SESSION_RUNBOOK.md`.

## Summary

| Check | Result |
|---|---|
| Debug, instrumentation and head-unit APK builds | **PASS** (host build) |
| Firebase Test Lab access | **BLOCKED**: `gcloud` not installed, not signed in |
| Genuine AAOS cloud test | **BLOCKED / not run**: AAOS availability unverified |
| Standard-Android supplementary smoke | **BLOCKED / not run** |
