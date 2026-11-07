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
    fun `one_turn_through_the_graph_with_the_real_model_arrives_as_a_decodable_envelope`() {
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

        // ADR-102: where the host's llama-server is reached from. Default 10.0.2.2 (the emulator's
        // route to its host); CI passes the device LOOPBACK, tunnelled to the host by `adb reverse`,
        // because full run 40354123749 booted with netd failing to install the 10.0.2.2 default route
        // ("Network is unreachable") and nothing could reach the host for the whole run. Only these
        // two values are accepted — an instrumentation argument must not point the attempt anywhere else.
        val host = args.getString("realSlmHost")?.takeIf { it.isNotBlank() } ?: HOST
        require(host in ALLOWED_HOSTS) { "realSlmHost must be one of $ALLOWED_HOSTS, was '$host'" }
        android.util.Log.i(TAG, "SLM_ATTEMPT|HOST|$host")

        val graph = AuroCopilotGraph(
            adapter = MockVehicleAdapter(),
            modelScript = DemoSlmScripts.standard(),
            clock = { Instant.parse("2026-09-22T00:00:00Z") },
            // ADR-127: this proves the model is reached, and the parser would claim SCRIPTED_TURN first.
            deterministicCommands = false,
            // P13 (ADR-060): the DEVICE-CAPABLE transport, through the config seam the shell
            // itself now uses — NOT the `java.net.http` JVM transport this test bound before.
            // That is precisely why rung 27's attempt died with `NoClassDefFoundError` before
            // it could reach the model: the seam was fixed in ADR-052 and then left unwired.
            // Binding the real transport here means the opt-in attempt exercises the same code
            // path a configured device build does, rather than a path only this test took.
            slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
            slmBaseUrl = host,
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
                "MODEL_PROVIDER failure recorded honestly: the real model at $host produced no " +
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

    /**
     * ADR-104: one knowledge question through the GROUNDED CHAT leg, from the device, to the host's
     * model — the shipped OKF bundle (read from the app's own assets), the live context graph, the
     * device-side free-text transport and the validator. Asserted: the leg answered from the bundle
     * (grounded, with sources) and nothing executed. Whether the MODEL wrote it or the extractive floor
     * did is logged, not asserted — that split is the eval track's measurement (chat_gate.py), not a
     * device fact.
     */
    @Test(timeout = 600_000)
    fun `a_knowledge_question_is_answered_from_the_bundle_through_the_grounded_chat_leg`() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("realSlmAttempt") != "1") {
            android.util.Log.i(TAG, "CHAT_ATTEMPT|SKIPPED|reason=realSlmAttempt=1 not set — deterministic suite stays hermetic")
            return
        }
        val host = args.getString("realSlmHost")?.takeIf { it.isNotBlank() } ?: HOST
        require(host in ALLOWED_HOSTS) { "realSlmHost must be one of $ALLOWED_HOSTS, was '$host'" }
        val bundle = InstrumentationRegistry.getInstrumentation().targetContext.assets
            .open("okf/knowledge.okf.json").bufferedReader().use { it.readText() }
        val reports = mutableListOf<com.aurocopilot.agent.chat.ChatLegReport>()
        val graph = AuroCopilotGraph(
            adapter = MockVehicleAdapter(),
            modelScript = DemoSlmScripts.standard(),
            clock = { Instant.parse("2026-09-22T00:00:00Z") },
            slmBinding = SlmBinding.LLAMA_SERVER_DEVICE,
            slmBaseUrl = host,
            okfBundleJson = bundle,
            chatObserver = { reports += it },
        )
        val startedAt = System.nanoTime()
        val outcome = graph.textTurns.process(graph.textTurns.openSession(), CHAT_QUESTION, Language.EN)
        val latencyMs = (System.nanoTime() - startedAt) / 1_000_000
        val knowledge = outcome.knowledge
        android.util.Log.i(
            TAG,
            "CHAT_ATTEMPT|outcome=${reports.lastOrNull()?.outcome}|rejection=${reports.lastOrNull()?.rejection}|" +
                "generated=${knowledge?.generated}|sources=${knowledge?.sources?.map { it.title }}|latencyMs=$latencyMs|" +
                "reply=${outcome.response.text.take(160)}",
        )
        assertTrue("the chat leg must answer a bundle question from the bundle: ${outcome.response.text}", knowledge?.grounded == true)
        assertTrue("a chat answer executes nothing", outcome.result == null)
    }

    private companion object {
        const val TAG = "AAOS_REAL_SLM_ATTEMPT"

        /** A question the shipped bundle answers (its trip-metrics section). */
        const val CHAT_QUESTION = "how is idle time calculated"

        /** The host's llama-server, from the emulator's perspective (10.0.2.2 = host loopback). */
        const val HOST = "http://10.0.2.2:8083"

        /** The host's server over an `adb reverse tcp:8083 tcp:8083` tunnel (ADR-102). */
        const val LOOPBACK_HOST = "http://127.0.0.1:8083"
        val ALLOWED_HOSTS = setOf(HOST, LOOPBACK_HOST)

        /** Present in the bound script — the same one-turn shape the §28 demo opens with. */
        const val SCRIPTED_TURN = "set the temperature to 24"
    }
}
