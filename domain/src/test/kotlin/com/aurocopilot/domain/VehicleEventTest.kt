package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Unit Tests layer (Phase 0.2 Part 26): VehicleEvent (spec §6, Phase 0.2 Part 20).
 *
 * correlationId presence is the distinction between an unsolicited property change and a
 * verification signal for a known command — both must be representable, neither coerced.
 */
class VehicleEventTest {

    private fun event(correlationId: UUID?) = VehicleEvent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        eventId = UUID.nameUUIDFromBytes("event".toByteArray()),
        propertyId = "HVAC_TEMPERATURE_CONTROL",
        value = Value.NumberValue(23.0),
        correlationId = correlationId,
        timestamp = Instant.parse("2026-01-01T00:00:00Z"),
    )

    @Test
    fun unsolicitedEventHasNullCorrelationId() {
        assertNull(event(correlationId = null).correlationId)
    }

    @Test
    fun verificationSignalCarriesCorrelationId() {
        val correlationId = UUID.nameUUIDFromBytes("command".toByteArray())
        assertEquals(correlationId, event(correlationId).correlationId)
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        val unsolicited = event(correlationId = null)
        assertFailsWith<IllegalArgumentException> { unsolicited.copy(schemaVersion = 0) }
    }

    @Test
    fun blankPropertyIdIsRejected() {
        val unsolicited = event(correlationId = null)
        assertFailsWith<IllegalArgumentException> { unsolicited.copy(propertyId = " ") }
    }
}
