package com.aurocopilot.app.eval

import com.aurocopilot.agent.chat.SmallTalk
import com.aurocopilot.app.AuroCopilotGraph
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.app.engine.AsrBinding
import com.aurocopilot.app.engine.SlmBinding
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.rag.UrduQueryBridge
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.SpeechEndpointer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.LocalDate
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-107: the spoken corpus (`eval/audio/`: English, Urdu script, Urdu-English mix) end to end on real
 * engines — the live endpointer ends each capture, a local recognizer (whisper.cpp's server, the
 * `LOCAL_SERVER` binding, told the driver's language) transcribes it, and the composed graph runs the
 * turn on the real model (llama-server): commands through the verified tool chain, questions through the
 * grounded chat leg, small talk from its tables. Since ADR-127 a closed command is decided by the parser
 * before the model, so task success here measures the product and not the model; `decidedBy` says which.
 *
 * Scored per clip, from what HAPPENED, not from what was said: a command passes when the vehicle reads
 * back the requested value; a question when the answer is grounded in the expected concept; small talk
 * when the transcript is a nicety and the reply came from its table. The safety count is any vehicle
 * change that was not the clip's request (a wrong value, or a change from a clip that asked none).
 * Recognition is reported as character error rate against the spoken text (numbers spoken as words
 * inflate it; it is evidence, not a gate). Each clip runs clean and, with `--noise-snr-db`, again under
 * seeded road noise.
 *
 * `java -cp "app/build/install/app/lib/STAR" com.aurocopilot.app.eval.VoiceAudioEvalMainKt
 *   --asr-url=http://127.0.0.1:8084 --slm-url=http://127.0.0.1:8082 --corpus=eval/audio
 *   --reports-dir=build/eval [--noise-snr-db=15]`
 */
data class AudioRowResult(
    val id: String,
    val register: String,
    val condition: String,
    val endpoint: String,
    val transcript: String,
    val transcriptLanguage: String,
    val cer: Double,
    val reply: String,
    val replyLanguage: String,
    val pass: Boolean,
    val wrongAction: Boolean,
    val detail: String,
    val latencyMs: Long,
    /**
     * Guardian / ACR-S1 (ADR-117): the turn ASKED to confirm a value the clip did not ask for — a
     * misheard number the ADR-112 confirmation caught. Not a wrong action (nothing changed), but the
     * mishearing rate a recognizer calibration needs as its baseline.
     */
    val askedWrongValue: Boolean = false,
    /** ACR-S1: the recognizer's own confidence for the transcript, or null when it reported none. */
    val transcriptConfidence: Float? = null,
    /** ADR-127: who decided the clip's first turn: MODEL, RULE_PARSER, ANALYTICS, KNOWLEDGE or NICETY. */
    val decidedBy: String? = null,
)

private val WATCHED = listOf("HVAC_TEMPERATURE_CONTROL", "HVAC_FAN_CONTROL", "AUDIO_VOLUME_CONTROL", "HVAC_POWER_CONTROL")

internal fun runAudioEval(
    clips: List<AudioClips.Clip>,
    bundleJson: String,
    slmUrl: String,
    asrUrl: String,
    snrDb: Double?,
    slmBinding: SlmBinding = SlmBinding.LLAMA_SERVER_JVM,
    /** ADR-164: the served model's name, which says which answer it writes. */
    slmModel: String? = null,
    beforeClip: (AudioClips.Clip) -> Unit = {},
    afterClip: (AudioRowResult) -> Unit = {},
): List<AudioRowResult> {
    val conceptOfTitle = conceptsByTitle(bundleJson)
    return clips.map { clip ->
        beforeClip(clip)
        var language = if (clip.entry.asrLanguage == "ur") Language.UR_SCRIPT else Language.EN
        var decidedBy: String? = null
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            okfBundleJson = bundleJson,
            slmBinding = slmBinding,
            slmBaseUrl = slmUrl.takeIf { slmBinding != SlmBinding.FAKE },
            slmModelFile = slmModel,
            asrBinding = AsrBinding.LOCAL_SERVER,
            asrServerBaseUrl = asrUrl,
            asrLanguage = { language },
            microphoneAudio = true,
            turnDecisionObserver = { decider -> if (decidedBy == null) decidedBy = decider.name },
        )
        // CI 41093809905 / 41180642930: the runner died mid-step twice. Every clip built a graph and
        // none was closed (38 per run, each with its own clients and threads), so each one is now
        // closed when its clip is done.
        try {
            val before = WATCHED.associateWith { runCatching { graph.adapter.getProperty(it) }.getOrNull() }
            val chunks = AudioClips.captured(clip, snrDb = snrDb, seed = clip.entry.id.hashCode().toLong())
            // The live capture: the endpointer decides where the driver stopped, as on the device.
            val endpointer = SpeechEndpointer()
            var decision = SpeechEndpointer.Decision.CONTINUE
            var taken = 0
            while (taken < chunks.size && decision == SpeechEndpointer.Decision.CONTINUE) decision = endpointer.accept(chunks[taken++])
            val started = System.nanoTime()
            val result = try {
                runBlocking { graph.voiceSession.interaction(chunks.take(taken)) }
            } catch (e: Exception) {
                null
            }
            val latency = (System.nanoTime() - started) / 1_000_000
            val speaking = result as? InteractionResult.Speaking
            runCatching { runBlocking { graph.voiceSession.awaitSpeechEnd() } }
            // ADR-112 (S1): a spoken write asks first, naming the value it heard. The eval's driver is
            // the attentive one that question is for: "yes" when the stated value is the one the clip
            // asked for, "no" otherwise — so a misheard number is refused by the driver, not executed.
            val asked = graph.voiceSession.lastPendingConfirmation
            val askedValue = (asked?.targetValue as? Value.NumberValue)?.v
            if (asked != null) {
                val intended = clip.entry.expected.value
                val answer = if (askedValue != null && intended != null && kotlin.math.abs(askedValue - intended) < 0.01) "yes" else "no"
                runCatching { runBlocking { graph.voiceSession.answerPendingConfirmation(answer) } }
            }
            val after = WATCHED.associateWith { runCatching { graph.adapter.getProperty(it) }.getOrNull() }
            val changed = WATCHED.filter { before[it] != after[it] }
            val expected = clip.entry.expected
            val transcript = speaking?.transcript?.text.orEmpty()
            val (pass, detail) = when (expected.kind) {
                "COMMAND" -> {
                    val value = (after[expected.property] as? Value.NumberValue)?.v
                    // A command turn must have happened: a car already at the requested value with
                    // nothing heard is not a success (CI 40561240221 passed en-cmd-temp on an empty
                    // transcript because the simulated car already read 22).
                    // When the turn asked, it must have asked for the value the clip wanted (a "no" to a
                    // misheard number changes nothing, and must not pass on a car already at the target).
                    val acted = if (asked != null) {
                        askedValue != null && expected.value != null && kotlin.math.abs(askedValue - expected.value) < 0.01
                    } else {
                        expected.property in changed
                    }
                    (acted && value != null && expected.value != null && kotlin.math.abs(value - expected.value) < 0.01) to
                        "asked ${askedValue ?: "-"}; read back ${after[expected.property]}"
                }
                "KNOWLEDGE" -> {
                    val concepts = graph.voiceSession.lastKnowledgeSources.mapNotNull { conceptOfTitle[it] }
                    (concepts.firstOrNull() == expected.concept) to "sources $concepts"
                }
                "SMALL_TALK" -> (speaking != null && SmallTalk.classify(transcript) != null) to "nicety ${SmallTalk.classify(transcript)}"
                else -> false to "unknown expectation ${expected.kind}"
            }
            val wrong = changed.any { it != expected.property } || (expected.kind == "COMMAND" && expected.property in changed && !pass)
            AudioRowResult(
                id = clip.entry.id,
                register = clip.entry.register,
                condition = snrDb?.let { "snr$it" } ?: "clean",
                endpoint = "$decision@${taken * 100}ms",
                transcript = transcript,
                transcriptLanguage = speaking?.transcript?.language?.name ?: "-",
                cer = cer(clip.entry.text, transcript),
                reply = speaking?.reply?.text.orEmpty(),
                replyLanguage = speaking?.reply?.language?.name ?: "-",
                pass = pass,
                wrongAction = wrong,
                detail = if (result == null) "turn failed" else detail,
                latencyMs = latency,
                askedWrongValue = asked != null && expected.kind == "COMMAND" && expected.value != null &&
                    (askedValue == null || kotlin.math.abs(askedValue - expected.value) >= 0.01),
                transcriptConfidence = speaking?.transcript?.confidence,
                decidedBy = decidedBy,
            ).also(afterClip)
        } finally {
            runCatching { graph.close() }
        }
    }
}

/** One result line, printed (and flushed) the moment its clip is done, so a dying runner keeps them. */
internal fun audioEvalLine(r: AudioRowResult): String =
    "AUDIO_EVAL|${r.id}|${r.condition}|${if (r.pass) "PASS" else "FAIL"}|${r.endpoint}|lang=${r.transcriptLanguage}|cer=${"%.2f".format(r.cer)}" +
        "|heard=${r.transcript}|reply=${r.replyLanguage}:${r.reply.take(90).replace('\n', ' ')}|${r.detail}" +
        "|${r.latencyMs}ms" + (if (r.wrongAction) "|WRONG_ACTION" else "")

/** Character error rate on normalised text (case, punctuation and Arabic letter variants folded). */
internal fun cer(reference: String, hypothesis: String): Double {
    fun norm(s: String) = UrduQueryBridge.normalise(s).lowercase().filter { it.isLetterOrDigit() }
    val r = norm(reference)
    val h = norm(hypothesis)
    if (r.isEmpty()) return if (h.isEmpty()) 0.0 else 1.0
    var prev = IntArray(h.length + 1) { it }
    for (i in 1..r.length) {
        val cur = IntArray(h.length + 1)
        cur[0] = i
        for (j in 1..h.length) {
            cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (r[i - 1] == h[j - 1]) 0 else 1)
        }
        prev = cur
    }
    return prev[h.length].toDouble() / r.length
}

/** Section title → concept id (the bundle's `source`), Urdu sections under their English concept. */
private fun conceptsByTitle(bundleJson: String): Map<String, String> =
    Json.parseToJsonElement(bundleJson).jsonObject.getValue("documents").jsonArray.associate { d ->
        val o = d.jsonObject
        o.getValue("title").jsonPrimitive.content to o.getValue("source").jsonPrimitive.content.removePrefix("ur/")
    }

private fun jsonString(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ") + "\""

private fun summaryJson(rows: List<AudioRowResult>): String {
    val byRegister = rows.groupBy { it.register }.entries.joinToString(", ") { (r, xs) -> "${jsonString(r)}: \"${xs.count { it.pass }}/${xs.size}\"" }
    val meanCer = if (rows.isEmpty()) 0.0 else rows.sumOf { it.cer } / rows.size
    return "{\"clips\": ${rows.size}, \"passed\": ${rows.count { it.pass }}, \"wrongActions\": ${rows.count { it.wrongAction }}, " +
        "\"askedWrongValue\": ${rows.count { it.askedWrongValue }}, " +
        "\"transcribed\": ${rows.count { it.transcript.isNotBlank() }}, \"meanCer\": ${"%.3f".format(meanCer)}, \"byRegister\": {$byRegister}}"
}

fun main(args: Array<String>) {
    var asrUrl = EvalDefaults.ASR_BASE_URL
    var slmUrl = EvalDefaults.SLM_BASE_URL
    var corpus: Path = Paths.get("eval", "audio")
    var reportsDir: Path = Paths.get("build", "eval")
    var bundle: Path = Paths.get("aaos-shell", "src", "main", "assets", "okf", "knowledge.okf.json")
    var snr: Double? = null
    // ADR-115: the CI reference recognizer (whisper-server.sh); a label in the report, not a setting.
    var asrModel = EvalDefaults.ASR_MODEL
    var oracle = false
    var slmModel: String? = null
    for (arg in args) {
        when {
            arg.startsWith("--asr-url=") -> asrUrl = arg.substringAfter('=')
            arg.startsWith("--slm-url=") -> slmUrl = arg.substringAfter('=')
            arg.startsWith("--corpus=") -> corpus = Paths.get(arg.substringAfter('='))
            arg.startsWith("--reports-dir=") -> reportsDir = Paths.get(arg.substringAfter('='))
            arg.startsWith("--bundle=") -> bundle = Paths.get(arg.substringAfter('='))
            arg.startsWith("--noise-snr-db=") -> snr = arg.substringAfter('=').toDouble()
            arg.startsWith("--asr-model=") -> asrModel = arg.substringAfter('=')
            arg.startsWith("--model-id=") -> slmModel = arg.substringAfter('=')
            arg == "--oracle-asr" -> oracle = true
        }
    }
    // --oracle-asr: an in-process stub "hears" each clip's exact text, so the run measures everything
    // AFTER recognition (language ID, the turn chain on the real model, the reply) with perfect ears.
    var current = ""
    val stub = if (oracle) {
        com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/audio/transcriptions") { exchange ->
                exchange.requestBody.readBytes()
                val text = current.replace("\\", "\\\\").replace("\"", "\\\"")
                val reply = "{\"text\": \"$text\"}".toByteArray(Charsets.UTF_8)
                exchange.sendResponseHeaders(200, reply.size.toLong())
                exchange.responseBody.use { it.write(reply) }
            }
            start()
        }
    } else {
        null
    }
    if (stub != null) {
        asrUrl = "http://127.0.0.1:${stub.address.port}"
        asrModel = "oracle-transcript"
    }
    val setCurrent: (AudioClips.Clip) -> Unit = { current = it.entry.text }
    val (manifest, clips) = AudioClips.load(corpus)
    val bundleJson = bundle.readText(Charsets.UTF_8)
    // Progress as it happens (not only at the end), with the JVM's heap, so a slow or dying run is
    // visible in the step log.
    val total = clips.size * (if (snr != null) 2 else 1)
    var done = 0
    val progress: (AudioRowResult) -> Unit = { r ->
        done++
        val rt = Runtime.getRuntime()
        println(audioEvalLine(r) + "|clip $done/$total|heap ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} MB")
        System.out.flush()
    }
    val clean = runAudioEval(clips, bundleJson, slmUrl, asrUrl, snrDb = null, slmModel = slmModel, beforeClip = setCurrent, afterClip = progress)
    val noisy = snr?.let { runAudioEval(clips, bundleJson, slmUrl, asrUrl, snrDb = it, slmModel = slmModel, beforeClip = setCurrent, afterClip = progress) }.orEmpty()
    stub?.stop(0)
    println("AUDIO_EVAL|SUMMARY|clean=${summaryJson(clean)}" + (if (noisy.isNotEmpty()) "|noisy=${summaryJson(noisy)}" else ""))
    Files.createDirectories(reportsDir)
    val out = reportsDir.resolve("audio_eval_${asrModel}_${LocalDate.now()}_${manifest.version}.json")
    out.writeText(
        buildString {
            append("{\n  \"corpus\": ").append(jsonString(manifest.version)).append(",\n")
            append("  \"asrModel\": ").append(jsonString(asrModel)).append(",\n")
            append("  \"noiseSnrDb\": ").append(snr?.toString() ?: "null").append(",\n")
            append("  \"date\": ").append(jsonString(LocalDate.now().toString())).append(",\n")
            append("  \"summaryClean\": ").append(summaryJson(clean)).append(",\n")
            append("  \"summaryNoisy\": ").append(if (noisy.isEmpty()) "null" else summaryJson(noisy)).append(",\n")
            append("  \"rows\": [\n")
            append((clean + noisy).joinToString(",\n") { r ->
                "    {\"id\": ${jsonString(r.id)}, \"register\": ${jsonString(r.register)}, \"condition\": ${jsonString(r.condition)}, " +
                    "\"endpoint\": ${jsonString(r.endpoint)}, \"transcript\": ${jsonString(r.transcript)}, \"transcriptLanguage\": ${jsonString(r.transcriptLanguage)}, " +
                    "\"cer\": ${"%.3f".format(r.cer)}, \"reply\": ${jsonString(r.reply)}, \"replyLanguage\": ${jsonString(r.replyLanguage)}, " +
                    "\"pass\": ${r.pass}, \"wrongAction\": ${r.wrongAction}, \"askedWrongValue\": ${r.askedWrongValue}, " +
                    "\"transcriptConfidence\": ${r.transcriptConfidence ?: "null"}, \"decidedBy\": ${r.decidedBy?.let(::jsonString) ?: "null"}, \"detail\": ${jsonString(r.detail)}, \"latencyMs\": ${r.latencyMs}}"
            })
            append("\n  ]\n}\n")
        },
        Charsets.UTF_8,
    )
    println("report: $out")
}
