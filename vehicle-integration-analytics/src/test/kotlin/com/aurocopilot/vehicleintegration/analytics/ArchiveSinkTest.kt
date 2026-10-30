package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ACR-D1 guardian follow-ups (ADR-118):
 * - G6: the archive sink runs with the repository's lock RELEASED, so its sealing and disk I/O never
 *   stall a reader of the live state;
 * - G4: it receives the vehicle's RAW readings only, never a derived figure.
 */
class ArchiveSinkTest {

    @Test
    fun `the sink runs outside the repository lock and sees raw readings only`() {
        val now = Instant.parse("2026-10-30T08:00:00Z")
        val seen = mutableListOf<String>()
        var readerFinished = false
        // Recorded, not asserted inside the sink: the repository catches a sink's exception by design.
        val blocked = mutableListOf<String>()
        lateinit var repository: InMemoryVehicleRepository
        repository = InMemoryVehicleRepository(
            clock = { now },
            analyticsEngine = DeterministicAnalyticsEngine(),
            sampleSink = { id, _, _ ->
                seen += id
                // Another thread reads the repository while the sink runs: it must not block.
                val reader = thread { repository.getCurrentTrip(); readerFinished = true }
                reader.join(TimeUnit.SECONDS.toMillis(2))
                if (!readerFinished) blocked += id
                readerFinished = false
            },
        )
        repository.recordSnapshot(
            TelemetrySnapshot(
                vehicleScope = "default_vehicle",
                timestamp = now,
                metrics = mapOf(
                    "VEHICLE_SPEED" to MetricValue.Success(Value.NumberValue(8.0), now),
                    "ENGINE_RPM" to MetricValue.Success(Value.NumberValue(1_500.0), now),
                ),
            ),
        )
        // Derived metrics were computed for this snapshot, but only the two raw readings reach the sink.
        assertEquals(listOf("VEHICLE_SPEED", "ENGINE_RPM"), seen)
        assertTrue(blocked.isEmpty(), "a reader was blocked while the sink ran under the repository lock: $blocked")
    }
}
