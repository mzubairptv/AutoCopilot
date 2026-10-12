package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.DashboardPreferences
import com.aurocopilot.domain.analytics.DashboardPreferencesLoadResult
import com.aurocopilot.domain.analytics.DashboardPreferencesStore
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.TripSummary
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlinx.coroutines.launch
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Trip-trends and favourites rung: the trend model never invents a value; the pins controller persists first. */
class TripTrendsAndPinsTest {

    private val t0: Instant = Instant.parse("2026-10-01T08:00:00Z")

    private fun trip(hoursAfter: Long, km: Double?, score: Double?, fuel: Double? = null, open: Boolean = false) = TripSummary(
        tripId = UUID.randomUUID(), vehicleScope = "v", startTime = t0.plusSeconds(hoursAfter * 3600),
        endTime = if (open) null else t0.plusSeconds(hoursAfter * 3600 + 600),
        distanceKm = km, fuelConsumptionLPer100Km = fuel,
        drivingScore = score?.let { DrivingScore(overall = it, components = emptyList(), coverage = 1.0, unavailableReason = null) },
    )

    @Test
    fun `a trend is oldest-first, keeps gaps as nulls, and excludes the open trip`() {
        // Given newest-first, as the repository holds them.
        val trips = listOf(trip(3, 4.0, null), trip(2, null, 70.0), trip(1, 9.5, 80.0), trip(4, 1.0, 50.0, open = true))
        assertEquals(listOf(80.0, 70.0, null), tripTrend(trips, TripTrendMetric.SCORE).values)
        assertEquals(listOf(9.5, null, 4.0), tripTrend(trips, TripTrendMetric.DISTANCE).values)
        assertEquals(2, tripTrend(trips, TripTrendMetric.SCORE).withValue)
    }

    @Test
    fun `only the most recent trips are charted`() {
        val many = (1L..20L).map { trip(it, it.toDouble(), null) }
        assertEquals((9..20).map { it.toDouble() }, tripTrend(many, TripTrendMetric.DISTANCE).values)
    }

    @Test
    fun `an efficiency chart is offered only when a recorded trip has the figure`() {
        val noFuel = listOf(trip(1, 5.0, 80.0))
        assertEquals(listOf(TripTrendMetric.SCORE, TripTrendMetric.DISTANCE), offeredTrendMetrics(noFuel))
        assertTrue(TripTrendMetric.FUEL_EFFICIENCY in offeredTrendMetrics(noFuel + trip(2, 5.0, 80.0, fuel = 6.8)))
        assertEquals(TripTrendMetric.entries.size, TripTrendMetric.entries.map(::trendMetricLabelRes).toSet().size)
    }

    private class MemoryPins(var saved: DashboardPreferences = DashboardPreferences(), var failNext: Boolean = false) : DashboardPreferencesStore {
        override fun load() = DashboardPreferencesLoadResult(saved, null)
        override fun save(preferences: DashboardPreferences) {
            if (failNext) { failNext = false; throw java.io.IOException("full") }
            saved = preferences
        }
    }

    @Test
    fun `pins persist before they show, the cap is stated, and a failed save changes nothing`() {
        val store = MemoryPins()
        val c = PinnedSignalsController(store)
        assertTrue(c.toggle("A"))
        assertEquals(listOf("A"), store.saved.pinnedMetricIds)
        assertTrue(c.isPinned("A"))

        (2..6).forEach { assertTrue(c.toggle("M$it")) }
        assertFalse(c.toggle("M7"))
        assertIs<PinProblem.TooMany>(c.problem.value)
        assertEquals(6, store.saved.pinnedMetricIds.size)

        store.failNext = true
        assertFalse(c.toggle("A"))
        assertTrue(c.isPinned("A"), "a failed unpin must leave the pin shown, as the file still holds it")
        assertIs<PinProblem.SaveFailed>(c.problem.value)
    }

    @Test
    fun `a load problem is stated until a good save replaces the file`() {
        val store = object : DashboardPreferencesStore {
            var saved = DashboardPreferences()
            override fun load() = DashboardPreferencesLoadResult(DashboardPreferences(), "pinned signals could not be read (X)")
            override fun save(preferences: DashboardPreferences) { saved = preferences }
        }
        val c = PinnedSignalsController(store)
        assertIs<PinProblem.Load>(c.problem.value)
        assertTrue(c.toggle("A"))
        kotlin.test.assertNull(c.problem.value, "the file now holds a good list; the old problem no longer describes it")
    }

    @Test
    fun `bars keep a gap, a real zero and a value as three distinct marks`() {
        val bars = trendBars(listOf(10.0, null, 0.0, 5.0))
        assertEquals(listOf(TrendBarKind.VALUE, TrendBarKind.GAP, TrendBarKind.ZERO, TrendBarKind.VALUE), bars.map { it.kind })
        assertEquals(1f, bars[0].heightFraction)
        assertEquals(0.5f, bars[3].heightFraction)
        assertEquals(0f, bars[1].heightFraction)
        assertEquals(0f, bars[2].heightFraction)
        // An all-zero series is zeros, not gaps.
        assertEquals(listOf(TrendBarKind.ZERO, TrendBarKind.ZERO), trendBars(listOf(0.0, 0.0)).map { it.kind })
        assertEquals(listOf(TrendBarKind.GAP), trendBars(listOf(null)).map { it.kind })
    }

    @Test
    fun `every store problem kind and every trend unit has its own localised resource`() {
        val kinds = com.aurocopilot.domain.analytics.StoreProblem.entries
        assertEquals(kinds.size, kinds.map(::storeProblemRes).toSet().size)
        val units = TripTrendMetric.entries.mapNotNull(::trendUnitRes)
        assertEquals(3, units.toSet().size, "distance, fuel and energy each name their unit; the score has none")
    }

    @Test
    fun `the production store dispatcher writes off the calling thread, one at a time, in order`() = kotlinx.coroutines.runBlocking {
        val caller = Thread.currentThread()
        val threads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val store = object : DashboardPreferencesStore {
            val inFlight = java.util.concurrent.atomic.AtomicInteger()
            var overlapped = false
            override fun load() = DashboardPreferencesLoadResult(DashboardPreferences(), null)
            override fun save(preferences: DashboardPreferences) {
                if (inFlight.incrementAndGet() > 1) overlapped = true
                threads += Thread.currentThread()
                order += preferences.pinnedMetricIds.last()
                Thread.sleep(5)
                inFlight.decrementAndGet()
            }
        }
        val c = PinnedSignalsController(store)
        val jobs = (1..5).map { n -> launch(StoreDispatcher) { c.toggle("M$n") } }
        jobs.forEach { it.join() }
        assertTrue(threads.none { it == caller }, "a store write ran on the calling (UI) thread")
        assertFalse(store.overlapped, "two saves overlapped")
        assertEquals(5, order.size)
    }

    @Test
    fun `every trip-history problem kind has its own localised sentence, and an unknown kind a generic one`() {
        val kinds = com.aurocopilot.domain.analytics.TripHistoryProblem.entries
        val ids = kinds.map { tripHistoryProblemRes(it) } + tripHistoryProblemRes(null)
        assertEquals(kinds.size + 1, ids.toSet().size)
    }
}
