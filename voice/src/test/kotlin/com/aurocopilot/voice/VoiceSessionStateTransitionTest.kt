package com.aurocopilot.voice

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Voice-session state-transition edge cases that are observable without reaching into
 * private transient states (Sprint 7, §22).
 */
class VoiceSessionStateTransitionTest {

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    private open class RecordingSpeaker : Speaker {
        val chunks = ArrayList<AudioChunk>()
        override suspend fun play(chunk: AudioChunk) {
            chunks += chunk
        }
    }

    /**
     * Speaker that suspends after the FIRST chunk until released.
     */
    private class GatedSpeaker : RecordingSpeaker() {
        private val gate = Channel<Unit>(capacity = 1)
        private var gated = false
        override suspend fun play(chunk: AudioChunk) {
            super.play(chunk)
            if (!gated) {
                gated = true
                gate.receive()
            }
        }
        fun release() {
            gate.trySend(Unit)
        }
    }

    private class EmptyVehicleAdapter : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = emptyList()
        override fun getProperty(id: String): Value =
            throw UnsupportedOperationException("voice tests never read vehicle properties")
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("voice tests never execute vehicle writes")
        override fun subscribeToProperty(id: String): Flow<Value> = flowOf()
        override val subscriptionErrors = MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("voice tests never execute vehicle commands")
        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    private class Harness(
        scope: CoroutineScope,
        val asr: FakeStreamingAsrProvider = FakeStreamingAsrProvider(),
        val tts: FakeTtsProvider = FakeTtsProvider(),
        val speaker: RecordingSpeaker = RecordingSpeaker(),
        script: Map<String, String> = FakeSlmProvider.defaultScript(),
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
            speaker = speaker,
            playbackScope = scope,
        )
    }

    @Test
    fun bargeInWithSilenceReturnsSpeakingState() = runBlocking {
        val speaker = GatedSpeaker()
        val h = Harness(this, speaker = speaker)

        val first = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(first)
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)
        yield()

        // Barge-in attempt with pure silence — VAD finds no speech.
        val result = h.session.interaction(listOf(silenceChunk()))
        val stillSpeaking = assertIs<InteractionResult.Speaking>(result)
        assertEquals(first.speech, stillSpeaking.speech)
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)

        speaker.release()
        val end = h.session.awaitSpeechEnd()
        assertTrue(!end.interrupted && !end.ttsFailed)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun speechEndTransitionsToIdleState() = runBlocking {
        val h = Harness(this)

        // Start a turn — the session should transition to SPEAKING.
        val result = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(result)
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)

        // When speech finishes naturally (no barge-in), the session returns to IDLE.
        val end = h.session.awaitSpeechEnd()
        assertTrue(!end.interrupted, "Speech should end without interruption")
        assertTrue(!end.ttsFailed, "TTS should not fail")
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun interactionFromIdleStartsNewTurn() = runBlocking {
        val h = Harness(this)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)

        val result = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(result)
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)

        h.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }
}
