package com.aurocopilot.aaos

import com.aurocopilot.domain.VerificationState
import com.aurocopilot.ui.UiCommandOutcome
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ADR-090 (guardian): the badge's colour meaning, pinned per outcome (ADR-049 D5) — verified only for
 * a claiming record, caveat for CLOSE_MATCH and the qualified states, failure for denials, refusals
 * and a non-claiming record, and no verdict at all for a read.
 */
class VerificationBadgeToneTest {

    private fun verified(state: VerificationState, claimed: Boolean) =
        UiCommandOutcome.VerifiedOutcome(state = state, claimed = claimed, target = "22", observed = "22")

    @Test
    fun `only a claiming MATCHED record wears the verified tone`() {
        assertEquals(BadgeTone.VERIFIED, verificationBadgeTone(verified(VerificationState.MATCHED, claimed = true)))
        assertEquals(BadgeTone.CAVEAT, verificationBadgeTone(verified(VerificationState.CLOSE_MATCH, claimed = true)))
        assertEquals(BadgeTone.FAILURE, verificationBadgeTone(verified(VerificationState.MISMATCH, claimed = false)))
    }

    @Test
    fun `waiting for the driver and executed-unconfirmed are qualified, not failures`() {
        assertEquals(BadgeTone.CAVEAT, verificationBadgeTone(UiCommandOutcome.ConfirmationOutcome))
        assertEquals(BadgeTone.CAVEAT, verificationBadgeTone(UiCommandOutcome.UnverifiedOutcome))
    }

    @Test
    fun `denials and refusals are failures, a read is no verdict, nothing is nothing`() {
        assertEquals(BadgeTone.FAILURE, verificationBadgeTone(UiCommandOutcome.DeniedOutcome(reason = null)))
        assertEquals(BadgeTone.FAILURE, verificationBadgeTone(UiCommandOutcome.RefusedOutcome))
        assertEquals(BadgeTone.NEUTRAL, verificationBadgeTone(UiCommandOutcome.ReadOutcome(propertyId = "HVAC_TEMPERATURE_CONTROL", observed = "22")))
        assertEquals(BadgeTone.NONE, verificationBadgeTone(null))
    }
}
