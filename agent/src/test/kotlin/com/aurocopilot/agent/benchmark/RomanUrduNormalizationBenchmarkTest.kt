package com.aurocopilot.agent.benchmark

import com.aurocopilot.agent.language.TextNormalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §14 Roman Urdu Evaluation) — the §14 variation set over
 * the L3 TextNormalizer stage (ADR-009). Phase 0.6 §14: "Do not score only transliteration
 * quality. The real objective is semantic preservation." Semantic preservation through the
 * SLM is a MODEL-BENCHMARK row (§28); what is benchmarked HERE is the normalization stage:
 * the variation set's contracted forms must fold to the §25.1 canonical "kar do", and every
 * other variant must pass through UNMODIFIED (never destructively rewritten), so the
 * downstream model still receives the speaker's meaning.
 *
 * Variants without a frozen rule ("kr dein", "thanda karo", "AC chala do") are REPORTED as
 * pass-through — they are not silently coerced; their semantic resolution belongs to the
 * SLM-level Roman Urdu track (OPEN — MODEL BENCHMARK).
 */
class RomanUrduNormalizationBenchmarkTest {

    private val normalizer = TextNormalizer()

    private data class Variant(val input: String, val expected: String)

    // §14 variation list, with the fold the frozen §25 contraction list defines.
    private val definedFolds = listOf(
        Variant("AC 22 pe kar do", "AC 22 pe kar do"), // canonical already
        Variant("AC 22 pe krdo", "AC 22 pe kar do"),
        Variant("AC 22 pe kardo", "AC 22 pe kar do"),
        Variant("AC 22 pe krdein", "AC 22 pe kar do"),
        Variant("AC 22 pe kar dein", "AC 22 pe kar do"),
        Variant("temperature 22 pe set karo", "temperature 22 pe set karo"),
    )

    private val passThrough = listOf(
        "AC 22 pe kr dein",
        "thanda karo",
        "AC chala do",
    )

    @Test
    fun `section 14 variation set - defined folds are exact and nothing else is rewritten`() {
        definedFolds.forEach { variant ->
            val normalized = normalizer.normalize(variant.input).text
            assertEquals(
                variant.expected,
                normalized,
                "normalization must fold '${variant.input}' to the §25.1 canonical form — nothing more",
            )
        }
        // Non-destructive guarantee: variants with no frozen rule pass through byte-identical
        // (semantic preservation is downstream's job, never a lossy rewrite here).
        passThrough.forEach { variant ->
            assertEquals(variant, normalizer.normalize(variant).text, "no rule exists for '$variant' — pass-through, never coerced")
        }
        val accuracy = definedFolds.count { normalizer.normalize(it.input).text == it.expected }.toDouble() / definedFolds.size
        assertEquals(1.0, accuracy, "normalization accuracy over the defined-fold set")
        println("Roman Urdu §14 normalization accuracy over defined folds = 1.0 (${definedFolds.size} variants; pass-through variants reported, not coerced)")
        assertTrue(true)
    }
}
