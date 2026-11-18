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
import org.junit.Assert.assertNull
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
 * Asserted: arrival only. Each report is written, copied out and checked, and the model answered. What the model
 * chose is quality, and this test never fails on it. Each row is also logged as it finishes.
 *
 * Two tests, so that a fault in the long pass cannot lose the finished short one: each copies its report out
 * of the app before the next starts, because app-private files cannot be pulled on AAOS.
 */
@RunWith(AndroidJUnit4::class)
class RoutingEvalDeviceTest {

    @Test(timeout = 1_800_000)
    fun `set_5_runs_in_the_app_and_its_report_is_copied_out`() {
        if (!optedIn()) return
        runPass(passName = "set5", rows = null, rowSetTag = null, budgetMillis = SET_FIVE_BUDGET_MS)
    }

    @Test(timeout = 5_400_000)
    fun `the_routing_rows_run_in_the_app_and_their_report_is_copied_out`() {
        if (!optedIn()) return
        val rows = InstrumentationRegistry.getInstrumentation().context.assets.open(ROWS_ASSET)
            .bufferedReader(Charsets.UTF_8)
            .use { reader -> RealSlmEvalMain.parseRows(reader.readLines(), ROWS_ASSET) }
        runPass(passName = "rows", rows = rows, rowSetTag = ROWS_ASSET.substringBeforeLast('.'), budgetMillis = ROWS_BUDGET_MS)
    }

    private fun optedIn(): Boolean {
        val optedIn = InstrumentationRegistry.getArguments().getString("routingEval") == "1"
        if (!optedIn) android.util.Log.i(TAG, "ROUTING_EVAL|SKIPPED|reason=routingEval=1 not set")
        return optedIn
    }

    private fun runPass(passName: String, rows: List<RealSlmEvalMain.EvalRow>?, rowSetTag: String?, budgetMillis: Long) {
        val args = InstrumentationRegistry.getArguments()
        val host = args.getString("realSlmHost")?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
        require(host in ALLOWED_HOSTS) { "realSlmHost must be one of $ALLOWED_HOSTS, was '$host'" }
        val narrow = args.getString("routingEvalNarrow") == "1"
        val servedId = args.getString("routingEvalModelId")?.takeIf { it.isNotBlank() }
        args.getString("evalBuild")?.let { System.setProperty("aaos.eval.build", it) }

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val reports = File(instrumentation.targetContext.cacheDir, "routing-eval/$passName").apply {
            deleteRecursively()
            mkdirs()
        }
        android.util.Log.i(TAG, "ROUTING_EVAL|START|pass=$passName|host=$host|narrow=$narrow|rows=${rows?.size ?: "set5"}")
        val started = System.currentTimeMillis()
        RealSlmEvalMain().run(
            reportsDir = reports.toPath(),
            baseUrl = host,
            limit = null,
            // The model served, not the bound default: another model's numbers must never carry Gemma's name or file (ADR-034 D2).
            modelId = servedId ?: com.aurocopilot.app.engine.LlamaServerInference.MODEL_ID,
            quantization = servedId?.let {
                val file = requireNotNull(args.getString("routingEvalModelFile")) { "routingEvalModelId needs routingEvalModelFile" }
                val size = requireNotNull(args.getString("routingEvalModelSize")) { "routingEvalModelId needs routingEvalModelSize" }
                val sha = requireNotNull(args.getString("routingEvalModelSha")) { "routingEvalModelId needs routingEvalModelSha" }
                "Q4_K_M ($file, $size bytes, sha256 ${sha.take(8)}...)"
            } ?: com.aurocopilot.app.eval.RealSlmEvalMain.DEFAULT_QUANTIZATION,
            toolRouting = ToolRoutingConfig(narrowGrammar = narrow),
            rowsOverride = rows,
            rowSetTag = rowSetTag,
            engineOverride = LlamaServerInferenceDeviceCapable(baseUrl = host),
            engineLabel = "AAOS emulator app (x86_64, in-app harness), llama-server on the runner over adb reverse",
            timeBudgetMillis = budgetMillis,
        )
        android.util.Log.i(TAG, "ROUTING_EVAL|DONE|pass=$passName|minutes=${(System.currentTimeMillis() - started) / 60_000}")

        val written = reports.listFiles().orEmpty().filter { it.name.endsWith(".json") }
        assertEquals("one report for this pass: ${written.map { it.name }}", 1, written.size)
        val report = written.single()
        val bytes = report.readBytes()
        shell("mkdir -p $DEVICE_DIR")
        val copyFailure = copyAsShell(bytes, "$DEVICE_DIR/${report.name}")
        val copied = shell("stat -c %s $DEVICE_DIR/${report.name}").trim()
        android.util.Log.i(TAG, "ROUTING_EVAL|REPORT|${report.name}|bytes=${bytes.size}|copied=$copied|copyFailure=$copyFailure")
        assertNull("the copy failed", copyFailure)
        assertEquals("the copied report's size", bytes.size.toString(), copied)
        assertTrue("the model never answered on ${report.name}", "\"decode\": \"PARSED\"" in bytes.toString(Charsets.UTF_8))
    }

    /** Runs [command] as the shell user and returns its output. Reading to the end is what waits for it to finish. */
    private fun shell(command: String): String {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    /** App-private files are unreachable by `adb pull` on AAOS, so the shell user writes the copy (see the tour test). */
    private fun copyAsShell(bytes: ByteArray, path: String): Throwable? {
        // executeShellCommandRw is API 31. This APK is also built for the Android 10 head unit (ADR-137), where
        // this class never runs but must not reach an unguarded newer API; the CI API check allows exactly this
        // call from this class because of this guard.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) {
            return java.io.IOException("copying as the shell user needs Android 12 (API 31)")
        }
        val (stdout, stdin) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("tee $path")
        var failure: Throwable? = null
        val writer = thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { it.write(bytes) }
            } catch (e: java.io.IOException) {
                failure = e
            }
        }
        // tee echoes what it is given, so stdout must drain or a large report blocks on a full pipe.
        ParcelFileDescriptor.AutoCloseInputStream(stdout).use { it.readBytes() }
        writer.join()
        return failure
    }

    private companion object {
        const val TAG = "AAOS_ROUTING_EVAL"
        const val ROWS_ASSET = "calibration_rows_v1.tsv"
        const val DEVICE_DIR = "/data/local/tmp/aurocopilot-routing-eval"
        const val DEFAULT_HOST = "http://10.0.2.2:8083"
        val ALLOWED_HOSTS = setOf(DEFAULT_HOST, "http://127.0.0.1:8083")

        // Each under its JUnit bound by more than one slow row, and together under the script's 125 minutes,
        // so a slow pass stops itself and still writes its report.
        const val SET_FIVE_BUDGET_MS = 1_500_000L
        const val ROWS_BUDGET_MS = 5_100_000L
    }
}
