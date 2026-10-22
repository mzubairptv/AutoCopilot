package com.aurocopilot.domain

/**
 * Capability & Property model, contract spec §4 (pins Phase 0 §6 / Phase 0.2 Part 5 exactly,
 * no field renaming). Static-ish descriptor: "does this vehicle have X, and are we allowed
 * to use it?" — changes rarely (once per vehicle connection/config, not per turn).
 *
 * @property schemaVersion wire-contract version (ADR-015)
 * @property id internal domain id, e.g. "hvac.temperature" — independent of AAOS/vendor ids
 *   (Phase 0.2 Part 6). Kept as [String] exactly as pinned.
 * @property category open-ended category label, e.g. "HVAC" | "AUDIO" | "LIGHTING" | ...
 * @property supported whether the capability exists on this vehicle at all
 * @property grantableToThisApp computed at runtime via [computeGrantability]; fail-closed
 *   on unknown permission state (Phase 0.5 §4)
 * @property safetyLevel closed two-value set "NON_CRITICAL" | "SAFETY_RESTRICTED" — mirrors
 *   SafetyClassification at the capability level. Pinned as `String` in spec §4; the closed
 *   set is enforced at construction via [SafetyLevel.isValid] and parsed via [SafetyLevel.fromWire].
 * @property contextOnly ACR-070 ACR-A posture (accepted 2026-10-01): `true` marks a capability
 *   surfaced by ADAPTER-SIDE DISCOVERY that is outside the frozen 8-tool catalog and is therefore
 *   readable as CONTEXT only — the capability registry's tool path never addresses it, and no
 *   tool catalog entry may ever be created for it without a human-accepted ACR ("a ninth tool
 *   name is a guardian blocker"). The flag is ADDITIVE (defaults to `false`) so every capability
 *   that predates discovery — including the adapter catalog's own telemetry bindings, which are
 *   configured surface rather than discovered pass-through — keeps its exact pre-rung meaning.
 */
data class VehicleCapability(
    val schemaVersion: Int,
    val id: String,
    val category: String,
    val readable: Boolean,
    val writable: Boolean,
    val supported: Boolean,
    val protectionLevel: ProtectionLevel,
    val safetyLevel: String,
    val grantableToThisApp: Boolean,
    val dataType: CapabilityDataType,
    val unit: String?,
    val source: CapabilitySource,
    val contextOnly: Boolean = false,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(id.isNotBlank()) { "VehicleCapability.id must not be blank" }
        require(category.isNotBlank()) { "VehicleCapability.category must not be blank" }
        require(SafetyLevel.isValid(safetyLevel)) {
            "Unknown safetyLevel '$safetyLevel' — closed set per contract spec §4 " +
                "(allowed: ${SafetyLevel.ALLOWED}), refusing to construct"
        }
    }
}

/** spec §4: `enum ProtectionLevel { NORMAL, DANGEROUS, SIGNATURE_PRIVILEGED }` — closed set. */
enum class ProtectionLevel { NORMAL, DANGEROUS, SIGNATURE_PRIVILEGED }

/**
 * spec §4: `dataType : "float" | "int" | "boolean" | "enum"` — closed set of wire literals.
 * [wire] preserves the exact lowercase spelling pinned by the spec.
 */
enum class CapabilityDataType(val wire: String) {
    FLOAT("float"),
    INT("int"),
    BOOLEAN("boolean"),
    ENUM("enum");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): CapabilityDataType =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown CapabilityDataType '$raw' — closed set per contract spec §4"
                )
    }
}

/** spec §4: `source : "system" | "vendor"` — closed set of wire literals. */
enum class CapabilitySource(val wire: String) {
    SYSTEM("system"),
    VENDOR("vendor");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): CapabilitySource =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown CapabilitySource '$raw' — closed set per contract spec §4"
                )
    }
}

/**
 * The two-value closed set behind `VehicleCapability.safetyLevel` (spec §4). The field itself
 * is pinned as `String`; these helpers keep the set closed at construction and parse time.
 */
object SafetyLevel {
    const val NON_CRITICAL: String = "NON_CRITICAL"
    const val SAFETY_RESTRICTED: String = "SAFETY_RESTRICTED"

    val ALLOWED: Set<String> = setOf(NON_CRITICAL, SAFETY_RESTRICTED)

    fun isValid(raw: String): Boolean = raw in ALLOWED

    /** Closed-set parse per spec §0: unknown values are rejected, never coerced. */
    fun fromWire(raw: String): String =
        if (isValid(raw)) raw
        else throw IllegalArgumentException(
            "Unknown safetyLevel '$raw' — closed set per contract spec §4"
        )
}

/**
 * Runtime permission state as needed by [computeGrantability] (spec §4).
 *
 * The spec pins the function signature and its fail-closed rule but not this type's members,
 * so the minimal shape that the rule requires is used: two tri-state queries where
 * `true` = granted / `false` = denied / `null` = UNKNOWN. Unknown must always resolve to
 * "not grantable" downstream — never to a default grant (Phase 0.5 §4).
 */
interface PermissionState {
    /**
     * Whether the install holds the permission governing [capabilityId] — a DANGEROUS runtime grant
     * or (ADR-095) a NORMAL install-time one, which is held iff the manifest declares it.
     * `null` = unknown.
     */
    fun granted(capabilityId: String): Boolean?

    /**
     * SIGNATURE_PRIVILEGED path: true iff the build is OEM-allowlisted / system-signed for
     * [capabilityId]; `null` = unknown.
     */
    fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean?
}

/**
 * Pure `grantableToThisApp` computation, contract spec §4 (Part 5, fail-closed, Phase 0.5 §4).
 *
 * ```
 * NORMAL               -> true iff granted(capability.id) == true; unknown -> false
 *                         (ADR-095 ACR: an install-time permission is held iff the install
 *                          declares it — "always true" reported undeclared ones as grantable)
 * DANGEROUS            -> true iff granted(capability.id) == true; unknown -> false
 * SIGNATURE_PRIVILEGED -> true iff system-signed / OEM-allowlisted for capability.id; unknown -> false
 * ```
 */
fun computeGrantability(capability: VehicleCapability, runtimePermissionState: PermissionState): Boolean =
    when (capability.protectionLevel) {
        ProtectionLevel.NORMAL -> runtimePermissionState.granted(capability.id) == true
        ProtectionLevel.DANGEROUS -> runtimePermissionState.granted(capability.id) == true
        ProtectionLevel.SIGNATURE_PRIVILEGED ->
            runtimePermissionState.systemSignedOrOemAllowlisted(capability.id) == true
    }
