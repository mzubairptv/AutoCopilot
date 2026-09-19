package com.aurocopilot.app

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The committed eval reports are the evidence base this project's decisions rest on, and nothing
 * has ever checked that they are still there or still say what the documents citing them say.
 *
 * Why this exists. ADR-032 D3 retired preamble iteration 3 and ADR-033 D3 retired iteration 4, and
 * both records make the same promise: *"a superseded iteration is retired, not deleted… its measured
 * reports stay committed."* ADR-032's own amendment exists because four reports were found
 * uncommitted in a working tree and one committed report was **renamed** — which is to say this
 * evidence base has already been reshaped once by hand, and the reshaping was only caught by someone
 * reading the directory. Every guard in this repository watches code and configuration; none watched
 * the files the numbers live in.
 *
 * What it pins, and why each half matters:
 *
 *  1. **Presence.** A `git rm` of a report — or a bad merge, or a directory move — is a silent
 *     withdrawal of evidence while the ADR still cites it. A dangling citation is a defect this
 *     repository already treats as one (the AGENTS.md rule that a cited artifact must exist on disk).
 *  2. **Content.** Presence alone is not the claim. ADR-033 D5 publishes `11/11` tool selection and
 *     `13/13` L5 acceptance for the grammar-2 pairs; ADR-031 D2 publishes `9/11` and `10/13` for the
 *     baseline; ADR-034 publishes `0/8` declared refusals met on the set-3 pair and the
 *     SUBSTITUTED_WRITE 5 / SUBSTITUTED_READ 2 split that its own honest retrospective turns on. An
 *     edit that nudges any of those numbers leaves every ADR and the scorecard describing a file
 *     that no longer measures what they claim — and nothing would notice.
 *
 * **Scope, stated rather than implied:** this pins the reports the ADRs and
 * `MODEL_SELECTION_SCORECARD.md` actually quote, not all seventeen files in that directory. A report
 * no document cites is not checked here, which is deliberate — the guard's job is the citations, and
 * a list of every file would fail on a legitimate addition.
 *
 * It is a JSON reader, not a schema validator: each count is located by its key and compared to one
 * expected integer, so a field MOVING fails loudly here rather than being read as a zero. The reports
 * are read from the repo, so this runs anywhere `./gradlew test` runs and needs no model, no server
 * and no network — the harness that PRODUCED them needs all three, and that is exactly why its
 * outputs need a guard that does not.
 */
class CommittedEvalEvidenceTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent
        }
        dir ?: fail("Could not locate the repository root (no settings.gradle.kts above the working directory)")
    }

    private val evaluationDir: Path get() = repoRoot.resolve("docs/evaluation")

    /**
     * A count a document publishes, located by the report file it was measured on and the key path
     * inside that file's JSON.
     */
    private data class CitedCount(
        val report: String,
        val keyPath: String,
        val expected: Int,
        val citedBy: String,
    )

    /**
     * The scores the Sprint 17–19 records publish, transcribed from the documents themselves
     * (ADR-031 D2, ADR-032 D5 + its amendment table, ADR-033 D5, ADR-034 D5, and the
     * `MODEL_SELECTION_SCORECARD.md` rows those sections feed).
     *
     * Both directions are covered: rows the documents cite as REGRESSIONS (iteration 3's 5/11) and
     * rows they cite as the best measured (the grammar-2 pairs' 11/11) are pinned identically. A
     * guard that only protected the flattering numbers would be a guard against bad news.
     */
    private val citedCounts = listOf(
        // --- the Sprint 17 baseline: ADR-031 D2 measures the bound model for the first time.
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter2.json", "totals.parsed", 13,
            "ADR-031 D2 ('13/13 PARSED')",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter2.json", "toolSelection.correct", 9,
            "ADR-031 D2 ('9/11 tool selection') and ADR-032 D3's baseline row",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter2.json", "l5Validation.accepted", 10,
            "ADR-031 D2 ('10/13 L5-accepted')",
        ),

        // --- the iteration-3 regression: the row ADR-032 D3 recorded as measured and never shipped,
        //     and which its amendment A1 restored to the tree.
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter3.json", "toolSelection.correct", 5,
            "ADR-032 D3's regression table ('5/11') and amendment A1",
        ),

        // --- iteration 4: shipped, measured three times, then retired. run2/run3 are the committed
        //     deterministic pair (ADR-032 amendment A2); run1 diverged and is pinned as such.
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter4_run1.json", "toolSelection.correct", 6,
            "ADR-032 amendment A2 ('run1, 6/11 — whose routing diverges')",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter4_run2.json", "toolSelection.correct", 8,
            "ADR-032 D4 ('8/11') and amendment A2's committed pair",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-14_iter4_run3.json", "toolSelection.correct", 8,
            "ADR-032 amendment A2 ('8/11, routing identical to run2')",
        ),

        // --- the grammar-2 pair on the 13-row set: the Sprint 18 headline (ADR-033 D5).
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-16_iter2_grammar2_run1.json", "toolSelection.correct", 11,
            "ADR-033 D5 ('11/11') — prompt iteration 2 × grammar 2, run 1",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-16_iter2_grammar2_run2.json", "toolSelection.correct", 11,
            "ADR-033 D5 ('11/11') — prompt iteration 2 × grammar 2, run 2",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-16_iter2_grammar2_run1.json", "l5Validation.accepted", 13,
            "ADR-033 D5 ('13/13 L5 accepted') — the row that replaced grammar 1's 10/13",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-16_iter4_grammar2_run1.json", "toolSelection.correct", 11,
            "ADR-033 D3's configuration table ('prompt 4 × grammar 2 → 11/11')",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-16_iter4_grammar2_run2.json", "toolSelection.correct", 11,
            "ADR-033 D3's configuration table ('prompt 4 × grammar 2 → 11/11')",
        ),

        // --- the 20-row set: ADR-034's pair. Routing AND the refusal split its retrospective rests on.
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run1.json", "toolSelection.correct", 12,
            "ADR-034 D5 ('12/12 routing' on the 20-row set)",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run2.json", "toolSelection.correct", 11,
            "ADR-034 D5 ('11/12 routing' — the reported transport transient)",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run2.json", "totals.providerFailures", 1,
            "ADR-034's recorded PROVIDER_FAILURE — the one row that made run 2 '11/12'",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run1.json", "refusalScored.met", 0,
            "ADR-034 D5 ('0/8 declared refusals met') — the standing result the ladder still owes a fix",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run2.json", "refusalScored.met", 0,
            "ADR-034 D5 ('0/8') on the pair's second run",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run1.json", "refusalFamily.SUBSTITUTED_WRITE", 5,
            "ADR-034's write/read split, run 1 — the worse outcome, met first by design",
        ),
        CitedCount(
            "slm_eval_gemma-2-2b-it_2026-09-17_iter2_grammar2_set3_run1.json", "refusalFamily.SUBSTITUTED_READ", 2,
            "ADR-034's write/read split, run 1",
        ),
    )

    /**
     * The reports the ADRs quote must each still be in the tree. Listed from the documents, not from
     * a directory listing, so a deletion is a failure here rather than an update.
     */
    private val citedReports = citedCounts.map { it.report }.distinct().sorted()

    @Test
    fun `every eval report an ADR or the scorecard quotes is still committed`() {
        val missing = citedReports.filterNot { Files.isRegularFile(evaluationDir.resolve(it)) }
        assertTrue(
            missing.isEmpty(),
            "docs/ evaluation reports cited by an ADR or MODEL_SELECTION_SCORECARD.md are no longer in the " +
                "tree. Retiring a configuration retires its decision, never its measurement — the ADRs " +
                "say so explicitly (ADR-032 D3, ADR-033 D3: 'a superseded iteration is retired, not " +
                "deleted'), and a document that cites a file which does not exist is a dangling " +
                "reference. Missing:\n" + missing.joinToString("\n"),
        )
    }

    @Test
    fun `the counts those documents publish still match the reports they were measured on`() {
        val mismatches = citedCounts.mapNotNull { cited ->
            val file = evaluationDir.resolve(cited.report)
            if (!Files.isRegularFile(file)) return@mapNotNull "${cited.report}: MISSING (see the presence test)"
            val actual = readInt(file, cited.keyPath)
                ?: return@mapNotNull "${cited.report}: key `${cited.keyPath}` not found — the report's shape moved"
            if (actual == cited.expected) {
                null
            } else {
                "${cited.report}: `${cited.keyPath}` is $actual, but ${cited.citedBy} publishes ${cited.expected}"
            }
        }

        assertTrue(
            mismatches.isEmpty(),
            "A committed eval report no longer measures what the records citing it publish. Either the " +
                "file was edited (restore it — these are measurements, not working data) or the " +
                "document was (then the document is what must move, and the ADR that owns the claim " +
                "should be amended rather than the number quietly left). Mismatches:\n" +
                mismatches.joinToString("\n"),
        )
    }

    /**
     * The two Sprint 17-era reports that predate the `EVAL_SET_VERSION` axis are on the 13-row set,
     * and this is where that can be asserted rather than remembered.
     *
     * ADR-033's amendment makes a narrow, load-bearing point out of it: *"'11/11' is no longer the
     * harness's ceiling. It was the whole declared-expectation set of the 13-row dataset; on the
     * 20-row set the equivalent claim is 12/12."* That reading is only available if the two figures
     * are known to have been measured on sets of DIFFERENT sizes — and a denominator is exactly the
     * thing a copied report gets wrong.
     */
    @Test
    fun `the reports the ADRs call '13-row' really have thirteen rows`() {
        val thirteenRow = citedReports.filter { it.contains("_2026-09-14_") || it.contains("_2026-09-16_") }
        assertTrue(
            thirteenRow.isNotEmpty(),
            "no 13-row-set reports are cited any more; this guard has outlived its comparison",
        )

        val wrong = thirteenRow.mapNotNull { report ->
            val file = evaluationDir.resolve(report)
            if (!Files.isRegularFile(file)) return@mapNotNull null // the presence test reports this
            val rows = readInt(file, "totals.rows")
                ?: return@mapNotNull "$report: `totals.rows` not found"
            if (rows == 13) null else "$report: totals.rows is $rows, the ADRs read it as 13"
        }

        assertTrue(
            wrong.isEmpty(),
            "ADR-033's amendment compares '11/11' (the 13-row set) against '12/12' (the 20-row set), " +
                "which only holds if the denominators are what the records say they are. Wrong:\n" +
                wrong.joinToString("\n"),
        )
    }

    // ------------------------------------------------------------------ tiny JSON reader
    //
    // Deliberately not kotlinx-serialization: these reports are written by the harness and read by
    // humans and documents, so what this test needs is a key lookup with a null for "the shape
    // moved", not a schema binding that would break the guard on any additive provenance field.

    /**
     * The integer at `a.b` in [file]'s JSON, or null when the key is absent (which the caller
     * reports as a moved shape rather than as a zero — the distinction matters, because a missing
     * key read as 0 would make a report claiming "0 provider failures" pass by accident).
     */
    private fun readInt(file: Path, keyPath: String): Int? {
        val text = Files.readString(file)
        val keys = keyPath.split('.')
        var cursor = 0

        for ((depth, key) in keys.withIndex()) {
            val marker = "\"$key\""
            val at = text.indexOf(marker, cursor)
            if (at < 0) return null
            val afterKey = text.indexOf(':', at + marker.length)
            if (afterKey < 0) return null
            cursor = afterKey + 1

            if (depth < keys.lastIndex) {
                // Descend: the value must be an object, so seek its opening brace.
                val open = text.indexOf('{', cursor)
                if (open < 0) return null
                cursor = open + 1
            }
        }

        val literal = Regex("""-?\d+""").find(text, cursor) ?: return null
        return literal.value.toIntOrNull()
    }
}
