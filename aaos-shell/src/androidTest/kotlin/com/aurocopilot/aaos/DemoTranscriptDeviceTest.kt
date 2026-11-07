package com.aurocopilot.aaos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoRunner
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AndroidKeystoreKeySource
import com.aurocopilot.memory.MemoryPersistenceSettings
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.ui.UiHost
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rung 27: the §28 demo transcript driver, ON THE DEVICE.
 *
 * Runs DemoRunner's sixteen scenarios — UNCHANGED, un-forked: the same class the JVM demo runs,
 * the same expectations, the same fresh-graph-per-scenario discipline — against graphs bound on
 * this emulator with everything the platform ships: the mock VHAL rung, the deterministic fake
 * SLM/ASR/TTS providers (the §28 demo is defined on the deterministic rung; the real model is
 * RealSlmAttemptDeviceTest's separately gated business), and — the rung-27 addition — DURABLE
 * L4 memory sealed under the Keystore custody rung, one fresh custody-bound directory per
 * scenario so the no-cross-scenario-bleed rule survives the binding.
 *
 * Deliberately NOT bound here: the real audio bindings (`pushToTalkHeld`/platform TTS). The
 * scenarios' voice leg plays through the fixture speaker by design; binding the real AudioTrack
 * would make scenario 10's outcome a statement about the emulator's audio stack instead of the
 * platform's. The real bindings have their own proofs (PlatformAudioDeviceTest,
 * PushToTalkDeviceTest) — that separation is what keeps this transcript reproducible.
 *
 * ## The transcript
 *
 * Each scenario's outcome is emitted to logcat as a greppable line:
 *
 * ```
 * DEMO_TURN|<id>|<title>|<PASS|FAIL>|<detail>
 * ```
 *
 * and the full transcript is written as JSON lines to
 * `filesDir/demo-transcript/aaos-28-device-transcript.jsonl`. Capture with:
 *
 * ```
 * adb logcat -s AAOS_DEMO_TRANSCRIPT | grep DEMO_TURN
 * adb shell run-as com.aurocopilot.aaos cat files/demo-transcript/aaos-28-device-transcript.jsonl
 * ```
 *
 * (package name per the merged manifest; adjust `run-as` to the applicationId actually installed).
 * The §28 gate is the same as the JVM demo's: 16/16.
 */
@RunWith(AndroidJUnit4::class)
class DemoTranscriptDeviceTest {

    @Test(timeout = 900_000)
    fun `the_sixteen_demo_scenarios_run_on_the_device_with_Keystore-custodied_durable_memory`() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val clock = { Instant.parse("2026-09-22T00:00:00Z") }
        val persistence = MemoryPersistenceSettings().apply {
            setAllowed(MemoryStoreId.CONVERSATION, true)
            setAllowed(MemoryStoreId.PREFERENCE, true)
            setAllowed(MemoryStoreId.VEHICLE_MEMORY, true)
        }

        var scenarioIndex = 0
        val runner = DemoRunner(
            graphFactory = { adapter, permissions, speaker ->
                // A fresh custody-bound directory per scenario: known memory state, no bleed —
                // now INCLUDING the at-rest custody the JVM demo could not bind (it is JVM-pure).
                val directory: Path = Files.createTempDirectory(
                    targetContext.cacheDir.toPath(),
                    "rung27-demo-scenario-${++scenarioIndex}",
                )
                android.util.Log.i(TAG, "DEMO_PROGRESS|graph|scenario=$scenarioIndex")
                AuroCopilotGraph(
                    adapter = adapter,
                    permissions = permissions,
                    modelScript = DemoSlmScripts.standard(),
                    clock = clock,
                    speaker = speaker,
                    memoryDirectory = directory,
                    memoryPersistence = persistence,
                    atRestKeySourceOverride = AndroidKeystoreKeySource(directory),
                )
            },
            host = UiHost { },
        )

        // Diagnostics, not assertions: run 39946200055 (audio-on emulator) sat inside runAll() for
        // the whole 15-minute bound with nothing logged, where the audio-off run finished all 16 in
        // under a second. Until the cause is known, every minute the watchdog logs where each of
        // our threads is, so a stall names its own frame instead of only the test thread's.
        val watchdog = Thread {
            try {
                while (true) {
                    Thread.sleep(WATCHDOG_INTERVAL_MS)
                    Thread.getAllStackTraces().forEach { (thread, frames) ->
                        val ours = frames.filter {
                            it.className.startsWith("com.aurocopilot") || it.className.startsWith("kotlinx.coroutines")
                        }
                        if (ours.isNotEmpty()) {
                            android.util.Log.w(
                                TAG,
                                "DEMO_STALL|scenario=$scenarioIndex|thread=${thread.name}|state=${thread.state}|" +
                                    frames.take(STACK_DEPTH).joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" },
                            )
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // The run finished; the watchdog's job is over.
            }
        }.apply { isDaemon = true; name = "demo-watchdog"; start() }

        val report = try {
            runBlocking { runner.runAll() }
        } finally {
            watchdog.interrupt()
        }

        // The transcript, line by line — greppable, in order, with the scenario's own detail.
        report.results.forEach { result ->
            val verdict = if (result.pass) "PASS" else "FAIL"
            android.util.Log.i(
                TAG,
                "DEMO_TURN|${result.spec.id}|${result.spec.title}|$verdict|${result.actual.take(300)}",
            )
        }
        android.util.Log.i(TAG, "DEMO_SUMMARY|passed=${report.passed}|failed=${report.failed}")

        // And the durable copy, for the committed transcript artifact.
        val transcriptDir = targetContext.filesDir.resolve(TRANSCRIPT_DIRECTORY)
        transcriptDir.mkdirs()
        val transcript = transcriptDir.resolve(TRANSCRIPT_FILE)
        Files.write(
            transcript.toPath(),
            report.results.joinToString(separator = "\n", postfix = "\n") { result ->
                // JSON lines; the detail is scenario-authored (PASS:/FAIL: prose), quoted coarse.
                "{\"id\":${result.spec.id}," +
                    "\"title\":\"${result.spec.title.replace("\"", "'")}\"," +
                    "\"pass\":${result.pass}," +
                    "\"detail\":\"${result.actual.replace("\\", "\\\\").replace("\"", "'").replace("\n", " ")}\"}"
            }.encodeToByteArray(),
        )
        android.util.Log.i(TAG, "DEMO_TRANSCRIPT|wrote|${transcript.absolutePath}")

        // The §28 gate, on the device, exactly as the JVM demo gate reads.
        assertEquals("the demo must run every scenario, not a subset", 16, report.results.size)
        assertTrue(
            "the §28 demo gate on-device: ${report.passed}/16 passed — see $transcript and " +
                "logcat tag $TAG for the failing scenario's detail",
            report.allPassed,
        )
    }

    private companion object {
        const val WATCHDOG_INTERVAL_MS = 60_000L
        const val STACK_DEPTH = 14
        const val TAG = "AAOS_DEMO_TRANSCRIPT"
        const val TRANSCRIPT_DIRECTORY = "demo-transcript"
        const val TRANSCRIPT_FILE = "aaos-28-device-transcript.jsonl"
    }
}
