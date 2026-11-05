package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.demo.DemoUtterances
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import java.nio.file.Files

/**
 * Plan Phase 5: the simulated vehicle through the composed graph — analytics answers over it are
 * labelled as simulated when (and only when) the binding declares it, and a demo climate command
 * runs the full verified chain against simulated state.
 */
class SimulatedVehicleWiringTest {

    private val epoch: Instant = Instant.parse("2026-10-09T08:00:00Z")

    private fun graph(origin: VehicleDataOrigin?): Pair<AuroCopilotGraph, ScriptedDriveVehicleAdapter> {
        var now = epoch
        val clock = { now }
        val simulator = ScriptedDriveVehicleAdapter(clock = clock)
        val graph = AuroCopilotGraph(
            adapter = simulator,
            modelScript = DemoSlmScripts.standard(),
            clock = clock,
            enableAnalytics = true,
            dataOrigin = origin,
        )
        // Feed one live sample the way the collector would, 2 minutes into the drive.
        repeat(120) {
            now = epoch.plusSeconds(it.toLong() + 1)
            simulator.advance(now)
        }
        val provider = assertNotNull(graph.vehicleDataProvider)
        val reading = provider.readMetric(MetricIds.VEHICLE_SPEED) as MetricValue.Success
        assertNotNull(graph.vehicleRepository).recordSnapshot(
            TelemetrySnapshot(vehicleScope = "default_vehicle", timestamp = now, metrics = mapOf(MetricIds.VEHICLE_SPEED to reading)),
        )
        return graph to simulator
    }

    private fun ask(graph: AuroCopilotGraph, utterance: String) =
        graph.textTurns.process(graph.textTurns.openSession(), utterance)

    @Test
    fun `a declared simulator labels every grounded analytics answer`() {
        val (g, _) = graph(VehicleDataOrigin.SIMULATED)
        val outcome = ask(g, "what is my current speed")
        val analytics = assertNotNull(outcome.analytics, "the analytics leg owns live-state questions")
        assertTrue(analytics.grounded)
        assertTrue(outcome.response.text.endsWith("(Simulated data, not from a real vehicle.)"), outcome.response.text)
    }

    @Test
    fun `the simulator cannot be bound undeclared or declared as a real vehicle`() {
        // Guardian review, finding 3: an earlier draft of this file pinned "undeclared labels
        // nothing" WITH the simulator bound — i.e. it locked in unlabelled synthetic data.
        for (origin in listOf(null, VehicleDataOrigin.PLATFORM)) {
            assertFailsWith<IllegalArgumentException>("origin=$origin") { graph(origin) }
        }
    }

    @Test
    fun `an undeclared mock graph labels nothing - pre-existing graphs are unchanged`() {
        val g = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), enableAnalytics = true)
        assertNull(g.dataOrigin)
        assertFalse("Simulated" in ask(g, "what is my current speed").response.text)
    }

    @Test
    fun `simulated trips never load into a vehicle build's history`() {
        // Guardian review, BLOCKER 1: same package, same files directory — a demo build's
        // synthetic trips must not come back as real driving history on a PLATFORM build.
        val dir = Files.createTempDirectory("trips")
        val shared = dir.resolve("analytics_trips.json")
        var now = epoch
        val simulator = ScriptedDriveVehicleAdapter(clock = { now })
        val demo = AuroCopilotGraph(
            adapter = simulator, modelScript = DemoSlmScripts.standard(), clock = { now },
            enableAnalytics = true, analyticsTripHistoryFile = shared, dataOrigin = VehicleDataOrigin.SIMULATED,
        )
        val provider = assertNotNull(demo.vehicleDataProvider)
        val ids = provider.getAvailableMetrics().map { it.id }.toSet()
        repeat(660) {
            now = epoch.plusSeconds(it.toLong())
            simulator.advance(now)
            val metrics = provider.readMetrics(ids).mapNotNull { (id, v) -> (v as? MetricValue.Success)?.let { id to it } }.toMap()
            assertNotNull(demo.vehicleRepository).recordSnapshot(TelemetrySnapshot(vehicleScope = "default_vehicle", timestamp = now, metrics = metrics))
        }
        val demoTrips = assertNotNull(demo.vehicleRepository).getTrips(Instant.EPOCH, now.plusSeconds(1)).filter { !it.isInProgress }
        assertEquals(1, demoTrips.size, "the demo build must have written a finished trip for this test to mean anything")
        // ACR-D1 (ADR-118): the trip file is sealed at rest, so it is the `.sealed` sibling that exists.
        assertTrue(Files.exists(dir.resolve("analytics_trips.simulated.json.sealed")), "simulated trips go to their own file")
        assertFalse(Files.exists(dir.resolve("analytics_trips.simulated.json")), "never written in plaintext")
        assertFalse(Files.exists(shared), "the vehicle build's file is never written by a simulated graph")
        assertFalse(Files.exists(dir.resolve("analytics_trips.json.sealed")), "nor its sealed form")

        val vehicle = AuroCopilotGraph(
            adapter = platformWiringStandIn(), permissions = platformWiringPermissions, modelScript = DemoSlmScripts.standard(), clock = { now }, enableAnalytics = true,
            analyticsTripHistoryFile = shared, dataOrigin = VehicleDataOrigin.PLATFORM,
        )
        assertTrue(assertNotNull(vehicle.vehicleRepository).getTrips(Instant.EPOCH, now.plusSeconds(1)).isEmpty())
    }

    @Test
    fun `a demo climate command is verified against the simulated cabin`() {
        val (g, simulator) = graph(VehicleDataOrigin.SIMULATED)
        val outcome = ask(g, DemoUtterances.EN_SET_TEMP_22)
        assertIs<CommandResult.Verified>(outcome.result)
        assertEquals(
            com.aurocopilot.domain.Value.NumberValue(22.0),
            simulator.getProperty("HVAC_TEMPERATURE_CONTROL"),
        )
    }

    @Test
    fun `the graph exposes the declared origin for the shell's data strip`() {
        assertEquals(VehicleDataOrigin.SIMULATED, graph(VehicleDataOrigin.SIMULATED).first.dataOrigin)
    }
}
