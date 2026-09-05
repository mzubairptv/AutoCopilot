package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 8 audit-emission tests (roadmap §26, ADR-021 D2): a provider-level SLM failure
 * (the §30 "SLM failure" row) is audited as §23 MODEL_FAILURE with the turnId as
 * correlationId and the provider's own closed error type. A scripted provider that raises
 * `SlmProviderException` exercises the exact production catch path in [VoiceTurnProcessor].
 */
class VoiceTurnProcessorAuditTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun processorWithAudit(audit: InMemoryBoundedAuditLog): Pair<VoiceTurnProcessor, ConversationManager> {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        // Empty script: FakeSlmProvider never guesses and raises SlmProviderException.
        val model = FakeSlmProvider(script = emptyMap(), idGenerator = { ids.next() }, clock = { clock.tick() })
        val processor = VoiceTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = model,
            responder = TurnResponder(),
            normalizer = TextNormalizer(),
            audit = audit,
        )
        return processor to manager
    }

    @Test
    fun `SLM provider failure is audited as MODEL_FAILURE correlated to the open turn`() {
        val audit = InMemoryBoundedAuditLog()
        val (processor, manager) = processorWithAudit(audit)
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)

        val turnId = assertNotNull(outcome.turnId, "a model failure still opens and completes the turn (§30)")
        assertTrue(outcome.response.text.startsWith("Sorry"), "the user gets the deterministic fallback reply")
        assertNotNull(manager.turn(turnId)).isCompleted // the turn lifecycle never leaks an open turn

        val event = audit.events().single()
        assertEquals(SecurityEventType.MODEL_FAILURE, event.type)
        assertEquals(turnId, event.correlationId, "the model failure is correlated to the turn it failed on")
        assertEquals(ErrorType.AI_ERROR, event.errorType, "the provider's own closed error type is carried")
    }

    @Test
    fun `a successful turn emits no model-failure event`() {
        val audit = InMemoryBoundedAuditLog()
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        val model = FakeSlmProvider(
            script = FakeSlmProvider.defaultScript(),
            idGenerator = { ids.next() },
            clock = { clock.tick() },
        )
        val processor = VoiceTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = model,
            responder = TurnResponder(),
            normalizer = TextNormalizer(),
            audit = audit,
        )
        val sessionId = processor.newSession()
        val outcome = processor.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)
        assertNotNull(outcome.turnId)
        assertTrue(audit.events().isEmpty(), "no model failure occurred — the audit log must stay empty")
    }
}
