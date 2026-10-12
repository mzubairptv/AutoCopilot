package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyLevel

/**
 * AAOS area-id constants used by the default catalog, transcribed from AOSP
 * `android.car.VehicleAreaSeat` (verified 2026-09: SEAT_ROW_1_LEFT = 0x0001,
 * SEAT_ROW_1_RIGHT = 0x0004). Values are per-API-level stable but MUST be re-verified on a
 * concrete emulator image (see the Sprint 3 report's emulator-verification list).
 */
object AaosAreaIds {
    /** VehicleAreaSeat.SEAT_ROW_1_LEFT = 0x0001 — driver-side HVAC area on the emulator. */
    const val SEAT_ROW_1_LEFT: Int = 0x0001

    /** VehicleAreaType.VEHICLE_AREA_TYPE_GLOBAL = 0 — global-area properties (e.g. speed). */
    const val GLOBAL: Int = 0
}

/**
 * Static platform configuration binding internal domain capability ids (contract spec §4:
 * "independent of AAOS/vendor ids") onto concrete AAOS property ids, area ids, value types,
 * and protection levels. This is CONFIGURATION, not architecture: the feasibility report
 * (§6) pins exactly this split — `protectionLevel` and `grantableToThisApp` are separate
 * concerns, and "supported" (VHAL exposes it) is separate from "grantable" (permissions
 * allow it).
 *
 * Deliberately NO AUDIO_VOLUME_CONTROL binding: in current AAOS, audio volume is NOT a
 * VHAL property — it routes through CarAudioManager (media service), so it has no
 * CarPropertyManager binding. Wiring the audio capability through a media-service binding
 * is a later-sprint integration step; the VehicleAdapter contract is unchanged by it.
 *
 * The DEFAULT bindings below reflect the feasibility report's protection-level analysis
 * (§2/§6): HVAC control is signature|privileged (CONTROL_CAR_CLIMATE), vehicle speed is a
 * dangerous-tier read. The literal property-id values come from the AOSP-transcribed
 * android.car stub constants (VehiclePropertyIds).
 *
 * NOTE: this is an adapter-level catalog and NOT the frozen MVP Tool Catalog (spec §3.1,
 * :tooling MvpToolCatalog). No tool entry is created or implied here; ADR-008 is untouched.
 */
class AaosCapabilityCatalog(val bindings: List<Binding>) {

    init {
        require(bindings.isNotEmpty()) { "AaosCapabilityCatalog needs at least one binding" }
        val ids = HashSet<String>()
        for (binding in bindings) {
            require(ids.add(binding.capabilityId)) {
                "Duplicate capability id '${binding.capabilityId}' in the AAOS catalog"
            }
        }
    }

    /**
     * One domain capability ↔ AAOS property binding. [readable]/[writable] mirror the
     * bound property's real access mode (e.g. PERF_VEHICLE_SPEED is read-only).
     */
    data class Binding(
        val capabilityId: String,
        val category: String,
        val propertyId: Int,
        val areaId: Int,
        val readable: Boolean,
        val writable: Boolean,
        val protectionLevel: ProtectionLevel,
        val safetyLevel: String,
        val dataType: CapabilityDataType,
        val unit: String?,
        val source: CapabilitySource,
    )

    fun bindingForCapability(capabilityId: String): Binding? =
        bindings.firstOrNull { it.capabilityId == capabilityId }

    fun bindingForProperty(propertyId: Int): Binding? =
        bindings.firstOrNull { it.propertyId == propertyId }

    companion object {

        /**
         * Default binding set for the MVP capability surface that is expressible through
         * CarPropertyManager (HVAC temperature/power/fan + vehicle speed read). Tests
         * inject their own catalogs; the emulator-side truth of which properties the image
         * actually exposes is discovered at runtime via CarPropertyManager.getPropertyList
         * (fail-closed: a catalog entry the vehicle does not report is discovered as
         * supported=false, never assumed).
         */
        val DEFAULT: AaosCapabilityCatalog = AaosCapabilityCatalog(
            listOf(
                Binding(
                    capabilityId = "HVAC_TEMPERATURE_CONTROL",
                    category = "HVAC",
                    propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_SET,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "HVAC_POWER_CONTROL",
                    category = "HVAC",
                    propertyId = VehiclePropertyIds.HVAC_POWER_ON,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.BOOLEAN,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "HVAC_FAN_CONTROL",
                    category = "HVAC",
                    propertyId = VehiclePropertyIds.HVAC_FAN_SPEED,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = true,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "VEHICLE_SPEED",
                    category = "DRIVING",
                    propertyId = VehiclePropertyIds.PERF_VEHICLE_SPEED,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // ---- powertrain reads (Sprint-30 analytics device pass, 2026-10-03) ----
                //
                // Added because the analytics dashboard discovered exactly ONE vehicle-backed
                // metric on the AAOS image — speed — while the same image publishes engine RPM,
                // fuel level, gear selection and ignition state. Discovery is the catalog's
                // whole point (freeze principle 2): a signal the platform knows how to read but
                // has no binding for is indistinguishable from a signal the vehicle lacks.
                // These are READ-ONLY, DANGEROUS-tier powertrain properties; a binding whose
                // permission the install does not hold is still discovered as supported=false
                // (CarService filters its property list per caller), so adding a binding can
                // never manufacture a reading this vehicle will not give.
                //
                // These are telemetry bindings, NOT tool catalog entries (ADR-008 untouched):
                // the MVP catalog stays frozen at eight tools.
                Binding(
                    capabilityId = "ENGINE_RPM",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.ENGINE_RPM,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // INT, not FLOAT, and this is a MEASURED transcription rather than a guess:
                    // the verification image publishes property 289408000 as an INT32 and
                    // CarService rejects a Float handle on it ("Expected: class
                    // java.lang.Float, but was: class java.lang.Integer" — AAOS crash log,
                    // 2026-10-03). A binding that contradicts the image is not read a
                    // wrong number; it fails closed. If a vehicle publishes RPM as a float,
                    // the same failure-closed path applies and the metric says unavailable.
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "FUEL_LEVEL",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.FUEL_LEVEL,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // Same measured rule as ENGINE_RPM: this image publishes FUEL_LEVEL as an
                    // integer percentage, not a float.
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "GEAR_SELECTION",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.GEAR_SELECTION,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // The VHAL carries the gear as an INTEGER enum code; labelling it belongs
                    // to the presentation layer, which is the only place a code may become a
                    // name (and which must show an unrecognised code as unrecognised).
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "IGNITION_STATE",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.IGNITION_STATE,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // Fuel/range/oil rung: the vehicle's own range figure and oil-level classification,
                // read-only telemetry (not tools). The app computes neither.
                Binding(
                    capabilityId = "RANGE_REMAINING",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.RANGE_REMAINING,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "m",
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "ENGINE_OIL_LEVEL",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.ENGINE_OIL_LEVEL,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // OBD-UI warnings: the platform's own low-fuel indicator. A WARNING the vehicle
                // raises, read as telemetry — the app applies no threshold of its own to a real
                // car's fuel level. Read-only; not a tool.
                Binding(
                    capabilityId = "FUEL_LEVEL_LOW",
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.FUEL_LEVEL_LOW,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.BOOLEAN,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
            ),
        )
    }
}
