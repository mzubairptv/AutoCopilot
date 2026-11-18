package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.TripSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Trip-insights rung (ADR-142): the Trips charts never invent a value, a zero, or a rate. */
class TripInsightsTest {

    private val utc: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 11, 18)

    private fun trip(
        start: String,
        km: Double? = 5.0,
        duration: Long? = 600,
        idle: Long? = 60,
        brakes: Int? = 0,
        accels: Int? = 0,
        open: Boolean = false,
    ): TripSummary {
        val at = Instant.parse(start)
        return TripSummary(
            tripId = UUID.randomUUID(), vehicleScope = "v", startTime = at,
            endTime = if (open) null else at.plusSeconds(duration ?: 600),
            distanceKm = km, durationSeconds = duration, idleSeconds = idle,
            hardBrakingEvents = brakes, hardAccelerationEvents = accels,
        )
    }

    // ------------------------------------------------------------------ distance per day

    @Test
    fun `seven days oldest first, ending today`() {
        val days = dailyDistance(emptyList(), today, utc)
        assertEquals(7, days.size)
        assertEquals(today.minusDays(6), days.first().date)
        assertEquals(today, days.last().date)
    }

    @Test
    fun `a day with no trip is no-trip, never zero kilometres`() {
        val days = dailyDistance(emptyList(), today, utc)
        assertTrue(days.all { it.kind == DayDistanceKind.NO_TRIP && it.km == null && it.trips == 0 })
    }

    @Test
    fun `a day's trips are summed, and a day whose trips carry no distance is no-figure`() {
        val trips = listOf(
            trip("2026-11-18T08:00:00Z", km = 4.0),
            trip("2026-11-18T17:30:00Z", km = 6.5),
            trip("2026-11-17T09:00:00Z", km = null),
        )
        val days = dailyDistance(trips, today, utc)
        val todayBar = days.last()
        assertEquals(DayDistanceKind.VALUE, todayBar.kind)
        assertEquals(10.5, todayBar.km!!, 1e-9)
        assertEquals(2, todayBar.trips)
        assertFalse(todayBar.partial)
        val yesterday = days[5]
        assertEquals(DayDistanceKind.NO_FIGURE, yesterday.kind)
        assertNull(yesterday.km)
        assertEquals(1, yesterday.trips)
    }

    @Test
    fun `a day where only some trips carry a distance is a partial bar`() {
        val trips = listOf(trip("2026-11-18T08:00:00Z", km = 3.0), trip("2026-11-18T09:00:00Z", km = null))
        val bar = dailyDistance(trips, today, utc).last()
        assertEquals(DayDistanceKind.VALUE, bar.kind)
        assertEquals(3.0, bar.km!!, 1e-9)
        assertTrue(bar.partial)
        assertEquals(1, bar.tripsWithDistance)
    }

    @Test
    fun `a real zero-distance trip is a value of zero, not a missing day`() {
        val bar = dailyDistance(listOf(trip("2026-11-18T08:00:00Z", km = 0.0)), today, utc).last()
        assertEquals(DayDistanceKind.VALUE, bar.kind)
        assertEquals(0.0, bar.km!!, 1e-9)
    }

    @Test
    fun `the open trip and trips older than the window are not counted`() {
        val trips = listOf(trip("2026-11-18T08:00:00Z", km = 9.0, open = true), trip("2026-11-01T08:00:00Z", km = 50.0))
        assertTrue(dailyDistance(trips, today, utc).all { it.kind == DayDistanceKind.NO_TRIP })
    }

    @Test
    fun `a trip belongs to the local day it started`() {
        // 22:30 UTC on the 17th is already the 18th in Pakistan (UTC+5).
        val karachi = ZoneId.of("Asia/Karachi")
        val days = dailyDistance(listOf(trip("2026-11-17T22:30:00Z", km = 2.0)), today, karachi)
        assertEquals(DayDistanceKind.VALUE, days.last().kind)
        assertEquals(DayDistanceKind.NO_TRIP, days[5].kind)
    }

    @Test
    fun `a negative distance is no figure, as in the habits`() {
        val bar = dailyDistance(listOf(trip("2026-11-18T08:00:00Z", km = -3.0)), today, utc).last()
        assertEquals(DayDistanceKind.NO_FIGURE, bar.kind)
        assertNull(habitRates(listOf(trip("2026-11-18T08:00:00Z", km = -3.0))))
    }

    @Test
    fun `every score badge's text meets 4 point 5 to 1`() {
        ScoreBand.entries.forEach { band ->
            val fill = com.aurocopilot.ui.analytics.theme.scoreBandColor(band)
            val ratio = contrastRatio(badgeTextColor(fill), fill)
            assertTrue(ratio >= 4.5f, "$band badge contrast $ratio")
        }
    }

    @Test
    fun `the time tile counts the trips that carried a duration`() {
        val totals = tripTotals(listOf(trip("2026-11-18T08:00:00Z", duration = 600), trip("2026-11-17T08:00:00Z", duration = null)))
        assertEquals(1, totals.tripsWithDuration)
        assertEquals(2, totals.trips)
    }

    @Test
    fun `a window of no days is refused`() {
        assertFailsWith<IllegalArgumentException> { dailyDistance(emptyList(), today, utc, days = 0) }
    }

    // ------------------------------------------------------------------ moving vs idle

    @Test
    fun `moving and idle are summed over trips with both figures, and coverage is stated`() {
        val trips = listOf(
            trip("2026-11-18T08:00:00Z", duration = 600, idle = 120),
            trip("2026-11-17T08:00:00Z", duration = 900, idle = 0),
            trip("2026-11-16T08:00:00Z", duration = 300, idle = null),
        )
        val split = timeSplit(trips)!!
        assertEquals(1380L, split.movingSeconds)
        assertEquals(120L, split.idleSeconds)
        assertEquals(2, split.trips)
        assertEquals(3, split.ofTrips)
        assertEquals(120.0 / 1500.0, split.idleFraction!!, 1e-9)
    }

    @Test
    fun `an inconsistent trip is left out and counted, never clamped`() {
        val trips = listOf(trip("2026-11-18T08:00:00Z", duration = 100, idle = 400), trip("2026-11-17T08:00:00Z", duration = 600, idle = 60))
        val split = timeSplit(trips)!!
        assertEquals(1, split.trips)
        assertEquals(1, split.skipped)
        assertEquals(540L, split.movingSeconds)
    }

    @Test
    fun `no split without a trip carrying both figures, and none for a zero-time total`() {
        assertNull(timeSplit(listOf(trip("2026-11-18T08:00:00Z", idle = null))))
        assertNull(timeSplit(emptyList()))
        assertNull(timeSplit(listOf(trip("2026-11-18T08:00:00Z", duration = 0, idle = 0)))!!.idleFraction)
    }

    // ------------------------------------------------------------------ habits

    @Test
    fun `habit rates cover trips with distance and both counts`() {
        val trips = listOf(
            trip("2026-11-18T08:00:00Z", km = 12.0, brakes = 2, accels = 1),
            trip("2026-11-17T08:00:00Z", km = 8.0, brakes = 1, accels = 0),
            trip("2026-11-16T08:00:00Z", km = 5.0, brakes = null, accels = 3),
        )
        val habits = habitRates(trips)!!
        assertEquals(3, habits.hardBrakings)
        assertEquals(1, habits.hardAccelerations)
        assertEquals(20.0, habits.km, 1e-9)
        assertEquals(2, habits.trips)
        assertEquals(3, habits.ofTrips)
        assertEquals(15.0, habits.brakingsPer100Km!!, 1e-9)
        assertEquals(5.0, habits.accelerationsPer100Km!!, 1e-9)
    }

    @Test
    fun `below the minimum distance no per-100-km rate is offered`() {
        val habits = habitRates(listOf(trip("2026-11-18T08:00:00Z", km = 0.4, brakes = 1, accels = 0)))!!
        assertFalse(habits.enoughDistance)
        assertNull(habits.brakingsPer100Km)
        assertNull(habits.accelerationsPer100Km)
        assertEquals(1, habits.hardBrakings)
    }

    @Test
    fun `no habits without a trip carrying all three figures`() {
        assertNull(habitRates(listOf(trip("2026-11-18T08:00:00Z", km = null))))
        assertNull(habitRates(emptyList()))
    }

    // ------------------------------------------------------------------ the trend line

    @Test
    fun `a missing trip breaks the line instead of joining across it`() {
        val axis = AxisRange(0.0, 100.0, listOf(0.0, 100.0))
        val points = trendPoints(listOf(80.0, 70.0, null, 60.0, 90.0), axis)
        assertNull(points[2].fraction)
        assertEquals(0.8f, points[0].fraction!!, 1e-6f)
        val runs = trendRuns(points)
        assertEquals(listOf(listOf(0, 1), listOf(3, 4)), runs.map { run -> run.map { it.index } })
    }

    @Test
    fun `a lone known point is its own run, and an all-missing trend has none`() {
        val axis = AxisRange(0.0, 10.0, listOf(0.0, 10.0))
        assertEquals(listOf(listOf(1)), trendRuns(trendPoints(listOf(null, 4.0, null), axis)).map { r -> r.map { it.index } })
        assertTrue(trendRuns(trendPoints(listOf(null, null), axis)).isEmpty())
    }

    @Test
    fun `a score is drawn on its fixed scale, other figures from zero`() {
        val score = trendAxis(TripTrendMetric.SCORE, listOf(62.0, 90.0))
        assertEquals(0.0, score.min)
        assertEquals(100.0, score.max)
        val distance = trendAxis(TripTrendMetric.DISTANCE, listOf(2.1, 15.4, null))
        assertEquals(0.0, distance.min)
        assertTrue(distance.max >= 15.4)
        // Nothing but zeros or gaps still yields a drawable axis.
        assertTrue(trendAxis(TripTrendMetric.DISTANCE, listOf(0.0, null)).max > 0.0)
    }
}
