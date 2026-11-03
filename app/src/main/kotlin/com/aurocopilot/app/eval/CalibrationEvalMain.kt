package com.aurocopilot.app.eval

import com.aurocopilot.agent.routing.CalibrationFit
import com.aurocopilot.agent.routing.CalibrationSample
import com.aurocopilot.agent.routing.ConfidenceCalibrator
import com.aurocopilot.agent.routing.RoutingThresholds
import com.aurocopilot.agent.routing.RoutingVerdict
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-129: fits a [com.aurocopilot.agent.routing.ConfidenceCalibration] from SLM eval reports and says what
 * the thresholds would do. It measures and prints; binding the result is a human's decision, recorded in an ADR.
 *
 * The rows are the population the gate actually sees: L5 accepted the call. `correct` means the call is the
 * row's declared tool, so an accepted call on a must-refuse row counts against the model. Reports from before
 * ADR-129 hold no `confidence` and contribute nothing. Say so rather than treat them as evidence.
 *
 * Run: `java -cp "app/build/install/app/lib/\*" com.aurocopilot.app.eval.CalibrationEvalMainKt \
 *   --reports=build/eval/report.json --model-id=gemma-2-2b-it --configuration=iter2_grammar4 --corpus=calibration-rows-v1`
 */
object CalibrationEval {

    data class Loaded(val samples: List<CalibrationSample>, val acceptedRows: Int, val withoutConfidence: Int)

    /** The calibration samples in one report's rows. */
    fun samplesFrom(report: Path): Loaded {
        val root = Json.parseToJsonElement(report.readText(Charsets.UTF_8)).jsonObject
        val rows = root["rows"]?.jsonArray.orEmpty().map { it.jsonObject }
        val accepted = rows.filter { it.bool("l5") == true }
        val samples = accepted.mapNotNull { row ->
            val confidence = row["confidence"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.floatOrNull ?: return@mapNotNull null
            val expected = row["expectedTool"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
            CalibrationSample(confidence, expected != null && row["tool"]?.jsonPrimitive?.contentOrNull == expected)
        }
        return Loaded(samples, accepted.size, accepted.size - samples.size)
    }

    private fun JsonObject.bool(key: String): Boolean? = this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.booleanOrNull

    /**
     * Fits on every second row and scores the other half, then fits on all of them. The in-sample figures
     * flatter any isotonic fit, so the held-out error is the one to read.
     */
    fun summarize(
        samples: List<CalibrationSample>,
        modelId: String,
        configuration: String,
        corpus: String,
        evidence: String,
        thresholds: RoutingThresholds = RoutingThresholds(),
    ): String = buildString {
        when (val fit = ConfidenceCalibrator.fit(samples, modelId, configuration, corpus, evidence)) {
            is CalibrationFit.Refused -> {
                appendLine("NOT CALIBRATED: ${fit.reason} on ${fit.rows} rows (needs ${ConfidenceCalibrator.MIN_ROWS}).")
                appendLine("The model's reported confidence stays ignored.")
            }
            is CalibrationFit.Fitted -> {
                appendLine("rows ${fit.rows}; in-sample ECE raw ${"%.3f".format(fit.expectedErrorRaw)}, calibrated ${"%.3f".format(fit.expectedErrorCalibrated)}")
                val train = samples.filterIndexed { i, _ -> i % 2 == 0 }
                val test = samples.filterIndexed { i, _ -> i % 2 == 1 }
                val half = ConfidenceCalibrator.fit(train, modelId, configuration, corpus, evidence, minRows = 1)
                if (half is CalibrationFit.Fitted) {
                    val heldOut = ConfidenceCalibrator.expectedError(test, half.calibration::calibrated)
                    val rawHeldOut = ConfidenceCalibrator.expectedError(test) { it }
                    appendLine("held-out ECE (${test.size} rows): raw ${"%.3f".format(rawHeldOut)}, calibrated ${"%.3f".format(heldOut)}")
                }
                appendLine("bins (raw up to -> measured share, rows):")
                fit.calibration.bins.forEach { appendLine("  ${it.upToRaw} -> ${"%.3f".format(it.probability)} (${it.rows})") }
                appendLine("thresholds execute=${thresholds.execute} clarify=${thresholds.clarify}:")
                for (verdict in RoutingVerdict.entries) {
                    val here = samples.filter { thresholds.verdictFor(fit.calibration.calibrated(it.rawConfidence)) == verdict }
                    appendLine("  $verdict ${here.size} rows, ${here.count { it.correct }} correct, ${here.count { !it.correct }} wrong")
                }
            }
        }
    }
}

/** CLI entry: --reports=a.json,b.json --model-id=... --configuration=... --corpus=... --evidence=... */
fun main(args: Array<String>) {
    fun arg(name: String, default: String) =
        args.firstOrNull { it.startsWith("--$name=") }?.substringAfter('=') ?: default
    val reports = arg("reports", "").split(',').filter { it.isNotBlank() }.map { Paths.get(it) }
    require(reports.isNotEmpty() && reports.all { Files.isRegularFile(it) }) { "--reports must name existing report files" }
    val loaded = reports.map { CalibrationEval.samplesFrom(it) }
    println("accepted rows ${loaded.sumOf { it.acceptedRows }}, with no recorded confidence ${loaded.sumOf { it.withoutConfidence }}")
    print(
        CalibrationEval.summarize(
            samples = loaded.flatMap { it.samples },
            modelId = arg("model-id", "unnamed"),
            configuration = arg("configuration", "unnamed"),
            corpus = arg("corpus", "unnamed"),
            evidence = arg("evidence", reports.joinToString(",") { it.fileName.toString() }),
        ),
    )
}
