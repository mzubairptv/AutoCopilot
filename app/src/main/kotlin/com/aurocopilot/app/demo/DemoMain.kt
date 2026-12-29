package com.aurocopilot.app.demo

import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.GrantAllPermissions
import com.aurocopilot.app.RecordingSpeaker
import com.aurocopilot.app.engine.LlamaServerInference
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.ui.UiCommandOutcome
import com.aurocopilot.ui.UiHost
import com.aurocopilot.ui.UiScreenState
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking

/**
 * Sprint 14 demo entry point (ADR-025 D3 / ADR-026 / ADR-027): runs the §28 16-scenario Final Demo Scenario
 * Set through the composed graph (mock-VHAL rung, all model seams mocked — ADR-025 D2),
 * prints the L1 screen state per turn, writes a JSON-lines transcript, and exits non-zero
 * if any scenario fails.
 *
 * Transcript location: `build/demo/transcript.json` (override with
 * `-Daaos.demo.transcript=<path>`).
 *
 * Sprint 15 (ADR-028 D5): the demo's SLM seam stays bound to [DemoSlmScripts]'s fake by
 * default — the demo remains a model-independent wiring proof. The REAL model rung is
 * opt-in: start llama-server locally and run with
 * `-Daaos.demo.slm=llama-server [-Daaos.demo.slm.baseUrl=http://127.0.0.1:8080]` —
 * the transcript header then records the live-model rung honestly.
 *
 * The transcript HEADER records the honesty disclaimer: with the default binding every
 * model-backed port is bound to its deterministic fake — this demo proves the wiring,
 * lifecycle, state flow, audit, and offline posture, NOT a real model's quality (the
 * live-model quality measurement is the ADR-028 D4 eval harness, a separate track).
 */
fun main(args: Array<String>) {
    val transcriptPath = Paths.get(System.getProperty("aaos.demo.transcript") ?: "build/demo/transcript.json")

    // Sprint 15 (ADR-028 D5): explicit opt-in to the real SLM rung (llama-server).
    val slmRung = System.getProperty("aaos.demo.slm")
    require(slmRung == null || slmRung == "llama-server") {
        "aaos.demo.slm must be unset or 'llama-server', got: $slmRung"
    }
    val slmModel = System.getProperty("aaos.demo.slm.model") // ADR-164: the served model's name says which answer it writes
    val slmOverride: OnDeviceLlmInference? = slmRung?.let {
        LlamaServerInference(
            baseUrl = System.getProperty("aaos.demo.slm.baseUrl")
                ?: LlamaServerInference.DEFAULT_BASE_URL,
            envelope = com.aurocopilot.agent.slm.EnvelopeShape.forModel(slmModel),
        )
    }

    val factory: (VehicleAdapter, PermissionState, RecordingSpeaker) -> AuroCopilotGraph =
        { adapter, permissions, speaker ->
            AuroCopilotGraph(
                adapter = adapter,
                permissions = permissions,
                modelScript = DemoSlmScripts.standard(),
                speaker = speaker,
                slmOverride = slmOverride,
                slmModelFile = slmModel,
                // ADR-127: the real-model rung proves the model, so the parser must not answer for it.
                deterministicCommands = slmOverride == null,
            )
        }

    val report = runBlocking {
        DemoRunner(graphFactory = factory, host = TranscriptUiHost()).runAll()
    }

    writeTranscript(transcriptPath, report, slmRung)

    println()
    println("=== Sprint 15 demo (ADR-028): ${report.passed}/${report.results.size} scenarios passed (SLM rung: ${slmRung ?: "fake (default)"}) ===")
    if (slmOverride == null) {
        // ADR-127: ai_gate.py reads the line above, so this stands on its own.
        println("Closed commands in these scenarios were decided by the deterministic parser, not the scripted model.")
    }
    if (!report.allPassed) {
        println("FAILED scenarios:")
        report.results.filter { !it.pass }.forEach { println("  ${it.spec.id}. ${it.spec.title}: ${it.actual}") }
    }
    println("transcript: ${transcriptPath.toAbsolutePath()}")
    exitProcess(if (report.allPassed) 0 else 1)
}

/** L1 "screen" for this sprint (ADR-025 D1: the demo runner is the screen): prints state. */
class TranscriptUiHost : UiHost {
    override fun render(state: UiScreenState) {
        val last = state.conversation.lastOrNull()
        val outcomeLine = when (val outcome = state.lastOutcome) {
            null -> "(no command yet)"
            // ADR-133 / spec §8: only MATCHED licenses a claim. CLOSE_MATCH states both values
            // (Phase 0.3 §15.5), and a VerifiedOutcome in any other state is reported as not
            // verified rather than collapsing to a bare class name that hides the state entirely.
            is UiCommandOutcome.VerifiedOutcome -> when (outcome.state) {
                VerificationState.MATCHED -> "last command: VERIFIED (MATCHED)"
                VerificationState.CLOSE_MATCH ->
                    "last command: CLOSE MATCH — requested " + outcome.target +
                        (outcome.observed?.let { ", observed " + it } ?: "") +
                        " (close, not exact)"
                else -> "last command: NOT VERIFIED (${outcome.state})"
            }
            else -> "last command: ${outcome::class.simpleName}"
        }
        println(
            "  [ui] ${last?.utterance ?: "-"} -> ${last?.reply?.text ?: "-"} | $outcomeLine"
        )
    }
}

private fun writeTranscript(path: Path, report: DemoReport, slmRung: String?) {
    val header = mapOf(
        "run" to mapOf(
            "sprint" to "Sprint 15 (ADR-028): 16-scenario demo on the opt-in SLM rung '" + (slmRung ?: "fake (default)") + "'",
            "rung" to "mock-VHAL (MockVehicleAdapter), pure JVM",
            "modelSeams" to if (slmRung == null)
                // Rung 23 (ADR-039): the RAG embedding provider is no longer a fixture — it is
                // the fitted `TermVectorEmbeddingProvider`, model-free but REAL (no model is
                // bound for it, and the embedding cell stays OPEN). The SLM/ASR/TTS ports are
                // still fixture providers on this rung.
                "MOCKED — FakeSlmProvider / FakeStreamingAsrProvider / FakeTtsProvider; " +
                    "RAG retrieval is real and model-free (TermVectorEmbeddingProvider + QueryCoverageReranker, ADR-039)"
            else
                // Model-derived (ADR-030): the rung label reads the binding's own model id,
                // so a model swap can never leave a stale name in the transcript header.
                "SLM LIVE (llama-server, ${LlamaServerInference.MODEL_ID} Q4_K_M) — " +
                    "ASR/TTS remain fixture providers (ADR-028 D5); embeddings are the model-free " +
                    "fitted provider unless the RAG benchmark runner binds the model itself (ADR-039)",
            "honesty" to if (slmRung == null)
                "This demo proves wiring, lifecycle, state flow, audit and offline posture; NOT model quality (ADR-025 D2)."
            else
                "SLM leg is a REAL base model; quality is measured by the ADR-028 D4 eval harness, not this demo.",
            "passed" to report.passed,
            "failed" to report.failed,
        )
    )
    val lines = ArrayList<String>()
    lines += jsonOf(header)
    for (r in report.results) {
        lines += jsonOf(
            mapOf(
                "scenario" to r.spec.id,
                "title" to r.spec.title,
                "intent" to r.spec.intent,
                "expected" to r.spec.expected,
                "actual" to r.actual,
                "pass" to r.pass,
            )
        )
    }
    Files.createDirectories(path.parent)
    Files.write(path, lines)
}

/** Tiny deterministic JSON writer (this demo needs no serialization dependency). */
private fun jsonOf(value: Map<String, Any?>): String {
    val entries = value.entries.joinToString(",") { (k, v) -> "\"${escape(k)}\":${jsonScalar(v)}" }
    return "{$entries}"
}

private fun jsonScalar(value: Any?): String = when (value) {
    null -> "null"
    is String -> "\"${escape(value)}\""
    is Boolean -> value.toString()
    is Number -> value.toString()
    // Nested maps (e.g. the run header) render as JSON objects, never map toString().
    is Map<*, *> -> value.entries.joinToString(",") { (k, v) ->
        "\"${escape(k.toString())}\":${jsonScalar(v)}"
    }.let { "{$it}" }
    else -> "\"${escape(value.toString())}\""
}

private fun escape(s: String): String = buildString {
    for (ch in s) {
        when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(ch)
        }
    }
}