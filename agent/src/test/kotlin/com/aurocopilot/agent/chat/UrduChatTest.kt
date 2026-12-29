package com.aurocopilot.agent.chat

import com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg
import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * ADR-106: the chat leg answers in Urdu script from the bundle's Urdu sections, through the SAME
 * validator — whose Urdu-specific rules are pinned here: Urdu digits and letter variants are the
 * sources' own, a third script is rejected, word salad built from source words is rejected (phrase
 * support), negations need a negated source sentence, an imperative is advice and not an action claim,
 * and a passage-title echo is not part of the answer.
 */
class UrduChatTest {

    private val idle = "سفر کے پیمانے › آئیڈل ٹائم: آئیڈل ٹائم کا حساب: سفر کے دوران وہ سیکنڈ جن میں رفتار 0.3 m/s یا اس سے کم ہو۔"
    private val controls = "گاڑی کے کنٹرول › کنٹرول جو آرو کوپائلٹ کے پاس نہیں: لائٹس، وائپرز، دروازے اور کھڑکیاں۔ یہ جان بوجھ کر نہ آواز سے دستیاب ہیں نہ ٹیکسٹ سے۔"
    private val red = "وارننگ لائٹس › چلتے وقت سرخ وارننگ لائٹ: رفتار کم کریں، کسی محفوظ جگہ رکیں اور اگر کتاب میں لکھا ہو تو انجن بند کر دیں۔"

    private fun v(raw: String, passages: List<String> = listOf(idle), question: String = "آئیڈل ٹائم کا حساب کیسے ہوتا ہے؟") =
        GroundedAnswerValidator.validate(raw, passages, question, Language.UR_SCRIPT)

    @Test
    fun `an Urdu answer in the sources' words is accepted`() {
        val ok = assertIs<AnswerVerdict.Accepted>(v("آئیڈل ٹائم سفر کے دوران وہ سیکنڈ ہیں جن میں رفتار 0.3 m/s یا اس سے کم ہو [1]۔"))
        assertEquals(listOf(1), ok.cited)
        assertTrue("[1]" !in ok.text)
    }

    @Test
    fun `Urdu digits and Arabic letter variants are the sources' own`() {
        // ۰.۳ is 0.3; ي and ك are the Arabic forms a recognizer or model may emit for ی and ک.
        assertIs<AnswerVerdict.Accepted>(v("آئیڈل ٹائم سفر کے دوران وہ سیکنڈ ہیں جن میں رفتار ۰.۳ m/s یا اس سے کم ہو [۱]۔"))
        assertIs<AnswerVerdict.Accepted>(v("آئیڈل ٹائم سفر کے دوران وہ سيکنڈ ہیں جن میں رفتار 0.3 m/s یا اس سے كم ہو [1]۔"))
    }

    @Test
    fun `a Devanagari word inside an Urdu answer is rejected`() {
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.REGISTER_MISMATCH),
            v("हाँ، آئیڈل ٹائم سفر کے دوران وہ سیکنڈ ہیں جن میں رفتار 0.3 m/s یا اس سے کم ہو [1]۔"),
        )
    }

    @Test
    fun `a word salad of source words is rejected by phrase support`() {
        // Every content word is in the source; the sentence is not (the gemma case, measured).
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_SENTENCE),
            v("رفتار حساب سیکنڈ آئیڈل دوران ٹائم سفر کم [1]۔"),
        )
    }

    @Test
    fun `an Urdu denial needs a negated source sentence`() {
        val q = "کیا یہ لائٹس کنٹرول کر سکتا ہے؟"
        assertIs<AnswerVerdict.Accepted>(v("لائٹس اور وائپرز جان بوجھ کر نہ آواز سے دستیاب ہیں نہ ٹیکسٹ سے [1]۔", listOf(controls), q))
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_NEGATION),
            v("آئیڈل ٹائم سفر کے دوران وہ سیکنڈ نہیں ہیں جن میں رفتار 0.3 m/s یا اس سے کم ہو [1]۔"),
        )
    }

    @Test
    fun `the sources' imperative advice is not an action claim, a past-tense claim is`() {
        assertTrue(!GroundedAnswerValidator.containsActionClaim("اگر کتاب میں لکھا ہو تو انجن بند کر دیں۔"))
        assertTrue(GroundedAnswerValidator.containsActionClaim("میں نے ٹمپریچر 22 کر دیا۔"))
        assertTrue(GroundedAnswerValidator.containsActionClaim("انجن بند کر دیا گیا۔"))
        assertIs<AnswerVerdict.Accepted>(
            v("چلتے وقت سرخ وارننگ لائٹ: رفتار کم کریں، کسی محفوظ جگہ رکیں اور اگر کتاب میں لکھا ہو تو انجن بند کر دیں [1]۔", listOf(red), "سرخ وارننگ لائٹ آئے تو کیا کروں؟"),
        )
    }

    @Test
    fun `a leading passage-title echo is dropped from the answer`() {
        val ok = assertIs<AnswerVerdict.Accepted>(
            v("سفر کے پیمانے › آئیڈل ٹائم: آئیڈل ٹائم سفر کے دوران وہ سیکنڈ ہیں جن میں رفتار 0.3 m/s یا اس سے کم ہو [1]۔"),
        )
        assertTrue(ok.text.startsWith("آئیڈل ٹائم سفر"), ok.text)
    }

    @Test
    fun `the Urdu prompt asks for Urdu script in the sources' words`() {
        val p = ChatPromptBuilder.build("آئیڈل ٹائم کیا ہے؟", Language.UR_SCRIPT, listOf(GroundingPassage(1, "t", idle)), emptyList())
        assertTrue("Urdu script only" in p.system && "Devanagari" in p.system && "words of the sources" in p.system)
    }

    @Test
    fun `a mixed or Roman-Urdu question answered from an Urdu section is answered in Urdu script`() {
        val urduSource = "آئیڈل ٹائم کا حساب: سفر کے دوران وہ سیکنڈ"
        val englishSource = "Idle time: seconds during the trip at or below 0.3 m/s."
        assertEquals(Language.UR_SCRIPT, RagKnowledgeTurnLeg.replyRegisterFor(Language.MIXED, urduSource))
        assertEquals(Language.UR_SCRIPT, RagKnowledgeTurnLeg.replyRegisterFor(Language.ROMAN_UR, urduSource))
        // From an English source the asked register stands; English and Urdu-script are never changed.
        assertEquals(Language.MIXED, RagKnowledgeTurnLeg.replyRegisterFor(Language.MIXED, englishSource))
        assertEquals(Language.ROMAN_UR, RagKnowledgeTurnLeg.replyRegisterFor(Language.ROMAN_UR, englishSource))
        assertEquals(Language.EN, RagKnowledgeTurnLeg.replyRegisterFor(Language.EN, urduSource))
        assertEquals(Language.UR_SCRIPT, RagKnowledgeTurnLeg.replyRegisterFor(Language.UR_SCRIPT, englishSource))
    }

    @Test
    fun `an Urdu question is answered in the Urdu register when the caller names none`() {
        assertEquals(Language.UR_SCRIPT, RagKnowledgeTurnLeg.registerOf("آئیڈل ٹائم کیا ہے؟"))
    }

    @Test
    fun `ADR-164 - a title that is the subject of the answer is kept, a title used as a label is dropped`() {
        val passages = listOf("Auto stop: Auto stop turns the engine off when the car waits at a signal.")
        for (raw in listOf("Auto stop turns the engine off when the car waits at a signal [1].", "Auto stop: Auto stop turns the engine off when the car waits at a signal [1].")) {
            val verdict = GroundedAnswerValidator.validate(raw, passages, "what does auto stop do", Language.EN)
            assertEquals("Auto stop turns the engine off when the car waits at a signal.", (verdict as AnswerVerdict.Accepted).text)
        }
    }
}
