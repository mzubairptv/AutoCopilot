package com.aurocopilot.app

import com.aurocopilot.app.memory.PreferenceMemoryWriter
import com.aurocopilot.app.memory.VehicleMemoryWriter
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.memory.InMemoryPreferenceMemoryStore
import com.aurocopilot.memory.InMemoryVehicleMemoryStore
import com.aurocopilot.memory.PreferenceProvenance
import com.aurocopilot.memory.VehicleMemoryRecord
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * P6 (ADR-056): the production memory writers — the callers ADR-035 D7 recorded as absent.
 * Pinned here: the vehicle snapshot is OBSERVATION-DRIVEN and IDEMPOTENT (an identical
 * observation rewrites no durable bytes), and the preference write carries EXPLICIT
 * provenance at confidence 1.0 — it is the driver's own statement, never an inference.
 */
class MemoryWritersTest {

    private val tick = AtomicInteger(0)
    private val clock = { Instant.ofEpochSecond(tick.incrementAndGet().toLong()) }

    private fun capability(id: String) = com.aurocopilot.domain.VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = "HVAC",
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = com.aurocopilot.domain.ProtectionLevel.NORMAL,
        safetyLevel = "NON_CRITICAL",
        grantableToThisApp = true,
        dataType = com.aurocopilot.domain.CapabilityDataType.FLOAT,
        unit = null,
        source = com.aurocopilot.domain.CapabilitySource.SYSTEM,
    )

    @Test
    fun `vehicle snapshot is stored once and repeated identical observations write nothing`() {
        val store = InMemoryVehicleMemoryStore()
        val writer = VehicleMemoryWriter(store, vehicleScope = "default_vehicle", clock = clock)
        val caps = listOf(capability("HVAC_TEMPERATURE_CONTROL"), capability("AUDIO_VOLUME_SET"))

        assertTrue(writer.recordCapabilitySnapshot(caps), "the first observation must store a snapshot")
        assertEquals(1, store.records("default_vehicle").size)

        assertFalse(writer.recordCapabilitySnapshot(caps), "an identical observation writes no bytes")
        assertEquals(1, store.records("default_vehicle").size)

        // A changed observation replaces the snapshot by record kind (the store's put contract).
        assertTrue(writer.recordCapabilitySnapshot(caps.dropLast(1)))
        val snapshots = store.records("default_vehicle")
            .map { it.record }
            .filterIsInstance<VehicleMemoryRecord.CapabilitySetSnapshot>()
        assertEquals(1, snapshots.size, "one snapshot per scope, replaced in place")
        assertEquals(setOf("HVAC_TEMPERATURE_CONTROL"), snapshots.single().capabilityIds)
    }

    @Test
    fun `response register is recorded as an explicit user statement at full confidence`() {
        val store = InMemoryPreferenceMemoryStore()
        val writer = PreferenceMemoryWriter(store, clock = clock)

        writer.recordResponseRegister("UR")

        val entry = store.get(PreferenceMemoryWriter.RESPONSE_REGISTER_KEY)
        assertEquals("UR", (entry?.value as? com.aurocopilot.domain.Value.StringValue)?.v)
        assertEquals(PreferenceProvenance.EXPLICIT_USER_STATEMENT, entry?.provenance)
        assertEquals(1.0f, entry?.confidence)
    }
}
