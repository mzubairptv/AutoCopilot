package com.aurocopilot.agent.routing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** ADR-129: fitting a calibration, and the verdicts it can give. */
class ConfidenceCalibrationTest {

    private fun rows(raw: Float, correct: Int, wrong: Int): List<CalibrationSample> =
        List(correct) { CalibrationSample(raw, true) } + List(wrong) { CalibrationSample(raw, false) }

    private fun fit(samples: List<CalibrationSample>) =
        ConfidenceCalibrator.fit(samples, "model", "iter2_grammar4", "rows-v1", "run 1")

    @Test
    fun `too few rows, one outcome or one reported value calibrate nothing`() {
        assertEquals(CalibrationFit.Reason.TOO_FEW_ROWS, assertIs<CalibrationFit.Refused>(fit(rows(0.9f, 10, 10))).reason)
        assertEquals(CalibrationFit.Reason.ONE_OUTCOME, assertIs<CalibrationFit.Refused>(fit(rows(0.5f, 60, 0) + rows(0.9f, 60, 0))).reason)
        assertEquals(CalibrationFit.Reason.NO_SPREAD, assertIs<CalibrationFit.Refused>(fit(rows(0.9f, 100, 20))).reason)
    }

    @Test
    fun `what a reported value is worth comes from the rows, not from the value`() {
        // A model that says 0.9 and is right half the time: 0.9 must mean 0.5.
        val fitted = assertIs<CalibrationFit.Fitted>(fit(rows(0.4f, 10, 40) + rows(0.9f, 25, 25)))
        assertEquals(0.2f, fitted.calibration.calibrated(0.4f))
        assertEquals(0.2f, fitted.calibration.calibrated(0.1f), "below the lowest value seen takes the lowest bin")
        assertEquals(0.5f, fitted.calibration.calibrated(0.9f))
        assertEquals(0.5f, fitted.calibration.calibrated(1.0f), "covers up to 1.0")
        assertTrue(fitted.expectedErrorCalibrated < fitted.expectedErrorRaw)
    }

    @Test
    fun `a higher reported value never maps to a lower probability`() {
        val fitted = assertIs<CalibrationFit.Fitted>(
            fit(rows(0.5f, 10, 30) + rows(0.6f, 32, 8) + rows(0.7f, 16, 24) + rows(0.9f, 36, 4)),
        )
        val probabilities = fitted.calibration.bins.map { it.probability }
        assertEquals(probabilities.sorted(), probabilities)
        // 0.6 (80%) and 0.7 (40%) violate the order, so they pool at 60%.
        assertEquals(fitted.calibration.calibrated(0.6f), fitted.calibration.calibrated(0.7f))
        assertEquals(0.6f, fitted.calibration.calibrated(0.65f), 0.001f)
        assertEquals(160, fitted.calibration.bins.sumOf { it.rows })
    }

    @Test
    fun `a calibration names the run that measured it`() {
        val bins = listOf(CalibrationBin(1f, 0.9f, 200))
        assertFailsWith<IllegalArgumentException> { ConfidenceCalibration("m", "c", bins, "rows", " ") }
    }

    @Test
    fun `a calibration must rise and must cover every value`() {
        assertFailsWith<IllegalArgumentException> {
            ConfidenceCalibration("m", "c", listOf(CalibrationBin(0.9f, 0.9f, 200)), "rows", "run 1")
        }
        assertFailsWith<IllegalArgumentException> {
            ConfidenceCalibration(
                "m",
                "c",
                listOf(CalibrationBin(0.5f, 0.9f, 100), CalibrationBin(1f, 0.2f, 100)),
                "rows",
                "run 1",
            )
        }
    }

    @Test
    fun `thresholds decide execute, clarify and abstain, and are configurable`() {
        val thresholds = RoutingThresholds(execute = 0.9f, clarify = 0.6f)
        assertEquals(RoutingVerdict.EXECUTE, thresholds.verdictFor(0.9f))
        assertEquals(RoutingVerdict.CLARIFY, thresholds.verdictFor(0.89f))
        assertEquals(RoutingVerdict.CLARIFY, thresholds.verdictFor(0.6f))
        assertEquals(RoutingVerdict.ABSTAIN, thresholds.verdictFor(0.59f))
        assertFailsWith<IllegalArgumentException> { RoutingThresholds(execute = 0.5f, clarify = 0.6f) }
        assertFailsWith<IllegalArgumentException> { RoutingThresholds(execute = 1.5f, clarify = 0.6f) }
    }
}
