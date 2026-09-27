---
name: aaos-vehicle-telemetry
description: Deep reference for porting AndroidAutomotive (Polestar info app)'s telemetry into the AAOS AI platform — the EV energy signal set and its exact callback wiring, the charging-state substitution pattern (odometer ↔ charge rate), the full VehicleGear decode table, seat/fuel-door decoders, static identity reads, hardware sensor enumeration, the hardcoded-constant failure modes, and how telemetry feeds the vehicle context engine as state rather than tools. Use when widening VehicleState/context coverage or adding EV telemetry. Complements the aaos-vehicle-telemetry agent (which decides what to build); this skill carries the how.
---

# aaos-vehicle-telemetry — AndroidAutomotive port, in depth

You are porting **telemetry breadth** from AndroidAutomotive
(`../other apps/AndroidAutomotive`, the Polestar 2 info app) — the only reference app with real EV
energy coverage. The agent file (`port-agents/aaos-vehicle-telemetry.md`) owns *what* and *why*;
this skill owns *how*. The architectural frame never changes: **telemetry is an input to the
vehicle context engine (Phase 0 Refinement §7) via `VehicleState` — never a tool** (spec §3.1).

---

## 1. Source architecture

MVVM-ish fragments app (Views + RecyclerView, not Compose), verified only against the **Polestar 2
emulator** — its own README warns other AVDs break it. Note for orientation: the repo has
`mobile/` and `automotive/` Gradle modules; **all real code is in `mobile/`** — `automotive/` is an
empty shell (manifest + launcher icons + `automotive_app_desc.xml` with just a `notification`
template). Don't waste time in it.

```
SplashActivity                   entry: the permission gate — requests the bundle in
    │                            onAnimationEnd, launches MainActivity only when all granted
    └── MainActivity             one shared CarPropertyManager via BLOCKING Car.createCar(this);
                                 disconnects in onPause with NO reconnect (§1.1)
    ├── SpeedFragment            speed, gear, parking brake, low fuel, charge-port state
    ├── FuelFragment             EV battery level/capacity, range, charge rate, outside temp
    │                            + THE substitution pattern (§3)
    ├── CarInfoTabFragment       static identity reads (make/model/year/seat/fuel-door location)
    ├── CarSensorsTabFragment    SensorManager enumeration + per-sensor detail dialog
    ├── BenchmarkFragment        CPU benchmark — nothing to do with us
    └── Constant.kt              THE data file: permission bundle, gearList, seatLocations,
                                 fuelDoorLocations, unit constants, thresholds
```

| File | Role |
|---|---|
| `mobile/.../fragments/FuelFragment.kt` | The EV feature: 6 callbacks, percentage math, charging-state machine. |
| `mobile/.../fragments/SpeedFragment.kt` | Speed/gear/brake/low-fuel callbacks. |
| `mobile/.../fragments/CarInfoTabFragment.kt` | Static identity reads incl. `getProperty<String>` generic form. |
| `mobile/.../fragments/CarSensorsTabFragment.kt` | `getSensorList(TYPE_ALL)` enumeration. |
| `mobile/.../constants/Constant.kt` | `gearList`, `seatLocations`, `fuelDoorLocations`, unit constants, battery thresholds, the permission bundle. |
| `mobile/.../activities/MainActivity.kt` | Shared `CarPropertyManager` owner; **no** permission handling (assumes the splash gate passed); blocking connect; no reconnect after `onPause`. |
| `mobile/.../activities/SplashActivity.kt` | The permission gate: requests the bundle at animation end; **re-requests in a loop on any denial** (§1.1). |

### 1.1 Two verified defects this app ships with (fix in the port, never copy)

1. **Backgrounding kills it.** `MainActivity.onPause` calls `car.disconnect()` — and nothing ever
   reconnects: no `onResume` connect, no lifecycle listener. After one home-screen round trip,
   every fragment holds a manager from a disconnected `Car`; callbacks are dead and reads throw.
   Our adapter owns the connection lifecycle with reconnect (aaos-monitor's listener shape), and a
   background/resume device test proves it (§7).
2. **The splash gate strands the user.** `SplashActivity.onAnimationEnd` requests the bundle;
   `onRequestPermissionsResult` re-requests on any denial. A user who denies is stuck in a
   re-prompt loop; a user who picks "don't ask again" gets a silent no-op request → denied →
   re-request → and sits on the splash screen forever. The P1 mic-gate shape (PERMANENTLY_DENIED
   vs never-asked, surfaced to the user) is the correct alternative. Note this is the third
   distinct denial anti-pattern across the four apps: silent death (car-api-hello-world), silent
   permissive default (aaos-monitor), strand-forever gate (this app).

## 2. The EV telemetry signal set (exact wiring to copy)

`FuelFragment.registerCarPropertyCallback()` — six properties, with the rate each gets:

| Property | Rate in app | Meaning | Unit |
|---|---|---|---|
| `EV_BATTERY_LEVEL` | `SENSOR_RATE_FASTEST` | current charge | Wh |
| `INFO_EV_BATTERY_CAPACITY` | `SENSOR_RATE_NORMAL` | capacity when new | Wh |
| `RANGE_REMAINING` | `SENSOR_RATE_FASTEST` | range remaining | **m** (metres) |
| `EV_CHARGE_PORT_CONNECTED` | `SENSOR_RATE_FASTEST` | plugged in | bool |
| `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE` | `SENSOR_RATE_FASTEST` | charging rate | **mW** |
| `ENV_OUTSIDE_TEMPERATURE` | `SENSOR_RATE_FASTEST` | ambient | °C |

Plus `SpeedFragment`'s reads: `PERF_VEHICLE_SPEED` (m/s), `GEAR_SELECTION`, `PARKING_BRAKE_ON`,
`FUEL_LEVEL_LOW`, and `EV_CHARGE_PORT_CONNECTED` again (both fragments subscribe — a small smell;
our adapter subscribes once and shares).

Rate discipline note: every subscription in both fragments runs at `SENSOR_RATE_FASTEST` — speed,
gear, brake, low fuel, port state, all pinned at max — the opposite end of the spectrum from
aaos-monitor's tuned table (driving-state skill §4). Port the policy, not the habit.

Conversions actually used (their way — see the critique after):

```kotlin
battery%    = (EV_BATTERY_LEVEL × 100) / MAX_WH            // MAX_WH = 150000.000f HARDCODED
capacity    = INFO_EV_BATTERY_CAPACITY / WH_TO_KWH (1000)   // Wh → kWh
range       = RANGE_REMAINING / M_TO_MI (1609.344f)         // metres → miles (display)
chargeRate  = EV_BATTERY_INSTANTANEOUS_CHARGE_RATE / MW_TO_KW (1000)  // mW → kW
temperature = ENV_OUTSIDE_TEMPERATURE (already °C)
```

**Critique, and our fix:** `MAX_WH` hardcodes the Polestar 2's capacity as a compile-time
constant — the `INFO_EV_BATTERY_CAPACITY` callback runs *in the same file* and is never used as
the divisor. This is the app's central mistake and the easiest thing to do better: **capacity is a
runtime read, the hardcoded number is at most a named fallback** (aaos-monitor's
`MonitorDefaults` + retry-on-first-use pattern is the correct reference; see the
`aaos-driving-state` skill §3). Same principle as spec §8's open tolerance/band values: read from
config, never bake in.

Also note `calculateBatteryPercentage` produces a `Float` that the code immediately re-rounds
repeatedly and stores `batteryPercentageValue` as `Int` — thresholds
(`BATTERY_LOW_PERCENTAGE = 20`, `BATTERY_FULL_PERCENTAGE = 100`) then compare against the rounded
value. Keep thresholds as named config; compute on the unrounded value.

## 3. The substitution pattern (the genuinely portable idea)

`FuelFragment.isCharging(value: Boolean)` is a two-state UI machine driven by
`EV_CHARGE_PORT_CONNECTED`:

```
connected=true  → charging state; the odometer slot renders instantaneous charge rate
                  (a one-shot getFloatProperty right in the state transition, then kept fresh
                  by chargeRateCallback which only writes while isCharging)
connected=false → back to odometer slot; wasCharging latched → "Charging finished" toast
```

Three generalisable mechanics:

1. **Signal relevance is state-dependent.** While charging, charge rate is the live signal and
   odometer is static; otherwise the reverse. The *context engine* equivalent: which telemetry
   fields are worth spending context window on changes with vehicle state. Concretely for us: a
   relevance table (state → included signals) evaluated at context-assembly time — e.g. while
   charging, include charge rate + port state; while driving, speed + gear; while parked, odometer
   + efficiency. This reduces context tokens *and* reduces the model's chance of acting on stale
   numbers.
2. **Latched transition ("wasCharging")** — the edge (charging → not charging) carries
   information the level doesn't ("charging finished"). For our state model: derived edges on
   `VehicleState` (a charging-session boundary) are legitimate domain events; a single poll is not
   enough to see them.
3. **Don't copy the mechanics**: their one-shot `getFloatProperty` inside a state transition
   (blocking read on the UI thread), the UI-owned state machine (`wasCharging` living in a
   Fragment), and re-deriving state from UI fields (`checkBatteryStatus` reading
   `batteryPercentageValue`). Our version: state lives in the domain (`VehicleState`), edges are
   derived there, and the context engine consumes state — the adapter only reports.

## 4. Decode tables (reconcile the three apps into one)

`Constant.kt`'s tables — the full inventory:

```kotlin
gearList = {1→"N (Neutral)", 2→"R (Reverse)", 4→"P (Park)", 8→"D (Drive)",
            16→First, 64→Third, 128→Fourth, 256→Fifth, 512→Sixth,
            1024→Seventh, 2048→Eighth, 4096→Ninth}     // NOTE: 32 (Second) is MISSING
seatLocations = {0→unknown, 1→Row1 Left, 2→Row1 Center, 4→Row1 Right,
                 16→Row2 Left, 32→Row2 Center, 64→Row2 Right,
                 256→Row3 Left, 1024→Row3 Right}        // NOTE: 512 = Row3 Center missing
fuelDoorLocations = {1→Front Left, 2→Front right, 3→Rear right,
                     4→Rear left, 5→Front, 6→Rear}      // port-position enum, not bitmask
```

Cross-app reconciliation (this is the deliverable, per the agent file):

| Concept | AndroidAutomotive | aaos-monitor | CarToolForge |
|---|---|---|---|
| Gear | `gearList` map (has gaps: no 32) | `vehicleGearToGear()` — P/R/N, **else → D** (catch-all coercion!) | not covered |
| Seats | `seatLocations` map | `SEAT_ROW_1_LEFT/RIGHT` as HVAC areas | `Constants.AREA_DECODER_MAP` — complete, per-area-type, **validated against `AREA_ID_MASKS`** |
| Port location | `fuelDoorLocations` (6 values) | — | — |

**Build one decoder in this repo.** CarToolForge's `AREA_DECODER_MAP` + `AREA_ID_MASKS` pairing is
the strongest version (decoder and validator can never drift); extend it with the missing rows
(gear 32 = Second, seat 512 = Row 3 Center, port locations) and cite all three sources in the
table's KDoc. Then fix the *coercion* smells at the same time: aaos-monitor's `else -> Gear.D`
and AndroidAutomotive's implicit `gearList[unknown] == null → blank label` both violate our
closed-enum rule — an unknown gear value is a **rejection** (typed reason), never "assume Drive"
or a blank string. That single reconciliation fixes three apps' worth of enum discipline.

## 5. Static identity + sensor enumeration

- **Identity reads** (`CarInfoTabFragment`, read-once pattern):
  `getProperty<String>(INFO_MAKE, 0).value`, `INFO_MODEL`, `getIntProperty(INFO_MODEL_YEAR, 0)`,
  `INFO_DRIVER_SEAT` → `seatLocations`, `INFO_EV_PORT_LOCATION` → `fuelDoorLocations`. Static
  facts: read once on connect, cache in state; they never need a subscription. (The generic
  `getProperty<T>(...)` form with a String type is the modern CarPropertyManager API — same one
  CarToolForge wraps.)
- **Sensor enumeration** (`CarSensorsTabFragment`):
  `SensorManager.getSensorList(Sensor.TYPE_ALL)` — name, vendor, version, type, maximumRange,
  resolution, power, minDelay per sensor. Pure Android (not `android.car`), zero permission, and
  exactly what a diagnostics rung wants to dump in a failure report ("what does this image actually
  expose?"). Port as a debug/diagnostics capability, not user-facing state.
- **Their manifest** also shows the generic automotive app declaration
  (`com.google.android.gms.car.application` + `automotive_app_desc.xml` with a `notification`
  template) and `<uses-feature android.hardware.type.automotive required=true>` — the latter we
  already match.

## 6. Port map into this repo

```
:domain               VehicleState telemetry fields (battery level/capacity, range, charge rate,
                      charge-port state, outside temp, odometer, parking brake, low-fuel) — each
                      a contract-spec addition first; Gear as a complete closed enum incl.
                      rejection of unknowns; signal-relevance rules as pure data
:vehicle-integration  aaos/AaosVehicleAdapter.kt   the six EV reads + identity reads (once) +
                                                    conversions as named steps; subscribe-once,
                                                    share; STATUS_AVAILABLE gating (adopt from
                                                    aaos-monitor — this app has none)
                      aaos/FakeVehicleHardware.kt  EV scenarios: charging edge, low battery,
                                                    capacity-divisor fallback
                      MockVehicleAdapter.kt        parity
:agent                context assembly consumes state; the §3 relevance table lives here as
                      pure data — no property access in :agent, ever
:aaos-shell           presentation only
:testing              conversion suite; decode-table completeness test; charging-edge fixtures
```

## 7. Evaluation

Deterministic track:

- **Conversion suite** (one test per conversion, source unit in the name): Wh→% via *runtime*
  capacity (including the capacity-read-failed fallback path), Wh→kWh, m→display unit, mW→kW,
  m/s→km/h. Boundary values: 0 capacity (divisor guard — must not divide by zero; assert the
  fallback/failure path), `RANGE_REMAINING` in metres vs the miles constant (unit confusion is the
  likeliest real bug — test it explicitly), negative charge rate (discharging).
- **Decode-table completeness**: every value in the platform's full gear/seat/door/port ranges
  decodes to a non-empty label **or** produces a typed rejection — and specifically gear 32 and
  seat 512 (the gaps) decode correctly after reconciliation. No blank labels, no silent `else`.
- **Unknown-enum rejection**: gear value 5 (not a real VehicleGear) → typed rejection, not
  Drive, not blank.
- **Substitution/relevance logic**: state×signal table asserted — charging state includes
  charge-rate in the relevance set and excludes odometer; parked does the reverse. Pure data test.
- **Edge detection**: FakeVehicleHardware sequence port-connected → port-disconnected produces
  exactly one "charging finished" edge event; a double-connect does not produce a second edge.
- **Identity caching**: identity reads happen once per connection; a second read does not re-issue
  a property get (mock-verify).

SLM/agent-quality track (separate): whether the *assembled context* (relevance-filtered fields)
improves answer quality vs an unfiltered dump belongs to the Phase 0.6 evaluation datasets —
e.g. "battery questions answered from relevant fields only". Never in the deterministic suite.

On-device: Polestar 2 emulator is their home turf but ours is the standard AOSP automotive image —
verify `INFO_EV_BATTERY_CAPACITY`, `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE`, and
`EV_CHARGE_PORT_CONNECTED` exist on our image via `get-carpropertyconfig` (aaos-monitor's harness)
before writing fixtures; the EV emulator images expose them, the plain `aosp_car` image may not.
Absence on an image is exactly the CAPABILITY_ABSENT reason from the permission-tiers skill.
Lifecycle proof: background the app (home) and return — reads and callbacks must survive the
cycle. This app fails that test by construction (§1.1); our adapter's reconnect is tested, not
assumed.

## 8. Testing

- JVM unit tests for conversions, thresholds, relevance table, and decode tables (pure logic —
  no Android).
- Robolectric in `:vehicle-integration` for the callback wiring (craft `CarPropertyValue`s,
  assert state transitions), adopting aaos-monitor's STATUS_AVAILABLE discipline which this app
  lacks.
- Fake-first: `FakeVehicleHardware` scenarios for every EV state — charging, low battery (<20),
  capacity fallback — because the mock rung is what the deterministic core proves against.
- Their own test files are template `ExampleUnitTest.kt` stubs — nothing to learn there; the
  benchmark component's `Benchmark.kt` is likewise out of scope.

## 9. Field checklist

1. Telemetry = context input via `VehicleState`; never a tool; never agent-invoked (ADR-008).
2. New `VehicleState` fields = contract-spec change first; `schemaVersion`; closed enums reject.
3. Capacity/divisors read at runtime; hardcoded constants demoted to named fallbacks with a
   documented provenance.
4. One decoder table for gear/seat/door/port across all three apps' sources, validated against
   its bitmask set (CarToolForge pattern); unknowns rejected, never coerced or blanked.
5. Conversions named, unit-labelled, tested; thresholds named config.
6. Subscribe once per property; share across consumers; STATUS_AVAILABLE gate on events.
7. State lives in `:domain`; edges derived there; UI never owns state machines.
8. Connection lifecycle owned by the adapter — listener-based connect, reconnect after
   backgrounding — proven by a background/resume device test (this app fails that cycle).
9. Relevance table is pure data in `:agent`; context assembly consumes it.
10. `android.car` imports only in `:vehicle-integration`.
11. Guardian pass before "done"; ADR for the state widening; confirm the current rung first —
    telemetry breadth is an unscheduled, ACR-gated extension — P6 landed memory writers,
    not telemetry.
