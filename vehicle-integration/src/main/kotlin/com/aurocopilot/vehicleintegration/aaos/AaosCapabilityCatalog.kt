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
            ),
        )
    }
}
