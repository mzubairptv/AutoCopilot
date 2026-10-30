package com.aurocopilot.app

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MotionReport
import com.aurocopilot.domain.analytics.MotionReporter
import com.aurocopilot.domain.analytics.MotionSensorSource
import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.VehicleRepository
import com.aurocopilot.vehicleintegration.analytics.MotionAnalytics
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.flow.StateFlow

/**
 * ACR-D3 (ADR-120): the device's motion sensors through the pure [MotionAnalytics], with the vehicle's
 * own FRESH speed (≤ 3 s old) as the speed — GPS stands in only when the vehicle reports none and the
 * driver chose GPS for speed. Context only: nothing here reaches a tool, a policy decision or a command.
 */
internal class GraphMotionReporter(
    private val source: MotionSensorSource,
    private val settings: () -> MotionSettings,
    private val repository: VehicleRepository?,
    private val clock: () -> Instant,
) : MotionReporter {

    private val analytics = MotionAnalytics()
    private val lock = Any()
    private var handle: AutoCloseable? = null

    override val report: StateFlow<MotionReport> get() = analytics.report

    override fun start() = synchronized(lock) {
        if (handle != null) return
        handle = source.start { reading ->
            synchronized(lock) { analytics.accept(reading, vehicleSpeed(), settings()) }
        }
        if (handle == null) analytics.noSensor()
    }

    override fun stop() = synchronized(lock) {
        runCatching { handle?.close() }
        handle = null
    }

    private fun vehicleSpeed(): Double? {
        val latest = repository?.getLatest(MetricIds.VEHICLE_SPEED) ?: return null
        val age = Duration.between(latest.timestamp, clock())
        if (age.isNegative || age > FRESH) return null
        return (latest.value as? Value.NumberValue)?.v
    }

    private companion object {
        val FRESH: Duration = Duration.ofSeconds(3)
    }
}
