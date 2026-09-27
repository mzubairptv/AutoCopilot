package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 27: the REAL-SLM device attempt — the RAM-gated half of the rung's honest-or-fail rule.
 *
 * ## The gate
 *
 * This test runs ONLY when the instrumentation argument `realSlmAttempt=1` is set, e.g.:
 *
 * ```
 * ./gradlew :aaos-shell:connectedDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.realSlmAttempt=1
 * ```
 *
 * and only while a llama-server is reachable FROM THE EMULATOR at `http://10.0.2.2:8083`
 * (10.0.2.2 is the host loopback). Without the flag, the test logs a SKIPPED line and asserts
 * nothing, so the deterministic `connectedDebugAndroidTest` suite stays hermetic by default: no
 * network, no model, no RAM question. (A log-line return, not a JUnit assumption: AGP reports
 * an AssumptionViolatedException as a FAILURE, and a permanently red default suite hides real
 * regressions — ADR-046 D4.) With the flag set, the attempt runs at full strength and fails
 * honestly if the server is unreachable.
 *
 * ## What is asserted, and what deliberately is not
 *
 * ONE scripted turn goes through the composed graph with the real engine bound at the model
 * port (`slmOverride`), against the mock vehicle rung. The assertion is ARRIVAL ONLY: the
 * provider returned a decodable envelope, which is exactly the absence of a MODEL_FAILURE
 * audit event — `CommandTurnProcessor` records that event for BOTH a provider-level failure
 * and a decode rejection (its closed `SlmProviderException` carries both), so an envelope that
 * arrived and decoded is one that never produced the event. QUALITY is deliberately NOT
 * asserted here — no tool-choice expectation, no wording expectation: that is the eval track's
 * job (RealSlmEvalMain, ADR-030's scorecards), and this test must not grow a second opinion
 * about model quality.
 *
 * If the server is unreachable or the envelope does not decode, the test FAILS with the audit
 * event's error type in the message — the attempt is RECORDED honestly, never crashed through
 * (the turn itself always completes; the processor guarantees the lifecycle closes).
 */
@RunWith(AndroidJUnit4::class)
class RealSlmAttemptDeviceTest {

    @Test(timeout = 600_000)
    fun `one turn through the graph with the real model arrives as a decodable envelope`() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("realSlmAttempt") != "1") {
            // STATED skip, and it asserts NOTHING: this row's green in a default run means "the
            // opt-in was not requested", never "the model worked". The opt-in run is the only
            // source of evidence, and the transcript records which of the two happened.
            android.util.Log.i(
                TAG,
                "SLM_ATTEMPT|SKIPPED|reason=realSlmAttempt=1 not set — deterministic suite stays hermetic",
            )
            return
        }

        val graph = AuroCopilotGraph(
            adapter = MockVehicleAdapter(),
            modelScript = DemoSlmScripts.standard(),
            clock = { Instant.parse("2026-09-22T00:00:00Z") },
            // P13 (ADR-060): the DEVICE-CAPABLE transport, through the config seam the shell
            // itself now uses — NOT the `java.net.http` JVM transport this test bound before.
            // That is precisely why rung 27's attempt died with `NoClassDefFoundError` before
            // it could reach the model: the seam was fixed in ADR-052 and then left unwired.
            // Binding the real transport here means the opt-in attempt exercises the same code
            // path a configured device build does, rather than a path only this test took.
            slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
            slmBaseUrl = HOST,
        )
        val session = graph.textTurns.openSession()

        val startedAt = System.nanoTime()
        // NEVER throws: a provider-level failure completes the turn as MODEL_FAILURE +
        // not-understood (the processor's §23 contract), so the suite cannot crash through.
        val outcome = graph.textTurns.process(session, SCRIPTED_TURN, Language.EN)
        val latencyMs = (System.nanoTime() - startedAt) / 1_000_000

        val modelFailure = graph.auditLog.events().filter { it.type == SecurityEventType.MODEL_FAILURE }
        if (modelFailure.isNotEmpty()) {
            val errorTypes = modelFailure.mapNotNull { it.errorType?.name }.distinct()
            android.util.Log.e(
                TAG,
                "SLM_ATTEMPT|MODEL_PROVIDER|FAILURE|errorType=$errorTypes|latencyMs=$latencyMs",
            )
            assertTrue(
                "MODEL_PROVIDER failure recorded honestly: the real model at $HOST produced no " +
                    "decodable envelope for '$SCRIPTED_TURN' (audit errorType=$errorTypes, " +
                    "latencyMs=$latencyMs) — check llama-server reachability from the emulator and " +
                    "the loaded model",
                modelFailure.isEmpty(),
            )
        }

        // ARRIVAL ONLY: an envelope arrived and decoded. Whether it named the "right" tool, or
        // worded the reply well, is quality — deliberately unasserted; the badge is logged so
        // the attempt's transcript records what actually happened.
        val badge = when (val result = outcome.result) {
            is CommandResult.Verified -> "VERIFIED(${result.record.state})"
            is CommandResult.Denied -> "DENIED"
            is CommandResult.ExecutedUnverified -> "UNVERIFIED"
            null -> "no command (reply: ${outcome.response.text.take(80)})"
            else -> result.javaClass.simpleName
        }
        android.util.Log.i(
            TAG,
            "SLM_ATTEMPT|MODEL_PROVIDER|ENVELOPE_ARRIVED|latencyMs=$latencyMs|outcome=$badge|" +
                "reply=${outcome.response.text.take(120)}",
        )
        assertTrue(
            "a turn that decoded must leave the model-failure audit empty",
            modelFailure.isEmpty(),
        )
    }

    private companion object {
        const val TAG = "AAOS_REAL_SLM_ATTEMPT"

        /** The host's llama-server, from the emulator's perspective (10.0.2.2 = host loopback). */
        const val HOST = "http://10.0.2.2:8083"

        /** Present in the bound script — the same one-turn shape the §28 demo opens with. */
        const val SCRIPTED_TURN = "set the temperature to 24"
    }
}
