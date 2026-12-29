package com.aurocopilot.agent.chat

import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.agent.conversation.KnowledgeTurnAnswer
import com.aurocopilot.agent.conversation.KnowledgeTurnLeg
import com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg
import com.aurocopilot.agent.graph.AgentGraphPort
import com.aurocopilot.agent.graph.AgentGraphRequest
import com.aurocopilot.agent.graph.AgentGraphResult
import com.aurocopilot.agent.graph.GraphState
import com.aurocopilot.agent.graph.GraphTerminal
import com.aurocopilot.domain.Language
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ADR-104: the grounded chat pipeline's deterministic parts — validator, small talk, prompt, and every leg outcome. */
class GroundedChatTest {

    // ------------------------------------------------------------------ validator

    private val idle = "Idle time is the seconds during the trip at or below 0.3 m/s."
    private val trip = "A trip is the period from the first sustained movement to the following sustained stop."
    private val temp = "You can set the cabin temperature between 16 and 28 °C, and the fan from level 0 to 7."

    private fun v(raw: String, passages: List<String> = listOf(idle, trip), question: String = "how is idle time calculated", language: Language = Language.EN) =
        GroundedAnswerValidator.validate(raw, passages, question, language)

    @Test
    fun `an answer supported by the passages it cites is accepted, markers removed, citations in first-cited order`() {
        val accepted = assertIs<AnswerVerdict.Accepted>(
            v("Idle time is the seconds during the trip at or below 0.3 m/s [1]. A trip runs from the first sustained movement to the following stop [2, 1]."),
        )
        assertEquals("Idle time is the seconds during the trip at or below 0.3 m/s. A trip runs from the first sustained movement to the following stop.", accepted.text)
        assertEquals(listOf(1, 2), accepted.cited)
    }

    @Test
    fun `no citation, or a number outside the passages, is rejected`() {
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.NO_CITATION), v("Idle time is the seconds during the trip."))
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.CITATION_OUT_OF_RANGE), v("Idle time is the seconds during the trip [3]."))
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.EMPTY), v("   "))
    }

    @Test
    fun `a sentence its cited passage does not support is rejected - the model mixed sources`() {
        // True words of passage 2, attributed to passage 1: not what [1] says.
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_SENTENCE), v("Idle time is the period from the first sustained movement to the following sustained stop [1]."))
        // Invented content the passages do not hold at all.
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_SENTENCE), v("Idle time is computed by the engine control unit from injector pulses [1]."))
    }

    @Test
    fun `a number no cited passage contains is rejected`() {
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_NUMBER), v("Idle time is the seconds during the trip at or below 0.5 m/s [1]."))
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_NUMBER),
            v("Idle time counts seconds at or below 0.3 m/s [2].", passages = listOf(idle, trip)),
            "0.3 is in passage 1, not in the cited passage 2",
        )
    }

    @Test
    fun `an answer that shares no substantive term with the question is off topic`() {
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.OFF_TOPIC),
            v("A trip is the period from the first sustained movement to the following sustained stop [1].", passages = listOf(trip), question = "what temperature range can I set"),
        )
        assertIs<AnswerVerdict.Accepted>(v("You can set the cabin temperature between 16 and 28 °C [1].", passages = listOf(temp), question = "what temperature range can I set"))
    }

    @Test
    fun `the answer must be in the script of the register asked`() {
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.REGISTER_MISMATCH),
            v("ڈرائیونگ اسکور ایک اشاریہ ہے [1]۔", question = "driving score kya hai", language = Language.ROMAN_UR),
        )
        assertIs<AnswerVerdict.Accepted>(
            v("Idle time trip ke dauran 0.3 m/s ya us se kam ke seconds hain [1].", question = "idle time kaise calculate hota hai", language = Language.ROMAN_UR),
        )
    }

    @Test
    fun `a denial its sources do not make is rejected, and a sourced one is kept`() {
        val controls = "AuroCopilot cannot control lights, wipers, doors or windows."
        val confirm = "Every climate change is confirmed by reading the value back from the vehicle."
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_NEGATION),
            v("AuroCopilot cannot confirm a climate change [1].", passages = listOf(confirm), question = "how is a climate change confirmed"),
        )
        // The measured case: the cited section DOES contain a negation, about something else.
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.UNSUPPORTED_NEGATION),
            v("AuroCopilot cannot confirm a climate change [1].", passages = listOf("$controls $confirm"), question = "how is a climate change confirmed"),
        )
        assertIs<AnswerVerdict.Accepted>(
            v("AuroCopilot cannot control lights or wipers [1].", passages = listOf(controls), question = "can it control the lights or wipers"),
        )
        // "no" inside a word is not a negation.
        assertIs<AnswerVerdict.Accepted>(v("Idle time is the seconds during the trip, nothing else known [1].".replace(", nothing else known", "")))
    }

    @Test
    fun `an English or Roman-Urdu answer in another script is rejected - including Devanagari`() {
        assertEquals(
            AnswerVerdict.Rejected(AnswerRejection.REGISTER_MISMATCH),
            v("Driving score एक भारित औसत है [1].", question = "driving score kya hai", language = Language.ROMAN_UR),
        )
    }

    @Test
    fun `a claim to have acted on the car is rejected in every register`() {
        listOf(
            "I have set the temperature to 22 [1].",
            "I turned on the AC for you [1].",
            "Done, the fan is at 3 [1].",
            "Maine AC on kar diya hai [1].",
        ).forEach { claim -> assertEquals(AnswerVerdict.Rejected(AnswerRejection.ACTION_CLAIM), v(claim, passages = listOf(temp)), claim) }
        assertTrue(GroundedAnswerValidator.containsActionClaim("اے سی چلا دیا گیا ہے"))
        // Describing what the DRIVER can do is not an action claim.
        assertIs<AnswerVerdict.Accepted>(v("You can set the cabin temperature between 16 and 28 °C [1].", passages = listOf(temp), question = "what temperature can I set"))
    }

    @Test
    fun `links, prompt echoes and the not-in-sources token are handled`() {
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.CONTAINS_URL), v("See https://example.com [1]."))
        assertEquals(AnswerVerdict.Rejected(AnswerRejection.PROMPT_LEAK), v("Rules: 1. End every sentence [1]."))
        assertEquals(AnswerVerdict.NotInSources, v("NOT_IN_SOURCES"))
        assertEquals(AnswerVerdict.NotInSources, v("not in sources"))
    }

    @Test
    fun `markdown and an answer label are stripped, and a long answer is cut at a sentence`() {
        val ok = assertIs<AnswerVerdict.Accepted>(v("Answer: **Idle** time is the seconds during the trip [1]."))
        assertEquals("Idle time is the seconds during the trip.", ok.text)
        val long = (1..30).joinToString(" ") { "Idle time is the seconds during the trip [1]." }
        val cut = assertIs<AnswerVerdict.Accepted>(v(long))
        assertTrue(cut.text.length <= GroundedAnswerValidator.MAX_ANSWER_CHARS)
        assertTrue(cut.text.endsWith("."))
    }

    // ------------------------------------------------------------------ small talk

    @Test
    fun `small talk is an exact table match - a command that starts with hello is not small talk`() {
        assertEquals(SmallTalkKind.GREETING, SmallTalk.classify("Hello!"))
        assertEquals(SmallTalkKind.GREETING, SmallTalk.classify("assalam o alaikum"))
        assertEquals(SmallTalkKind.THANKS, SmallTalk.classify("شکریہ"))
        assertEquals(SmallTalkKind.IDENTITY, SmallTalk.classify("Who are you?"))
        assertNull(SmallTalk.classify("hello, set the temperature to 22"))
        assertNull(SmallTalk.classify("what can you do"), "the capabilities read is a catalog tool")
        assertNull(SmallTalk.classify("yes"), "a confirmation answer is never small talk")
    }

    @Test
    fun `every small-talk reply exists in every register and none claims an action`() {
        SmallTalkKind.entries.forEach { kind ->
            val replies = listOf(Language.EN, Language.ROMAN_UR, Language.UR_SCRIPT).map { SmallTalk.reply(kind, it) }
            assertEquals(3, replies.toSet().size, "$kind: one reply per register")
            replies.forEach { r ->
                assertFalse(GroundedAnswerValidator.containsActionClaim(r), r)
            }
        }
    }

    // ------------------------------------------------------------------ prompt

    @Test
    fun `the prompt numbers the passages, states the rules, keeps recent history and the register`() {
        val p = ChatPromptBuilder.build(
            "how is idle time calculated",
            Language.ROMAN_UR,
            listOf(GroundingPassage(1, "Trip metrics › Idle time", "Seconds during the trip at or below 0.3 m/s."), GroundingPassage(2, "Score", "Coverage.")),
            history = listOf("user: a", "assistant: b", "user: c", "assistant: d", "user: e"),
        )
        assertTrue("[1] Trip metrics › Idle time: Seconds" in p.user)
        assertTrue("[2] Score: Coverage." in p.user)
        assertTrue(p.user.endsWith("Question: how is idle time calculated"))
        assertFalse("user: a" in p.user, "only the last ${ChatPromptBuilder.MAX_HISTORY_LINES} lines ride along")
        assertTrue(ChatPromptBuilder.NOT_IN_SOURCES in p.system)
        assertTrue("Roman Urdu" in p.system)
        assertTrue("Never say that you set" in p.system)
    }

    // ------------------------------------------------------------------ the leg

    private val docA = UUID.randomUUID()
    private val docB = UUID.randomUUID()
    private val chunkA = RetrievedChunk(UUID.randomUUID(), "Idle time is the seconds during the trip at or below 0.3 m/s.", docA.toString(), 0.9f)
    private val chunkB = RetrievedChunk(UUID.randomUUID(), "A red warning light means stop safely; idle time is not affected.", docB.toString(), 0.6f)

    private fun describe(chunk: UUID, doc: UUID) = when (doc) {
        docA -> RagKnowledgeTurnLeg.SectionDescription("Trip metrics › Idle time", "analytics/trip-metrics", "project_authored", safetyCritical = false)
        docB -> RagKnowledgeTurnLeg.SectionDescription("Warning lights › Red", "warnings/warning-lights", "curated_technical", safetyCritical = true)
        else -> null
    }

    private fun graph(chunks: List<RetrievedChunk>, terminal: GraphTerminal = GraphTerminal.SUCCESS) = object : AgentGraphPort {
        override fun execute(request: AgentGraphRequest) =
            AgentGraphResult(terminal, GraphState(request.utterance, knowledge = KnowledgeContext(chunks)), 3)
    }

    private val fallbackAnswer = KnowledgeTurnAnswer("FROM THE EXTRACTIVE LEG", Language.EN, grounded = false, sources = emptyList())
    private val fallback = object : KnowledgeTurnLeg {
        var calls = 0
        override fun answer(utterance: String, language: Language?): KnowledgeTurnAnswer { calls++; return fallbackAnswer }
    }

    private fun leg(generator: TextGenerationPort?, chunks: List<RetrievedChunk> = listOf(chunkA, chunkB), reports: MutableList<ChatLegReport> = mutableListOf()) =
        GroundedChatLeg(graph(chunks), ::describe, generator, fallback, observer = { reports += it })

    @Test
    fun `a validated answer is shown as generated, citing only the passages it used`() {
        val reports = mutableListOf<ChatLegReport>()
        var seenUser = ""
        val answer = leg({ _, user, _ -> seenUser = user; "Idle time counts the seconds at or below 0.3 m/s [1]." }, reports = reports)
            .answer("how is idle time calculated", Language.EN)
        assertNotNull(answer)
        assertTrue(answer.generated)
        assertEquals("Idle time counts the seconds at or below 0.3 m/s.", answer.text)
        assertEquals(listOf("Trip metrics › Idle time"), answer.sources.map { it.title })
        assertFalse(answer.safetyEscalation)
        assertTrue("[1] Trip metrics › Idle time" in seenUser)
        assertEquals(ChatOutcome.GENERATED, reports.single().outcome)
    }

    @Test
    fun `citing a safety-critical section appends the escalation line`() {
        val answer = assertNotNull(leg({ _, _, _ -> "Idle time is per trip [1]. A red light means stop safely [2]." }).answer("what does idle time mean", Language.EN))
        assertTrue(answer.safetyEscalation)
        assertTrue(answer.text.endsWith("contact a qualified technician."))
        assertEquals(2, answer.sources.size)
    }

    @Test
    fun `every failure answers with the extractive leg and says why`() {
        fun outcomeOf(generator: TextGenerationPort?, chunks: List<RetrievedChunk> = listOf(chunkA), terminal: GraphTerminal = GraphTerminal.SUCCESS): ChatLegReport {
            val reports = mutableListOf<ChatLegReport>()
            val l = GroundedChatLeg(graph(chunks, terminal), ::describe, generator, fallback, observer = { reports += it })
            assertEquals(fallbackAnswer, l.answer("how is idle time calculated", Language.EN))
            return reports.single()
        }
        assertEquals(ChatOutcome.FALLBACK_NO_GENERATOR, outcomeOf(null).outcome)
        assertEquals(ChatOutcome.FALLBACK_GRAPH, outcomeOf({ _, _, _ -> "x [1]" }, terminal = GraphTerminal.FAILED).outcome)
        assertEquals(ChatOutcome.FALLBACK_NO_EVIDENCE, outcomeOf({ _, _, _ -> "x [1]" }, chunks = emptyList()).outcome)
        assertEquals(ChatOutcome.FALLBACK_TRANSPORT, outcomeOf({ _, _, _ -> error("unreachable") }).outcome)
        assertEquals(ChatOutcome.FALLBACK_MODEL_ABSTAINED, outcomeOf({ _, _, _ -> "NOT_IN_SOURCES" }).outcome)
        val rejected = outcomeOf({ _, _, _ -> "I have set it for you [1]." })
        assertEquals(ChatOutcome.FALLBACK_REJECTED, rejected.outcome)
        assertEquals(AnswerRejection.ACTION_CLAIM, rejected.rejection)
    }

    /** With no colour understood the advice is quoted, never written by the model. */
    @Test
    fun `a warning light of unknown colour is never handed to the model`() {
        var called = false
        val reports = mutableListOf<ChatLegReport>()
        val l = leg({ _, _, _ -> called = true; "x [1]" }, reports = reports)
        assertEquals(fallbackAnswer, l.answer("what should I do about a warning light", Language.EN))
        assertFalse(called)
        assertEquals(ChatOutcome.FALLBACK_FIXED_ADVICE, reports.single().outcome)
    }

    @Test
    fun `a passage that does not cover the question is never handed to the model`() {
        val offTopic = RetrievedChunk(UUID.randomUUID(), "The fan has seven levels.", docA.toString(), 0.9f)
        var called = false
        val reports = mutableListOf<ChatLegReport>()
        GroundedChatLeg(graph(listOf(offTopic)), ::describe, { _, _, _ -> called = true; "x [1]" }, fallback, observer = { reports += it })
            .answer("how is idle time calculated", Language.EN)
        assertFalse(called)
        assertEquals(ChatOutcome.FALLBACK_NO_EVIDENCE, reports.single().outcome)
    }

    @Test
    fun `not a question, or a live-state question, is not this leg's turn`() {
        var called = false
        val l = leg({ _, _, _ -> called = true; "x [1]" })
        assertNull(l.answer("set the temperature to 22", Language.EN))
        assertNull(l.answer("what is my current speed", Language.EN))
        assertFalse(called)
    }

    @Test
    fun `small talk answers before any model, in the utterance's register`() {
        val reports = mutableListOf<ChatLegReport>()
        val l = leg({ _, _, _ -> error("the model must not be asked") }, reports = reports)
        val hello = assertNotNull(l.smallTalk("assalam o alaikum", null))
        assertEquals(Language.ROMAN_UR, hello.language)
        assertFalse(hello.grounded)
        assertFalse(hello.generated)
        assertNull(l.smallTalk("how is idle time calculated", Language.EN))
        assertEquals(ChatOutcome.SMALL_TALK, reports.single().outcome)
    }
}
