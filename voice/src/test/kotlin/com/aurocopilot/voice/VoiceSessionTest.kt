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
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import com.aurocopilot.voice.fixture.FakeWakeWordDetector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

/**
 * VoiceSession tests for the Sprint-7 §22 lifecycle (roadmap §24/§25): full loop on
 * fixtures (voice → ASR → agent → TTS over the Speaker seam), the barge-in machine
 * (SPEAKING → INTERRUPTING → new turn), the §23 wake-word gate, and §31 focus lease
 * ordering. Deterministic-correctness track (Part 26).
 */
class VoiceSessionTest {

    // --------------------------------------------- fixture capture helpers

    /** Fixture transport: one character per 16-bit sample (HIGH byte), speech-level amplitude. */
    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    private fun AudioChunk.asUtf8Text(): String = String(bytes, Charsets.UTF_8)

    /** Speaker that collects everything it plays (non-suspending, deterministic). */
    private open class RecordingSpeaker : Speaker {
        val chunks = ArrayList<AudioChunk>()
        override suspend fun play(chunk: AudioChunk) {
            chunks += chunk
        }
    }

    /**
     * Speaker that suspends after the FIRST chunk until released or cancelled (barge tests).
     * The gate BUFFERS the release token (capacity 1): release() may be called before the
     * playback job has started, and the token must survive until the job receives it.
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

    /** Records acquire/close of assistant-speech focus (§31). */
    private class RecordingFocusManager : AudioFocusManager {
        val log = ArrayList<String>()
        override fun acquireForAssistantSpeech(): AudioFocusLease {
            log += "acquire"
            return object : AudioFocusLease {
                override fun close() {
                    log += "close"
                }
            }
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

    /**
     * A capture seam that answers with programmed chunks and counts how often it was asked
     * (rung 25, ADR-041). The count is the assertion that matters: a consumer that re-captured
     * per chunk would open the microphone several times for ONE driver interaction.
     */
    private class ScriptedCapture(private val chunks: List<AudioChunk>) : AudioCaptureProvider {
        var calls: Int = 0
            private set

        override fun capture(): List<AudioChunk> {
            calls++
            return chunks
        }
    }

    private class Harness(
        scope: CoroutineScope,
        val capture: AudioCaptureProvider? = null,
        val asr: FakeStreamingAsrProvider = FakeStreamingAsrProvider(),
        val tts: FakeTtsProvider = FakeTtsProvider(),
        val speaker: RecordingSpeaker = RecordingSpeaker(),
        wakeEnabled: Boolean = false,
        wakeDetector: WakeWordDetector? = null,
        val focus: RecordingFocusManager = RecordingFocusManager(),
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
            wakeWordDetector = wakeDetector,
            wakeWordEnabled = wakeEnabled,
            audioFocusManager = focus,
            captureProvider = capture,
        )
    }

    // ------------------------------------------------------------- basic loop

    @Test
    fun `no speech returns a no-speech outcome and speaks nothing`() = runBlocking {
        val h = Harness(this)

        val result = h.session.interaction(listOf(silenceChunk(), silenceChunk()))

        assertEquals(InteractionResult.NoSpeech, result)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        assertEquals(0, h.speaker.chunks.size)
    }

    @Test
    fun `english utterance runs the full voice loop to speech`() = runBlocking {
        val h = Harness(this)

        val result = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))

        val speaking = assertIs<InteractionResult.Speaking>(result)
        assertEquals("set the temperature to 22", speaking.transcript.text)
        assertEquals(Language.EN, speaking.transcript.language)
        assertTrue(speaking.reply.text.startsWith("Understood: set_hvac_temperature"))
        assertEquals(Language.EN, speaking.speech.targetLanguage)

        val end = h.session.awaitSpeechEnd()
        assertTrue(!end.ttsFailed && !end.interrupted)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        val spoken = h.speaker.chunks.joinToString(" ") { it.asUtf8Text() }
        assertTrue(spoken.contains("Understood:"), "TTS should have spoken the reply: $spoken")
    }

    @Test
    fun `roman urdu utterance keeps its register end to end`() = runBlocking {
        val h = Harness(this)

        val result = h.session.interaction(listOf(silenceChunk(), textChunk("AC 22 pe kar do")))

        val speaking = assertIs<InteractionResult.Speaking>(result)
        assertEquals(Language.ROMAN_UR, speaking.transcript.language)
        assertTrue(speaking.reply.text.startsWith("Samajh gaya: set_hvac_temperature"))
        assertEquals(Language.ROMAN_UR, speaking.speech.targetLanguage)
        h.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    // ------------------------------------------- rung 25: push-to-talk capture (ADR-041)

    @Test
    fun `push-to-talk captures through the port and produces the identical turn`() = runBlocking {
        val capture = ScriptedCapture(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        val viaPort = Harness(this, capture = capture)
        val viaParameter = Harness(this)

        val captured = viaPort.session.pushToTalk()
        val passed = viaParameter.session.interaction(
            listOf(silenceChunk(), textChunk("set the temperature to 22")),
        )

        assertEquals(1, capture.calls, "the port must be asked once per interaction, not once per chunk")
        val fromPort = assertIs<InteractionResult.Speaking>(captured)
        val fromParameter = assertIs<InteractionResult.Speaking>(passed)
        // The point of giving the port a consumer: the turn a captured utterance produces is the
        // SAME turn a caller-supplied one produces. A parallel push-to-talk pipeline would be a
        // second implementation of the turn, and the two would drift.
        assertEquals(fromParameter.transcript.text, fromPort.transcript.text)
        assertEquals(fromParameter.reply.text, fromPort.reply.text)
        assertTrue(fromPort.reply.text.startsWith("Understood: set_hvac_temperature"))
        viaPort.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, viaPort.session.currentState)
    }

    @Test
    fun `push-to-talk fails closed when no capture provider is bound`() = runBlocking {
        val h = Harness(this)

        val failure = assertFailsWith<VoiceSessionException> { h.session.pushToTalk() }

        assertTrue(failure.message!!.contains("no capture provider"), failure.message!!)
        // Fail closed AND stay put: an unconfigured capture must not leave the session in a state
        // a later interaction would misread.
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun `push-to-talk on a silent capture is no-speech, not a failure`() = runBlocking {
        val capture = ScriptedCapture(listOf(silenceChunk(), silenceChunk()))
        val h = Harness(this, capture = capture)

        // "The driver said nothing" and "the microphone was unavailable" must not be the same
        // outcome: this is the first, and it is an ordinary result rather than an error.
        assertEquals(InteractionResult.NoSpeech, h.session.pushToTalk())
        assertEquals(1, capture.calls)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun `low asr confidence routes to the repeat request without a conversation turn`() = runBlocking {
        val h = Harness(
            this,
            asr = FakeStreamingAsrProvider(
                confidenceOverrides = mapOf("set the temperature to 22" to 0.2f),
            ),
        )

        val result = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))

        val speaking = assertIs<InteractionResult.Speaking>(result)
        assertEquals(0.2f, speaking.transcript.confidence)
        assertEquals("Sorry, I didn't catch that. Could you say it again?", speaking.reply.text)
        h.session.awaitSpeechEnd()
        assertEquals(0, h.manager.session(h.session.conversationSessionId())!!.turnIds.size)
    }

    @Test
    fun `tts failure degrades to text fallback and never fabricates audio`() = runBlocking {
        val h = Harness(this, tts = FakeTtsProvider(throwOnSynthesize = true))

        val result = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))

        val speaking = assertIs<InteractionResult.Speaking>(result)
        assertTrue(speaking.reply.text.startsWith("Understood:"))
        val end = h.session.awaitSpeechEnd()
        assertTrue(end.ttsFailed, "the synthesis failure must surface as text fallback")
        assertTrue(h.speaker.chunks.isEmpty(), "no audio may be fabricated on TTS failure")
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    // ------------------------------------------------------------ barge-in §22

    @Test
    fun `barge-in interrupts the active speech and starts a fresh turn`() = runBlocking {
        val speaker = GatedSpeaker()
        val script = FakeSlmProvider.defaultScript() +
            mapOf("set fan speed to 3" to FakeSlmProvider.defaultScript().getValue("set the temperature to 22")
                .replace("set_hvac_temperature", "set_fan_speed")
                .replace("22.0", "3.0"))
        val h = Harness(this, speaker = speaker, script = script)

        val first = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        val firstSpeaking = assertIs<InteractionResult.Speaking>(first)
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)
        // Let the playback job actually start and deliver its first chunk (suspended on the
        // speaker gate) before the interrupting utterance arrives.
        yield()

        val barge = h.session.interaction(listOf(silenceChunk(), textChunk("set fan speed to 3")))

        val bargeIn = assertIs<InteractionResult.BargeIn>(barge)
        // §13.4 pinned emission sequence.
        assertEquals(
            listOf(BargeInType.USER_INTERRUPT, BargeInType.TTS_CANCELLED),
            bargeIn.events.map { it.type },
        )
        assertEquals(firstSpeaking.speech, bargeIn.interrupted)
        assertTrue(bargeIn.events.all { it.turnId == firstSpeaking.speech.turnId }, "cancel must be scoped to the interrupted speech")

        val next = assertIs<InteractionResult.Speaking>(bargeIn.next)
        assertTrue(next.reply.text.contains("set_fan_speed"), "the interrupting utterance becomes a NEW turn")
        assertTrue(firstSpeaking.turnId != next.turnId, "barge-in must start a fresh conversation turn")

        h.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)

        // §32 scenario 10: the interrupted speech never contaminates the new turn.
        val spoken = speaker.chunks.joinToString(" ") { it.asUtf8Text() }
        assertTrue(!spoken.contains("hvac_temperature"), "cancelled speech leaked into the new turn: $spoken")
        assertTrue(spoken.contains("set_fan_speed"), "the new turn's speech should play: $spoken")
    }

    @Test
    fun `silence during speaking does not interrupt`() = runBlocking {
        val speaker = GatedSpeaker()
        val h = Harness(this, speaker = speaker)

        val first = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(first)
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)
        // Start the playback job so the first chunk is delivered and the speaker is gated.
        yield()

        val result = h.session.interaction(listOf(silenceChunk()))
        val stillSpeaking = assertIs<InteractionResult.Speaking>(result)
        assertEquals((first as InteractionResult.Speaking).speech, stillSpeaking.speech)

        speaker.release()
        val end = h.session.awaitSpeechEnd()
        assertTrue(!end.interrupted && !end.ttsFailed)
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        assertTrue(h.speaker.chunks.size > 1, "the full reply should have played: ${h.speaker.chunks.size}")
    }

    // ----------------------------------------------------- wake word §23 gate

    @Test
    fun `wake word is disabled by default and push to talk keeps working`() = runBlocking {
        val h = Harness(this, wakeDetector = FakeWakeWordDetector())

        val result = h.session.interaction(
            listOf(silenceChunk(), textChunk("hey auro set the temperature to 22")),
            trigger = InteractionTrigger.WAKE_WORD,
        )

        assertEquals(InteractionResult.WakeWordDisabled, result)

        val ptt = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(ptt)
        h.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun `wake word works when enabled and non-wake audio is refused`() = runBlocking {
        val wakeKey = "hey auro set the temperature to 22"
        val script = FakeSlmProvider.defaultScript() +
            mapOf(wakeKey to FakeSlmProvider.defaultScript().getValue("set the temperature to 22"))
        val h = Harness(this, wakeEnabled = true, wakeDetector = FakeWakeWordDetector(), script = script)

        val result = h.session.interaction(
            listOf(silenceChunk(), textChunk(wakeKey)),
            trigger = InteractionTrigger.WAKE_WORD,
        )

        val speaking = assertIs<InteractionResult.Speaking>(result)
        assertTrue(speaking.reply.text.startsWith("Understood: set_hvac_temperature"))
        h.session.awaitSpeechEnd()

        // Audio that does not begin with the wake phrase is refused, even with the gate on.
        val nonWake = h.session.interaction(
            listOf(silenceChunk(), textChunk("set the temperature to 22")),
            trigger = InteractionTrigger.WAKE_WORD,
        )
        assertEquals(InteractionResult.NoSpeech, nonWake)
    }

    // ----------------------------------------------------------- focus §31

    @Test
    fun `assistant speech holds one focus lease that closes when speech ends`() = runBlocking {
        val h = Harness(this)

        val result = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(result)
        h.session.awaitSpeechEnd()

        assertEquals(listOf("acquire", "close"), h.focus.log, "§31: request focus, speak, release")
    }
}
