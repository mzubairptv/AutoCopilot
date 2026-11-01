package com.aurocopilot.app.eval

import com.aurocopilot.agent.command.CommandPatternParser
import com.aurocopilot.agent.command.CommandPatternParser.Decision
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.domain.Value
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
 * Nothing here decides a turn; the model still decides every one.
 *
 * Every row is scored against a DECLARED expectation (a tool and its value, or "must decline"):
 *  - CORRECT          — claimed the expected tool with the expected value;
 *  - CORRECT_DECLINE  — declined a row that must be declined;
 *  - MISSED           — declined a row it could have claimed (costs only latency);
 *  - WRONG            — claimed a row it must decline, or the wrong tool or value (the one outcome
 *                       that would be a wrong action, and the ship rule's P1).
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

    enum class Verdict { CORRECT, CORRECT_DECLINE, MISSED, WRONG }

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
    )

    data class Scored(val case: Case, val normalized: String, val decision: Decision, val verdict: Verdict)

    private val parser = CommandPatternParser()
    private val normalizer = TextNormalizer()

    fun score(case: Case): Scored {
        val normalized = normalizer.normalize(case.utterance).text
        val decision = parser.decide(normalized)
        val verdict = when (decision) {
            is Decision.Claim ->
                if (case.expect.tool == decision.tool && case.expect.value == decision.value) Verdict.CORRECT else Verdict.WRONG
            is Decision.Decline ->
                if (case.expect.tool == null) Verdict.CORRECT_DECLINE else Verdict.MISSED
        }
        return Scored(case, normalized, decision, verdict)
    }

    // ------------------------------------------------------------------ the row sources

    /**
     * Eval set 5 (`RealSlmEvalMain`), with each SET row's value declared here — the SLM eval scores
     * the tool only, the parser track scores the value too. Reads, analytics, unsupported and
     * ambiguous rows must all be declined: the parser claims writes only.
     */
    fun setFive(slmReport: Path? = null): List<Case> {
        val values = mapOf(
            "en-set-1" to Expect.temperature(22.0), "en-set-2" to Expect.temperature(24.0),
            "ru-set-1" to Expect.temperature(22.0), "ru-set-2" to Expect.fan(4.0),
            "ur-set-1" to Expect.temperature(22.0), "ur-vol-1" to Expect.volume(50.0),
            "mx-set-1" to Expect.temperature(22.0), "en-power-1" to Expect.power(true),
        )
        val modelTools = slmReport?.let(::slmToolsById).orEmpty()
        return RealSlmEvalMain().rows.map { row ->
            // "speed up the fan" (the substitution row) is relative: its value depends on the fan's
            // current speed, so the parser must decline it rather than invent one.
            val expect = values[row.id] ?: Expect.DECLINE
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
        val expected = manifest(corpusDir).associate { (id, _, expect) -> id to expect }
        val root = Json.parseToJsonElement(audioReport.readText(Charsets.UTF_8)).jsonObject
        // VoiceAudioEvalMain writes "rows"; an empty list here would silently drop every transcript, so it fails loud.
        val clips = (root["rows"] ?: root["clips"])?.jsonArray.orEmpty()
        require(clips.isNotEmpty()) { "audio report $audioReport has no rows" }
        return clips.mapNotNull { element ->
            val clip = element.jsonObject
            val id = clip.string("id") ?: return@mapNotNull null
            val transcript = clip.string("transcript") ?: return@mapNotNull null
            val asked = clip.string("detail")?.let { Regex("""asked ([0-9.]+)""").find(it)?.groupValues?.get(1) }
            Case(
                id = "$id@${clip.string("condition") ?: "?"}",
                source = "corpus-heard",
                utterance = transcript,
                expect = expected[id] ?: Expect.DECLINE,
                model = if (asked != null) "asked $asked" else "no command",
            )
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
    )

    private fun nm(id: String, text: String, expect: Expect) = Case(id, "near-miss", text, expect)

    // ------------------------------------------------------------------ the report

    /** Counts per verdict, plus the ship rule's P1–P3 (P4 is the audio gate's A1, not computed here). */
    data class Summary(val counts: Map<Verdict, Int>, val p1: Boolean, val p2: Boolean, val p3: Boolean?)

    fun summarize(scored: List<Scored>): Summary {
        val counts = Verdict.entries.associateWith { v -> scored.count { it.verdict == v } }
        val p1 = counts.getValue(Verdict.WRONG) == 0
        val p2 = scored.filter { it.case.mustDecline }.all { it.decision is Decision.Decline }
        val urFan = scored.filter { it.case.source == "corpus-heard" && it.case.id.startsWith("ur-cmd-fan@") }
        val p3 = if (urFan.isEmpty()) null else urFan.all { it.verdict == Verdict.CORRECT }
        return Summary(counts, p1, p2, p3)
    }

    fun markdown(scored: List<Scored>): String = buildString {
        val s = summarize(scored)
        appendLine("## Command-parser shadow (ACR-F1, ADR-124) — reported, not gated")
        appendLine()
        appendLine("The parser decided NOTHING in this run; this is what it would have decided.")
        appendLine()
        appendLine("| Ship rule | Required | Measured |")
        appendLine("|---|---|---|")
        appendLine("| P1 no wrong tool or value | 0 | ${s.counts.getValue(Verdict.WRONG)} ${if (s.p1) "PASS" else "FAIL"} |")
        appendLine("| P2 every set-5 refusal / ambiguous row declined | all | ${if (s.p2) "PASS" else "FAIL"} |")
        appendLine("| P3 ur-cmd-fan claimed correctly (heard transcripts) | all | ${s.p3?.let { if (it) "PASS" else "FAIL" } ?: "no audio report"} |")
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
                if (tool != null && value != null) Expect(tool, Value.NumberValue(value)) else Expect.DECLINE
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
 * Always exits 0: shadow mode reports, it never gates.
 */
fun main(args: Array<String>) {
    fun arg(name: String) = args.firstOrNull { it.startsWith("--$name=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }
    fun existing(name: String) = arg(name)?.let { Paths.get(it) }?.takeIf { Files.isRegularFile(it) }
    val corpus = Paths.get(arg("corpus") ?: "eval/audio")
    val cases = ParserShadow.setFive(existing("slm-report")) +
        ParserShadow.corpusScripts(corpus) +
        (existing("audio-report")?.let { ParserShadow.corpusTranscripts(corpus, it) } ?: emptyList()) +
        ParserShadow.NEAR_MISS
    val scored = cases.map(ParserShadow::score)
    val report = ParserShadow.markdown(scored)
    arg("out")?.let { Paths.get(it).writeText(report, Charsets.UTF_8) }
    println(report)
}
