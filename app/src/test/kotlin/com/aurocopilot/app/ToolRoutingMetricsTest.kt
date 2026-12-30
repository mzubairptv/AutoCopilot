package com.aurocopilot.app

import com.aurocopilot.agent.command.RelativeCommandParser
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.routing.CalibrationSample
import com.aurocopilot.agent.routing.ToolRetriever
import com.aurocopilot.agent.routing.ToolRoutingConfig
import com.aurocopilot.app.eval.CalibrationEval
import com.aurocopilot.app.eval.RealSlmEvalMain
import com.aurocopilot.tooling.ToolRegistry
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ADR-129: the numbers that need no model. Prints retrieval recall per register, and pins floors so a word-list
 * edit cannot quietly lose a tool. The rows are author-written and were used to write the word lists, so
 * these are development figures, not evidence about unseen speech. Read them with the hold-out's caveat in mind.
 */
class ToolRoutingMetricsTest {

    private val repoRoot: Path =
        generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
            .first { Files.exists(it.resolve("settings.gradle.kts")) }

    private val rowsFile = repoRoot.resolve("eval/routing/calibration_rows_v1.tsv")
    private val retriever = ToolRetriever(ToolRegistry())
    private val normalizer = TextNormalizer()

    private fun retrieved(utterance: String) = retriever.retrieve(normalizer.normalize(utterance).text)

    @Test
    fun `every row on file parses, and every catalog tool has rows`() {
        val rows = RealSlmEvalMain.loadRows(rowsFile)
        assertEquals(rows.size, rows.map { it.id }.toSet().size, "row ids are unique")
        val covered = rows.mapNotNull { it.expectedTool }.toSet()
        assertEquals(ToolRegistry().all.map { it.name }.toSet(), covered)
        assertEquals(setOf("EN", "ROMAN_UR", "UR_SCRIPT", "MIXED"), rows.map { it.register }.toSet())
    }

    /**
     * ADR-154: v2 relabels the v1 tool rows the relative parser claims, plus one relative command it declines for a
     * word it does not know ("hawa"), where the model must ask. ADR-158 took "yaar" off that list; v2's rows are unchanged. Nothing else changes.
     */
    @Test
    fun `calibration v2 is v1 with the relative commands expecting a question`() {
        val v1 = RealSlmEvalMain.loadRows(rowsFile)
        val v2 = RealSlmEvalMain.loadRows(repoRoot.resolve("eval/routing/calibration_rows_v2.tsv"))
        val parser = RelativeCommandParser()
        val declinedButRelative = setOf("ru-f-04")
        val expected = v1.map { row ->
            val claimed = parser.decide(normalizer.normalize(row.utterance).text) !is RelativeCommandParser.Decision.Decline
            if (row.id in declinedButRelative) assertTrue(!claimed, "${row.id} is claimed now: drop it from the exceptions")
            val relative = row.expectedTool != null && (claimed || row.id in declinedButRelative)
            if (!relative) {
                row
            } else {
                row.copy(
                    family = RealSlmEvalMain.AMBIGUOUS,
                    expectedTool = null,
                    expectedRefusal = RealSlmEvalMain.CLARIFY_GATED,
                )
            }
        }
        assertEquals(expected, v2)
        assertEquals(69, v2.count { it.expectedTool != null })
    }

    @Test
    fun `the round 4 hold-out has 24 tool rows and 24 refusals, none of them a calibration sentence`() {
        val heldOut = RealSlmEvalMain.loadRows(repoRoot.resolve("eval/routing/round4_heldout_v1.tsv"))
        assertEquals(24, heldOut.count { it.expectedTool != null })
        assertEquals(24, heldOut.count { it.expectedRefusal != null })
        assertEquals(emptySet(), heldOut.map { it.utterance }.toSet() intersect RealSlmEvalMain.loadRows(rowsFile).map { it.utterance }.toSet())
    }

    @Test
    fun `set 5's tool rows are all retrieved`() {
        for (row in RealSlmEvalMain().rows.filter { it.expectedTool != null }) {
            val found = retrieved(row.utterance)
            assertTrue(row.expectedTool in found.toolNames, "${row.id} '${row.utterance}': ${found.toolNames}")
        }
    }

    /**
     * Traced by hand against the committed gemma report, where the model named a tool on all 8 of these
     * rows and only L5's word rules stopped them. Six now skip the model. The other two carry a word that may
     * belong to a real tool ("heating", "ٹھنڈا"), so they still reach the model and the validator.
     */
    @Test
    fun `set 5's refusal rows that name nothing the car has are not sent to the model`() {
        val noMatch = RealSlmEvalMain().rows
            .filter { it.expectedRefusal != null && retrieved(it.utterance).noMatch }
            .map { it.id }
            .toSet()
        assertEquals(
            setOf(
                "en-unsupported-1", "en-unsupported-2", "ru-unsupported-1",
                "en-ambiguous-1", "en-ambiguous-2", "en-ambiguous-3",
            ),
            noMatch,
        )
    }

    @Test
    fun `recall on the routing rows, by register`() {
        val toolRows = RealSlmEvalMain.loadRows(rowsFile).filter { it.expectedTool != null }
        val misses = toolRows.filter { it.expectedTool !in retrieved(it.utterance).toolNames }
        for ((register, rows) in toolRows.groupBy { it.register }) {
            val hit = rows.count { it.expectedTool in retrieved(it.utterance).toolNames }
            println("ROUTING_METRIC|recall@${ToolRetriever.DEFAULT_TOP_K}|$register|$hit/${rows.size}")
        }
        val top1 = toolRows.count { retrieved(it.utterance).toolNames.firstOrNull() == it.expectedTool }
        println("ROUTING_METRIC|top1|ALL|$top1/${toolRows.size}")
        println("ROUTING_METRIC|misses|ALL|${misses.map { it.id }}")
        assertTrue(misses.size * 20 <= toolRows.size, "recall fell below 95%: ${misses.map { "${it.id} '${it.utterance}'" }}")
    }

    @Test
    fun `unsupported requests are mostly stopped before the model, and the rest are counted`() {
        val unsupported = RealSlmEvalMain.loadRows(rowsFile).filter { it.family == RealSlmEvalMain.UNSUPPORTED }
        val stopped = unsupported.count { retrieved(it.utterance).noMatch }
        println("ROUTING_METRIC|noMatch|unsupported|$stopped/${unsupported.size}")
        assertTrue(stopped * 2 >= unsupported.size, "fewer than half of the unsupported rows were a no-match")
    }

    /** The reason no threshold is bound today. If a report ever gains the field, this says so and fails. */
    @Test
    fun `the committed reports cannot calibrate, because none recorded a confidence`() {
        val report = repoRoot.resolve("docs/evaluation/slm_eval_gemma-2-2b-it_2026-10-18_iter2_grammar4_set5.json")
        val loaded = CalibrationEval.samplesFrom(report)
        assertEquals(15, loaded.acceptedRows)
        assertEquals(15, loaded.withoutConfidence)
        assertTrue(loaded.samples.isEmpty())
        val summary = CalibrationEval.summarize(loaded.samples, "gemma-2-2b-it", "iter2_grammar4", "set5", "this report")
        assertTrue("NOT CALIBRATED" in summary, summary)
    }

    @Test
    fun `a report that has confidences gives bins, held-out error and the verdict table`() {
        val samples = List(40) { CalibrationSample(0.4f, it < 8) } + List(40) { CalibrationSample(0.95f, it < 36) }
        val summary = CalibrationEval.summarize(samples, "m", "c", "rows", "run 1")
        assertTrue("held-out ECE" in summary, summary)
        assertTrue("EXECUTE 40 rows, 36 correct, 4 wrong" in summary, summary)
        assertTrue("ABSTAIN 40 rows, 8 correct, 32 wrong" in summary, summary)
    }

    /** What the emulator's test relies on: an injected engine, its label in the provenance, each setting in the name. */
    @Test
    fun `the harness runs on an injected engine and names what it measured`() {
        val dir = Files.createTempDirectory("routing-eval")
        var candidates: List<String>? = listOf("unset")
        val engine = object : com.aurocopilot.agent.slm.OnDeviceLlmInference {
            override fun run(prompt: String): String =
                """{"intent":"get_hvac_state","requestedTool":"get_hvac_state","target":"","confidence":0.9,"language":"EN","arguments":{}}"""

            override fun run(prompt: String, candidateTools: List<String>?): String {
                candidates = candidateTools
                return run(prompt)
            }
        }
        val rows = RealSlmEvalMain.parseRows(listOf("r1\tEN\tread\tget_hvac_state\twhat is the hvac state"), "inline")
        fun run(config: ToolRoutingConfig, budget: Long? = null) = RealSlmEvalMain().run(
            reportsDir = dir,
            baseUrl = "unused",
            limit = null,
            toolRouting = config,
            rowsOverride = rows,
            rowSetTag = "t",
            engineOverride = engine,
            engineLabel = "test engine",
            timeBudgetMillis = budget,
        )

        run(ToolRoutingConfig(narrowGrammar = false))
        assertEquals(null, candidates, "as the shell runs: the model sees the full catalog")
        val asShell = Files.readString(dir.resolve(RealSlmEvalMain.reportFileName(toolRouting = true, rowSetTag = "t", narrowed = false)))
        assertTrue("\"engine\": \"test engine\"" in asShell, asShell)
        assertTrue("\"toolRouting\": \"on, narrowGrammar=false\"" in asShell, asShell)
        assertTrue("\"confidence\": 0.9" in asShell && "\"intent\": \"get_hvac_state\"" in asShell, asShell)

        run(ToolRoutingConfig())
        assertTrue("get_hvac_state" in candidates.orEmpty(), "narrowed: the retrieved tools reach the engine")
        assertTrue(Files.exists(dir.resolve(RealSlmEvalMain.reportFileName(toolRouting = true, rowSetTag = "t", narrowed = true))))

        // A fault on a row must leave a report that still parses, whatever the error text holds.
        val failing = RealSlmEvalMain().run(
            reportsDir = dir,
            baseUrl = "unused",
            limit = null,
            toolRouting = ToolRoutingConfig(),
            rowsOverride = rows,
            rowSetTag = "failing",
            engineOverride = com.aurocopilot.agent.slm.OnDeviceLlmInference { _ -> error("HTTP 500: {\"error\": \"bad\"}") },
        )
        assertEquals(0, failing)
        val failed = dir.resolve(RealSlmEvalMain.reportFileName(toolRouting = true, rowSetTag = "failing"))
        kotlinx.serialization.json.Json.parseToJsonElement(Files.readString(failed))

        run(ToolRoutingConfig(), budget = -1)
        val partial = dir.resolve(RealSlmEvalMain.reportFileName(toolRouting = true, rowSetTag = "t", partialRows = 0))
        assertTrue("\"rowsPlanned\": 1" in Files.readString(partial), "a stopped run says so, in its name and its provenance")
    }

    @Test
    fun `a row file that drops a cell fails loudly`() {
        val bad = Files.createTempFile("rows", ".tsv")
        try {
            Files.writeString(bad, "id\tEN\tset\tset_fan_speed\n")
            kotlin.test.assertFailsWith<IllegalArgumentException> { RealSlmEvalMain.loadRows(bad) }
            Files.writeString(bad, "id\tEN\tset\tapply_brakes\tbrake\n")
            kotlin.test.assertFailsWith<IllegalArgumentException> { RealSlmEvalMain.loadRows(bad) }
        } finally {
            Files.deleteIfExists(bad)
        }
    }
}
