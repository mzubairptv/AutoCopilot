# ADR-062: Port-ladder rung 1 — driving-state awareness: a closed three-valued UxMode, read from the platform's UX restrictions

> **Amended by [ADR-099](ADR-099-acr-h1-head-unit-target.md) (ACR-H1, accepted by the user 2026-10-22):** "never inferred from speed"
> keeps holding for every adapter that HAS a platform driving-state service. The one exception is the head unit's
> OBD-II adapter, which has none: there, a fresh speed reading of 0 held for 5 s is PARKED, any fresh non-zero
> reading is DRIVING, and anything it cannot see is UNKNOWN.

- **Status:** Accepted (2026-09-27). **Rung 1 of the sibling-app port ladder** (merge-day
  order 1 in `../other apps/port-agents/README.md`; this is the first port rung to land — the
  companion record `MERGE_DAY_ACR_BLOCKERS.md` still holds orders 2–4 behind the five parked
  ACRs).
- **Introduced by:** ADR-054 D3's own sentence — *"no driving-state UX mode (merge-day order 1
  rides on this binding with its own record when it lands)"* — plus the order-1 gate in the
  port README (`aaos-driving-state` agent): a **closed, three-valued, fail-closed** driving
  state through the contract spec, with the source defect named: aaos-monitor's
  `MonitorRepositoryImpl` wires the UX listener as `uxm?.let { registerUxListener(it) }`, so a
  null manager silently leaves `MonitorData.mode` at its default `PARKING` — **absence reads
  as a parked car**. P10 (ADR-054 D2) made the speed read real; this rung makes the *mode*
  real, and makes that failure mode structurally impossible here.
- **Needs an ACR — and it was accepted (2026-09-27).** An additive contract change, chosen by
  the user in three parts: (1) a closed `UxMode { DRIVING, PARKED, UNKNOWN }` in `:domain`;
  (2) an additive `VehicleAdapter.drivingState() : UxMode`; (3) an additive
  `DrivingContext.uxMode : UxMode? = null` (spec §9). All three are additions — no field
  renamed, removed, or re-typed; no wire object gains a shape it did not have; closed-enum
  parsing rejects unknown values rather than coercing them (spec §0). The spec carries the
  accepted text at §9 line 418, §12 lines 516 and 519. `UxMode.UNKNOWN` is the restrictive
  member; `PARKED` is reachable only from an explicit
  `isRequiresDistractionOptimization == false`.
- **Amends:** ADR-054 D2/D3 (the driving context gains its mode half; the record's honesty
  that `gear` stays `null` is unchanged — this rung adds no gear source).

## Decisions

### D1 — Three-valued, fail-closed, and never inferred

`UxMode { DRIVING, PARKED, UNKNOWN }` is a closed enum in `:domain`
(`domain/.../UxMode.kt`); wire parsing equals the member names and rejects everything else
(`WireTest.uxModeRejectsUnknown`, including the source app's `PARKING` spelling). The
conversion is one function:

```
manager null / provider threw / read threw / restrictions null  → UNKNOWN
restrictions.isRequiresDistractionOptimization() == true        → DRIVING
restrictions.isRequiresDistractionOptimization() == false       → PARKED
```

The mode is **never** derived from gear or speed: the platform's own `CarDrivingStateService`
already owns that derivation (its README documents PARKED = gear PARK; MOVING = gear ≠ PARK
and speed > 0 **or speed unavailable** — the platform is fail-closed there, and a second
source of truth here would silently disagree with it). This binding CONSUMES the platform's
answer. The guard test is explicit: every failure path must answer UNKNOWN and must not equal
PARKED (`AaosUxModeBindingTest.the UNKNOWN guard`).

### D2 — The port member carries a default body; the AAOS binding is per-call and non-throwing

`VehicleAdapter.drivingState(): UxMode = UxMode.UNKNOWN` is additive **with a default body**,
so every implementer and test double that predates the rung keeps compiling — and keeps the
fail-closed reading (absence is not a parked car). The AAOS rung overrides it through
`AaosUxModeBinding(managerProvider)`:

- the manager arrives from a new `AaosCarConnection.openUxRestrictionsManager()` —
  deliberately **nullable and non-throwing** (every failure → null), because a UX-restrictions
  failure must degrade the driving state, never break a property read;
- `AaosVehicleAdapter` gains a trailing `uxManagerProvider` constructor parameter with a
  default of `{ null }` (appended so every pre-rung positional call site compiles unchanged);
- the factory wires `{ AaosCarConnection(context).openUxRestrictionsManager() }` — the same
  per-operation resolution pattern as `managerProvider`;
- the mock is scriptable (`scriptDrivingState`), defaulting to UNKNOWN.

The build-time-only `android.car` stubs gain `CarUxRestrictions`,
`CarUxRestrictionsManager` (bodies throw; `CarStubsHygieneTest` pins it) and the
`CAR_UX_RESTRICTION_SERVICE` constant on `Car` — and the constant's ORIGINAL value was
**wrong**, caught by the rung's own device proof: `"car_ux_restriction_service"`, an
AOSP-recollection error whose provenance comment claimed it was verified. Kotlin inlines
`static final` Strings, so the wrong value resolves to a null manager at the call site and
every path maps that to UNKNOWN — the correct fail-closed answer, which is exactly why no
JVM test could find it. The image's own `/system/framework/android.car.jar` string table
settles the value: `"uxrestriction"` present, the old spelling absent (the same
`PROPERTY_SERVICE = "property"` rule that stub already recorded). Fixed; the KDoc now states
HOW it was verified, not just that someone believed it.

### D3 — The graph sources the mode independently of the speed capability

`AuroCopilotGraph.adapterDrivingContext()` previously returned an absent source whenever
`VEHICLE_SPEED` was not exposed. UX restrictions exist on every real CarService rung whether
or not the speed property is: the two reads are now independent, and each read's failure
erases only itself. A `DrivingContext` is produced when it has something to say — a real
speed, or a mode other than UNKNOWN; UNKNOWN with no speed yields an **absent** context (the
P10 answer), never a guessed value. When a context does exist its `uxMode` carries the
adapter's answer **verbatim, UNKNOWN included** — a consumer gating on it treats UNKNOWN as
the restrictive member. The prompt renderer shows the mode (`uxMode=driving|parked|unknown`,
lowercase; `unknown` for both `null` and UNKNOWN — the renderer never upgrades an absent
answer into "parked").

**Stated as owed, not silently claimed:** this is a **per-call read**, through the same lazy
manager resolution every other adapter read uses. The persistent listener binding
(`registerListener` with read-then-register, `ready=false` teardown) and the connection
lifecycle that makes a transition observable *without* a new read are the **screen rung's
prerequisite** — named here so the surface work does not discover it by surprise. The
per-call `Car.createCar` in `openUxRestrictionsManager` follows the module's existing
`open()` pattern; the connection-churn question belongs to the same owed listener work.

## Results

- JVM gate **1111 / 0 failures / 0 errors** from `./gradlew test --rerun-tasks` (baseline
  1095 + 16): `AaosUxModeBindingTest` (+8), `CarStubsHygieneTest` (+2 — the UX stubs throw;
  `openUxRestrictionsManager` returns null on the JVM), `MockVehicleAdapterTest` (+1 —
  default UNKNOWN, scriptable), `WireTest` (+1 — `UxMode` rejects `PARKING`/lowercase/`MOVING`/blank),
  `DrivingContextWiringTest` (+4 — known mode flows without speed; UNKNOWN+no-speed absent; a
  failed speed read does not erase a known mode; a context with speed carries UNKNOWN
  verbatim).
- `sh tools/verify-setup.sh` PASS.
- **On-device proof run (2026-09-27, `DrivingStateDeviceTest`, API-35 automotive AVD).** The
  run earned its keep on first execution: **every observation came back UNKNOWN**, and the
  investigation found the real defect recorded in D2 — the wrong `CAR_UX_RESTRICTION_SERVICE`
  value, verified against the image's own `android.car.jar` and fixed. Post-fix:
  - **passed — `the real CarService answers a stationary image with PARKED`**: through the
    `:domain` port only, the service name resolves on the image, the manager hands back the
    REAL restrictions object, and the conversion lands on PARKED (logcat
    `DEVICE_PROOF|driving-state on-image read: PARKED (service=uxrestriction …)`);
  - **assumption-skipped with the recorded reason — the two gear-transition tests**: this
    host's AVD is `ro.build.type=user`, where AOSP's `CarShellCommand` answers every
    state-changing command with `SecurityException: requires non-user build` (measured for
    `inject-vhal-event`, `set-property-value`, `enable-uxr`), so the gear stimulus cannot move
    `CarDrivingStateService` here. The tests skip WITH the probe output rather than assert
    what this image cannot deliver; on a userdebug AVD or a vehicle image they run in full.
    This is also the answer to ADR-062's earlier “service constant unverified” note: the
    constant is now verified BY THE IMAGE, and the transition half is what stays deferred.
- **Not claimed** — the drive/park TRANSITION proof on-device is deferred: the VHAL gear-only
  DRIVING stimulus (aaos-monitor's emulator shortcut) needs a non-user build image, and this
  host's AVD is a user build (measured, above); no listener binding /
  no transition observation between reads; **no behaviour gates on UxMode yet** — the mode
  reaches the `ContextPack` and the prompt, and the shell does not render or restrict anything
  by it (that is the first screen rung, and any driver-facing gating list is proposed through
  it, not improvised here); the mock parity scenario set does not yet include the
  device-injection sequence. No frozen boundary beyond the accepted additive ACR moved; no
  module edge or dependency set changed — `:domain` stays dependency-free and
  `:vehicle-integration` remains the only `android.car` importer.
