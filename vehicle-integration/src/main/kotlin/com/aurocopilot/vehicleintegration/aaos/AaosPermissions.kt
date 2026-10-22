package com.aurocopilot.vehicleintegration.aaos

import com.aurocopilot.domain.ProtectionLevel

/**
 * ADR-095: the car permissions the catalog's bindings are read under, with the protection level
 * AOSP's car-service manifest declares for each (`packages/services/Car/service/AndroidManifest.xml`,
 * identical on android13-release, android14-release, android15-release and main, checked
 * 2026-10-22). The property → permission pairing is the platform's own PropertyPermissionMapping
 * (the API-35 android.car). Every binding's `protectionLevel` must equal its permission's tier —
 * the catalog refuses to construct otherwise — so the two can never drift apart again.
 */
object AaosPermissions {
    const val CAR_INFO: String = "android.car.permission.CAR_INFO"
    const val CAR_SPEED: String = "android.car.permission.CAR_SPEED"
    const val CAR_ENERGY: String = "android.car.permission.CAR_ENERGY"
    const val CAR_ENERGY_PORTS: String = "android.car.permission.CAR_ENERGY_PORTS"
    const val CAR_POWERTRAIN: String = "android.car.permission.CAR_POWERTRAIN"
    const val CAR_ENGINE_DETAILED: String = "android.car.permission.CAR_ENGINE_DETAILED"
    const val CAR_EXTERIOR_ENVIRONMENT: String = "android.car.permission.CAR_EXTERIOR_ENVIRONMENT"
    const val CONTROL_CAR_CLIMATE: String = "android.car.permission.CONTROL_CAR_CLIMATE"

    /** Each permission's AOSP protection level. */
    val TIER: Map<String, ProtectionLevel> = mapOf(
        CAR_INFO to ProtectionLevel.NORMAL,
        CAR_SPEED to ProtectionLevel.DANGEROUS,
        CAR_ENERGY to ProtectionLevel.DANGEROUS,
        CAR_ENERGY_PORTS to ProtectionLevel.NORMAL,
        CAR_POWERTRAIN to ProtectionLevel.NORMAL,
        CAR_ENGINE_DETAILED to ProtectionLevel.SIGNATURE_PRIVILEGED,
        CAR_EXTERIOR_ENVIRONMENT to ProtectionLevel.NORMAL,
        CONTROL_CAR_CLIMATE to ProtectionLevel.SIGNATURE_PRIVILEGED,
    )
}
