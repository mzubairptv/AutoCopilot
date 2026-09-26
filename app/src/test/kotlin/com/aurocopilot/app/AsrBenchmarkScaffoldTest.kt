package com.aurocopilot.app

import com.aurocopilot.app.eval.AsrBenchmarkScaffold
import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AsrSessionHandle
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.StreamingAsrProvider
import com.aurocopilot.voice.Transcription
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * P9 (ADR-058): the ASR benchmark scaffold's rules, pinned on the JVM before any candidate
 * exists — the ADR-047 discipline (the rule is committed before the measurement, so the
 * measurement cannot be rationalized afterwards).
 *
 * The rules pinned here:
 *  1. **A perfect candidate is BINDABLE** — WER 0.0, latency inside the budget, offline
 *     verified: every gate met.
 *  2. **The multilingual axis is a gate, not a footnote** — a candidate that passes EN but
 *     garbles UR_SCRIPT is NOT_BINDABLE even with a perfect English row.
 *  3. **A missing measurement is NOT_MEASURED, never a pass** — an unmeasured gate (latency,
 *     offline) leaves the verdict unbindable; absence of evidence is not evidence.
 *  4. **The offline gate is structural** (ADR-005) — a candidate with an unverified/no offline
 *     posture is not bindable regardless of WER.
 *
 * The fixture provider answers by a REGISTER TAG pushed as the first chunk (the scaffold
 * drives real providers through real audio; the tag is the test double's routing key).
 */
class AsrBenchmarkScaffoldTest {

    private fun tagChunk(tag: String): AudioChunk = AudioChunk(tag.toByteArray(Charsets.UTF_8))
    private fun fillerChunk(): AudioChunk = AudioChunk(ByteArray(16))

    private fun taggedFixtures() = listOf(
        AsrBenchmarkScaffold.AsrFixture(
            Language.EN, "set the temperature to twenty two",
            listOf(tagChunk("tag:en"), fillerChunk()),
        ),
        AsrBenchmarkScaffold.AsrFixture(
            Language.UR_SCRIPT, "درجہ حرارت بائیس ڈگری کر دو",
            listOf(tagChunk("tag:ur"), fillerChunk()),
        ),
        AsrBenchmarkScaffold.AsrFixture(
            Language.ROMAN_UR, "temperature bais degree kar do",
            listOf(tagChunk("tag:roman"), fillerChunk()),
        ),
    )

    /**
     * A provider whose transcription is chosen by the fixture's tag — the register-routed
     * answer map is (tag -> transcript). A missing tag yields NO transcript (the honest empty).
     */
    private class TaggedProvider(private val answerByTag: Map<String, String>) : StreamingAsrProvider {
        override fun startSession(): AsrSessionHandle = Session()
        override fun pushAudio(handle: AsrSessionHandle, chunk: AudioChunk) {
            val s = handle as Session
            val text = chunk.bytes.toString(Charsets.UTF_8)
            if (text.startsWith("tag:")) s.tag = text
        }
        override fun endSession(handle: AsrSessionHandle) = Unit
        override fun transcriptions(handle: AsrSessionHandle): Flow<Transcription> = flow {
            val s = handle as Session
            answerByTag[s.tag]?.takeIf { it.isNotBlank() }?.let {
                emit(Transcription(schemaVersion = 1, segmentId = UUID.randomUUID(), text = it, confidence = 1f, language = Language.EN))
            }
        }
        private class Session(var tag: String = "") : AsrSessionHandle
    }

    private val perfectProvider = TaggedProvider(
        mapOf(
            "tag:en" to "set the temperature to twenty two",
            "tag:ur" to "درجہ حرارت بائیس ڈگری کر دو",
            "tag:roman" to "temperature bais degree kar do",
        ),
    )

    @Test
    fun `a candidate meeting every gate is BINDABLE`() {
        val result = AsrBenchmarkScaffold.measure(
            candidateId = "perfect",
            version = "1",
            provider = perfectProvider,
            fixtures = taggedFixtures(),
            latencyMicros = listOf(1_000L, 2_000L, 3_000L, 4_000L),
            offlineVerified = true,
        )
        assertEquals(0.0, result.werByRegister[Language.EN])
        assertEquals(0.0, result.werByRegister[Language.UR_SCRIPT])
        assertEquals(0.0, result.werByRegister[Language.ROMAN_UR])
        assertEquals(AsrBenchmarkScaffold.Verdict.BINDABLE, result.verdict)
    }

    @Test
    fun `a candidate failing the Urdu gate is not bindable even with perfect English`() {
        val garbled = TaggedProvider(
            mapOf(
                "tag:en" to "set the temperature to twenty two",
                "tag:ur" to "غلط غلط غلط",
                "tag:roman" to "temperature bais degree kar do",
            ),
        )
        val result = AsrBenchmarkScaffold.measure(
            candidateId = "en-only",
            version = "1",
            provider = garbled,
            fixtures = taggedFixtures(),
            latencyMicros = listOf(1_000L, 2_000L, 3_000L, 4_000L),
            offlineVerified = true,
        )
        assertEquals(AsrBenchmarkScaffold.Verdict.NOT_BINDABLE, result.verdict)
        assertEquals(false, result.gates.first { it.id == "WER_UR_SCRIPT" }.met)
        assertEquals(true, result.gates.first { it.id == "WER_EN" }.met)
    }

    @Test
    fun `an unmeasured gate yields NOT_MEASURED and never a pass`() {
        val result = AsrBenchmarkScaffold.measure(
            candidateId = "partial",
            version = "1",
            provider = perfectProvider,
            fixtures = taggedFixtures(),
            latencyMicros = null,
            offlineVerified = null,
        )
        assertEquals(AsrBenchmarkScaffold.Verdict.NOT_MEASURED, result.verdict)
        assertTrue(result.gates.any { it.met == null })
    }

    @Test
    fun `offline unverified means not bindable even when everything else passes`() {
        val result = AsrBenchmarkScaffold.measure(
            candidateId = "network",
            version = "1",
            provider = perfectProvider,
            fixtures = taggedFixtures(),
            latencyMicros = listOf(1_000L, 2_000L, 3_000L, 4_000L),
            offlineVerified = false,
        )
        assertEquals(AsrBenchmarkScaffold.Verdict.NOT_BINDABLE, result.verdict)
        assertEquals(false, result.gates.first { it.id == "OFFLINE" }.met)
    }
}
