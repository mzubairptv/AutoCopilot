package com.aurocopilot.voice

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-S1 (ADR-117): spec §11 `Transcription.confidence` is `Float?` — null is "the recognizer reported
 * none", never 1.0 — and `calibratedWriteGate` is the recognizer's MEASURED spoken-write gate, null
 * when uncalibrated. Out-of-range values are still rejected; only a calibrated confidence at or above
 * its gate clears it.
 */
class TranscriptionConfidenceContractTest {

    private fun t(confidence: Float?, gate: Float? = null) = Transcription(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        segmentId = UUID.randomUUID(),
        text = "set the temperature to 20",
        confidence = confidence,
        language = Language.EN,
        calibratedWriteGate = gate,
    )

    @Test
    fun `an unreported confidence is null, uncalibrated and clears nothing`() {
        val unscored = t(null)
        assertNull(unscored.confidence)
        assertFalse(unscored.confidenceCalibrated)
        assertFalse(unscored.clearsCalibratedWriteGate)
        // Even with a gate on record, NO score cannot clear it.
        assertFalse(t(null, gate = 0.9f).clearsCalibratedWriteGate)
    }

    @Test
    fun `only a calibrated confidence at or above its gate clears it`() {
        assertFalse(t(0.99f).clearsCalibratedWriteGate, "an uncalibrated 0.99 is not trusted")
        assertTrue(t(0.95f, gate = 0.95f).clearsCalibratedWriteGate)
        assertTrue(t(0.97f, gate = 0.95f).clearsCalibratedWriteGate)
        assertFalse(t(0.94f, gate = 0.95f).clearsCalibratedWriteGate)
        assertTrue(t(0.94f, gate = 0.95f).confidenceCalibrated)
    }

    @Test
    fun `out-of-range values are still rejected, never coerced`() {
        assertFailsWith<IllegalArgumentException> { t(1.5f) }
        assertFailsWith<IllegalArgumentException> { t(-0.1f) }
        assertFailsWith<IllegalArgumentException> { t(0.5f, gate = 1.2f) }
        assertFailsWith<IllegalArgumentException> {
            AsrCalibration("r", "en-US", writeGate = 0.9f, corpus = "c", evidence = " ")
        }
        // A zero gate would waive every reported score: refused.
        assertFailsWith<IllegalArgumentException> {
            AsrCalibration("r", "en-US", writeGate = 0.0f, corpus = "c", evidence = "run 1")
        }
    }

    @Test
    fun `the shipped calibration table is empty, so nothing is waived`() {
        assertTrue(AsrCalibrations.RECORDED.isEmpty(), "a calibration is added only with its measurement")
        assertNull(AsrCalibrations.find(AsrCalibrations.RECORDED, "android.speech.on-device", "en-US"))
    }
}
