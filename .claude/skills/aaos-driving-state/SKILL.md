---
name: aaos-driving-state
description: Deep reference for porting aaos-monitor's driving-state awareness into the AAOS AI platform — the CarUxRestrictionsManager data path, non-blocking Car connection with lifecycle and disconnect, per-property subscription rate policy, VHAL unit normalisation table, area→zone mapping, fail-closed unknown-state semantics, the full VHAL injection test harness, privileged packaging artifacts, and RRO-overridable theming. Use when implementing driving-state awareness (the UX-mode port; the speed-only driving-context source landed in P10/ADR-054), gating agent behaviour on UxMode, tuning subscriptions, or writing device proofs for any of it. Complements the aaos-driving-state agent (which decides what to build); this skill carries the how.
---

# aaos-driving-state — aaos-monitor port, in depth

You are porting **driving-state awareness** from aaos-monitor
(`../other apps/aaos-monitor`, Apache-2.0) — the most complete of the four reference apps and the only
real, shipped AAOS system app among them. The agent file (`port-agents/aaos-driving-state.md`) owns
*what* and *why*; this skill owns *how*. Read fully before code; cite source lines in reports.

---

## 1. Source architecture

```
MonitorActivity
    └── MonitorViewModel            StateFlow<MonitorUiState> via combine()
            └── MonitorRepository   interface — the real/mock seam
                    ├── MonitorRepositoryImpl    Car API implementation (the feature)
                    └── MockMonitorRepository    sine-wave simulation for local dev

MonitorRepositoryImpl internals:
    Car.createCar(ctx, null, CAR_WAIT_TIMEOUT_DO_NOT_WAIT, lifecycleListener)
        └── lifecycleListener
              ├── car.getCarManager(PROPERTY_SERVICE) as CarPropertyManager
              ├── car.getCarManager(CAR_UX_RESTRICTION_SERVICE) as CarUxRestrictionsManager
              ├── readStaticProperties(cpm)          fuel capacity, HVAC ranges (once)
              ├── registerPropertyCallbacks(cpm)     11 Subscription entries
              └── registerUxListener(uxm)            current + listener  ← THE FEATURE
    propertyCallback (CarPropertyEventCallback)
        └── handlePropertyEvent(value)               one when() over 12 property ids
              └── _data.update { it.copy(...) }      single MonitorData StateFlow
```

Files:

| File | Role |
|---|---|
| `src/.../repository/impl/MonitorRepositoryImpl.kt` | Everything: connection, subscriptions, event handling, UX listener, writes. ~430 lines. |
| `src/.../model/MonitorModels.kt` | `UxMode`, `Gear`, `ClimateZone`, `DoorPosition`, `MonitorData` (defaults included). |
| `src/.../repository/MonitorRepository.kt` | 5-method interface: `data: StateFlow`, `connect/disconnect`, `adjustTemperature`, `setFanLevel`. |
| `src/.../repository/constants/MonitorDefaults.kt` | `DEFAULT_HVAC_TEMP_MIN=16f, MAX=30f, FAN_MAX=7` — the fallback file. |
| `src/.../repository/impl/MockMonitorRepository.kt` | 550 ms ticker; DRIVING-dependent speed curve; parity for every write. |
| `src/.../ui/MonitorScreen.kt` | Driving-mode UI self-restriction (lines ~78–115). |
| `src/.../ui/MonitorTheme.kt` | RRO-overridable colours via `colorResource()`; `LocalWarningColor` CompositionLocal. |
| `AndroidManifest.xml` / `Android.bp` / `privapp-permissions-monitor.xml` | Privileged packaging triad. |
| `test_properties.sh` | The VHAL injection harness (see §6). |
| `README.md` | "Driving mode — how it works" — the derivation table. |

## 2. Driving state — the core feature

### 2.1 The data path

```kotlin
private val uxRestrictionsListener =
    CarUxRestrictionsManager.OnUxRestrictionsChangedListener { restrictions ->
        applyUxRestrictions(restrictions)
    }

private fun applyUxRestrictions(restrictions: CarUxRestrictions) {
    val mode = if (restrictions.isRequiresDistractionOptimization) UxMode.DRIVING
               else UxMode.PARKING
    _data.update { it.copy(mode = mode) }
}

private fun registerUxListener(uxm: CarUxRestrictionsManager) {
    uxm.currentCarUxRestrictions?.let { applyUxRestrictions(it) }   // ← read NOW, before registering
    uxm.registerListener(uxRestrictionsListener)
}
```

Three details that make this correct, each a porting requirement:

1. **The source of truth is the restrictions manager.** Not gear, not speed. `CarDrivingStateService`
   (platform side) derives state from gear + speed; the app *consumes* the platform's answer. Their
   README documents the derivation — PARKED = `GEAR_SELECTION == PARK(4)`; IDLING = gear ≠ PARK and
   speed = 0; MOVING = gear ≠ PARK and (speed > 0 **or speed unavailable**). Note the last clause:
   *speed unavailable counts as moving* — the platform itself is fail-closed here. Cite this table
   when a reviewer asks why we don't just read the gear.
2. **Read-then-register.** `currentCarUxRestrictions` is applied *before*
   `registerListener`. Without this, a car already in DRIVING when you connect shows PARKING until
   the next transition. Check our connection path for exactly this bug.
3. **Emulator shortcut (recorded in their README):** on the emulator `PERF_VEHICLE_SPEED` is
   unavailable by default, so `inject-vhal-event GEAR_SELECTION 8` (Drive) alone triggers DRIVING.
   This is the deterministic device stimulus for our tests — **but see §6's measured note: this
   host's AVD is a USER build where the command is SecurityException-gated, so the transition
   proof needs a non-user (userdebug) image.**

### 2.2 Fail-closed conversion — where we must diverge

Their `applyUxRestrictions` is binary over `isRequiresDistractionOptimization`. Fine when the
manager is connected. But look at the wiring: `uxm?.let { registerUxListener(it) }` — a null
manager silently means "stay in whatever state you were", which `MonitorData` defaults to
`UxMode.PARKING`. **In our port, unknown driving state is NOT parked.**

Our domain conversion must be three-valued:

```
connected + isRequiresDistractionOptimization == true   → DRIVING
connected + isRequiresDistractionOptimization == false  → PARKED
manager null / listener failed / connection dropped      → UNKNOWN (most-restrictive behaviour)
```

`UNKNOWN` maps to the restrictive branch of every gating decision and surfaces as a typed state,
never as a silent default. Their `UxMode` enum is `{PARKING, DRIVING}` — ours is a contract-spec
change (`{PARKED, DRIVING, UNKNOWN}` or equivalent), so it goes through the spec first. Add the
guard test: an unknown state must never map to a permissive value.

### 2.3 UI self-restriction (the model for our shell)

`MonitorScreen.kt` (lines ~78–115):

```kotlin
val isDriving = state.data.mode == UxMode.DRIVING
val displayTab = if (isDriving) MonitorTab.CAR else state.selectedTab
// ...
if (!isDriving) { BottomTabs(...) }   // tab bar hidden while driving
```

Plus `distractionOptimized=true` meta-data in the manifest, so AAOS doesn't block the activity and
the app restricts *itself*. The pattern: the state drives **compositional** restrictions — what is
rendered and what is interactive changes with `UxMode`, and the *same state object* (`MonitorData`)
carries both the data and the mode, so UI and logic can never disagree about whether we're driving.

For our shell: the collapsed memory card (P3), the conversation list, and any input affordance are
candidates for driving-state-gated rendering. What exactly gets restricted while moving is a
product decision — propose it through the guardian; do not improvise the list.

## 3. Connection lifecycle

```kotlin
car = Car.createCar(
    context,
    /* handler= */ null,
    Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT,     // non-blocking — no ANR, ever
    lifecycleListener,
)
```

- `CAR_WAIT_TIMEOUT_DO_NOT_WAIT` + lifecycle listener: `onLifecycleChanged(car, ready)` fires with
  `ready=true` (get managers, register everything) and `ready=false` (**teardown** — their impl
  nulls the managers under lock; `disconnect()` unregisters callbacks, unregisters the UX listener,
  then `car.disconnect()`).
- Contrast with CarToolForge's `CAR_WAIT_TIMEOUT_WAIT_FOREVER` (its repository is
  application-scoped, so waiting is fine there). Our shell is a foreground vehicle app: DO_NOT_WAIT
  + lifecycle is the right shape; a "not connected yet" state must be visible, not hidden behind a
  blocking call.
- The `synchronized(lock) { propertyManager }` accessor pattern throughout — managers are
  replaced by the lifecycle thread while UI/config threads read them. Port the discipline,
  whatever our concurrency idiom is.
- `readStaticProperties(cpm)` runs once on connect: `INFO_FUEL_CAPACITY` (divisor for fuel %),
  `getMinMaxSupportedValue<Float>(HVAC_TEMPERATURE_SET, SEAT_ROW_1_LEFT)`,
  `getMinMaxSupportedValue<Int>(HVAC_FAN_SPEED, SEAT_ROW_1_LEFT)` — each in its own
  try/catch falling back to `MonitorDefaults`. Ranges are **read from config, never hardcoded**
  (spec §8's open `tolerance`/`closeMatchBand` follow the same principle). Their fuel path even
  **retries the capacity read on first FUEL_LEVEL event** if the connect-time read failed — a
  two-phase read worth copying where a divisor is needed.

## 4. Subscription rate policy (port as data)

`PROPERTY_SUBSCRIPTIONS` — one list, per-property rates, built with
`Subscription.Builder(id).setUpdateRateUi()/.setUpdateRateNormal()/.build()`, registered via
`cpm.subscribePropertyEvents(listOf(subscription), /* callbackExecutor= */ null, propertyCallback)`:

| Property | Rate | Rationale |
|---|---|---|
| `PERF_VEHICLE_SPEED` | UI (~5 Hz) | continuous, driver-visible |
| `ENGINE_RPM` | UI (~5 Hz) | continuous, driver-visible |
| `GEAR_SELECTION` | on-change (default) | discrete |
| `HVAC_TEMPERATURE_SET` | on-change | discrete |
| `HVAC_FAN_SPEED` | on-change | discrete |
| `DOOR_POS` | on-change | discrete |
| `TIRE_PRESSURE` | NORMAL (~1 Hz) | slow sensor |
| `ENGINE_OIL_TEMP` | NORMAL | slow sensor |
| `ENGINE_COOLANT_TEMP` | NORMAL | slow sensor |
| `PERF_ODOMETER` | NORMAL | slow sensor |
| `FUEL_LEVEL` | NORMAL | slow sensor |

UX mode is **not** a VHAL property — it comes from the restrictions manager (§2). Subscribing to a
1 Hz signal at 5 Hz wastes power; subscribing to speed on-change loses the curve. The *policy* is
the deliverable; encode it as data (a table), not as scattered builder calls.

API note: `subscribePropertyEvents(List<Subscription>, executor, callback)` with
`Subscription.Builder` is the **current** car API — one call, per-property rates, batched
subscriptions. The legacy `registerCallback(callback, propId, rate)` shape (car-api-hello-world's
way; rate = `SENSOR_RATE_*` constant or raw µs) still exists but is per-callback and unbatched.
Port to the modern form and keep the table declarative; the legacy shape is documented in the
`aaos-permission-tiers` skill for cross-reference.

Event handling discipline (`handlePropertyEvent`):
- Gate on `value.propertyStatus == CarPropertyValue.STATUS_AVAILABLE` (unavailable ≠ zero).
- Cast-and-return per branch: `v as? Float ?: return` — a mistyped payload skips the branch rather
  than crashing the subscription.
- `onErrorEvent(propId, zone)` logs with hex property id (`0x${propId.toString(16)}`) — keep the
  hex form, it matches `dumpsys`/`get-carpropertyconfig` output when debugging.

## 5. Unit normalisation + area maps (the silent-failure killers)

| Raw | Conversion | Code comment (keep the *why*) |
|---|---|---|
| `PERF_VEHICLE_SPEED` m/s | `× 3.6f`, `abs()` | negative = reversing |
| `TIRE_PRESSURE` kPa | `÷ 100f` → bar | colour thresholds downstream |
| `FUEL_LEVEL` mL | `÷ INFO_FUEL_CAPACITY × 100`, `coerceIn(0,100)` | capacity read once + retry (§3) |
| `ENGINE_RPM` | `÷ 1000f` → kRPM display | display-only |
| `DOOR_POS` Int | `> 0` = open | 0 = fully closed |
| `GEAR_SELECTION` | `vehicleGearToGear()` | `GEAR_PARK→P, GEAR_REVERSE→R, GEAR_NEUTRAL→N, else D` |

Every conversion is inline in the `when` branch with the reason in a comment. For our port:
conversion is a named, unit-tested step in `:vehicle-integration`; the *result* crossing into
`:domain` is already in domain units. A `verify()` comparison across mismatched units is the
classic silent failure this prevents — name the unit in the test (`speed m/s to km/h × 3.6`).

**Two smells in the same impl, flagged so they don't port:** (1) `fuelRangeKm = (pct * 6.5f)` — a
hardcoded km-per-percent estimate where the platform offers `RANGE_REMAINING` (AndroidAutomotive
consumes it; CarToolForge allowlists it). Never port the estimate. (2) Several `MonitorData`
defaults are demo-only — `speedLimitKmh = 90`, `drowsiness`, `tripAKm = 236`,
`averageConsumptionL100 = 7.2`, `engineHours = 1264`, etc. are **never updated** by the real
repository (only the mock moves a few of them). When porting the state model, separate
signal-backed fields from simulation-only ones: a default that never changes is not state, and
shipping one as if it were signal-backed is a verification lie waiting to happen.

Area→zone maps (companion object, next to the subscriptions):

```kotlin
AREA_TO_DOOR = {DOOR_ROW_1_LEFT→FL, DOOR_ROW_1_RIGHT→FR, DOOR_ROW_2_LEFT→RL,
                DOOR_ROW_2_RIGHT→RR, DOOR_REAR→TRUNK}
WHEEL_TO_DOOR = {WHEEL_LEFT_FRONT→FL, WHEEL_RIGHT_FRONT→FR,
                 WHEEL_LEFT_REAR→RL, WHEEL_RIGHT_REAR→RR}
hvacAreaId(zone) = if (DRIVER) VehicleAreaSeat.SEAT_ROW_1_LEFT else SEAT_ROW_1_RIGHT
```

**Port refinement — driver-seat discovery.** `SEAT_ROW_1_LEFT = driver` is an assumption, not a
fact: the platform exposes `INFO_DRIVER_SEAT` precisely so you can derive it (AndroidAutomotive
reads it into `seatLocations`; CarToolForge allowlists it). Read it once at connect and derive the
driver/passenger HVAC area ids from it, with a documented LHD fallback — a right-hand-drive image
silently breaks the hardcoded mapping, and a silently-wrong area id writes climate to the wrong
side of the car.

Write path (the same maps, reversed by construction): `adjustTemperature` reads current from
`_data.value`, adds delta, `coerceIn(hvacTempMin, hvacTempMax)` — **bounds read from config** —
then `setFloatProperty`; `setFanLevel` coerces `0..hvacFanMax`. Note what's absent: no verification
step. Their write is fire-and-forget with a log on exception. Our writes go through the frozen
command lifecycle (spec §13.1) and the verification engine (§8) — take their coercion and bounds
discipline, not their lack of verification.

## 6. Device testing — the VHAL injection harness

`test_properties.sh` is a complete, ready-to-adapt stimulus suite. Structure:

```bash
CAR="adb shell cmd car_service"
inject()        { $CAR inject-vhal-event "$@"; }
get_prop()      { $CAR get-property-value "$@"; }
inject_and_read() { inject "$@" && readback "$@"; }   # inject, then read back the same property
check_prop_area() { get-carpropertyconfig "$1" && for a in areas; get_prop "$1" "$a"; }
step() / pause() / header()                            # readable output
```

Sections, each a self-contained scenario: `check` (config + current value for every UI field),
`drive`, `hvac`, `doors`, `tyres`, `engine`, `fuel`, `odometer`. Key sequences to port verbatim
(property ids and areas are the AAOS-standard ones):

- **Driving-mode toggle**: `GEAR_SELECTION 4` (Park) → `GEAR_SELECTION 8` (Drive, triggers
  DRIVING on emulator) → back. With UI assertions between steps.
- **HVAC bounds walk**: driver 16 → 22 → 30 °C at area `0x1`; passenger 20 → 28 at `0x4`;
  fan 7 → 0 → 3. Proves min/max coercion.
- **Doors**: `DOOR_POS 0x1|0x4|0x10|0x40|0x20000000` = FL/FR/RL/RR/TRUNK, 0/100 closed/open.
- **Tyres**: `TIRE_PRESSURE 0x1..0x8` kPa (230 normal, 210 amber, 160 red scenarios).
- **Engine**: `ENGINE_OIL_TEMP 128`, `ENGINE_COOLANT_TEMP 118` (overheat).
- **Fuel**: `INFO_FUEL_CAPACITY` must be set **before the app connects**
  (`cmd car_service set-property-value INFO_FUEL_CAPACITY 0 60000`) — an ordering constraint that
  matters for our test fixtures too.

Adaptation notes: their script is a *human walkthrough* (sleep + watch). Our device tests need the
same injections wrapped in assertions — inject, poll our `VehicleState` flow (or a debug endpoint),
assert the state, revert. Keep the per-section breakdown so a failure names its scenario.
Ground truth commands: `get-carpropertyconfig <PROP>`, `get-property-value <PROP> [area]`,
`dumpsys car_service --services CarPropertyService`.

Host-specific operational notes (proven on this machine during the P3 device work): the automotive
emulator is API-35, boots in ~70 s, and its window is **1408 × 620 dp** — any driving-mode UI
assertion must use that geometry. Git Bash needs
`export PATH="$LOCALAPPDATA/Android/Sdk/platform-tools:$PATH"` for `adb`. Free RAM after the Gradle
daemon is ~750 MB: run `./gradlew --stop` before booting, and `adb emu kill` afterwards.

**Measured 2026-09-27 — this host's AVD is a USER build, and that gates the injection recipe
above.** The available AVD (`Automotive_1408p_landscape_with_Google_Play`) reports
`ro.build.type=user` / `ro.debuggable=0`, and AOSP's `CarShellCommand` answers every
state-changing command with `SecurityException: requires non-user build` — measured for
`inject-vhal-event`, `get-property-value`, `set-property-value` and `enable-uxr`. So: (a) the
§2.1 gear-only DRIVING stimulus **cannot run on this image** — the transition proofs need a
userdebug AVD or a real vehicle image; (b) the READ path still runs everywhere, and the first
driving-state device proof proved exactly that: the stationary image answered **PARKED** through
the `:domain` port — after first catching a **wrong `CAR_UX_RESTRICTION_SERVICE` value**:
`"car_ux_restriction_service"` (an AOSP recollection) vs the image's own truth `"uxrestriction"`,
read out of the string table of `/system/framework/android.car.jar` (the old spelling absent).
The rule for device tests:
PROBE the stimulus and skip with the reason (JUnit `Assume`) rather than asserting what the
cannot deliver. Note `executeShellCommand` does not surface the command's stderr (the
`SecurityException` lands there, not in the returned stream) — the skip therefore also falls
back to `ro.build.type=user` when the probe comes back blank.

## 7. Privileged packaging (the artifact triad)

How a real AAOS system app ships — the reference for our shell's eventual packaging ACR:

1. **`AndroidManifest.xml`**: one `<uses-permission>` per property group with a comment naming the
   properties (e.g. `CONTROL_CAR_CLIMATE` ← HVAC_TEMPERATURE_SET/FAN_SPEED;
   `CAR_ENGINE_DETAILED` ← RPM/oil/coolant; `CAR_TIRES` ← TIRE_PRESSURE;
   `CAR_MILEAGE` ← PERF_ODOMETER; `CAR_ENERGY` ← FUEL_LEVEL; `CAR_INFO` ← INFO_FUEL_CAPACITY);
   `distractionOptimized=true` activity meta-data; `sharedUserId="android.uid.system"`.
2. **`Android.bp`**: `privileged: true`, `certificate: "platform"`, `platform_apis: true`,
   `system_ext_specific: true`, `libs: ["android.car"]`; plus a `prebuilt_etc` block installing
   the permissions file into `permissions/` with `sub_dir: "permissions"`.
3. **`privapp-permissions-monitor.xml`**: `<privapp-permissions package="...">` listing **exactly**
   the manifest's permission set — the two files must stay consistent (worth automating as a check).

Their permission list is *their* app's; ours is derived from whatever the ACR process grants.
The triad structure and the manifest↔privapp consistency rule are the portable parts. Runtime
dangerous permissions are a separate path entirely — see the `aaos-permission-tiers` skill.

RRO-overridable theming (`MonitorTheme.kt`): every M3 colour role lives in `res/values/colors.xml`
and is read via `colorResource()`, so an OEM overlay can retheme without rebuild;
`LocalWarningColor` (amber, no M3 semantic role) is provided via CompositionLocal with light/dark
resource variants. Directly relevant to our shell's theme rung when OEM adaptation becomes a goal.

## 8. Port map into this repo

```
:domain               UxMode-equivalent driving-state enum (closed, three-valued incl. UNKNOWN),
                      on VehicleState via the contract spec. Zero dependencies.
:vehicle-integration  aaos/AaosCarConnection.kt    DO_NOT_WAIT connect, lifecycle, disconnect,
                                                    read-then-register UX listener
                      aaos/AaosVehicleAdapter.kt   UX listener → domain state; STATUS_AVAILABLE
                                                    gate; unit conversions; area maps; config-read
                                                    ranges with named fallbacks
                      aaos/FakeVehicleHardware.kt  driving-state stimulus (gear-only DRIVING)
                      MockVehicleAdapter.kt        parity — including UNKNOWN-state scenarios
:tooling              gating decisions that consume driving state (frozen boundary — propose,
                      don't patch)
:aaos-shell           what renders/interacts per mode (the self-restriction pattern)
:testing              device-proof scripts adapted from test_properties.sh
```

## 9. Evaluation

Deterministic track (this feature is not SLM-quality work):

- **State transition table**: every stimulus → expected state, run JVM-side against
  FakeVehicleHardware: gear PARK→DRIVE→PARK, speed 0→30→0, manager-null → UNKNOWN, listener-drop
  mid-session → UNKNOWN (not stale DRIVING/PARKING).
- **Startup-window proof**: connected while already driving → first emitted state is DRIVING (the
  read-then-register proof).
- **Unit conversion suite**: each row of §5's table as a named test with the source unit in the
  name; boundary values (negative speed, 0 mL capacity divisor, kPa→bar rounding).
- **Bounds coercion**: writes clamp to config-read min/max; fallback constants used only when
  config read fails (assert which happened via the rejection/reason channel).
- **Subscription policy conformance**: the rate table is data; a test asserts each property maps to
  its intended rate so a drive-by edit can't silently move speed to 1 Hz.
- **Device proofs** (emulator rung): the §6 sequences with assertions; the gear-only DRIVING
  stimulus; STATUS_AVAILABLE filtering proven by injecting an unavailable-status event.

SLM/agent-quality track (separate, per Phase 0.2 Part 26): whether the *agent* behaves
appropriately in DRIVING vs PARKED (e.g. longer prose allowed parked, terse confirmations while
moving) belongs to the Phase 0.6 eval datasets — never into the deterministic suite.

## 10. Testing

- JVM unit tests for the conversion/area/state logic with a faked restrictions manager (the
  listener is a lambda — invoke it directly with crafted `CarUxRestrictions`).
- Robolectric (in `:vehicle-integration`, where `android.car` lives) for the connection lifecycle:
  ready=true registers, ready=false unregisters and nulls; no callback fires after unregister.
- The unknown-state guard: assert UNKNOWN never maps permissive — this is the test that would have
  caught their `uxm?.let {}` gap.
- Manifest↔privapp permission consistency check (parse both XMLs, assert set equality) — automate
  their manual discipline.
- Device rungs per §6. Emulator discipline: boot only when free RAM allows (this host has been
  tight), `adb emu kill` after.

## 11. Field checklist

1. Driving state from the restrictions manager only — never inferred from gear/speed in our code.
2. Three-valued state (incl. UNKNOWN); UNKNOWN is restrictive; guard test proves it.
3. Read-then-register on the UX listener.
4. `DO_NOT_WAIT` connect; teardown on `ready=false`; no blocking calls.
5. Rate policy as a data table; STATUS_AVAILABLE gate; hex error logging.
6. Ranges from config with named fallbacks; no magic numbers (spec §8 alignment).
7. Units converted in named, tested steps; domain sees domain units.
8. Bitmasks stop at the adapter; domain gets zones.
9. Driver/passenger HVAC areas derived from `INFO_DRIVER_SEAT` at connect, not hardcoded —
   RHD and custom-seat images break the `SEAT_ROW_1_LEFT` assumption.
10. Contract spec before any new VehicleState field; `schemaVersion` everywhere.
11. Guardian pass before "done"; ADR for the enum widening; no new tools without ACR (ADR-008).
