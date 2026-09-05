package com.aurocopilot.agent

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.context.CoarseIntentSketch
import com.aurocopilot.agent.context.DrivingContextSource
import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.KnowledgeSource
import com.aurocopilot.agent.context.UserPreferenceSource
import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.agent.context.UserContext
import com.aurocopilot.agent.conversation.ConversationManager
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Context Assembler tests (roadmap §22 "context assembly"): spec §9 ContextPack
 * composition from the stores that exist (vehicle state via the port, capability
 * registry, conversation history), the Part 10 selective-domain rule, the
 * named-but-empty Sprint 5 seams, and fail-closed behavior.
 */
class ContextAssemblerTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun assembler(
        adapter: FakeVehicleAdapter = FakeVehicleAdapter(),
        knowledgeSource: KnowledgeSource? = null,
        preferenceSource: UserPreferenceSource? = null,
        drivingContextSource: DrivingContextSource? = null,
        tokenBudget: Int = ContextAssembler.DEFAULT_TOKEN_BUDGET,
    ): Pair<ContextAssembler, ConversationManager> {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            tokenBudget = tokenBudget,
            knowledgeSource = knowledgeSource,
            preferenceSource = preferenceSource,
            drivingContextSource = drivingContextSource,
            clock = { clock.tick() },
        )
        return assembler to manager
    }

    @Test
    fun `pack carries vehicle subset for the sketch's domains - never the full registry`() {
        val (assembler, manager) = assembler()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "set the temperature to 22")

        val pack = assembler.assemble(session.sessionId, turn.turnId, "set the temperature to 22")

        assertEquals(CURRENT_SCHEMA_VERSION, pack.schemaVersion)
        assertEquals(turn.turnId, pack.turnId)
        assertEquals(listOf("HVAC"), pack.coarseDomains)
        // Part 10 / spec §9: relevant-domain subset only.
        val capabilityIds = pack.vehicleContext?.capabilities?.map { it.id }
        assertEquals(listOf("HVAC_TEMPERATURE_CONTROL", "HVAC_POWER_CONTROL", "HVAC_FAN_CONTROL"), capabilityIds)
        assertTrue(pack.vehicleContext?.properties?.containsKey("HVAC_TEMPERATURE_CONTROL") == true)
        assertTrue(pack.vehicleContext?.properties?.containsKey("AUDIO_VOLUME_CONTROL") == false)
        // Live value from the adapter port, not a fabricated default.
        assertEquals(
            Value.NumberValue(22.0),
            pack.vehicleContext?.properties?.get("HVAC_TEMPERATURE_CONTROL")?.current,
        )
    }

    @Test
    fun `current utterance rides the last conversation summary (attribution channel)`() {
        val (assembler, manager) = assembler()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "AC 22 pe kar do")

        val pack = assembler.assemble(session.sessionId, turn.turnId, "AC 22 pe kar do")

        val conversation = pack.conversationContext
        assertNotNull(conversation)
        assertEquals(session.sessionId, conversation.sessionId)
        assertEquals(1, conversation.turns.size)
        assertEquals(turn.turnId, conversation.turns.single().turnId)
        assertEquals("AC 22 pe kar do", conversation.turns.single().utteranceSummary)
    }

    @Test
    fun `no-match sketch falls back to the general vehicle domain`() {
        val (assembler, manager) = assembler()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "hello there")

        val pack = assembler.assemble(session.sessionId, turn.turnId, "hello there")

        assertEquals(listOf(CoarseIntentSketch.DOMAIN_VEHICLE), pack.coarseDomains)
    }

    @Test
    fun `Roman-Urdu and code-switched phrasings reach the same domain space`() {
        val (assembler, manager) = assembler()
        val session = manager.createSession()

        val turnUr = manager.startTurn(session.sessionId, "garam ho rahi hai")
        val packUr = assembler.assemble(session.sessionId, turnUr.turnId, "garam ho rahi hai")
        assertEquals("HVAC", packUr.coarseDomains.single())

        val turnMixed = manager.startTurn(session.sessionId, "volume thanda karo nahi awaaz barhao")
        val packMixed = assembler.assemble(session.sessionId, turnMixed.turnId, "volume thanda karo nahi awaaz barhao")
        assertTrue("AUDIO" in packMixed.coarseDomains)
        assertTrue("HVAC" in packMixed.coarseDomains)
    }

    @Test
    fun `Sprint 5 seams are named but empty - absent sources leave the spec §9 fields null`() {
        val (assembler, manager) = assembler()
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "set the temperature to 22")

        val pack = assembler.assemble(session.sessionId, turn.turnId, "set the temperature to 22")

        // NO RAG yet (Sprint 5): knowledgeContext null, never fabricated.
        assertNull(pack.knowledgeContext)
        assertNull(pack.userContext)
        assertNull(pack.drivingContext)
        // Temporal context IS derivable today (L3, Part 11).
        assertNotNull(pack.temporalContext)
        assertTrue(pack.temporalContext!!.dayOfWeek in listOf(
            "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY",
        ))
    }

    @Test
    fun `a consulted knowledge source returning null stays null - never a placeholder`() {
        val (assembler, manager) = assembler(knowledgeSource = KnowledgeSource { _, _ -> null })
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "what is the hvac state")
        val pack = assembler.assemble(session.sessionId, turn.turnId, "what is the hvac state")
        assertNull(pack.knowledgeContext)
    }

    @Test
    fun `present sources flow into the pack (Sprint 5 readiness)`() {
        val chunk = RetrievedChunk(
            chunkId = ids.next(),
            text = "ECO mode reduces compressor load.",
            sourceDocId = "manual-eco",
            score = 0.87f,
        )
        val (assembler, manager) = assembler(
            knowledgeSource = KnowledgeSource { utterance, domains ->
                if ("HVAC" in domains) KnowledgeContext(chunks = listOf(chunk)) else null
            },
            preferenceSource = UserPreferenceSource {
                UserContext(
                    preferences = mapOf(
                        "preferred_hvac_temperature" to com.aurocopilot.agent.context.PreferenceRecord(
                            key = "preferred_hvac_temperature",
                            value = Value.NumberValue(23.0),
                            confidence = 0.9f,
                            source = com.aurocopilot.agent.context.PreferenceSource.EXPLICIT,
                        ),
                    ),
                )
            },
            drivingContextSource = DrivingContextSource {
                com.aurocopilot.agent.context.DrivingContext(
                    speed = Value.NumberValue(0.0),
                    gear = null,
                )
            },
        )
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "set the temperature to 22")

        val pack = assembler.assemble(session.sessionId, turn.turnId, "set the temperature to 22")

        assertEquals(1, pack.knowledgeContext?.chunks?.size)
        assertEquals(23.0, pack.userContext?.preferences?.getValue("preferred_hvac_temperature")?.let { pref ->
            (pref.value as Value.NumberValue).v
        })
        assertEquals(Value.NumberValue(0.0), pack.drivingContext?.speed)
    }

    @Test
    fun `assembling for a turn that was never started fails closed`() {
        val (assembler, manager) = assembler()
        val session = manager.createSession()
        val untrackedTurnId = UUID.randomUUID()
        assertFailsWith<IllegalArgumentException> {
            assembler.assemble(session.sessionId, untrackedTurnId, "set the temperature to 22")
        }
    }

    @Test
    fun `budget trim drops oldest summaries first and never the current turn`() {
        val (assembler, manager) = assembler(tokenBudget = 120)
        val session = manager.createSession()
        repeat(4) { index ->
            val turn = manager.startTurn(session.sessionId, "filler utterance number $index")
            manager.completeTurn(turn.turnId)
        }
        val current = manager.startTurn(session.sessionId, "AC 22 pe kar do")

        val pack = assembler.assemble(session.sessionId, current.turnId, "AC 22 pe kar do")

        assertTrue(
            estimateRoughTokens(pack) <= pack.tokenBudget,
            "estimate=${estimateRoughTokens(pack)} budget=${pack.tokenBudget} " +
                "turns=${pack.conversationContext?.turns?.size} " +
                "props=${pack.vehicleContext?.properties?.keys} " +
                "caps=${pack.vehicleContext?.capabilities?.map { it.id }}",
        )
        val turns = pack.conversationContext?.turns
        assertNotNull(turns)
        assertTrue(turns.size < 5)
        // The user request always survives (highest relevance, last-dropped).
        assertEquals(current.turnId, turns.last().turnId)
        assertEquals("AC 22 pe kar do", turns.last().utteranceSummary)
    }

    private fun estimateRoughTokens(pack: com.aurocopilot.agent.context.ContextPack): Int {
        var chars = 0
        pack.conversationContext?.turns?.forEach { chars += it.utteranceSummary.length + 16 }
        pack.vehicleContext?.properties?.forEach { (id, state) ->
            chars += id.length + state.current.toString().length + 16
        }
        pack.vehicleContext?.capabilities?.forEach { chars += it.id.length + it.category.length + 24 }
        return (chars + 3) / 4
    }

    /**
     * ADR-019 D2, consumer side: getVehicleState is whole-snapshot fail-closed, and the
     * assembler must PROPAGATE the failure — the assembly fails loudly rather than
     * producing a pack that silently omits live vehicle truth (a model asked to command
     * HVAC without HVAC state would answer from memory, which the architecture forbids).
     */
    @Test
    fun `a failing vehicle-state read propagates - no pack is assembled on a hole in the snapshot`() {
        val ids2 = SequentialIds()
        val failingAdapter = object : VehicleAdapter by FakeVehicleAdapter() {
            override fun getVehicleState(): com.aurocopilot.domain.VehicleStateSnapshot =
                throw com.aurocopilot.domain.VehicleAdapterException(
                    com.aurocopilot.domain.VehicleError(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        errorId = ids2.next(),
                        type = com.aurocopilot.domain.ErrorType.VEHICLE_ERROR,
                        internalDetail = "snapshot read failed mid-walk",
                        userTemplateKey = "error.vehicle_error",
                        correlationId = null,
                        layer = "L8",
                        timestamp = Instant.now(),
                    ),
                )
        }
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val registry = CapabilityRegistry().apply { refresh(failingAdapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = failingAdapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        val session = manager.createSession()
        val turn = manager.startTurn(session.sessionId, "set the temperature to 22")

        val thrown = assertFailsWith<com.aurocopilot.domain.VehicleAdapterException> {
            assembler.assemble(session.sessionId, turn.turnId, "set the temperature to 22")
        }
        assertTrue("snapshot read failed" in thrown.error.internalDetail)
    }

    /**
     * Budget-trim invariant, negative form: under an extreme budget every OLDER summary is
     * dropped and the CURRENT turn's summary is never the one removed — the pack may exceed
     * the budget, but the user request is never trimmed away (Part 10 relevance order).
     */
    @Test
    fun `an extreme budget drops all older summaries and still never the current turn`() {
        val (assembler, manager) = assembler(tokenBudget = 1)
        val session = manager.createSession()
        repeat(3) { index ->
            val turn = manager.startTurn(session.sessionId, "old utterance $index")
            manager.completeTurn(turn.turnId)
        }
        val current = manager.startTurn(session.sessionId, "AC 22 pe kar do")

        val pack = assembler.assemble(session.sessionId, current.turnId, "AC 22 pe kar do")

        val turns = pack.conversationContext?.turns
        assertNotNull(turns)
        assertEquals(1, turns.size)
        assertEquals(current.turnId, turns.single().turnId)
        assertEquals("AC 22 pe kar do", turns.single().utteranceSummary)
    }
}
