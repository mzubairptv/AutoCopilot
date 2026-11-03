package com.aurocopilot.aaos

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.agent.routing.ToolRoutingConfig
import com.aurocopilot.app.engine.LlamaServerInferenceDeviceCapable
import com.aurocopilot.app.eval.RealSlmEvalMain
import java.io.File
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-129: the tool-routing eval run in the app on an emulator: the eval's own harness, the normalizer,
 * retrieval, the validator and the critic all on Android, with the model on the runner through the `adb
 * reverse` tunnel. The runner has the memory the dev host lacks. It measures Android's regex and text handling
 * on real model output. It does not measure a model running on the device: that is [InProcessModelDeviceTest].
 *
 * Opt-in, as [RealSlmAttemptDeviceTest] is: without `routingEval=1` this logs a stated skip and asserts nothing.
 *
 * Asserted: arrival only. Reports are written and the model answered. What the model chose is quality, and this
 * test never fails on it. Each row is also logged as it finishes, so a killed run still leaves its data.
 */
@RunWith(AndroidJUnit4::class)
class RoutingEvalDeviceTest {

    @Test(timeout = 7_400_000)
    fun `the routing eval runs in the app and writes its reports`() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("routingEval") != "1") {
            android.util.Log.i(TAG, "ROUTING_EVAL|SKIPPED|reason=routingEval=1 not set")
            return
        }
        val host = args.getString("realSlmHost")?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
        require(host in ALLOWED_HOSTS) { "realSlmHost must be one of $ALLOWED_HOSTS, was '$host'" }
        val narrow = args.getString("routingEvalNarrow") == "1"
        args.getString("evalBuild")?.let { System.setProperty("aaos.eval.build", it) }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val rows = instrumentation.context.assets.open(ROWS_ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
            RealSlmEvalMain.parseRows(reader.readLines(), ROWS_ASSET)
        }
        val reports = File(instrumentation.targetContext.cacheDir, "routing-eval").apply {
            deleteRecursively()
            mkdirs()
        }
        val config = ToolRoutingConfig(narrowGrammar = narrow)
        val engine = LlamaServerInferenceDeviceCapable(baseUrl = host)
        val label = "AAOS emulator app (x86_64, in-app harness), llama-server on the runner over adb reverse"
        android.util.Log.i(TAG, "ROUTING_EVAL|START|host=$host|narrow=$narrow|rows=${rows.size}")

        val started = System.currentTimeMillis()
        fun remaining() = (TOTAL_BUDGET_MS - (System.currentTimeMillis() - started)).coerceAtLeast(0)
        val eval = RealSlmEvalMain()
        // Set 5 first: it is small, and it is what every earlier report is compared on.
        eval.run(
            reportsDir = reports.toPath(),
            baseUrl = host,
            limit = null,
            toolRouting = config,
            engineOverride = engine,
            engineLabel = label,
            timeBudgetMillis = remaining(),
        )
        eval.run(
            reportsDir = reports.toPath(),
            baseUrl = host,
            limit = null,
            toolRouting = config,
            rowsOverride = rows,
            rowSetTag = ROWS_ASSET.substringBeforeLast('.'),
            engineOverride = engine,
            engineLabel = label,
            timeBudgetMillis = remaining(),
        )

        val written = reports.listFiles().orEmpty().filter { it.name.endsWith(".json") }
        assertEquals("one report per pass: ${written.map { it.name }}", 2, written.size)
        instrumentation.uiAutomation.executeShellCommand("mkdir -p $DEVICE_DIR").close()
        for (report in written) {
            val text = report.readText(Charsets.UTF_8)
            android.util.Log.i(TAG, "ROUTING_EVAL|REPORT|${report.name}|bytes=${text.length}")
            copyAsShell(text.toByteArray(Charsets.UTF_8), "$DEVICE_DIR/${report.name}")
            assertTrue("the model never answered on ${report.name}", "\"decode\": \"PARSED\"" in text)
        }
        android.util.Log.i(TAG, "ROUTING_EVAL|DONE|minutes=${(System.currentTimeMillis() - started) / 60_000}")
    }

    /** App-private files are unreachable by `adb pull` on AAOS, so the shell user writes the copy (see the tour test). */
    private fun copyAsShell(bytes: ByteArray, path: String) {
        val (stdout, stdin) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("tee $path")
        val writer = thread {
            ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { it.write(bytes) }
        }
        // tee echoes what it is given, so stdout must drain or a large report blocks on a full pipe.
        ParcelFileDescriptor.AutoCloseInputStream(stdout).use { it.readBytes() }
        writer.join()
    }

    private companion object {
        const val TAG = "AAOS_ROUTING_EVAL"
        const val ROWS_ASSET = "calibration_rows_v1.tsv"
        const val DEVICE_DIR = "/data/local/tmp/aurocopilot-routing-eval"
        const val DEFAULT_HOST = "http://10.0.2.2:8083"
        val ALLOWED_HOSTS = setOf(DEFAULT_HOST, "http://127.0.0.1:8083")

        /** Under the JUnit bound and the script's, so a slow run stops itself and still writes its report. */
        const val TOTAL_BUDGET_MS = 6_900_000L
    }
}
