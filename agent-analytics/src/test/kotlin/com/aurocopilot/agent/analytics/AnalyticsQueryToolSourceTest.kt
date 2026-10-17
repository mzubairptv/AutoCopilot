package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.tooling.MvpToolCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * ACR-N1: the executor-side analytics source and the kind-addressed narration it renders
 * through. The first test is the differential pin the catalog's KDoc promises: `:tooling` may
 * not depend on this module, so the twelve wire ids it declares are held equal to
 * [AnalyticsQueryKind] here — a member added on one side only fails this test.
 */
class AnalyticsQueryToolSourceTest {

    private val t0 get() = ANALYTICS_T0

    private fun narrator(repository: FakeAnalyticsRepository = FakeAnalyticsRepository()): AnalyticsNarrator =
        AnalyticsNarrator(
            queries = analyticsQueries(
                repository,
                FakeAnalyticsProvider(listOf(analyticsDescriptor(MetricIds.VEHICLE_SPEED, unit = "m/s"))),
            ) { t0 },
            clock = { t0 },
        )

    @Test
    fun `the catalog's twelve kind ids are exactly the AnalyticsQueryKind members, in order`() {
        assertEquals(AnalyticsQueryKind.entries.map { it.name }, MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS)
    }

    @Test
    fun `every kind answers with a non-blank sentence, even with no data recorded`() {
        val source = AnalyticsQueryToolSource(narrator())
        MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS.forEach { kind ->
            val answer = source.answer(kind, Language.EN)
            assertEquals(kind, answer.kind)
            assertTrue(answer.text.isNotBlank(), "kind $kind rendered nothing")
        }
    }

    @Test
    fun `an unknown kind is refused, never mapped to a sibling`() {
        val source = AnalyticsQueryToolSource(narrator())
        assertFailsWith<IllegalArgumentException> { source.answer("FUEL_COST", Language.EN) }
        assertFailsWith<IllegalArgumentException> { source.answer("last_trip", Language.EN) }
    }

    @Test
    fun `the tool path renders the same sentence the rule leg renders for the same kind`() {
        val repository = FakeAnalyticsRepository()
        repository.readings[MetricIds.VEHICLE_SPEED] = analyticsSuccess(10.0, t0.minusSeconds(2))
        val narrator = narrator(repository)

        val viaRule = narrator.answer("what is my current speed", Language.EN)!!
        val viaTool = AnalyticsQueryToolSource(narrator).answer("CURRENT_SPEED", Language.EN)

        assertEquals(viaRule.text, viaTool.text, "one wording authority for both paths")
        assertTrue(viaTool.text.contains("36"), viaTool.text)
    }

    @Test
    fun `the request's register is kept, and no register renders in English rather than guessing`() {
        val narrator = narrator()
        assertEquals(Language.ROMAN_UR, narrator.answerKind(AnalyticsQueryKind.LAST_TRIP, Language.ROMAN_UR).language)
        assertEquals(Language.UR_SCRIPT, narrator.answerKind(AnalyticsQueryKind.LAST_TRIP, Language.UR_SCRIPT).language)
        assertEquals(Language.EN, narrator.answerKind(AnalyticsQueryKind.LAST_TRIP, null).language)
    }
}
