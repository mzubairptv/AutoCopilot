# ADR-094 — Host closures: the vehicle's property ids corrected against the platform, honest units, Urdu number words, and the recorded items that needed no device

> **Amended by ADR-095 (2026-10-22):** CAR_POWERTRAIN is NORMAL in AOSP's car-service manifest, not signature|privileged — gear and ignition are readable by a normal install. ADR-095 also reverts nothing else here.

**Date:** 2026-10-22
**Status:** ACCEPTED — implemented, gated, guardian **CLEAR TO PROCEED** (no ACR); guardian findings
fixed in a separate pass. Device proofs owed to the Firebase batch.
**Decision source:** the user's instruction "complete the features that do not require running on device"
(2026-10-22). This settles the ADR-089 items recorded "for the user to decide".
**Depends on:** ADR-070 (ACR-E), ADR-078, ADR-082, ADR-083, ADR-084, ADR-087, ADR-089, ADR-091,
ADR-092, ADR-093
**Amends:** ADR-078 D2, ADR-083 (odometer note), ADR-084 items 2 and 5 and D4 (each carries a note).

## Context

Every feature in `docs/FEATURES.md` is built. What remained without a device were the items earlier
ADRs recorded as "not fixed". Working through them turned up a larger defect: the vehicle bindings
read the wrong properties.

## Decisions

- **D1 — five property ids corrected (the main finding).**
  - **What was wrong.** `carStubs` `VehiclePropertyIds` held five ids that each named a different real
    property:

    | Constant | Old id | What the old id actually is | Correct id |
    |---|---|---|---|
    | `ENGINE_RPM` | 0x11400400 | GEAR_SELECTION | 0x11600305 (FLOAT) |
    | `FUEL_LEVEL` | 0x1140040F | ELECTRONIC_STABILITY_CONTROL_STATE | 0x11600307 (FLOAT, millilitres) |
    | `GEAR_SELECTION` | 0x11400330 | IMPACT_DETECTED | 0x11400400 |
    | `IGNITION_STATE` | 0x1140050D | HVAC_STEERING_WHEEL_HEAT | 0x11400409 |
    | `FUEL_LEVEL_LOW` | 0x11200305 | no property | 0x11200405 |

  - **How it was verified.** Against the platform's own `android.car.jar` for the API-35 image
    (`~/aaos-eval`; it defines IMPACT_DETECTED, an API-35 property) and against the VHAL id encoding.
  - **Root cause.** The 2026-10-03 pass matched `dumpsys` rows to the wrong names. Its "gear" with
    supported values [2…64] is IMPACT_DETECTED's location flags, and the "INT32 RPM" that CarService
    refused to read with a Float handle was the gear selector.
  - **Consequence on a real car until now:**
    - the RPM gauge showed gear codes;
    - fuel read the stability-control state;
    - `DrivingContext.gear` (ADR-084) came from impact flags.
  - **Permission tiers**, from the jar's `PropertyPermissionMapping` and the manifest's measured
    `dumpsys package` note:
    - RPM → CAR_ENGINE_DETAILED → **signature|privileged** (it was DANGEROUS);
    - gear and ignition → CAR_POWERTRAIN → **signature|privileged** (they were DANGEROUS);
    - fuel → CAR_ENERGY → dangerous.

    A debug-signed install now states these signals as not available to the app, instead of offering
    them and being refused. This closes ADR-082 DC-7.
  - **New binding:** `INFO_FUEL_CAPACITY` (CAR_INFO, already declared), read-only. It joins the ACR-E
    settled field list.
  - **New test:** `PlatformPropertyIdsTest` pins each bound id against the platform value and against
    its own type and area bits, plus every type and tier, plus non-grantability on a normal install.
    This closes ADR-082 DC-6.
- **D2 — a metric is stated in its own unit or not at all.**
  - **The rule.** If the source unit differs from the binding's, the metric is not offered and the
    read is refused, unless the binding names a conversion. Before this, the binding's unit was
    applied blindly: 31,000 mL of fuel would have shown as "31000 %", and an EV's watt-hours as "%".
  - **The one conversion is the vehicle's own amount over the vehicle's own capacity:**
    - FUEL_LEVEL mL ÷ INFO_FUEL_CAPACITY;
    - EV_BATTERY_LEVEL Wh ÷ INFO_EV_BATTERY_CAPACITY.

    This is AOSP's own definition, and ACR-E names the runtime capacity divisor.
  - **Why it is tagged VEHICLE, not DERIVED.** It is a ratio of two vehicle readings that defines the
    signal itself. Nothing is estimated, and DERIVED is reserved for the analytics engine's formulas.
  - **When it is refused, never clamped:** a capacity ≤ 0, NaN, or a level above 100.5 %. The
    0.5-point band is a constant here, not a verification tolerance.
  - **Capacity is not added to ADR-092's sensor map.** It is a static CAR_INFO (normal) read that is
    part of the fuel reading's own definition, and the reading is gated under its own id.
  - **One rule.** `EvUnits.batteryPercent` refuses the same way, replacing ADR-084 D4's clamp.
  - **Two EV bindings were dead.** They named capability ids the catalog does not have; fixed. The
    charge rate is "mW", not "%/s".
  - **Display:** Wh is shown as kWh, mW as kW.
  - **The EV card's status chip** said "Live" for every reading, even on a simulated build. It now uses
    `dataStatusOf(origin)` like every other surface.
- **D3 — Urdu and Roman-Urdu number words** (`TextNormalizer` v2).
  - **What folds.** 0–30 and the tens 40–70 and 90 fold to digits, covering every temperature
    (16–30) and fan speed.
  - **What is left out, because the words are also everyday words:**
    - دو / do (2): the verb in "kar do";
    - ایک / ek / aik (1): the article in "ایک بار";
    - نو / nau (9): "no" in Urdu script;
    - بیس (20): "bass";
    - اسی (80): "isi", the same;
    - سو (100): "so" / sleep;
    - bara, tera, saath, chay.
  - **Why the exclusions matter.** A folded digit is not cosmetic. ADR-093's grounding gate treats any
    number as a given value, so folding "ایک" would let an invented setpoint through. Missing a
    number only causes a clarifying question; inventing one would change the car.
  - **Matching** uses Unicode-aware boundaries, longest form first. Every word is on the native-review
    sheet, and none is native-reviewed.
  - **What is claimed.** The deterministic half of ADR-093's "اے سی بائیس پر کر دو" false refusal is
    closed. That the model then picks the temperature tool is **unmeasured** (MODEL BENCHMARK
    REQUIRED: re-run set 5 under v2).
- **D4 — activity log** (ADR-089 items).
  - **A late entry for a deleted driver is dropped.** A turn that ends after its driver was erased
    previously left a "No driver" entry. Mutation-checked.
  - **A shell test pins that every subject the graph records has a label.**
  - **The synchronous write stays.** Measured on this host: 8 ms p50 and 12 ms max for one sealed save
    into a full 1,000-entry log (≈200 KB), against 8–20 s model turns. Persist-before-show is kept.
    The device latency is still owed.
- **D5 — the OBD state is derived off the main thread** (ADR-091 item). It is computed on IO and
  published on Main, and only the newest request may publish (a generation counter).
  `refreshObdStateNow()` keeps the synchronous seam for the ACR-D device test.
- **D6 — an analytics denial is audited under its turn** (ADR-092 item). The gate takes a correlation
  id: the turn's on the rule leg, the tool call's on the tool path. It is carried by default
  interface methods and a thread-confined holder in the narrator, valid only while answering never
  suspends (stated in KDoc).
- **D7 — training data must fit the inference grammar** (ADR-093 / ADR-047 D3).
  `01-dataset-prep.ipynb` drops and counts targets that grammar iteration 4 cannot emit. Its
  `len(TOOLS) == 8` assertion contradicted the nine-tool contract and stopped the notebook; its own
  verifier was **failing** and now passes.
- **D8 — range and fuel-level trends.** The narrator's trend words select RANGE_REMAINING and
  FUEL_LEVEL (ADR-082 item). "tel"/"تیل" is excluded because it also means engine oil.

## Guardian (2026-10-22): CLEAR TO PROCEED, no ACR

**Fixed in a separate pass:**
- DC-1, the ek/ایک/نو/بیس fold weakening ADR-093's gate (now excluded, with tests);
- the stale stub comments (the ids-move rule, "CONFIRMED PRESENT", the odometer/DOUBLE claim);
- the amendment notes on ADR-078, 083 and 084;
- the EvUnits clamp aligned to refusal;
- OBD publish ordering;
- "tel" excluded;
- the ThreadLocal warning.

**Recorded, for the user (an ACR is required, so not done here):**
- **Manifest gaps.** `ENV_OUTSIDE_TEMPERATURE` needs CAR_EXTERIOR_ENVIRONMENT, and
  `EV_CHARGE_PORT_CONNECTED` needs CAR_ENERGY_PORTS. Neither is declared, so both can never be read.
- **A spec §4 gap behind it.** "NORMAL → grantable" assumes the permission is declared, so both of
  those capabilities report `grantableToThisApp = true` (fail-closed on a device; nothing fabricated).
  The ACR text the guardian drafted:
  - **Change:** NORMAL → grantable only if the install declares the read permission (unknown → false),
    plus declaring the two permissions.
  - **Reason:** two NORMAL bindings report grantable but can never be read.
  - **Impact:** the `:domain` grantability function gains a declared-permissions input.
  - **Migration:** the default for an undeclared NORMAL permission becomes false; CAR_INFO is unchanged.
  - **Risk:** low; the change moves toward fail-closed.
  - **Validation:** a JVM test that an undeclared NORMAL capability is not grantable, plus a device check.

**Recorded, not fixed:**
- PERF_ODOMETER (FLOAT, no contract change) and PARKING_BRAKE_ON (CAR_POWERTRAIN, now verifiable)
  remain unbound: ACR-E field-list candidates.
- Other number words that can collide in English text ("teen", "char", "tees", "bees") remain.
  They are low risk, but listed.
- A future `AnalyticsTurnLeg` decorator that overrides only the two-argument `answer` would drop the
  correlation.
- The capacity is read once per subscription emission (static property; acceptable).

## Gates

- `./gradlew test --rerun-tasks --continue`: **1836 / 0 / 0** (1812 + 24).
- Scripted §28 demo **16/16**.
- `:aaos-shell:assembleDebug` and `assembleDebugAndroidTest`: OK. Device tests compiled, **not run**.
- `lintDebug`, all modules: 0 errors (the one intentional `OldTargetApi` warning).
- `verify-setup`: PASS. `git diff --check`: clean.
- Notebook verifier: PASS.
- Mutation checks: disabling the unit guard fails `SourceUnitTest`; disabling the erased-driver drop
  fails `ProfileBooksTest`.
- Render: `docs/evaluation/host-renders/2026-10-22-ev-status-units/`.

## Owed to the device session

- Whether the image publishes the corrected ids.
- That RPM, gear and ignition are denied on a debug-signed install.
- Fuel as a percentage of the image's own capacity.
- Activity-write latency on the SoC.
- `BluetoothPermissionDeviceTest` with `refreshObdStateNow()`.
- Set 5 re-measured under normalizer v2.
