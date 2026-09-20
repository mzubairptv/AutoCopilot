package com.aurocopilot.aaos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P1 (ADR-048): the microphone runtime-permission gate's contract, as a JVM-testable pure
 * mapping.
 *
 * The reason this is a test and not a review: the platform answers
 * `shouldShowRequestPermissionRationale == false` in TWO different situations — before the first
 * request, and after a "don't ask again" denial — and the two demand OPPOSITE behaviour. The
 * first must ask; the second must not, because a request there shows no dialog at all and
 * returns denied immediately, forever, which is a control that looks like it should work and
 * cannot. Collapsing the two is the defect; [hasRequested] is the only input that separates
 * them, and the assertions below pin that separation rather than the prose around it.
 *
 * The label assertions deliberately check SHAPE (null / non-null / distinct), not English
 * wording. P2 (ADR-049) moves these labels to resource-backed specs so the chrome can render
 * them bilingually, and a test that pinned the English prose would have to be rewritten to
 * notice that — while a test that pins the DISTINCTIONS survives it.
 */
class MicPermissionLabelTest {

    // ---------------------------------------------------------------- micPermissionState

    @Test
    fun `a grant is GRANTED regardless of the other two inputs`() {
        // The platform keeps reporting a stale rationale value in some grant paths, so the
        // grant must not be reachable-only-when-the-others-agree.
        for (showRationale in listOf(true, false)) {
            for (hasRequested in listOf(true, false)) {
                assertEquals(
                    MicPermissionState.GRANTED,
                    micPermissionState(granted = true, showRationale = showRationale, hasRequested = hasRequested),
                    "granted=true showRationale=$showRationale hasRequested=$hasRequested",
                )
            }
        }
    }

    @Test
    fun `not granted with no prior request is NOT_YET_ASKED`() {
        assertEquals(
            MicPermissionState.NOT_YET_ASKED,
            micPermissionState(granted = false, showRationale = false, hasRequested = false),
        )
    }

    @Test
    fun `not granted after a request the platform will re-ask about is DENIABLE`() {
        assertEquals(
            MicPermissionState.DENIABLE,
            micPermissionState(granted = false, showRationale = true, hasRequested = true),
        )
    }

    /**
     * The assertion this file exists for: the SAME `showRationale == false` that means
     * "never asked" also means "blocked forever", and the two must not resolve to one state.
     */
    @Test
    fun `the two false-rationale cases do not collapse into one state`() {
        val neverAsked = micPermissionState(granted = false, showRationale = false, hasRequested = false)
        val blocked = micPermissionState(granted = false, showRationale = false, hasRequested = true)

        assertEquals(MicPermissionState.NOT_YET_ASKED, neverAsked)
        assertEquals(MicPermissionState.PERMANENTLY_DENIED, blocked)
        assertNotEquals(
            neverAsked,
            blocked,
            "the platform reports the same rationale for both; only hasRequested separates them",
        )
    }

    // ---------------------------------------------------------------- micShouldRequest

    @Test
    fun `a request is launched exactly when one can still show a dialog`() {
        assertTrue(micShouldRequest(MicPermissionState.NOT_YET_ASKED), "the first press must ask")
        assertTrue(micShouldRequest(MicPermissionState.DENIABLE), "a re-request still shows a dialog")
    }

    @Test
    fun `no request is launched when granted or permanently denied`() {
        assertFalse(
            micShouldRequest(MicPermissionState.GRANTED),
            "there is nothing to ask for; the press is a capture",
        )
        // The important one: a request here returns denied with NO dialog, so offering it is an
        // unescapable loop the driver cannot get out of.
        assertFalse(
            micShouldRequest(MicPermissionState.PERMANENTLY_DENIED),
            "a request that can never show a dialog must not be offered",
        )
    }

    // ---------------------------------------------------------------- micStatusLabel

    @Test
    fun `nothing is stated while the microphone is fine or untouched`() {
        assertNull(micStatusLabel(MicPermissionState.GRANTED), "a working mic needs no status line")
        assertNull(
            micStatusLabel(MicPermissionState.NOT_YET_ASKED),
            "before the first press nothing has gone wrong; the press surfaces the question",
        )
    }

    @Test
    fun `a denial is stated and the two denial kinds are different facts`() {
        val deniable = micStatusLabel(MicPermissionState.DENIABLE)
        val blocked = micStatusLabel(MicPermissionState.PERMANENTLY_DENIED)

        assertNotNull(deniable)
        assertNotNull(blocked)
        assertEquals(R.string.shell_mic_permission_denied, deniable.id)
        assertEquals(R.string.shell_mic_permission_blocked, blocked.id)
        assertNotEquals(
            deniable,
            blocked,
            "re-requestable and blocked-forever are different situations and different wording",
        )
    }

    // ---------------------------------------------------------------- micActionLabel

    @Test
    fun `no affordance exists when no action can change the state`() {
        assertNull(micActionLabel(MicPermissionState.GRANTED))
        assertNull(
            micActionLabel(MicPermissionState.NOT_YET_ASKED),
            "the press itself is the ask; a button beside it would be a second way to do one thing",
        )
    }

    /**
     * The two non-null actions are DIFFERENT ACTIONS, not two wordings of one: a re-request
     * shows the platform dialog, and a settings route is the only thing that can move a
     * permanently denied permission. A single "Fix microphone" button would have to guess.
     */
    @Test
    fun `the two denial kinds offer different actions`() {
        val reRequest = micActionLabel(MicPermissionState.DENIABLE)
        val settings = micActionLabel(MicPermissionState.PERMANENTLY_DENIED)

        assertNotNull(reRequest)
        assertNotNull(settings)
        assertEquals(R.string.shell_mic_action_allow, reRequest.id)
        assertEquals(R.string.shell_mic_action_settings, settings.id)
        assertNotEquals(reRequest, settings)
    }

    // ---------------------------------------------------------------- micPressAction

    /**
     * The gate, exhaustively. `CAPTURE` is the only action that reaches the recorder, so this is
     * the direct statement of the DoD line "the not-granted path must not call the capture" —
     * asserted as a property of the mapping rather than inferred from a capture's aftermath.
     */
    @Test
    fun `only a grant may dispatch a capture`() {
        assertEquals(MicPressAction.CAPTURE, micPressAction(MicPermissionState.GRANTED))
        for (state in MicPermissionState.entries.filter { it != MicPermissionState.GRANTED }) {
            assertNotEquals(
                MicPressAction.CAPTURE,
                micPressAction(state),
                "$state must not dispatch a capture — an ungranted capture is the permanent refusal",
            )
        }
    }

    @Test
    fun `an ungranted press asks, and a blocked one goes to settings`() {
        assertEquals(MicPressAction.REQUEST, micPressAction(MicPermissionState.NOT_YET_ASKED))
        assertEquals(MicPressAction.REQUEST, micPressAction(MicPermissionState.DENIABLE))
        // The state where a request would be a dialog-less no-op: the press must not take the
        // request branch, because that is the loop the driver cannot escape.
        assertEquals(MicPressAction.OPEN_SETTINGS, micPressAction(MicPermissionState.PERMANENTLY_DENIED))
    }

    // ---------------------------------------------------------------- completeness

    /**
     * A closed set that gains a member must not silently fall through a mapping. The `when`
     * expressions are exhaustive at compile time, so this guards the OTHER direction: a new
     * state added to the enum with a copy-pasted branch would compile and be wrong, and this
     * forces a deliberate answer for each mapping.
     */
    @Test
    fun `every state is answered by every mapping`() {
        assertEquals(4, MicPermissionState.entries.size, "the set is closed at four")
        for (state in MicPermissionState.entries) {
            micShouldRequest(state) // must not throw: no branch may be missing
            micPressAction(state)
            micStatusLabel(state)
            micActionLabel(state)
        }
    }
}
