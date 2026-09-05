package com.aurocopilot.voice

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/**
 * Milestone-F integration test (roadmap §17: "voice → ASR → agent → TTS"; roadmap §24):
 * the full Sprint-6 loop over deterministic fixtures — capture bytes → VAD → streaming ASR
 * → LangID → L3 VoiceTurnProcessor (real ContextAssembler + FakeSlmProvider through the real
 * decoder) → TurnResponder → TTS. Deterministic-correctness track (Phase 0.2 Part 26); no
 * eval data, no model.
 */
class VoiceSessionTest {

    // --------------------------------------------- fixture capture helpers

    /**
     * Fixture transport: each 16-bit sample carries one character in its HIGH byte (low
     * byte zero), so ASCII text reads as speech-level amplitude through the energy VAD.
     */
    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    /** TTS output chunks carry plain UTF-8 text (see [com.aurocopilot.voice.fixture.FakeTtsProvider]). */
    private fun AudioChunk.asUtf8Text(): String = String(bytes, Charsets.UTF_8)

    // ------------------------------------------------------------- harness

    private class EmptyVehicleAdapter : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = emptyList()
        override fun getProperty(id: String): Value =
            throw UnsupportedOperationException("no properties in the voice-test adapter")
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("voice tests never execute vehicle writes")
        override fun subscribeToProperty(id: String): Flow<Value> = flowOf()
        override val subscriptionErrors = MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("voice tests never execute vehicle commands")
        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    private class Harness(
        val asr: FakeStreamingAsrProvider = FakeStreamingAsrProvider(),
        val tts: FakeTtsProvider = FakeTtsProvider(),
        val script: Map<String, String> = FakeSlmProvider.defaultScript(),
    ) {
        val manager = ConversationManager()
        val processor = VoiceTurnProcessor(
            conversationManager = manager,
            assembler = ContextAssembler(
                adapter = EmptyVehicleAdapter(),
                capabilityRegistry = CapabilityRegistry().apply { refresh(emptyList()) },
                conversationManager = manager,
            ),
            model = FakeSlmProvider(script = script),
            responder = TurnResponder(),
        )
        val session = VoiceSession(
            vad = EnergyVoiceActivityDetector(),
            asr = asr,
            tts = tts,
            languageIdentifier = LanguageIdentifier(),
            processor = processor,
        )
    }

    // ------------------------------------------------------------- scenarios

    @Test
    fun `no speech returns a no-speech outcome and speaks nothing`() = runBlocking {
        val h = Harness()

        val result = h.session.interaction(listOf(silenceChunk(), silenceChunk()))

        assertNull(result.transcript)
        assertNull(result.response)
        assertNull(result.speechOutput)
        assertFalse(result.spoke)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        assertEquals(0, h.tts.synthesizeCount)
    }

    @Test
    fun `english utterance runs the full voice loop to speech`() = runBlocking {
        val h = Harness()
        val audio = listOf(silenceChunk(), textChunk("set the temperature to 22"))

        val result = h.session.interaction(audio)

        assertNotNull(result.transcript)
        assertEquals("set the temperature to 22", result.transcript!!.text)
        assertEquals(Language.EN, result.transcript!!.language)
        assertTrue(result.response!!.text.startsWith("Understood: set_hvac_temperature"))
        assertEquals(Language.EN, result.speechOutput!!.targetLanguage)
        assertTrue(result.spoke)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        // TTS spoke the reply words.
        val spoken = result.synthesizedChunks.joinToString(" ") { it.asUtf8Text() }
        assertTrue(spoken.contains("Understood:"))
    }

    @Test
    fun `roman urdu utterance keeps its register end to end`() = runBlocking {
        val h = Harness()
        val audio = listOf(silenceChunk(), textChunk("AC 22 pe kar do"))

        val result = h.session.interaction(audio)

        assertNotNull(result.transcript)
        assertEquals(Language.ROMAN_UR, result.transcript!!.language)
        assertTrue(result.response!!.text.startsWith("Samajh gaya: set_hvac_temperature"))
        assertEquals(Language.ROMAN_UR, result.speechOutput!!.targetLanguage)
        assertTrue(result.spoke)
    }

    @Test
    fun `low asr confidence routes to the repeat request without a conversation turn`() = runBlocking {
        val h = Harness(
            asr = FakeStreamingAsrProvider(confidenceOverrides = mapOf("set the temperature to 22" to 0.2f)),
        )
        val audio = listOf(silenceChunk(), textChunk("set the temperature to 22"))

        val result = h.session.interaction(audio)

        assertNotNull(result.transcript)
        assertEquals(0.2f, result.transcript!!.confidence)
        assertEquals("Sorry, I didn't catch that. Could you say it again?", result.response!!.text)
        assertTrue(result.spoke, "the repeat request is still spoken")
        assertEquals(0, h.manager.session(h.session.conversationSessionId())!!.turnIds.size)
    }

    @Test
    fun `tts failure degrades to text fallback and never fabricates audio`() = runBlocking {
        val h = Harness(tts = FakeTtsProvider(throwOnSynthesize = true))
        val audio = listOf(silenceChunk(), textChunk("set the temperature to 22"))

        val result = h.session.interaction(audio)

        assertNotNull(result.response)
        assertTrue(result.ttsFailed)
        assertFalse(result.spoke)
        assertTrue(result.synthesizedChunks.isEmpty())
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }
}
