package com.aurocopilot.agent.chat

import com.aurocopilot.agent.conversation.KnowledgeRegisterTexts
import com.aurocopilot.agent.conversation.KnowledgeSource
import com.aurocopilot.agent.conversation.KnowledgeTurnAnswer
import com.aurocopilot.agent.conversation.KnowledgeTurnLeg
import com.aurocopilot.agent.conversation.RagKnowledgeTurnLeg
import com.aurocopilot.agent.graph.AgentGraphPort
import com.aurocopilot.agent.graph.AgentGraphRequest
import com.aurocopilot.agent.graph.GraphTerminal
import com.aurocopilot.domain.Language
import com.aurocopilot.rag.PassageRelevance
import com.aurocopilot.rag.OkfMarkdownBundle
import java.util.UUID

/** What one chat-leg answer turned out to be — for the eval, the audit trail and the tests (closed). */
enum class ChatOutcome {
    /** The model wrote the answer and the validator accepted it. */
    GENERATED,

    /** A closed-table nicety; no model. */
    SMALL_TALK,

    /** No generator is bound (the deterministic default build): the extractive answer. */
    FALLBACK_NO_GENERATOR,

    /** A warning light whose colour was not understood: the documents' own words, no model. */
    FALLBACK_FIXED_ADVICE,

    /** The context graph did not end in SUCCESS: the extractive answer. */
    FALLBACK_GRAPH,

    /** No retrieved passage covered the question: the extractive leg's own (abstaining) answer. */
    FALLBACK_NO_EVIDENCE,

    /** The engine failed (unreachable, timed out, malformed): the extractive answer. */
    FALLBACK_TRANSPORT,

    /** The model said the sources hold no answer although they cover the question: the extractive quote. */
    FALLBACK_MODEL_ABSTAINED,

    /** The validator rejected the completion ([ChatLegReport.rejection] says why): the extractive answer. */
    FALLBACK_REJECTED,
}

/** One leg decision, reported to [GroundedChatLeg]'s observer. Holds no utterance text (§22). */
data class ChatLegReport(val outcome: ChatOutcome, val rejection: AnswerRejection? = null, val passages: Int = 0)

/**
 * ADR-104 (ACR-C1): grounded on-device chat — the knowledge leg upgraded from quoting to answering,
 * with the extractive leg as its floor.
 *
 * For a question the tool chain did not take (the spine calls knowledge legs only on no-command exits):
 *
 *  1. **Orchestrate.** The LangGraph-style context graph ([AgentGraphPort]) routes the question and
 *     gathers context — OKF knowledge through hybrid retrieval + rerank, reconciled against the live
 *     vehicle registry (registry beats the manual on this car's features), suspected injection
 *     dropped — plus recent conversation lines for follow-ups.
 *  2. **Ground.** A retrieved section is usable only if it covers the question's content terms (the
 *     extractive leg's own gate); at most [MAX_PASSAGES] are numbered for the model.
 *  3. **Generate.** [TextGenerationPort] writes a short answer from those passages only.
 *  4. **Validate.** [GroundedAnswerValidator]: a valid citation, no action claim, no link, no prompt
 *     echo — or the answer is not shown.
 *  5. **Fall back.** Any failure on the way (no generator, graph, transport, rejection, a model that
 *     abstains on evidence that covers the question) answers with the extractive [fallback] — the
 *     answer this platform gave before this leg existed. The worst case is today's behaviour.
 *
 * Live-state questions are declined exactly as before (the analytics leg and the tools own them),
 * and nothing here can act: the leg holds no tool, command or policy reference, and its generated
 * text is reference prose with its sources.
 */
class GroundedChatLeg(
    private val contextGraph: AgentGraphPort,
    private val describe: (chunkId: UUID, documentId: UUID) -> RagKnowledgeTurnLeg.SectionDescription?,
    private val generator: TextGenerationPort?,
    private val fallback: KnowledgeTurnLeg,
    private val maxTokens: Int = DEFAULT_MAX_TOKENS,
    private val observer: ((ChatLegReport) -> Unit)? = null,
    /** ADR-161: the check a passage must pass to reach the model; the same one the extractive leg uses. */
    private val relevance: PassageRelevance = PassageRelevance.TERM_COVERAGE,
) : KnowledgeTurnLeg {

    override fun smallTalk(utterance: String, language: Language?): KnowledgeTurnAnswer? {
        val kind = SmallTalk.classify(utterance) ?: return null
        val register = language ?: SmallTalk.registerOf(utterance)
        report(ChatOutcome.SMALL_TALK)
        return KnowledgeTurnAnswer(text = SmallTalk.reply(kind, register), language = register, grounded = false, sources = emptyList())
    }

    override fun answer(utterance: String, language: Language?): KnowledgeTurnAnswer? {
        if (!RagKnowledgeTurnLeg.isQuestion(utterance)) return null
        if (RagKnowledgeTurnLeg.isLiveStateQuestion(utterance)) return null
        val engine = generator ?: return fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_NO_GENERATOR))

        if (RagKnowledgeTurnLeg.isColourlessWarningQuestion(utterance)) return fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_FIXED_ADVICE))

        val run = contextGraph.execute(AgentGraphRequest(utterance, UUID.randomUUID(), UUID.randomUUID()))
        if (run.terminal != GraphTerminal.SUCCESS) return fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_GRAPH))

        // ADR-106: coverage in the better of two views — as written (an Urdu question over an Urdu
        // section) or bridged to English by the closed glossary; unknown words stay uncovered.
        val usable = run.state.knowledge?.chunks.orEmpty()
            .filter { relevance.coverage(utterance, it.text) >= MIN_COVERAGE }
            .mapNotNull { chunk ->
                val documentId = runCatching { UUID.fromString(chunk.sourceDocId) }.getOrNull() ?: return@mapNotNull null
                describe(chunk.chunkId, documentId)?.let { chunk to it }
            }
            .distinctBy { (_, d) -> d.title }
            .take(MAX_PASSAGES)
        if (usable.isEmpty()) return fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_NO_EVIDENCE))

        // ADR-106 follow-up: answered in the script of its sources — a mixed-script question answered
        // from Urdu sections is written (and validated) in Urdu script, never as Roman Urdu that no
        // Urdu passage can support word for word.
        val register = RagKnowledgeTurnLeg.replyRegisterFor(language ?: RagKnowledgeTurnLeg.registerOf(utterance), usable.first().first.text)
        val passages = usable.mapIndexed { i, (chunk, d) ->
            GroundingPassage(index = i + 1, title = d.title, text = OkfMarkdownBundle.bodyOf(chunk.text, d.title))
        }
        val prompt = ChatPromptBuilder.build(utterance, register, passages, run.state.conversationNotes)
        val raw = try {
            engine.generate(prompt.system, prompt.user, maxTokens)
        } catch (_: Exception) {
            return fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_TRANSPORT, passages = passages.size))
        }
        return when (val verdict = GroundedAnswerValidator.validate(raw, passages.map { "${it.title}: ${it.text}" }, utterance, register)) {
            is AnswerVerdict.Rejected ->
                fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_REJECTED, verdict.reason, passages.size))
            AnswerVerdict.NotInSources ->
                fallback(utterance, language, ChatReportOf(ChatOutcome.FALLBACK_MODEL_ABSTAINED, passages = passages.size))
            is AnswerVerdict.Accepted -> {
                val shown = verdict.text
                val cited = verdict.cited.map { usable[it - 1].second }
                val escalate = cited.any { it.safetyCritical }
                val texts = KnowledgeRegisterTexts.of(register)
                report(ChatOutcome.GENERATED, passages = passages.size)
                KnowledgeTurnAnswer(
                    text = if (escalate) shown + "\n\n" + texts.safetyEscalation else shown,
                    language = register,
                    grounded = true,
                    sources = cited.map { KnowledgeSource(it.title, it.conceptId, it.trustLevel) },
                    safetyEscalation = escalate,
                    generated = true,
                )
            }
        }
    }

    private fun fallback(utterance: String, language: Language?, why: ChatLegReport): KnowledgeTurnAnswer? {
        observer?.invoke(why)
        return fallback.answer(utterance, language)
    }

    private fun report(outcome: ChatOutcome, passages: Int = 0) = observer?.invoke(ChatLegReport(outcome, passages = passages))

    @Suppress("FunctionName")
    private fun ChatReportOf(outcome: ChatOutcome, rejection: AnswerRejection? = null, passages: Int = 0) =
        ChatLegReport(outcome, rejection, passages)

    companion object {
        /** Passages numbered for the model at most. */
        const val MAX_PASSAGES: Int = 3

        /** The answer budget: three short sentences with citations fit comfortably. */
        const val DEFAULT_MAX_TOKENS: Int = 160

        /** Same coverage floor the extractive leg cites at. */
        const val MIN_COVERAGE: Double = RagKnowledgeTurnLeg.MIN_EVIDENCE_COVERAGE
    }
}
