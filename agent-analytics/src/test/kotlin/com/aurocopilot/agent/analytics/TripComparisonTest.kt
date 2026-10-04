package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.ScoreComponentIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Trip comparison tests (Phase 12).
 *
 * The property under test is restraint: this class produces a CLAIM, and a claim about a
 * driver's behaviour that the stored data does not support is worse than no claim. So the
 * tests spend most of their weight on what must NOT be produced — a delta where one side is
 * missing, a direction from a jitter-sized change, a claim without a delta behind it.
 */
class TripComparisonTest {

    @Test
    fun `a delta exists only where BOTH trips carry the field`() {
        val previous = analyticsTrip("p", avgSpeedKph = 30.0, idleSeconds = null)
        val latest = analyticsTrip("l", avgSpeedKph = 36.0, idleSeconds = 40)

        val result = TripComparison.compare(latest, previous)

        val keys = result.deltas.map { it.comparisonKey }
        assertTrue(TripComparison.COMPARISON_AVG_SPEED_KPH in keys)
        assertFalse(
            TripComparison.COMPARISON_IDLE_SECONDS in keys,
            "a one-sided figure must produce no delta and no insight",
        )
    }

    @Test
    fun `two trips sharing nothing comparable yield an EMPTY result, not a zero-filled one`() {
        val blank = analyticsTrip(
            "b",
            distanceKm = null,
            durationSeconds = null,
            avgSpeedKph = null,
            maxSpeedKph = null,
            idleSeconds = null,
            hardAccelerationEvents = null,
            hardBrakingEvents = null,
            overallScore = null,
        )
        val result = TripComparison.compare(blank, blank.copy())
        assertTrue(result.isEmpty)
    }

    @Test
    fun `direction comes from the named better-is map, not from the sign of the change`() {
        val lowerIdle = TripComparison.compare(
            latest = analyticsTrip("l", idleSeconds = 20),
            previous = analyticsTrip("p", idleSeconds = 60),
        ).deltas.single { it.comparisonKey == TripComparison.COMPARISON_IDLE_SECONDS }
        assertEquals(DeltaDirection.BETTER, lowerIdle.direction)

        val moreBraking = TripComparison.compare(
            latest = analyticsTrip("l", hardBrakingEvents = 4),
            previous = analyticsTrip("p", hardBrakingEvents = 1),
        ).deltas.single { it.comparisonKey == TripComparison.COMPARISON_HARD_BRAKINGS }
        assertEquals(DeltaDirection.WORSE, moreBraking.direction)
    }

    @Test
    fun `distance and duration move but are neither better nor worse`() {
        val longer = TripComparison.compare(
            latest = analyticsTrip("l", distanceKm = 5.0),
            previous = analyticsTrip("p", distanceKm = 2.0),
        ).deltas.single { it.comparisonKey == TripComparison.COMPARISON_DISTANCE_KM }
        assertEquals(DeltaDirection.NEUTRAL, longer.direction)
    }

    @Test
    fun `a change inside the absolute floor produces NO delta at all`() {
        // Idle 30 s -> 27 s is a 10% RELATIVE move, so the relative band alone would call
        // it an improvement. The absolute floor is the coarser guard that refuses it: three
        // seconds of idle is not a driving-behaviour change.
        val result = TripComparison.compare(
            latest = analyticsTrip("l", idleSeconds = 27),
            previous = analyticsTrip("p", idleSeconds = 30),
        )
        assertTrue(
            result.deltas.none { it.comparisonKey == TripComparison.COMPARISON_IDLE_SECONDS },
            "a sub-floor difference must not be narrated",
        )
    }

    @Test
    fun `a large change on a small base is still a direction, not a fluke`() {
        val result = TripComparison.compare(
            latest = analyticsTrip("l", avgSpeedKph = 1.0),
            previous = analyticsTrip("p", avgSpeedKph = 30.0),
        )
        val delta = result.deltas.single { it.comparisonKey == TripComparison.COMPARISON_AVG_SPEED_KPH }
        assertEquals(DeltaDirection.WORSE, delta.direction)
    }

    @Test
    fun `the score delta uses the recorded overall, and an unscored trip yields none`() {
        val scored = TripComparison.compare(
            latest = analyticsTrip("l", overallScore = 90.0),
            previous = analyticsTrip("p", overallScore = 80.0),
        ).deltas.single { it.comparisonKey == TripComparison.COMPARISON_SCORE }
        assertEquals(DeltaDirection.BETTER, scored.direction)
        assertEquals(10.0, scored.change)

        val partial = TripComparison.compare(
            latest = analyticsTrip("l", overallScore = null),
            previous = analyticsTrip("p", overallScore = 80.0),
        )
        assertTrue(partial.deltas.none { it.comparisonKey == TripComparison.COMPARISON_SCORE })
    }

    @Test
    fun `efficiency compares only when both trips carry a consumption measurement`() {
        val both = TripComparison.compare(
            latest = analyticsTrip("l", fuelConsumptionLPer100Km = 6.0),
            previous = analyticsTrip("p", fuelConsumptionLPer100Km = 7.5),
        ).deltas.single { it.comparisonKey == TripComparison.COMPARISON_EFFICIENCY_L_PER_100KM }
        assertEquals(DeltaDirection.BETTER, both.direction, "less fuel per 100 km is better")

        val oneSide = TripComparison.compare(
            latest = analyticsTrip("l", fuelConsumptionLPer100Km = null),
            previous = analyticsTrip("p", fuelConsumptionLPer100Km = 7.5),
        )
        assertTrue(oneSide.isEmpty || oneSide.deltas.none {
            it.comparisonKey == TripComparison.COMPARISON_EFFICIENCY_L_PER_100KM
        })
    }

    @Test
    fun `every delta carries both figures it was derived from`() {
        val delta = TripComparison.compare(
            latest = analyticsTrip("l", avgSpeedKph = 36.0),
            previous = analyticsTrip("p", avgSpeedKph = 30.0),
        ).deltas.single { it.comparisonKey == TripComparison.COMPARISON_AVG_SPEED_KPH }
        assertEquals(30.0, delta.previous)
        assertEquals(36.0, delta.latest)
        assertEquals(6.0, delta.change)
    }

    @Test
    fun `electric consumption is compared in the better-is direction too`() {
        // Wh/km is the EV analogue of L/100 km, and lower is better for both. A missing
        // direction entry would silently narrate an efficiency gain as a neutral change.
        val improved = TripComparison.compare(
            latest = analyticsTrip("l", energyConsumptionWhPerKm = 140.0),
            previous = analyticsTrip("p", energyConsumptionWhPerKm = 170.0),
        ).deltas.single {
            it.comparisonKey == TripComparison.COMPARISON_EFFICIENCY_WH_PER_KM
        }
        assertEquals(DeltaDirection.BETTER, improved.direction)
    }

    @Test
    fun `component ids used by the narrator are the ones the engine actually emits`() {
        // The narration table and the score component namespace must not drift: a typo here
        // would silently degrade a "why was my score lower" answer to a raw id.
        assertEquals("braking_behavior", ScoreComponentIds.BRAKING_BEHAVIOR)
        assertEquals("smooth_acceleration", ScoreComponentIds.SMOOTH_ACCELERATION)
        assertNull(TripComparison.ABSOLUTE_FLOORS[ScoreComponentIds.BRAKING_BEHAVIOR])
        val score: DrivingScore = analyticsScore(70.0)
        assertEquals(70.0, score.components.single().score)
    }
}