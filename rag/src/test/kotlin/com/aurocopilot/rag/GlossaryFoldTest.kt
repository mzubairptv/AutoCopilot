package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-121: glossary lookup tolerates the spellings a recognizer writes for letters that sound alike,
 * without letting two glossary words with different meanings meet.
 */
class GlossaryFoldTest {

    @Test
    fun `homophone, hamza-seat and retroflex spellings reach the same glossary entry`() {
        // Each pair: the glossary spelling and a spelling a recognizer writes for the same sound.
        listOf(
            "حساب" to "حصاب", // س / ص
            "حساب" to "ہساب", // ح / ہ
            "آئیڈل" to "آیدل", // ئ, ڈ / د
            "ٹمپریچر" to "تمپریچر", // ٹ / ت
            "ڈرائیونگ" to "درایونگ", // ڈ / د, ئ
            "ٹائم" to "تایم", // ٹ / ت, ئ
        ).forEach { (glossary, heard) ->
            assertEquals(UrduQueryBridge.fold(glossary), UrduQueryBridge.fold(heard), "$glossary vs $heard")
        }
        assertTrue("calculated" in UrduQueryBridge.englishTerms("حصاب"))
        assertTrue("idle" in UrduQueryBridge.englishTerms("آیدل"))
        assertTrue("temperature" in UrduQueryBridge.englishTerms("تمپریچر"))
    }

    @Test
    fun `an exact spelling still wins, and words the glossary does not know stay unknown`() {
        assertEquals(listOf("fan"), UrduQueryBridge.englishTerms("پنکھا"))
        // An unknown content word is kept (uncovered) — folding never invents a gloss for it.
        // ADR-122: this used "کلکیالٹ", which is now a glossary spelling of "calculate"; "بادل"
        // (cloud) is a word the glossary will never hold.
        assertEquals(listOf("بادل"), UrduQueryBridge.englishTerms("بادل"))
    }

    @Test
    fun `no two glossary words with different meanings fold to the same key`() {
        val byKey = UrduQueryBridge.GLOSSARY_WORDS.entries.groupBy { UrduQueryBridge.fold(it.key) }
        val clashes = byKey.filter { (_, entries) -> entries.map { it.value.toSet() }.distinct().size > 1 }
        if (clashes.isNotEmpty()) {
            fail("folding merges different meanings: " + clashes.entries.joinToString { (k, v) -> "$k <- " + v.joinToString { "${it.key}=${it.value}" } })
        }
    }

    @Test
    fun `heard and dictionary spellings of calculate and speed are glossary words (ADR-122)`() {
        for (spelling in listOf("کلکیالٹ", "کیلکولیٹ", "کیلکیولیٹ", "کلکولیٹ")) {
            assertEquals(listOf("calculated"), UrduQueryBridge.englishTerms(spelling), spelling)
        }
        assertEquals(listOf("speed"), UrduQueryBridge.englishTerms("سپیٹ"))
    }

    @Test
    fun `Latin and digits are untouched`() {
        assertEquals("idle", UrduQueryBridge.fold("idle"))
        assertEquals("22", UrduQueryBridge.fold("22"))
    }
}
