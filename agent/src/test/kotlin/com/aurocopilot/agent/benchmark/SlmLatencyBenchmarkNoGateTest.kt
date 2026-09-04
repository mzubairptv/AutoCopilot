package com.aurocopilot.agent.benchmark

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.agent.slm.OnDeviceSlmProvider
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.ToolRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Pin: the benchmark scaffold is a MEASUREMENT harness, not a gate (roadmap §22 "Benchmark
 * before optimizing" — measuring precedes optimizing; the Part 25 latency targets are
 * validated on-device in Sprint 9, not on the Windows JVM).
 *
 * This test makes the "no thresholds" property concrete so nobody later "helpfully" adds a
 * latency gate that breaks slow CI machines: a deliberately SLOW scripted engine (sleeping
 * far beyond the JVM-baseline numbers) must run through the same harness and PASS. If any
 * latency threshold were ever asserted in the scaffold, this test fails first.
 */
class SlmLatencyBenchmarkNoGateTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    @Test
    fun `a deliberately slow engine passes the harness - no latency threshold is asserted anywhere`() {
        val iterations = 20 // bounded: 20 x ~3ms sleep ~= 60ms wall clock, no flake risk
        val slowEngine = OnDeviceSlmProvider(
            modelHandle = OnDeviceLlmInference { _ ->
                Thread.sleep(3) // ~3ms per call: orders of magnitude slower than the baseline
                FakeSlmProvider.defaultScript().getValue("set the temperature to 22")
            },
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )
        val parser = StructuredGenerationParser(
            toolRegistry = ToolRegistry(),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )

        repeat(iterations) {
            val manager = com.aurocopilot.agent.conversation.ConversationManager(
                idGenerator = { ids.next() },
                clock = { clock.tick() },
            )
            val session = manager.createSession()
            val turn = manager.startTurn(session.sessionId, "set the temperature to 22")
            val pack = com.aurocopilot.agent.context.ContextAssembler(
                adapter = com.aurocopilot.agent.FakeVehicleAdapter(),
                capabilityRegistry = com.aurocopilot.domain.CapabilityRegistry()
                    .apply { refresh(com.aurocopilot.agent.FakeVehicleAdapter().getCapabilities()) },
                conversationManager = manager,
                clock = { clock.tick() },
            ).assemble(session.sessionId, turn.turnId, "set the temperature to 22")

            val result = parser.validate(slowEngine.generate(pack))
            val accepted = assertIs<IntentValidationResult.Accepted>(result)
            assertEquals(com.aurocopilot.domain.IntentState.VALID, accepted.intent.state)
        }
        // No assertion on elapsed time of any kind — that IS the pin.
    }
}
