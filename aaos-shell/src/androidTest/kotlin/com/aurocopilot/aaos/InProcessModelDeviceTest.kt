package com.aurocopilot.aaos

import android.os.Debug
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.engine.InProcessGgufInference
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-130: the model running INSIDE the app on an emulator, with no server and no network. It is the first
 * evidence for the path a car would use: `SlmBinding.IN_PROCESS_GGUF`, llama.cpp over JNI, and a side-loaded file.
 *
 * Opt-in, as [RealSlmAttemptDeviceTest] is: a build without the native library and the model has nothing to run,
 * so without `inProcessModel=1` this logs a stated skip and asserts nothing. Its green in a default run never
 * means the model worked.
 *
 * Asserted: arrival only. The engine loads, and each turn's output decodes, which is the absence of a MODEL_FAILURE
 * audit event. Which tool the model chose is quality, and belongs to the eval track. It also records what no other
 * test does: load and turn latency, and memory (PSS), as `IN_PROCESS|…` log lines. An x86_64 emulator on a shared
 * CI runner says little about a car's chip, so these show the path works and the order of magnitude, not car speed.
 */
@RunWith(AndroidJUnit4::class)
class InProcessModelDeviceTest {

    @Test(timeout = 2_100_000)
    fun `the model runs inside the app and decodes every turn with no server`() {
        if (InstrumentationRegistry.getArguments().getString("inProcessModel") != "1") {
            android.util.Log.i(TAG, "IN_PROCESS|SKIPPED|reason=inProcessModel=1 not set")
            return
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val models = File(instrumentation.targetContext.filesDir, "models").apply { mkdirs() }
        val model = File(models, InProcessGgufInference.MODEL_FILE_NAME)

        // The app cannot read /data/local/tmp itself, so the shell streams the pushed file to it.
        val copyStarted = System.nanoTime()
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat $PUSHED_MODEL")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> model.outputStream().use { input.copyTo(it, 1 shl 20) } }
        android.util.Log.i(TAG, "IN_PROCESS|FILE|bytes=${model.length()}|copyMs=${elapsedMs(copyStarted)}")
        assertTrue("the model file did not arrive: ${model.length()} bytes", model.length() > MIN_MODEL_BYTES)
        instrumentation.uiAutomation.executeShellCommand("rm -f $PUSHED_MODEL").close()

        val graph = AuroCopilotGraph(
            adapter = MockVehicleAdapter(),
            modelScript = emptyMap(),
            // The parser would answer these commands, and the model is what is being proved.
            deterministicCommands = false,
            slmBinding = SlmBinding.IN_PROCESS_GGUF,
            slmModelDirectory = models.toPath(),
        )
        val engine = requireNotNull(graph.inProcessEngine) { "this build did not bind the in-process engine" }
        android.util.Log.i(TAG, "IN_PROCESS|DEVICE|cores=${Runtime.getRuntime().availableProcessors()}|pssBeforeMb=${pssMb()}")
        assertEquals(
            "the native library or the file is missing",
            InProcessGgufInference.Availability.NOT_LOADED,
            engine.availability(),
        )

        val failures = TURNS.mapNotNull { (id, said, language) ->
            val before = graph.auditLog.events().size
            val started = System.nanoTime()
            val outcome = graph.textTurns.process(graph.textTurns.openSession(), said, language)
            val latency = elapsedMs(started)
            val failed = graph.auditLog.events().drop(before).firstOrNull { it.type == SecurityEventType.MODEL_FAILURE }
            android.util.Log.i(
                TAG,
                "IN_PROCESS|TURN|$id|latencyMs=$latency|tool=${outcome.toolName}|decidedBy=${outcome.decidedBy}" +
                    "|failure=${failed?.errorType}|pssMb=${pssMb()}",
            )
            failed?.let { "$id: ${it.errorType}" }
        }
        android.util.Log.i(TAG, "IN_PROCESS|SUMMARY|turns=${TURNS.size}|failed=${failures.size}|availability=${engine.availability()}")
        assertEquals("the model never loaded", InProcessGgufInference.Availability.READY, engine.availability())
        assertTrue("turns that did not decode: $failures", failures.isEmpty())
        assertFalse("the engine must stay usable", engine.availability() == InProcessGgufInference.Availability.LOAD_FAILED)
        engine.close()
    }

    private fun elapsedMs(startedNanos: Long): Long = (System.nanoTime() - startedNanos) / 1_000_000

    /** The whole process, native heap included, which is where llama.cpp's memory is. */
    private fun pssMb(): Int = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss / 1024

    private companion object {
        const val TAG = "AAOS_IN_PROCESS"
        const val PUSHED_MODEL = "/data/local/tmp/" + InProcessGgufInference.MODEL_FILE_NAME
        const val MIN_MODEL_BYTES = 1_000_000_000L

        /** A command in each register, and a question: the turns a driver actually sends the model. */
        val TURNS = listOf(
            Triple("en-command", "set the temperature to 24", Language.EN),
            Triple("ur-command", "پنکھے کی رفتار 3 کر دے", Language.UR_SCRIPT),
            Triple("ru-command", "volume 30 pe kar do", Language.ROMAN_UR),
            Triple("en-question", "what is the hvac state", Language.EN),
        )
    }
}
