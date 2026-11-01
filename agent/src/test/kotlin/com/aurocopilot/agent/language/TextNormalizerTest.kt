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
        // ADR-124 (guardian 3E): the U+0660 block too, as the rule always said.
        assertEquals("set temperature to 22", normalizer.normalize("set temperature to ٢٢").text)
        assertEquals("fan 3", normalizer.normalize("fan ٣").text)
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

    // ------------------------------------------------------------------ ADR-094: Urdu number words

    @Test
    fun `urdu-script number words fold to digits, as whole words only`() {
        assertEquals("درجہ حرارت 22 کر دو", normalizer.normalize("درجہ حرارت بائیس کر دو").text)
        assertEquals("اے سی 24 پر کر دو", normalizer.normalize("اے سی چوبیس پر کر دو").text)
        assertEquals("پنکھا 3 کر دو", normalizer.normalize("پنکھا تین کر دو").text)
        assertEquals("آواز 50 کر دو", normalizer.normalize("آواز پچاس کر دو").text)
        // "چھے" is one word (6), never "چھ" + a stray letter.
        assertEquals("پنکھا 6 کر دو", normalizer.normalize("پنکھا چھے کر دو").text)
        // A number word inside a longer word is not a number: "تیسرا" (third) keeps its letters.
        assertEquals("تیسرا", normalizer.normalize("تیسرا").text)
        assertTrue(normalizer.normalize("درجہ حرارت بائیس کر دو").changes.any { it.ruleId == TextNormalizer.RULE_UR_SCRIPT_NUMBER })
    }

    @Test
    fun `roman-urdu number words fold to digits`() {
        assertEquals("AC 24 pe kar do", normalizer.normalize("AC chaubees pe kar do").text)
        assertEquals("fan 4 kar do", normalizer.normalize("fan chaar kar do").text)
        assertEquals("temperature 18 karo", normalizer.normalize("temperature atharah karo").text)
    }

    @Test
    fun `words that are also everyday words are never read as numbers`() {
        // دو / do is the verb in "kar do"; اسی is "the same"; سو is "so"/sleep; bara is "big";
        // tera is "your"; saath is "with"; chay is "tea". Folding any of them would invent a value.
        assertEquals("کر دو", normalizer.normalize("کر دو").text)
        assertEquals("AC on kar do", normalizer.normalize("AC on kar do").text)
        for (word in listOf("اسی", "سو", "bara", "tera", "saath", "chay", "نو", "بیس")) {
            assertEquals(word, normalizer.normalize(word).text, "'$word' must not become a number")
        }
        for (word in listOf("دو", "do", "اسی", "سو", "bara", "tera", "saath", "chay", "ek", "aik", "ایک", "نو", "nau", "بیس")) {
            assertTrue(word !in TextNormalizer.UR_SCRIPT_NUMBERS && word !in TextNormalizer.ROMAN_UR_NUMBERS, word)
        }
    }

    @Test
    fun `idioms built on the article stay words, so no value is injected (guardian DC-1)`() {
        // "ek baar" / "ایک بار" (once), "ek dum" / "ایک دم" (at once): folding "1" in would hand
        // ADR-093's grounding gate a number the driver never gave.
        for (said in listOf("ek baar AC chala do", "ek dum thanda kar do", "ایک بار ٹھنڈا کر دو", "ایک دم بند کر دو")) {
            assertEquals(said, normalizer.normalize(said).text, said)
        }
    }

    @Test
    fun `reference-attested variant spellings and diacritized words fold (ADR-096)`() {
        // Rekhta prints 26 with diacritics; Wikiversity and Ling spell it with a doubled ب.
        assertEquals("AC 26 pe kar do", normalizer.normalize("AC چَھّبِیس pe kar do").text)
        assertEquals("درجہ حرارت 26 کر دو", normalizer.normalize("درجہ حرارت چھببیس کر دو").text)
        assertEquals("درجہ حرارت 26 کر دو", normalizer.normalize("درجہ حرارت چھبیس کر دو").text)
        // Roman-Urdu spellings the references use.
        for ((word, value) in listOf("taees" to 23, "sataees" to 27, "unnatees" to 29, "giarah" to 11, "navvay" to 90, "sifr" to 0)) {
            assertEquals("fan $value", normalizer.normalize("fan $word").text, word)
        }
        // A diacritic does not turn a longer word into a number: "تیسرا" (third) stays a word.
        assertEquals("تِیسرا", normalizer.normalize("تِیسرا").text)
        // A TRAILING mark still ends the match: decomposed "بارۂ" (ہ + hamza above, U+0654, in
        // "در بارۂ" — "regarding") is not 12 (guardian finding on ADR-096).
        val izafat = "در بار" + "ۂ" + " میں"
        assertEquals(izafat, normalizer.normalize(izafat).text)
    }

    @Test
    fun `every table value is in range`() {
        val all = TextNormalizer.UR_SCRIPT_NUMBERS.values + TextNormalizer.ROMAN_UR_NUMBERS.values +
            TextNormalizer.UR_SCRIPT_HEARD_NUMBERS.values
        assertTrue(all.all { it in 0..100 })
    }

    @Test
    fun `an English car phrase written in Urdu script becomes its English words (ADR-122)`() {
        // CI run 41186831297, clip mix-cmd-fan: whisper wrote "fan speed 3 kar do" like this.
        val heard = normalizer.normalize("فن سپیٹ 3 کردو")
        assertEquals("fan speed 3 کردو", heard.text)
        assertEquals(listOf(TextNormalizer.RULE_UR_SCRIPT_LOANWORD), heard.changes.map { it.ruleId })
        assertEquals("fan speed 4 کر دیں", normalizer.normalize("فین اسپیڈ چار کر دیں").text)
        // Phrases only: "فن" alone is "art", and a word that merely starts like one is not touched.
        for (said in listOf("فن", "یہ فن ہے", "سپیٹ", "فنکار سپیٹ")) {
            assertEquals(said, normalizer.normalize(said).text, said)
        }
    }

    @Test
    fun `a number word spelled as the recognizer heard it folds, from the attested list only (ADR-122)`() {
        // CI run 41186831297, clip mix-cmd-temp (clean): "baees" written "بائیز".
        val heard = normalizer.normalize("تمپریچر کو بائیز پر سیٹ کر دو.")
        assertEquals("تمپریچر کو 22 پر سیٹ کر دو.", heard.text)
        assertEquals(listOf(TextNormalizer.RULE_UR_SCRIPT_NUMBER_HEARD), heard.changes.map { it.ruleId })
        // Whole words only, and no folding rule behind it: a word containing it stays a word.
        assertEquals("بائیزوں", normalizer.normalize("بائیزوں").text)
        // The heard list never repeats or shadows the reference table, and holds no everyday word.
        for (spelling in TextNormalizer.UR_SCRIPT_HEARD_NUMBERS.keys) {
            assertTrue(spelling !in TextNormalizer.UR_SCRIPT_NUMBERS, spelling)
            assertTrue(spelling !in listOf("دو", "اسی", "سو", "نو", "بیس", "ایک"), spelling)
        }
    }
}
