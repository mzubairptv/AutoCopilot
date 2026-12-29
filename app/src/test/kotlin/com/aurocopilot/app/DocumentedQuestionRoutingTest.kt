package com.aurocopilot.app

import com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg
import com.aurocopilot.agent.slm.OnDeviceLlmInference
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-161 through the real composition root: a question the documents answer is answered where the reply
 * used to be "tell me more clearly", nothing else about that exit changes, and the relevance check holds on
 * questions written before it was designed.
 */
class DocumentedQuestionRoutingTest {

    private val root: Path = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
    private val bundle = Files.readString(root.resolve("aaos-shell/src/main/assets/okf/knowledge.okf.json"))

    /** A model that says the request is unclear: what round 2 Granite did with the red-light question (run 52376889933). */
    private val unclear = """{"intent":"get_vehicle_state","requestedTool":"get_vehicle_state","target":"VEHICLE",""" +
        """"confidence":0.4,"language":"EN","arguments":{},"ambiguityState":"NEEDS_CLARIFICATION"}"""

    private val clarifications = listOf("more clearly", "wazeh", "واضح")

    private fun ask(said: String) = AuroCopilotGraph(
        slmOverride = OnDeviceLlmInference { unclear },
        modelScript = emptyMap(),
        okfBundleJson = bundle,
    ).let { it.textTurns.process(it.textTurns.openSession(), said) }

    @Test
    fun `a documented question the model calls unclear is answered from the documents, in both scripts`() {
        for (said in listOf("What should I do about a red warning light?", "سرخ وارننگ لائٹ آئے تو کیا کروں؟")) {
            val outcome = ask(said)
            val knowledge = assertNotNull(outcome.knowledge, "$said -> ${outcome.response.text}")
            assertTrue(knowledge.grounded, said)
            assertEquals("warnings/warning-lights", knowledge.sources.first().conceptId.removePrefix("ur/"), said)
            assertTrue(knowledge.safetyEscalation, "a warning-light answer keeps its safety line")
            assertNull(outcome.result, "an answer from the documents executes nothing")
        }
    }

    @Test
    fun `commands, live questions and undocumented questions still hear the clarification`() {
        for (said in listOf(
            "make the cabin nicer for me", // not a question
            "can you change the fan speed", // a command verb
            "what about the fan?", // one content word
            "what is the capital of france", // the documents do not say
            "what is my fan speed now", // live state
        )) {
            val outcome = ask(said)
            assertNull(outcome.knowledge, "$said -> ${outcome.response.text}")
            assertTrue(clarifications.any { it in outcome.response.text }, "$said -> ${outcome.response.text}")
            assertNull(outcome.result, said)
        }
    }

    @Test
    fun `the reference-question rule is closed`() {
        assertTrue(RagKnowledgeTurnLeg.isReferenceQuestion("what is code P0301"))
        for (said in listOf("can you set the fan to 3", "is 22 degrees fine", "kya aap AC band kar sakte hain", "کیا آپ پنکھا بند کر سکتے ہیں؟", "")) {
            assertFalse(RagKnowledgeTurnLeg.isReferenceQuestion(said), said)
        }
    }

    /** Written before the change and never tuned on. Measured: before ADR-161 27/36 and 11/13, after it 31/36 and 12/13. */
    @Test
    fun `the held-out questions meet their floors`() = heldOut("heldout-v1.tsv", size = 49, maxMissed = 5, maxQuoted = 1)

    /** Written before the pointer lines were left out and never tuned on. Measured: before it 11/19 and 4/4, after it 12/19 and 4/4. */
    @Test
    fun `the second held-out set meets its floors`() = heldOut("heldout-v2.tsv", size = 23, maxMissed = 7, maxQuoted = 0)

    private fun heldOut(file: String, size: Int, maxMissed: Int, maxQuoted: Int) {
        val graph = AuroCopilotGraph(modelScript = emptyMap(), okfBundleJson = bundle)
        val rows = Files.readAllLines(root.resolve("eval/knowledge/$file"))
            .filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split("\t") }
        assertEquals(size, rows.size)
        val (unanswerable, answerable) = rows.partition { it[1] == "ABSTAIN" }
        fun knowledgeFor(said: String) = graph.textTurns.process(graph.textTurns.openSession(), said).knowledge
        val missed = answerable.filterNot { (_, expected, said) ->
            knowledgeFor(said)?.sources?.firstOrNull()?.conceptId?.removePrefix("ur/") in expected.split("|")
        }
        val quoted = unanswerable.filter { knowledgeFor(it[2])?.grounded == true }
        println("held-out $file: right ${answerable.size - missed.size}/${answerable.size}, silent ${unanswerable.size - quoted.size}/${unanswerable.size}, missed ${missed.map { it[0] }}, quoted ${quoted.map { it[0] }}")
        assertTrue(missed.size <= maxMissed, "missed ${missed.map { it[0] }}")
        assertTrue(quoted.size <= maxQuoted, "answered without a document ${quoted.map { it[0] }}")
    }
}
