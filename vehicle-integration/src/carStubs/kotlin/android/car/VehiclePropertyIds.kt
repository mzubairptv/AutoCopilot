package android.car

/**
 * BUILD-TIME-ONLY STUB of the real `android.car.VehiclePropertyIds` — ONLY the subset of
 * constants the Sprint 3 capability catalog binds, with the integer values transcribed
 * from AOSP `car-lib/src/android/car/VehiclePropertyIds.java` (main, verified 2026-09).
 *
 * The values are load-bearing on an AAOS emulator image (they are the ids CarService
 * routes to the VHAL), so each constant carries its AOSP source value. VehiclePropertyIds
 * values are stable per API level but HAVE historically changed between levels — before
 * running against a specific emulator image, re-verify the four HVAC constants and
 * PERF_VEHICLE_SPEED against that image's android.car (listed in the Sprint 3 report's
 * "needs a real emulator" section).
 *
 * Note: audio volume is deliberately ABSENT — in current AAOS, volume is NOT a
 * VehiclePropertyIds property; it is routed through CarAudioManager (media service), so
 * the AUDIO_VOLUME_CONTROL capability has no CarPropertyManager binding (see
 * AaosCapabilityCatalog KDoc).
 */
object VehiclePropertyIds {
    /** AOSP value: PERF_VEHICLE_SPEED = 291504647 (Float, global area, dangerous-tier read). */
    const val PERF_VEHICLE_SPEED: Int = 291504647

    /** AOSP value: HVAC_POWER_ON = 354419984 (Boolean, VehicleAreaSeat areas). */
    const val HVAC_POWER_ON: Int = 354419984

    /** AOSP value: HVAC_FAN_SPEED = 356517120 (Integer, VehicleAreaSeat areas). */
    const val HVAC_FAN_SPEED: Int = 356517120

    /** AOSP value: HVAC_TEMPERATURE_CURRENT = 358614274 (Float, VehicleAreaSeat areas). */
    const val HVAC_TEMPERATURE_CURRENT: Int = 358614274

    /**
     * AOSP value: ENV_OUTSIDE_TEMPERATURE = 291505923 (0x11600703 — SYSTEM | FLOAT | GLOBAL),
     * degrees Celsius, read-only. Transcribed 2026-10-14 from AOSP car-lib and CROSS-VERIFIED
     * on two published revisions (rules/tags android-10.0.0_r40 and master googlesource agree).
     *
     * CORRECTION RECORD (found at Rung 2's verification sweep): the Rung-1 draft pinned
     * 291504901 (0x11600305) to this constant from an API-reference snippet — WRONG; the
     * primary sources give 291504901 to ENGINE_RPM (android-10). Ids MOVE between levels:
     * android-10 pins ENGINE_RPM = 291504901 while the API-35 verification image MEASURED
     * ENGINE_RPM = 289408000 — so the image-measured constants above stay authoritative
     * for image-exposed properties, and only never-measured ids bind to the AOSP value.
     * Read permission is a NORMAL car-lib permission per the AOSP car-lib source.
     */
    const val ENV_OUTSIDE_TEMPERATURE: Int = 291505923

    /**
     * AOSP value: EV_BATTERY_LEVEL = 291504905 (SYSTEM | FLOAT | GLOBAL), Wh, read-only.
     * Transcribed 2026-10-14 from AOSP car-lib (android-10.0.0_r40 googlesource). NOT bound
     * to a measured image value — the API-35 verification image does not publish the EV
     * group, so on our image the binding discovers supported=false and reads fail closed
     * ("no live source ships absent, not defaulted" — ACR-070 ACR-E posture).
     * AAOS DEPENDENT: re-verify on an EV image (Polestar/EV group) before claiming a read.
     */
    const val EV_BATTERY_LEVEL: Int = 291504905

    /**
     * AOSP value: INFO_EV_BATTERY_CAPACITY = 291504390 (INFORMATION-family), Wh, read-only —
     * the NOMINAL capacity when the vehicle is new. Reacts the CarToolForge/AndroidAutomotive
     * lesson: capacity is a RUNTIME read, never the divisor named from a hardcoded constant
     * (the port's MAX_WH smell). Same transcription posture as EV_BATTERY_LEVEL.
     */
    const val INFO_EV_BATTERY_CAPACITY: Int = 291504390

    /**
     * AOSP value: EV_CHARGE_PORT_CONNECTED = 287310603 (GLOBAL | BOOLEAN), read-only —
     * plugged in. Verified ONCE from a VALUE group (android-10 AND the released API
     * reference snippet agree: 287310603). Same posture as EV_BATTERY_LEVEL.
     */
    const val EV_CHARGE_PORT_CONNECTED: Int = 287310603

    /**
     * AOSP value: EV_BATTERY_INSTANTANEOUS_CHARGE_RATE = 291504908 (SYSTEM | FLOAT | GLOBAL),
     * miliwatts sign-aware (a negative rate is DISCHARGING). Same posture as EV_BATTERY_LEVEL.
     */
    const val EV_BATTERY_INSTANTANEOUS_CHARGE_RATE: Int = 291504908

    /** AOSP value: HVAC_TEMPERATURE_SET = 358614275 (Float, VehicleAreaSeat areas). */
    const val HVAC_TEMPERATURE_SET: Int = 358614275

    // ---- powertrain reads (Sprint-30 analytics device pass, added 2026-10-03) ----
    //
    // Each id below was CONFIRMED PRESENT on the verification image
    // (Automotive_1408p_landscape_with_Google_Play, API 35) by reading
    // `dumpsys car_service` -> CAR.PropertyHalService "Properties available" and matching the
    // numeric id. Presence in that list is not presence FOR THIS APP: CarService filters the
    // list it hands back per caller permissions, so a binding whose permission is missing is
    // discovered as supported=false and produces no analytics metric — fail-closed, not a
    // fabricated zero. `supportsSubscription` / change-driven delivery is a separate
    // question from exposure and is not claimed here.
    //
    // ABSENT on that image, and therefore deliberately NOT bound (a binding for a property
    // the image does not publish could only ever read as unsupported): THROTTLE_POSITION
    // (0x11400402), ENGINE_LOAD (0x11400403), ENGINE_COOLANT_TEMP (0x11400415),
    // CURRENT_GEAR (0x11400405), PARKING_BRAKE_ON (0x1140040A), and the EV group
    // (EV_BATTERY_LEVEL / RANGE_REMAINING, 0x11DD02xx).
    // Fuel/range/oil rung correction: the id recorded above for RANGE_REMAINING is not AOSP's —
    // RANGE_REMAINING is 0x11600308 (291504904), so its absence was never measured for the right
    // property. It IS bound now (below), read-only; on an image that does not publish it the
    // binding is discovered as unsupported, which the UI states. AAOS DEPENDENT: re-measure.
    //
    // ODOMETER (0x11400401) IS published but is deliberately not bound: it is a FLOAT64
    // property and :domain's `CapabilityDataType` has no DOUBLE member, so binding it would
    // mean reading a double property through a Float handle. Trip distance is integrated from
    // speed samples by the analytics engine instead; a correct odometer read needs a contract
    // change (a DOUBLE value type), which is not this pass's business.

    /**
     * AOSP value: ENGINE_RPM = 289408000 (global area, powertrain read).
     *
     * The VALUE TYPE is image-specific and was MEASURED, not assumed: CarService on the
     * verification image rejects a `Float` handle on this property ("Expected: class
     * java.lang.Float, but was: class java.lang.Integer"), so the catalog binds it INT.
     * A property whose published type differs from a binding fails closed with a typed
     * VALIDATION_ERROR — it is never read through the wrong handle.
     */
    const val ENGINE_RPM: Int = 289408000

    /**
     * AOSP value: FUEL_LEVEL = 289408015 (global area, powertrain read).
     *
     * Published as an integer percentage on the verification image; bound INT for the same
     * reason as [ENGINE_RPM].
     */
    const val FUEL_LEVEL: Int = 289408015

    /**
     * AOSP value: GEAR_SELECTION = 289407792 (Integer enum, global area, powertrain read).
     *
     * The VHAL config on the verification image publishes
     * `supportedEnumValues: [2, 4, 8, 16, 32, 64]` — exactly the six documented
     * VehicleGear members (NEUTRAL, REVERSE, PARK, DRIVE, FIRST, SECOND..). It travels the
     * VHAL as an INTEGER, so it is bound as INT: the raw code is what the adapter reads, and
     * labelling it is the presentation layer's job. An unrecognised code stays unrecognised
     * (see GearLabels) — never coerced into a neighbouring gear.
     */
    const val GEAR_SELECTION: Int = 289407792

    /** AOSP value: IGNITION_STATE = 289408269 (Integer enum, global area, powertrain read). */
    const val IGNITION_STATE: Int = 289408269

    /**
     * AOSP value: FUEL_LEVEL_LOW = 287310597 (0x11200305 — SYSTEM | BOOLEAN | GLOBAL, id 0x0305).
     * The platform's OWN low-fuel warning: the vehicle decides when fuel is low, this app never
     * does. Read permission CAR_ENERGY (dangerous) — AAOS DEPENDENT: re-confirm on the image.
     */
    const val FUEL_LEVEL_LOW: Int = 287310597

    /**
     * AOSP value: RANGE_REMAINING = 291504904 (0x11600308 — SYSTEM | FLOAT | GLOBAL, id 0x0308), metres.
     * The vehicle's own range estimate; read permission CAR_ENERGY (dangerous, already declared).
     */
    const val RANGE_REMAINING: Int = 291504904

    /**
     * AOSP value: ENGINE_OIL_LEVEL = 289407747 (0x11400303 — SYSTEM | INT32 | GLOBAL, id 0x0303), a
     * VehicleOilLevel code (CRITICALLY_LOW 0, LOW 1, NORMAL 2, HIGH 3, ERROR 4). Read permission
     * CAR_ENGINE_DETAILED (signature|privileged): a normal install is expected to be denied.
     */
    const val ENGINE_OIL_LEVEL: Int = 289407747
}
