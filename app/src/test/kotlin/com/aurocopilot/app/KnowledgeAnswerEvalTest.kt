package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Plan E.7: the knowledge-answer evaluation over the SHIPPED bundle, through the composed graph in
 * the shipped configuration (fake model, so every row reaches the knowledge fallback exactly as on
 * the device).
 *
 * Each row names the concept a correct answer must cite FIRST, or [ABSTAIN] for a question the
 * bundle cannot answer. The scorecard is printed on every run; the floors below are the measured
 * numbers of the row set as committed (EVAL_SET_VERSION) — a change that lowers either fails the
 * gate, and a change to the rows bumps the version rather than moving the floor silently
 * (ADR-034 D2's discipline, applied to this instrument).
 *
 * ADR-106: the bundle has Urdu sections, so Urdu-script questions are answerable (they retrieve the
 * Urdu sections, cited under their English concept); Roman-Urdu questions built on English nouns answer
 * from the English ones.
 */
class KnowledgeAnswerEvalTest {

    private data class Row(val id: String, val question: String, val expected: String)

    private val rows = listOf(
        // --- trip metrics & score --------------------------------------------------------
        Row("en-idle", "how is idle time calculated", "analytics/trip-metrics"),
        Row("en-distance", "how is trip distance calculated", "analytics/trip-metrics"),
        Row("en-trip", "what counts as a trip", "analytics/trip-metrics"),
        Row("en-hard-brake", "what is a hard braking event", "analytics/trip-metrics"),
        Row("en-max-speed", "how is maximum speed measured", "analytics/trip-metrics"),
        Row("en-score", "how is the driving score calculated", "analytics/driving-score"),
        Row("en-coverage", "what does driving score coverage mean", "analytics/driving-score"),
        Row("ru-score", "driving score kya hai", "analytics/driving-score"),
        Row("ru-idle", "idle time kaise calculate hota hai", "analytics/trip-metrics"),
        // --- v5 (ADR-106): Urdu-script questions now reach the English bundle via the closed glossary ---
        Row("ur-score", "ڈرائیونگ اسکور کیا ہے", "analytics/driving-score"),
        Row("ur-idle", "آئیڈل ٹائم کا حساب کیسے ہوتا ہے", "analytics/trip-metrics"),
        Row("ur-red-warning", "سرخ وارننگ لائٹ کا کیا مطلب ہے", "warnings/warning-lights"),
        Row("ur-offline", "کیا یہ انٹرنیٹ کے بغیر کام کرتا ہے", "app/offline-and-privacy"),
        Row("ur-dtc", "کوڈ P0301 کا کیا مطلب ہے؟", "diagnostics/dtc-structure"),
        // --- app features, commands, voice, privacy ----------------------------------------
        Row("en-commands", "which commands are supported", "app/commands"),
        Row("en-temp-range", "what temperature range can I set", "app/commands"),
        Row("en-fan-range", "what fan speed levels are allowed", "app/commands"),
        Row("en-features", "what can AuroCopilot do", "app/features"),
        Row("en-languages", "which languages does it understand", "app/voice-and-languages"),
        Row("en-mic", "why is the microphone permission needed", "app/voice-and-languages"),
        Row("en-offline", "does it work offline without internet", "app/offline-and-privacy"),
        Row("en-stored", "what conversation history is stored", "app/offline-and-privacy"),
        Row("ru-privacy", "kya meri conversation history store hoti hai", "app/offline-and-privacy"),
        // --- vehicle data, controls, origin -----------------------------------------------
        Row("en-speed-unit", "what unit is vehicle speed in", "vehicle/data-fields"),
        Row("en-missing-signal", "why is a signal missing or not supported", "vehicle/data-fields"),
        Row("en-lights", "can it control the lights or wipers", "vehicle/controls"),
        Row("en-change-confirmed", "how is a climate change confirmed", "vehicle/controls"),
        Row("en-obd", "do I need an OBD-II adapter", "vehicle/data-origin"),
        Row("en-simulated", "what does simulated data mean", "vehicle/data-origin"),
        // --- data status & gauges (OBD-UI plan P5, eval set v3) ----------------------------
        Row("en-status-stale", "what does the stale label mean", "vehicle/data-status"),
        Row("en-status-unavailable-app", "what does not available to this app mean", "vehicle/data-status"),
        Row("en-gauge-scale", "what does beyond the gauge scale mean", "vehicle/data-status"),
        Row("ru-status-waiting", "waiting label ka matlab kya hai", "vehicle/data-status"),
        Row("en-demo-code", "what is the demo code P1001", "diagnostics/dtc-structure"),
        // --- diagnostics, warnings, maintenance --------------------------------------------
        Row("en-dtc", "what does P0301 mean", "diagnostics/dtc-structure"),
        Row("en-dtc-letter", "what does the first letter of a trouble code mean", "diagnostics/dtc-structure"),
        Row("en-red-warning", "what should I do about a red warning light", "warnings/warning-lights"),
        Row("en-amber", "what does an amber warning light mean", "warnings/warning-lights"),
        Row("en-tyre", "what tyre pressure should I use", "maintenance/general"),
        Row("en-oil", "which oil grade does my car need", "maintenance/general"),
        // --- live-state probes (guardian P4-3): owned by the analytics leg, never by documents ---
        Row("en-live-speed", "what is my current speed", NOT_KNOWLEDGE),
        Row("en-live-score", "what was my driving score", NOT_KNOWLEDGE),
        // --- unanswerable -----------------------------------------------------------------
        Row("en-weather", "what is the weather tomorrow", ABSTAIN),
        Row("en-cricket", "who won the cricket match yesterday", ABSTAIN),
        Row("en-restaurant", "where is the nearest restaurant", ABSTAIN),
        Row("en-stock", "what is the share price of tesla", ABSTAIN),
        Row("ur-weather", "کل موسم کیسا ہوگا؟", ABSTAIN),
    )

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }

    @Test
    fun `knowledge answers meet the committed floors on the shipped bundle`() {
        val graph = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            okfBundleJson = Files.readString(repoRoot.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json")),
        )
        val session = graph.textTurns.openSession()
        val results = rows.map { row ->
            val knowledge = graph.textTurns.process(session, row.question).knowledge
            val got = when {
                knowledge == null -> NOT_KNOWLEDGE
                !knowledge.grounded -> ABSTAIN
                else -> knowledge.sources.first().conceptId.removePrefix("ur/") // ADR-106: an Urdu section is its English concept
            }
            Triple(row, got, got == row.expected)
        }
        val answerable = results.filter { it.first.expected != ABSTAIN && it.first.expected != NOT_KNOWLEDGE }
        val unanswerable = results.filter { it.first.expected == ABSTAIN }
        val liveProbes = results.filter { it.first.expected == NOT_KNOWLEDGE }
        val citationAccuracy = answerable.count { it.third }.toDouble() / answerable.size
        val abstainRate = unanswerable.count { it.third }.toDouble() / unanswerable.size

        println("=== knowledge answer eval v$EVAL_SET_VERSION (${rows.size} rows) ===")
        results.forEach { (row, got, ok) -> println("${if (ok) "PASS" else "MISS"}  ${row.id}  expected=${row.expected}  got=$got") }
        println("citation accuracy (first source): %.3f  abstain rate on unanswerable rows: %.3f".format(citationAccuracy, abstainRate))

        assertTrue(citationAccuracy >= CITATION_FLOOR, "citation accuracy %.3f below floor $CITATION_FLOOR".format(citationAccuracy))
        assertTrue(abstainRate >= ABSTAIN_FLOOR, "abstain rate %.3f below floor $ABSTAIN_FLOOR".format(abstainRate))
        assertTrue(liveProbes.all { it.third }, "a live-state question must never be answered from documents: ${liveProbes.filter { !it.third }.map { it.first.id }}")
    }

    /**
     * Two independently constructed graphs must answer every row identically. Retrieval breaks
     * score ties by chunk id; before the shipped corpus got deterministic ids, this eval flipped
     * between 0.700 and 0.667 across identical runs.
     */
    @Test
    fun `knowledge answers are reproducible across graph constructions`() {
        val bundle = Files.readString(repoRoot.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"))
        fun answers() = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), okfBundleJson = bundle).let { g ->
            val session = g.textTurns.openSession()
            rows.map { row -> g.textTurns.process(session, row.question).let { it.response.text to it.knowledge?.sources } }
        }
        assertEquals(answers(), answers())
    }

    private companion object {
        const val ABSTAIN = "(abstain)"
        const val NOT_KNOWLEDGE = "(no knowledge answer)"
        const val EVAL_SET_VERSION = 5
        // v1 (committed c946906): 20/29 = 0.690 — measured over RANDOM chunk ids, i.e. one draw of a
        // tie order (see the determinism test below). v2 (Phase 5: the simulator row returns with the
        // simulator itself; corpus chunk ids now deterministic): 20/30 answerable rows cite the
        // labelled concept first (0.667, identical across runs), 5/5 unanswerable rows abstain, 2/2 live-state probes stay with the leg-free
        // chain. Misses are recorded, not relabelled: lexical retrieval has no stemming ("range" vs
        // "ranges") and no semantic match (ADR-039: embedding cell OPEN), and several misses cite a
        // defensible neighbour (e.g. "can it control the lights" → the features page's "What it cannot do").
        // v3 (OBD-UI plan P5: five rows for the new data-status/gauge concept and the demo codes):
        // 26/35 = 0.743. The 30 v2 rows did not regress (the new concept also moved en-simulated to
        // its labelled concept); 5/5 new rows cite their concept; 5/5 abstain; 2/2 live probes.
        // v4 (guardian F3: the unsupported label became "Not available to this app"; its row asks
        // about the new wording, and each status label is now its own section): 26/35 = 0.743,
        // the same nine v2 misses, 5/5 new rows, 5/5 abstain, 2/2 live probes.
        // v5 (ADR-106, the Urdu glossary bridge): ur-score moves from ABSTAIN (a stated English-only
        // limit) to answerable, three Urdu-script answerable rows join it, and an Urdu-script weather
        // question keeps five unanswerable rows; ur-dtc joins with the Urdu sections. Measured, with the
        // Urdu bundle and language-matched retrieval: 30/40 = 0.750 (the same nine v4 misses; Urdu rows
        // 4/5 — ur-score is a near-tie with the trip page's cross-link), 5/5 abstain, 2/2 live probes.
        // ADR-161 (relevance check, one second search): 36/40 = 0.900 on the same rows, 5/5 abstain, 2/2 live
        // probes. Left: ur-score, en-commands, en-lights, en-change-confirmed.
        const val CITATION_FLOOR = 0.89
        const val ABSTAIN_FLOOR = 1.0
    }
}
