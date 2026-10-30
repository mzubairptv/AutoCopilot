package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.MotionCalibration
import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.MotionSpeedSource
import com.aurocopilot.domain.analytics.RawMotionReading
import com.aurocopilot.domain.analytics.RoadRoughness
import com.aurocopilot.domain.analytics.Vec3
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-D3 (ADR-120): the pure motion pipeline on synthetic readings — calibration at several mounting
 * angles, harsh braking and cornering (held, debounced, a pothole rejected), road roughness, the GPS
 * accuracy gate and the driver's speeding measure. Anything not measured is null, never 0.
 */
class MotionAnalyticsTest {

    private val g = 9.80665
    private var t = Instant.parse("2026-10-30T10:00:00Z")
    private fun tick(ms: Long = 100) { t = t.plusMillis(ms) }

    /** A mounting: the device's "up" and "forward" in its own frame (orthonormal). */
    private class Mount(val up: Vec3, val forward: Vec3) {
        val lateral: Vec3 = up cross forward
    }

    private fun mountAt(degrees: Double): Mount {
        val r = Math.toRadians(degrees)
        // Tilted about the device x axis by [degrees]; forward along x.
        val up = Vec3(0.0, kotlin.math.sin(r), kotlin.math.cos(r))
        return Mount(up, Vec3(1.0, 0.0, 0.0))
    }

    private fun reading(m: Mount, longG: Double = 0.0, latG: Double = 0.0, vertG: Double = 0.0, yawDps: Double = 0.0, gps: Double? = null, acc: Double? = null) =
        RawMotionReading(
            timestamp = t,
            linearAcceleration = m.forward * (longG * g) + m.lateral * (latG * g) + m.up * (vertG * g),
            gravity = m.up * g,
            rotationRate = m.up * Math.toRadians(yawDps),
            gpsSpeedMps = gps,
            gpsAccuracyM = acc,
        )

    private val off = MotionSettings()

    /** Parks 2.5 s, then a straight speed-up of 0.26 g for 0.7 s: calibrated. */
    private fun calibrate(a: MotionAnalytics, m: Mount) {
        repeat(25) { a.accept(reading(m), 0.0, off); tick() }
        var v = 0.0
        repeat(8) { v += 0.25; a.accept(reading(m, longG = 0.26), v, off); tick() }
    }

    @Test
    fun `calibration finds down while parked and forward on a straight speed-up, at several mountings`() {
        for (angle in listOf(0.0, 25.0, 60.0, 90.0)) {
            val a = MotionAnalytics()
            val m = mountAt(angle)
            assertEquals(MotionCalibration.WAITING_TO_PARK, a.report.value.calibration)
            repeat(25) { a.accept(reading(m), 0.0, off); tick() }
            assertEquals(MotionCalibration.WAITING_FOR_STRAIGHT_ACCELERATION, a.report.value.calibration, "angle $angle")
            var v = 0.0
            repeat(8) { v += 0.25; a.accept(reading(m, longG = 0.26), v, off); tick() }
            assertEquals(MotionCalibration.CALIBRATED, a.report.value.calibration, "angle $angle")
            assertEquals(0, a.report.value.harshBraking)
        }
    }

    @Test
    fun `forward is never learned without a rising measured speed, or while turning`() {
        val a = MotionAnalytics()
        val m = mountAt(30.0)
        repeat(25) { a.accept(reading(m), 0.0, off); tick() }
        repeat(10) { a.accept(reading(m, longG = 0.3), null, off); tick() } // no speed at all
        repeat(10) { a.accept(reading(m, longG = 0.3, yawDps = 20.0), 5.0 + it, off); tick() } // turning
        assertEquals(MotionCalibration.WAITING_FOR_STRAIGHT_ACCELERATION, a.report.value.calibration)
        assertNull(a.report.value.harshBraking, "no harsh events before calibration")
    }

    @Test
    fun `harsh braking and cornering are held, debounced, and a pothole is not braking`() {
        val a = MotionAnalytics()
        val m = mountAt(40.0)
        calibrate(a, m)
        // Ordinary braking 0.2 g: nothing.
        repeat(10) { a.accept(reading(m, longG = -0.2), 10.0, off); tick() }
        // 0.5 g held 400 ms: one.
        repeat(5) { a.accept(reading(m, longG = -0.5), 10.0, off); tick() }
        repeat(3) { a.accept(reading(m), 10.0, off); tick() }
        // Again within the 2 s debounce: still one.
        repeat(5) { a.accept(reading(m, longG = -0.5), 10.0, off); tick() }
        assertEquals(1, a.report.value.harshBraking)
        repeat(25) { a.accept(reading(m), 10.0, off); tick() }
        // A pothole: a deceleration spike WITH a vertical jolt — not braking.
        repeat(5) { a.accept(reading(m, longG = -0.5, vertG = 0.6), 10.0, off); tick() }
        assertEquals(1, a.report.value.harshBraking)
        repeat(25) { a.accept(reading(m), 10.0, off); tick() }
        // A 50 ms blip is not held long enough.
        a.accept(reading(m, longG = -0.6), 10.0, off); tick(50)
        a.accept(reading(m), 10.0, off); tick()
        assertEquals(1, a.report.value.harshBraking)
        // Cornering 0.5 g held: one.
        repeat(5) { a.accept(reading(m, latG = 0.5), 10.0, off); tick() }
        assertEquals(1, a.report.value.harshCornering)
    }

    @Test
    fun `road roughness from the vertical RMS in one-second windows`() {
        val a = MotionAnalytics()
        val m = mountAt(10.0)
        assertNull(a.report.value.roughness)
        repeat(25) { a.accept(reading(m), 0.0, off); tick() } // finds down
        repeat(12) { i -> a.accept(reading(m, vertG = if (i % 2 == 0) 0.02 else -0.02), 8.0, off); tick() }
        assertEquals(RoadRoughness.SMOOTH, a.report.value.roughness)
        repeat(12) { i -> a.accept(reading(m, vertG = if (i % 2 == 0) 0.1 else -0.1), 8.0, off); tick() }
        assertEquals(RoadRoughness.MODERATE, a.report.value.roughness)
        repeat(12) { i -> a.accept(reading(m, vertG = if (i % 2 == 0) 0.3 else -0.3), 8.0, off); tick() }
        assertEquals(RoadRoughness.ROUGH, a.report.value.roughness)
    }

    @Test
    fun `speeding uses the vehicle speed, GPS only when the vehicle has none, and never inaccurate GPS`() {
        val m = mountAt(0.0)
        val limit80 = MotionSettings(speedLimitKph = 80)
        // Vehicle speed 25 m/s (90 km/h) for 10 s: 10 s above the limit.
        val a = MotionAnalytics()
        assertNull(a.report.value.speedingSeconds)
        repeat(11) { a.accept(reading(m), 25.0, limit80); tick(1_000) }
        assertEquals(10L, a.report.value.speedingSeconds)
        assertEquals(MotionSpeedSource.VEHICLE, a.report.value.speedSource)

        // No vehicle speed, GPS chosen and accurate: GPS counts.
        val gpsOn = limit80.copy(gpsForSpeed = true)
        val b = MotionAnalytics()
        repeat(11) { b.accept(reading(m, gps = 25.0, acc = 5.0), null, gpsOn); tick(1_000) }
        assertEquals(MotionSpeedSource.GPS, b.report.value.speedSource)
        assertTrue(b.report.value.speedingSeconds!! >= 6, "after the 4-fix gate: ${b.report.value.speedingSeconds}")

        // GPS worse than 10 m: never used.
        val c = MotionAnalytics()
        repeat(11) { c.accept(reading(m, gps = 25.0, acc = 25.0), null, gpsOn); tick(1_000) }
        assertNull(c.report.value.speedingSeconds)
        assertFalse(c.report.value.gpsSpeedUsable)

        // GPS present but the driver did not choose it: never used.
        val d = MotionAnalytics()
        repeat(11) { d.accept(reading(m, gps = 25.0, acc = 5.0), null, limit80); tick(1_000) }
        assertNull(d.report.value.speedingSeconds)

        // No limit: not measured (null), never "0 seconds".
        val e = MotionAnalytics()
        repeat(5) { e.accept(reading(m), 25.0, off); tick(1_000) }
        assertNull(e.report.value.speedingSeconds)
    }

    @Test
    fun `the source's 10 Hz pattern - one fix never passes the gate, and a lost fix stops counting`() {
        // Guardian B1: the source emits each 1 Hz fix ONCE among 10 Hz readings. Replay exactly that.
        val m = mountAt(0.0)
        val gpsOn = MotionSettings(gpsForSpeed = true, speedLimitKph = 80)
        val a = MotionAnalytics()
        // One fix, then a second of fix-less ticks: 1 fix in 5 s is not 4.
        a.accept(reading(m, gps = 25.0, acc = 5.0), null, gpsOn); tick()
        repeat(9) { a.accept(reading(m), null, gpsOn); tick() }
        assertFalse(a.report.value.gpsSpeedUsable, "a single fix never passes the 4-in-5 s gate")
        // 10 s of real 1 Hz fixes: usable, and speeding counts.
        repeat(100) { i -> a.accept(if (i % 10 == 0) reading(m, gps = 25.0, acc = 5.0) else reading(m), null, gpsOn); tick() }
        assertTrue(a.report.value.gpsSpeedUsable)
        val atLoss = a.report.value.speedingSeconds!!
        assertTrue(atLoss >= 5, "speeding counted while fixes arrived: $atLoss")
        // The fix is lost (a tunnel): 20 s of fix-less ticks. At most the 1.5 s freshness window counts.
        repeat(200) { a.accept(reading(m), null, gpsOn); tick() }
        assertTrue(a.report.value.speedingSeconds!! - atLoss <= 2, "a lost fix is not live speed: ${a.report.value.speedingSeconds} after $atLoss")
        assertFalse(a.report.value.gpsSpeedUsable, "no fixes for 5 s fails the gate")
    }

    @Test
    fun `a new drive after three minutes parked starts the counters over`() {
        val a = MotionAnalytics()
        val m = mountAt(0.0)
        val limit = MotionSettings(speedLimitKph = 50)
        repeat(6) { a.accept(reading(m), 20.0, limit); tick(1_000) }
        assertEquals(5L, a.report.value.speedingSeconds)
        repeat(200) { a.accept(reading(m), 0.0, limit); tick(1_000) }
        a.accept(reading(m), 20.0, limit); tick(1_000)
        a.accept(reading(m), 20.0, limit); tick(1_000)
        // The earlier 5 s are gone; the two new moving seconds count.
        assertEquals(2L, a.report.value.speedingSeconds)
    }

    @Test
    fun `a device with no sensor says so`() {
        val a = MotionAnalytics()
        a.noSensor()
        assertEquals(MotionCalibration.NO_SENSOR, a.report.value.calibration)
        assertNull(a.report.value.harshBraking)
        assertNull(a.report.value.roughness)
    }
}
