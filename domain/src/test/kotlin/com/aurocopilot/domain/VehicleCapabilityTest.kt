package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): VehicleCapability (spec §4), its closed sets, and the
 * fail-closed `computeGrantability` rule (Phase 0.5 §4) — unknown permission state must
 * resolve to "not grantable", never to a default grant.
 */
class VehicleCapabilityTest {

    private fun capability(
        schemaVersion: Int = CURRENT_SCHEMA_VERSION,
        id: String = "HVAC_TEMPERATURE_CONTROL",
        category: String = "HVAC",
        protectionLevel: ProtectionLevel = ProtectionLevel.NORMAL,
        safetyLevel: String = SafetyLevel.NON_CRITICAL,
    ) = VehicleCapability(
        schemaVersion = schemaVersion,
        id = id,
        category = category,
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = protectionLevel,
        safetyLevel = safetyLevel,
        grantableToThisApp = true,
        dataType = CapabilityDataType.FLOAT,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

    private val permissionState = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }

    // ---- construction invariants ----

    @Test
    fun validCapabilityConstructs() {
        val capability = capability()
        assertEquals("HVAC_TEMPERATURE_CONTROL", capability.id)
        assertEquals(CURRENT_SCHEMA_VERSION, capability.schemaVersion)
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { capability(schemaVersion = 0) }
    }

    @Test
    fun blankIdIsRejected() {
        assertFailsWith<IllegalArgumentException> { capability(id = " ") }
    }

    @Test
    fun blankCategoryIsRejected() {
        assertFailsWith<IllegalArgumentException> { capability(category = "") }
    }

    @Test
    fun unknownSafetyLevelIsRejectedNotCoerced() {
        assertFailsWith<IllegalArgumentException> { capability(safetyLevel = "CRITICAL") }
        assertFailsWith<IllegalArgumentException> { capability(safetyLevel = "non_critical") }
    }

    // ---- SafetyLevel closed set (spec §4: "NON_CRITICAL" | "SAFETY_RESTRICTED") ----

    @Test
    fun safetyLevelClosedSetIsPinned() {
        assertEquals(setOf("NON_CRITICAL", "SAFETY_RESTRICTED"), SafetyLevel.ALLOWED)
        assertEquals("NON_CRITICAL", SafetyLevel.fromWire("NON_CRITICAL"))
        assertEquals("SAFETY_RESTRICTED", SafetyLevel.fromWire("SAFETY_RESTRICTED"))
        assertFailsWith<IllegalArgumentException> { SafetyLevel.fromWire("SAFETY_CRITICAL") }
    }

    // ---- ProtectionLevel closed set (spec §4) ----

    @Test
    fun protectionLevelEnumIsClosed() {
        assertEquals(
            setOf("NORMAL", "DANGEROUS", "SIGNATURE_PRIVILEGED"),
            ProtectionLevel.entries.map { it.name }.toSet(),
        )
    }

    // ---- computeGrantability: fail-closed rule per spec §4 / Phase 0.5 §4 ----

    @Test
    fun normalProtectionIsGrantableOnlyWhenHeld() {
        // ADR-095 (the user-accepted ACR amending spec §4): NORMAL used to be "always true", so a
        // permission the manifest never declared still read as grantable. It is held iff declared.
        fun state(held: Boolean?) = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = held
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
        }
        assertTrue(computeGrantability(capability(), state(true)))
        assertFalse(computeGrantability(capability(), state(false)))
        assertFalse(computeGrantability(capability(), state(null)), "unknown fails closed")
    }

    @Test
    fun dangerousIsGrantableOnlyWhenGranted() {
        val grantedState = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = true
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
        }
        val deniedState = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = false
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
        }
        val unknownState = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = null
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
        }

        val dangerous = capability(protectionLevel = ProtectionLevel.DANGEROUS)
        assertTrue(computeGrantability(dangerous, grantedState))
        assertEquals(false, computeGrantability(dangerous, deniedState))
        // UNKNOWN permission must resolve to NOT grantable — never to a default grant.
        assertEquals(false, computeGrantability(dangerous, unknownState))
    }

    @Test
    fun signaturePrivilegedIsGrantableOnlyWhenSystemSignedOrAllowlisted() {
        val signedState = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = true
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
        }
        val unknownState = object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = true
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
        }

        val privileged = capability(protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED)
        assertTrue(computeGrantability(privileged, signedState))
        // UNKNOWN allowlist state must resolve to NOT grantable (fail-closed).
        assertEquals(false, computeGrantability(privileged, unknownState))
    }
}
