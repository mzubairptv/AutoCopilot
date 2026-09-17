package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.ui.UiStateMapper
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertIs

/**
 * Rung 21's remaining half (ADR-037): the §13.2 confirmation loop at the COMPOSED rung, driven the
 * way the shell's accept/deny control drives it.
 *
 * The control is an affordance, not an approval channel, and this test is what makes that
 * checkable rather than merely asserted:
 *
 *  - the turn that needs confirmation produces a pending token on the turn outcome, and the L1
 *    mapper surfaces a prompt for it (tool + arguments, no token);
 *  - answering `yes` goes through `processConfirmation` — the one §13.2 authority — and the
 *    re-drive yields a VERIFIED result, i.e. the loop closes with a verification, not with an
 *    acknowledgement;
 *  - answering `no` acknowledges and executes nothing;
 *  - the prompt is gone from the state afterwards, because the token was consumed rather than
 *    held.
 */
class ConfirmationLoopWiringTest {

    private val clock = { Instant.parse("2026-09-21T00:00:00Z") }

    /** COMFORT overridden to need confirmation — the same seam the §13.2 tests use. */
    private fun graph() = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = clock,
        policyConfiguration = PolicyConfiguration(
            confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
        ),
    )

    private val mapper = UiStateMapper()

    private fun promptOf(outcome: com.aurocopilot.agent.conversation.CommandTurnOutcome) =
        mapper.map(
            turns = emptyList(),
            lastResult = outcome.result,
            pendingConfirmation = outcome.pendingConfirmation,
        ).confirmation

    @Test
    fun `a comfort command asks for confirmation and the surface shows what is being confirmed`() {
        val g = graph()
        val session = g.textTurns.openSession()

        val asked = g.textTurns.process(session, "set the temperature to 24", Language.EN)

        assertIs<CommandResult.ConfirmationRequired>(asked.result, "the chain must gate, not execute")
        val pending = assertNotNull(asked.pendingConfirmation, "the token rides the turn outcome")

        val prompt = assertNotNull(promptOf(asked), "the L1 surface must be able to ASK")
        assertEquals(pending.toolName, prompt.toolName)
        assertEquals(pending.argumentsSummary, prompt.argumentsSummary)
    }

    @Test
    fun `answering yes re-drives the chain to a verified result`() {
        val g = graph()
        val session = g.textTurns.openSession()
        val asked = g.textTurns.process(session, "set the temperature to 24", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        val confirmed = g.textTurns.processConfirmation(session, "yes", pending, Language.EN)

        // The loop must close with VERIFICATION, not with an acknowledgement — the whole point of
        // routing the button through the §13.2 authority rather than executing directly.
        val verified = assertIs<CommandResult.Verified>(confirmed.result, "a confirmed command runs the full chain")
        assertEquals(com.aurocopilot.domain.VerificationState.MATCHED, verified.record.state)
        assertNull(confirmed.pendingConfirmation, "the token was consumed")
        assertNull(promptOf(confirmed), "and the affordance is gone with it")
    }

    @Test
    fun `answering no acknowledges and executes nothing`() {
        val g = graph()
        val session = g.textTurns.openSession()
        val asked = g.textTurns.process(session, "set the temperature to 24", Language.EN)
        val pending = assertNotNull(asked.pendingConfirmation)

        val denied = g.textTurns.processConfirmation(session, "no", pending, Language.EN)

        assertNull(denied.result, "a denied confirmation must not reach the executor")
        assertNull(denied.pendingConfirmation)
        assertNull(promptOf(denied))
    }

    @Test
    fun `the confirmation turn is recorded like any other turn`() {
        val g = AuroCopilotGraph(
            modelScript = DemoSlmScripts.standard(),
            clock = clock,
            policyConfiguration = PolicyConfiguration(
                confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
            ),
        )
        val session = g.textTurns.openSession()
        val asked = g.textTurns.process(session, "set the temperature to 24", Language.EN)
        assertEquals(2, g.conversationStore.turnsForSession(session).size)

        g.textTurns.processConfirmation(session, "yes", assertNotNull(asked.pendingConfirmation), Language.EN)

        // The answer is a turn too: the user's word and the reply, appended by the same recorder.
        assertEquals(4, g.conversationStore.turnsForSession(session).size)
    }
}
