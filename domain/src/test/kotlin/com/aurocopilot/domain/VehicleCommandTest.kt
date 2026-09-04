package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Unit Tests layer (Phase 0.2 Part 26): VehicleCommand (spec §6 / Phase 0.5 §5).
 *
 * The fail-closed invariant here is structural: `authorizationRef` is a non-nullable UUID —
 * "no authorization reference, no command" (Phase 0.5 §5) cannot even be expressed as a
 * type. The tests pin that structure plus the construction guards.
 */
class VehicleCommandTest {

    private fun command(
        schemaVersion: Int = CURRENT_SCHEMA_VERSION,
        capability: String = "HVAC_TEMPERATURE_CONTROL",
        action: CommandAction = CommandAction.SET,
        authorizationRef: UUID = UUID.nameUUIDFromBytes("policy-decision".toByteArray()),
        timeout: Int = 5_000,
    ) = VehicleCommand(
        schemaVersion = schemaVersion,
        commandId = UUID.nameUUIDFromBytes("command".toByteArray()),
        correlationId = UUID.nameUUIDFromBytes("correlation".toByteArray()),
        capability = capability,
        action = action,
        arguments = mapOf("temperature" to Value.NumberValue(22.0)),
        safetyClassification = SafetyClassification.COMFORT,
        authorizationRef = authorizationRef,
        timestamp = Instant.parse("2026-01-01T00:00:00Z"),
        timeout = timeout,
    )

    @Test
    fun commandAlwaysCarriesAnAuthorizationRef() {
        // The FK to the allowing PolicyDecision is structurally mandatory: any constructed
        // command has one, and its value round-trips (the FK that ties execution to L6).
        val ref = UUID.nameUUIDFromBytes("policy-decision".toByteArray())
        assertEquals(ref, command(authorizationRef = ref).authorizationRef)
    }

    @Test
    fun commandIdsAreUuidTyped() {
        val cmd = command()
        assertEquals(UUID.nameUUIDFromBytes("command".toByteArray()), cmd.commandId)
        assertEquals(UUID.nameUUIDFromBytes("correlation".toByteArray()), cmd.correlationId)
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { command(schemaVersion = 0) }
    }

    @Test
    fun blankCapabilityIsRejected() {
        assertFailsWith<IllegalArgumentException> { command(capability = "") }
    }

    @Test
    fun nonPositiveTimeoutIsRejected() {
        assertFailsWith<IllegalArgumentException> { command(timeout = 0) }
        assertFailsWith<IllegalArgumentException> { command(timeout = -1) }
    }

    @Test
    fun commandActionClosedSetIsPinned() {
        assertEquals(setOf("GET", "SET", "EXECUTE"), CommandAction.entries.map { it.name }.toSet())
    }
}
