---
name: aaos-permission-tiers
description: Deep reference for porting car-api-hello-world's permission model into the AAOS AI platform — the three protection levels and their grant mechanics, the runtime dangerous-permission request flow, the two distinct car-API failure signatures ("permission is null" vs "requires X") and their diagnosis, vendor property id resolution, the car permission bundle map, and the deny-reason taxonomy a fail-closed core needs. Use when a capability comes back DENIED, when wiring car runtime permissions, when adding vendor properties, or when writing tests that prove permission paths are reachable. Complements the aaos-permission-tiers agent (which decides what to build); this skill carries the how.
---

# aaos-permission-tiers — car-api-hello-world port, in depth

You are porting **permission-tier literacy** from car-api-hello-world
(`other apps/car-api-hello-world`, nkh-lab sample) — the smallest reference app, and the clearest
documentation of the Android car permission model anywhere in the set. The agent file
(`port-agents/aaos-permission-tiers.md`) owns *what* and *why*; this skill owns *how*.

The reason this matters here: our core is fail-closed, so **every denial is manufactured on
purpose** — and a deliberate denial with the wrong reason sends a human debugging the wrong layer.
ADR-038 already measured a `DENIED` on the emulator image; this skill is the anatomy of that class
of outcome.

---

## 1. Source architecture

A single-activity demo (Java, `useLibrary 'android.car'` in Gradle, plus an `Android.bp` for AOSP
builds) that exercises `CarPropertyManager` across all three permission protection levels:

```
MainActivity
    ├── checkDangerousPermissions()      Car.PERMISSION_SPEED, PERMISSION_ENERGY
    ├── requestDangerousPermissions()    requestPermissions() → onRequestPermissionsResult()
    ├── main()
    │     ├── initCarPropertyManager()   Car.createCar(this).getCarManager(PROPERTY_SERVICE)
    │     ├── initGUI()                  one VehiclePropertyView per property
    │     ├── testGetProperties()        getIntProperty getters + log
    │     └── registerCarPropertyManagerCBs()  registerCallback per property
    └── VehiclePropertyView              per-property row + free-text set dialog
```

| File | Role |
|---|---|
| `app/src/main/AndroidManifest.xml` | The permission set, **grouped and commented by protection level** — the reference artifact. |
| `.../MainActivity.java` | Runtime request flow for dangerous permissions; getter/callback usage; the two failure signatures live in its logs. |
| `.../VehiclePropertyView.java` | UI row + free-text set dialog (an anti-pattern — documented as such below). |
| `README.md` | Expected logcat output, including both permission error messages verbatim. |
| `app/build.gradle` | `useLibrary 'android.car'`; debug build signed with a committed **demo keystore** (`app/AospDemo.jks`, password in the file — never a pattern for real signing material). |
| `Android.bp` (root) + `car-api-hello-world.mk` | The AOSP build path — and the actual answer to signature\|privileged: `platform_apis: true`, `certificate: "platform"` (platform-signed when built into an image), `PRODUCT_PACKAGES += CarApiHelloWorld`. |

## 2. The three tiers — exact mechanics

The manifest's own annotation, which is the entire model:

> **Authority caveat:** the demo's per-tier comments are a convenience snapshot and can drift. The
> binding source for every tier is the **declaring app's manifest** —
> `packages/services/Car/service/AndroidManifest.xml` — which this demo's manifest header itself
> points to. Our port's tier table must cite the platform manifest, verified, never copied from a
> demo.

### 2.1 `android:protectionLevel="normal"` — install-time, automatic

```xml
<!-- GEAR_SELECTION -->
<uses-permission android:name="android.car.permission.CAR_POWERTRAIN" />
<!-- FUEL_DOOR_OPEN read side -->
<uses-permission android:name="android.car.permission.CAR_ENERGY_PORTS" />
```

Granted at install if declared. No runtime step, no user prompt. If a capability fails with one of
these, the cause is **not** the grant — it's the declaration (missing from manifest) or the
property simply not existing on the image.

### 2.2 `android:protectionLevel="dangerous"` — install + runtime request

```xml
<!-- PERF_VEHICLE_SPEED -->
<uses-permission android:name="android.car.permission.CAR_SPEED" />
<!-- EV_BATTERY_LEVEL -->
<uses-permission android:name="android.car.permission.CAR_ENERGY" />
```

Must *additionally* be requested at runtime:

```java
private List<String> checkDangerousPermissions() {
    List<String> permissions = new ArrayList<>();
    if (checkSelfPermission(Car.PERMISSION_SPEED) != PackageManager.PERMISSION_GRANTED)
        permissions.add(Car.PERMISSION_SPEED);
    if (checkSelfPermission(Car.PERMISSION_ENERGY) != PackageManager.PERMISSION_GRANTED)
        permissions.add(Car.PERMISSION_ENERGY);
    return permissions;
}

// in onCreate(): empty → main() directly; else requestPermissions(...) and
// main() is reached from onRequestPermissionsResult only if
// !Arrays.asList(grantResults).contains(PERMISSION_DENIED)
```

Three details worth porting as discipline:
1. **Check before request** — only ask for what's not yet granted (idempotent re-entry).
2. **The callback checks the whole array** (`!contains(PERMISSION_DENIED)`) — a partial grant is a
   failure, not a success with fewer features.
3. **Both paths reach `main()`** — the immediate path (already granted) and the callback path. If
   your code only proceeds from the callback, a pre-granted install never starts the feature; if
   only from the immediate path, a first-run install never does. Test both.

### 2.3 `android:protectionLevel="signature|privileged"` — platform signature + privapp allowlist

```xml
<!-- FUEL_DOOR_OPEN write side: setBooleanProperty() -->
<uses-permission android:name="android.car.permission.CONTROL_CAR_ENERGY_PORTS" />
```

Granted at install **only if** (declared in manifest) AND (app's signature matches the declaring
app's — i.e. platform-signed) OR (app is in `/system/priv-app` **and** its package is allowlisted
in a `privapp-permissions-*.xml` on the image). This is why CarToolForge and aaos-monitor ship the
way they do (`Android.bp` `certificate: "platform"` / `privileged: true` +
`privapp-permissions-*.xml`).

Diagnosis tree for a signature|privileged failure:
- running as a regular debug install → **expected denial**, not a bug;
- priv-app but missing from the allowlist XML → denial at boot (check `logcat` for
  `Privileged permission... not in privapp-permissions`), 
- allowlisted but wrong signature → denial; rebuild with the platform key or use the
  `ro.control_privapp_permissions=log` build.prop escape (CarToolForge's debug flow) on a
  **test** image only.

The first symptom of any signature\|privileged miss is **silent**: no install error, no prompt —
the permission simply is not granted, and the first visible failure is the use-time exception.
Evidence: `dumpsys package <pkg>` (granted set) plus the install-time logcat drop message.

### 2.4 The vendor tier

`CAR_VENDOR_EXTENSION` plus per-category `GET_/SET_CAR_VENDOR_CATEGORY_*` permissions (CarToolForge's
manifest enumerates them fully: INFO, WINDOW, DOOR, SEAT, MIRROR, ENGINE, HVAC, LIGHT, and generic
1–10). Vendor *properties* additionally need their integer ids — see §4.

## 3. The two failure signatures — the diagnostic payoff

From the README, verbatim:

```
FUEL_DOOR_OPEN: setBooleanProperty(), Exception: permission is null
FUEL_DOOR_OPEN: setBooleanProperty(), Exception: requires android.car.permission.CONTROL_CAR_ENERGY_PORTS
```

These are **different bugs with different fixes**, produced by the platform in different situations:

| Signature | Meaning | Fix lives in |
|---|---|---|
| `permission is null` | The permission is **not declared in the manifest at all** — the platform has nothing to check | Build config (manifest) |
| `requires android.car.permission.X` | Declared but **not granted** — install-time tier missed (not priv-app/signed) or runtime tier refused | Packaging (privapp allowlist, platform signing) or the runtime request flow |
| `IllegalArgumentException` — "Property not found / not supported" (older platforms; typed `PropertyNotAvailable*` on API 33+) | Property **not present on this image** at all | Nothing to fix — the capability genuinely isn't there; catalog it as `CAPABILITY_ABSENT_ON_IMAGE` |

Our port converts each into a **distinct closed-enum deny reason** on the command result — that is
the deliverable. A `DENIED` that cannot distinguish build-misconfiguration from grant-missing is
worthless at 2 a.m. Map the exception text at the `:vehicle-integration` boundary (catch,
classify, rethrow as domain error); never leak raw exception strings upward.

Classification caveat: `IllegalArgumentException` is **overloaded** by the car API — it covers
absent property ("Property not found…"), out-of-range values, wrong areaId, and wrong value type.
Where typed exceptions don't exist (pre-33 platforms), classification must be
message-pattern-based; on API 33+ prefer the typed car exceptions
(`PropertyNotAvailableException`, `PropertyAccessDeniedSecurityException`, `PropertyInternalError`)
over string matching. Whatever the mechanism, the exception→reason mapping is a table with a test,
not a remembering-it-later.

## 4. Vendor property id resolution — two valid routes, never a magic number

car-api-hello-world's route (generated artifact):

```java
import vendor.nlab.vehicle.V1_0.VehicleProperty;
// ...
mCarPropertyManager.getIntProperty(VehicleProperty.VENDOR_TEST_1S_COUNTER, 0)
```

The comments explain both build paths: AOSP `Android.bp` adds the `vendor.nlab.vehicle-V1.0-java`
generated lib (source: `out/soong/.intermediates/.../VehicleProperty.java`); Gradle drops the same
jar into `app/libs`. The id (`557842433` in the logs) comes from the vendor interface, versioned.

CarToolForge's route (explicit allowlist entry):

```yaml
- name: "CUSTOM_PROPERTY"
  id: 591397123
  categories: ["BODY_CONTROL"]
  description: "..."
```

Pick **one** route per the ACR decision parked in the port-agents README; both are structured.
What is never acceptable: a bare integer literal in Kotlin. If you see one, it's a finding.

Also note their vendor subscription rate: `registerCallback(cb, VENDOR_TEST_1S_COUNTER, 100)` — a
raw µs rate for a 1 s counter, vs `SENSOR_RATE_NORMAL` / `SENSOR_RATE_ONCHANGE` constants
elsewhere. Use the named constants; the raw number is demo laziness.

Two verified repo facts that firm up the vendor story: the generated jar is **actually committed**
at `app/libs/vendor.nlab.vehicle-V1.0-java.jar` (10.6 KB), and the root `Android.bp` lists
`vendor.nlab.vehicle-V1.0-java` in `static_libs` for the AOSP path. Testing prerequisite their
README states quietly: the `VENDOR_TEST_*` properties exist only on the **NCAR image**
(`aosp-ncar-manifest` + its custom `aosp-ncar-vehicle-hal` VHAL) — on a stock automotive emulator
those ids are absent, so a vendor-path test there yields exactly the `CAPABILITY_ABSENT_ON_IMAGE`
reason from §3, which is itself a correct result to assert. And when reading their docs, trust the
code over the README's log excerpts — the README still shows `VENDOR_TEST_COUNTER` where the code
logs `VENDOR_TEST_1S_COUNTER`.

## 5. The read-side permission bundle (cross-reference)

AndroidAutomotive's `Constant.permissions` is the *read* bundle a telemetry app needs:
`PERMISSION_SPEED, PERMISSION_ENERGY, PERMISSION_POWERTRAIN, PERMISSION_CAR_INFO,
PERMISSION_EXTERIOR_ENVIRONMENT, PERMISSION_ENERGY_PORTS`.
aaos-monitor's manifest is the *control* bundle (`CONTROL_CAR_CLIMATE`, `CONTROL_CAR_DOORS`,
`CAR_TIRES`, `CAR_MILEAGE`, `CAR_ENGINE_DETAILED`, ...). Between the three apps you can map any
standard property → its permission → its tier. That mapping belongs in this repo as a table
(next to the capability catalog), because "which permission do I need" is a question that recurs
every time a rung widens coverage.

## 6. What not to port (and why, precisely)

- **`VehiclePropertyView.enableSetValue()`**: an `AlertDialog` + `EditText` + free-text string →
  `Boolean.parseBoolean` / `Integer.parseInt` → `setBooleanProperty`/`setIntProperty` directly.
  No bounds check, no validation, no policy, no verification, and it catches
  `SecurityException | IllegalArgumentException` to log-and-continue. Every line of that flow is
  the inverse of our intent validator → policy engine → command lifecycle → verification pipeline.
  The UI exists so a human can poke properties on a bench; ours must never.
- **Swallowed `SecurityException`** — it is the *only* signal a capability is missing; swallowing it
  erases §3's diagnostic payload. Classify it instead.
- **The silent denial path.** In their flow, a refused `onRequestPermissionsResult` does *nothing* —
  no UI, no retry, no explanation; a first-run user who denies sits on a dead app with
  `dangerous`-gated features gone. Our mic rung (P1) already established the correct shape: a
  closed gate distinguishing PERMANENTLY_DENIED from never-asked, with a user-facing surface.
  Never regress below it.
- **Blocking `Car.createCar(this)`** in `initCarPropertyManager()` — fine for a demo activity,
  an ANR risk in anything lifecycle-sensitive; use aaos-monitor's `DO_NOT_WAIT` + listener shape.
- **`AospDemo.jks` committed with the password in build.gradle** — works on demo images; never a
  pattern for real signing material.
- **Their permission set as our set** — the demo asks for what it demonstrates; our manifest
  widens only via ACR.

## 7. Port map into this repo

```
:domain                DenyReason-style closed enum distinguishing (at minimum):
                       PERMISSION_NOT_DECLARED / PERMISSION_NOT_GRANTED /
                       PERMISSION_REQUIRES_PRIVILEGED_INSTALL / CAPABILITY_ABSENT_ON_IMAGE /
                       VALUE_OUT_OF_RANGE (+ whatever the contract spec already has).
                       Contract-spec change first; schemaVersion; reject unknowns.
:vehicle-integration   aaos/AaosCarConnection.kt  — the only place car permissions are declared,
                                                   checked, requested; exception → typed reason
                                                   mapping table lives here
                       aaos/FakeVehicleHardware.kt — reproduces every deny reason JVM-side, so
                                                   mock/device parity covers failures, not just
                                                   successes
:aaos-shell            runtime permission surface (mirrors the mic rung's closed-gate pattern:
                       PERMANENTLY_DENIED vs "never asked" are different states there too)
```

The `:domain` taxonomy is the valuable half: a `DENIED` with a machine-readable reason is worth
more than any log line, because it can drive UI ("enable this in settings"), telemetry, and the
guardian's audit trail.

## 8. Evaluation

Deterministic track:

- **Reason-classification table**: for each failure signature (§3), a crafted scenario asserting
  the exact typed reason — mock throws X → reason Y. Include the third case (absent property) and
  `IllegalArgumentException` → VALUE_OUT_OF_RANGE.
- **Reachability proof (the big one)**: a test that runs the runtime-request path with **no**
  auto-granted permission helper (no GrantPermissionRule — P1's lesson) and asserts the request
  is *issued*; then both branches (granted → proceed; denied → typed reason, no crash, no retry
  loop). A suite that only ever exercises the granted path proves nothing about the request path.
- **Both-entry-path proof** (§2.2): pre-granted install proceeds immediately; first-run install
  proceeds via callback; partial grant fails the whole batch with the denied one named.
- **Tier classification test**: every permission the manifest declares maps to exactly one tier;
  a table-driven test fails when someone adds a permission without classifying it.
- **Manifest↔privapp consistency** (when packaging lands): parse both, assert set equality —
  aaos-monitor's discipline, automated.
- **Vendor id test** (if vendor properties are adopted): no integer literal appears outside the
  generated artifact/allowlist entry; grep-style source test is acceptable.

On-device: reproduce the ADR-038 `DENIED` on the emulator and assert which typed reason it now
produces — that single case converts a measured mystery into a documented outcome. For
signature|privileged paths, the CarToolForge debug escape
(`ro.control_privapp_permissions=log` in `/vendor/build.prop`) exists for **test images only**.
For stimulus (speed, gear, fuel, sensors) their README points at the emulator's **AVD Extended
Controls → Car Data** panel — a GUI alternative to `cmd car_service inject-vhal-event` that suits
interactive diagnosis; scripted runs stay on the adb injection path (harness + host notes in the
`aaos-driving-state` skill §6).

## 9. Testing

- JVM unit tests: classification mapping (exception → reason) is pure logic — table-driven,
  no mocks needed beyond a throwing fake.
- Robolectric (in `:vehicle-integration`): the request flow around
  `Activity.requestPermissions`/`onRequestPermissionsResult`, both entry paths, partial grants.
- Device: `adb shell pm grant <pkg> <permission>` for setup, `pm revoke` for the denial path;
  `dumpsys package <pkg>` shows the granted set when a test mysteriously fails.
- Keep the deny-reason suite in the deterministic track. Whether *users* understand the reason
  surfaced in Urdu/Roman-Urdu is an agent-quality/UX eval question — separate track, per
  Phase 0.2 Part 26.

## 10. Field checklist

1. Three tiers known for every permission we declare — verified against the **platform's own
   manifest** (`packages/services/Car/service/AndroidManifest.xml`), not a demo's comments; tier
   recorded in a table, test-enforced.
2. Deny reasons are closed-enum domain values, classified at the `:vehicle-integration` boundary;
   raw exception text never crosses upward.
3. `permission is null` vs `requires X` vs absent-property are three different reasons; the
   `IllegalArgumentException` overload set (absent / out-of-range / wrong areaId / wrong type) is
   classified by message pattern where typed exceptions don't exist.
4. Runtime request path proven reachable in a test that doesn't auto-grant (P1's lesson, generalised).
5. Both entry paths (pre-granted / via callback) tested; a refusal produces a surfaced state, never
   silent death.
6. Vendor ids only via generated artifact or allowlist entry — never literals; vendor-path tests
   run on an image that actually has the properties.
7. Manifest never widens without an ACR; signature|privileged implies the packaging conversation.
8. Contract spec before any new error kind; `schemaVersion` everywhere; unknown reasons rejected.
9. Guardian pass before "done".
