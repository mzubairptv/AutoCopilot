package com.aurocopilot.agent.chat

import com.aurocopilot.domain.Language

/** The small-talk kinds the chat leg answers without a model (closed). */
enum class SmallTalkKind { GREETING, THANKS, FAREWELL, IDENTITY, WELLBEING }

/**
 * ADR-104: conversational niceties, answered from closed tables in all three registers — no model,
 * no retrieval, nothing that could act. An utterance is small talk only when it EQUALS a table entry
 * (after case, punctuation and whitespace are normalised), so "hi, set the temperature to 22" is a
 * command and never a greeting. "What can you do" is deliberately absent: the capabilities read is
 * a catalog tool and keeps its verified answer.
 */
object SmallTalk {

    private val TABLE: Map<SmallTalkKind, Set<String>> = mapOf(
        SmallTalkKind.GREETING to setOf(
            "hi", "hello", "hey", "hi there", "hello there", "hey there", "good morning", "good afternoon",
            "good evening", "salam", "salaam", "assalam o alaikum", "assalamualaikum", "assalam alaikum",
            "aoa", "السلام علیکم", "سلام",
        ),
        SmallTalkKind.THANKS to setOf(
            "thanks", "thank you", "thank you so much", "thanks a lot", "many thanks", "shukriya", "shukria",
            "bohat shukriya", "bahut shukriya", "شکریہ", "بہت شکریہ",
        ),
        SmallTalkKind.FAREWELL to setOf(
            "bye", "goodbye", "good bye", "see you", "see you later", "khuda hafiz", "allah hafiz",
            "خدا حافظ", "اللہ حافظ",
        ),
        SmallTalkKind.IDENTITY to setOf(
            "who are you", "what are you", "what is your name", "what's your name", "tum kaun ho",
            "aap kaun hain", "aap kon hain", "tumhara naam kya hai", "آپ کون ہیں", "تم کون ہو", "آپ کا نام کیا ہے",
        ),
        SmallTalkKind.WELLBEING to setOf(
            "how are you", "how are you doing", "kaise ho", "kese ho", "aap kaise hain", "aap kese hain",
            "کیسے ہو", "آپ کیسے ہیں",
        ),
    )

    /** The small-talk kind [utterance] is, or null. */
    fun classify(utterance: String): SmallTalkKind? {
        val key = normalise(utterance)
        if (key.isEmpty()) return null
        return TABLE.entries.firstOrNull { (_, phrases) -> key in phrases }?.key
    }

    /** Roman-Urdu table entries — so "assalam o alaikum" is answered in Roman Urdu, not English. */
    private val ROMAN_UR_PHRASES = setOf(
        "salam", "salaam", "assalam o alaikum", "assalamualaikum", "assalam alaikum", "aoa", "shukriya",
        "shukria", "bohat shukriya", "bahut shukriya", "khuda hafiz", "allah hafiz", "tum kaun ho",
        "aap kaun hain", "aap kon hain", "tumhara naam kya hai", "kaise ho", "kese ho", "aap kaise hain", "aap kese hain",
    )

    /** The register of a small-talk utterance: Urdu script, a Roman-Urdu table entry, or English. */
    fun registerOf(utterance: String): Language = when {
        utterance.any { it in '؀'..'ۿ' } -> Language.UR_SCRIPT
        normalise(utterance) in ROMAN_UR_PHRASES -> Language.ROMAN_UR
        else -> Language.EN
    }

    internal fun normalise(utterance: String): String =
        utterance.lowercase()
            .replace(Regex("""[?!.,؟۔،'"]"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    /** The fixed reply for [kind] in [language]. */
    fun reply(kind: SmallTalkKind, language: Language): String = when (language) {
        Language.EN -> when (kind) {
            // ADR-131: a greeting promises no control, because what this car allows differs by build.
            SmallTalkKind.GREETING -> "Hello! Ask me about this car, or ask for a change and I'll tell you if this car allows it."
            SmallTalkKind.THANKS -> "You're welcome."
            SmallTalkKind.FAREWELL -> "Goodbye — drive safely."
            SmallTalkKind.IDENTITY -> "I'm AuroCopilot, the assistant in this car. I run entirely on the car and answer from its own manual."
            SmallTalkKind.WELLBEING -> "All systems ready. How can I help?"
        }
        Language.ROMAN_UR, Language.MIXED -> when (kind) {
            SmallTalkKind.GREETING -> "Assalam o alaikum! Gari ke baare mein poochein, ya koi tabdeeli kahein, main bataunga ke ye gari is ki ijazat deti hai ya nahi."
            SmallTalkKind.THANKS -> "Koi baat nahi."
            SmallTalkKind.FAREWELL -> "Khuda hafiz — mehfooz safar."
            SmallTalkKind.IDENTITY -> "Main AuroCopilot hoon, is gari ka assistant. Main poori tarah gari par chalta hoon aur isi ki kitaab se jawab deta hoon."
            SmallTalkKind.WELLBEING -> "Sab tayyar hai. Main kya madad karoon?"
        }
        Language.UR_SCRIPT -> when (kind) {
            SmallTalkKind.GREETING -> "السلام علیکم! گاڑی کے بارے میں پوچھیں، یا کوئی تبدیلی کہیں، میں بتاؤں گا کہ یہ گاڑی اس کی اجازت دیتی ہے یا نہیں۔"
            SmallTalkKind.THANKS -> "کوئی بات نہیں۔"
            SmallTalkKind.FAREWELL -> "خدا حافظ — محفوظ سفر۔"
            SmallTalkKind.IDENTITY -> "میں AuroCopilot ہوں، اس گاڑی کا معاون۔ میں مکمل طور پر گاڑی پر چلتا ہوں اور اسی کی کتاب سے جواب دیتا ہوں۔"
            SmallTalkKind.WELLBEING -> "سب تیار ہے۔ میں کیا مدد کروں؟"
        }
    }
}
