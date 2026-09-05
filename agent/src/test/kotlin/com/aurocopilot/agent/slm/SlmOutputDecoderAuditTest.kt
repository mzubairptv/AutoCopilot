package com.aurocopilot.agent.slm

import com.aurocopilot.agent.SequentialIds
import com.aurocopilot.agent.packFor
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.IntentState
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 8 audit-emission tests (roadmap §26, ADR-021 D2): every decode REJECTION (the §26
 * "model output malformed -> reject" row) is audited as §23 MALFORMED_TOOL_OUTPUT with the
 * turnId as correlationId and VALIDATION_ERROR as the closed domain code. A well-formed
 * decode emits nothing. The audit sink is optional (null = no-op).
 */
class SlmOutputDecoderAuditTest {

    private val ids = SequentialIds()

    private fun decoderWithAudit(audit: InMemoryBoundedAuditLog) =
        SlmOutputDecoder(idGenerator = { ids.next() }, audit = audit)

    @Test
    fun `malformed output is REJECTED and audited as MALFORMED_TOOL_OUTPUT with the turnId`() {
        val audit = InMemoryBoundedAuditLog()
        val decoder = decoderWithAudit(audit)
        val pack = packFor(ids, "set the temperature to 22")

        val output = decoder.decode("""{"intent": "set_hvac_temperature", """, pack)

        assertEquals(IntentState.REJECTED, output.intent.state, "decode stays fail-closed")
        assertNull(output.intent.requestedTool)
        val event = audit.events().single()
        assertEquals(SecurityEventType.MALFORMED_TOOL_OUTPUT, event.type)
        assertEquals(pack.turnId, event.correlationId)
        assertEquals(ErrorType.VALIDATION_ERROR, event.errorType)
    }

    @Test
    fun `well-formed output decodes without any audit event`() {
        val audit = InMemoryBoundedAuditLog()
        val decoder = decoderWithAudit(audit)
        val pack = packFor(ids, "set the temperature to 22")

        val output = decoder.decode(
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature",""" +
                """"confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}""",
            pack,
        )

        assertNull(output.decodeFailureDetail)
        assertTrue(audit.events().isEmpty(), "no refusal occurred — the audit log must stay empty")
    }
}
