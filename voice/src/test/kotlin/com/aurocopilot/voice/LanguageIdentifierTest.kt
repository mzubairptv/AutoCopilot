package com.aurocopilot.voice

import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals

/** L2 Language ID tests (Phase 0.2 Part 14 — LangID runs on ASR text, not audio). */
class LanguageIdentifierTest {

    private val identifier = LanguageIdentifier()

    @Test
    fun `english text identifies as EN`() {
        assertEquals(Language.EN, identifier.identify("set the temperature to 22"))
        assertEquals(Language.EN, identifier.identify("what is the hvac state"))
    }

    @Test
    fun `urdu script text identifies as UR_SCRIPT`() {
        assertEquals(Language.UR_SCRIPT, identifier.identify("درجہ حرارت کم کرو"))
        assertEquals(Language.UR_SCRIPT, identifier.identify("ایئر کنڈیشن چلا دو"))
    }

    @Test
    fun `roman urdu text identifies as ROMAN_UR`() {
        assertEquals(Language.ROMAN_UR, identifier.identify("AC 22 pe kar do"))
        assertEquals(Language.ROMAN_UR, identifier.identify("AC chala do"))
        assertEquals(Language.ROMAN_UR, identifier.identify("volume thanda karo nahi awaaz barhao"))
    }

    @Test
    fun `code-switched script plus latin text identifies as MIXED`() {
        assertEquals(Language.MIXED, identifier.identify("AC on kar do aur درجہ حرارت کم کرو"))
    }

    @Test
    fun `section 26 code-switch example stays latin and identifies as ROMAN_UR`() {
        // §26's worked example is Roman-Urdu text, not script — LID must not over-eagerly
        // split it; code-switch SEMANTICS are the SLM's job downstream, not this stage's.
        assertEquals(
            Language.ROMAN_UR,
            identifier.identify("AC on kar do aur fan thora slow kar do please"),
        )
    }
}
