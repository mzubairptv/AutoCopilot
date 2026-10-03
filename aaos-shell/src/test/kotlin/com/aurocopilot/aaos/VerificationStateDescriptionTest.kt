package com.aurocopilot.aaos

import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.ui.UiCommandOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * P3 (ADR-050): the SPOKEN half of the surface — the verification badge's state description and
 * the §20 switches' labels.
 *
 * The badge rule is the one worth stating twice. ADR-017 / spec §8 say only `MATCHED` may wear
 * unqualified success wording, and the visible badge enforces it by resolving `CLOSE_MATCH` from a
 * different resource. The state description is a SECOND surface with the same obligation: a screen
 * reader announcing "verified" for a close match would promote a caveat to a success claim in
 * exactly the way the visible-text rule exists to prevent — and it would do it for the drivers
 * least able to cross-check the numbers themselves.
 *
 * So these assertions mirror [VerificationBadgeLabelTest] deliberately. Two surfaces, one rule,
 * and the duplication is the point: a shared helper would make the two impossible to diverge, but
 * it would also make it impossible to tell from the tests that either surface was checked.
 */
class VerificationStateDescriptionTest {

    private fun verified(
        state: VerificationState,
        observed: String? = "22.0",
    ) = UiCommandOutcome.VerifiedOutcome(
        state = state,
        claimed = state == VerificationState.MATCHED || state == VerificationState.CLOSE_MATCH,
        target = "22.0",
        observed = observed,
    )

    @Test
    fun `no command yet before any turn`() {
        assertEquals(
            LabelSpec(R.string.shell_a11y_state_none),
            verificationStateDescription(null),
        )
    }

    @Test
    fun `a matched verification is the only state described as verified`() {
        assertEquals(
            R.string.shell_a11y_state_verified,
            verificationStateDescription(verified(VerificationState.MATCHED)).id,
        )
    }

    /**
     * The rule this file exists for, in spoken form: a close match must not be announced as
     * "verified".
     */
    @Test
    fun `a close match is described as a caveat and never as verified`() {
        val id = verificationStateDescription(verified(VerificationState.CLOSE_MATCH)).id
        assertNotEquals(
            R.string.shell_a11y_state_verified,
            id,
            "a close match must not be announced as verified (ADR-017 / spec §8)",
        )
        assertEquals(R.string.shell_a11y_state_caveat, id)
    }

    @Test
    fun `a failed verification is described as failed`() {
        assertEquals(
            R.string.shell_a11y_state_failed,
            verificationStateDescription(verified(VerificationState.MISMATCH)).id,
        )
        assertEquals(
            R.string.shell_a11y_state_failed,
            verificationStateDescription(verified(VerificationState.TIMEOUT)).id,
        )
    }

    @Test
    fun `every non-verified outcome has its own spoken state`() {
        assertEquals(
            R.string.shell_a11y_state_unverified,
            verificationStateDescription(UiCommandOutcome.UnverifiedOutcome).id,
        )
        assertEquals(
            R.string.shell_a11y_state_denied,
            verificationStateDescription(UiCommandOutcome.DeniedOutcome(reason = null)).id,
        )
        assertEquals(
            R.string.shell_a11y_state_confirmation,
            verificationStateDescription(UiCommandOutcome.ConfirmationOutcome).id,
        )
        assertEquals(
            R.string.shell_a11y_state_refused,
            verificationStateDescription(UiCommandOutcome.RefusedOutcome).id,
        )
        assertEquals(
            R.string.shell_a11y_state_read,
            verificationStateDescription(
                UiCommandOutcome.ReadOutcome(propertyId = "vehicle-state", observed = "22.0"),
            ).id,
        )
    }

    @Test
    fun `the spoken states are distinct and the two caveat surfaces agree`() {
        val ids = listOf(
            verificationStateDescription(null).id,
            verificationStateDescription(verified(VerificationState.MATCHED)).id,
            verificationStateDescription(verified(VerificationState.CLOSE_MATCH)).id,
            verificationStateDescription(UiCommandOutcome.UnverifiedOutcome).id,
            verificationStateDescription(UiCommandOutcome.DeniedOutcome(reason = null)).id,
            verificationStateDescription(UiCommandOutcome.ConfirmationOutcome).id,
            verificationStateDescription(UiCommandOutcome.RefusedOutcome).id,
        )
        assertEquals(ids.size, ids.distinct().size, "each state needs its own spoken phrase: $ids")

        // The visible badge and the spoken state must classify the same way: the visible one is
        // the caveat resource exactly when the spoken one is.
        val closeVisible = verificationBadgeLabel(verified(VerificationState.CLOSE_MATCH)).id
        val matchVisible = verificationBadgeLabel(verified(VerificationState.MATCHED)).id
        assertNotEquals(matchVisible, closeVisible)
        assertNotEquals(
            verificationStateDescription(verified(VerificationState.MATCHED)).id,
            verificationStateDescription(verified(VerificationState.CLOSE_MATCH)).id,
        )
    }

    /**
     * ADR-067, spoken half: the listener must hear WHICH denial this is, and the three whys must
     * not be able to borrow each other's phrase.
     *
     * Same two-part assertion as the visible badge ([VerificationBadgeLabelTest]): the per-member
     * mapping stated explicitly (a swap compiles and is otherwise invisible) plus distinctness, and
     * the named reasons are forbidden from resolving from the generic phrase — a screen-reader user
     * told only "denied by policy" for a state that could not be determined has been told the wrong
     * thing, since that wording implies a policy that decided against them.
     */
    @Test
    fun `each denial reason has its own spoken wording`() {
        val spoken = { reason: DenyReason? ->
            verificationStateDescription(UiCommandOutcome.DeniedOutcome(reason = reason)).id
        }

        assertEquals(
            R.string.shell_a11y_state_denied_permission_not_granted,
            spoken(DenyReason.PERMISSION_NOT_GRANTED),
        )
        assertEquals(
            R.string.shell_a11y_state_denied_privileged_install,
            spoken(DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL),
        )
        assertEquals(
            R.string.shell_a11y_state_denied_state_unknown,
            spoken(DenyReason.PERMISSION_STATE_UNKNOWN),
        )
        assertEquals(R.string.shell_a11y_state_denied, spoken(null))

        val ids = DenyReason.entries.map { spoken(it) }
        assertEquals(DenyReason.entries.size, ids.distinct().size, "each reason needs its own phrase: $ids")
        assertTrue(
            ids.none { it == R.string.shell_a11y_state_denied },
            "a named reason must never be spoken as the generic denial (ADR-067)",
        )
    }

    // ---------------------------------------------------------------- the §20 switches

    @Test
    fun `every scope has a spoken label naming the action`() {
        val ids = MemoryStoreId.entries.map { scopeA11yLabel(it).id }
        assertEquals(
            MemoryStoreId.entries.size,
            ids.distinct().size,
            "an unlabelled switch is unusable by a screen reader: $ids",
        )
    }

    /**
     * P3 (ADR-050): the memory surface's open/close control says which way it goes.
     *
     * The visible word is a constant noun ("Memory") and never one of these, so a driver who
     * cannot see the card's state still hears the action it performs.
     */
    @Test
    fun `the memory toggle speaks the action of the state it is in`() {
        assertEquals(R.string.shell_a11y_memory_show, memoryToggleA11yLabel(expanded = false).id)
        assertEquals(R.string.shell_a11y_memory_hide, memoryToggleA11yLabel(expanded = true).id)
        assertNotEquals(
            R.string.shell_memory_toggle,
            memoryToggleA11yLabel(expanded = false).id,
        )
        assertNotEquals(
            R.string.shell_memory_toggle,
            memoryToggleA11yLabel(expanded = true).id,
        )
    }

    /**
     * Sprint 30: the analytics dashboard's open/close control, as a SPOKEN label.
     *
     * Same discipline as the memory toggle test — the visible word is a constant noun
     * ("Analytics") while the spoken label names the action ("show"/"hide").
     */
    @Test
    fun `the analytics toggle speaks the action of the state it is in`() {
        assertEquals(R.string.shell_a11y_analytics_show, analyticsToggleA11yLabel(expanded = false).id)
        assertEquals(R.string.shell_a11y_analytics_hide, analyticsToggleA11yLabel(expanded = true).id)
        assertNotEquals(
            R.string.shell_analytics_toggle,
            analyticsToggleA11yLabel(expanded = false).id,
        )
        assertNotEquals(
            R.string.shell_analytics_toggle,
            analyticsToggleA11yLabel(expanded = true).id,
        )
    }

    @Test
    fun `the spoken scope label is not the visible one`() {
        // The visible name is a noun ("Conversation memory"); the spoken label is the action the
        // control performs. If they were the same resource, one of the two jobs would be done badly.
        assertNotEquals(
            scopeLabel(MemoryStoreId.CONVERSATION).id,
            scopeA11yLabel(MemoryStoreId.CONVERSATION).id,
        )
    }
}
