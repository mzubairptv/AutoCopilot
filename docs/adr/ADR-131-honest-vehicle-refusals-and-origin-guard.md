# ADR-131 — A refused control says so, a mock cannot claim to be the car, and the docs stop promising audio on AAOS

**Date:** 2026-11-03
**Status:** Implemented. Gates: `./gradlew test --rerun-tasks` 2392/0, 3 opt-in skips; demo 16/16; `lintDebug` 0 errors; APKs assemble (2026-11-05). JVM and test doubles only: no device run. Guardian, by reading only:
CLEAR TO PROCEED, findings fixed below.
**Amends:** ADR-023 D4's denial mapping, ADR-111's "every other path keeps its wording" and its unchanged-demo
note, ADR-067's "the reply text is untouched".
**Kind:** ADR. No frozen boundary moves: no wire type, catalog entry, port or module edge changes, and the policy
engine's code is unchanged. D4 does mean policy now denies, as a missing capability, a write it used to pass to
the adapter to fail there. It does NOT open the real write path: that is
[ADR-132](ADR-132-acr-g1-privileged-grant-from-the-platform.md) (ACR-G1), accepted 2026-11-04. D3's label now also
rides ADR-133's unconfirmed replies.

## Problem

The 2026-11-03 audit found that a PLATFORM build cannot reach the car, and this was hard to see:

- A refused climate write said "That isn't something I can do yet", which suggests a coming feature, gives no
  reason, and does not say the car was left alone.
- The README, the first-run card and the greeting promised audio volume on a build with no audio binding.
- Nothing stopped a `MockVehicleAdapter` being declared `PLATFORM`.
- A spoken "Done" on a simulated build had no simulated label. The chip is on the screen, not in the sentence.
- A writable property exposed at a different area than the catalog's reached the manager and came back as an
  argument error. The catalog's area has never been measured on a real image.

## Decisions

- **D1: refusals name what was refused.** A Denied write with a known capability now says so and says nothing
  changed. Three templates in three registers (not native-reviewed):
  - absent from discovery (`CAPABILITY_ERROR`): "This app can't control climate on this car, so nothing was
    changed." It blames neither side, because the cause may be the car, the install (CarService hides what the
    caller may not access) or this app (no audio binding exists).
  - classified refusal: "This app isn't permitted to control climate on this car, so nothing was changed."
  - `PERMISSION_STATE_UNKNOWN`: "I can't confirm this app may control climate on this car, so nothing was
    changed." ADR-067's rule holds: "we could not determine it" is never spoken as a refusal.

  A denial with no capability or no classified member keeps the generic family. A "yes" that policy then denies
  gets the same wording. ADR-111's read-only sentence is unchanged and still wins on a head unit.
- **D2: a mock cannot be declared PLATFORM.** `AuroCopilotGraph` refuses it at construction, beside the
  existing simulator and OBD guards. Undeclared and SIMULATED mock graphs still build, since they claim no real
  vehicle. A deliberate wrapper can still get past an `is` check: this catches the mislabel, not malice. Six
  `:app` test sites that used the mock to test PLATFORM wiring now use a named `platformWiringStandIn()`.
- **D3: a simulated result says so.** `TurnResponder(simulatedVehicle = …)` appends the wording the analytics
  narrator already uses to a verified command reply and a state read-out, on `dataOrigin == SIMULATED`.
- **D4: a writable binding is supported only at an area the vehicle exposes.** `getCapabilities`,
  `getVehicleState` and both write paths check the area, and a write answers a correlated `CAPABILITY_ERROR`
  before the manager. Read-only bindings keep the property-level answer, so telemetry is unchanged. Areas are
  merged per property, whether a list has one config per property or one per area. The catalog's area is not
  changed: no measurement exists. A failed discovery on the write path now returns `REPORTED_FAILURE`, as the port
  promises; it used to throw, which `CommandExecutor` caught.
- **D5: the docs match the code.** The README and `FEATURES.md` state what is proven where. The first-run card
  follows the build (`firstRunLines`): a PLATFORM build names no audio and says climate depends on the car, and
  a head-unit build names no control. The greeting promises no control.
- **D6: provisioning is written down, not performed.** `docs/PRIVILEGED_DEV_IMAGE.md` and
  `aaos-shell/provisioning/privapp-permissions-aurocopilot.xml`, which no build reads. A test pins the allowlist
  to the manifest's privileged permissions, because an enforcing image will not boot otherwise.

## Audio

No binding is added. The volume methods are absent from the public `CarAudioManager` reference,
`CAR_CONTROL_AUDIO_VOLUME` is `signature|privileged`, whether `AudioManager` stream volume works on AAOS is
unconfirmed, and 0–100 with `EXACT_MATCH` does not map onto a volume group's index range without a design
decision. Details are in `docs/PRIVILEGED_DEV_IMAGE.md`.

## Known and left

- **The knowledge bundle's audio volume claim is fixed and regenerated** ("on the drive simulator only"). The
  real-model knowledge evals were not re-run; the bundle's deterministic JVM tests were.
- **The first-run chips still offer climate commands on a PLATFORM build.** They get an honest refusal.
- `LayoutRegressionDeviceTest` and `ShellOnDeviceProofTest` KDoc quote the old reply as history; no assertion
  depends on it.
- ADR-130 is still owed, which is why the index jumps from 129 to 131.

## Correction to the 2026-11-03 audit

The audit said `setProperty` is asynchronous, marked as unverified. The `CarPropertyManager` reference does not
use that word for it: it says the call "may take couple seconds to complete" and must be off the main thread.
Read-back timing remains undocumented, so a settle window is still owed; it just should not be justified that way.

## Not claimed

This has run on the JVM only. No climate write has reached a real CarService. Nothing here says anything
about a real vehicle.

## Validation

```bash
./gradlew :vehicle-integration:test :agent:test :app:test :aaos-shell:testDebugUnitTest
./gradlew :app:run                      # scenario 8's expected wording changed; still 16/16
./gradlew :aaos-shell:assembleDebug :aaos-shell:assembleDebugAndroidTest
./gradlew test --rerun-tasks --continue
./gradlew lintDebug
```

New: `AaosWritableAreaTest`, `VehicleOriginGuardTest`, `FirstRunLinesTest`, and additions to
`TurnResponderCommandOutcomeTest`, `ConfirmationTurnProcessorTest` and `CarPermissionManifestTest`.
