package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.voice.AudioChunk
import com.aurocopilot.voice.InteractionResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.runBlocking

/**
 * ADR-075's recorded limit, closed: a SPOKEN knowledge answer carries its citations to the session
 * (and from there across the `:ui` seam), exactly as a typed one does — and a spoken turn that cited
 * nothing leaves none behind (a mirror, not a latch).
 */
class VoiceKnowledgeCitationTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }

    private fun graph() = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        okfBundleJson = Files.readString(repoRoot.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json")),
    )

    private fun silenceChunk(): AudioChunk = AudioChunk(ByteArray(32))

    private fun textChunk(text: String): AudioChunk {
        val bytes = ByteArray(text.length * 2)
        text.forEachIndexed { index, ch -> bytes[index * 2 + 1] = ch.code.toByte() }
        return AudioChunk(bytes)
    }

    @Test
    fun `a spoken knowledge answer is cited like a typed one`() = runBlocking {
        val g = graph()
        val session = g.voiceSession
        assertIs<InteractionResult.Speaking>(session.interaction(listOf(silenceChunk(), textChunk("how is idle time calculated"))))
        assertTrue(session.lastKnowledgeSources.isNotEmpty(), "the spoken answer lost its citation")
        assertTrue(session.lastKnowledgeSources.first().startsWith("Trip metrics"), "${session.lastKnowledgeSources}")

        // The typed channel cites the same sources for the same question — one leg, one answer.
        val typed = g.textTurns.process(g.textTurns.openSession(), "how is idle time calculated").knowledge
        kotlin.test.assertEquals(typed?.sources?.map { it.title }, session.lastKnowledgeSources)
    }

    @Test
    fun `a spoken turn that cited nothing clears the previous citation`() = runBlocking {
        val g = graph()
        val session = g.voiceSession
        session.interaction(listOf(silenceChunk(), textChunk("how is idle time calculated")))
        assertTrue(session.lastKnowledgeSources.isNotEmpty())
        session.awaitSpeechEnd() // let the first reply finish, so the next turn is not a barge-in

        session.interaction(listOf(silenceChunk(), textChunk("what is the hvac state")))
        assertTrue(session.lastKnowledgeSources.isEmpty(), "a stale citation would attach to the wrong answer")
    }

    /** ADR-166: the same mirror rule for a command's result, which the Copilot's horizon shows. */
    @Test
    fun `a spoken command leaves its result, a later spoken question replaces it, and a silent press carries none`() = runBlocking {
        val g = graph()
        val session = g.voiceSession
        session.interaction(listOf(silenceChunk(), textChunk("set the temperature to 24")))
        // A spoken write asks first, so its result is the question.
        assertIs<com.aurocopilot.tooling.CommandResult.ConfirmationRequired>(session.lastTurnOutcome?.result)
        val silent = g.pushToTalkController().beginPushToTalk() // no microphone is bound, so no reply
        kotlin.test.assertNull(silent.reply)
        kotlin.test.assertNull(silent.result, "an old result leaked onto a press with no reply")
        session.awaitSpeechEnd()

        session.interaction(listOf(silenceChunk(), textChunk("how is idle time calculated")))
        kotlin.test.assertNull(session.lastTurnOutcome?.result, "a question must not keep the last command's result")
    }

    @Test
    fun `a press that produced no reply carries no sources, even right after a cited spoken answer`() = runBlocking {
        val g = graph()
        g.voiceSession.interaction(listOf(silenceChunk(), textChunk("how is idle time calculated")))
        assertTrue(g.voiceSession.lastKnowledgeSources.isNotEmpty(), "precondition: the session holds a citation")

        // This graph binds no microphone, so the press fails without a reply — through the REAL
        // factory and session. The earlier citation must not ride along onto it.
        val outcome = g.pushToTalkController().beginPushToTalk()
        kotlin.test.assertNull(outcome.reply)
        assertTrue(outcome.sources.isEmpty(), "a stale citation leaked onto a press with no reply: ${outcome.sources}")
    }
}
