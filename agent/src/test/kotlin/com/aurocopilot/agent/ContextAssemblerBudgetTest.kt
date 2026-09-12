package com.aurocopilot.agent

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.KnowledgeSource
import com.aurocopilot.agent.context.PreferenceRecord
import com.aurocopilot.agent.context.PreferenceSource
import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.agent.context.UserContext
import com.aurocopilot.agent.context.UserPreferenceSource
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.Value
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Context-assembler budget-trim behavior: when the pack exceeds [tokenBudget], oldest
 * conversation summaries are dropped first; the current turn (the user request) is
 * last-dropped (Part 10, spec §9).
 */
class ContextAssemblerBudgetTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private data class AssemblerHarness(
        val assembler: ContextAssembler,
        val manager: ConversationManager,
        val sessionId: UUID,
        val currentTurnId: UUID,
    )

    private fun harness(
        turnCount: Int,
        tokenBudget: Int,
        knowledgeSource: KnowledgeSource? = null,
        preferenceSource: UserPreferenceSource? = null,
    ): AssemblerHarness {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            tokenBudget = tokenBudget,
            knowledgeSource = knowledgeSource,
            preferenceSource = preferenceSource,
            clock = { clock.tick() },
        )
        val session = manager.createSession()
        var lastTurnId = UUID.randomUUID()
        repeat(turnCount) { index ->
            val turn = manager.startTurn(session.sessionId, "set temperature to $index")
            lastTurnId = turn.turnId
        }
        return AssemblerHarness(assembler, manager, session.sessionId, lastTurnId)
    }

    private fun largeKnowledgeSource(chunkText: String, chunkCount: Int) =
        KnowledgeSource { _, _ ->
            KnowledgeContext(
                chunks = List(chunkCount) { index ->
                    RetrievedChunk(
                        chunkId = UUID.nameUUIDFromBytes("chunk-$index".toByteArray()),
                        text = chunkText,
                        sourceDocId = "doc-$index",
                        score = 0.8f,
                    )
                },
            )
        }

    @Test
    fun largeKnowledgeContextTrimsOldestConversationSummaries() {
        val h = harness(
            turnCount = 10,
            tokenBudget = 128,
            knowledgeSource = largeKnowledgeSource(chunkText = "A".repeat(200), chunkCount = 5),
        )

        val pack = h.assembler.assemble(h.sessionId, h.currentTurnId, "set temperature to 9")

        val turns = pack.conversationContext!!.turns
        assertEquals(h.currentTurnId, turns.last().turnId)
        assertTrue(turns.size < 10, "expected trimming, but got ${turns.size} turns")
    }

    @Test
    fun allSourcesPresentSmallBudgetPreservesCurrentTurn() {
        val preferenceSource = UserPreferenceSource {
            UserContext(
                preferences = mapOf(
                    "preferred_temp" to PreferenceRecord(
                        key = "preferred_temp",
                        value = Value.NumberValue(23.0),
                        confidence = 1.0f,
                        source = PreferenceSource.EXPLICIT,
                    ),
                ),
            )
        }
        val h = harness(
            turnCount = 5,
            tokenBudget = 64,
            knowledgeSource = largeKnowledgeSource(chunkText = "B".repeat(300), chunkCount = 3),
            preferenceSource = preferenceSource,
        )

        val pack = h.assembler.assemble(h.sessionId, h.currentTurnId, "set temperature to 4")

        assertEquals(h.currentTurnId, pack.conversationContext!!.turns.last().turnId)
        assertTrue(pack.knowledgeContext!!.chunks.isNotEmpty())
    }

    @Test
    fun extremeBudgetTrimsToSingleCurrentTurn() {
        val h = harness(
            turnCount = 3,
            tokenBudget = 32,
        )

        val pack = h.assembler.assemble(h.sessionId, h.currentTurnId, "set temperature to 2")

        assertEquals(1, pack.conversationContext!!.turns.size)
        assertEquals(h.currentTurnId, pack.conversationContext!!.turns.single().turnId)
    }
}
