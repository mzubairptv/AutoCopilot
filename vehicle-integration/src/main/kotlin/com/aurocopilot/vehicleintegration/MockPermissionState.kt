package com.aurocopilot.vehicleintegration

import com.aurocopilot.domain.PermissionState

/**
 * Deterministic [PermissionState] for Sprint 1 deterministic tests (the runtime permission
 * source itself is an Android/AAOS concern and arrives with later sprints). Tri-state per
 * [PermissionState]: `true` granted, `false` denied, `null` UNKNOWN — the fail-closed value
 * (Phase 0.5 §4). A map entry explicitly set to `null` models UNKNOWN; an absent entry falls
 * back to the corresponding default.
 */
class MockPermissionState(
    private val grantedById: Map<String, Boolean?> = emptyMap(),
    private val defaultGranted: Boolean? = true,
    private val systemSignedById: Map<String, Boolean?> = emptyMap(),
    private val defaultSystemSigned: Boolean? = false,
) : PermissionState {

    override fun granted(capabilityId: String): Boolean? =
        if (grantedById.containsKey(capabilityId)) grantedById[capabilityId] else defaultGranted

    override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? =
        if (systemSignedById.containsKey(capabilityId)) {
            systemSignedById[capabilityId]
        } else {
            defaultSystemSigned
        }
}
