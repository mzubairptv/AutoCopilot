# Rung 0′ device session — 2026-10-01 (ADR-068 discharge)

**HEAD:** `918c585` (the ADR-068 rung). **AVD:** `Automotive_1408p_landscape_with_Google_Play`
(API-35-ext15, `ro.build.type=user`). **Evidence:** per-class JUnit XMLs were read from
`aaos-shell/build/outputs/androidTest-results/` at run time and are distilled here — the raw files
are build artifacts, not committed. **Instrumented results never enter the JVM gate** (ADR-038 D6).

## Host and launch conditions (stated, because they shaped the run)

The host had **~700 MB free of 7.4 GB** at session start (a Gradle daemon stop freed ~30 MB only).
The AVD's configured 3 GB guest could not boot under that: the first launch stalled in `offline`
with the VM at ~8 MB RSS and was killed. The session ran the emulator **headless, `-memory 2048`,
`-gpu swiftshader_indirect`**, which booted reliably. This IS a deviation from the AVD's configured
3 GB, and it is the suspected source of the first run's instability below; it is recorded rather
than hidden.

## Run 1 — the full suite, environmentally aborted

Started 22:06. At **22:12:18 the emulator's system_server died**
(`FATAL EXCEPTION: wmshell.main … DeadSystemException: The system died`), followed by system
process crashes (`com.android.car.carlauncher` NPE on a null `Car`) and a system restart.
**No `com.aurocopilot.aaos` FATAL appears in any logcat.**

Results as executed: **27 test cases across 9 of the 14 classes; 21 passed, 6 failed**, then the
run stopped — execution never reached the last five classes (MockRung, PlatformAudio, PushToTalk,
RealSlmAttempt, ShellOnDeviceProof). The six failures:

| Test | Symptom | Attribution |
|---|---|---|
| Accessibility · mic control | `No compose hierarchies found` | poisoned by the system restart window |
| ChromeLanguage · Urdu RTL under EN chrome | `No compose hierarchies found` | same |
| ConfirmationPress · yes re-drives | `No compose hierarchies found` | same |
| DrivingModeSurface · DRIVING locks | `No compose hierarchies found` | same |
| LayoutRegression · pending confirmation | assertion failure, empty message | same |
| DemoTranscript · 16 scenarios | `TestTimedOutException` after 900 s | slow 2 GB guest under load |

The four `No compose hierarchies` failures are the exact signature of an Activity that never
launched to compose — consistent with the system restart, and inconsistent with an app defect
(the app process itself never crashed). The timeout is a VM-speed symptom, not a chain failure.

## Run 2 — every class re-run singly on the settled system: 14 classes, 45 tests, 0 failures

Each class was invoked in its own `connectedDebugAndroidTest` run (targeted `class` arg; the
comma-separated form silently ran only its first class, so single-class invocations were used),
with the per-class JUnit XML stashed as evidence before the next run replaced it.

| Class | Tests | Failures |
|---|---|---|
| AccessibilityDeviceTest | 2 | 0 |
| ChromeLanguageDeviceTest | 2 | 0 |
| ConfirmationPressDeviceTest | 2 | 0 |
| DemoTranscriptDeviceTest | 1 | 0 |
| DrivingModeSurfaceDeviceTest | 4 | 0 |
| DrivingStateDeviceTest | 3 | 0 |
| FakeVhalDeviceTest | 6 | 0 |
| KeystoreCustodyDeviceTest | 4 | 0 |
| LayoutRegressionDeviceTest | 4 | 0 |
| MockRungDeviceTest | 4 | 0 |
| PlatformAudioDeviceTest | 4 | 0 |
| PushToTalkDeviceTest | 4 | 0 |
| RealSlmAttemptDeviceTest | 1 | 0 |
| ShellOnDeviceProofTest | 4 | 0 |
| **Total** | **45** | **0** |

Every one of the six run-1 failures passed on re-run — the discharge that shows they were
environmental, not code. Notable in-run facts:

- **DrivingStateDeviceTest 3/3**, and the split is the designed one: the stationary read PROVED
  on-device (`DEVICE_PROOF|driving-state on-image read: PARKED (service=uxrestriction …)`), and
  both gear transitions took the **stated skip** route the rung added:
  `DEVICE_PROOF|driving-state|SKIPPED|stimulus=drive|reason=unavailable on this image
  (ro.build.type=user)`. A skip is a log line, not an assertion (ADR-046 D4) — the transition
  proof stays owed to a userdebug/AOSP image.
- **LayoutRegressionDeviceTest 4/4** — the P3 floors hold at this HEAD in all four measured states
  (launch / mic-card+turn / pending confirmation / expanded memory card). This discharges
  ADR-067's re-measurement gap **for those states**; whether the longer DENIED badge wraps in a
  real denied state is still NOT measured by any test — it remains open and must not be claimed.
- **ChromeLanguageDeviceTest 2/2** — including `an urdu script reply renders right to left under
  english chrome`, discharging P2's deferred instrumented proof.
- **PushToTalkDeviceTest 4/4** — including the deniable/permanently-denied permission decisions,
  discharging P1's deferred proof.
- **PlatformAudioDeviceTest 4/4** — including the barge-in cut (ADR-042 D5) on-device.
- **DemoTranscriptDeviceTest 1/1** — the §28 16-scenario transcript test passes on-device at this
  HEAD; the committed rung-27 transcript itself was not regenerated (this run proves the test,
  and the scenario keys/values are unchanged by the ADR-068 diff).
- **KeystoreCustodyDeviceTest 4/4** — Keystore-custodied durable memory on the image.

## What this session does and does not discharge

**Discharged:** every instrumented class green at `918c585` (45/45 across 14 classes); P1/P2/P3
instrumented deferrals; ADR-067's floor re-measurement for the four states its test covers;
ADR-068's device claims (no crash at HEAD; EN floors corroborated); the extended
DrivingStateDeviceTest's honest-skip behavior proven in situ.

**Not discharged, stated:** the DENIED-badge wrap question (no test covers it); UR-chrome layout
floors (no test measures them — any Urdu-label screenshot would be the only route); the
transition assertions (skipped by design on this image — userdebug/AOSP discharge route
unchanged); the device-local real-SLM rung (untouched by this session).
