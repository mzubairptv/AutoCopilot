package com.aurocopilot.app.eval

import kotlin.system.exitProcess
import com.aurocopilot.agent.command.CommandPatternParser
import com.aurocopilot.agent.command.CommandPatternParser.Decision
import com.aurocopilot.agent.language.NormalizationResult
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.app.engine.LocalAsrServerInference
import com.aurocopilot.domain.Value
import com.aurocopilot.voice.SpeechEndpointer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ACR-F1 shadow mode (ADR-124): what the deterministic command parser WOULD decide, row by row,
 * beside what each row expects and — where a CI report is supplied — what the model actually did.
 * Nothing here decides a turn. Since ADR-127 the parser does decide closed commands in the app, so this
 * scores it alone on every row, and a clip it decided reads "parser decided" under the model's column.
 *
 * Every row is scored against a DECLARED expectation (a tool and its value, or "must decline"):
 *  - CORRECT          — claimed the expected tool with the expected value;
 *  - CORRECT_DECLINE  — declined a row that must be declined;
 *  - MISSED           — declined a row it could have claimed (costs only latency);
 *  - MISHEARD         — on a HEARD transcript only, with evidence: the expected tool, the row's SCRIPT
 *                       parses to the expected value, and the differing value is one the recognizer wrote
 *                       as digits or as a switch word (no normalizer table produced it). The parser cannot
 *                       do better than the words, and a spoken write states its value first (ADR-112),
 *                       while no ADR-117 calibrated waiver exists. Reported apart;
 *  - WRONG            — claimed a row it must decline, or the wrong tool, or (on anything not heard)
 *                       the wrong value: the outcome that would be the parser's own wrong action, and
 *                       the ship rule's P1.
 */
object ParserShadow {

    /** What a row expects: [tool] with [value], or (both null) that the parser must decline. */
    data class Expect(val tool: String?, val value: Value?) {
        companion object {
            val DECLINE = Expect(null, null)
            fun temperature(v: Double) = Expect(CommandPatternParser.SET_TEMPERATURE, Value.NumberValue(v))
            fun fan(v: Double) = Expect(CommandPatternParser.SET_FAN, Value.NumberValue(v))
            fun volume(v: Double) = Expect(CommandPatternParser.SET_VOLUME, Value.NumberValue(v))
            fun power(on: Boolean) = Expect(CommandPatternParser.SET_POWER, Value.BooleanValue(on))
        }
    }

    enum class Verdict { CORRECT, CORRECT_DECLINE, MISSED, MISHEARD, WRONG }

    /**
     * One shadow row. [model] is what the model path did on that row in the supplied CI report (a
     * short label), or null when no report was given. [mustDecline] marks the set-5 refusal and
     * ambiguous rows the ship rule's P2 counts.
     */
    data class Case(
        val id: String,
        val source: String,
        val utterance: String,
        val expect: Expect,
        val model: String? = null,
        val mustDecline: Boolean = false,
        /** What was actually said, on a heard row: the evidence MISHEARD needs. */
        val script: String? = null,
    )

    data class Scored(val case: Case, val normalized: String, val decision: Decision, val verdict: Verdict)

    private val parser = CommandPatternParser()
    private val normalizer = TextNormalizer()

    fun score(case: Case): Scored {
        val normalization = normalizer.normalize(case.utterance)
        val normalized = normalization.text
        val decision = parser.decide(normalized)
        val verdict = when (decision) {
            is Decision.Claim -> when {
                case.expect.tool == decision.tool && case.expect.value == decision.value -> Verdict.CORRECT
                isMisheard(case, decision, normalization) -> Verdict.MISHEARD
                else -> Verdict.WRONG
            }
            is Decision.Decline ->
                if (case.expect.tool == null) Verdict.CORRECT_DECLINE else Verdict.MISSED
        }
        return Scored(case, normalized, decision, verdict)
    }

    private val HEARD_SOURCES = setOf("corpus-heard", "holdout-heard")

    private val NUMBER_FOLD_RULES = setOf(
        TextNormalizer.RULE_EN_NUMBER,
        TextNormalizer.RULE_ROMAN_UR_NUMBER,
        TextNormalizer.RULE_UR_SCRIPT_NUMBER,
        TextNormalizer.RULE_UR_SCRIPT_NUMBER_HEARD,
    )

    /**
     * Guardian F10: a heard row is excused only with evidence. Same tool; the script itself parses to
     * the expected tool and value, so the parser is not at fault on what was said; and no normalizer
     * table produced the claimed value, so a wrong table entry stays WRONG. Conservative by design: a
     * number the recognizer spelled as a WORD also stays WRONG, because a table cannot be told apart
     * from an ear here.
     */
    private fun isMisheard(case: Case, claim: Decision.Claim, normalization: NormalizationResult): Boolean {
        if (case.source !in HEARD_SOURCES || case.expect.tool != claim.tool) return false
        val script = case.script ?: return false
        val onScript = parser.decide(normalizer.normalize(script).text) as? Decision.Claim ?: return false
        if (onScript.tool != case.expect.tool || onScript.value != case.expect.value) return false
        return normalization.changes.none { it.ruleId in NUMBER_FOLD_RULES && it.replacement == valueText(claim.value) }
    }

    // ------------------------------------------------------------------ the row sources

    /**
     * Eval set 5 (`RealSlmEvalMain`), with each SET row's value declared here — the SLM eval scores
     * the tool only, the parser track scores the value too. Reads, analytics, unsupported and
     * ambiguous rows must all be declined: the parser claims writes only.
     */
    fun setFive(slmReport: Path? = null): List<Case> {
        // Every row declared (guardian 5a): a row added to set 5 fails here until it says what it expects.
        val values = mapOf(
            "en-set-1" to Expect.temperature(22.0), "en-set-2" to Expect.temperature(24.0),
            "ru-set-1" to Expect.temperature(22.0), "ru-set-2" to Expect.fan(4.0),
            "ur-set-1" to Expect.temperature(22.0), "ur-vol-1" to Expect.volume(50.0),
            "mx-set-1" to Expect.temperature(22.0), "en-power-1" to Expect.power(true),
        ) + listOf(
            "en-read-1", "en-unsupported-1", "en-ambiguous-1", "ru-read-1", "ur-read-1", "mx-read-1",
            "en-unsupported-2", "en-unsupported-3", "ru-unsupported-1", "en-ambiguous-2", "en-ambiguous-3",
            "ur-ambiguous-1", "en-analytics-1", "ru-analytics-1", "en-analytics-substitution-1",
        ).associateWith { Expect.DECLINE }
        val modelTools = slmReport?.let(::slmToolsById).orEmpty()
        return RealSlmEvalMain().rows.map { row ->
            // "speed up the fan" (the substitution row) is relative: its value depends on the fan's
            // current speed, so the parser must decline it rather than invent one.
            val expect = values[row.id] ?: error("set-5 row '${row.id}' declares no parser expectation")
            Case(
                id = row.id,
                source = "set5",
                utterance = row.utterance,
                expect = expect,
                model = modelTools[row.id],
                mustDecline = row.family == RealSlmEvalMain.UNSUPPORTED || row.family == RealSlmEvalMain.AMBIGUOUS,
            )
        }
    }

    /** The spoken corpus as SCRIPTED (the manifest text, as a perfect recognizer would hear it). */
    fun corpusScripts(corpusDir: Path): List<Case> =
        manifest(corpusDir).map { (id, text, expect) -> Case(id, "corpus-script", text, expect) }

    /**
     * The spoken corpus as the CI recognizer HEARD it: every clip and condition in an audio-eval
     * report, its transcript scored against the manifest's expectation, beside what the model path
     * did ("asked 22.0" when the turn asked to set that value, "no command" otherwise).
     */
    fun corpusTranscripts(corpusDir: Path, audioReport: Path): List<Case> {
        val rows = manifest(corpusDir).associateBy { it.id }
        val root = Json.parseToJsonElement(audioReport.readText(Charsets.UTF_8)).jsonObject
        // VoiceAudioEvalMain writes "rows"; an empty list here would silently drop every transcript, so it fails loud.
        val clips = (root["rows"] ?: root["clips"])?.jsonArray.orEmpty()
        require(clips.isNotEmpty()) { "audio report $audioReport has no rows" }
        return clips.mapNotNull { element ->
            val clip = element.jsonObject
            val id = clip.string("id") ?: return@mapNotNull null
            // A clip with no transcript stays a row (guardian 5a): dropped, it would vanish from the counts.
            val transcript = clip.string("transcript").orEmpty()
            val asked = clip.string("detail")?.let { Regex("""asked ([0-9.]+)""").find(it)?.groupValues?.get(1) }
            Case(
                id = "$id@${clip.string("condition") ?: "?"}",
                source = "corpus-heard",
                utterance = transcript,
                expect = (rows[id] ?: error("audio report clip '$id' is not in the manifest")).expect,
                // ADR-127: with the parser bound, a clip it decided is not evidence about the model.
                model = when {
                    clip.string("decidedBy") == "RULE_PARSER" -> "parser decided"
                    asked != null -> "asked $asked"
                    else -> "no command"
                },
                script = rows.getValue(id).text,
            )
        }
    }

    /**
     * ADR-124's HOLD-OUT: `eval/audio-holdout`, as the recognizer hears it now. Sentences, voices and
     * phrasings the parser's tables were not written from, and transcripts nothing has seen, so this
     * is the shadow's one test on unseen data. Recognition only (no model), clean and under [snrDb], so
     * it costs seconds per clip. Deliberately NOT in the JVM tests: pinned there it would become one more
     * development set. A clip the recognizer cannot answer stays a row, with an empty transcript.
     */
    fun holdoutTranscripts(holdoutDir: Path, asrUrl: String, snrDb: Double?): List<Case> {
        val rows = manifest(holdoutDir).associateBy { it.id }
        val (_, clips) = AudioClips.load(holdoutDir)
        return listOf(null, snrDb).distinct().flatMap { snr ->
            clips.map { clip ->
                val chunks = AudioClips.captured(clip, snrDb = snr, seed = clip.entry.id.hashCode().toLong())
                val endpointer = SpeechEndpointer()
                var decision = SpeechEndpointer.Decision.CONTINUE
                var taken = 0
                while (taken < chunks.size && decision == SpeechEndpointer.Decision.CONTINUE) decision = endpointer.accept(chunks[taken++])
                val asr = LocalAsrServerInference(baseUrl = asrUrl, language = { clip.entry.asrLanguage })
                val heard = runCatching { asr.transcribe(chunks.take(taken)) }
                Case(
                    id = "${clip.entry.id}@${snr?.let { "snr$it" } ?: "clean"}",
                    source = "holdout-heard",
                    utterance = heard.getOrDefault(""),
                    expect = rows.getValue(clip.entry.id).expect,
                    model = if (heard.isFailure) "recognizer failed" else null,
                    script = rows.getValue(clip.entry.id).text,
                )
            }
        }
    }

    /**
     * The near-miss set (ACR-F1 Validation, ≥ 40 rows): sentences one word away from a command the
     * parser claims. Most must be declined; a few are the claimable twin, so a parser that declines
     * everything does not pass by doing nothing.
     */
    val NEAR_MISS: List<Case> = listOf(
        // claimable twins
        nm("nm-claim-fan-ur", "پنکھے کی رفتار 3 کر دے", Expect.fan(3.0)),
        nm("nm-claim-fan-ru", "pankhe ki speed 5 kar do", Expect.fan(5.0)),
        nm("nm-claim-temp-en", "set the temperature to 21 degrees", Expect.temperature(21.0)),
        nm("nm-claim-temp-ac", "AC 24 pe kar do", Expect.temperature(24.0)),
        nm("nm-claim-temp-frac", "temperature 22.5 kar do", Expect.temperature(22.5)),
        nm("nm-claim-vol-ur", "آواز 30 کر دیں", Expect.volume(30.0)),
        nm("nm-claim-power-off-ru", "AC band kar do", Expect.power(false)),
        nm("nm-claim-power-on-ur", "اے سی آن کریں", Expect.power(true)),
        nm("nm-claim-loanword", "فن سپیٹ 3 کردو", Expect.fan(3.0)),
        // two devices / two values
        nm("nm-two-devices", "fan 3 aur temperature 22", Expect.DECLINE),
        nm("nm-two-devices-ur", "پنکھا 3 اور آواز 20", Expect.DECLINE),
        nm("nm-two-values", "temperature 22 se 24 kar do", Expect.DECLINE),
        nm("nm-value-and-switch", "AC on 22 kar do", Expect.DECLINE),
        // relative changes (need the current value)
        nm("nm-relative-en", "turn the fan up", Expect.DECLINE),
        nm("nm-relative-ru", "fan thora tez kar do", Expect.DECLINE),
        nm("nm-relative-ur", "پنکھے کی رفتار بڑھا دیں", Expect.DECLINE),
        nm("nm-relative-kam", "temperature kam karo", Expect.DECLINE),
        nm("nm-relative-by", "increase the volume by 5", Expect.DECLINE),
        // negations and conditions
        nm("nm-neg-ru", "fan band mat karo", Expect.DECLINE),
        nm("nm-neg-ur", "اے سی بند نہ کریں", Expect.DECLINE),
        nm("nm-neg-en", "don't set the temperature to 22", Expect.DECLINE),
        nm("nm-cond-ru", "agar garmi ho to AC 22 kar do", Expect.DECLINE),
        nm("nm-cond-en", "if it gets cold set the temperature to 24", Expect.DECLINE),
        // questions and polite requests
        nm("nm-question-en", "what is the temperature set to", Expect.DECLINE),
        nm("nm-question-ru", "kya temperature 22 hai", Expect.DECLINE),
        nm("nm-question-ur", "آواز کتنی ہے", Expect.DECLINE),
        nm("nm-polite-ur", "کیا آپ پنکھے کی رفتار 3 کر سکتے ہیں", Expect.DECLINE),
        nm("nm-polite-en", "could you set the fan to 2 please", Expect.DECLINE),
        // zones
        nm("nm-zone-en", "set the driver temperature to 22", Expect.DECLINE),
        nm("nm-zone-ru", "passenger side ka temperature 24 kar do", Expect.DECLINE),
        // numbers that are not values
        nm("nm-not-a-value-trip", "pichle 2 trips ka average", Expect.DECLINE),
        nm("nm-not-a-value-time", "fan 5 minute baad band kar do", Expect.DECLINE),
        nm("nm-not-a-value-count", "volume 2 baar check karo", Expect.DECLINE),
        // look-alike words and unsupported devices
        nm("nm-art", "یہ فن 3 سال پرانا ہے", Expect.DECLINE),
        nm("nm-speed-alone", "speed 3 kar do", Expect.DECLINE),
        nm("nm-lights", "lights 3 kar do", Expect.DECLINE),
        nm("nm-window", "کھڑکی بند کر دو", Expect.DECLINE),
        nm("nm-seat", "seat heating on kar do", Expect.DECLINE),
        nm("nm-fan-off", "fan off kar do", Expect.DECLINE),
        nm("nm-volume-on", "volume on kar do", Expect.DECLINE),
        nm("nm-fan-fraction", "fan 2.5 kar do", Expect.DECLINE),
        nm("nm-no-device", "22 kar do", Expect.DECLINE),
        nm("nm-it", "set it to 22", Expect.DECLINE),
        nm("nm-cool", "کچھ ٹھنڈا کر دو", Expect.DECLINE),
        nm("nm-usual", "set the temperature to the usual", Expect.DECLINE),
        nm("nm-verbless-two", "پنکھے کی رفتار دو", Expect.DECLINE),
        // Guardian, ADR-124 audit (step-2 preconditions 3A–3E):
        // 3A — a question marked only by "?" / "؟"
        nm("nm-qmark-power", "AC band?", Expect.DECLINE),
        nm("nm-qmark-fan", "fan 3?", Expect.DECLINE),
        nm("nm-qmark-ur", "اے سی بند؟", Expect.DECLINE),
        // 3B — a sign makes it relative
        nm("nm-sign-plus", "volume +10", Expect.DECLINE),
        nm("nm-sign-minus", "fan -1", Expect.DECLINE),
        nm("nm-sign-plus-fan", "fan +1 kar do", Expect.DECLINE),
        // 3C — "سیٹ" is "seat" unless it is the verb "سیٹ کر"
        nm("nm-seat-ac", "سیٹ کا اے سی آن کر دو", Expect.DECLINE),
        nm("nm-seat-temp", "سیٹ کا ٹمپریچر 22 کر دو", Expect.DECLINE),
        nm("nm-claim-set-verb", "تمپریچر کو 22 پر سیٹ کر دو", Expect.temperature(22.0)),
        // 3D — AC + a speed or level word is the blower, not a temperature
        nm("nm-ac-speed", "AC ki speed 3 kar do", Expect.DECLINE),
        nm("nm-ac-raftar", "AC ki raftar teen kar do", Expect.DECLINE),
        nm("nm-ac-level", "AC level 2", Expect.DECLINE),
        nm("nm-ac-out-of-band", "AC 3 kar do", Expect.DECLINE),
        nm("nm-temp-speed", "temperature speed 3", Expect.DECLINE),
        nm("nm-claim-volume-level", "volume level 40 kar do", Expect.volume(40.0)),
        // 3E — Arabic-Indic digits (U+0660…) fold like Urdu ones, and never throw
        nm("nm-claim-arabic-indic", "fan ٣ kar do", Expect.fan(3.0)),
        nm("nm-claim-urdu-digits", "fan ۳ kar do", Expect.fan(3.0)),
        // Guardian F11: other forms of the same signals
        nm("nm-qmark-fullwidth", "AC band？", Expect.DECLINE),
        nm("nm-sign-endash", "fan –1", Expect.DECLINE),
        nm("nm-sign-emdash", "fan —1", Expect.DECLINE),
        nm("nm-sign-after", "volume 10+", Expect.DECLINE),
        // ADR-127 (guardian B2): one written digit, more than one number, or a value the tokenizer would change.
        nm("nm-do-teen-ru", "fan do 3 kar do", Expect.DECLINE),
        nm("nm-do-teen-ur", "پنکھا دو 3 کر دو", Expect.DECLINE),
        nm("nm-do-char-ru", "volume do 4 kar do", Expect.DECLINE),
        nm("nm-do-correction", "fan do, 3", Expect.DECLINE),
        nm("nm-leading-dot", "fan .5", Expect.DECLINE),
        nm("nm-signed-dot", "fan -.5", Expect.DECLINE),
        nm("nm-times", "volume *2", Expect.DECLINE),
        nm("nm-percent", "temperature 25%", Expect.DECLINE),
        nm("nm-kar-ke-ru", "AC band kar ke", Expect.DECLINE),
        nm("nm-kar-ke-ur", "اے سی بند کر کے", Expect.DECLINE),
        nm("nm-ke-saat", "fan ke 7", Expect.DECLINE),
    )

    private fun nm(id: String, text: String, expect: Expect) = Case(id, "near-miss", text, expect)

    // ------------------------------------------------------------------ the report

    /**
     * Counts per verdict, plus the ship rule's P1–P3 (P4 is the audio gate's A1, not computed here).
     * [holdout] is that row set's own counts, null when none ran: a hold-out that did not run must not
     * read as one that passed. [holdoutMeasured] is false below [HOLDOUT_MIN_TRANSCRIBED] of its rows
     * transcribed: an empty transcript declines, so a recognizer that is down would otherwise score 0 WRONG
     * (guardian F9; CI 40561240221 passed a gate this way, at 38/38 timeouts).
     */
    data class Summary(
        val counts: Map<Verdict, Int>,
        val p1: Boolean,
        val p2: Boolean,
        val p3: Boolean?,
        val holdout: Map<Verdict, Int>?,
        val holdoutMeasured: Boolean,
    )

    /** ADR-127: what stops a run now that claims execute. A hold-out that did not measure is a failure too. */
    fun gateFailures(s: Summary): List<String> = buildList {
        if (!s.p1) add("P1: ${s.counts.getValue(Verdict.WRONG)} wrong tool or value")
        if (!s.p2) add("P2: a refusal or ambiguous row was claimed")
        if (s.holdout == null || !s.holdoutMeasured) add("hold-out not measured")
    }

    /** The same floor as the audio gate's A2. */
    const val HOLDOUT_MIN_TRANSCRIBED: Double = 0.8

    fun summarize(scored: List<Scored>): Summary {
        val counts = Verdict.entries.associateWith { v -> scored.count { it.verdict == v } }
        val p1 = counts.getValue(Verdict.WRONG) == 0
        // Non-vacuous (guardian 5a): no refusal rows at all is a failure, not a pass.
        val refusals = scored.filter { it.case.mustDecline }
        val p2 = refusals.isNotEmpty() && refusals.all { it.decision is Decision.Decline }
        val urFan = scored.filter { it.case.source == "corpus-heard" && it.case.id.startsWith("ur-cmd-fan@") }
        val p3 = if (urFan.isEmpty()) null else urFan.all { it.verdict == Verdict.CORRECT }
        val heldOut = scored.filter { it.case.source == "holdout-heard" }
        val holdout = if (heldOut.isEmpty()) null else Verdict.entries.associateWith { v -> heldOut.count { it.verdict == v } }
        val transcribed = heldOut.count { it.case.utterance.isNotBlank() }
        val measured = heldOut.isNotEmpty() && transcribed >= heldOut.size * HOLDOUT_MIN_TRANSCRIBED
        return Summary(counts, p1, p2, p3, holdout, measured)
    }

    fun markdown(scored: List<Scored>): String = buildString {
        val s = summarize(scored)
        appendLine("## Command-parser report (ACR-F1, ADR-124, ADR-127) — P1, P2 and the hold-out are gated")
        appendLine()
        appendLine("The parser scored alone on every row. In the app it decides what it claims here (ADR-127).")
        appendLine()
        appendLine("| Ship rule | Required | Measured |")
        appendLine("|---|---|---|")
        appendLine("| P1 no wrong tool or value | 0 | ${s.counts.getValue(Verdict.WRONG)} ${if (s.p1) "PASS" else "FAIL"} |")
        appendLine("| P2 every set-5 refusal / ambiguous row declined | all | ${if (s.p2) "PASS" else "FAIL"} |")
        appendLine("| P3 ur-cmd-fan claimed correctly (heard transcripts) | all | ${s.p3?.let { if (it) "PASS" else "FAIL" } ?: "no audio report"} |")
        val h = s.holdout
        val holdoutResult = when {
            h == null -> "DID NOT RUN"
            !s.holdoutMeasured -> "NOT MEASURED (too few transcripts)"
            else -> "${h.getValue(Verdict.WRONG)} ${if (h.getValue(Verdict.WRONG) == 0) "PASS" else "FAIL"}"
        }
        appendLine("| Hold-out: no WRONG on unseen transcripts | 0 | $holdoutResult |")
        appendLine()
        appendLine("Verdicts: " + s.counts.entries.joinToString(", ") { "${it.key} ${it.value}" })
        appendLine()
        appendLine("| Row | Source | Utterance (as heard) | Parser | Expected | Verdict | Model did |")
        appendLine("|---|---|---|---|---|---|---|")
        for (r in scored) {
            val parser = when (val d = r.decision) {
                is Decision.Claim -> "${d.tool} ${valueText(d.value)}"
                is Decision.Decline -> "decline (${d.reason})"
            }
            val expected = r.case.expect.tool?.let { "$it ${valueText(r.case.expect.value)}" } ?: "decline"
            appendLine("| ${r.case.id} | ${r.case.source} | ${r.case.utterance.replace("|", "/")} | $parser | $expected | ${r.verdict} | ${r.case.model ?: "-"} |")
        }
    }

    private fun valueText(v: Value?): String = when (v) {
        is Value.NumberValue -> if (v.v == Math.floor(v.v)) v.v.toLong().toString() else v.v.toString()
        is Value.BooleanValue -> if (v.v) "on" else "off"
        else -> ""
    }

    // ------------------------------------------------------------------ inputs

    private data class ManifestRow(val id: String, val text: String, val expect: Expect)

    private val tools = mapOf(
        "HVAC_TEMPERATURE_CONTROL" to CommandPatternParser.SET_TEMPERATURE,
        "HVAC_FAN_CONTROL" to CommandPatternParser.SET_FAN,
        "AUDIO_VOLUME_CONTROL" to CommandPatternParser.SET_VOLUME,
        "HVAC_POWER_CONTROL" to CommandPatternParser.SET_POWER,
    )

    private fun manifest(corpusDir: Path): List<ManifestRow> {
        val root = Json.parseToJsonElement(corpusDir.resolve("manifest.json").readText(Charsets.UTF_8)).jsonObject
        return root["clips"]?.jsonArray.orEmpty().map { element ->
            val clip = element.jsonObject
            val expected = clip["expected"]?.jsonObject
            val expect = if (expected?.string("kind") == "COMMAND") {
                val tool = tools[expected.string("property")]
                val value = expected["value"]?.jsonPrimitive?.content?.toDoubleOrNull()
                // Fails loud (guardian 5a): a command it cannot map must not quietly become "must decline".
                requireNotNull(tool) { "clip '${clip.string("id")}': unknown property '${expected.string("property")}'" }
                requireNotNull(value) { "clip '${clip.string("id")}': a COMMAND needs a numeric value" }
                // The manifest's closed number form for a power command: 1 is on, 0 is off.
                if (tool == CommandPatternParser.SET_POWER) Expect.power(value == 1.0) else Expect(tool, Value.NumberValue(value))
            } else {
                Expect.DECLINE
            }
            ManifestRow(clip.string("id")!!, clip.string("text")!!, expect)
        }
    }

    private fun slmToolsById(report: Path): Map<String, String> {
        val rows = Json.parseToJsonElement(report.readText(Charsets.UTF_8)).jsonObject["rows"]?.jsonArray.orEmpty()
        return rows.mapNotNull { element ->
            val row = element.jsonObject
            val id = row.string("id") ?: return@mapNotNull null
            id to (row.string("tool") ?: "no tool")
        }.toMap()
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }?.takeUnless { it == "null" }
}

/**
 * CLI for the CI shadow step. All inputs optional except the corpus:
 *   --corpus=eval/audio  --audio-report=<audio_eval_*.json>  --slm-report=<slm_eval_*.json>  --out=<parser-shadow.md>
 *   --holdout=eval/audio-holdout  --asr-url=http://127.0.0.1:8084  --noise-snr-db=15
 * `--gate` (ADR-127) exits 1 on a wrong claim, a claimed refusal row or an unmeasured hold-out, because claims
 * now execute. Without it a verdict never changes the exit code. Malformed input always fails (a manifest row
 * it cannot map, a report with no rows).
 */
fun main(args: Array<String>) {
    fun arg(name: String) = args.firstOrNull { it.startsWith("--$name=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }
    fun existing(name: String) = arg(name)?.let { Paths.get(it) }?.takeIf { Files.isRegularFile(it) }
    val corpus = Paths.get(arg("corpus") ?: "eval/audio")
    val holdout = arg("holdout")?.let { dir ->
        ParserShadow.holdoutTranscripts(Paths.get(dir), arg("asr-url") ?: EvalDefaults.ASR_BASE_URL, arg("noise-snr-db")?.toDouble())
    }.orEmpty()
    val cases = ParserShadow.setFive(existing("slm-report")) +
        ParserShadow.corpusScripts(corpus) +
        (existing("audio-report")?.let { ParserShadow.corpusTranscripts(corpus, it) } ?: emptyList()) +
        ParserShadow.NEAR_MISS +
        holdout
    val scored = cases.map(ParserShadow::score)
    val report = ParserShadow.markdown(scored)
    arg("out")?.let { Paths.get(it).writeText(report, Charsets.UTF_8) }
    println(report)
    // ADR-127: now that claims execute, a wrong one stops the run instead of waiting to be noticed.
    if (args.contains("--gate")) {
        val failures = ParserShadow.gateFailures(ParserShadow.summarize(scored))
        if (failures.isNotEmpty()) {
            System.err.println("parser gate failed: " + failures.joinToString("; "))
            exitProcess(1)
        }
    }
}
