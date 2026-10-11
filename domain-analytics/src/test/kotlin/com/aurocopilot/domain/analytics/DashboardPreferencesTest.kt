package com.aurocopilot.domain.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Favourites rung: pins toggle, keep their order, cap at six, and never duplicate. */
class DashboardPreferencesTest {

    @Test
    fun `toggling pins in order and unpins`() {
        val p = DashboardPreferences().toggled("A")!!.toggled("B")!!
        assertEquals(listOf("A", "B"), p.pinnedMetricIds)
        assertEquals(listOf("B"), p.toggled("A")!!.pinnedMetricIds)
    }

    @Test
    fun `a seventh pin is refused, not silently dropped`() {
        val six = DashboardPreferences((1..6).map { "M$it" })
        assertNull(six.toggled("M7"))
        assertEquals(5, six.toggled("M1")!!.pinnedMetricIds.size, "unpinning still works at the cap")
    }

    @Test
    fun `invalid pin lists are rejected`() {
        assertFailsWith<IllegalArgumentException> { DashboardPreferences(listOf("A", "A")) }
        assertFailsWith<IllegalArgumentException> { DashboardPreferences((1..7).map { "M$it" }) }
        assertFailsWith<IllegalArgumentException> { DashboardPreferences(listOf(" ")) }
    }
}
