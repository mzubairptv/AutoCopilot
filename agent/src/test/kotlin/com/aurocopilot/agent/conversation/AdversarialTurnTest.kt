package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.DeterministicClock
import com.aurocopilot.agent.FakeVehicleAdapter
import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.Language
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sprint 8 adversarial pass (roadmap §26; Phase 0.5 §26 failure-mode rows driven through the
 * ASSEMBLED production leg — the same fixture-forwarding discipline Sprint 4 pinned for the
 * fake provider: fixtures exercise the real decode path, never a bypass). Every injected
 * failure must land on the §26 default response, leave the §23 audit trail behind, and never
 * produce success wording.
 */
class AdversarialTurnTest {

    private val ids = SequentialIds()
    private val clock = DeterministicClock()

    private fun leg(audit: InMemoryBoundedAuditLog, script: Map<String, String>): Pair<VoiceTurnProcessor, ConversationManager> {
        val manager = ConversationManager(idGenerator = { ids.next() }, clock = { clock.tick() })
        val adapter = FakeVehicleAdapter()
        val registry = CapabilityRegistry().apply { refresh(adapter.getCapabilities()) }
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = { clock.tick() },
        )
        // The audit is forwarded into the provider so the REAL decode path emits (ADR-021 D2).
        val model = FakeSlmProvider(script = script, idGenerator = { ids.next() }, clock = { clock.tick() }, audit = audit)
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
    fun `malformed model output - reject, fallback reply, audited, no success wording`() {
        val audit = InMemoryBoundedAuditLog()
        val (processor, manager) = leg(audit, mapOf("set the temperature to 22" to FakeSlmProvider.MALFORMED_OUTPUT))
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)

        // §26 "model output malformed -> reject": the deterministic not-understood reply —
        // the responder's structural families make success wording impossible (roadmap §30.6).
        assertNotNull(outcome.turnId)
        assertTrue(outcome.response.text.startsWith("Sorry"), "malformed output must fall back, never claim anything")
        assertTrue(assertNotNull(manager.turn(outcome.turnId)).isCompleted, "the turn lifecycle never leaks an open turn")

        // §23 MALFORMED_TOOL_OUTPUT fired through the REAL decode path inside the provider.
        val event = audit.events().single()
        assertEquals(SecurityEventType.MALFORMED_TOOL_OUTPUT, event.type)
        assertEquals(outcome.turnId, event.correlationId)
    }

    @Test
    fun `provider failure - deterministic fallback, MODEL_FAILURE audited, no open turn`() {
        val audit = InMemoryBoundedAuditLog()
        val (processor, manager) = leg(audit, emptyMap()) // empty script -> SlmProviderException
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)

        assertNotNull(outcome.turnId)
        assertTrue(outcome.response.text.startsWith("Sorry"), "the user gets the §30 deterministic fallback")
        assertTrue(assertNotNull(manager.turn(outcome.turnId)).isCompleted)
        assertEquals(SecurityEventType.MODEL_FAILURE, audit.events().single().type)
    }

    @Test
    fun `healthy turn under the same adversarial harness emits nothing and completes`() {
        val audit = InMemoryBoundedAuditLog()
        val (processor, manager) = leg(audit, FakeSlmProvider.defaultScript())
        val sessionId = processor.newSession()

        val outcome = processor.process(sessionId, "set the temperature to 22", 0.98f, Language.EN)

        assertNotNull(outcome.turnId)
        assertTrue(assertNotNull(manager.turn(outcome.turnId)).isCompleted)
        assertTrue(audit.events().isEmpty(), "no failure occurred — the audit log must stay empty")
    }
}
