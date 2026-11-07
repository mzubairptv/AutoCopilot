package com.aurocopilot.aaos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.HandlerThread
import com.aurocopilot.domain.analytics.MotionSensorSource
import com.aurocopilot.domain.analytics.RawMotionReading
import com.aurocopilot.domain.analytics.Vec3
import java.time.Instant

/**
 * ACR-D3 (ADR-120): the device's own motion sensors and GPS SPEED, as [MotionSensorSource].
 *
 * - Linear acceleration, gravity and gyroscope at `SENSOR_DELAY_GAME`, emitted at 10 Hz (the latest of
 *   each). A sensor the device lacks stays null in every reading — never 0. No sensor at all: [start]
 *   returns null and the cockpit says the device has no motion sensor.
 * - GPS: `GPS_PROVIDER` only (no fused or network location), 1 Hz, registered ONLY while the driver has
 *   chosen GPS for speed ([gpsWanted]) AND the location permission is held. From each fix this class
 *   reads the speed and the horizontal accuracy and NOTHING else: the position is never read, so no
 *   latitude or longitude exists anywhere in the app (pinned by a source guard).
 */
internal class AndroidMotionSensorSource(
    context: Context,
    private val gpsWanted: () -> Boolean,
) : MotionSensorSource {

    private val app = context.applicationContext
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val location = app.getSystemService(LocationManager::class.java)

    override fun start(onReading: (RawMotionReading) -> Unit): AutoCloseable? {
        val manager = sensors ?: return null
        val linear = manager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val gravity = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
        val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        if (linear == null && gravity == null && gyro == null) return null

        val thread = HandlerThread("motion-sensors").apply { start() }
        val handler = Handler(thread.looper)
        val latest = Latest()

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val v = Vec3(event.values[0].toDouble(), event.values[1].toDouble(), event.values[2].toDouble())
                when (event.sensor.type) {
                    Sensor.TYPE_LINEAR_ACCELERATION -> latest.linear = v
                    Sensor.TYPE_GRAVITY -> latest.gravity = v
                    Sensor.TYPE_GYROSCOPE -> latest.gyro = v
                }
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        listOfNotNull(linear, gravity, gyro).forEach { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME, handler) }

        // Speed and accuracy only — the fix's position is deliberately never read.
        //
        // ADR-135 (Android 10): an OBJECT implementing all four callbacks, not a SAM lambda. The SDK this
        // compiles against gives onStatusChanged / onProviderEnabled / onProviderDisabled default bodies
        // (API 30+), so a lambda compiles to a class implementing only onLocationChanged; on API 29 and
        // below those three are ABSTRACT on the device, and the platform calling one (the driver turning
        // GPS off while GPS speed is on) throws AbstractMethodError inside the location callback.
        val gpsListener = object : LocationListener {
            override fun onLocationChanged(fix: Location) {
                latest.gpsSpeed = if (fix.hasSpeed()) fix.speed.toDouble() else null
                latest.gpsAccuracy = if (fix.hasAccuracy()) fix.accuracy.toDouble() else null
            }

            @Deprecated("Deprecated in API 29; still called by Android 10 and earlier")
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) = Unit

            override fun onProviderEnabled(provider: String) = Unit

            // A disabled provider sends no more fixes; the 10 Hz tick already emits null speed then.
            override fun onProviderDisabled(provider: String) = Unit
        }
        var gpsOn = false
        fun refreshGps() {
            val want = gpsWanted() &&
                app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
                location?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
            if (want && !gpsOn) {
                try {
                    location?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gpsListener, thread.looper)
                    gpsOn = true
                } catch (_: SecurityException) {
                    gpsOn = false
                }
            } else if (!want && gpsOn) {
                location?.removeUpdates(gpsListener)
                gpsOn = false
                latest.gpsSpeed = null
                latest.gpsAccuracy = null
            }
        }

        val tick = object : Runnable {
            override fun run() {
                refreshGps()
                // Guardian B1 (ADR-120): a GPS fix is emitted ONCE, on the tick after it arrived, then
                // cleared — never re-emitted at 10 Hz. A held fix would pass the "4 fixes in 5 s"
                // gate within 0.4 s, and a lost fix (a tunnel) would read as live speed forever.
                val speed = latest.gpsSpeed.takeIf { gpsOn }
                val accuracy = latest.gpsAccuracy.takeIf { gpsOn }
                latest.gpsSpeed = null
                latest.gpsAccuracy = null
                onReading(
                    RawMotionReading(
                        timestamp = Instant.now(),
                        linearAcceleration = latest.linear,
                        gravity = latest.gravity,
                        rotationRate = latest.gyro,
                        gpsSpeedMps = speed,
                        gpsAccuracyM = accuracy,
                    ),
                )
                handler.postDelayed(this, TICK_MS)
            }
        }
        handler.post(tick)

        return AutoCloseable {
            handler.removeCallbacksAndMessages(null)
            manager.unregisterListener(listener)
            // Guardian (close race): removed UNCONDITIONALLY — a tick racing this close could have just
            // registered GPS; removeUpdates of an unregistered listener is a no-op.
            runCatching { location?.removeUpdates(gpsListener) }
            thread.quitSafely()
        }
    }

    /** The latest value of each input, written by the sensor callbacks, read by the 10 Hz tick. */
    private class Latest {
        @Volatile var linear: Vec3? = null
        @Volatile var gravity: Vec3? = null
        @Volatile var gyro: Vec3? = null
        @Volatile var gpsSpeed: Double? = null
        @Volatile var gpsAccuracy: Double? = null
    }

    private companion object {
        /** 10 Hz. */
        const val TICK_MS = 100L
    }
}
