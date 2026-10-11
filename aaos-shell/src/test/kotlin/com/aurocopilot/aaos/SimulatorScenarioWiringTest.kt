package com.aurocopilot.aaos

import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * ADR-078 D3, host-side: the build's scenario name → the simulator the shell binds → the analytics
 * provider the surfaces read. Exercised through [simulatorFor] (the exact function `constructGraph`
 * calls with `BuildConfig.SIM_SCENARIO`) and the composed graph, not through the constants alone.
 */
class SimulatorScenarioWiringTest {

    private val at: Instant = Instant.parse("2026-10-11T09:00:00Z")

    private fun providerFor(scenario: String) = assertNotNull(simulatorFor(VehicleDataOrigin.SIMULATED, scenario)).let { sim ->
        assertNotNull(
            AuroCopilotGraph(
                adapter = sim,
                modelScript = DemoSlmScripts.standard(),
                clock = { at },
                enableAnalytics = true,
                dataOrigin = VehicleDataOrigin.SIMULATED,
            ).vehicleDataProvider,
        )
    }

    private fun number(v: MetricValue?) = ((v as MetricValue.Success).value as Value.NumberValue).v

    @Test
    fun `LOW_FUEL starts the simulated tank at 12 percent and the provider sees the warning raised`() {
        val provider = providerFor("LOW_FUEL")
        assertEquals(12.0, number(provider.readMetric(MetricIds.FUEL_LEVEL)), 0.5)
        val warning = assertIs<MetricValue.Success>(provider.readMetric(MetricIds.FUEL_LEVEL_LOW))
        assertEquals(Value.BooleanValue(true), warning.value)
    }

    @Test
    fun `STANDARD keeps the usual tank and no warning`() {
        val provider = providerFor("STANDARD")
        assertEquals(72.0, number(provider.readMetric(MetricIds.FUEL_LEVEL)), 0.5)
        assertEquals(Value.BooleanValue(false), (provider.readMetric(MetricIds.FUEL_LEVEL_LOW) as MetricValue.Success).value)
    }

    @Test
    fun `a PLATFORM build never constructs the simulator, whatever scenario it names`() {
        assertNull(simulatorFor(VehicleDataOrigin.PLATFORM, "LOW_FUEL"))
        assertNull(simulatorFor(VehicleDataOrigin.PLATFORM, "STANDARD"))
    }

    @Test
    fun `an unknown scenario name is rejected, never coerced to a default`() {
        assertFailsWith<IllegalArgumentException> { simulatorFor(VehicleDataOrigin.SIMULATED, "HIGH_COOLANT") }
    }
}
