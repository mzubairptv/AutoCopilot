package com.aurocopilot.app.demo

import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.GrantAllPermissions
import com.aurocopilot.app.RecordingSpeaker
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.VehicleAdapter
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
 * The transcript HEADER records the honesty disclaimer: every model-backed port is bound to
 * its deterministic fake — this demo proves the wiring, lifecycle, state flow, audit, and
 * offline posture, NOT a real model's quality (the scorecard gate of ADR-024/rule §30.7
 * still decides the engine sprint).
 */
fun main(args: Array<String>) {
    val transcriptPath = Paths.get(System.getProperty("aaos.demo.transcript") ?: "build/demo/transcript.json")

    val factory: (VehicleAdapter, PermissionState, RecordingSpeaker) -> AuroCopilotGraph =
        { adapter, permissions, speaker ->
            AuroCopilotGraph(
                adapter = adapter,
                permissions = permissions,
                modelScript = DemoSlmScripts.standard(),
                speaker = speaker,
            )
        }

    val report = runBlocking {
        DemoRunner(graphFactory = factory, host = TranscriptUiHost()).runAll()
    }

    writeTranscript(transcriptPath, report)

    println()
    println("=== Sprint 14 demo (ADR-025/026/027): ${report.passed}/${report.results.size} scenarios passed ===")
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
        val outcome = state.lastOutcome
        val outcomeLine = when {
            outcome == null -> "(no command yet)"
            outcome.verified -> "last command: VERIFIED (${(outcome as com.aurocopilot.ui.UiCommandOutcome.VerifiedOutcome).state})"
            else -> "last command: ${outcome::class.simpleName}"
        }
        println(
            "  [ui] ${last?.utterance ?: "-"} -> ${last?.reply?.text ?: "-"} | $outcomeLine"
        )
    }
}

private fun writeTranscript(path: Path, report: DemoReport) {
    val header = mapOf(
        "run" to mapOf(
            "sprint" to "Sprint 14 (ADR-025/026/027)",
            "rung" to "mock-VHAL (MockVehicleAdapter), pure JVM",
            "modelSeams" to "MOCKED — FakeSlmProvider / FakeStreamingAsrProvider / FakeTtsProvider / HashingEmbeddingProvider",
            "honesty" to "This demo proves wiring, lifecycle, state flow, audit and offline posture; NOT model quality (ADR-025 D2).",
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