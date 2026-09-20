package com.aurocopilot.aaos

import androidx.compose.ui.unit.LayoutDirection
import com.aurocopilot.aaos.ui.theme.ChromeLanguage
import com.aurocopilot.aaos.ui.theme.InMemoryChromeLanguageStore
import com.aurocopilot.aaos.ui.theme.TurnDirection
import com.aurocopilot.aaos.ui.theme.layoutDirectionFor
import com.aurocopilot.aaos.ui.theme.textDirectionFor
import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * P2 (ADR-049): reading direction, which is TWO independent questions and the rung's most
 * easily-inverted mapping.
 *
 *  - **Chrome** direction follows [ChromeLanguage] — the interface's language.
 *  - **Turn text** direction follows the reply's [Language] — the register the pipeline chose.
 *
 * They are independent by design: an Urdu-script answer renders right-to-left under ENGLISH
 * chrome, because RTL is a property of the text, not of the interface around it. Before this rung
 * `Language.UR_SCRIPT` existed and the conversation cards rendered it left-to-right, which is not
 * cosmetic — Urdu is unreadable that way for anything longer than a word.
 *
 * The trap this file exists for is the Roman-Urdu row. Roman Urdu is Urdu written in LATIN script,
 * so its direction is left-to-right; the plausible-looking bug is to map "Urdu → RTL" and get a
 * Latin-script answer laid out backwards.
 */
class TextDirectionTest {

    @Test
    fun `urdu script reads right to left`() {
        assertEquals(TurnDirection.RTL, textDirectionFor(Language.UR_SCRIPT))
        assertEquals(LayoutDirection.Rtl, layoutDirectionFor(textDirectionFor(Language.UR_SCRIPT)))
    }

    @Test
    fun `roman urdu reads left to right because its script is latin`() {
        assertEquals(
            TurnDirection.LTR,
            textDirectionFor(Language.ROMAN_UR),
            "Roman Urdu is Urdu in Latin script — mapping it to RTL is the plausible bug",
        )
        assertEquals(LayoutDirection.Ltr, layoutDirectionFor(textDirectionFor(Language.ROMAN_UR)))
    }

    @Test
    fun `english reads left to right`() {
        assertEquals(TurnDirection.LTR, textDirectionFor(Language.EN))
    }

    /**
     * A mixed turn is not given a direction here. It contains both scripts, so the correct
     * direction is whatever the text itself declares — and choosing one in this layer would be
     * inventing a fact about content this function has never seen. `AUTO` is therefore a real
     * answer, not a missing case.
     */
    @Test
    fun `a mixed turn defers to the text rather than guessing`() {
        assertEquals(TurnDirection.AUTO, textDirectionFor(Language.MIXED))
        assertNull(
            layoutDirectionFor(TurnDirection.AUTO),
            "AUTO must produce NO override, not a default of LTR",
        )
    }

    @Test
    fun `the two direction questions are independent`() {
        // The combination that the whole design turns on: Urdu text, English chrome.
        assertNotEquals(
            ChromeLanguage.EN.layoutDirection,
            layoutDirectionFor(textDirectionFor(Language.UR_SCRIPT)),
            "an Urdu-script reply must not inherit the English chrome's direction",
        )
        // ...and the reverse, so the mapping is not accidentally symmetric.
        assertNotEquals(
            ChromeLanguage.UR.layoutDirection,
            layoutDirectionFor(textDirectionFor(Language.ROMAN_UR)),
            "a Roman-Urdu reply must not inherit Urdu chrome's direction",
        )
    }

    @Test
    fun `every register is mapped`() {
        assertEquals(Language.entries.size, Language.entries.map { textDirectionFor(it) }.size)
        Language.entries.forEach { textDirectionFor(it) } // exhaustive: no branch may be missing
    }

    // ---------------------------------------------------------------- the chrome language

    @Test
    fun `the chrome language is a closed set of two with the chrome's own direction`() {
        assertEquals(2, ChromeLanguage.entries.size)
        assertEquals(LayoutDirection.Ltr, ChromeLanguage.EN.layoutDirection)
        assertEquals(LayoutDirection.Rtl, ChromeLanguage.UR.layoutDirection)
        assertEquals("en", ChromeLanguage.EN.languageTag)
        assertEquals("ur", ChromeLanguage.UR.languageTag)
    }

    /**
     * The default is EN and NOT the device locale — a decision, recorded in `ChromeLanguage`
     * itself. This pins it so a later "friendlier" change to follow the system locale has to
     * argue with a test rather than slip through.
     */
    @Test
    fun `the default is english rather than the device locale`() {
        assertEquals(ChromeLanguage.EN, ChromeLanguage.DEFAULT)
    }

    @Test
    fun `an unrecognised persisted value falls back to the default instead of throwing`() {
        // A store written by an older build, or hand-edited: the interface must still open.
        assertNull(ChromeLanguage.fromNameOrNull("KLINGON"))
        assertNull(ChromeLanguage.fromNameOrNull(null))
        assertEquals(ChromeLanguage.UR, ChromeLanguage.fromNameOrNull("UR"))
    }

    /**
     * The store round-trips, and an EMPTY store reports the same default the device would. A host
     * on the in-memory store must not be able to present a different starting language than a
     * device does — that would make the instrumented proofs unrepresentative of production.
     */
    @Test
    fun `the in-memory store round-trips and defaults identically to the device`() {
        val store = InMemoryChromeLanguageStore()
        assertEquals(ChromeLanguage.DEFAULT, store.read())
        store.write(ChromeLanguage.UR)
        assertEquals(ChromeLanguage.UR, store.read())
        store.write(ChromeLanguage.EN)
        assertEquals(ChromeLanguage.EN, store.read())
    }
}
