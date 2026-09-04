package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID

/**
 * A pushed change notification, contract spec §6 (Phase 0.2 Part 20 event architecture).
 *
 * @property correlationId present when the event is a verification signal for a known
 *   command; absent (`null`) for unsolicited events
 */
data class VehicleEvent(
    val schemaVersion: Int,
    val eventId: UUID,
    val propertyId: String,
    val value: Value,
    val correlationId: UUID?,
    val timestamp: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(propertyId.isNotBlank()) { "VehicleEvent.propertyId must not be blank" }
    }
}
