package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/** Plan I-07: the graph releases a closeable adapter on close, exactly once per close call. */
class GraphTeardownTest {
    private class ClosingAdapter(private val inner: com.aurocopilot.domain.VehicleAdapter) :
        com.aurocopilot.domain.VehicleAdapter by inner, AutoCloseable {
        var closes = 0
        override fun close() { closes++ }
    }

    @Test
    fun `close releases a closeable adapter and stops analytics`() {
        val adapter = ClosingAdapter(com.aurocopilot.vehicleintegration.MockVehicleAdapter())
        val graph = AuroCopilotGraph(adapter = adapter, modelScript = DemoSlmScripts.standard(), enableAnalytics = true)
        graph.startAnalytics()
        graph.close()
        assertEquals(1, adapter.closes)
        assertFalse(assertNotNull(graph.telemetryCollector).isRunning)
    }

    @Test
    fun `close on a non-closeable adapter is a safe no-op`() {
        AuroCopilotGraph(modelScript = DemoSlmScripts.standard()).close()
    }
}
