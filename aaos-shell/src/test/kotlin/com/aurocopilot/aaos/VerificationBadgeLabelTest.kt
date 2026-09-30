package com.aurocopilot.aaos

import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.ui.UiCommandOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Sprint 16 close-out (ADR-029 D6), P2 (ADR-049): the L1 verification badge's wording contract.
 *
 * This test exists because the rule it pins was violated twice in the same change set — once
 * on the Compose badge and once on the demo's `TranscriptUiHost`. The trap is that
 * [UiCommandOutcome.VerifiedOutcome.verified] is `claimed`, and `licensesSuccessClaim` makes
 * it true for `MATCHED` **and** `CLOSE_MATCH` (`VerificationEngine.kt:98-99`), so using
 * `verified` as an unqualified-success test silently promotes a close match to a success
 * claim. ADR-017 / spec §8 forbid exactly that: `CLOSE_MATCH` must always be worded as a
 * caveat (Phase 0.3 §15.5).
 *
 * ## What P2 changed here, and why it is stronger
 *
 * The assertions used to be substring checks against English prose — `assertFalse(label.contains(
 * "VERIFIED"))`. They were checking the right rule through the wrong instrument: the strings were
 * about to become translatable, so "the word VERIFIED does not appear" would have kept passing
 * while asserting nothing about the Urdu surface, and the caveat could have been lost in
 * translation without a single test noticing.
 *
 * They now assert the RESOURCE IDENTITY: a `CLOSE_MATCH` must resolve from a different resource
 * than a `MATCHED`, and specifically must not be the success resource. That is the caveat rule
 * stated structurally, in a form that survives translation and that a wording edit cannot quietly
 * defeat.
 */
class VerificationBadgeLabelTest {

    private fun verified(
        state: VerificationState,
        target: String = "22.0",
        observed: String? = "22.0",
    ) = UiCommandOutcome.VerifiedOutcome(
        state = state,
        claimed = state == VerificationState.MATCHED || state == VerificationState.CLOSE_MATCH,
        target = target,
        observed = observed,
    )

    @Test
    fun `no command yet before any turn`() {
        assertEquals(LabelSpec(R.string.shell_verify_none), verificationBadgeLabel(null))
    }

    @Test
    fun `matched is the only state that may claim unqualified success`() {
        val spec = verificationBadgeLabel(verified(VerificationState.MATCHED))
        assertEquals(R.string.shell_verify_matched_observed, spec.id)
        // The driver must be able to see BOTH the requested and the actual value.
        assertEquals(listOf("22.0", "22.0"), spec.args)
    }

    @Test
    fun `a match with no observed value uses the single-argument form`() {
        val spec = verificationBadgeLabel(verified(VerificationState.MATCHED, observed = null))
        assertEquals(R.string.shell_verify_matched, spec.id)
        // One argument, not two-with-an-empty-second: the two-argument resource is only ever
        // reached when there really are two values, so no surface can render a dangling "· observed".
        assertEquals(listOf("22.0"), spec.args)
    }

    @Test
    fun `close match is a caveat and never an unqualified success claim`() {
        val spec = verificationBadgeLabel(
            verified(VerificationState.CLOSE_MATCH, target = "22.0", observed = "21.5"),
        )
        assertNotEquals(
            R.string.shell_verify_matched,
            spec.id,
            "CLOSE_MATCH must not resolve from the MATCHED resource (ADR-017 / spec §8)",
        )
        assertNotEquals(
            R.string.shell_verify_matched_observed,
            spec.id,
            "CLOSE_MATCH must not resolve from the MATCHED resource (ADR-017 / spec §8)",
        )
        assertEquals(R.string.shell_verify_close_observed, spec.id)
        assertEquals(listOf("22.0", "21.5"), spec.args)
    }

    @Test
    fun `a close match with no observed value is still a caveat`() {
        val spec = verificationBadgeLabel(verified(VerificationState.CLOSE_MATCH, observed = null))
        assertEquals(R.string.shell_verify_close, spec.id)
        assertEquals(listOf("22.0"), spec.args)
    }

    @Test
    fun `a non-matching verification names its state and claims nothing`() {
        val spec = verificationBadgeLabel(verified(VerificationState.MISMATCH, observed = "19.0"))
        assertEquals(R.string.shell_verify_failed, spec.id)
        assertEquals(listOf("MISMATCH"), spec.args, "the state is named verbatim, never paraphrased")
    }

    @Test
    fun `every non-verified outcome has its own closed-set resource`() {
        assertEquals(
            R.string.shell_verify_unverified,
            verificationBadgeLabel(UiCommandOutcome.UnverifiedOutcome).id,
        )
        assertEquals(
            R.string.shell_verify_denied,
            verificationBadgeLabel(UiCommandOutcome.DeniedOutcome(reason = null)).id,
        )
        assertEquals(
            R.string.shell_verify_confirmation,
            verificationBadgeLabel(UiCommandOutcome.ConfirmationOutcome).id,
        )
        assertEquals(
            R.string.shell_verify_refused,
            verificationBadgeLabel(UiCommandOutcome.RefusedOutcome).id,
        )
    }

    @Test
    fun `a read reports the observed value and claims nothing`() {
        val spec = verificationBadgeLabel(
            UiCommandOutcome.ReadOutcome(propertyId = "vehicle-state", observed = "22.0"),
        )
        assertEquals(R.string.shell_verify_read, spec.id)
        assertEquals(listOf("22.0"), spec.args)
    }

    /**
     * P2's mechanical half: the ids a label can resolve from must be DISTINCT where the states
     * are distinct. A copy-pasted `when` branch that pointed two states at one resource would
     * compile, pass every assertion above that happened to look at only one of them, and quietly
     * erase a distinction the chain exists to preserve.
     */
    @Test
    fun `distinct states resolve from distinct resources`() {
        val ids = listOf(
            verificationBadgeLabel(null).id,
            verificationBadgeLabel(verified(VerificationState.MATCHED)).id,
            verificationBadgeLabel(verified(VerificationState.CLOSE_MATCH)).id,
            verificationBadgeLabel(UiCommandOutcome.UnverifiedOutcome).id,
            verificationBadgeLabel(UiCommandOutcome.DeniedOutcome(reason = null)).id,
            verificationBadgeLabel(UiCommandOutcome.ConfirmationOutcome).id,
            verificationBadgeLabel(UiCommandOutcome.RefusedOutcome).id,
        )
        assertEquals(ids.size, ids.distinct().size, "each state needs its own resource: $ids")
        assertTrue(ids.none { it == 0 }, "every id must be a real resource, never 0")
    }

    /**
     * ADR-067: the denial is the one arm whose wording depends on WHY, and the three whys are the
     * three different fixes (driver / packaging / undetermined).
     *
     * Both halves are asserted, because either alone is passable by a wrong `when`: distinctness
     * survives a SWAPPED pair of branches ("not granted" wearing the privileged wording is still
     * distinct from the privileged one's), and the explicit mapping is what catches the swap. The
     * resources are named per member rather than derived, so this is the mapping stated once, in
     * the direction the driver reads.
     */
    @Test
    fun `each denial reason has its own badge wording`() {
        val badge = { reason: DenyReason? ->
            verificationBadgeLabel(UiCommandOutcome.DeniedOutcome(reason = reason)).id
        }

        assertEquals(R.string.shell_verify_denied_permission_not_granted, badge(DenyReason.PERMISSION_NOT_GRANTED))
        assertEquals(R.string.shell_verify_denied_privileged_install, badge(DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL))
        assertEquals(R.string.shell_verify_denied_state_unknown, badge(DenyReason.PERMISSION_STATE_UNKNOWN))

        // The unclassified refusal (capability / validation) keeps the generic wording — it never
        // was a grantability question, so no member of the taxonomy may be borrowed for it.
        assertEquals(R.string.shell_verify_denied, badge(null))

        val ids = DenyReason.entries.map { badge(it) }
        assertEquals(DenyReason.entries.size, ids.distinct().size, "each reason needs its own resource: $ids")
        assertTrue(
            ids.none { it == R.string.shell_verify_denied },
            "a named reason must never fall back to the generic denial wording (ADR-067)",
        )
    }
}
