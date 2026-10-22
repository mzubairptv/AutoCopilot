package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.ObdCommandPolicy
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.PolicedObdTransport
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLinkOpener
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * ADR-098: the head unit's live OBD-II adapter reaches the dashboard through the SAME provider and
 * binding table as the platform — no second table — and through ACR-O1's command policy.
 */
class ObdLiveAnalyticsTest {

    private val now = Instant.parse("2026-10-22T10:00:00Z")

    private object GrantAll : com.aurocopilot.domain.PermissionState {
        override fun granted(capabilityId: String): Boolean = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
    }

    private class Elm : ObdTransport {
        val replies = mapOf(
            "ATZ" to "ELM327 v1.5\r>", "ATE0" to "OK\r>", "ATL0" to "OK\r>", "ATS0" to "OK\r>",
            "ATH0" to "OK\r>", "ATSP0" to "OK\r>",
            // Supports 0D (speed) and 2F (fuel), and says 21-40 may be asked.
            "0100" to "4100" + "%08X".format((1L shl (31 - (0x0D - 1))) or 1L) + "\r>",
            "0120" to "4120" + "%08X".format(1L shl (31 - (0x2F - 0x21))) + "\r>",
            "010D" to "410D5A\r>",   // 90 km/h
            "012F" to "412F80\r>",   // 50.2 %
        )
        override fun send(command: String): String = replies[command] ?: "NO DATA\r>"
        override fun close() = Unit
    }

    /** How the shell joins the two: the analytics module's policed transport behind the adapter's link. */
    private fun policed(transport: ObdTransport): ObdLink {
        val p = PolicedObdTransport(transport)
        return object : ObdLink {
            override fun send(command: String) = p.send(command)
            override fun close() = p.close()
        }
    }

    @Test
    fun `live OBD data binds to the dashboard metrics in their own units`() {
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { policed(Elm()) }, GrantAll, clock = { now })
        obd.connect()
        obd.poll()
        val provider = AdapterVehicleDataProvider(obd, clock = { now })
        assertEquals(setOf(MetricIds.VEHICLE_SPEED, MetricIds.FUEL_LEVEL), provider.getAvailableMetrics().map { it.id }.toSet())

        val speed = assertIs<MetricValue.Success>(provider.readMetric(MetricIds.VEHICLE_SPEED))
        assertEquals(25.0, (speed.value as Value.NumberValue).v, 1e-9) // 90 km/h = 25 m/s
        // OBD fuel is already a percentage: read as-is, never through the mL-of-capacity path.
        val fuel = assertIs<MetricValue.Success>(provider.readMetric(MetricIds.FUEL_LEVEL))
        assertEquals(128 * 100.0 / 255.0, (fuel.value as Value.NumberValue).v, 1e-9)
        // A metric the car did not offer is not offered (never a zero).
        assertTrue(provider.readMetric(MetricIds.ENGINE_RPM) !is MetricValue.Success)
    }

    @Test
    fun `every command the live adapter sends passes ACR-O1's policy`() {
        for (command in ObdLiveVehicleAdapter.SETUP) ObdCommandPolicy.requireAllowed(command)
        for (pid in ObdLiveVehicleAdapter.PIDS) ObdCommandPolicy.requireAllowed("01%02X".format(pid.pid))
        for (base in listOf(0x00, 0x20, 0x40)) ObdCommandPolicy.requireAllowed("01%02X".format(base))
    }
}
