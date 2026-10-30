package com.aurocopilot.domain.analytics

import java.time.Instant
import kotlinx.coroutines.flow.StateFlow

/**
 * ACR-D3 (ADR-120): the device's own motion sensors and GPS speed, as CONTEXT-ONLY metrics. Nothing
 * here is a tool, a policy input or a command input, and no position is ever represented: the
 * Android source drops latitude and longitude before a reading exists.
 */

/** A 3-axis vector in the DEVICE's frame (the mounting is unknown until calibration). */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length: Double get() = kotlin.math.sqrt(this dot this)
    fun unit(): Vec3? = length.takeIf { it > 1e-9 }?.let { this * (1.0 / it) }
}

/**
 * One reading from the device. A field is NULL when its sensor is absent or did not report — never 0.
 * [linearAcceleration] excludes gravity (m/s²); [gravity] is the gravity vector (m/s²); [rotationRate]
 * is the gyroscope (rad/s). [gpsSpeedMps] and [gpsAccuracyM] come from a GPS fix; there is no position
 * field, by construction.
 */
data class RawMotionReading(
    val timestamp: Instant,
    val linearAcceleration: Vec3? = null,
    val gravity: Vec3? = null,
    val rotationRate: Vec3? = null,
    val gpsSpeedMps: Double? = null,
    val gpsAccuracyM: Double? = null,
) {
    init {
        require(gpsSpeedMps == null || (gpsSpeedMps >= 0.0 && !gpsSpeedMps.isNaN())) { "gpsSpeedMps must be a non-negative reading" }
        require(gpsAccuracyM == null || (gpsAccuracyM >= 0.0 && !gpsAccuracyM.isNaN())) { "gpsAccuracyM must be a non-negative reading" }
    }
}

/** The device's sensors. [start] returns null when the device has no usable motion sensor at all. */
fun interface MotionSensorSource {
    fun start(onReading: (RawMotionReading) -> Unit): AutoCloseable?
}

/**
 * The driver's motion choices. GPS speed is OFF by default (it needs the location permission, asked
 * only when the driver turns it on). [speedLimitKph] is the driver's own limit — there is no map, so no
 * posted limit exists; null = no speeding measure.
 */
data class MotionSettings(
    val gpsForSpeed: Boolean = false,
    val speedLimitKph: Int? = null,
) {
    init {
        require(speedLimitKph == null || speedLimitKph in SPEED_LIMIT_CHOICES_KPH) { "speedLimitKph must be one of $SPEED_LIMIT_CHOICES_KPH" }
    }

    companion object {
        /** The closed set of limits the driver may choose. */
        val SPEED_LIMIT_CHOICES_KPH: List<Int> = listOf(50, 60, 80, 100, 120)
    }
}

/** Where the mounting calibration stands; harsh events are counted only when CALIBRATED. */
enum class MotionCalibration {
    /** The device reports no motion sensor. */
    NO_SENSOR,

    /** Waiting for a moment parked, to find which way is down. */
    WAITING_TO_PARK,

    /** Down is known; waiting for a straight acceleration to find which way is forward. */
    WAITING_FOR_STRAIGHT_ACCELERATION,

    CALIBRATED,
}

/** Road roughness in 1-s windows of vertical acceleration (RMS). */
enum class RoadRoughness { SMOOTH, MODERATE, ROUGH }

/** Which speed the speeding measure used. GPS only when the vehicle reports none. */
enum class MotionSpeedSource { VEHICLE, GPS }

/**
 * What the device's motion says about this drive (a drive ends after the car has been parked for a
 * few minutes). Null members are "not measured" with a stated reason, never zero.
 */
data class MotionReport(
    val calibration: MotionCalibration,
    /** Sensor-detected harsh braking events this drive; null until calibrated. */
    val harshBraking: Int?,
    /** Sensor-detected harsh cornering events this drive; null until calibrated. */
    val harshCornering: Int?,
    /** The latest 1-s window's class; null until down is known. */
    val roughness: RoadRoughness?,
    /** Seconds above the driver's limit this drive; null without a limit or a usable speed. */
    val speedingSeconds: Long?,
    /** The speed source of the speeding measure; null when there is none. */
    val speedSource: MotionSpeedSource?,
    /** Whether the GPS speed currently meets the accuracy gate (≤ 10 m, ≥ 4 fixes in 5 s). */
    val gpsSpeedUsable: Boolean,
    val at: Instant?,
) {
    companion object {
        val NONE = MotionReport(MotionCalibration.NO_SENSOR, null, null, null, null, null, false, null)
    }
}

/** The graph's motion surface: the report, and the driver's settings. */
interface MotionReporter {
    val report: StateFlow<MotionReport>

    /** Starts listening (sensors; GPS only when chosen AND permitted). Idempotent. */
    fun start()

    /** Stops every listener. */
    fun stop()
}

/** Load result of the motion settings store; a problem is stated and the defaults (off) are used. */
data class MotionSettingsLoad(val settings: MotionSettings, val problem: String? = null)

interface MotionSettingsStore {
    fun load(): MotionSettingsLoad
    fun save(settings: MotionSettings)
}

/**
 * ACR-D3: the driver's motion settings, held for the surfaces. A load problem is kept so the card can
 * say the settings could not be read (and that the safe defaults are in use).
 */
class MotionSettingsBook(private val store: MotionSettingsStore) {
    private val loaded = store.load()
    private val _settings = kotlinx.coroutines.flow.MutableStateFlow(loaded.settings)
    val settings: StateFlow<MotionSettings> get() = _settings
    val loadProblem: String? = loaded.problem

    /** Saves [next]; false (and the old value kept) when the store refused it. */
    fun set(next: MotionSettings): Boolean = try {
        store.save(next)
        _settings.value = next
        true
    } catch (e: Exception) {
        false
    }
}
