package com.aurocopilot.domain

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): VehicleState (spec §5, Phase 0.2 Part 19) — the
 * desired/current/reported/verified split must keep a discrepancy representable, and the
 * status set is closed.
 */
class VehicleStateTest {

    private fun state(
        schemaVersion: Int = CURRENT_SCHEMA_VERSION,
        propertyId: String = "HVAC_TEMPERATURE_CONTROL",
        verified: Value? = null,
        consistent: Boolean = true,
        status: StateStatus = StateStatus.FRESH,
    ) = VehicleState(
        schemaVersion = schemaVersion,
        propertyId = propertyId,
        desired = Value.NumberValue(22.0),
        current = Value.NumberValue(22.0),
        reported = Value.NumberValue(22.0),
        verified = verified,
        consistent = consistent,
        freshness = Instant.parse("2026-01-01T00:00:00Z"),
        status = status,
    )

    @Test
    fun validStateConstructsWithAllFourViews() {
        val state = state(verified = Value.NumberValue(22.0))
        assertEquals(Value.NumberValue(22.0), state.desired)
        assertEquals(Value.NumberValue(22.0), state.current)
        assertEquals(Value.NumberValue(22.0), state.reported)
        assertEquals(Value.NumberValue(22.0), state.verified)
    }

    @Test
    fun discrepancyRemainsRepresentable() {
        // Part 19: verified 24 vs desired 22 must never be silently overwritten — the
        // differing views coexist on one record.
        val state = state(verified = Value.NumberValue(24.0), consistent = false)
        assertEquals(Value.NumberValue(22.0), state.desired)
        assertEquals(Value.NumberValue(24.0), state.verified)
        assertTrue(!state.consistent)
    }

    @Test
    fun verifiedIsNullBeforeVerificationRuns() {
        assertNull(state().verified)
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { state(schemaVersion = 0) }
    }

    @Test
    fun blankPropertyIdIsRejected() {
        assertFailsWith<IllegalArgumentException> { state(propertyId = "") }
    }

    @Test
    fun snapshotIsKeyedByPropertyId() {
        // spec §5: VehicleStateSnapshot = Map<String, VehicleState> keyed by propertyId.
        val snapshot: VehicleStateSnapshot = mapOf(
            "HVAC_TEMPERATURE_CONTROL" to state(propertyId = "HVAC_TEMPERATURE_CONTROL"),
            "AUDIO_VOLUME_CONTROL" to state(propertyId = "AUDIO_VOLUME_CONTROL"),
        )
        assertEquals(2, snapshot.size)
        assertEquals("AUDIO_VOLUME_CONTROL", snapshot["AUDIO_VOLUME_CONTROL"]?.propertyId)
    }
}
