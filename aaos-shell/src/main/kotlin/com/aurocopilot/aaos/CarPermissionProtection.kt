package com.aurocopilot.aaos

/**
 * P7 (ADR-052): the protection tier of every car permission this shell's manifest declares —
 * the table [com.aurocopilot.aaos.PlatformShellPermissionState] derives grants from instead of
 * asserting them.
 *
 * It is a CLOSED mapping keyed by the platform permission STRING (the capability ids the
 * chain's gate asks about are the internal domain ids, but `PermissionState.granted` is called
 * with whatever id the caller passes; on the AAOS rung those are the manifest's car
 * permissions). An id absent from the table returns null → the caller treats it as
 * "not platform-derivable" and answers from its own contract — for this shell that is "true,
 * CarService re-enforces", which is the recorded dev-rung posture for anything outside the
 * three declared permissions, and it stays narrow because the table names exactly what the
 * manifest asks for.
 *
 * Tiers per the AOSP protection-level analysis (AaosCapabilityCatalog KDoc / feasibility §6):
 * CONTROL_CAR_CLIMATE is signature|privileged, CAR_SPEED is dangerous-tier, CAR_INFO is
 * normal-tier.
 */
internal enum class CarPermissionProtection {
    NORMAL,
    DANGEROUS,
    SIGNATURE_PRIVILEGED,
    ;

    companion object {
        /** The manifest's declared car permissions, keyed by their platform strings. */
        private val DECLARED: Map<String, CarPermissionProtection> = mapOf(
            "android.car.permission.CAR_INFO" to NORMAL,
            "android.car.permission.CONTROL_CAR_CLIMATE" to SIGNATURE_PRIVILEGED,
            "android.car.permission.CAR_SPEED" to DANGEROUS,
            // Plan I-11: the analytics device pass declared these in the manifest without adding
            // them here, so the shell's own gate answered "granted" (the absent-id default) for
            // permissions the install may not hold. Tiers as read off the API-35 image
            // (`dumpsys package android`, recorded in the manifest comment).
            "android.car.permission.CAR_ENERGY" to DANGEROUS,
            "android.car.permission.CAR_POWERTRAIN" to SIGNATURE_PRIVILEGED,
            "android.car.permission.CAR_ENGINE_DETAILED" to SIGNATURE_PRIVILEGED,
        )

        /** The protection tier, or null when the id is not a permission this shell declares. */
        fun of(permissionId: String): CarPermissionProtection? = DECLARED[permissionId]
    }
}
