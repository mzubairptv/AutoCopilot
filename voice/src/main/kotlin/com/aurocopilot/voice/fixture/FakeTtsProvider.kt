package com.aurocopilot.voice.fixture

import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.SpeechOutput
import com.aurocopilot.voice.TtsProvider
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Deterministic scripted TTS (roadmap §24 "TTS"; Part 26 fixture posture): synthesis is a
 * per-word stream of [AudioChunk]s whose bytes are the spoken text as UTF-8 (a fixture
 * transport — real synthesis bytes would be audio). The shape of the stream (chunked,
 * turn-scoped, cancellable) is what matters and is exercised for real here.
 *
 * Cancellation is scoped per §22.1: each collect registers its [Job] under the speech's
 * [SpeechOutput.turnId]; [cancel] cancels only that turn's synthesis. The orchestration that
 * CALLS cancel (VAD-during-speech → cancel → new ASR session) is roadmap §25 / Sprint 7 —
 * Sprint 6 proves the mechanism is sound and scoped.
 */
class FakeTtsProvider(
    private val throwOnSynthesize: Boolean = false,
) : TtsProvider {

    private val activeJobs = ConcurrentHashMap<UUID, Job>()

    /** Test seam: counts synthesis calls (an honest accounting, not production behavior). */
    var synthesizeCount: Int = 0
        private set

    override fun synthesize(input: SpeechOutput): Flow<AudioChunk> = flow {
        if (throwOnSynthesize) {
            error("FakeTtsProvider: scripted synthesis failure (§30 TTS failure path)")
        }
        synthesizeCount++
        val job = coroutineContext[Job]
        if (job != null) activeJobs[input.turnId] = job
        try {
            input.text.split(" ").forEach { word ->
                if (word.isNotBlank()) {
                    emit(AudioChunk(word.toByteArray(Charsets.UTF_8)))
                }
            }
        } finally {
            if (job != null) activeJobs.remove(input.turnId, job)
        }
    }

    override fun cancel(turnId: UUID) {
        activeJobs.remove(turnId)?.cancel()
    }
}
