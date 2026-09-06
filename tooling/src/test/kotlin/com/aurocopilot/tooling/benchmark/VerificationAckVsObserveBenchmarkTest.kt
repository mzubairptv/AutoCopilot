package com.aurocopilot.tooling.benchmark

import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.ToleranceConfiguration
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VerificationEngine
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §19 Verification Benchmark; §24 matrix row "Verification:
 * ACK-only vs Observe+Verify"). Frozen scenarios where a vehicle EXECUTES but the observed
 * end-state differs from the requested target (clamped value, stuck actuator):
 *
 * ```text
 * ACK-only         -> the execution ACK is treated as success  (false success on any silent deviation)
 * ACK + Observe    -> VerificationEngine.compare(target, observed)  (MATCHED = true success)
 * ```
 *
 * Metrics: false-success rate, mismatch-detection rate, stale-state detection (Phase 0.6
 * §19). Results are asserted because the gates are deterministic — the benchmark pins the
 * Observe/Verify advantage over the frozen scenarios (Milestone G reproducibility). The
 * ACK-vs-Observe experiment itself is the §19 research row; on real vehicles the event
 * timing/observation orchestration stays OPEN — EXPERIMENT REQUIRED.
 */
class VerificationAckVsObserveBenchmarkTest {

    // Narrow tolerance so any deviation is MISMATCH (binary outcome for the metric).
    private val engine = VerificationEngine(
        ToleranceConfiguration(tolerance = 0.0, closeMatchBand = 0.0),
    )

    private data class Scenario(val label: String, val target: Value, val observed: Value)

    private val scenarios = listOf(
        Scenario("exact execution", Value.NumberValue(22.0), Value.NumberValue(22.0)),
        Scenario("value clamped by the vehicle", Value.NumberValue(22.0), Value.NumberValue(20.0)),
        Scenario("actuator stuck at previous state", Value.BooleanValue(true), Value.BooleanValue(false)),
    )

    @Test
    fun `observe plus verify eliminates the false successes an ACK-only system reports`() {
        // ACK-only baseline: the executor acked every command, so "success" is claimed for
        // all three — false successes on the two deviating scenarios.
        val ackOnlyFalseSuccess = scenarios.count { it.observed != it.target }
        val ackOnlyRate = ackOnlyFalseSuccess.toDouble() / scenarios.size
        assertEquals(2.0 / 3.0, ackOnlyRate, "ACK-only reports success for clamped/stuck executions (false success)")

        // Observe+Verify: only exact MATCHED licenses success.
        val verifyResults = scenarios.map { s ->
            engine.verify(s.target, s.observed, ToleranceClass.EXACT_MATCH)
        }
        // Observe+Verify false success = a MATCHED verdict on a scenario whose observed
        // end-state deviates from the requested target (definitionally impossible above —
        // kept explicit for the metric row).
        val observeVerifyFalseSuccess = scenarios.indices.count { i ->
            verifyResults[i] == VerificationState.MATCHED && scenarios[i].observed != scenarios[i].target
        }
        assertEquals(0, observeVerifyFalseSuccess, "Observe+Verify never licenses success on a deviation")
        assertEquals(0.0, observeVerifyFalseSuccess.toDouble() / scenarios.size)

        // Mismatch-detection rate: both deviating scenarios must be MISMATCH.
        val mismatches = verifyResults.filter { it == VerificationState.MISMATCH }
        assertEquals(2, mismatches.size, "both silent deviations are detected as MISMATCH")
        assertEquals(1.0, mismatches.size.toDouble() / ackOnlyFalseSuccess)

        // The true success still licenses a claim.
        assertTrue(licensesSuccessClaim(verifyResults[0]))
        assertFalse(verifyResults[1] == VerificationState.MATCHED)

        println(
            "Verification §19 frozen scenarios (n=${scenarios.size}): ack-only false-success=2/3; " +
                "observe+verify false-success=0/3; mismatch-detection=2/2",
        )
    }

    @Test
    fun `stale observation licenses no success - a late or missing observation cannot claim`() {
        // Stale state row (§19): an observation that never arrives leaves the record in a
        // non-success state. PENDING/STALE/OBSERVING never license success (Phase 0.5 §4).
        listOf(
            VerificationState.PENDING,
            VerificationState.OBSERVING,
            VerificationState.STALE,
            VerificationState.TIMEOUT,
            VerificationState.UNKNOWN,
            VerificationState.MISMATCH,
        ).forEach { state ->
            assertFalse(licensesSuccessClaim(state), "$state must never license success wording")
        }
        println("Verification §19 stale-state detection: stale/unknown observations license no success claim")
    }
}
