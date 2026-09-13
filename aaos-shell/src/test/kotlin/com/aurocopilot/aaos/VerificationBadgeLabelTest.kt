package com.aurocopilot.aaos

import com.aurocopilot.domain.VerificationState
import com.aurocopilot.ui.UiCommandOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sprint 16 close-out (ADR-029 D6): the L1 verification badge's wording contract.
 *
 * This test exists because the rule it pins was violated twice in the same change set — once
 * on the Compose badge and once on the demo's `TranscriptUiHost`. The trap is that
 * [UiCommandOutcome.VerifiedOutcome.verified] is `claimed`, and `licensesSuccessClaim` makes
 * it true for `MATCHED` **and** `CLOSE_MATCH` (`VerificationEngine.kt:98-99`), so using
 * `verified` as an unqualified-success test silently promotes a close match to a success
 * claim. ADR-017 / spec §8 forbid exactly that: `CLOSE_MATCH` must always be worded as a
 * caveat (Phase 0.3 §15.5).
 *
 * The `CLOSE_MATCH` cases below assert the NEGATIVE — that the word VERIFIED never appears —
 * because that is the failure mode, not the presence of any particular phrasing.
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
        assertEquals("no command yet", verificationBadgeLabel(null))
    }

    @Test
    fun `matched is the only state that may claim unqualified success`() {
        val label = verificationBadgeLabel(verified(VerificationState.MATCHED))
        assertTrue(label.startsWith("VERIFIED"), "MATCHED licenses unqualified success: $label")
        assertTrue(label.contains("22.0"), "the target is shown: $label")
    }

    @Test
    fun `close match is a caveat and never an unqualified success claim`() {
        val label = verificationBadgeLabel(
            verified(VerificationState.CLOSE_MATCH, target = "22.0", observed = "21.5"),
        )
        assertFalse(
            label.contains("VERIFIED"),
            "CLOSE_MATCH must never render as unqualified VERIFIED (ADR-017) — got: $label",
        )
        assertTrue(label.contains("CLOSE MATCH"), "the caveat is named: $label")
        assertTrue(label.contains("close, not exact"), "the caveat is explicit: $label")
        // The driver must be able to see BOTH the requested and the actual value.
        assertTrue(label.contains("22.0"), "the requested target is shown: $label")
        assertTrue(label.contains("21.5"), "the observed value is shown: $label")
    }

    @Test
    fun `close match with no observed value still reads as a caveat`() {
        val label = verificationBadgeLabel(
            verified(VerificationState.CLOSE_MATCH, observed = null),
        )
        assertFalse(label.contains("VERIFIED"), "still a caveat without an observed value: $label")
        assertTrue(label.contains("CLOSE MATCH"), label)
    }

    @Test
    fun `non-licensing verified states report the state and claim nothing`() {
        for (state in listOf(
            VerificationState.MISMATCH,
            VerificationState.TIMEOUT,
            VerificationState.STALE,
            VerificationState.UNKNOWN,
            VerificationState.PENDING,
            VerificationState.OBSERVING,
        )) {
            val label = verificationBadgeLabel(verified(state))
            assertFalse(label.contains("VERIFIED"), "$state must not claim success: $label")
            assertTrue(label.contains(state.name), "$state is surfaced, not hidden: $label")
        }
    }

    @Test
    fun `non-verified outcomes keep their own closed vocabulary`() {
        assertEquals("UNVERIFIED", verificationBadgeLabel(UiCommandOutcome.UnverifiedOutcome))
        assertEquals("DENIED", verificationBadgeLabel(UiCommandOutcome.DeniedOutcome))
        assertEquals(
            "CONFIRMATION REQUIRED",
            verificationBadgeLabel(UiCommandOutcome.ConfirmationOutcome),
        )
        assertEquals("REFUSED", verificationBadgeLabel(UiCommandOutcome.RefusedOutcome))
        assertEquals(
            "READ — 21.5",
            verificationBadgeLabel(UiCommandOutcome.ReadOutcome("vehicle-state", "21.5")),
        )
    }
}
