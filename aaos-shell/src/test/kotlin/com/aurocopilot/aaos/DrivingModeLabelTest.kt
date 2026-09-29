package com.aurocopilot.aaos

import com.aurocopilot.domain.UxMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Port-ladder rung 2 (ADR-064): the driving-mode badge's wording contract.
 *
 * Asserted by RESOURCE IDENTITY rather than prose, which is the P2 (ADR-049) instrument and the
 * stronger one here for the same reason: the rule under test is that the three modes are three
 * different strings, and an identity assertion survives translation while a substring check on
 * English would keep passing on an untranslated Urdu surface.
 *
 * The rule matters in exactly one direction. `UNKNOWN` is the fail-closed mode — it locks the input
 * the way `DRIVING` does — so if its badge could resolve from `PARKED`'s resource, a driver would
 * read "PARKED" on a moving car and attribute the missing input to a fault. Making the two
 * resources distinct is what makes that unexpressible rather than merely unlikely.
 *
 * The device sibling (`DrivingModeSurfaceDeviceTest`) proves the other half: that these labels are
 * actually ATTACHED to a node (a computed `LabelSpec` dropped on the floor compiles and passes
 * every assertion in this file).
 */
class DrivingModeLabelTest {

    @Test
    fun `the three modes render three different badges`() {
        val driving = drivingModeLabel(UxMode.DRIVING)
        val parked = drivingModeLabel(UxMode.PARKED)
        val unknown = drivingModeLabel(UxMode.UNKNOWN)

        assertNotEquals(parked.id, driving.id)
        assertNotEquals(parked.id, unknown.id, "UNKNOWN must not wear the parked wording")
        assertNotEquals(driving.id, unknown.id, "an unmeasured mode is not the measured one")
    }

    @Test
    fun `the spoken descriptions are three different resources as well`() {
        // ADR-050 D3: the spoken surface is a SECOND asserted surface, not the visible text again
        // — a screen reader needs the consequence (what is unavailable), which the badge's two-word
        // state name does not state.
        val driving = drivingModeStateDescription(UxMode.DRIVING)
        val parked = drivingModeStateDescription(UxMode.PARKED)
        val unknown = drivingModeStateDescription(UxMode.UNKNOWN)

        assertNotEquals(parked.id, unknown.id, "the spoken UNKNOWN must not resolve from PARKED")
        assertNotEquals(parked.id, driving.id)
        assertNotEquals(driving.id, unknown.id)
    }

    @Test
    fun `every mode is covered - a new member cannot fall through to a default badge`() {
        // The mapping's `when` has no `else`, so a new UxMode is a COMPILE error; this pins the
        // same fact for the case where someone adds one anyway.
        val labels = UxMode.entries.map { drivingModeLabel(it).id }
        val descriptions = UxMode.entries.map { drivingModeStateDescription(it).id }
        assertEquals(UxMode.entries.size, labels.toSet().size)
        assertEquals(UxMode.entries.size, descriptions.toSet().size)
    }
}
