package com.aurocopilot.agent.language

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** TextNormalizer tests (ADR-009 / Phase 0.3 §24–§27): deterministic, non-destructive, auditable. */
class TextNormalizerTest {

    private val normalizer = TextNormalizer()

    @Test
    fun `canonical roman urdu input is untouched and records no changes`() {
        val result = normalizer.normalize("AC 22 pe kar do")

        assertEquals("AC 22 pe kar do", result.text)
        assertTrue(result.changes.isEmpty(), "canonical input must produce no rewrites, got: ${result.changes}")
    }

    @Test
    fun `section 25 contraction list folds to canonical kar do`() {
        val result = normalizer.normalize("AC 22 pe krdo")

        assertEquals("AC 22 pe kar do", result.text)
        assertTrue(result.changes.any { it.ruleId == TextNormalizer.RULE_ROMAN_UR_CONTRACTION })
    }

    @Test
    fun `automotive synonyms fold to canonical AC`() {
        val result = normalizer.normalize("turn the air conditioning on and set a/c to cool")

        assertEquals("turn the AC on and set AC to cool", result.text)
        assertTrue(result.changes.all { it.ruleId == TextNormalizer.RULE_AUTOMOTIVE_SYNONYM })
    }

    @Test
    fun `arabic-indic digits fold to ascii`() {
        assertEquals("set temperature to 22", normalizer.normalize("set temperature to ۲۲").text)
    }

    @Test
    fun `unit list folds degrees and degree-c after a number to celsius`() {
        assertEquals("set to 22 celsius", normalizer.normalize("set to 22 degrees").text)
        assertEquals("set to 22 celsius", normalizer.normalize("set to 22°C").text)
    }

    @Test
    fun `english number words fold to digits per section 26-1`() {
        assertEquals("set fan speed to 22", normalizer.normalize("set fan speed to twenty two").text)
        assertEquals("set volume to 5", normalizer.normalize("set volume to five").text)
    }

    @Test
    fun `section 26-1 roman urdu numeral examples fold`() {
        assertEquals("temperature 22 pe set karo", normalizer.normalize("temperature bais pe set karo").text)
        assertEquals("temperature 22 pe set karo", normalizer.normalize("temperature baaees pe set karo").text)
    }

    @Test
    fun `plain conversational english is left alone`() {
        val result = normalizer.normalize("Hello, how are you today?")

        assertEquals("Hello, how are you today?", result.text)
        assertTrue(result.changes.isEmpty())
    }

    @Test
    fun `collapses stray whitespace and reports the rule`() {
        val result = normalizer.normalize("  set   temperature to 22  ")

        assertEquals("set temperature to 22", result.text)
        assertTrue(result.changes.any { it.ruleId == TextNormalizer.RULE_WHITESPACE })
    }

    @Test
    fun `result is versioned`() {
        assertEquals(TextNormalizer.VERSION, normalizer.normalize("anything").version)
    }
}
