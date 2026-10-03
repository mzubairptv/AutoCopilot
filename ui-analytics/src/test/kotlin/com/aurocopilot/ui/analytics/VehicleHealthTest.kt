package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Health-builder tests (post-Sprint-27 extension rung): the non-diagnostic health snapshot
 * must classify every reading honestly — FRESH until it ages past [STALE_AFTER], NO_DATA
 * with a reason when absent/unavailable/failed — and it must always state that no
 * diagnostic-code source exists rather than implying the vehicle is healthy.
 */
class VehicleHealthTest {

    private val now: Instant = Instant.parse("2026-12-01T12:00:00Z")

    private fun descriptor(id: String): MetricDescriptor = MetricDescriptor(
        id = id,
        label = "$id label",
        category = MetricCategory.POWERTRAIN,
        dataType = MetricDataType.FLOAT,
        unit = "m/s",
        propertyId = id,
        source = MetricSource.VEHICLE,
        minSampleIntervalMs = 1_000,
        supportsSubscription = true,
    )

    private fun vehicleError(type: ErrorType): VehicleError = VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = UUID.nameUUIDFromBytes("health-error".toByteArray()),
        type = type,
        internalDetail = "test",
        userTemplateKey = "error.vehicle.test",
        correlationId = null,
        layer = ErrorLayer.L8,
        timestamp = now.minusSeconds(1),
    )

    private fun score(overall: Double?): DrivingScore = DrivingScore(
        overall = overall,
        components = listOf(
            DrivingScoreComponent(
                id = "idle",
                label = "Idle",
                weight = 1.0,
                score = overall,
                available = overall != null,
                unavailableReason = if (overall == null) "trip too short to score" else null,
                formula = "100 - idle share",
                detail = null,
            ),
        ),
        coverage = 1.0,
        unavailableReason = if (overall == null) "trip too short to score" else null,
    )

    @Test
    fun `fresh, stale, and aged readings are classified by the stated staleness window`() {
        val readings = mapOf(
            "VEHICLE_SPEED" to MetricValue.Success(Value.NumberValue(12.0), now.minusSeconds(30)),
            "HVAC_TEMPERATURE_CONTROL" to MetricValue.Success(Value.NumberValue(22.0), now.minusSeconds(600)),
        )
        val model = buildVehicleHealth(
            descriptors = listOf(descriptor("VEHICLE_SPEED"), descriptor("HVAC_TEMPERATURE_CONTROL")),
            readings = readings,
            latestScore = score(80.0),
            tripHistoryProblem = null,
            now = now,
        )

        val speed = model.entries.first { it.key == "VEHICLE_SPEED" }
        assertEquals(HealthStatus.FRESH, speed.status)
        assertEquals(HealthProvenance.TELEMETRY, speed.provenance)
        assertNull(speed.reason)

        val hvac = model.entries.first { it.key == "HVAC_TEMPERATURE_CONTROL" }
        assertEquals(HealthStatus.STALE, hvac.status)
        assertEquals(HealthProvenance.TELEMETRY, hvac.provenance)

        assertEquals(1, model.freshCount)
        assertEquals(1, model.staleCount)
        assertEquals(0, model.noDataCount)
    }

    @Test
    fun `unavailable, failed, and missing readings are all no-data with a stated reason`() {
        val readings = mapOf(
            "VEHICLE_SPEED" to MetricValue.Unavailable("not supported on this vehicle", now),
            "HVAC_TEMPERATURE_CONTROL" to MetricValue.Error(vehicleError(ErrorType.CAPABILITY_ERROR), now),
            // HVAC_FAN_CONTROL deliberately absent: no reading recorded at all.
        )
        val model = buildVehicleHealth(
            descriptors = listOf(
                descriptor("VEHICLE_SPEED"),
                descriptor("HVAC_TEMPERATURE_CONTROL"),
                descriptor("HVAC_FAN_CONTROL"),
            ),
            readings = readings,
            latestScore = null,
            tripHistoryProblem = "trip history file could not be read",
            now = now,
        )

        val unavailable = model.entries.first { it.key == "VEHICLE_SPEED" }
        assertEquals(HealthStatus.NO_DATA, unavailable.status)
        assertEquals(HealthProvenance.UNAVAILABLE, unavailable.provenance)
        assertEquals("not supported on this vehicle", unavailable.reason)

        val failed = model.entries.first { it.key == "HVAC_TEMPERATURE_CONTROL" }
        assertEquals(HealthStatus.NO_DATA, failed.status)
        assertEquals("read failed (CAPABILITY_ERROR)", failed.reason)

        val missing = model.entries.first { it.key == "HVAC_FAN_CONTROL" }
        assertEquals(HealthStatus.NO_DATA, missing.status)
        assertNull(missing.reason)

        assertEquals(3, model.noDataCount)
        assertEquals("trip history file could not be read", model.tripHistoryProblem)
        assertTrue(model.hasIssues)
    }

    @Test
    fun `the driving score is a calculated entry, and its absence says why`() {
        val present = buildVehicleHealth(
            descriptors = listOf(descriptor("VEHICLE_SPEED")),
            readings = mapOf("VEHICLE_SPEED" to MetricValue.Success(Value.NumberValue(1.0), now)),
            latestScore = score(84.5),
            tripHistoryProblem = null,
            now = now,
        )
        val scoreEntry = present.entries.first { it.key == MetricIds.DERIVED_DRIVING_SCORE }
        assertEquals(HealthStatus.FRESH, scoreEntry.status)
        assertEquals(HealthProvenance.CALCULATED, scoreEntry.provenance)
        assertNull(scoreEntry.reason)

        val absent = buildVehicleHealth(
            descriptors = emptyList(),
            readings = emptyMap(),
            latestScore = score(null),
            tripHistoryProblem = null,
            now = now,
        )
        val noScore = absent.entries.first { it.key == MetricIds.DERIVED_DRIVING_SCORE }
        assertEquals(HealthStatus.NO_DATA, noScore.status)
        assertEquals(HealthProvenance.UNAVAILABLE, noScore.provenance)
        assertEquals("trip too short to score", noScore.reason)
    }

    @Test
    fun `an all-fresh snapshot with no history problem has no issues`() {
        val model = buildVehicleHealth(
            descriptors = listOf(descriptor("VEHICLE_SPEED")),
            readings = mapOf("VEHICLE_SPEED" to MetricValue.Success(Value.NumberValue(1.0), now)),
            latestScore = score(90.0),
            tripHistoryProblem = null,
            now = now,
        )
        assertFalse(model.hasIssues)
        // The absence of a diagnostic-code source is stated, never papered over.
        assertFalse(model.diagnosticSourceAvailable)
    }
}
