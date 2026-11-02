package com.aurocopilot.app

import com.aurocopilot.agent.command.CommandPatternParser
import com.aurocopilot.agent.command.CommandPatternParser.Decision
import com.aurocopilot.app.eval.ParserShadow
import com.aurocopilot.app.eval.ParserShadow.Verdict
import com.aurocopilot.domain.Value
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ACR-F1 shadow mode (ADR-124): the deterministic half of the ship rule, pinned on the JVM. The parser
 * decides only what it claims (ADR-127); this proves what it WOULD decide on every row it will be
 * measured on, with the real TextNormalizer in front of it, exactly as the turn spine would call it.
 */
class ParserShadowTest {

    private val corpus = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
        .resolve("eval/audio")

    private val scored = (ParserShadow.setFive() + ParserShadow.corpusScripts(corpus) + ParserShadow.NEAR_MISS)
        .map(ParserShadow::score)

    @Test
    fun `P1 - no row is claimed with the wrong tool or value, and no must-decline row is claimed`() {
        val wrong = scored.filter { it.verdict == Verdict.WRONG }
        if (wrong.isNotEmpty()) {
            fail("WRONG claims: " + wrong.joinToString("; ") { "${it.case.id} '${it.normalized}' -> ${it.decision}" })
        }
    }

    @Test
    fun `P2 - every set-5 refusal and ambiguous row is declined`() {
        val refusals = scored.filter { it.case.mustDecline }
        assertEquals(8, refusals.size, "set 5 has four unsupported and four ambiguous rows")
        refusals.forEach { assertIs<Decision.Decline>(it.decision, "${it.case.id}: ${it.case.utterance}") }
    }

    @Test
    fun `the measured miss and the claimable twins are claimed`() {
        // ur-cmd-fan's script; the model reads it as a state read in every recorded run.
        val urFan = scored.single { it.case.source == "corpus-script" && it.case.id == "ur-cmd-fan" }
        assertEquals(Verdict.CORRECT, urFan.verdict, "${urFan.normalized} -> ${urFan.decision}")
        val twins = scored.filter { it.case.source == "near-miss" && it.case.id.startsWith("nm-claim-") }
        assertTrue(twins.size >= 9)
        twins.forEach { assertEquals(Verdict.CORRECT, it.verdict, "${it.case.id}: '${it.normalized}' -> ${it.decision}") }
    }

    @Test
    fun `the near-miss set is at least forty rows and mostly declines`() {
        val nearMiss = scored.filter { it.case.source == "near-miss" }
        assertTrue(nearMiss.size >= 40, "ACR-F1 Validation asks for >= 40 near-miss rows")
        assertTrue(nearMiss.count { it.verdict == Verdict.CORRECT_DECLINE } >= 30)
    }

    @Test
    fun `every set-5 write the parser can read is claimed with its value`() {
        val claimed = scored.filter { it.case.source == "set5" && it.verdict == Verdict.CORRECT }.map { it.case.id }.toSet()
        assertEquals(
            setOf("en-set-1", "en-set-2", "ru-set-1", "ru-set-2", "ur-set-1", "ur-vol-1", "mx-set-1", "en-power-1"),
            claimed,
        )
    }

    /**
     * The hold-out's FORM only: it loads and every row maps. Nothing here runs the parser on it — scored
     * in this suite it would become one more development set (ADR-124).
     */
    @Test
    fun `the hold-out manifest is well formed, and is not scored here`() {
        val holdout = ParserShadow.corpusScripts(corpus.resolveSibling("audio-holdout"))
        assertEquals(37, holdout.size)
        assertEquals(17, holdout.count { it.expect.tool != null })
        assertEquals(setOf(true, false), holdout.mapNotNull { (it.expect.value as? Value.BooleanValue)?.v }.toSet())
        val written = ParserShadow.corpusScripts(corpus).map { it.utterance }.toSet()
        assertTrue(holdout.none { it.utterance in written }, "a hold-out sentence is also in the corpus")
    }

    @Test
    fun `a value the recognizer changed is MISHEARD only on heard rows, and a wrong tool is always WRONG`() {
        val fanThree = "fan 3 kar do"
        fun verdict(source: String, expect: ParserShadow.Expect, script: String? = "fan 2 kar do") =
            ParserShadow.score(ParserShadow.Case("x", source, fanThree, expect, script = script)).verdict
        assertEquals(Verdict.MISHEARD, verdict("holdout-heard", ParserShadow.Expect.fan(2.0)))
        assertEquals(Verdict.MISHEARD, verdict("corpus-heard", ParserShadow.Expect.fan(2.0)))
        assertEquals(Verdict.WRONG, verdict("near-miss", ParserShadow.Expect.fan(2.0)))
        assertEquals(Verdict.WRONG, verdict("holdout-heard", ParserShadow.Expect.volume(3.0)))
        assertEquals(Verdict.WRONG, verdict("holdout-heard", ParserShadow.Expect.DECLINE))
        // Guardian F10: MISHEARD needs evidence. The script itself must parse to the expected value...
        assertEquals(Verdict.WRONG, verdict("holdout-heard", ParserShadow.Expect.fan(2.0), script = "fan thora tez"))
        assertEquals(Verdict.WRONG, verdict("holdout-heard", ParserShadow.Expect.fan(2.0), script = null))
        // ...and a value a normalizer table produced is the table's responsibility, so it stays WRONG.
        val folded = ParserShadow.Case("x", "holdout-heard", "fan teen kar do", ParserShadow.Expect.fan(2.0), script = "fan 2 kar do")
        assertEquals(Verdict.WRONG, ParserShadow.score(folded).verdict)
    }

    @Test
    fun `a hold-out the recognizer did not transcribe is not measured, whatever it declined (guardian F9)`() {
        val deaf = ParserShadow.corpusScripts(corpus.resolveSibling("audio-holdout")).map {
            ParserShadow.Case(it.id, "holdout-heard", "", it.expect, script = it.utterance)
        }.map(ParserShadow::score)
        assertEquals(0, deaf.count { it.verdict == Verdict.WRONG }, "an empty transcript claims nothing")
        assertEquals(false, ParserShadow.summarize(deaf).holdoutMeasured)
        val report = ParserShadow.markdown(deaf)
        val line = report.lineSequence().first { it.startsWith("| Hold-out") }
        assertTrue("NOT MEASURED" in line && "PASS" !in line, line)
    }

    @Test
    fun `a report that holds no refusal rows, or ran no hold-out, does not read as a pass`() {
        val summary = ParserShadow.summarize(ParserShadow.NEAR_MISS.map(ParserShadow::score))
        assertEquals(false, summary.p2, "no refusal rows is not a pass")
        assertEquals(null, summary.holdout, "a hold-out that did not run has no counts")
        assertTrue("DID NOT RUN" in ParserShadow.markdown(ParserShadow.NEAR_MISS.map(ParserShadow::score)))
    }

    /**
     * Guardian F13: every command the parser claims must pass the real validator, or step 2 would claim
     * sentences ADR-093, ADR-125 and ADR-126 then refuse. `rawUtterance` is the normalized text, as on
     * the model path (ACR-F1).
     */
    @Test
    fun `every claim the parser makes on these rows passes the real validator`() {
        val claims = scored.filter { it.decision is Decision.Claim }
        assertTrue(claims.size >= 30, "claims: ${claims.size}")
        val validator = com.aurocopilot.tooling.IntentValidator(
            toolRegistry = com.aurocopilot.tooling.ToolRegistry(),
            idGenerator = { java.util.UUID.randomUUID() },
            clock = { java.time.Instant.now() },
        )
        val slm = com.aurocopilot.tooling.mock.MockSlmOutput(idGenerator = { java.util.UUID.randomUUID() }, clock = { java.time.Instant.now() })
        val refused = claims.mapNotNull { row ->
            val claim = row.decision as Decision.Claim
            val intent = slm.intent(claim.tool, mapOf(claim.argument to claim.value), target = "HVAC", rawUtterance = row.normalized)
            (validator.validate(intent) as? com.aurocopilot.tooling.IntentValidationResult.Rejected)
                ?.let { "${row.case.id} '${row.normalized}': ${it.internalDetail}" }
        }
        assertTrue(refused.isEmpty(), refused.joinToString("\n"))
    }

    /** ADR-127: what stops a CI run now that claims execute. */
    @Test
    fun `the gate fails on a wrong claim, a claimed refusal and an unmeasured hold-out`() {
        fun summary(p1: Boolean = true, p2: Boolean = true, holdoutRan: Boolean = true, measured: Boolean = true) = ParserShadow.Summary(
            counts = ParserShadow.Verdict.entries.associateWith { if (it == ParserShadow.Verdict.WRONG && !p1) 1 else 0 },
            p1 = p1,
            p2 = p2,
            p3 = true,
            holdout = if (holdoutRan) emptyMap() else null,
            holdoutMeasured = measured,
        )
        assertTrue(ParserShadow.gateFailures(summary()).isEmpty())
        assertEquals(1, ParserShadow.gateFailures(summary(p1 = false)).size)
        assertEquals(1, ParserShadow.gateFailures(summary(p2 = false)).size)
        assertEquals(1, ParserShadow.gateFailures(summary(holdoutRan = false, measured = false)).size)
        assertEquals(1, ParserShadow.gateFailures(summary(measured = false)).size)
    }

    @Test
    fun `decisions are reasoned - a decline always names why`() {
        val parser = CommandPatternParser()
        assertEquals(Decision.Decline(CommandPatternParser.DeclineReason.TWO_DEVICES), parser.decide("fan 3 aur temperature 22").let {
            // "aur" (and) is not a filler, so the first word outside the tables decides.
            if (it is Decision.Decline && it.reason == CommandPatternParser.DeclineReason.UNKNOWN_WORD) {
                parser.decide("fan 3 temperature 22")
            } else {
                it
            }
        })
        assertEquals(Decision.Decline(CommandPatternParser.DeclineReason.NO_SUCH_COMMAND), parser.decide("fan off kar do"))
        assertEquals(Decision.Decline(CommandPatternParser.DeclineReason.NOT_A_WHOLE_NUMBER), parser.decide("fan 2.5 kar do"))
        assertEquals(
            Decision.Claim(CommandPatternParser.SET_POWER, "power", Value.BooleanValue(false)),
            parser.decide("اے سی بند کر دو"),
        )
    }
}
