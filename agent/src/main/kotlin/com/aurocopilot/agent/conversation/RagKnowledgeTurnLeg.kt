package com.aurocopilot.agent.conversation

import com.aurocopilot.domain.Language
import com.aurocopilot.rag.OkfMarkdownBundle
import com.aurocopilot.rag.PassageRelevance
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagQuery
import com.aurocopilot.rag.RagStatus
import java.util.UUID

/**
 * Plan Phase 4: the extractive [KnowledgeTurnLeg] over the L4 retrieval port.
 *
 * Deterministic end to end — the same corpus and utterance give the same answer:
 *
 *  1. **Is it a question?** A closed marker table per register ([isQuestion]); anything else is
 *     not this leg's turn and answers null.
 *  2. **Retrieve** through [RAGOrchestratorPort] (hybrid + rerank + corrective, unchanged).
 *  3. **Abstain** unless the status is EVIDENCE — "I don't have local information" is an answer,
 *     a guess is not (Phase 0.4 §21).
 *  4. **Quote** the best section, plus a second one from a DIFFERENT concept when it scores within
 *     [SECOND_SOURCE_RATIO] of the first (two sources that both answer are both shown, never
 *     merged into one claim). Evidence flagged as suspected prompt injection is never quoted.
 *  5. **Escalate**: a cited safety-critical section appends the fixed escalation line.
 *
 * [describe] resolves a retrieved chunk to its citation; the composition root binds it to the
 * corpus, because the retrieval result deliberately carries no title (it is evidence, not prose).
 */
class RagKnowledgeTurnLeg(
    private val rag: RAGOrchestratorPort,
    private val describe: (chunkId: UUID, documentId: UUID) -> SectionDescription?,
    private val maxQuoteChars: Int = DEFAULT_MAX_QUOTE_CHARS,
    /** ADR-161: the check a passage must pass to be quoted; the shipped app binds the corpus-weighted one. */
    private val relevance: PassageRelevance = PassageRelevance.TERM_COVERAGE,
) : KnowledgeTurnLeg {

    /** What the leg needs to cite one retrieved chunk. */
    data class SectionDescription(
        val title: String,
        val conceptId: String,
        val trustLevel: String,
        val safetyCritical: Boolean,
    )

    override fun answer(utterance: String, language: Language?): KnowledgeTurnAnswer? {
        if (!isQuestion(utterance)) return null
        // Phase 0.4 §3.1/§9: the CURRENT state of this vehicle and this driver's own data are never
        // answered from documents — a manual cannot say how fast you are going. Declining keeps the
        // caller's own reply (guardian P4-3, measured: "what is my current speed" quoted the
        // commands page before this guard existed).
        if (isLiveStateQuestion(utterance)) return null
        val register = language ?: registerOf(utterance)
        val texts = KnowledgeRegisterTexts.of(register)
        val query = queryFor(utterance)
        val result = rag.retrieve(RagQuery(text = query))
        if (result.status != RagStatus.EVIDENCE) return abstain(register, texts)

        val usable = result.evidence
            .filter { !it.suspectedPromptInjection }
            // Relevance is not enough: BM25 ranks SOMETHING for any query with a shared word, so a
            // section is citable only if it covers enough of the question's content terms.
            .filter { relevance.coverage(query, it.text) >= MIN_EVIDENCE_COVERAGE }
            .mapNotNull { evidence -> describe(evidence.chunkId, evidence.documentId)?.let { evidence to it } }
        val first = usable.firstOrNull() ?: return abstain(register, texts)
        val second = usable.drop(1).firstOrNull { (evidence, description) ->
            description.conceptId != first.second.conceptId &&
                evidence.score >= first.first.score * SECOND_SOURCE_RATIO
        }
        val cited = listOfNotNull(first, second)
        // ADR-106 follow-up: the framing follows the script of what is QUOTED. A mixed-script question
        // can retrieve the Urdu sections; Roman-Urdu framing around an Urdu-script passage was one
        // reply in two scripts (and spoken by the wrong voice).
        val shown = replyRegisterFor(register, first.first.text)
        val shownTexts = if (shown == register) texts else KnowledgeRegisterTexts.of(shown)
        val body = cited.joinToString("\n\n") { (evidence, description) ->
            shownTexts.quote(description.title, excerpt(OkfMarkdownBundle.bodyOf(evidence.text, description.title)))
        }
        val escalate = cited.any { it.second.safetyCritical }
        val text = if (escalate) body + "\n\n" + shownTexts.safetyEscalation else body
        return KnowledgeTurnAnswer(
            text = text,
            language = shown,
            grounded = true,
            sources = cited.map { (_, d) -> KnowledgeSource(d.title, d.conceptId, d.trustLevel) },
            safetyEscalation = escalate,
        )
    }

    private fun abstain(register: Language, texts: KnowledgeRegisterTexts): KnowledgeTurnAnswer =
        KnowledgeTurnAnswer(text = texts.noLocalKnowledge, language = register, grounded = false, sources = emptyList())

    /**
     * Structured lookup (plan E.5): a diagnostic code is a STRUCTURE question — no bundle section
     * names an individual code, so the code alone would match nothing useful. The query is expanded
     * with the concept's own vocabulary, and the code stays in it.
     */
    internal fun queryFor(utterance: String): String = when {
        // 2026-12-29: what to do about a warning light, and no colour was understood: look for the red light's advice.
        isColourlessWarningQuestion(utterance) ->
            if (com.aurocopilot.rag.UrduQueryBridge.hasUrduScript(utterance)) "$utterance چلتے وقت سرخ وارننگ لائٹ" else "$utterance red warning while driving"
        !DTC.containsMatchIn(utterance) -> utterance
        // ADR-106: an Urdu question searches the Urdu sections, so it is expanded in Urdu.
        com.aurocopilot.rag.UrduQueryBridge.hasUrduScript(utterance) -> "$utterance تشخیصی ٹربل کوڈ کی ساخت"
        else -> "$utterance diagnostic trouble code structure"
    }

    /** The quoted passage: whole sentences up to [maxQuoteChars], never a cut mid-word. */
    internal fun excerpt(passage: String): String {
        val text = passage.replace(Regex("\\s+"), " ").trim()
        if (text.length <= maxQuoteChars) return text
        val window = text.substring(0, maxQuoteChars)
        val sentenceEnd = window.lastIndexOfAny(charArrayOf('.', '!', '?', '۔'))
        val cut = if (sentenceEnd >= maxQuoteChars / 3) sentenceEnd + 1 else window.lastIndexOf(' ').coerceAtLeast(1)
        return text.substring(0, cut).trim() + if (sentenceEnd >= maxQuoteChars / 3) "" else " …"
    }

    companion object {
        const val DEFAULT_MAX_QUOTE_CHARS: Int = 420

        /** A second concept is cited when it scores at least this share of the best one. */
        const val SECOND_SOURCE_RATIO: Float = 0.75f

        /** Share of the question's content terms a section must contain to be cited. */
        const val MIN_EVIDENCE_COVERAGE: Double = 0.5

        private val DTC = Regex("""\b[PBCU][0-3][0-9A-F]{3}\b""", RegexOption.IGNORE_CASE)

        // Closed question-marker tables. Word-boundary matched on the normalized utterance.
        private val EN_LEADS = setOf(
            "what", "what's", "whats", "how", "why", "which", "when", "where", "who", "is", "are",
            "can", "could", "does", "do", "should", "explain", "tell", "describe", "define",
        )
        private val ROMAN_UR_MARKERS = setOf(
            "kya", "kia", "kaise", "kesay", "kaisay", "kyun", "kyon", "kab", "kahan", "kaun",
            "batao", "bataen", "bataein", "batayein", "samjhao", "matlab",
        )
        private val URDU_MARKERS = setOf("کیا", "کیسے", "کیوں", "کب", "کہاں", "کون", "بتائیں", "بتاؤ", "سمجھائیں", "مطلب")

        private val WARNING_LIGHT = listOf("warning", "وارننگ", "وارنگ")
        private val WHAT_TO_DO = setOf("do", "karun", "karoon", "karein", "karen", "karna", "کروں", "کریں", "کرنا")
        private val COLOURS = setOf(
            "red", "amber", "yellow", "orange", "green", "blue", "white", "laal", "lal", "surkh", "peeli", "peela", "pili", "hari", "neeli",
            "سرخ", "لال", "امبر", "پیلی", "پیلا", "پیلے", "نارنجی", "سبز", "ہری", "ہرا", "نیلی", "نیلا", "سفید",
        )

        /**
         * 2026-12-29: "what should I do about the warning light?" with no colour in it. In noise the recognizer wrote
         * "صرخوارنگ لائٹ" for "سرخ وارننگ لائٹ" and the driver of a red light was read the amber advice (run
         * 52486330538). Stopping for an amber light costs minutes; driving on with a red one can cost much more.
         */
        internal fun isColourlessWarningQuestion(utterance: String): Boolean {
            val words = utterance.lowercase().split(Regex("[\\s,.!؟?]+")).filter { it.isNotEmpty() }
            return words.any { w -> WARNING_LIGHT.any { it in w } } && words.any { it in WHAT_TO_DO } && words.none { it in COLOURS }
        }

        /** Whether [utterance] is phrased as a question (or names a diagnostic code). */
        /**
         * ADR-107: a question asking for an EXPLANATION — how something works, why, or what something
         * means — in any register. Closed and conservative: a digit or an on/off word disqualifies it
         * (commands carry a value or a state), and a live-state question ("my speed now") is not one.
         */
        fun isExplanationQuestion(utterance: String): Boolean {
            val text = utterance.lowercase().trim()
            if (text.isEmpty() || text.any { it.isDigit() } || isLiveStateQuestion(utterance)) return false
            val words = text.split(Regex("[\\s,.!؟?]+")).filter { it.isNotEmpty() }
            if (words.any { it in COMMAND_WORDS }) return false
            if (EXPLAIN_PHRASES.any { text.startsWith(it) || text.contains(" $it") }) return true
            return words.any { it in EXPLAIN_WORDS }
        }

        /**
         * ADR-161: a question that may be answered from the documents where the reply would otherwise be
         * "please say that more clearly". Narrower than [isQuestion]: a command verb or a number means the
         * driver may want something done, so it keeps the clarification, and one content word alone ("what
         * about the fan?") really is unclear.
         */
        fun isReferenceQuestion(utterance: String): Boolean {
            if (!isQuestion(utterance) || isLiveStateQuestion(utterance)) return false
            if (utterance.any { it.isDigit() } && !DTC.containsMatchIn(utterance)) return false
            val words = utterance.lowercase().split(Regex("[\\s,.!؟?]+")).filter { it.isNotEmpty() }
            return words.none { it in COMMAND_WORDS } && com.aurocopilot.rag.UrduQueryBridge.contentTerms(utterance).size >= 2
        }

        private val EXPLAIN_PHRASES = listOf(
            "how is", "how are", "how does", "how do", "why", "what does", "what do", "explain", "tell me about",
            // ADR-149: "does it work without internet?" asks how the app works (CI 44873110562: clip ur-q-offline was
            // heard at CER 0.04 and answered with a state dump). English only, and only with "it"/"this": an Urdu
            // "کام کرتا ہے" has any subject ("کیا اے سی کام کرتا ہے؟" asks about the AC), so Urdu and Roman Urdu reach
            // this rule through the offline words below, never through "works" alone.
            "does it work", "does this work", "will it work", "can it work", "آف لائن",
        )
        private val EXPLAIN_WORDS = setOf(
            "mean", "means", "meaning", "explain", "kaise", "kaisay", "kyun", "kyon", "matlab", "samjhao",
            "کیسے", "کیوں", "مطلب", "سمجھائیں", "سمجھاؤ",
            // ADR-149: the app's offline promise; the recognizer spells the Urdu word both ways.
            "offline", "internet", "انٹرنیٹ", "انٹرنٹ",
        )
        private val COMMAND_WORDS = setOf(
            "set", "turn", "switch", "change", "increase", "decrease", "raise", "lower", "on", "off", "up", "down",
            "karo", "kar", "kardo", "badhao", "kam", "band", "chalao",
            "کرو", "کر", "کریں", "بڑھاؤ", "بند", "چلاؤ", "لگاؤ",
        )

        fun isQuestion(utterance: String): Boolean {
            val text = utterance.trim()
            if (text.isEmpty()) return false
            if (text.endsWith("?") || text.endsWith("؟")) return true
            if (DTC.containsMatchIn(text)) return true
            val words = text.lowercase().split(Regex("[\\s,.!؟?]+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return false
            if (words.first() in EN_LEADS) return true
            return words.any { it in ROMAN_UR_MARKERS || it in URDU_MARKERS }
        }

        // Closed live-state tables: a "now" marker alone, or a first-person possessive together
        // with a vehicle/trip quantity, makes the question about live or personal data.
        private val NOW_MARKERS = setOf("current", "currently", "now", "abhi", "abhee", "ابھی")
        private val POSSESSIVES = setOf("my", "mine", "mera", "meri", "mere", "میرا", "میری", "میرے")
        private val LIVE_NOUNS = setOf(
            "speed", "rpm", "fuel", "score", "trip", "trips", "distance", "mileage", "odometer",
            "gear", "range", "battery", "temperature", "volume", "fan",
            "رفتار", "فیول", "اسکور", "سفر", "فاصلہ",
        )

        /** Whether [utterance] asks about live vehicle state or the driver's own recorded data. */
        fun isLiveStateQuestion(utterance: String): Boolean {
            val words = utterance.lowercase().split(Regex("[\\s,.!؟?]+")).filter { it.isNotEmpty() }.toSet()
            if (words.any { it in NOW_MARKERS }) return true
            return words.any { it in POSSESSIVES } && words.any { it in LIVE_NOUNS }
        }

        /**
         * ADR-106 follow-up: the register an answer built from [sourceText] is SHOWN in. A Roman-Urdu or
         * mixed-script question answered from an Urdu-script section is answered in Urdu script —
         * the only register in which the answer can be checked against its source word by word, and
         * the one the source's words are written in. Every other case keeps [asked].
         */
        fun replyRegisterFor(asked: Language, sourceText: String): Language =
            if ((asked == Language.MIXED || asked == Language.ROMAN_UR) && com.aurocopilot.rag.UrduQueryBridge.hasUrduScript(sourceText)) {
                Language.UR_SCRIPT
            } else {
                asked
            }

        /** The reply register when the caller supplied none: script first, then Roman-Urdu markers. */
        fun registerOf(utterance: String): Language = when {
            utterance.any { it in '؀'..'ۿ' } -> Language.UR_SCRIPT
            utterance.lowercase().split(Regex("\\s+")).any { it in ROMAN_UR_MARKERS } -> Language.ROMAN_UR
            else -> Language.EN
        }
    }
}

/**
 * The knowledge leg's fixed wording per register. Only the FRAMING is localized: the quoted passage
 * is the corpus text verbatim, in the language the section was written in — translating it would be
 * generating content the corpus does not contain.
 */
internal data class KnowledgeRegisterTexts(
    val noLocalKnowledge: String,
    val safetyEscalation: String,
    private val quoteTemplate: String,
) {
    fun quote(title: String, passage: String): String =
        quoteTemplate.replace("{title}", title).replace("{passage}", passage)

    companion object {
        private val EN = KnowledgeRegisterTexts(
            noLocalKnowledge = "I don't have local information about that.",
            safetyEscalation = "If this involves a warning while driving, stop when it is safe and contact a qualified technician.",
            quoteTemplate = "From \"{title}\": {passage}",
        )
        private val ROMAN_UR = KnowledgeRegisterTexts(
            noLocalKnowledge = "Is baare mein mere paas local maloomat nahi hain.",
            safetyEscalation = "Agar yeh chalte waqt kisi warning se mutaliq hai, to mehfooz jagah ruk kar kisi qualified technician se rabta karein.",
            quoteTemplate = "\"{title}\" ke mutabiq: {passage}",
        )
        private val UR_SCRIPT = KnowledgeRegisterTexts(
            noLocalKnowledge = "اس بارے میں میرے پاس مقامی معلومات نہیں ہیں۔",
            safetyEscalation = "اگر یہ چلتے وقت کسی وارننگ سے متعلق ہے تو محفوظ جگہ رک کر کسی ماہر ٹیکنیشن سے رابطہ کریں۔",
            quoteTemplate = "«{title}» کے مطابق: {passage}",
        )

        fun of(language: Language): KnowledgeRegisterTexts = when (language) {
            Language.EN -> EN
            Language.ROMAN_UR, Language.MIXED -> ROMAN_UR
            Language.UR_SCRIPT -> UR_SCRIPT
        }
    }
}
