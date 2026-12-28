package com.aurocopilot.voice

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.agent.conversation.VoiceTurnProcessor
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VehicleStateSnapshot
import com.aurocopilot.domain.Value
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking

/**
 * Rung 26 (ADR-042 D5): the SINK half of barge-in. §22's state machine (cancel → join →
 * new turn) has been proved since Sprint 7; what rung 26 adds is the device cut — a
 * blocking platform write does not observe coroutine cancellation, so the session must
 * reach the sink's `cancelActive()` BEFORE it joins the cancelled playback job, and a
 * fan-out must cut every cancellable sink.
 *
 * The tests drive the real [VoiceSession.cancelActivePlayback] path through a real barge-in
 * interaction, with a sink that records the ORDER of events.
 */
class VoiceSessionBargeInCutTest {

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    /** Sink that gates the first chunk and records the sequence of lifecycle events. */
    private class GatedCancellableSpeaker : CancellableSpeaker {
        // The playback job runs on a worker thread while the test coroutine appends "cut"
        // from its own thread — a plain ArrayList lost events and threw CME under the race.
        val events = CopyOnWriteArrayList<String>()
        private val gate = Channel<Unit>(capacity = 1)
        private var gated = false

        /** Deterministic ordering signal: the test must not barge in before the sink parked mid-write. */
        val parkedMidWrite = CountDownLatch(1)

        override suspend fun play(chunk: AudioChunk) {
            events += "play:${String(chunk.bytes, Charsets.UTF_8)}"
            if (!gated) {
                gated = true
                parkedMidWrite.countDown()
                gate.receive()
            }
        }

        override fun cancelActive() {
            events += "cut"
            gate.trySend(Unit) // unblock a mid-write: what AudioTrack.stop() does for real
        }
    }

    private class EmptyVehicleAdapter : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = emptyList()
        override fun getProperty(id: String): Value =
            throw UnsupportedOperationException("barge-in cut tests never read vehicle properties")
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("barge-in cut tests never execute vehicle writes")
        override fun subscribeToProperty(id: String) = flowOf<Value>()
        override val subscriptionErrors = kotlinx.coroutines.flow.MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("barge-in cut tests never execute vehicle commands")
        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    private class Harness(val speaker: GatedCancellableSpeaker = GatedCancellableSpeaker(), scope: CoroutineScope = CoroutineScope(Job())) {
        var leasesOpen = 0
        val manager = ConversationManager()
        val processor = VoiceTurnProcessor(
            conversationManager = manager,
            assembler = ContextAssembler(
                adapter = EmptyVehicleAdapter(),
                capabilityRegistry = CapabilityRegistry().apply { refresh(emptyList()) },
                conversationManager = manager,
            ),
            model = FakeSlmProvider(),
            responder = TurnResponder(),
        )
        val session = VoiceSession(
            vad = EnergyVoiceActivityDetector(),
            asr = FakeStreamingAsrProvider(),
            tts = FakeTtsProvider(),
            languageIdentifier = LanguageIdentifier(),
            processor = processor,
            speaker = speaker,
            playbackScope = scope,
            audioFocusManager = {
                leasesOpen++
                object : AudioFocusLease {
                    override fun close() { leasesOpen-- }
                }
            },
        )
    }

    @Test
    fun `barge-in cuts the sink BEFORE joining the playback job`() = runBlocking {
        val h = Harness()

        val first = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(first)
        // Wait until the playback job actually parked the sink mid-write (as the platform
        // write would) — yield() alone does not order a Default-dispatcher job against this
        // test coroutine, and asserting before the park makes the ordering claim vacuous.
        assertTrue(h.speaker.parkedMidWrite.await(5, TimeUnit.SECONDS), "the sink never parked mid-write")

        // The interrupting turn arrives while the sink is parked mid-write.
        val barge = h.session.interaction(listOf(textChunk("what is the hvac state")))
        assertIs<InteractionResult.BargeIn>(barge)

        val ordered = h.speaker.events
        assertTrue("cut" in ordered, "the sink must be cut on barge-in: $ordered")
        // The play that was gated is followed by the cut; nothing after the cut re-plays the
        // interrupted reply's remaining words through this sink.
        assertTrue(ordered.indexOf("cut") > ordered.indexOfFirst { it.startsWith("play:") })
        // The interrupted end is observable on the BargeIn result itself: the session's
        // single lastEnd slot is already the interrupting turn's (ADR-042 D5).
        val end = assertNotNull(barge.interruptedEnd, "the interrupted speech's end must be carried on the result")
        assertTrue(end.interrupted, "the interrupted reply's end must record interruption")
    }

    /**
     * ADR-114 (V6): Stop pressed while the car is speaking cuts the reply through the SAME cut a
     * spoken barge-in uses (the sink first, then the scoped cancel + join), records the reply as
     * interrupted, and returns the session to IDLE without opening a new turn.
     */
    @Test
    fun `Stop during SPEAKING cuts the reply through the barge-in cut and opens no turn`() = runBlocking {
        val h = Harness()
        val first = h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertIs<InteractionResult.Speaking>(first)
        assertTrue(h.speaker.parkedMidWrite.await(5, TimeUnit.SECONDS), "the sink never parked mid-write")
        assertEquals(VoiceSessionState.SPEAKING, h.session.currentState)
        val turnsBefore = h.manager.session(h.session.conversationSessionId())?.turnIds?.size
        val barge = CopyOnWriteArrayList<BargeInType>()
        h.session.bargeInEventListener = { barge += it.type }

        val end = assertNotNull(h.session.stopSpeaking(), "a playing reply must be stopped")

        assertEquals(listOf(BargeInType.USER_INTERRUPT, BargeInType.TTS_CANCELLED), barge.toList(), "the barge-in cut's own events")

        assertTrue(end.interrupted, "the stopped reply's end must record interruption")
        assertTrue("cut" in h.speaker.events, "Stop must cut the sink, not wait the chunk out: ${h.speaker.events}")
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        assertTrue(h.session.awaitSpeechEnd().interrupted)
        assertEquals(turnsBefore, h.manager.session(h.session.conversationSessionId())?.turnIds?.size, "a button press is not a turn")
        // Nothing is speaking now: a second Stop is a no-op.
        assertNull(h.session.stopSpeaking())
    }

    /** Guardian (ADR-114 follow-up): Stop after the reply ended on its own is a no-op, not a throw. */
    @Test
    fun `Stop after the reply ended naturally is a no-op`() = runBlocking {
        val h = Harness()
        h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
        assertTrue(h.speaker.parkedMidWrite.await(5, TimeUnit.SECONDS))
        h.speaker.cancelActive() // release the gate: the reply plays out
        h.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
        assertNull(h.session.stopSpeaking())
    }

    /** Holds back the start of the first playback until that playback has been cancelled. */
    private class StartsAfterCancel(private val parent: Job) : CoroutineDispatcher() {
        private val first = AtomicBoolean(true)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val waits = first.getAndSet(false)
            thread(isDaemon = true) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (waits && parent.children.none { it.isCancelled } && System.nanoTime() < deadline) Thread.sleep(1)
                block.run()
            }
        }
    }

    /** CI run 52363481971: the reply was cut before its coroutine had started, and nothing recorded its end. */
    @Test
    fun `a reply stopped before its playback starts plays nothing, gives the media back and is recorded as interrupted`() = runBlocking {
        val parent = Job()
        val h = Harness(scope = CoroutineScope(parent + StartsAfterCancel(parent)))
        assertIs<InteractionResult.Speaking>(h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22"))))
        assertEquals(1, h.leasesOpen)

        val end = assertNotNull(h.session.stopSpeaking(), "the stopped reply has an end")

        assertTrue(end.interrupted)
        assertEquals(0, h.leasesOpen, "the media must be given back")
        assertTrue(h.speaker.events.none { it.startsWith("play:") }, "nothing plays after the cut: ${h.speaker.events}")
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun `the interrupted turn is marked interrupted and the new turn completes normally`() = runBlocking {
        val h = Harness()

        h.session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))

        val result = h.session.interaction(listOf(textChunk("what is the hvac state")))
        val bargeIn = assertIs<InteractionResult.BargeIn>(result)
        assertTrue(bargeIn.events.any { it.type == BargeInType.TTS_CANCELLED })
        assertTrue(
            assertNotNull(bargeIn.interruptedEnd).interrupted,
            "the interrupted reply's end must record interruption (ADR-042 D5)",
        )

        // The interrupting turn's own speech is now active; await IT, and the session
        // settles back to IDLE through the new speech's natural end.
        h.session.awaitSpeechEnd()
        assertEquals(VoiceSessionState.IDLE, h.session.currentState)
    }

    @Test
    fun `a non-cancellable sink is not fatal to the barge-in path`() = runBlocking {
        // The plain Speaker fixture has nothing to cut — the session must not treat that as
        // an error, and the coroutine cancel below remains the correctness guarantee.
        val plain = object : Speaker {
            val played = AtomicInteger()
            override suspend fun play(chunk: AudioChunk) {
                played.incrementAndGet()
                // CI run 40683683022: a sink that returned at once could finish the whole first
                // reply before the second utterance arrived — no speech left to barge into, so the
                // result was Speaking. Playback takes real time, as a real sink's does (cancellable).
                kotlinx.coroutines.delay(PLAIN_CHUNK_MS)
            }
        }
        val h = Harness()
        val session = VoiceSession(
            vad = EnergyVoiceActivityDetector(),
            asr = FakeStreamingAsrProvider(),
            tts = FakeTtsProvider(),
            languageIdentifier = LanguageIdentifier(),
            processor = h.processor,
            speaker = plain,
            playbackScope = CoroutineScope(Job()),
        )

        session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))

        val result = session.interaction(listOf(textChunk("what is the hvac state")))
        assertIs<InteractionResult.BargeIn>(result)
        assertFalse(
            session.awaitSpeechEnd().ttsFailed,
            "a sink without a cut is not a TTS failure",
        )
    }

    private companion object {
        const val PLAIN_CHUNK_MS = 50L
    }
}
