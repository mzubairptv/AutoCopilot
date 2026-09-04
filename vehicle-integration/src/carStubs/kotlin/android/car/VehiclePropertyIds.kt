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

    /** AOSP value: HVAC_TEMPERATURE_SET = 358614275 (Float, VehicleAreaSeat areas). */
    const val HVAC_TEMPERATURE_SET: Int = 358614275
}
