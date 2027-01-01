package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PolicyConfiguration
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.VoiceSessionException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * P8 (ADR-057): the §13.2 answer path for a confirmation raised by a SPOKEN turn, at the
 * composed rung — the voice session rides the graph's REAL turn chain (delegate = the
 * production `CommandTurnProcessor`), so the pending token a spoken turn raises is the same
 * registry-held token the text path answers. Lives in `:app` because the graph (and thus the
 * composed voice session) is only nameable here — `:voice` cannot see `:app`, by design.
 *
 * The rules pinned here:
 *  1. **An answer with no pending is REFUSED** — a "yes" submitted with nothing pending must
 *     never execute anything (fail closed).
 *  2. **A spoken confirmation-pending turn mirrors its pending on the session** — the REAL
 *     token stays in the session for the answer path; the `:ui` seam exposes only the
 *     display-only facts (tool + argument summary + register), never the token.
 *  3. **The answer drives the REAL authority** — `processConfirmation` against the held
 *     token; a confirmed command closes with a verification, and the mirror clears (the
 *     token was consumed, so a second "yes" hits the fail-closed refusal).
 *  4. **A turn with nothing to confirm leaves no pending behind** — the mirror is a mirror,
 *     not a latch.
 */
class VoiceConfirmationAnswerTest {

    private val clock = { Instant.parse("2026-09-21T00:00:00Z") }

    /** COMFORT overridden to need confirmation — the §13.2 seam the composed tests use. */
    private fun graph() = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        clock = clock,
        policyConfiguration = PolicyConfiguration(
            confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
        ),
    )

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    @Test
    fun `an answer with no pending confirmation is refused`() = runBlocking {
        val g = graph()
        val session = g.voiceSession

        val failure = assertFailsWith<VoiceSessionException> {
            session.answerPendingConfirmation("yes", Language.EN)
        }

        assertTrue(failure.message!!.contains("no pending confirmation is held"))
    }

    @Test
    fun `a spoken confirmation-pending turn mirrors its pending for the answer path`() {
        runBlocking {
            val g = graph()
            val session = g.voiceSession

            val result = session.interaction(
                listOf(silenceChunk(), textChunk("set the temperature to 24")),
            )

            val speaking = assertIs<InteractionResult.Speaking>(result)
            // The spoken turn gated instead of executing: the pending is mirrored on the session,
            // where the answer path (and only the answer path) can reach it.
            assertEquals("set_hvac_temperature", session.lastPendingConfirmation?.toolName)
            assertEquals("set the temperature to 24", speaking.transcript.text)
            assertNotNull(session.lastPendingLanguage)
        }
    }

    @Test
    fun `the answer word drives the real confirmation authority to a verified close`() {
        runBlocking {
            val g = graph()
            val session = g.voiceSession

            session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 24")))
            val pending = assertNotNull(session.lastPendingConfirmation, "the spoken turn must gate")

            val outcome = session.answerPendingConfirmation("yes", Language.EN)

            // The re-drive ran the full chain and the token was consumed: the mirror cleared, and
            // a second answer hits the fail-closed refusal.
            assertTrue(outcome.response.text.isNotEmpty())
            assertNull(outcome.pendingConfirmation)
            assertNull(session.lastPendingConfirmation)
            assertNull(session.lastPendingLanguage)
            assertFailsWith<VoiceSessionException> {
                session.answerPendingConfirmation("yes", Language.EN)
            }
        }
    }

    /** ADR-166: the screen shows a spoken command's verification, so the seam must hand the executor's own result over. */
    @Test
    fun `the answer to a spoken command carries the executor's result to the screen`() {
        runBlocking {
            val g = graph()
            g.voiceSession.interaction(listOf(silenceChunk(), textChunk("set the temperature to 24")))
            assertIs<com.aurocopilot.tooling.CommandResult.ConfirmationRequired>(g.voiceSession.lastTurnOutcome?.result)
            g.voiceSession.awaitSpeechEnd()

            val answer = g.voiceAnswerConfirmation("yes", Language.EN)
            assertIs<com.aurocopilot.tooling.CommandResult.Verified>(answer.result)
        }
    }

    @Test
    fun `a spoken turn with nothing to confirm leaves no pending behind`() = runBlocking {
        val g = graph()
        val session = g.voiceSession

        val result = session.interaction(
            listOf(silenceChunk(), textChunk("what is the hvac state")),
        )

        assertIs<InteractionResult.Speaking>(result)
        assertNull(session.lastPendingConfirmation)
        assertNull(session.lastPendingLanguage)
    }

    private companion object {
        // (ids left injectable for future deterministic-turn tests; random here is honest.)
        val UNUSED = UUID.randomUUID()
    }
}
