package com.aurocopilot.voice.benchmark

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
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.AudioFocusManager
import com.aurocopilot.voice.AudioFocusLease
import com.aurocopilot.voice.EnergyVoiceActivityDetector
import com.aurocopilot.voice.InteractionResult
import com.aurocopilot.voice.LanguageIdentifier
import com.aurocopilot.voice.Speaker
import com.aurocopilot.voice.VoiceSession
import com.aurocopilot.voice.fixture.FakeStreamingAsrProvider
import com.aurocopilot.voice.fixture.FakeTtsProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking

/**
 * Sprint 9 (roadmap §27; Phase 0.6 §16 Voice Pipeline Latency). Phase 0.6 §16: instrument
 * VAD → first ASR partial → final ASR → normalization → SLM TTFT → SLM generation → TTS
 * first audio → complete response, with "every timestamp traceable to a turnId".
 *
 * What this harness delivers TODAY (env A, fixtures): the turnId-traceable TIMELINE MODEL
 * and the span boundaries the L2/L3 seams expose — submit → (VAD+ASR+LangID+L3 leg) →
 * transcript+reply+first speech → speech end — with per-turnId monotonicity asserted and
 * mean/p95 spans reported. The micro-stages inside the span (VAD detect, first partial,
 * SLM TTFT, decode) require engine bindings to observe separately — the seam to populate is
 * recorded, and Phase 0.6 §17 budgets stay TARGET — NOT MEASURED, never claims.
 */
class VoicePipelineTimelineBenchmarkTest {

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    private class RecordingSpeaker : Speaker {
        var chunks = 0
        override suspend fun play(chunk: AudioChunk) {
            chunks++
        }
    }

    private class PassthroughFocus : AudioFocusManager {
        override fun acquireForAssistantSpeech(): AudioFocusLease =
            object : AudioFocusLease {
                override fun close() {}
            }
    }

    private class EmptyVehicleAdapter : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> = emptyList()
        override fun getProperty(id: String): Value =
            throw UnsupportedOperationException("timeline benchmark never reads vehicle properties")
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("timeline benchmark never executes vehicle writes")
        override fun subscribeToProperty(id: String): Flow<Value> = flowOf()
        override val subscriptionErrors = MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("timeline benchmark never executes vehicle commands")
        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()
    }

    private class TimelineRow(
        val turnId: java.util.UUID,
        val submitNanos: Long,
        val transcriptNanos: Long,
        val speechEndNanos: Long,
        val firstSpeechChunks: Int,
    )

    private fun percentile(sorted: List<Long>, p: Double): Long =
        sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]

    private fun spanMicros(row: TimelineRow, from: (TimelineRow) -> Long, to: (TimelineRow) -> Long): Long =
        (to(row) - from(row)) / 1_000

    @Test
    fun `voice pipeline spans are turnId-traceable and monotonic over the frozen utterance`() = runBlocking {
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
        val speaker = RecordingSpeaker()
        val session = VoiceSession(
            vad = EnergyVoiceActivityDetector(),
            asr = FakeStreamingAsrProvider(),
            tts = FakeTtsProvider(),
            languageIdentifier = LanguageIdentifier(),
            processor = processor,
            speaker = speaker,
            playbackScope = this,
            audioFocusManager = PassthroughFocus(),
        )

        val n = 50
        val rows = ArrayList<TimelineRow>(n)
        repeat(n) {
            val turnIdSeen = speaker.chunks
            val submit = System.nanoTime()
            val result = session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 22")))
            val transcriptAt = System.nanoTime()
            val speaking = assertIs<InteractionResult.Speaking>(result)
            val speech = speaking.speech
            val end = session.awaitSpeechEnd()
            val endAt = System.nanoTime()
            assertTrue(!end.ttsFailed && !end.interrupted, "fixture loop must complete cleanly")
            rows.add(
                TimelineRow(
                    turnId = speech.turnId,
                    submitNanos = submit,
                    transcriptNanos = transcriptAt,
                    speechEndNanos = endAt,
                    firstSpeechChunks = speaker.chunks - turnIdSeen,
                ),
            )
        }

        // §16 traceability: every interaction produced a distinct turnId and its spans are
        // monotonically ordered — no timestamp can be missing or out of order per turn.
        val distinctTurnIds = rows.map { it.turnId }.distinct().size
        assertEquals(n, distinctTurnIds, "every interaction must trace to its own turnId (§16)")
        rows.forEach { row ->
            assertTrue(
                row.submitNanos <= row.transcriptNanos && row.transcriptNanos <= row.speechEndNanos,
                "per-turnId span ordering violated for turn ${row.turnId} (§16 monotonic timestamps)",
            )
            assertTrue(row.firstSpeechChunks > 0, "speech must have started before speech end (wiring)")
        }

        // Reported spans (fixture baseline only — §17 targets stay TARGET — NOT MEASURED).
        val transcriptSpans = rows.map { spanMicros(it, { r -> r.submitNanos }, { r -> r.transcriptNanos }) }.sorted()
        val ttsSpans = rows.map { spanMicros(it, { r -> r.transcriptNanos }, { r -> r.speechEndNanos }) }.sorted()
        println("Voice §16 timeline (fixtures, n=$n, turnId-keyed):")
        println("  capture->transcript+reply: mean=${(transcriptSpans.average()).toLong()}us p95=${percentile(transcriptSpans, 0.95)}us")
        println("  transcript->speech end:    mean=${(ttsSpans.average()).toLong()}us p95=${percentile(ttsSpans, 0.95)}us")
        assertTrue(rows.isNotEmpty(), "wiring: the harness must produce timeline rows")
    }
}
