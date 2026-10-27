package com.aurocopilot.app

import com.aurocopilot.agent.chat.ChatLegReport
import com.aurocopilot.agent.chat.ChatOutcome
import com.aurocopilot.agent.chat.TextGenerationPort
import com.aurocopilot.app.demo.DemoSlmScripts
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-104: the grounded chat leg through the COMPOSED graph with the SHIPPED OKF bundle — the live
 * context graph, the real retrieval and coverage gate, the validator — with a scripted engine
 * standing in for the model, so every path is deterministic.
 */
class GroundedChatWiringTest {

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }

    private fun bundle(): String = Files.readString(repoRoot.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"))

    private class Recorder(private val reply: (String, String) -> String) : TextGenerationPort {
        val prompts = mutableListOf<Pair<String, String>>()
        override fun generate(system: String, user: String, maxTokens: Int): String {
            prompts += system to user
            return reply(system, user)
        }
    }

    private fun graph(engine: TextGenerationPort?, reports: MutableList<ChatLegReport> = mutableListOf()) = AuroCopilotGraph(
        modelScript = DemoSlmScripts.standard(),
        okfBundleJson = bundle(),
        chatGeneratorOverride = engine,
        chatObserver = { reports += it },
    )

    @Test
    fun `a knowledge question is answered by the engine from the retrieved OKF sections, with citations`() {
        val engine = Recorder { _, _ -> "Idle time is the seconds of a trip spent at or below 0.3 m/s [1]." }
        val reports = mutableListOf<ChatLegReport>()
        val g = graph(engine, reports)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "how is idle time calculated")

        val knowledge = assertNotNull(outcome.knowledge, outcome.response.text)
        assertTrue(knowledge.generated)
        assertEquals("Idle time is the seconds of a trip spent at or below 0.3 m/s.", outcome.response.text)
        assertTrue(knowledge.sources.isNotEmpty())
        assertNull(outcome.result, "a chat answer executes nothing")
        val (system, user) = engine.prompts.single()
        assertTrue("[1] " in user && "Question: how is idle time calculated" in user, user)
        assertTrue("Idle time" in user, "the idle-time section reached the prompt through the context graph")
        assertTrue("Never say that you set" in system)
        assertEquals(ChatOutcome.GENERATED, reports.last().outcome)
    }

    @Test
    fun `an engine that claims an action is never shown - the extractive quote answers instead`() {
        val reports = mutableListOf<ChatLegReport>()
        val g = graph(Recorder { _, _ -> "I have set the idle time for you [1]." }, reports)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "how is idle time calculated")
        val knowledge = assertNotNull(outcome.knowledge)
        assertFalse(knowledge.generated)
        assertTrue("0.3 m/s" in outcome.response.text, "the extractive quote: ${outcome.response.text}")
        assertFalse("I have set" in outcome.response.text)
        assertEquals(ChatOutcome.FALLBACK_REJECTED, reports.last().outcome)
    }

    @Test
    fun `an unreachable engine falls back to the extractive answer`() {
        val g = graph(TextGenerationPort { _, _, _ -> error("connection refused") })
        val outcome = g.textTurns.process(g.textTurns.openSession(), "how is idle time calculated")
        assertTrue("0.3 m/s" in outcome.response.text, outcome.response.text)
    }

    @Test
    fun `small talk is answered without the engine, and a command still executes and verifies`() {
        val engine = Recorder { _, _ -> error("the engine must not be asked") }
        val g = graph(engine)
        val session = g.textTurns.openSession()
        val hello = g.textTurns.process(session, "hello")
        assertTrue(hello.response.text.startsWith("Hello"), hello.response.text)
        assertNull(hello.result)

        val command = g.textTurns.process(session, "set the temperature to 24")
        assertNotNull(command.result, "a command still goes through the tool chain")
        assertNull(command.knowledge, "the chat leg never takes a command")
        assertTrue(engine.prompts.isEmpty())
    }

    @Test
    fun `a question the corpus cannot answer abstains without asking the engine`() {
        val engine = Recorder { _, _ -> "It will rain tomorrow [1]." }
        val g = graph(engine)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "what is the weather tomorrow")
        val knowledge = outcome.knowledge
        assertTrue(knowledge == null || !knowledge.grounded, "no grounded answer for an unanswerable question")
        assertFalse("rain" in outcome.response.text)
        assertTrue(engine.prompts.isEmpty(), "no passage covered the question, so the model was never asked")
    }

    @Test
    fun `the default build binds no engine and answers exactly as the extractive leg did`() {
        val g = AuroCopilotGraph(modelScript = DemoSlmScripts.standard(), okfBundleJson = bundle())
        assertNull(g.chatGenerator)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "how is idle time calculated")
        assertFalse(assertNotNull(outcome.knowledge).generated)
        assertTrue("0.3 m/s" in outcome.response.text)
    }
}
