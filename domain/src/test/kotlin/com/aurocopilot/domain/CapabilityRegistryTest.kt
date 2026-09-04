package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): CapabilityRegistry (Phase 0.2 Part 5).
 *
 * The registry is the single deterministic truth source for "can this vehicle do X" —
 * unknown ids yield `null` (the fail-closed shape every caller must treat as DENY), and
 * refresh is wholesale, never a merge that could resurrect stale capabilities.
 */
class CapabilityRegistryTest {

    private fun capability(id: String) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = "HVAC",
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = ProtectionLevel.NORMAL,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = CapabilityDataType.FLOAT,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

    @Test
    fun unknownIdYieldsNullNotADefault() {
        val registry = CapabilityRegistry()
        assertNull(registry.find("HVAC_TEMPERATURE_CONTROL"))
        assertFalse(registry.isKnown("HVAC_TEMPERATURE_CONTROL"))
        assertTrue(registry.all.isEmpty())
    }

    @Test
    fun refreshPopulatesAndLookupsRoundTrip() {
        val registry = CapabilityRegistry()
        val hvac = capability("HVAC_TEMPERATURE_CONTROL")
        val volume = capability("AUDIO_VOLUME_CONTROL")
        registry.refresh(listOf(hvac, volume))

        assertEquals(hvac, registry.find("HVAC_TEMPERATURE_CONTROL"))
        assertEquals(volume, registry.find("AUDIO_VOLUME_CONTROL"))
        assertTrue(registry.isKnown("HVAC_TEMPERATURE_CONTROL"))
        assertEquals(listOf(hvac, volume), registry.all)
    }

    @Test
    fun duplicateCapabilityIdInDiscoveryIsRejected() {
        val registry = CapabilityRegistry()
        assertFailsWith<IllegalArgumentException> {
            registry.refresh(listOf(capability("HVAC_TEMPERATURE_CONTROL"), capability("HVAC_TEMPERATURE_CONTROL")))
        }
    }

    @Test
    fun failedRefreshLeavesPreviousContentsIntact() {
        // A malformed discovery result must not wipe the last known-good capability set.
        val registry = CapabilityRegistry()
        val hvac = capability("HVAC_TEMPERATURE_CONTROL")
        registry.refresh(listOf(hvac))

        assertFailsWith<IllegalArgumentException> {
            registry.refresh(listOf(capability("AUDIO_VOLUME_CONTROL"), capability("AUDIO_VOLUME_CONTROL")))
        }

        assertEquals(hvac, registry.find("HVAC_TEMPERATURE_CONTROL"))
        assertFalse(registry.isKnown("AUDIO_VOLUME_CONTROL"))
    }

    @Test
    fun refreshIsWholesaleNotAMerge() {
        // Re-querying getCapabilities() replaces the contents: a capability the vehicle no
        // longer reports must disappear, never linger from the previous snapshot (Part 5).
        val registry = CapabilityRegistry()
        registry.refresh(listOf(capability("HVAC_TEMPERATURE_CONTROL")))
        registry.refresh(listOf(capability("AUDIO_VOLUME_CONTROL")))

        assertNull(registry.find("HVAC_TEMPERATURE_CONTROL"))
        assertTrue(registry.isKnown("AUDIO_VOLUME_CONTROL"))
        assertEquals(1, registry.all.size)
    }

    @Test
    fun emptyRefreshEmptiesTheRegistry() {
        val registry = CapabilityRegistry()
        registry.refresh(listOf(capability("HVAC_TEMPERATURE_CONTROL")))
        registry.refresh(emptyList())
        assertTrue(registry.all.isEmpty())
        assertNull(registry.find("HVAC_TEMPERATURE_CONTROL"))
    }
}
