package com.aurocopilot.agent.routing

import kotlin.math.abs

/**
 * ADR-129: when a model's self-reported confidence may influence routing, and what it then means.
 *
 * `Intent.confidence` is model self-reported. Nothing here treats it as a probability until an evaluation
 * has measured what each reported value turned out to be worth. With no [ConfidenceCalibration] bound, the
 * reported number is ignored. Same posture as `AsrCalibrations` (ACR-S1), with one difference: a recognizer's
 * gate can waive a confirmation, and this one cannot. A verdict here can only stop a call, never excuse one.
 */
data class CalibrationBin(
    /** The highest raw confidence this bin covers, inclusive. */
    val upToRaw: Float,
    /** The measured share of correct calls in this bin. */
    val probability: Float,
    val rows: Int,
)

/** A measured raw-to-probability step function, for one model and one prompt and grammar configuration. */
data class ConfidenceCalibration(
    val modelId: String,
    val configuration: String,
    val bins: List<CalibrationBin>,
    val corpus: String,
    /** The run that measured it. Required: a calibration with no run behind it is a guess. */
    val evidence: String,
) {
    init {
        require(bins.isNotEmpty()) { "ConfidenceCalibration needs at least one bin" }
        require(evidence.isNotBlank()) { "ConfidenceCalibration needs the run that measured it" }
        require(bins.last().upToRaw >= 1f) { "ConfidenceCalibration must cover raw confidence up to 1.0" }
        require(bins.zipWithNext().all { (a, b) -> a.upToRaw < b.upToRaw && a.probability <= b.probability }) {
            "ConfidenceCalibration bins must rise in both raw confidence and probability"
        }
        require(bins.all { it.probability in 0f..1f }) { "ConfidenceCalibration probabilities must be in [0, 1]" }
    }

    /** The measured probability for [raw], which must be in [0, 1] (the Intent constructor enforces it). */
    fun calibrated(raw: Float): Float = bins.first { raw <= it.upToRaw }.probability
}

/**
 * Where a CALIBRATED probability sends a call: at or above [execute] it continues down the unchanged chain;
 * at or above [clarify] the driver is asked; below that the turn abstains. The defaults are placeholders,
 * inactive while no calibration is bound. Choose real values from the eval's coverage table.
 */
data class RoutingThresholds(
    val execute: Float = 0.80f,
    val clarify: Float = 0.50f,
) {
    init {
        require(clarify in 0f..1f && execute in 0f..1f) { "RoutingThresholds must be in [0, 1]" }
        require(clarify <= execute) { "RoutingThresholds.clarify ($clarify) must not exceed execute ($execute)" }
    }

    fun verdictFor(probability: Float): RoutingVerdict = when {
        probability >= execute -> RoutingVerdict.EXECUTE
        probability >= clarify -> RoutingVerdict.CLARIFY
        else -> RoutingVerdict.ABSTAIN
    }
}

/** One eval row the confidence gate would have seen: L5 accepted it, and [correct] says if it was right. */
data class CalibrationSample(val rawConfidence: Float, val correct: Boolean)

sealed interface CalibrationFit {
    /** [expectedErrorRaw] and [expectedErrorCalibrated] are in-sample ECE over ten equal-width bins. */
    data class Fitted(
        val calibration: ConfidenceCalibration,
        val rows: Int,
        val expectedErrorRaw: Double,
        val expectedErrorCalibrated: Double,
    ) : CalibrationFit

    data class Refused(val reason: Reason, val rows: Int) : CalibrationFit

    enum class Reason {
        /** Fewer rows than a calibration can rest on. */
        TOO_FEW_ROWS,

        /** Every row right or every row wrong: there is nothing to separate. */
        ONE_OUTCOME,

        /** The model reported one value throughout, so that value carries no information. */
        NO_SPREAD,
    }
}

/** Isotonic regression (pool adjacent violators) over eval rows: the higher the raw value, never the lower the probability. */
object ConfidenceCalibrator {

    /**
     * A floor on rows L5 accepted, not a claim of precision. It is this low only because a calibration can
     * stop a call and never allow one: a noisy fit costs a needless question, not a wrong action.
     */
    const val MIN_ROWS: Int = 60

    fun fit(
        samples: List<CalibrationSample>,
        modelId: String,
        configuration: String,
        corpus: String,
        evidence: String,
        minRows: Int = MIN_ROWS,
    ): CalibrationFit {
        if (samples.size < minRows) return CalibrationFit.Refused(CalibrationFit.Reason.TOO_FEW_ROWS, samples.size)
        if (samples.all { it.correct } || samples.none { it.correct }) {
            return CalibrationFit.Refused(CalibrationFit.Reason.ONE_OUTCOME, samples.size)
        }
        if (samples.map { it.rawConfidence }.distinct().size < 2) {
            return CalibrationFit.Refused(CalibrationFit.Reason.NO_SPREAD, samples.size)
        }

        class Block(var upToRaw: Float, var correct: Int, var rows: Int) {
            val share: Double get() = correct.toDouble() / rows
        }
        val blocks = ArrayList<Block>()
        for ((raw, rows) in samples.groupBy { it.rawConfidence }.toSortedMap()) {
            blocks += Block(raw, rows.count { it.correct }, rows.size)
            while (blocks.size >= 2 && blocks[blocks.size - 2].share >= blocks.last().share) {
                val last = blocks.removeAt(blocks.lastIndex)
                val previous = blocks.last()
                previous.upToRaw = last.upToRaw
                previous.correct += last.correct
                previous.rows += last.rows
            }
        }
        val bins = blocks.mapIndexed { i, block ->
            CalibrationBin(
                upToRaw = if (i == blocks.lastIndex) 1f else block.upToRaw,
                probability = block.share.toFloat(),
                rows = block.rows,
            )
        }
        val calibration = ConfidenceCalibration(modelId, configuration, bins, corpus, evidence)
        return CalibrationFit.Fitted(
            calibration = calibration,
            rows = samples.size,
            expectedErrorRaw = expectedError(samples) { it },
            expectedErrorCalibrated = expectedError(samples, calibration::calibrated),
        )
    }

    /** Expected calibration error over ten equal-width bins of the predicted probability. */
    fun expectedError(samples: List<CalibrationSample>, predicted: (Float) -> Float): Double {
        if (samples.isEmpty()) return 0.0
        val byBin = samples.groupBy { (predicted(it.rawConfidence) * 10).toInt().coerceAtMost(9) }
        return byBin.values.sumOf { rows ->
            val meanPredicted = rows.map { predicted(it.rawConfidence).toDouble() }.average()
            val share = rows.count { it.correct }.toDouble() / rows.size
            abs(meanPredicted - share) * rows.size
        } / samples.size
    }
}
