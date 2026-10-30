package com.aurocopilot.agent.respond

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.RefusalReason
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sprint 11 (ADR-023 D4): the production [TurnResponder.respondToCommand] routing — every
 * executor outcome lands in a closed reply family, and NONE but the licensed verified path
 * can produce success wording (Phase 0.5 §14).
 *
 * Fixtures build the exact spec shapes (real [VerificationRecord] / [PolicyDecision]
 * construction paths), never hand-rolled stand-ins.
 */
class TurnResponderCommandOutcomeTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("outcome-${idCounter++}".toByteArray())

    private val responder = TurnResponder()

    private fun verified(state: VerificationState): CommandResult.Verified {
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = nextId(),
            correlationId = nextId(),
            capability = "HVAC_TEMPERATURE_CONTROL",
            action = com.aurocopilot.domain.CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = nextId(),
            timestamp = t0,
            timeout = 10_000,
        )
        val pending = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.BOUNDED_POLLING,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = com.aurocopilot.domain.ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = t0,
        )
        val record = pending
            .transitionTo(com.aurocopilot.domain.VerificationState.OBSERVING, t0)
            .withObservation(Value.NumberValue(24.0), state, t0)
        return CommandResult.Verified(command = command, record = record)
    }

    private fun denied(reason: ErrorType): CommandResult.Denied {
        val decision = PolicyDecision(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            decisionId = nextId(),
            toolCallId = nextId(),
            outcome = PolicyOutcome.DENY,
            denyReason = reason,
            confirmationCorrelationId = null,
            authorizationRef = null,
            timestamp = t0,
        )
        // ADR-067: the reply text still routes off the WIRE reason (`decision.denyReason`), so the
        // taxonomy member is null here on purpose — this fixture's turn wording does not depend on
        // it, and passing a member would suggest the responder reads one.
        return CommandResult.Denied(decision, permissionDenial = null)
    }

    @Test
    fun `verified result routes to the licensed success family`() {
        val response = responder.respondToCommand(verified(VerificationState.MATCHED), Language.EN)
        assertEquals(ResponseMode.CONFIRM_RESULT, response.mode)
        assertTrue(response.text.startsWith("Done — "))
    }

    @Test
    fun `executed-unverified never claims success`() {
        // Build an ExecutedUnverified by hand-wrapping a MISMATCH record in the Verified
        // shape's sibling type directly (same construction path as the executor).
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = nextId(),
            correlationId = nextId(),
            capability = "HVAC_TEMPERATURE_CONTROL",
            action = com.aurocopilot.domain.CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = nextId(),
            timestamp = t0,
            timeout = 10_000,
        )
        val record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.BOUNDED_POLLING,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = com.aurocopilot.domain.ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = t0,
        ).transitionTo(com.aurocopilot.domain.VerificationState.OBSERVING, t0)
            .withObservation(Value.NumberValue(27.0), VerificationState.MISMATCH, t0)
        val result = CommandResult.ExecutedUnverified(command = command, record = record)

        val response = responder.respondToCommand(result, Language.EN)

        assertEquals(ResponseMode.CONFIRM_RESULT, response.mode)
        assertTrue(
            !response.text.contains("Done"),
            "unverified outcome must never claim success, was: ${response.text}",
        )
        assertTrue(response.text.contains("couldn't confirm"))
    }

    @Test
    fun `denied routes by deny reason - validation to clarification permission-capability to unsupported`() {
        val validation = responder.respondToCommand(denied(ErrorType.VALIDATION_ERROR), Language.EN)
        assertEquals("Could you please tell me more clearly what you'd like me to do?", validation.text)

        val permission = responder.respondToCommand(denied(ErrorType.PERMISSION_ERROR), Language.EN)
        assertEquals("That isn't something I can do yet.", permission.text)

        val capability = responder.respondToCommand(denied(ErrorType.CAPABILITY_ERROR), Language.EN)
        assertEquals("That isn't something I can do yet.", capability.text)
    }

    @Test
    fun `confirmation required routes to the confirmation family`() {
        val decision = PolicyDecision(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            decisionId = nextId(),
            toolCallId = nextId(),
            outcome = PolicyOutcome.NEEDS_CONFIRMATION,
            denyReason = null,
            confirmationCorrelationId = nextId(),
            authorizationRef = null,
            timestamp = t0,
        )
        val response = responder.respondToCommand(CommandResult.ConfirmationRequired(decision), Language.EN)
        assertTrue(response.text.contains("confirm"))
        assertEquals(ResponseMode.ASK_CLARIFICATION, response.mode)
    }

    @Test
    fun `refused routes to the honest refusal family`() {
        val response = responder.respondToCommand(
            CommandResult.Refused(RefusalReason.EXECUTION_FAILED, commandId = null),
            Language.EN,
        )
        assertEquals("I couldn't complete that request.", response.text)
        assertTrue(!response.text.contains("Done"))
    }

    @Test
    fun `read result reports the observed value without outcome claims`() {
        val response = responder.respondToCommand(
            CommandResult.ReadResult(toolCallId = nextId(), observed = Value.NumberValue(22.0)),
            Language.EN,
        )
        assertEquals("Currently — 22.0", response.text)
        assertTrue(!response.text.contains("Done"))
    }

    @Test
    fun `close match verified still worded as a caveat through the router`() {
        val response = responder.respondToCommand(verified(VerificationState.CLOSE_MATCH), Language.EN)
        // ADR-113: the caveat states the requested value as said ("24 °C"), not "24.0".
        assertTrue(response.text.contains("close to your requested 24 °C"), response.text)
        assertTrue(response.text.startsWith("Done — "))
    }

    @Test
    fun `routing is register aware`() {
        val roman = responder.respondToCommand(
            CommandResult.Refused(RefusalReason.EXECUTION_FAILED, commandId = null),
            Language.ROMAN_UR,
        )
        assertEquals(Language.ROMAN_UR, roman.language)
        assertEquals("Ye request poori nahi ho saki.", roman.text)

        val script = responder.respondToCommand(
            CommandResult.Refused(RefusalReason.EXECUTION_FAILED, commandId = null),
            Language.UR_SCRIPT,
        )
        assertEquals(Language.UR_SCRIPT, script.language)
    }

    @Test
    fun `non-licensing verified result is structurally defused to the unverified family`() {
        // Defense-in-depth arm of respondToCommand: a Verified carrying a non-licensing
        // record (e.g. UNKNOWN) must land in the unverified family, NOT throw past the
        // router and NOT speak success.
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = nextId(),
            correlationId = nextId(),
            capability = "HVAC_VERIFIED_RESULT",
            action = com.aurocopilot.domain.CommandAction.SET,
            arguments = emptyMap(),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = nextId(),
            timestamp = t0,
            timeout = 10_000,
        )
        val record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.BOUNDED_POLLING,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = com.aurocopilot.domain.ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = t0,
        ).transitionTo(com.aurocopilot.domain.VerificationState.UNKNOWN, t0)
        val result = CommandResult.Verified(command = command, record = record)

        val response = responder.respondToCommand(result, Language.EN)

        assertTrue(!response.text.contains("Done"))
        assertTrue(response.text.contains("couldn't confirm"))
    }
}
