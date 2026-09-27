package com.aurocopilot.app.eval

import com.aurocopilot.domain.Language
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.StreamingAsrProvider
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.flow.toList

/**
 * P9 (ADR-058): the ASR candidate benchmark — the scaffold, the gates, and the measured
 * verdict as data, mirroring the SLM eval harness's discipline (pre-stated rules committed
 * BEFORE any candidate runs; versioned configuration in every row's provenance).
 *
 * What exists today and what does not:
 *  - The BENCH is real: a candidate is driven through the production `StreamingAsrProvider`
 *    port against deterministic fixtures, and every gate is computed, not asserted.
 *  - NO candidate has run. The on-device engines named in the plan (whisper.cpp / Vosk /
 *    sherpa-onnx) need a device pass with the models present; the scaffold is what makes
 *    such a run a measurement rather than an adventure. Until one passes every gate, the
 *    fixture ASR stays bound and the surface must not imply real recognition (ADR-058 D3).
 *
 * The gates, pre-stated (user decision 2026-09-26: benchmark-gated on-device, offline-first):
 *  - WER per register — EN, UR_SCRIPT (Urdu script), ROMAN_UR — against a reference
 *    transcript set. The multilingual axis is the HARD gate: this platform is Urdu/
 *    Roman-Urdu first-class, and a candidate that wins EN while failing Urdu fails.
 *  - OFFLINE — the candidate must run with no network transport on its classpath and no
 *    remote call in a protocol trace. A network-backed recognizer violates the frozen
 *    offline guarantee (ADR-005) regardless of its WER.
 *  - LATENCY — p95 transcription-final latency within the voice budget (Phase 0.6 §16's
 *    capture→transcript span), measured on the target device, not the host.
 */
object AsrBenchmarkScaffold {

    /** One pre-stated gate line. A candidate must meet ALL of them to be bindable. */
    data class Gate(
        val id: String,
        val description: String,
        val met: Boolean?,
        val detail: String,
    )

    /** One candidate's measured row. */
    data class CandidateResult(
        val candidateId: String,
        val version: String,
        val werByRegister: Map<Language, Double>,
        val p95FinalLatencyMicros: Long?,
        val offlineVerified: Boolean?,
        val gates: List<Gate>,
        /** BINDABLE only when every gate is met and non-null. */
        val verdict: Verdict,
    )

    enum class Verdict { BINDABLE, NOT_BINDABLE, NOT_MEASURED }

    /** The pre-stated thresholds — committed before any candidate exists. */
    const val MAX_WER_EN: Double = 0.15
    const val MAX_WER_UR_SCRIPT: Double = 0.25
    const val MAX_WER_ROMAN_UR: Double = 0.25

    /** The capture→transcript span the voice budget allows (microseconds, Phase 0.6 §16). */
    const val MAX_P95_FINAL_LATENCY_MICROS: Long = 2_000_000L

    /** The registers every candidate is scored on — the multilingual axis is not optional. */
    val REQUIRED_REGISTERS: Set<Language> = setOf(Language.EN, Language.UR_SCRIPT, Language.ROMAN_UR)

    /**
     * Drives [provider] over the fixture utterances and computes the gates. Deterministic:
     * same fixtures, same provider, same numbers (the SLM harness's byte-reproducibility
     * posture, ADR-039 D3). The fixture set lives with the harness so a candidate cannot be
     * scored against a kinder corpus than its predecessor.
     */
    fun measure(
        candidateId: String,
        version: String,
        provider: StreamingAsrProvider,
        fixtures: List<AsrFixture>,
        latencyMicros: List<Long>?,
        offlineVerified: Boolean?,
    ): CandidateResult {
        val wer = REQUIRED_REGISTERS.mapNotNull { register ->
            wordErrorRate(
                fixtures.filter { it.register == register },
            ) { chunks -> transcribe(provider, chunks) }?.let { register to it }
        }.toMap()
        val gates = listOf(
            Gate(
                id = "WER_EN",
                description = "English WER <= $MAX_WER_EN",
                met = wer[Language.EN]?.let { it <= MAX_WER_EN },
                detail = "WER=${wer[Language.EN]}",
            ),
            Gate(
                id = "WER_UR_SCRIPT",
                description = "Urdu-script WER <= $MAX_WER_UR_SCRIPT (the first-class register)",
                met = wer[Language.UR_SCRIPT]?.let { it <= MAX_WER_UR_SCRIPT },
                detail = "WER=${wer[Language.UR_SCRIPT]}",
            ),
            Gate(
                id = "WER_ROMAN_UR",
                description = "Roman-Urdu WER <= $MAX_WER_ROMAN_UR",
                met = wer[Language.ROMAN_UR]?.let { it <= MAX_WER_ROMAN_UR },
                detail = "WER=${wer[Language.ROMAN_UR]}",
            ),
            Gate(
                id = "LATENCY_P95",
                description = "final-transcript p95 <= $MAX_P95_FINAL_LATENCY_MICROS micros",
                met = latencyMicros?.let {
                    it.sorted().getOrNull((it.size * 95) / 100 - 1)?.let { p95 -> p95 <= MAX_P95_FINAL_LATENCY_MICROS }
                },
                detail = "p95=${latencyMicros?.sorted()?.getOrNull((latencyMicros.size * 95) / 100 - 1)}",
            ),
            Gate(
                id = "OFFLINE",
                description = "no network transport, no remote call (ADR-005)",
                met = offlineVerified,
                detail = "protocol-trace verified=$offlineVerified",
            ),
        )
        val verdict = when {
            gates.any { it.met == null } -> Verdict.NOT_MEASURED
            gates.all { it.met == true } -> Verdict.BINDABLE
            else -> Verdict.NOT_BINDABLE
        }
        return CandidateResult(
            candidateId = candidateId,
            version = version,
            werByRegister = wer,
            p95FinalLatencyMicros = latencyMicros?.sorted()?.getOrNull(((latencyMicros.size * 95) / 100) - 1),
            offlineVerified = offlineVerified,
            gates = gates,
            verdict = verdict,
        )
    }

    /** The fixture row: reference transcript + the audio a candidate must recognize it from. */
    data class AsrFixture(
        val register: Language,
        val reference: String,
        val audio: List<AudioChunk>,
    )

    private fun transcribe(provider: StreamingAsrProvider, chunks: List<AudioChunk>): String {
        val handle = provider.startSession()
        chunks.forEach { provider.pushAudio(handle, it) }
        try {
            provider.endSession(handle)
        } catch (failure: com.aurocopilot.voice.AsrProviderException) {
            // P14 (ADR-061): a candidate whose engine cannot be reached recognised NOTHING.
            // It scores WER 1.0 against the reference rather than crashing the harness — and
            // it can never be reported BINDABLE, which is exactly the honest outcome. Without
            // this catch the first real candidate run would die on the first fixture and
            // report nothing at all, which is the least useful of the possible results.
            return ""
        }
        return kotlinx.coroutines.runBlocking {
            provider.transcriptions(handle).toList().lastOrNull()?.text ?: ""
        }
    }

    private fun wordErrorRate(fixtures: List<AsrFixture>, produce: (List<AudioChunk>) -> String): Double? {
        if (fixtures.isEmpty()) return null
        val errors = fixtures.sumOf { fixture ->
            val hypothesis = produce(fixture.audio)
            levenshteinWords(fixture.reference.lowercase(), hypothesis.lowercase())
        }
        val total = fixtures.sumOf { it.reference.trim().split(WHITESPACE).size }
        return if (total == 0) null else errors.toDouble() / total
    }

    /** Levenshtein distance over word sequences — the standard WER error count. */
    private fun levenshteinWords(reference: String, hypothesis: String): Int {
        val r = reference.trim().split(WHITESPACE).filter { it.isNotBlank() }
        val h = hypothesis.trim().split(WHITESPACE).filter { it.isNotBlank() }
        val dp = Array(r.size + 1) { it }
        for (j in 1..h.size) {
            var previous = dp[0]
            dp[0] = j
            for (i in 1..r.size) {
                val temp = dp[i]
                dp[i] = minOf(
                    dp[i] + 1,
                    dp[i - 1] + 1,
                    previous + if (r[i - 1] == h[j - 1]) 0 else 1,
                )
                previous = temp
            }
        }
        return dp[r.size]
    }

    private val WHITESPACE = Regex("\\s+")
}
