package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoRunner
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.ui.UiHost
import com.aurocopilot.ui.UiScreenState
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Sprint 12 demo test (ADR-025 D3): the full §28 16-scenario set driven through the
 * composed graph — the same runner the demo `main()` uses, with a deterministic clock/id
 * source and a no-op screen. A scenario failing here is a composed-rung regression: the
 * demo exits non-zero in production when any of these flip.
 */
class DemoRunnerTest {

    @Test
    fun `all 16 §28 scenarios pass on the composed graph`() = runBlocking {
        var idCounter = 0
        val t0 = Instant.parse("2026-01-01T00:00:00Z")
        val factory: (VehicleAdapter, PermissionState, RecordingSpeaker) -> AuroCopilotGraph =
            { adapter, permissions, speaker ->
                AuroCopilotGraph(
                    adapter = adapter,
                    permissions = permissions,
                    modelScript = DemoSlmScripts.standard(),
                    speaker = speaker,
                    clock = { t0 },
                    ids = { UUID.nameUUIDFromBytes("demo-test-${idCounter++}".toByteArray()) },
                )
            }

        val report = DemoRunner(graphFactory = factory, host = NoopUiHost).runAll()

        assertEquals(16, report.results.size, "the §28 set has 16 scenarios")
        assertTrue(
            report.allPassed,
            "failed scenarios:\n" +
                report.results.filter { !it.pass }.joinToString("\n") { "  ${it.spec.id}. ${it.spec.title}: ${it.actual}" },
        )
    }
}

/** The demo's "screen" in tests: render nothing (the transcript is what tests inspect). */
object NoopUiHost : UiHost {
    override fun render(state: UiScreenState) = Unit
}