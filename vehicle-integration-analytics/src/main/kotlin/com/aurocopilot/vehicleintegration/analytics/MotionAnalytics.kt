package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.MotionCalibration
import com.aurocopilot.domain.analytics.MotionReport
import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.MotionSpeedSource
import com.aurocopilot.domain.analytics.RawMotionReading
import com.aurocopilot.domain.analytics.RoadRoughness
import com.aurocopilot.domain.analytics.Vec3
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ACR-D3 (ADR-120): the thresholds. They are configuration to be MEASURED and tuned on real roads before
 * the driving score may use the sensor events (it does not yet: only the speeding measure is scored).
 */
data class MotionConfig(
    val harshBrakingG: Double = 0.35,
    val harshCorneringG: Double = 0.40,
    val holdFor: Duration = Duration.ofMillis(300),
    val debounce: Duration = Duration.ofSeconds(2),
    /** A vertical spike above this during a candidate event is a bump or pothole, not braking or cornering. */
    val bumpVerticalG: Double = 0.30,
    val roughModerateG: Double = 0.05,
    val roughRoughG: Double = 0.15,
    /** Forward calibration: horizontal acceleration at least this, held this long, while turning less than this. */
    val calibrationAccelMps2: Double = 2.0,
    val calibrationHold: Duration = Duration.ofMillis(500),
    val calibrationMaxYawDps: Double = 5.0,
    /** Down calibration: this long parked with a steady gravity vector. */
    val parkedHold: Duration = Duration.ofSeconds(2),
    val gpsMaxAccuracyM: Double = 10.0,
    val gpsMinFixesIn5s: Int = 4,
    /** Guardian B1: a GPS speed is used only while its fix is at most this old (fixes arrive at 1 Hz). */
    val gpsFixFresh: Duration = Duration.ofMillis(1_500),
    /** A drive ends after the car has been parked this long; the counters then start over. */
    val newDriveAfterParked: Duration = Duration.ofMinutes(3),
    /** A gap between speed readings longer than this does not count toward speeding time. */
    val maxSpeedingStep: Duration = Duration.ofSeconds(2),
    /** At or below this speed (m/s) the car counts as parked, for mounting calibration and for ending a drive. */
    val parkedSpeedMps: Double = 0.3,
    /** Calibration accepts parked gravity readings this close to their mean (m/s²). */
    val parkedGravitySpreadMps2: Double = 0.5,
)

/**
 * ACR-D3: the pure motion pipeline — mounting calibration, harsh braking and cornering, road roughness,
 * the GPS speed gate and the driver's speeding measure. Thread-confined: the owner feeds [accept] from
 * one thread. Every output that has not been measured is null in the [report], never zero.
 */
class MotionAnalytics(private val config: MotionConfig = MotionConfig()) {

    private val _report = MutableStateFlow(MotionReport.NONE.copy(calibration = MotionCalibration.WAITING_TO_PARK))
    val report: StateFlow<MotionReport> get() = _report

    private var up: Vec3? = null
    private var forward: Vec3? = null
    private var parkedSince: Instant? = null
    private var parkedGravity = mutableListOf<Vec3>()
    private var forwardSince: Instant? = null
    private var forwardSamples = mutableListOf<Vec3>()
    private var lastSpeed: Pair<Instant, Double>? = null

    private val events = mapOf(Kind.BRAKING to EventState(), Kind.CORNERING to EventState())
    private var harshBraking = 0
    private var harshCornering = 0

    private var windowStart: Instant? = null
    private val windowVertical = mutableListOf<Double>()
    private var roughness: RoadRoughness? = null

    private val gpsFixes = ArrayDeque<Pair<Instant, Double>>()
    private var gpsUsable = false
    /** Guardian B1: the last REAL fix (its arrival time and speed); a reading without a fix carries none. */
    private var lastFix: Pair<Instant, Double>? = null

    private var speedingMs = 0L
    private var speedingSource: MotionSpeedSource? = null
    private var lastSpeedingAt: Instant? = null

    private enum class Kind { BRAKING, CORNERING }
    private class EventState(var since: Instant? = null, var bump: Boolean = false, var lastCounted: Instant? = null)

    /**
     * One reading. [vehicleSpeedMps] is the vehicle's own fresh speed, or null when it reports none —
     * then (and only then) a usable GPS speed stands in, if the driver chose GPS for speed.
     */
    fun accept(reading: RawMotionReading, vehicleSpeedMps: Double?, settings: MotionSettings) {
        val at = reading.timestamp
        updateGps(reading, settings)
        // Guardian B1: the GPS speed is the last real fix's, and only while that fix is fresh — a lost
        // fix stops counting within 1.5 s and fails the 4-in-5 s gate within 5 s.
        val gpsSpeed = lastFix?.takeIf { (fixAt, _) ->
            val age = Duration.between(fixAt, at)
            !age.isNegative && age <= config.gpsFixFresh
        }?.second
        val speed = vehicleSpeedMps?.let { MotionSpeedSource.VEHICLE to it }
            ?: if (settings.gpsForSpeed && gpsUsable) gpsSpeed?.let { MotionSpeedSource.GPS to it } else null
        speed?.let { (_, v) -> trackDrive(at, v) }
        speed?.let { (source, v) -> trackSpeeding(at, source, v, settings) }

        val accel = reading.linearAcceleration
        val gravity = reading.gravity
        if (up == null) calibrateDown(at, gravity, speed?.second)
        val upNow = up
        if (upNow != null && accel != null) {
            roughnessWindow(at, (accel dot upNow) / G)
            if (forward == null) calibrateForward(at, accel, reading.rotationRate, speed?.second)
            forward?.let { f -> detectEvents(at, accel, upNow, f) }
        }
        lastSpeed = speed?.let { at to it.second } ?: lastSpeed
        publish(at)
    }

    // ---- calibration ----

    private fun calibrateDown(at: Instant, gravity: Vec3?, speed: Double?) {
        if (gravity == null || speed == null || speed > config.parkedSpeedMps) {
            parkedSince = null
            parkedGravity.clear()
            return
        }
        if (parkedSince == null) parkedSince = at
        parkedGravity += gravity
        if (Duration.between(parkedSince, at) >= config.parkedHold && parkedGravity.size >= 3) {
            val mean = parkedGravity.reduce(Vec3::plus) * (1.0 / parkedGravity.size)
            // Steady: every sample within 0.5 m/s² of the mean (a parked car, not a hand-held phone).
            if (parkedGravity.all { (it - mean).length < config.parkedGravitySpreadMps2 }) up = mean.unit()
            parkedSince = null
            parkedGravity.clear()
        }
    }

    private fun calibrateForward(at: Instant, accel: Vec3, rotation: Vec3?, speed: Double?) {
        val upNow = up ?: return
        val horizontal = accel - upNow * (accel dot upNow)
        val yawDps = rotation?.let { Math.toDegrees(kotlin.math.abs(it dot upNow)) }
        val previous = lastSpeed
        // Forward is learned ONLY from a straight, measured speed-up: without a rising speed the
        // direction of travel is unknown (braking would read as accelerating).
        val rising = speed != null && previous != null && speed > previous.second
        if (horizontal.length >= config.calibrationAccelMps2 && yawDps != null && yawDps < config.calibrationMaxYawDps && rising) {
            if (forwardSince == null) forwardSince = at
            forwardSamples += horizontal
            if (Duration.between(forwardSince, at) >= config.calibrationHold) {
                forward = forwardSamples.reduce(Vec3::plus).unit()
                forwardSince = null
                forwardSamples.clear()
            }
        } else {
            forwardSince = null
            forwardSamples.clear()
        }
    }

    // ---- events ----

    private fun detectEvents(at: Instant, accel: Vec3, upNow: Vec3, f: Vec3) {
        val lateralAxis = (upNow cross f).unit() ?: return
        val longitudinalG = (accel dot f) / G
        val lateralG = (accel dot lateralAxis) / G
        val verticalG = kotlin.math.abs(accel dot upNow) / G
        step(Kind.BRAKING, at, longitudinalG <= -config.harshBrakingG, verticalG)
        step(Kind.CORNERING, at, kotlin.math.abs(lateralG) >= config.harshCorneringG, verticalG)
    }

    private fun step(kind: Kind, at: Instant, over: Boolean, verticalG: Double) {
        val state = events.getValue(kind)
        if (!over) {
            state.since = null
            state.bump = false
            return
        }
        if (state.since == null) state.since = at
        if (verticalG > config.bumpVerticalG) state.bump = true
        val held = Duration.between(state.since, at) >= config.holdFor
        val debounced = state.lastCounted?.let { Duration.between(it, at) >= config.debounce } ?: true
        if (held && debounced && !state.bump) {
            if (kind == Kind.BRAKING) harshBraking++ else harshCornering++
            state.lastCounted = at
            state.since = null
        }
    }

    // ---- roughness ----

    private fun roughnessWindow(at: Instant, verticalG: Double) {
        val start = windowStart ?: at.also { windowStart = it }
        windowVertical += verticalG
        if (Duration.between(start, at) >= Duration.ofSeconds(1)) {
            val rms = kotlin.math.sqrt(windowVertical.sumOf { it * it } / windowVertical.size)
            roughness = when {
                rms < config.roughModerateG -> RoadRoughness.SMOOTH
                rms < config.roughRoughG -> RoadRoughness.MODERATE
                else -> RoadRoughness.ROUGH
            }
            windowStart = at
            windowVertical.clear()
        }
    }

    // ---- GPS gate and speeding ----

    private fun updateGps(reading: RawMotionReading, settings: MotionSettings) {
        val at = reading.timestamp
        if (!settings.gpsForSpeed) {
            gpsFixes.clear()
            gpsUsable = false
            lastFix = null
            return
        }
        val accuracy = reading.gpsAccuracyM
        val fixSpeed = reading.gpsSpeedMps
        if (fixSpeed != null && accuracy != null) {
            gpsFixes.addLast(at to accuracy)
            lastFix = at to fixSpeed
        }
        // Older than 5 s, OR in the future after the wall clock jumped back: neither counts.
        while (gpsFixes.isNotEmpty() && Duration.between(gpsFixes.first().first, at).let { it > Duration.ofSeconds(5) || it.isNegative }) {
            gpsFixes.removeFirst()
        }
        val latestAccuracy = gpsFixes.lastOrNull()?.second
        gpsUsable = latestAccuracy != null && latestAccuracy <= config.gpsMaxAccuracyM && gpsFixes.size >= config.gpsMinFixesIn5s
    }

    private fun trackSpeeding(at: Instant, source: MotionSpeedSource, speed: Double, settings: MotionSettings) {
        val limitMps = settings.speedLimitKph?.div(com.aurocopilot.domain.analytics.KPH_PER_MPS)
        val previous = lastSpeedingAt
        lastSpeedingAt = at
        if (limitMps == null) {
            // No limit chosen: no speeding measure at all (null), never "0 seconds speeding".
            speedingSource = null
            speedingMs = 0
            return
        }
        speedingSource = source
        if (previous != null && speed > limitMps) {
            val step = Duration.between(previous, at)
            if (!step.isNegative && step <= config.maxSpeedingStep) speedingMs += step.toMillis()
        }
    }

    private fun trackDrive(at: Instant, speed: Double) {
        if (speed > config.parkedSpeedMps) {
            val since = parkedForDrive
            if (since != null && Duration.between(since, at) >= config.newDriveAfterParked) {
                harshBraking = 0
                harshCornering = 0
                speedingMs = 0
            }
            parkedForDrive = null
        } else if (parkedForDrive == null) {
            parkedForDrive = at
        }
    }

    private var parkedForDrive: Instant? = null

    private fun publish(at: Instant) {
        val calibration = when {
            up == null -> MotionCalibration.WAITING_TO_PARK
            forward == null -> MotionCalibration.WAITING_FOR_STRAIGHT_ACCELERATION
            else -> MotionCalibration.CALIBRATED
        }
        val calibrated = calibration == MotionCalibration.CALIBRATED
        _report.value = MotionReport(
            calibration = calibration,
            harshBraking = harshBraking.takeIf { calibrated },
            harshCornering = harshCornering.takeIf { calibrated },
            roughness = roughness,
            speedingSeconds = if (speedingSource != null) speedingMs / 1000 else null,
            speedSource = speedingSource,
            gpsSpeedUsable = gpsUsable,
            at = at,
        )
    }

    /** The device has no motion sensor: say so (calibration can never start). */
    fun noSensor() {
        _report.value = MotionReport.NONE
    }

    private companion object {
        const val G = 9.80665
    }
}
