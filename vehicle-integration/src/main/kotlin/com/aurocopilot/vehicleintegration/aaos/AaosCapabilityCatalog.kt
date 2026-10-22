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
class AaosCapabilityCatalog(
    val bindings: List<Binding>,
    /**
     * ACR-070 ACR-B (accepted 2026-10-01): the platform-literal binding table for
     * DISCOVERED-but-non-catalog properties, readable as CONTEXT ONLY (ACR-A posture).
     * Each entry names the car-API platform-literal id it is a binding of; the
     * [Binding.capabilityId] it hands out remains the internal domain id that crosses the
     * `:domain` boundary. Rejected alternatives on record: the generated-artifact route
     * (the CarToolForge generator pipeline) and a blank vendor-id list — the list is
     * handwritten here, and every id on it was transcribed from a VERIFIED source
     * (developer.android.com reference and/or image-measured stub headers) with any
     * unverified synthesis Candidate recorded in comments, never guessed.
     */
    val vendorContextBindings: List<Binding> = emptyList(),
) {

    init {
        require(bindings.isNotEmpty()) { "AaosCapabilityCatalog needs at least one binding" }
        val ids = HashSet<String>()
        for (binding in bindings) {
            require(ids.add(binding.capabilityId)) {
                "Duplicate capability id '${binding.capabilityId}' in the AAOS catalog"
            }
        }
        // The vendor table is one namespace with the catalog, not a second truth: a vendor
        // entry whose id (or propertyId+areaId pair) collides with a catalog binding is a
        // configuration error, fail-fast. And the ACR-A posture is structural, not a
        // convention — a vendor entry WITHOUT contextOnly = true would widen the
        // tool-addressable surface by construction, so it is rejected here instead of
        // being policed call-site by call-site.
        val pairs = bindings.map { it.propertyId to it.areaId }.toMutableSet()
        for (binding in vendorContextBindings) {
            require(ids.add(binding.capabilityId)) {
                "Duplicate capability id '${binding.capabilityId}' between AAOS catalog " +
                    "and vendor context bindings"
            }
            require(binding.contextOnly) {
                "Vendor context binding '${binding.capabilityId}' must carry contextOnly = true " +
                    "(ACR-070 ACR-A: discovered-but-non-catalog properties are context, never tool surface)"
            }
            require(pairs.add(binding.propertyId to binding.areaId)) {
                "Vendor context binding '${binding.capabilityId}' duplicates property " +
                    "${binding.propertyId}/${binding.areaId} already bound in the catalog"
            }
        }
    }

    /**
     * One domain capability ↔ AAOS property binding. [readable]/[writable] mirror the
     * bound property's real access mode (e.g. PERF_VEHICLE_SPEED is read-only).
     *
     * [contextOnly] is ADDITIVE and defaults to `false` (ADR-039 D5's parameter rule):
     * entries inside [bindings] stay tool-registry surface exactly as every pre-rung
     * consumer knows them; entries inside [vendorContextBindings] must carry
     * `contextOnly = true` — a discovered-but-non-catalog property is context, and the
     * invariant is enforced in the catalog `init` so a vendor entry cannot silently lose
     * the flag.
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
        val contextOnly: Boolean = false,
        /**
         * ADR-095: the platform permission CarService checks to read this property (for an HVAC
         * control, the same permission also governs the write) — from the platform's own
         * PropertyPermissionMapping. The shell derives grants from THIS string; before ADR-095 it
         * was asked about capability ids its permission table never contained and answered
         * "granted" for every capability.
         */
        val readPermission: String,
    ) {
        init {
            require(AaosPermissions.TIER[readPermission] == protectionLevel) {
                "binding $capabilityId: protectionLevel $protectionLevel contradicts the platform tier of " +
                    "$readPermission (${AaosPermissions.TIER[readPermission]})"
            }
        }
    }

    fun bindingForCapability(capabilityId: String): Binding? =
        bindings.firstOrNull { it.capabilityId == capabilityId }
            ?: vendorContextBindings.firstOrNull { it.capabilityId == capabilityId }

    /** ADR-095: the platform permission that governs reading [capabilityId], or null when unbound. */
    fun readPermissionOf(capabilityId: String): String? = bindingForCapability(capabilityId)?.readPermission

    fun bindingForProperty(propertyId: Int): Binding? =
        bindings.firstOrNull { it.propertyId == propertyId }
            ?: vendorContextBindings.firstOrNull { it.propertyId == propertyId }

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
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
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
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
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
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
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
                    readPermission = AaosPermissions.CAR_SPEED,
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
                // These are READ-ONLY powertrain properties, each at its platform permission tier
                // (ADR-094: ids, types and tiers corrected against the platform's android.car —
                // see VehiclePropertyIds); a binding whose
                // permission the install does not hold is still discovered as supported=false
                // (CarService filters its property list per caller), so adding a binding can
                // never manufacture a reading this vehicle will not give.
                //
                // These are telemetry bindings, NOT tool catalog entries (ADR-008 untouched):
                // the MVP catalog stays frozen at eight tools.
                Binding(
                    capabilityId = "ENGINE_RPM",
                    readPermission = AaosPermissions.CAR_ENGINE_DETAILED,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.ENGINE_RPM,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // CAR_ENGINE_DETAILED (signature|privileged): a normal install is denied and
                    // the metric is stated as not available to this app.
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // FLOAT (0x11600305). The old "measured INT32" was the gear property: the id
                    // bound here was GEAR_SELECTION's (ADR-094).
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "FUEL_LEVEL",
                    readPermission = AaosPermissions.CAR_ENERGY,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.FUEL_LEVEL,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    // FLOAT millilitres (0x11600307). The analytics provider turns it into a
                    // percentage only with the vehicle's own INFO_FUEL_CAPACITY (ADR-094).
                    dataType = CapabilityDataType.FLOAT,
                    unit = "mL",
                    source = CapabilitySource.SYSTEM,
                ),
                // ADR-094: the vehicle's own tank size, read-only and static, so a fuel level in mL can
                // be stated as a percentage of the vehicle's own capacity. CAR_INFO (normal).
                Binding(
                    capabilityId = "INFO_FUEL_CAPACITY",
                    readPermission = AaosPermissions.CAR_INFO,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.INFO_FUEL_CAPACITY,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "mL",
                    source = CapabilitySource.SYSTEM,
                ),
                Binding(
                    capabilityId = "GEAR_SELECTION",
                    readPermission = AaosPermissions.CAR_POWERTRAIN,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.GEAR_SELECTION,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // CAR_POWERTRAIN is NORMAL in AOSP's car-service manifest (android13..15, main) —
                    // ADR-094 had it signature|privileged from the mis-read 2026-10-03 note (ADR-095).
                    protectionLevel = ProtectionLevel.NORMAL,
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
                    readPermission = AaosPermissions.CAR_POWERTRAIN,
                    category = "POWERTRAIN",
                    propertyId = VehiclePropertyIds.IGNITION_STATE,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // CAR_POWERTRAIN is NORMAL in AOSP's car-service manifest (android13..15, main) —
                    // ADR-094 had it signature|privileged from the mis-read 2026-10-03 note (ADR-095).
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
                // Fuel/range/oil rung: the vehicle's own range figure and oil-level classification,
                // read-only telemetry (not tools). The app computes neither.
                Binding(
                    capabilityId = "RANGE_REMAINING",
                    readPermission = AaosPermissions.CAR_ENERGY,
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
                    readPermission = AaosPermissions.CAR_ENGINE_DETAILED,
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
                    readPermission = AaosPermissions.CAR_ENERGY,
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
            // ---- vendor context bindings (ADR-070 ACR-B platform-literal table) ----
            //
            // Discovered-but-non-catalog properties, surfaced by getCapabilities() as
            // contextOnly = true capabilities; reads go through the SAME fail-closed gate as
            // every other capability (requireBinding -> requireExposed -> read), so a vendor
            // entry is never a wider read path, only a named one. The drafted list carries
            // ONLY ids transcribed from VERIFIED sources; every candidate that did not fully
            // verify is listed in the expansion comments below, recorded but NOT bound (never
            // silently dropped).
            vendorContextBindings = listOf(
                Binding(
                    // INTERNAL domain id at the boundary; the platform-literal id it is a
                    // binding of is the car-API constant named in the comment (the existing
                    // AaosCapabilityCatalog pattern: platform truth in the table, internal
                    // ids at the :domain boundary).
                    capabilityId = "HVAC_TEMPERATURE_CURRENT",
                    readPermission = AaosPermissions.CONTROL_CAR_CLIMATE,
                    category = "HVAC",
                    // platform literal: VehiclePropertyIds.HVAC_TEMPERATURE_CURRENT. AOSP
                    // value 358614274 verified across two stubs (bound already for this
                    // constant) — the constant file that defines it is the same stub the
                    // catalog imports below, so the binding compiles against the transcription.
                    propertyId = VehiclePropertyIds.HVAC_TEMPERATURE_CURRENT,
                    areaId = AaosAreaIds.SEAT_ROW_1_LEFT,
                    readable = true,
                    writable = false,
                    // HVAC permission family parity with its SET sibling (same family,
                    // CONTROL_CAR_CLIMATE — signature|privileged). AAOS DEPENDENT:
                    // re-confirm the exact read permission on a concrete image.
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "°C",
                    source = CapabilitySource.SYSTEM,
                    contextOnly = true,
                ),
                Binding(
                    capabilityId = "ENV_OUTSIDE_TEMPERATURE",
                    readPermission = AaosPermissions.CAR_EXTERIOR_ENVIRONMENT,
                    category = "ENVIRONMENT",
                    // platform literal: VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE.
                    // CORRECTED at Rung 2 (ADR-083 R2 record): the Rung-1 draft pinned
                    // 291504901 from an API-reference snippet; the PRIMARY sources
                    // (AOSP car-lib, android-10.0.0_r40 AND master) give 291505923
                    // (0x11600703) to this constant — the binding compiles against the
                    // corrected two-source value and is re-verified on a concrete image
                    // before claiming a live read (AAOS DEPENDENT). Tier: NORMAL —
                    // manifest-verified (CAR_EXTERIOR_ENVIRONMENT, master + android-10 +
                    // CTS).
                    propertyId = VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    // "Normal permission" per the AOSP car-lib source snippet (3P-accessible
                    // per the Android-S CTS changelog). NORMAL also means the failure mode is
                    // safe: an over-optimistic grant cannot manufacture a read — the read path
                    // still throws CarService's own denial.
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "°C",
                    source = CapabilitySource.SYSTEM,
                    contextOnly = true,
                ),
                // ---- the EV energy set (Rung 2, ACR-070 ACR-E) ----
                //
                // Accepted as additive CONTEXT fields, never tools. Every id below was
                // transcribed from AOSP car-lib (android-10.0.0_r40 googlesource, verified
                // 2026-10-14) with the tier from the car-lib manifest / Car.java KDoc — the
                // same never-guess rule as the context table's first two entries. The API-35
                // verification image does NOT publish the EV group, so on our image each of
                // these discovers supported=false and reads fail closed — "no live source
                // ships absent, not defaulted" (ACR-E). Units carry the RAW AOSP unit (Wh,
                // mW); any conversion to display units is a presentation-layer step with its
                // own named test (never a compile-time divisor — the AndroidAutomotive
                // MAX_WH smell).
                Binding(
                    capabilityId = "EV_BATTERY_LEVEL",
                    readPermission = AaosPermissions.CAR_ENERGY,
                    category = "ENERGY",
                    // platform literal: VehiclePropertyIds.EV_BATTERY_LEVEL (CAR_ENERGY
                    // family, dangerous tier verified from Car.java's own permission doc).
                    propertyId = VehiclePropertyIds.EV_BATTERY_LEVEL,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "Wh",
                    source = CapabilitySource.SYSTEM,
                    contextOnly = true,
                ),
                Binding(
                    capabilityId = "EV_CHARGE_PORT_CONNECTED",
                    readPermission = AaosPermissions.CAR_ENERGY_PORTS,
                    category = "ENERGY",
                    // platform literal: VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED
                    // (CAR_ENERGY_PORTS, normal tier verified from Car.java doc).
                    propertyId = VehiclePropertyIds.EV_CHARGE_PORT_CONNECTED,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.BOOLEAN,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                    contextOnly = true,
                ),
                Binding(
                    capabilityId = "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE",
                    readPermission = AaosPermissions.CAR_ENERGY,
                    category = "ENERGY",
                    // platform literal: VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE
                    // (CAR_ENERGY, dangerous — verified; SIGN = direction: a negative rate is
                    // DISCHARGING, never shown as charging speed).
                    propertyId = VehiclePropertyIds.EV_BATTERY_INSTANTANEOUS_CHARGE_RATE,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "mW",
                    source = CapabilitySource.SYSTEM,
                    contextOnly = true,
                ),
                Binding(
                    capabilityId = "INFO_EV_BATTERY_CAPACITY",
                    readPermission = AaosPermissions.CAR_INFO,
                    category = "ENERGY",
                    // platform literal: VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY
                    // (CAR_INFO, NORMAL — manifest-verified twice, master + android-10). The
                    // nominal capacity when new: the RUNTIME divisor for battery-percentage
                    // math, never a compile-time constant (the AndroidAutomotive MAX_WH
                    // defect). No area id: informational properties are arealess.
                    propertyId = VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY,
                    areaId = AaosAreaIds.GLOBAL,
                    readable = true,
                    writable = false,
                    protectionLevel = ProtectionLevel.NORMAL,
                    safetyLevel = SafetyLevel.NON_CRITICAL,
                    dataType = CapabilityDataType.FLOAT,
                    unit = "Wh",
                    source = CapabilitySource.SYSTEM,
                    contextOnly = true,
                ),
                // ---- expansion candidates, RECORDED and NOT bound (never silently dropped) ----
                // PARKING_BRAKE_ON (0x1140040A — value verified twice: stub header,
                // car-samples issue) / the permission tier could NOT be verified from public
                // sources in this pass, so the entry is held out — an unverified tier guess
                // is exactly the ADR-062-class defect. Image exposure was measured ABSENT
                // on 2026-10-03 anyway.
                // TIRE_PRESSURE (wheel-area float) — needs an area-id decision first: one
                // domain id across four wheels is neither one value nor a defined set.
                // ODOMETER (0x11400401) — needs a DOUBLE value type (recorded contract
                // change; see the stub header's own note; not this pass's business).
                // INFO_MAKE/MODEL/MODEL_YEAR/FUEL_TYPE — STRING dataType, a spec §4
                // addition, deliberately deferred (INFO_EV_BATTERY_CAPACITY is now bound —
                // it is FLOAT, ACR-E's runtime divisor).
            ),
        )
    }
}
