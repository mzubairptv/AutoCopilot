package com.aurocopilot.vehicleintegration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Domain Tests layer (Phase 0.2 Part 26): MockPermissionState — the deterministic
 * [com.aurocopilot.domain.PermissionState] fixture. Tri-state semantics must be exact:
 * `true` granted, `false` denied, `null` UNKNOWN — the fail-closed value (Phase 0.5 §4).
 */
class MockPermissionStateTest {

    @Test
    fun defaultsAreGrantedTrueAndSystemSignedFalse() {
        val state = MockPermissionState()
        assertEquals(true, state.granted("ANY_CAPABILITY"))
        assertEquals(false, state.systemSignedOrOemAllowlisted("ANY_CAPABILITY"))
    }

    @Test
    fun explicitEntriesOverrideTheDefaults() {
        val state = MockPermissionState(
            grantedById = mapOf("DANGEROUS_FEATURE" to false),
            systemSignedById = mapOf("PRIVILEGED_FEATURE" to true),
        )
        assertEquals(false, state.granted("DANGEROUS_FEATURE"))
        assertEquals(true, state.granted("OTHER_CAPABILITY"))
        assertEquals(true, state.systemSignedOrOemAllowlisted("PRIVILEGED_FEATURE"))
        assertEquals(false, state.systemSignedOrOemAllowlisted("OTHER_CAPABILITY"))
    }

    @Test
    fun explicitNullEntryModelsUnknown() {
        // A map entry explicitly set to null is UNKNOWN — distinct from an absent entry,
        // which falls back to the default (computeGrantability resolves UNKNOWN to not-granted).
        val state = MockPermissionState(
            grantedById = mapOf("DANGEROUS_FEATURE" to null),
            defaultGranted = true,
        )
        assertNull(state.granted("DANGEROUS_FEATURE"))
        assertEquals(true, state.granted("OTHER_CAPABILITY"))
    }

    @Test
    fun perCapabilitySystemSignedUnknownIsRepresentable() {
        val state = MockPermissionState(systemSignedById = mapOf("PRIVILEGED_FEATURE" to null))
        assertNull(state.systemSignedOrOemAllowlisted("PRIVILEGED_FEATURE"))
    }
}
