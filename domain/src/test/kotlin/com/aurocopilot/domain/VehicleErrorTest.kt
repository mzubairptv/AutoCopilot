package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Unit Tests layer (Phase 0.2 Part 26): VehicleError (spec §6, Phase 0.2 Part 21).
 *
 * Fail-closed properties under test: the 11-value ErrorType closed set, the closed error-layer
 * set, and construction guards. The error is the structured failure channel — never a bare
 * exception string — so its shape must not drift (Part 21 propagation rule).
 */
class VehicleErrorTest {

    private fun error(
        schemaVersion: Int = CURRENT_SCHEMA_VERSION,
        type: ErrorType = ErrorType.VEHICLE_ERROR,
        userTemplateKey: String = "error.vehicle_error",
        layer: String = ErrorLayer.L7,
        correlationId: UUID? = null,
        internalDetail: String = "property read failed: sensor offline",
    ) = VehicleError(
        schemaVersion = schemaVersion,
        errorId = UUID.nameUUIDFromBytes("error".toByteArray()),
        type = type,
        internalDetail = internalDetail,
        userTemplateKey = userTemplateKey,
        correlationId = correlationId,
        layer = layer,
        timestamp = Instant.parse("2026-01-01T00:00:00Z"),
    )

    @Test
    fun validErrorConstructs() {
        val vehicleError = error(correlationId = UUID.nameUUIDFromBytes("correlation".toByteArray()))
        assertEquals(ErrorType.VEHICLE_ERROR, vehicleError.type)
        assertEquals(ErrorLayer.L7, vehicleError.layer)
        assertEquals(UUID.nameUUIDFromBytes("correlation".toByteArray()), vehicleError.correlationId)
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { error(schemaVersion = 0) }
    }

    // ---- closed layer set (spec §6: layer : "L5" | "L6" | ... ) ----

    @Test
    fun unknownLayerIsRejectedNotCoerced() {
        assertFailsWith<IllegalArgumentException> { error(layer = "L1") }
        assertFailsWith<IllegalArgumentException> { error(layer = "L10") }
        // Case mismatch would manufacture a layer the sender never asserted (spec §0).
        assertFailsWith<IllegalArgumentException> { error(layer = "l7") }
    }

    @Test
    fun everyDeclaredLayerIsAccepted() {
        for (layer in ErrorLayer.ALLOWED) {
            assertEquals(layer, error(layer = layer).layer)
        }
    }

    @Test
    fun errorLayerFromWireRoundTripsAndRejects() {
        assertEquals(ErrorLayer.L8, ErrorLayer.fromWire("L8"))
        assertFailsWith<IllegalArgumentException> { ErrorLayer.fromWire("L0") }
        assertFailsWith<IllegalArgumentException> { ErrorLayer.fromWire("") }
    }

    // ---- userTemplateKey: key into the template table, never the message itself ----

    @Test
    fun blankUserTemplateKeyIsRejected() {
        assertFailsWith<IllegalArgumentException> { error(userTemplateKey = "") }
        assertFailsWith<IllegalArgumentException> { error(userTemplateKey = "   ") }
    }

    // ---- ErrorType: the 11 canonical types (spec §6 / Part 21), closed ----

    @Test
    fun errorTypeClosedSetIsPinned() {
        assertEquals(
            setOf(
                "AI_ERROR",
                "ASR_ERROR",
                "TTS_ERROR",
                "RAG_ERROR",
                "VALIDATION_ERROR",
                "POLICY_ERROR",
                "PERMISSION_ERROR",
                "CAPABILITY_ERROR",
                "VEHICLE_ERROR",
                "TIMEOUT",
                "STATE_VERIFICATION_ERROR",
            ),
            ErrorType.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun errorTypeFromWireRejectsUnknown() {
        for (type in ErrorType.entries) {
            assertEquals(type, ErrorType.fromWire(type.name))
        }
        assertFailsWith<IllegalArgumentException> { ErrorType.fromWire("GENERIC_ERROR") }
        assertFailsWith<IllegalArgumentException> { ErrorType.fromWire("vehicle_error") }
        assertFailsWith<IllegalArgumentException> { ErrorType.fromWire("") }
    }

    @Test
    fun correlationIdIsOptional() {
        // Read-path failures have no command to correlate with (Part 21).
        assertNullCorrelation(error())
        // Verification-signal failures carry the command's correlation id.
        val correlated = error(correlationId = UUID.nameUUIDFromBytes("cmd".toByteArray()))
        assertEquals(UUID.nameUUIDFromBytes("cmd".toByteArray()), correlated.correlationId)
    }

    private fun assertNullCorrelation(vehicleError: VehicleError) {
        kotlin.test.assertNull(vehicleError.correlationId)
    }

    @Test
    fun internalDetailIsFreeFormAndPreserved() {
        // internalDetail is logged only, never shown to the user (Part 21); it must round-trip.
        val detail = "VHAL property 356582365 unavailable; zone=ROW_1"
        assertEquals(detail, error(internalDetail = detail).internalDetail)
    }
}
