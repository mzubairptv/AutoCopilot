package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * VoiceTurnProcessor tests (ADR-020 D1/D2): the L3 reply leg — normalize → turn(+language)
 * → assemble → model → decode → respond, with the §30 fail-closed paths.
 */
class VoiceTurnProcessorTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun processor(
        script: Map<String, String> = FakeSlmProvider.defaultScript(),
        minConfidence: Float = VoiceTurnProcessor.DEFAULT_MIN_ASR_CONFIDENCE,
    ): Pair<VoiceTurnProcessor, ConversationManager> {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        val model = FakeSlmProvider(script = script, idGenerator = { ids.next() }, clock = { clock.tick() })
        val responder = TurnResponder()
        return VoiceTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = model,
            responder = responder,
            normalizer = TextNormalizer(),
            minAsrConfidence = minConfidence,
        ) to manager
    }

    @Test
    fun `english command turn returns register english restatement and completes the turn`() {
        val (processor, manager) = processor()
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)

        assertNotNull(outcome.turnId)
        assertEquals(Language.EN, outcome.response.language)
        assertTrue(outcome.response.text.startsWith("Understood: set_hvac_temperature"))
        val turn = manager.turn(outcome.turnId!!)
        assertNotNull(turn)
        assertEquals(Language.EN, turn!!.detectedLanguage)
        assertTrue(turn.isCompleted)
        assertNotNull(turn.intentId, "the decoded intent must be attached to the turn")
    }

    @Test
    fun `roman urdu register survives the whole leg`() {
        val (processor, _) = processor()
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "temperature 22 pe set kar do", 0.95f, Language.ROMAN_UR)

        assertNotNull(outcome.turnId)
        assertEquals(Language.ROMAN_UR, outcome.response.language)
        assertTrue(outcome.response.text.startsWith("Samajh gaya: set_hvac_temperature"))
    }

    @Test
    fun `low confidence opens no turn and returns the repeat request`() {
        val (processor, manager) = processor()
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "set the temperature to 22", 0.2f, Language.EN)

        assertNull(outcome.turnId)
        assertEquals("Sorry, I didn't catch that. Could you say it again?", outcome.response.text)
        assertEquals(0, manager.session(sessionId)!!.turnIds.size, "no user request was captured — no turn")
    }

    @Test
    fun `malformed model output fails closed to not-understood`() {
        val script = mapOf("gibberish here" to FakeSlmProvider.MALFORMED_OUTPUT)
        val (processor, manager) = processor(script = script)
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "gibberish here", 0.9f, Language.EN)

        assertNotNull(outcome.turnId)
        assertEquals("Sorry, I didn't understand that. Could you rephrase it?", outcome.response.text)
        assertTrue(manager.turn(outcome.turnId!!)!!.isCompleted)
    }

    @Test
    fun `provider failure falls back deterministically and never leaks an open turn`() {
        // No scripted entry for this utterance -> FakeSlmProvider raises (never guesses).
        val (processor, manager) = processor(script = mapOf())
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "something completely unscripted", 0.9f, Language.EN)

        assertNotNull(outcome.turnId)
        // §30 SLM failure → deterministic not-understood fallback (not an audio-repeat).
        assertEquals("Sorry, I didn't understand that. Could you rephrase it?", outcome.response.text)
        assertTrue(manager.turn(outcome.turnId!!)!!.isCompleted)
    }
}
