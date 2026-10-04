package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Matcher tests (Phase 2/3).
 *
 * The matcher is the WHOLE of analytics intent selection. There is no model in this path, so
 * these cases are the specification: a question the platform claims to answer that lands on
 * the wrong kind is a defect, and — more importantly — a vehicle-control turn that lands on
 * an analytics kind would shadow the frozen tool catalog.
 */
class AnalyticsIntentMatcherTest {

    private val matcher = AnalyticsIntentMatcher()

    @Test
    fun `each supported question class lands on its own kind`() {
        val expected = mapOf(
            "how is my car performing" to AnalyticsQueryKind.VEHICLE_STATUS,
            "what is my current speed" to AnalyticsQueryKind.CURRENT_SPEED,
            "what is my rpm right now" to AnalyticsQueryKind.CURRENT_RPM,
            "how was my last trip" to AnalyticsQueryKind.LAST_TRIP,
            "what was my average speed" to AnalyticsQueryKind.AVERAGE_SPEED,
            "what was my efficiency" to AnalyticsQueryKind.EFFICIENCY,
            "what is my driving score" to AnalyticsQueryKind.DRIVING_SCORE,
            "why was my score lower" to AnalyticsQueryKind.SCORE_EXPLANATION,
            "compare my last two trips" to AnalyticsQueryKind.TRIP_COMPARISON,
            "how much did i drive today" to AnalyticsQueryKind.DISTANCE_OVER_PERIOD,
            "show my rpm trend" to AnalyticsQueryKind.TREND,
            "is everything okay with the car" to AnalyticsQueryKind.VEHICLE_HEALTH,
        )
        expected.forEach { (utterance, kind) ->
            assertEquals(kind, matcher.match(utterance), "utterance: '$utterance'")
        }
    }

    @Test
    fun `roman-urdu questions land on the same kinds as their english forms`() {
        val expected = mapOf(
            "meri car ki performance kaisi hai" to AnalyticsQueryKind.VEHICLE_STATUS,
            "meri last trip kaisi thi" to AnalyticsQueryKind.LAST_TRIP,
            "driving score kam kyun hua" to AnalyticsQueryKind.SCORE_EXPLANATION,
            "fuel average kya hai" to AnalyticsQueryKind.EFFICIENCY,
            "meri kitni doori aaj" to AnalyticsQueryKind.DISTANCE_OVER_PERIOD,
        )
        expected.forEach { (utterance, kind) ->
            assertEquals(kind, matcher.match(utterance), "utterance: '$utterance'")
        }
    }

    @Test
    fun `urdu-script questions land on the same kinds`() {
        assertEquals(AnalyticsQueryKind.VEHICLE_STATUS, matcher.match("میری گاڑی کیسی چل رہی ہے"))
        assertEquals(AnalyticsQueryKind.LAST_TRIP, matcher.match("میری آخری ٹرپ کیسی تھی"))
        assertEquals(AnalyticsQueryKind.DRIVING_SCORE, matcher.match("میرا ڈرائیونگ اسکور کیا ہے"))
        // The Urdu script has no ASCII "why", so the explanation arm is reached by the score
        // keyword plus its Urdu marker rather than by a transliterated English word.
        assertEquals(AnalyticsQueryKind.SCORE_EXPLANATION, matcher.match("میرا اسکور کم کیوں ہوا"))
    }

    @Test
    fun `the more specific kind wins over the general one it contains`() {
        // "why" outranks "score"; "compare" outranks "last trip".
        assertEquals(AnalyticsQueryKind.SCORE_EXPLANATION, matcher.match("why is my score lower"))
        assertEquals(AnalyticsQueryKind.TRIP_COMPARISON, matcher.match("compare my last two trips"))
    }

    @Test
    fun `a vehicle-control turn never reaches the analytics leg`() {
        val controlUtterances = listOf(
            "set the temperature to 22",
            "turn on the fan",
            "increase the volume",
            "make it warmer",
            "turn off the ac",
            "kam karo volume",
        )
        controlUtterances.forEach {
            assertNull(matcher.match(it), "control turn must not be answered as analytics: '$it'")
        }
    }

    @Test
    fun `an unrelated utterance matches nothing`() {
        listOf("", "   ", "hello there", "play some music", "what is the capital of France")
            .forEach { assertNull(matcher.match(it), "must not match: '$it'") }
    }

    @Test
    fun `keywords match on word boundaries only`() {
        // "rpm" must not fire inside a longer token.
        assertNull(matcher.match("what is the term"))
        assertEquals(
            AnalyticsQueryKind.CURRENT_RPM,
            matcher.match("what is my rpm?"),
        )
    }

    @Test
    fun `punctuation does not hide a keyword`() {
        assertEquals(AnalyticsQueryKind.LAST_TRIP, matcher.match("How was my last trip?"))
        assertEquals(AnalyticsQueryKind.DRIVING_SCORE, matcher.match("What's my driving score?!"))
    }

    @Test
    fun `register detection is about the script, not the topic`() {
        assertEquals(Language.UR_SCRIPT, matcher.detectRegister("میرا اسکور کیا ہے"))
        assertEquals(Language.ROMAN_UR, matcher.detectRegister("meri car kaisi hai"))
        assertEquals(Language.EN, matcher.detectRegister("how is my car performing"))
        // Roman-Urdu words inside an English question still mark the register as spoken.
        assertEquals(Language.ROMAN_UR, matcher.detectRegister("kitna fuel use hua"))
        // Punctuation must not hide the marker: detection normalizes the way match() does.
        assertEquals(Language.ROMAN_UR, matcher.detectRegister("meri, car kaisi hai"))
    }

    @Test
    fun `a comparison keyword written without padding still matches`() {
        // Regression pin: the table once carried " vs " WITH the spaces, which the
        // word-boundary matcher can never find (it supplies its own single spaces).
        assertEquals(
            AnalyticsQueryKind.TRIP_COMPARISON,
            matcher.match("trip one vs trip two"),
        )
    }

    @Test
    fun `an AC control turn is guarded even when it name-drops a distance phrase`() {
        // "ac" was similarly padded ("ac ") and therefore unreachable; "kitna chala" is a
        // distance keyword, so without the guard this would be answered as analytics.
        assertNull(matcher.match("ac kitna chala"))
        assertNull(matcher.match("ac band karo"))
    }

    @Test
    fun `matchesAny exposes the same boundary rule to sub-inspection`() {
        assertEquals(true, matcher.matchesAny("kitna chala aaj", listOf("aaj")))
        assertEquals(false, matcher.matchesAny("kitna chala kal", listOf("aaj")))
        assertEquals(true, matcher.matchesAny("show my rpm trend", listOf("trend", "rpm")))
    }
}