---
name: aaos-property-bridge
description: Deep reference for porting CarToolForge's vehicle-property access layer into the AAOS AI platform — the YAML allowlist pipeline (parse → validate → codegen), runtime CarPropertyConfig capability discovery, the compatibility gate, area-id profiles and decoders, typed result envelopes, the App Functions service surface, Robolectric test strategy, and the freeze/ACR gates each piece must pass. Use when implementing capability discovery, allowlist gating, property get/set paths in :vehicle-integration, or writing tests for any of these. Complements the aaos-property-bridge agent (which decides what to build); this skill carries the how.
---

# aaos-property-bridge — CarToolForge port, in depth

You are porting a **vehicle-property access layer** from CarToolForge
(`other apps/CarToolForge`, MIT) into this frozen-architecture platform. The agent file
(`port-agents/aaos-property-bridge.md`) owns *what* and *why*; this skill owns *how*, with the
depth to actually do it. Read this fully before writing code; cite source lines when you report.

---

## 1. Source architecture (what CarToolForge actually is)

CarToolForge is a privileged AAOS app that makes the entire (allowlisted) `CarPropertyManager`
surface callable by an LLM through Android's **App Functions** framework. Layer by layer:

```
LLM agent (external, e.g. Assistant)
    │  App Functions framework (BIND_APP_FUNCTION_SERVICE)
    ▼
BaseCarPropertyFunctionsService          AppFunctionService entry point; 17 @AppFunction methods
    │  delegates
    ▼
CarPropertyRepository                    ALL the real logic: discovery, gate, typed get/set
    │  uses
    ├── VehiclePropertyConfig            GENERATED at build time from config/vehicle_properties.yaml
    ├── Constants                        area masks, decoder maps, enum→string tables
    └── CarPropertyManager               the actual car API
    ▼
data/CarPropertyProfile, AreaIdProfile,  @Serializable JSON shapes crossing the agent boundary
     PropertyValueResult, PropertyActionResult
```

Key files, with the role each plays:

| File | Role |
|---|---|
| `config/vehicle_properties.yaml` | The **allowlist** — name, optional `id`, `categories`, `description`. Data, not code. |
| `buildSrc/.../VehiclePropertyConfigGenerator.kt` | YAML → validated Kotlin source code generator (KotlinPoet + SnakeYAML). This is the load-bearing piece most people miss. |
| `app/.../property/CarPropertyRepository.kt` | Discovery (`getPropertyList`), compatibility gate, typed get/set, availability checks. ~370 lines. |
| `app/.../property/Constants.kt` | `SUPPORTED_ACCESS_TYPE_MAP`, `SUPPORTED_CHANGE_MODE_MAP`, `SUPPORTED_DATA_TYPE_MAP`, `AREA_ID_MASKS`, `AREA_DECODER_MAP`. |
| `app/.../property/data/*.kt` | The four `@Serializable` boundary shapes. |
| `app/.../property/CarPropertyApi.kt` | 17 `@AppFunctionSchemaDefinition` interfaces (get/set × 8 types + getPropertyList). |
| `app/.../property/BaseCarPropertyFunctionsService.kt` | `@AppFunctionServiceEntryPoint` abstract service; KDoc-driven descriptions; `@AppFunctionStringValueConstraint(enumValues=[...])` on the category param. |
| `app/src/test/.../CarPropertyRepositoryTest.kt` | Robolectric + Mockito: the testing strategy for all of the above. |
| `CarLibSystemPackage/` | Stub `android.car` classes (VehicleAreaDoor/Mirror/Window) so Gradle builds compile without a platform jar. |
| `integration/cartoolforge/` | AOSP prebuilt integration: `Android.bp`, privapp-permissions, default-permissions, sysconfig, `PRODUCT_PACKAGES += CarToolForgePrebuilt`. |

### 1.1 The allowlist pipeline (the most portable idea)

The allowlist never exists as runtime data — it is **compiled**:

```
config/vehicle_properties.yaml
   │  SnakeYAML parse
   ▼
parseYaml()                              buildSrc/.../VehiclePropertyConfigGenerator.kt
   │  validates, fail-fast on:
   │   • missing top-level 'properties' key
   │   • duplicate property NAMES
   │   • duplicate property IDs
   │   • an id supplied for a SYSTEM property (0x10000000 group bit → "Use the name only")
   │   • missing/empty name, categories, description
   │   • categories outside the closed VALID_CATEGORIES set
   ▼
buildFileSpec() / buildPropertyMap()     KotlinPoet
   │  emits VehiclePropertyConfig.kt:
   │    object VehiclePropertyConfig {
   │      data class Property(name, categories, description, id)
   │      val allowedProperties: Map<Int, Property>   // key = id, resolved via VehiclePropertyIds.X
   │    }
   ▼
app module compiles against the generated source
```

Why this matters for our port: **the allowlist boundary is enforced at compile time, by a generator
with its own unit-test suite** (`buildSrc/src/test/.../VehiclePropertyConfigGeneratorTest.kt`, 11
tests, every validation rule asserted including exact exception messages). A typo in YAML cannot
ship. Compare with a runtime-parsed allowlist, where a typo means a silently smaller capability set.

One generated-shape detail that matters downstream: the map is **keyed by id**, and for system
properties the key is emitted as the compile-time expression `VehiclePropertyIds.${name}` — only
vendor entries emit a literal id. The repository then derives its name→id lookup from the map's
*values* (`propertyIdByName = allowedProperties.values.associate { it.name to it.id }`), so there is
exactly one source of truth — no second hand-maintained name table to drift.

The generator test names are worth reading as a spec: duplicate names/ids rejected, system-property
ids rejected with the group-bit check (`it and 0xf0000000 == 0x10000000`), invalid categories
rejected against the closed set, blank descriptions rejected, missing `properties` key rejected.

**Port shape:** a Gradle task in this repo's buildSrc that reads a checked-in
`vehicle_properties.yaml` and emits a `VehicleCapabilityCatalog` source file into
`:vehicle-integration`, with the same validation rules and their own tests. The YAML becomes the
human-reviewable ACR artifact; the generated Kotlin becomes the fail-closed boundary.

### 1.2 The allowlist contents (what is in it, for the ACR conversation)

~50 properties (49 unique names) across 6 categories. Complete inventory by category:

- **BODY_CONTROL**: `CABIN_LIGHTS_SWITCH`, `DOOR_LOCK`, `DOOR_POS`, `FUEL_DOOR_OPEN`,
  `GLOVE_BOX_DOOR_POS`, `GLOVE_BOX_LOCKED`, `MIRROR_AUTO_FOLD_ENABLED`, `MIRROR_FOLD`,
  `READING_LIGHTS_SWITCH`, `SEAT_FORE_AFT_POS`, `SEAT_HEIGHT_POS`, `WINDOW_LOCK`, `WINDOW_POS`
- **ENERGY_MANAGEMENT**: `EV_BATTERY_LEVEL`, `EV_CURRENT_BATTERY_CAPACITY`,
  `EV_CHARGE_PERCENT_LIMIT`, `EV_CHARGE_PORT_OPEN`, `EV_CHARGE_TIME_REMAINING`, `FUEL_DOOR_OPEN`,
  `FUEL_LEVEL`, `FUEL_LEVEL_LOW`, `RANGE_REMAINING`
- **HVAC_SYSTEM**: `HVAC_AC_ON`, `HVAC_AUTO_ON`, `HVAC_DEFROSTER`, `ENV_OUTSIDE_TEMPERATURE`,
  `HVAC_FAN_DIRECTION`,
  `HVAC_FAN_SPEED`, `HVAC_POWER_ON`, `HVAC_RECIRC_ON`, `HVAC_SEAT_TEMPERATURE`,
  `HVAC_SEAT_VENTILATION`, `HVAC_SIDE_MIRROR_HEAT`, `HVAC_STEERING_WHEEL_HEAT`,
  `HVAC_TEMPERATURE_CURRENT`, `HVAC_TEMPERATURE_SET`
- **CHASSIS_AND_DYNAMICS**: `PARKING_BRAKE_ON`, `PERF_VEHICLE_SPEED`, `TIRE_PRESSURE`
- **LIGHTING_SYSTEM**: `FOG_LIGHTS_SWITCH` (front/rear), `HAZARD_LIGHTS_SWITCH`,
  `HEADLIGHTS_SWITCH`, `CABIN/READING_LIGHTS_SWITCH`
- **VEHICLE_INFO**: `INFO_DRIVER_SEAT`, `INFO_EV_BATTERY_CAPACITY`, `INFO_FUEL_CAPACITY`,
  `INFO_FUEL_TYPE` (with the full 12-value fuel enum in its description), `INFO_MAKE`,
  `INFO_MODEL`, `INFO_MODEL_YEAR`

Categories form a closed enum: `BODY_CONTROL`, `HVAC_SYSTEM`, `ENERGY_MANAGEMENT`,
`CHASSIS_AND_DYNAMICS`, `LIGHTING_SYSTEM`, `VEHICLE_INFO`, plus the synthetic
`ALL_CATEGORIES` query value.

**Descriptions are part of the safety story.** Enum-valued properties carry their value tables in
the description (`FOG_LIGHTS_SWITCH: 0 (OFF) / 1 (ON) / 2 (DAYTIME_RUNNING) / 256 (AUTOMATIC)`).
The description is what the model reads to decide what to send — a wrong description is a wrong
command. Treat description edits with the same review weight as code.

**This inventory is an ACR input, not a porting list.** Several entries (door locks/pos, window
pos/lock, glove box, lights switches) are outside our MVP catalog and per ADR-008 nothing
safety-critical may ever become a tool. The ACR conversation picks a subset; the skill does not.

### 1.3 Runtime discovery (`getPropertyList`)

```kotlin
fun getPropertyList(category: String?): String {
    val allowedPropertyIds = /* allowlist keys, or filtered by category */
    val configs = carPropertyManager.getPropertyList(allowedPropertyIds)
    val profiles = configs.mapNotNull { config ->
        if (verifyPropertyConfigCompatibility(config)) toCarPropertyProfile(config) else null  // skip+warn
    }
    return Json.encodeToString(profiles)
}
```

The flow: **allowlist ∩ image support** — intersect the YAML ids with what
`CarPropertyManager.getPropertyList()` reports as actually present on *this vehicle*, then run each
surviving config through the compatibility gate, then project to profiles.

`toCarPropertyProfile()` maps each `CarPropertyConfig<*>` to:

```kotlin
CarPropertyProfile(
    propertyName,              // from allowlist (not from the raw config)
    propertyDescription,       // from allowlist — the human/LLM-facing contract
    access,                    // ReadOnly | WriteOnly | ReadWrite
    dataType,                  // String | Boolean | Integer | Long | Float | IntArray | LongArray | FloatArray
    changeMode,                // Static | OnChange | Continuous
    areaIdProfiles,            // one per AreaIdConfig, see below
)
```

### 1.4 The compatibility gate (fail-closed with a reason)

`verifyPropertyConfigCompatibility(config)` checks five things, logging and rejecting on failure:

1. `verifyAccessValue` — access ∈ `SUPPORTED_ACCESS_TYPE_MAP`
2. `verifyAreaTypeValue` — area type ∈ `SUPPORTED_AREA_TYPES` (global, window, seat, door, mirror,
   wheel — **vendor area type is deliberately unsupported**)
3. `verifyChangeMode` — change mode ∈ `SUPPORTED_CHANGE_MODE_MAP`
4. `verifyDataType` — property type ∈ `SUPPORTED_DATA_TYPE_MAP` (BYTES and MIXED deliberately
   unsupported)
5. `verifyAreaId(areaType, areaId)` per area id — global must be `0`; zoned must satisfy
   `areaId != 0 && (areaId and mask.inv()) == 0` against that area type's full-bitmask

Their gate returns `Boolean` and the caller logs a `Log.w`. **Our version must return a reason**
(`Skipped(propertyName, reason)`), because a denial without a reason is unauditable — see
`port-agents/aaos-property-bridge.md` "What you must NOT take". The *check set* is exactly right;
the *reporting* is what we upgrade.

Note the `strongThrow()` convention: internal invariants (unsupported area type in a decoder, etc.)
throw a plain `Error` with the comment "Do not propagate the error to the client side" — i.e. a
*platform integration bug*, distinct from a *user-input error* (`AppFunctionInvalidArgumentException`).
Keep that two-tier error distinction in the port: malformed input from the model → typed domain
error; impossible state in our own code → crash loudly in development.

### 1.5 Area-id profiles and decoders

`AreaIdProfile(areaId, areaIdDescription, minValue, maxValue, supportedEnumValues)` — note
`minValue`/`maxValue` are **`String?`** and `supportedEnumValues` is `List<Long>`: the underlying
`AreaIdConfig` values are `Number`-typed, so they serialize as strings to avoid losing precision.
Per-area bounds are what make validation real: `HVAC_TEMPERATURE_SET` differs between zones.

`buildAreaDescription()` decodes a bitmask by iterating `AREA_DECODER_MAP[areaType]`, keeping flags
where `(areaId and flag) != 0`, joining their names: `areaId = SEAT_ROW_1_LEFT | SEAT_ROW_1_RIGHT`
→ "This 'areaId' value targets the vehicle property for first row left seat, first row right seat."
Unhandled ids `strongThrow`. Global → "Use this 'areaId' value to apply the property to the entire
vehicle."

`Constants.AREA_ID_MASKS` defines the full bitmask per area type (all windows / all seats / all
doors incl. hood and trunk / all mirrors / all wheels) — this is also the *validation* mask for
rule 5 above, so decoder and validator can never drift apart. That is the design detail to keep.

### 1.6 Typed get/set and the result envelopes

Every get flows through one inline helper:

```kotlin
private inline fun <reified T> getProperty(propertyName, areaId, block): String {
    val propertyId = getPropertyIdIfAvailable(propertyName, areaId)   // allowlist + availability
    val value = block(propertyId, areaId)
    return Json.encodeToString(PropertyValueResult(propertyName, areaId, value))
}
```

`getPropertyIdIfAvailable` throws `AppFunctionInvalidArgumentException("Property 'X' does not exist
or is not authorized")` when the name is not in the allowlist — the fail-closed boundary in one
line — and additionally checks `carPropertyManager.isPropertyAvailable(propertyId, areaId)` before
any access.

Every set flows through `setProperty`, which try/catches and returns
`PropertyActionResult(propertyName, areaId, result = "success" | e.message ?: "Unknown error")`.
**The shape is right; the stringly-typed status is wrong for us** — map exceptions to our
closed-enum `VehicleError` kinds instead (see §3).

Typed accessors: get/set × String, Boolean, Int, IntArray, Long, LongArray, Float, FloatArray.
`getStringProperty` unwraps `getProperty(String::class.java, ...)?.value?.toString() ?: ""`;
array setters wrap `v.toTypedArray()` into `setProperty(Array<T>::class.java, ...)`.

**Get/set availability asymmetry (port note).** Gets resolve through
`getPropertyIdIfAvailable(propertyName, areaId)` — allowlist **and** `isPropertyAvailable(pid, aid)`.
Sets call `getPropertyIdIfAvailable(propertyName)` *without* the areaId, so the availability gate is
skipped and an unavailable set surfaces as the platform's own raw exception message inside
`PropertyActionResult`. Don't cargo-cult the asymmetry: our command lifecycle already owns set-side
staleness (`Stale required state → REFRESH / DENY`, spec §13.1), so the port checks availability on
both paths and lets the lifecycle produce the typed reason.

---

## 2. App Functions integration (understand, adopt only via ACR)

The service surface that makes this agent-callable:

```kotlin
@AppFunctionServiceEntryPoint(
    serviceName = "CarPropertyFunctionsService",
    appFunctionXmlFileName = "car_property_functions_service",
)
abstract class BaseCarPropertyFunctionsService : AppFunctionService(), GetPropertyList, GetStringProperty, ...
```

- `CarPropertyApi.kt` pins each function as `@AppFunctionSchemaDefinition(name, version = 1,
  category = "car-property-full")` on an interface — the schema is *declarative and versioned*,
  which is conceptually identical to our `schemaVersion` rule (contract spec §0).
- KDoc on each `@AppFunction(isDescribedByKDoc = true)` method **is** the model-facing
  documentation — the framework ships the doc text to the agent.
- `@AppFunctionStringValueConstraint(enumValues = [...])` closes the category parameter at the
  framework boundary — their expression of our closed-enum rule.
- Manifest wires the service with `android:permission="android.permission.BIND_APP_FUNCTION_SERVICE"`,
  the `android.app.appfunctions.app_metadata` resource (`app_metadata.xml` — the app-level
  description the model reads), and `<uses-feature android:name="android.hardware.type.automotive"
  android:required="true"/>`. Two `<property>` entries register the schema side:
  `android.app.appfunctions.schema = app_functions_schema.xsd` and
  `android.app.appfunctions.v2 = car_property_functions_service.xml` (the XML the entry-point
  annotation names).

Adopting App Functions as *our* seam is ACR-level (new cross-process surface). Even if we do not,
three ideas transfer directly: versioned declarative schemas, KDoc-as-model-docs, framework-level
enum constraints.

Their known limitations (from README — read as design boundaries, all documented deliberately):
no area-level access control (`AreaIdConfig.getAccess`), no *dynamic* min/max
(`getMinMaxSupportedValue` — the state-aware, manager-level range that aaos-monitor reads for its
HVAC bounds; the *static* per-area `AreaIdConfig` min/max **is** exposed in the profiles, §1.5 —
different levels, not a contradiction), no BYTES/MIXED types, no vendor area type. Also: good results need
strong reasoning models (>20B); the [CarTool-Instruct dataset](https://huggingface.co/datasets/autoharness/CarTool-Instruct)
exists for fine-tuning smaller models — relevant to our SLM rungs, as an evaluation resource.

**Connection readiness (the prerequisite nobody ports).** `CarPropertyRepository` is only constructed
once the car service connects: `CarToolApplication` holds `@Volatile var carPropertyRepository:
CarPropertyRepository? = null`, set in the lifecycle listener's `ready=true` branch and **nulled
again on `ready=false`**, using `CAR_WAIT_TIMEOUT_WAIT_FOREVER` (fine for an application-scoped
singleton; our shell's `DO_NOT_WAIT` choice and the contrast are in the `aaos-driving-state` skill
§3). The service boundary then fails explicitly — `?: throw IllegalStateException("CarPropertyRepository
is not initialized yet (Car service connection pending)")`. Capability discovery is therefore
**connection-gated by design**, and the failure is a typed, message-carrying exception, not a hang.
Our port: discovery runs only on a connected adapter; before that, the capability set is
"not yet known" — not "empty".

---

## 3. Port map into this repo

```
buildSrc (new task)     vehicle_properties.yaml → generated catalog source; validation + tests
                        ported from VehiclePropertyConfigGenerator (+ its 13-test suite)
:domain                 CapabilityProfile shapes (closed enums: Access, DataType, ChangeMode,
                        AreaType), AreaProfile, the *reason-carrying* rejection type. Pure Kotlin,
                        schemaVersion, no android.car — bitmasks and raw ids stop here.
:vehicle-integration    AaosCapabilityCatalog (discovery: allowlist ∩ image, gate with reasons,
                        area profiles); AaosVehicleAdapter get/set paths (allowlist check →
                        availability check → typed access → domain result); MockVehicleAdapter in
                        parity (mock the *catalog*, not just the values)
:tooling                NOTHING new without an ACR — spec §3.1's eight tools are frozen
:testing                Robolectric fixtures for the catalog; the generated-catalog unit tests
```

Rule of thumb: **CarToolForge's `CarPropertyProfile` ≈ our `VehicleCapability`** — compare field by
field against the contract spec before writing anything, and raise spec gaps as spec changes, not
as new invented fields.

Closed-enum mapping table (theirs → ours; *ours must reject unknowns, never coerce*):

| CarToolForge string | Our closed enum |
|---|---|
| `"ReadOnly" / "WriteOnly" / "ReadWrite"` | `CapabilityAccess` |
| `"Static" / "OnChange" / "Continuous"` | `CapabilityChangeMode` |
| `"Boolean" / "Float" / "Integer" / "Long" / "String" / "IntArray" / "LongArray" / "FloatArray"` | `CapabilityDataType` |
| `PropertyActionResult.result: String` | `VehicleError` kinds — **not** a string |

---

## 4. Evaluation

Discovery is deterministic — evaluate it deterministically; this is not SLM-quality work.

- **Catalog completeness**: on a known image, the discovered profile set must exactly equal
  (allowlist ∩ image-supported). A property in the allowlist but absent from the catalog proves the
  gate rejected it — the *reason* must name which of the five checks failed.
- **Discovery ≠ availability (two-stage gate).** `getPropertyList` proves *support*; only the
  get/set path checks `isPropertyAvailable` — their own `HVAC_POWER_ON` description warns of exactly
  this ("When set to false, other related HVAC properties ... may become unavailable"). Evaluate the
  pair distinctly: a property can be discovered-but-unavailable, and the two states must surface as
  two different things to the agent (capability exists; command fails with an UNAVAILABLE-style
  reason), never collapsed into one.
- **Gate rejection table**: for each of the five checks, one crafted config that fails it, asserted
  to produce the specific rejection reason. Port the spirit of `VehiclePropertyConfigGeneratorTest`:
  exact messages, every rule.
- **Decoder round-trip**: every area id constructible from `AREA_ID_MASKS` decodes to a non-blank
  description; unknown ids produce the typed failure, never a blank string.
- **Envelope round-trip**: get/set results serialize and deserialize with stable field names;
  `schemaVersion` present.
- **Denial paths on-device** (connected rung): property not in allowlist → unauthorized denial;
  property in allowlist but not on image → absent denial; `isPropertyAvailable=false` →
  unavailable denial. Three distinct outcomes, three distinct reasons. The ADR-038-measured
  `DENIED` on the emulator image is the live example to reproduce.
- **SLM-side (separate track!)**: if/when the agent consumes the catalog JSON, evaluation belongs to
  the Phase 0.6 agent-quality track — can the model pick the right property/areaId from the
  catalog? CarTool-Instruct is the ready-made corpus for building that eval set. Never mix these
  into the deterministic suite.

## 5. Testing (their strategy, adapted)

`CarPropertyRepositoryTest` is Robolectric (`@Config(sdk = [BAKLAVA])`) + Mockito-Kotlin against a
mocked `CarPropertyManager` — no device needed:

- `mockConfig(propertyId, access, propertyType, changeMode, areaType, areaIdConfigs)` and
  `mockAreaIdConfig(areaId, min, max, enumValues)` helpers build `CarPropertyConfig`/`AreaIdConfig`
  fakes; the whole matrix (access × type × change-mode × area-type) is exercised JVM-side.
- Assertions cover: compatible configs serialized with exact JSON shapes; incompatible ones
  **skipped without throwing** (`verify(carPropertyManager, never())` style checks on the paths that
  must not run); error messages exact.

Adapt to this repo's conventions: Robolectric goes in the module that imports `android.car`
(`:vehicle-integration`), while pure catalog/decoder logic (once the domain shapes exist) tests as
plain JVM unit tests in `:domain`/`:testing` per the frozen test architecture (Phase 0.2 Part 26).
The generator (buildSrc) keeps its own unit tests, exactly as theirs do.

Device-level (only when the emulator rung is active): `adb shell cmd car_service get-carpropertyconfig
TIRE_PRESSURE` / `get-property-value HVAC_TEMPERATURE_SET 0x1` / `dumpsys car_service --services
CarPropertyService` — from aaos-monitor's harness — give the ground truth to assert discovery
against. Host operational notes (API-35 emulator, boot time, 1408×620 dp window geometry, PATH
export, RAM discipline) live in the `aaos-driving-state` skill §6 — same device, same discipline;
don't duplicate them here.

## 6. Field checklist (run before every report)

1. Read the contract spec §3.1 / §8 before naming anything; every boundary object carries
   `schemaVersion: Int`; closed enums reject unknowns.
2. No new tool catalog entries; no safety-critical surface, ever (ADR-008).
3. `android.car` imports only inside `:vehicle-integration`; `:domain` stays dependency-free.
4. Every allowlist change = ACR with the config/README three-question gate answered
   (safe operation? privacy? permission declared?).
5. Generated code is checked in or deterministically reproducible; the generator has tests.
6. Name→id resolution derives from the generated map — one source of truth; no second
   hand-maintained name table.
7. Rejections carry reasons; nothing is silently skipped or coerced; discovery (supported) and
   availability (usable now) surface as two distinct states.
8. MockVehicleAdapter stays in parity with every AAOS-side capability.
9. Guardian pass on the diff before calling it done; ADR if anything here widened a boundary.
