package com.aurocopilot.voice

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

/**
 * P14 (ADR-061): the real-engine ASR provider and its fail-closed contract, on the JVM gate.
 *
 * Two halves, both deterministic-correctness (Part 26):
 *  1. [OnDeviceAsrProvider]'s seam semantics — one FINAL transcription, no partials, and a
 *     transport failure raised as [AsrProviderException] rather than an empty transcript.
 *  2. The SESSION's handling of that failure — the point of the wiring. A dead engine must
 *     produce a STATED failure, end the turn as no-speech, and leave the session usable; it
 *     must never wedge the state machine in LISTENING and never fall back to the fixture.
 */
class OnDeviceAsrProviderTest {

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    // ----------------------------------------------------------- provider seam

    @Test
    fun `a successful transport produces exactly one final transcription and no partials`() = runBlocking {
        val provider = OnDeviceAsrProvider(
            OnDeviceAsrInference { chunks ->
                assertEquals(2, chunks.size, "the whole utterance reaches the engine in one call")
                "set the temperature to 22"
            },
        )
        val handle = provider.startSession()
        provider.pushAudio(handle, textChunk("set the "))
        provider.pushAudio(handle, textChunk("temperature to 22"))
        provider.endSession(handle)

        val events = provider.transcriptions(handle).toList()
        assertEquals(1, events.size, "a final-transcript provider emits one event, never a partial stream")
        assertEquals("set the temperature to 22", events.single().text)
        assertEquals(Language.EN, events.single().language)
    }

    @Test
    fun `a failing transport raises a stated failure and never an empty transcript`() {
        val provider = OnDeviceAsrProvider(
            OnDeviceAsrInference { throw IllegalStateException("connection refused: secret words") },
        )
        val handle = provider.startSession()
        provider.pushAudio(handle, textChunk("hello"))

        val failure = assertFailsWith<AsrProviderException> { provider.endSession(handle) }
        assertTrue(
            failure.message!!.contains("IllegalStateException"),
            "the class name is the stated failure: ${failure.message}",
        )
        assertTrue(
            !failure.message!!.contains("secret words"),
            "an engine's own text can quote recognized speech — §22 keeps it off the surface",
        )
    }

    @Test
    fun `blank engine text produces no transcription rather than a fabricated one`() = runBlocking {
        val provider = OnDeviceAsrProvider(OnDeviceAsrInference { "   " })
        val handle = provider.startSession()
        provider.pushAudio(handle, textChunk("hello"))
        provider.endSession(handle)

        assertEquals(0, provider.transcriptions(handle).toList().size)
    }

    @Test
    fun `nothing captured is not an engine failure and yields no transcription`() = runBlocking {
        var called = false
        val provider = OnDeviceAsrProvider(OnDeviceAsrInference { called = true; "should not run" })
        val handle = provider.startSession()
        provider.endSession(handle)

        assertTrue(!called, "an empty capture must not reach the engine at all")
        assertEquals(0, provider.transcriptions(handle).toList().size)
    }

    @Test
    fun `pushing after endSession and an unknown handle both fail closed`() {
        val provider = OnDeviceAsrProvider(OnDeviceAsrInference { "x" })
        val handle = provider.startSession()
        provider.endSession(handle)
        assertFailsWith<IllegalStateException> { provider.pushAudio(handle, textChunk("late")) }

        val stranger = object : AsrSessionHandle {}
        assertFailsWith<IllegalArgumentException> { provider.pushAudio(stranger, textChunk("who")) }
    }

    // ----------------------------------------------------- session handling

    private class EmptyVehicleAdapter : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = emptyList()
        override fun getProperty(id: String): Value =
            throw UnsupportedOperationException("this test never reads vehicle properties")
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("this test never executes vehicle writes")
        override fun subscribeToProperty(id: String): Flow<Value> = flowOf()
        override val subscriptionErrors = MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("this test never executes vehicle commands")
        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    private class CollectingSpeaker : Speaker {
        override suspend fun play(chunk: AudioChunk) = Unit
    }

    /** A session whose ASR provider is [asr], wired exactly as the composition root wires it. */
    private fun sessionWith(scope: kotlinx.coroutines.CoroutineScope, asr: StreamingAsrProvider): VoiceSession {
        val manager = ConversationManager()
        val processor = VoiceTurnProcessor(
            conversationManager = manager,
            assembler = ContextAssembler(
                adapter = EmptyVehicleAdapter(),
                capabilityRegistry = CapabilityRegistry().apply { refresh(emptyList()) },
                conversationManager = manager,
            ),
            model = FakeSlmProvider(script = FakeSlmProvider.defaultScript()),
            responder = TurnResponder(),
        )
        return VoiceSession(
            vad = EnergyVoiceActivityDetector(),
            asr = asr,
            tts = com.aurocopilot.voice.fixture.FakeTtsProvider(),
            languageIdentifier = LanguageIdentifier(),
            processor = processor,
            speaker = CollectingSpeaker(),
            playbackScope = scope,
            wakeWordDetector = null,
            wakeWordEnabled = false,
        )
    }

    @Test
    fun `a dead engine states the failure ends the turn as no-speech and leaves the session usable`() = runBlocking {
        var calls = 0
        val seam = OnDeviceAsrInference { _ ->
            // Fails once, then answers — so the SAME session proves both halves: the failure
            // path and that it did not wedge the state machine.
            if (calls++ == 0) throw IllegalStateException("engine down") else "set the temperature to 22"
        }
        val session = sessionWith(this, OnDeviceAsrProvider(seam))

        val failed = session.interaction(listOf(textChunk("anything")))
        assertEquals(InteractionResult.NoSpeech, failed)
        assertNotNull(session.lastAsrFailure, "a dead engine must be STATED, not silently 'no speech'")
        assertEquals("AsrProviderException", session.lastAsrFailure)
        assertEquals(
            VoiceSessionState.IDLE,
            session.currentState,
            "the session must return to IDLE or the next press throws 'session is LISTENING'",
        )

        // The first call never reached the model, so nothing was fabricated as a transcript.
        val recovered = session.interaction(listOf(textChunk("set the temperature to 22")))
        val speaking = assertIs<InteractionResult.Speaking>(recovered)
        assertEquals("set the temperature to 22", speaking.transcript.text)
        assertNull(session.lastAsrFailure, "a successful turn clears the stated failure")
    }

    @Test
    fun `the default fixture rung is untouched by the real provider's failure semantics`() = runBlocking {
        val session = sessionWith(this, com.aurocopilot.voice.fixture.FakeStreamingAsrProvider())

        val speaking = assertIs<InteractionResult.Speaking>(
            session.interaction(listOf(textChunk("set the temperature to 22"))),
        )
        assertEquals("set the temperature to 22", speaking.transcript.text)
        assertNull(session.lastAsrFailure)
    }
}
