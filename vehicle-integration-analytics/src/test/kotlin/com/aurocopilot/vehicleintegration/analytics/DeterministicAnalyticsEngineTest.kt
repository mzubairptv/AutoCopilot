package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.DerivedMetric
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripSummary
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Analytics-rung tests (post-Sprint-27 extension): the [DeterministicAnalyticsEngine]'s
 * formulas, pinned to exact numbers. Every derived value the platform reports comes from
 * these functions, so each formula named in the implementation's KDoc is exercised here:
 * trapezoidal distance integration, sample-gap rejection, event counting with debounce,
 * coefficient-of-variation consistency, the weighted-and-renormalized driving score, and
 * the consumption/efficiency paths. Absent data must stay UNAVAILABLE with a reason —
 * never a fabricated zero (the rung's fail-closed rule).
 *
 * Pure Kotlin, no emulator, no adapter — the engine works on recorded samples only.
 */
class DeterministicAnalyticsEngineTest {

    private val t0: Instant = Instant.parse("2026-01-01T00:00:00Z")
    private val tripId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val engine = DeterministicAnalyticsEngine()

    // ------------------------------------------------------------------ fixtures

    private fun success(second: Long, value: Double): MetricValue.Success =
        MetricValue.Success(Value.NumberValue(value), t0.plusSeconds(second))

    private fun speedHistory(vararg samples: MetricValue.Success): Map<String, List<MetricValue.Success>> =
        mapOf(MetricIds.VEHICLE_SPEED to samples.toList())

    private fun trip(
        startTime: Instant = t0,
        endTime: Instant? = startTime.plusSeconds(600),
        durationSeconds: Long? = 600,
        distanceKm: Double? = null,
        idleSeconds: Long? = null,
        hardAccelerationEvents: Int? = null,
        hardBrakingEvents: Int? = null,
        speedConsistency: Double? = null,
        fuelConsumptionLPer100Km: Double? = null,
        energyConsumptionWhPerKm: Double? = null,
    ): TripSummary = TripSummary(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        tripId = tripId,
        vehicleScope = "test_vehicle",
        startTime = startTime,
        endTime = endTime,
        distanceKm = distanceKm,
        durationSeconds = durationSeconds,
        idleSeconds = idleSeconds,
        hardAccelerationEvents = hardAccelerationEvents,
        hardBrakingEvents = hardBrakingEvents,
        speedConsistency = speedConsistency,
        fuelConsumptionLPer100Km = fuelConsumptionLPer100Km,
        energyConsumptionWhPerKm = energyConsumptionWhPerKm,
    )

    private fun List<DerivedMetric>.metric(id: String): DerivedMetric =
        firstOrNull { it.metricId == id }
            ?: error("expected a derived metric '$id', got ${map { it.metricId }}")

    private fun number(metric: DerivedMetric): Double =
        (metric.value as? Value.NumberValue)?.v
            ?: error("expected a numeric value on '${metric.metricId}', was: ${metric.value}")

    // ------------------------------------------------------------------ distance

    @Test
    fun `finalizeTrip integrates distance trapezoidally and fills the summary`() {
        // Four samples, constant 5 m/s for 30 s: three 10 s gaps, each contributing
        // (5+5)/2 × 10 m = 50 m → 150 m = 0.15 km.
        val finalized = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(30)),
            speedHistory(success(0, 5.0), success(10, 5.0), success(20, 5.0), success(30, 5.0)),
        )
        assertEquals(0.15, finalized.distanceKm!!, 1e-9)
        assertEquals(30L, finalized.durationSeconds)
        // avg = distance / duration = 0.15 km / (30/3600 h) = 18 km/h; max = 5 × 3.6.
        assertEquals(18.0, finalized.avgSpeedKph!!, 1e-9)
        assertEquals(18.0, finalized.maxSpeedKph!!, 1e-9)
        // 5 m/s is above the idle threshold, so nothing counts as stationary.
        assertEquals(0L, finalized.idleSeconds)
        assertEquals(0, finalized.hardAccelerationEvents)
        assertEquals(0, finalized.hardBrakingEvents)
    }

    @Test
    fun `finalizeTrip sorts newest-first history - input order cannot change the numbers`() {
        val ascending = speedHistory(success(0, 4.0), success(10, 8.0), success(20, 2.0))
        val descending = speedHistory(success(20, 2.0), success(10, 8.0), success(0, 4.0))
        val trip = trip(endTime = t0.plusSeconds(20))

        val fromAscending = engine.finalizeTrip(trip, ascending)
        val fromDescending = engine.finalizeTrip(trip, descending)

        assertEquals(fromAscending.distanceKm, fromDescending.distanceKm)
        assertEquals(fromAscending.speedConsistency, fromDescending.speedConsistency)
        assertEquals(fromAscending.maxSpeedKph, fromDescending.maxSpeedKph)
    }

    @Test
    fun `sample gaps beyond the configured maximum are not integrated`() {
        // 30 s apart with a 10 s maxSampleGap: the stream is too sparse to claim motion.
        val finalized = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(30)),
            speedHistory(success(0, 10.0), success(30, 10.0)),
        )
        assertEquals(0.0, finalized.distanceKm!!, 1e-9)
        assertEquals(0L, finalized.idleSeconds)
        assertEquals(0, finalized.hardAccelerationEvents)
    }

    // ------------------------------------------------------------------ events

    @Test
    fun `hard accelerations and brakings are counted - and debounced as one manoeuvre`() {
        // Speed profile (m/s): 0→5→10→20→15→10→0 at t = 0,1,2,4,5,6,8 s.
        // Gaps: +5 (accel, count@1), +5 (within 2 s debounce, skipped), +10/2 s = +5
        // (count@4, 3 s after the first), -5 (brake, count@5), -5 (skipped), -10/2 s = -5
        // (count@8, 3 s after the first braking).
        val finalized = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(8)),
            speedHistory(
                success(0, 0.0),
                success(1, 5.0),
                success(2, 10.0),
                success(4, 20.0),
                success(5, 15.0),
                success(6, 10.0),
                success(8, 0.0),
            ),
        )
        assertEquals(2, finalized.hardAccelerationEvents)
        assertEquals(2, finalized.hardBrakingEvents)
    }

    @Test
    fun `speed consistency scores 100 at zero variation and 0 at twice the target CV`() {
        val steady = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(20)),
            speedHistory(success(0, 5.0), success(10, 5.0), success(20, 5.0)),
        )
        assertEquals(100.0, steady.speedConsistency!!, 1e-9)

        // [2, 10, 2] → mean 14/3, σ/μ ≈ 0.808 > 2 × 0.35 target → clamped to 0.
        val erratic = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(20)),
            speedHistory(success(0, 2.0), success(10, 10.0), success(20, 2.0)),
        )
        assertEquals(0.0, erratic.speedConsistency!!, 1e-9)
    }

    @Test
    fun `fewer than three moving samples yield no consistency number`() {
        val finalized = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(10)),
            speedHistory(success(0, 5.0), success(10, 5.0)),
        )
        assertNull(finalized.speedConsistency)
    }

    // ------------------------------------------------------------------ driving score

    @Test
    fun `a clean trip renormalizes by the available weight and reports its coverage`() {
        // Speed data present (events 0, consistency 100, no idling), consumption absent:
        // the four speed-derived components (weight 0.85) all score 100 → overall 100 at
        // coverage 0.85 — the missing efficiency weight must not drag the score to 85.
        val score = engine.scoreTrip(
            trip(
                durationSeconds = 600,
                hardAccelerationEvents = 0,
                hardBrakingEvents = 0,
                idleSeconds = 0,
                speedConsistency = 100.0,
            ),
            emptyMap(),
        )
        assertEquals(0.85, score.coverage, 1e-9)
        assertEquals(100.0, score.overall!!, 1e-9)
        assertNull(score.unavailableReason)
    }

    @Test
    fun `bad event rates pull the score down proportionally`() {
        // 4 hard accelerations in one hour → 100 − 25 × 4 = 0 for that component
        // (weight 0.25); the other three available components score 100. Available
        // weight 0.85 → overall = (0 × 0.25 + 100 × 0.6) / 0.85 = 60 / 0.85.
        val score = engine.scoreTrip(
            trip(
                durationSeconds = 3600,
                hardAccelerationEvents = 4,
                hardBrakingEvents = 0,
                idleSeconds = 0,
                speedConsistency = 100.0,
            ),
            emptyMap(),
        )
        assertEquals(60.0 / 0.85, score.overall!!, 1e-9)
        assertEquals(0.85, score.coverage, 1e-9)
    }

    @Test
    fun `idling half the trip scores zero on the idle component`() {
        val score = engine.scoreTrip(
            trip(
                durationSeconds = 600,
                hardAccelerationEvents = 0,
                hardBrakingEvents = 0,
                idleSeconds = 300,
                speedConsistency = 100.0,
            ),
            emptyMap(),
        )
        // (100 × 0.25 + 100 × 0.25 + 100 × 0.2 + 0 × 0.15) / 0.85 = 70 / 0.85.
        assertEquals(70.0 / 0.85, score.overall!!, 1e-9)
    }

    @Test
    fun `a trip with no data has no score - and says why, never a zero`() {
        val score = engine.scoreTrip(
            trip(durationSeconds = null, endTime = t0.plusSeconds(90)),
            emptyMap(),
        )
        assertNull(score.overall)
        assertNotNull(score.unavailableReason)
        assertEquals(0.0, score.coverage, 1e-9)
        assertTrue(score.components.none { it.available })
        assertTrue(score.components.all { it.score == null && it.unavailableReason != null })
    }

    @Test
    fun `trips below the scoring floor get no event-rate component`() {
        // 30 s < the 60 s floor: an event rate extrapolated from half a minute would be a
        // made-up number, so the component is UNAVAILABLE rather than extreme.
        val score = engine.scoreTrip(
            trip(
                durationSeconds = 30,
                hardAccelerationEvents = 1,
                hardBrakingEvents = 0,
                idleSeconds = 0,
                speedConsistency = 100.0,
            ),
            emptyMap(),
        )
        val acceleration = score.components.first { it.id == "smooth_acceleration" }
        assertFalse(acceleration.available)
        assertNotNull(acceleration.unavailableReason)
    }

    @Test
    fun `efficiency scores against the configured reference and is unavailable without one`() {
        val efficientTrip = trip(
            durationSeconds = 600,
            hardAccelerationEvents = 0,
            hardBrakingEvents = 0,
            idleSeconds = 0,
            speedConsistency = 100.0,
            fuelConsumptionLPer100Km = 12.5,
        )

        // No reference configured: the component states the missing reference instead of
        // inventing a target.
        val withoutReference = engine.scoreTrip(efficientTrip, emptyMap())
        val missing = withoutReference.components.first { it.id == "efficiency" }
        assertFalse(missing.available)
        assertEquals("no efficiency reference configured", missing.unavailableReason)
        assertEquals(100.0, withoutReference.overall!!, 1e-9) // 0.85 → renormalized

        // Reference 10 L/100km vs actual 12.5 → 100 × 10 / 12.5 = 80; full coverage.
        val withReference = DeterministicAnalyticsEngine(
            AnalyticsEngineConfig(referenceFuelConsumptionLPer100Km = 10.0),
        ).scoreTrip(efficientTrip, emptyMap())
        val scored = withReference.components.first { it.id == "efficiency" }
        assertTrue(scored.available)
        assertEquals(80.0, scored.score!!, 1e-9)
        // 85 (speed components) + 80 × 0.15 = 97 at full coverage.
        assertEquals(97.0, withReference.overall!!, 1e-9)
        assertEquals(1.0, withReference.coverage, 1e-9)
    }

    @Test
    fun `a vehicle with no consumption signal states that absence on the efficiency component`() {
        val score = engine.scoreTrip(
            trip(durationSeconds = 600, hardAccelerationEvents = 0, hardBrakingEvents = 0, idleSeconds = 0, speedConsistency = 100.0),
            emptyMap(),
        )
        val efficiency = score.components.first { it.id == "efficiency" }
        assertFalse(efficiency.available)
        assertEquals("vehicle exposes no fuel/energy-rate signal", efficiency.unavailableReason)
    }

    @Test
    fun `every component carries its formula and the weights partition 1_0`() {
        val score = engine.scoreTrip(trip(durationSeconds = 600), emptyMap())
        assertTrue(score.components.all { it.formula.isNotBlank() })
        assertEquals(setOf("smooth_acceleration", "braking_behavior", "speed_consistency", "idle_time", "efficiency"), score.components.map { it.id }.toSet())
        assertEquals(1.0, score.components.sumOf { it.weight }, 1e-9)
    }

    // ------------------------------------------------------------------ consumption

    @Test
    fun `finalizeTrip computes fuel consumption from the fuel-rate signal`() {
        // 10 m/s for 360 s → 3.6 km (speed samples every 10 s, the maxSampleGap budget);
        // six 8.0 L/h rate samples → 0.8 L used → 0.8 / 3.6 × 100 = 22.22 L/100km.
        val speeds = (0..36).map { success(it * 10L, 10.0) }
        val rates = (0..5).map { success(it * 60L, 8.0) }
        val history = mapOf(
            MetricIds.VEHICLE_SPEED to speeds,
            "ENGINE_FUEL_RATE" to rates,
        )
        val finalized = engine.finalizeTrip(trip(endTime = t0.plusSeconds(360)), history)
        assertEquals(22.222, finalized.fuelConsumptionLPer100Km!!, 1e-3)
    }

    @Test
    fun `finalizeTrip computes energy consumption from the battery-power signal`() {
        // 20 kW for 0.1 h → 2 kWh = 2000 Wh over 3.6 km (10 s speed cadence) → 555.6 Wh/km.
        val speeds = (0..36).map { success(it * 10L, 10.0) }
        val powers = (0..5).map { success(it * 60L, 20.0) }
        val history = mapOf(
            MetricIds.VEHICLE_SPEED to speeds,
            "HV_BATTERY_POWER_KW" to powers,
        )
        val finalized = engine.finalizeTrip(trip(endTime = t0.plusSeconds(360)), history)
        assertEquals(555.56, finalized.energyConsumptionWhPerKm!!, 1e-2)
    }

    @Test
    fun `too few rate samples yield no consumption number`() {
        val speeds = (0..36).map { success(it * 10L, 10.0) }
        val rates = listOf(success(0, 8.0), success(60, 8.0)) // < 5 samples
        val finalized = engine.finalizeTrip(
            trip(endTime = t0.plusSeconds(360)),
            mapOf(MetricIds.VEHICLE_SPEED to speeds, "ENGINE_FUEL_RATE" to rates),
        )
        assertNull(finalized.fuelConsumptionLPer100Km)
    }

    // ------------------------------------------------------------------ derived metrics

    @Test
    fun `computeDerivedMetrics materializes trip metrics for the open trip`() {
        val currentTrip = trip(endTime = null, durationSeconds = null)
        val snapshot = TelemetrySnapshot(
            vehicleScope = "test_vehicle",
            timestamp = t0.plusSeconds(10),
            metrics = mapOf(MetricIds.VEHICLE_SPEED to success(10, 5.0)),
        )
        val derived = engine.computeDerivedMetrics(
            snapshot,
            speedHistory(success(0, 5.0), success(10, 5.0)),
            currentTrip,
        )

        // 50 m travelled → 0.05 km; 10 s duration; 18 km/h average and max.
        assertEquals(0.05, number(derived.metric(MetricIds.DERIVED_TRIP_DISTANCE)), 1e-9)
        assertEquals(10.0, number(derived.metric(MetricIds.DERIVED_TRIP_DURATION)), 1e-9)
        assertEquals(18.0, number(derived.metric(MetricIds.DERIVED_TRIP_MAX_SPEED)), 1e-9)
        assertEquals(0.0, number(derived.metric(MetricIds.DERIVED_IDLE_TIME)), 1e-9)

        // The score is present and explainable; only the idle component had data, so the
        // coverage is 0.15 and the computation text states it.
        val score = derived.metric(MetricIds.DERIVED_DRIVING_SCORE)
        assertTrue(score.available)
        assertEquals(100.0, number(score), 1e-9)
        assertTrue(score.computation.contains("15%"), "was: ${score.computation}")
    }

    @Test
    fun `computeDerivedMetrics reports an unavailable score instead of a number`() {
        // The trip opens exactly at this sample: duration 0, no scoreable component, so the
        // score is UNAVAILABLE with a reason — the fail-closed path, not a zero.
        val currentTrip = trip(startTime = t0, endTime = null, durationSeconds = null)
        val snapshot = TelemetrySnapshot(
            vehicleScope = "test_vehicle",
            timestamp = t0,
            metrics = mapOf(MetricIds.VEHICLE_SPEED to success(0, 3.0)),
        )
        val derived = engine.computeDerivedMetrics(snapshot, speedHistory(success(0, 3.0)), currentTrip)

        val score = derived.metric(MetricIds.DERIVED_DRIVING_SCORE)
        assertFalse(score.available)
        assertNull(score.value)
        assertNotNull(score.unavailableReason)
    }

    @Test
    fun `computeDerivedMetrics invents nothing without a trip or an efficiency source`() {
        val snapshot = TelemetrySnapshot(
            vehicleScope = "test_vehicle",
            timestamp = t0.plusSeconds(10),
            metrics = mapOf(MetricIds.VEHICLE_SPEED to success(10, 5.0)),
        )
        assertTrue(engine.computeDerivedMetrics(snapshot, speedHistory(success(0, 5.0)), null).isEmpty())

        val openTripDerived = engine.computeDerivedMetrics(
            snapshot,
            speedHistory(success(0, 5.0), success(10, 5.0)),
            trip(endTime = null, durationSeconds = null),
        )
        assertTrue(openTripDerived.none { it.metricId == MetricIds.DERIVED_FUEL_EFFICIENCY })
        assertTrue(openTripDerived.none { it.metricId == MetricIds.DERIVED_ENERGY_EFFICIENCY })
    }

    @Test
    fun `rolling fuel efficiency divides by the distance of the same samples, idle included`() {
        // Fuel/range/oil rung bug fix: 6 L/h averaged over every sample, half of them stopped and
        // half at 20 m/s (72 km/h), is 6 L/h over a mean 36 km/h = 16.67 L/100km. Averaging only the
        // moving samples (the old code) divided by 72 km/h and stated half the real consumption.
        val now = 300L
        val speeds = (0..9).map { success(now - 290 + it * 30L, if (it % 2 == 0) 0.0 else 20.0) }
        val rates = (0..9).map { success(now - 290 + it * 30L, 6.0) }
        val snapshot = TelemetrySnapshot(vehicleScope = "test_vehicle", timestamp = t0.plusSeconds(now), metrics = emptyMap())
        val derived = engine.computeDerivedMetrics(
            snapshot,
            mapOf(MetricIds.VEHICLE_SPEED to speeds, "ENGINE_FUEL_RATE" to rates),
            null,
        )
        val efficiency = derived.single { it.metricId == MetricIds.DERIVED_FUEL_EFFICIENCY }
        assertEquals(16.667, (efficiency.value as Value.NumberValue).v, 1e-3)
    }

    @Test
    fun `a window spent stopped states no fuel efficiency`() {
        val speeds = (0..9).map { success(10 + it * 30L, 0.0) }
        val rates = (0..9).map { success(10 + it * 30L, 0.8) }
        val snapshot = TelemetrySnapshot(vehicleScope = "test_vehicle", timestamp = t0.plusSeconds(300), metrics = emptyMap())
        val derived = engine.computeDerivedMetrics(
            snapshot,
            mapOf(MetricIds.VEHICLE_SPEED to speeds, "ENGINE_FUEL_RATE" to rates),
            null,
        )
        assertTrue(derived.none { it.metricId == MetricIds.DERIVED_FUEL_EFFICIENCY }, "idle burn has no L/100km")
    }

    @Test
    fun `finalizeTrip refuses an in-progress trip`() {
        val inProgress = trip(endTime = null, durationSeconds = null)
        assertFailsWith<IllegalArgumentException> {
            engine.finalizeTrip(inProgress, emptyMap())
        }
    }
}
