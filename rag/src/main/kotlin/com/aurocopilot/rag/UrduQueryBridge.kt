package com.aurocopilot.rag

/**
 * ADR-106: cross-lingual retrieval over the English knowledge bundle, deterministically.
 *
 * The bundle is English and retrieval is lexical (BM25 + term vectors), so a question in Urdu script
 * ("آئیڈل ٹائم کا حساب کیسے ہوتا ہے") shared no term with any section and every such question was
 * answered "no local information". This bridge appends the English terms of the Urdu (and
 * Roman-Urdu) car-domain words it recognises to the query, from a CLOSED glossary: no model
 * translates the query, so nothing generated can steer retrieval.
 *
 * [englishTerms] is the coverage signal's view of the same question: glossed words become their
 * English terms, Urdu function words are dropped, and an Urdu content word the glossary does NOT
 * know is KEPT, so it counts as uncovered. Dropping it would make a half-understood question look
 * fully covered.
 *
 * [normalise] folds the Arabic-block letter variants that recognizers emit (ي/ى → ی, ك → ک, ه → ہ),
 * strips diacritics and maps Urdu/Arabic-Indic digits to ASCII — the validator uses it too, so a
 * number written ۲۲ in an Urdu answer is the 22 of its source.
 */
object UrduQueryBridge {

    /** [text] with the English terms of every glossary word or phrase it contains appended; unchanged when none. */
    fun bridge(text: String): String {
        val glosses = glossesOf(text)
        return if (glosses.isEmpty()) text else text + " " + glosses.joinToString(" ")
    }

    /**
     * The text retrieval searches with. An Urdu-script question loses its function words first
     * (کی، کا، ہے occur in every Urdu section, and BM25 still scores them, so a short section that
     * mentions a topic once outranked the section about it); Roman-Urdu and English text is the
     * question itself. Either way the glossary terms ride along ([bridge]).
     */
    fun retrievalText(text: String): String {
        if (!hasUrduScript(text)) return bridge(text)
        val content = contentTerms(text).joinToString(" ").ifBlank { text }
        return bridge(content).let { if (it == content) content else it }
    }

    /** The question's content terms in English (see the class comment for unknown words). */
    fun englishTerms(text: String): List<String> {
        var rest = " " + normalise(text).lowercase() + " "
        val terms = ArrayList<String>()
        for ((phrase, english) in PHRASES) {
            val needle = " $phrase "
            if (rest.contains(needle)) {
                terms += english
                rest = rest.replace(needle, " ")
            }
        }
        for (token in RagTokenizer.tokenize(rest)) {
            val english = glossaryOf(token)
            when {
                english != null -> terms += english
                token in FUNCTION_WORDS -> Unit
                else -> terms += token
            }
        }
        return terms.filterNot { it in FillerStrippingQueryRewriter.FILLER_WORDS }.distinct()
    }

    /**
     * The question's content terms AS WRITTEN (normalised; Urdu and English function words dropped) —
     * the view that matches an Urdu section, where [englishTerms] matches an English one.
     */
    fun contentTerms(text: String): List<String> =
        RagTokenizer.tokenize(normalise(text))
            .filterNot { it in FUNCTION_WORDS || it in FillerStrippingQueryRewriter.FILLER_WORDS }
            .map { canonical(it) }
            .distinct()

    /**
     * ADR-121: a glossary word heard with a sound-alike spelling ("حصاب") is searched as the glossary
     * spells it ("حساب"), the spelling the Urdu sections use, so lexical retrieval and coverage meet it.
     * Only glossary words are respelled; any other word is kept exactly as written.
     */
    internal fun canonical(token: String): String =
        DOCUMENT_SPELLING[token] ?: if (token in WORDS) token else FOLDED_SPELLING[fold(token)] ?: token

    /** 2026-12-29: glossary words with two correct spellings, of which the Urdu documents use one. */
    private val DOCUMENT_SPELLING = mapOf("سکور" to "اسکور")

    /**
     * Share of the question's terms present in [tokens] (a section's normalised tokens), in whichever
     * view covers it better: as written (Urdu question, Urdu section) or bridged to English (Urdu
     * question, English section). For an English question the two views are the same list.
     */
    fun coverage(question: String, tokens: Set<String>): Double {
        fun share(terms: List<String>) = if (terms.isEmpty()) 0.0 else terms.count { it in tokens }.toDouble() / terms.size
        return maxOf(share(contentTerms(question)), share(englishTerms(question)))
    }

    /** A section's tokens as [coverage] compares them. */
    fun tokensOf(text: String): Set<String> = RagTokenizer.tokenize(normalise(text)).toHashSet()

    /**
     * Which bundle sections a question searches: "UR" for Urdu script only, "EN" for Latin only, and
     * null — both — when Urdu script is mixed with English WORDS ("idle time کا حساب کیسے ہوتا ہے"), so
     * the English words can still match the English sections and the Urdu words the Urdu ones.
     * Codes and numbers (P0301, 22) are not words: "کوڈ P0301 کا مطلب" is an Urdu question.
     */
    fun sectionLanguage(question: String): String? {
        if (!hasUrduScript(question)) return "EN"
        val englishWords = contentTerms(question).any { term -> term.isNotEmpty() && term.all { it in 'a'..'z' } }
        return if (englishWords) null else "UR"
    }

    /** True when [text] contains Urdu (Arabic-block) script. */
    fun hasUrduScript(text: String): Boolean = text.any { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F }

    fun normalise(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch.code in 0x064B..0x065F || ch.code == 0x0670 -> Unit // harakat / superscript alef
                ch == 'ي' || ch == 'ى' -> out.append('ی')
                ch == 'ك' -> out.append('ک')
                ch == 'ه' -> out.append('ہ')
                ch.code in 0x06F0..0x06F9 -> out.append('0' + (ch.code - 0x06F0))
                ch.code in 0x0660..0x0669 -> out.append('0' + (ch.code - 0x0660))
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    private fun glossesOf(text: String): List<String> {
        var rest = " " + normalise(text).lowercase() + " "
        val glosses = ArrayList<String>()
        for ((phrase, english) in PHRASES) {
            val needle = " $phrase "
            if (rest.contains(needle)) {
                glosses += english
                rest = rest.replace(needle, " ")
            }
        }
        RagTokenizer.tokenize(rest).forEach { token -> glossaryOf(token)?.let { glosses += it } }
        return glosses.distinct()
    }

    /** A glossary word's English terms: the exact spelling first, else the [fold]ed one. */
    private fun glossaryOf(token: String): List<String>? = WORDS[token] ?: FOLDED_WORDS[fold(token)]

    /**
     * ADR-121: a recognizer spells an Urdu word the way it hears it, and some Urdu letters are heard
     * the same (CI 41183407302: whisper wrote حصاب for حساب, آیدل for آئیڈل, تمپریچر for ٹمپریچر). For
     * GLOSSARY LOOKUP only, letters that sound alike are folded to one:
     * - the Urdu homophone groups: س ص ث, ز ذ ض ظ, ت ط, ہ ح;
     * - the hamza seat ئ as ی, with a doubled ی collapsed;
     * - the retroflex letters ٹ ڈ ڑ as ت د ر (English loanwords are heard either way).
     * Retrieval terms only: it never changes the text the model sees, a number, or a command value
     * (number words in TextNormalizer stay exact). `GlossaryFoldTest` pins that no two glossary words
     * with different meanings fold to the same key.
     */
    internal fun fold(token: String): String {
        val out = StringBuilder(token.length)
        for (ch in token) {
            val mapped = when (ch) {
                'ص', 'ث' -> 'س'
                'ذ', 'ض', 'ظ' -> 'ز'
                'ط', 'ٹ' -> 'ت'
                'ح' -> 'ہ'
                'ئ' -> 'ی'
                'ڈ' -> 'د'
                'ڑ' -> 'ر'
                else -> ch
            }
            if (mapped == 'ی' && out.isNotEmpty() && out.last() == 'ی') continue
            out.append(mapped)
        }
        return out.toString()
    }

    /** Multi-word entries, matched before single words (already normalised). */
    private val PHRASES: List<Pair<String, List<String>>> = listOf(
        "درجہ حرارت" to listOf("temperature"),
        "اے سی" to listOf("climate", "ac"),
        "او بی ڈی" to listOf("obd"),
        "دیکھ بھال" to listOf("maintenance"),
        "گاڑی چلانا" to listOf("driving"),
        "گاڑی چلاتے" to listOf("driving"),
        "ایندھن کی بچت" to listOf("fuel", "efficiency"),
        "تیز رفتاری" to listOf("acceleration"),
        "اچانک بریک" to listOf("hard", "braking"),
        "انتباہی روشنی" to listOf("warning", "light"),
        "وارننگ لائٹ" to listOf("warning", "light"),
    )

    /** Single words (normalised, lower-case for Roman Urdu) → English retrieval terms. */
    private val WORDS: Map<String, List<String>> = buildMap {
        fun put(english: List<String>, vararg words: String) = words.forEach { put(it, english) }
        // Urdu script
        put(listOf("temperature"), "ٹمپریچر", "حرارت")
        put(listOf("fan"), "پنکھا", "پنکھے", "فین")
        put(listOf("volume"), "والیوم")
        put(listOf("voice"), "آواز")
        put(listOf("climate"), "ہیٹر", "کلائمیٹ")
        put(listOf("fuel"), "ایندھن", "پیٹرول", "فیول")
        put(listOf("battery"), "بیٹری")
        put(listOf("tire"), "ٹائر", "پہیہ", "پہیے")
        put(listOf("engine"), "انجن")
        // ADR-122: "سپیٹ" is "speed" as whisper wrote it (CI run 41186831297); ٹ/ڈ are not folded together.
        put(listOf("speed"), "رفتار", "سپیڈ", "اسپیڈ", "سپیٹ")
        put(listOf("trip"), "سفر", "ٹرپ")
        put(listOf("distance"), "فاصلہ")
        put(listOf("average"), "اوسط")
        put(listOf("idle"), "آئیڈل", "آئڈل")
        put(listOf("time"), "وقت", "ٹائم")
        put(listOf("driving"), "ڈرائیونگ")
        put(listOf("score"), "اسکور", "سکور")
        put(listOf("warning"), "وارننگ", "انتباہ")
        put(listOf("light"), "لائٹ", "بتی", "روشنی")
        put(listOf("red"), "سرخ", "لال")
        put(listOf("amber"), "پیلی", "پیلا", "نارنجی", "امبر")
        put(listOf("code", "codes"), "کوڈ", "کوڈز")
        put(listOf("fault", "diagnostic"), "خرابی")
        put(listOf("maintenance", "service"), "مرمت", "سروس", "مینٹیننس")
        put(listOf("oil"), "آئل", "تیل")
        put(listOf("braking", "brake"), "بریک")
        put(listOf("acceleration"), "ایکسلریشن")
        put(listOf("offline"), "آف", "لائن", "آفلائن")
        put(listOf("internet"), "انٹرنیٹ")
        put(listOf("privacy"), "رازداری", "پرائیویسی")
        put(listOf("data"), "ڈیٹا", "معلومات")
        put(listOf("stored"), "محفوظ")
        put(listOf("microphone"), "مائیک", "مائیکروفون")
        put(listOf("language", "languages"), "زبان", "زبانیں")
        put(listOf("urdu"), "اردو")
        put(listOf("commands"), "کمانڈ", "کمانڈز", "حکم")
        put(listOf("controls"), "کنٹرول")
        put(listOf("windows"), "کھڑکی", "کھڑکیاں")
        put(listOf("doors"), "دروازہ", "دروازے")
        put(listOf("wipers"), "وائپر", "وائپرز")
        put(listOf("locks"), "تالا", "تالے", "لاک")
        put(listOf("signal"), "سگنل")
        put(listOf("gauge", "gauges"), "گیج")
        put(listOf("labels"), "لیبل")
        put(listOf("simulated"), "نقلی", "سمیولیٹڈ")
        put(listOf("missing"), "غائب")
        // ADR-122: the English loanword "calculate" in Urdu script — the dictionary spellings, and
        // "کلکیالٹ" as whisper wrote it for clip mix-q-score (CI runs 41183407302 and 41186831297).
        put(listOf("calculated"), "حساب", "کیلکولیٹ", "کیلکیولیٹ", "کلکولیٹ", "کلکیالٹ")
        put(listOf("counts"), "شمار")
        put(listOf("efficiency"), "کارکردگی")
        put(listOf("help"), "مدد")
        put(listOf("without"), "بغیر")
        put(listOf("adapter"), "اڈاپٹر", "ایڈاپٹر")
        put(listOf("needed"), "چاہیے", "ضرورت")
        put(listOf("lights", "light"), "لائٹس", "بتیاں")
        put(listOf("works"), "کام")
        put(listOf("technician"), "مکینک", "ٹیکنیشن")
        // Roman Urdu (most speakers already use the English noun; these are the common Urdu ones)
        put(listOf("speed"), "raftar", "raftaar")
        put(listOf("trip"), "safar")
        put(listOf("distance"), "faasla", "fasla")
        put(listOf("average"), "ausat", "osat")
        put(listOf("voice"), "awaz", "awaaz")
        put(listOf("fan"), "pankha", "pankhe")
        put(listOf("fault", "diagnostic"), "kharabi", "khrabi")
        put(listOf("light"), "batti", "roshni")
        put(listOf("oil"), "tel")
        put(listOf("fuel"), "petrol")
        put(listOf("calculated"), "hisaab", "hisab")
        put(listOf("temperature"), "garmi", "hararat")
        put(listOf("maintenance"), "marammat", "murammat")
    }

    /** [WORDS] keyed by [fold]: the tolerant lookup. Merged per key, so no entry is lost. */
    internal val FOLDED_WORDS: Map<String, List<String>> =
        WORDS.entries.groupBy({ fold(it.key) }, { it.value }).mapValues { (_, lists) -> lists.flatten().distinct() }

    /** Folded key → the glossary's first spelling with that key (its standard spelling). */
    private val FOLDED_SPELLING: Map<String, String> =
        WORDS.keys.groupBy { fold(it) }.mapValues { (_, spellings) -> spellings.first() }

    /** The glossary's spellings (for the fold-collision test). */
    internal val GLOSSARY_WORDS: Map<String, List<String>> get() = WORDS

    /** Urdu-script function words (normalised): interrogatives, postpositions, auxiliaries, pronouns. */
    val FUNCTION_WORDS: Set<String> = setOf(
        "کیا", "کیسے", "کیسا", "کیسی", "کیوں", "کب", "کہاں", "کون", "کتنا", "کتنی", "کتنے", "ہے", "ہیں", "ہو", "ہوں", "ہوتا",
        "ہوتی", "ہوتے", "تھا", "تھی", "کا", "کی", "کے", "کو", "میں", "سے", "پر", "تک", "اور", "یا", "یہ", "وہ",
        "اس", "ان", "مجھے", "میرا", "میری", "میرے", "ہمیں", "آپ", "بتائیں", "بتاؤ", "بتا", "بتایئے", "کوئی",
        "کچھ", "جب", "تو", "بھی", "نہیں", "نہ", "جاتا", "جاتی", "جاتے", "کرتا", "کرتی", "کرتے", "کریں", "کر",
        "سکتا", "سکتی", "سکتے", "والا", "والی", "والے", "ذرا", "براہ", "کرم", "مطلب", "کہ", "کسے", "کہتے", "سی",
        "ہوگا", "ہوگی", "کروں", "آئے", "اپنے", "اپنی",
        // Time adverbs: "کل" is tomorrow / yesterday AND "total" — it matched "کوریج کل وزن" for a weather
        // question (measured), so a question's time word never counts as content.
        "کل", "آج", "پرسوں", "صبح", "شام", "رات",
    )
}
