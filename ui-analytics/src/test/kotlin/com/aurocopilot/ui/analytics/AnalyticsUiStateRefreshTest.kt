package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MetricAggregates
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.VehicleRepository
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * ADR-089: after trips are REMOVED (retention or the driver's erase), the dashboard's trip list and
 * latest score must follow — the trip stream only announces new trips, so without a refresh a
 * pruned trip stays on screen as if it were still history.
 */
class AnalyticsUiStateRefreshTest {

    private val t0 = Instant.parse("2026-10-17T08:00:00Z")

    private fun trip(n: Int, score: Double?) = TripSummary(
        tripId = UUID.nameUUIDFromBytes("t$n".toByteArray()),
        vehicleScope = "v",
        startTime = t0.minusSeconds(10_000L * n),
        endTime = t0.minusSeconds(10_000L * n - 600),
        drivingScore = score?.let { DrivingScore(overall = it, components = emptyList(), coverage = 1.0, unavailableReason = null) },
    )

    private class Trips(var trips: MutableList<TripSummary>) : VehicleRepository {
        override fun recordSnapshot(snapshot: TelemetrySnapshot) = Unit
        override fun getLatest(metricId: String): MetricValue.Success? = null
        override fun getLatestOrError(metricId: String): MetricValue? = null
        override fun getHistory(metricId: String, start: Instant, end: Instant, limit: Int): List<MetricValue.Success> = emptyList()
        override fun getAggregates(metricId: String, start: Instant, end: Instant): MetricAggregates? = null
        override fun getErrors(metricId: String, start: Instant, end: Instant): List<MetricValue.Error> = emptyList()
        override fun getTrips(start: Instant, end: Instant): List<TripSummary> = trips.sortedByDescending { it.startTime }
        override fun getTrip(tripId: UUID): TripSummary? = trips.firstOrNull { it.tripId == tripId }
        override fun getCurrentTrip(): TripSummary? = null
        override fun removeTripsEndedBefore(cutoff: Instant): Int = 0
        override fun removeAllTrips(): Int = trips.size.also { trips.clear() }
        override fun getTripHistoryProblem(): String? = null
        override fun observeLatest(metricId: String): Flow<MetricValue.Success> = emptyFlow()
        override fun observeLatestMetrics(metricIds: Set<String>): Flow<Map<String, MetricValue>> = emptyFlow()
        override fun observeTrips(): Flow<TripSummary> = emptyFlow()
        override fun close() = Unit
    }

    private object NoSignals : VehicleDataProvider {
        override val providerId: String = "none"
        override fun getAvailableMetrics(): List<MetricDescriptor> = emptyList()
        override fun readMetric(metricId: String): MetricValue = error("no signals")
        override fun readMetrics(metricIds: Set<String>): Map<String, MetricValue> = emptyMap()
        override fun subscribeToMetric(metricId: String): Flow<MetricValue> = emptyFlow()
    }

    @Test
    fun `a refresh after removal drops the removed trips and the score that came with them`() {
        val repository = Trips(mutableListOf(trip(1, score = 80.0), trip(2, score = 60.0)))
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        try {
            val state = DefaultAnalyticsUiState(repository, NoSignals, scope, dataOrigin = null, clock = { t0 })
            assertEquals(2, state.recentTrips.value.size)
            assertEquals(80.0, state.latestScore.value?.overall)

            repository.removeAllTrips()
            state.refreshTrips()
            assertEquals(emptyList(), state.recentTrips.value)
            assertNull(state.latestScore.value, "a score from an erased trip is not current")
        } finally {
            scope.cancel()
        }
    }
}
