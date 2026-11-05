package com.aurocopilot.agent.respond

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.DenyReason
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
        // ADR-067 / ADR-131: an unclassified denial. With no member and no capability the responder has
        // nothing specific to state, so this fixture pins the generic families.
        return CommandResult.Denied(decision, permissionDenial = null)
    }

    private fun deniedFor(reason: ErrorType, member: DenyReason?): CommandResult.Denied =
        CommandResult.Denied(denied(reason).decision, permissionDenial = member)

    /** ADR-131: every refusal of a named control says what was refused and that nothing changed. */
    @Test
    fun `a classified denial of a named control says what was refused and that nothing changed`() {
        fun reply(result: CommandResult.Denied, capability: String = "HVAC_POWER_CONTROL", language: Language = Language.EN) =
            responder.respondToCommand(result, language, capability = capability).text

        for (member in listOf(
            DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL,
            DenyReason.PERMISSION_NOT_GRANTED,
            DenyReason.PERMISSION_NOT_DECLARED,
        )) {
            assertEquals(
                "This app isn't permitted to control climate on this car, so nothing was changed.",
                reply(deniedFor(ErrorType.PERMISSION_ERROR, member)),
            )
        }
        assertEquals(
            "This app can't control the audio on this car, so nothing was changed.",
            reply(deniedFor(ErrorType.CAPABILITY_ERROR, null), capability = "AUDIO_VOLUME_CONTROL"),
        )
        assertEquals(
            "Is app ko is gaari mein AC aur temperature control karne ki ijazat nahi — kuch nahi badla.",
            reply(deniedFor(ErrorType.PERMISSION_ERROR, DenyReason.PERMISSION_NOT_GRANTED), language = Language.ROMAN_UR),
        )
        assertEquals(
            "یہ ایپ اس گاڑی میں آڈیو کنٹرول نہیں کر سکتی — کچھ نہیں بدلا۔",
            reply(deniedFor(ErrorType.CAPABILITY_ERROR, null), capability = "AUDIO_VOLUME_CONTROL", language = Language.UR_SCRIPT),
        )
    }

    /** ADR-067's rule at the reply: "we could not determine it" is never spoken as a refusal. */
    @Test
    fun `an undetermined permission state is not worded as a refusal`() {
        val text = responder.respondToCommand(
            deniedFor(ErrorType.PERMISSION_ERROR, DenyReason.PERMISSION_STATE_UNKNOWN),
            Language.EN,
            capability = "HVAC_FAN_CONTROL",
        ).text
        assertEquals("I can't confirm this app may control climate on this car, so nothing was changed.", text)
    }

    @Test
    fun `no denial ever claims success and a validation denial keeps its clarification`() {
        val clarify = responder.respondToCommand(
            deniedFor(ErrorType.VALIDATION_ERROR, null),
            Language.EN,
            capability = "HVAC_FAN_CONTROL",
        )
        assertEquals("Could you please tell me more clearly what you'd like me to do?", clarify.text)
        DenyReason.entries.forEach { member ->
            val text = responder.respondToCommand(deniedFor(member.errorType, member), Language.EN, capability = "HVAC_FAN_CONTROL").text
            assertTrue(!text.contains("Done"), "$member claimed success: $text")
        }
    }

    /** ADR-131: a spoken "Done" has no chip beside it, so the sentence itself says it was a simulation. */
    @Test
    fun `a verified reply on a simulated vehicle says so in its register`() {
        val simulated = TurnResponder(simulatedVehicle = true)
        val english = simulated.respondToCommand(verified(VerificationState.MATCHED), Language.EN).text
        assertTrue(english.startsWith("Done — "), english)
        assertTrue(english.endsWith("(Simulated data, not from a real vehicle.)"), english)
        assertTrue(simulated.respondToCommand(verified(VerificationState.MATCHED), Language.ROMAN_UR).text.endsWith("(Yeh simulated data hai, asli gaari ka nahi.)"))
        assertTrue(simulated.respondToCommand(verified(VerificationState.MATCHED), Language.UR_SCRIPT).text.endsWith("(یہ مصنوعی ڈیٹا ہے، اصل گاڑی کا نہیں۔)"))
        assertTrue("Simulated" !in responder.respondToCommand(verified(VerificationState.MATCHED), Language.EN).text, "the default labels nothing")
    }

    @Test
    fun `a state read-out on a simulated vehicle says so and the default labels nothing`() {
        val reading = listOf("HVAC_FAN_CONTROL" to Value.NumberValue(3.0))
        assertTrue(TurnResponder(simulatedVehicle = true).groupReadOut(reading, Language.EN).text.endsWith("(Simulated data, not from a real vehicle.)"))
        assertTrue("Simulated" !in responder.groupReadOut(reading, Language.EN).text)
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
        // ADR-133: a reading is stated against the request.
        assertEquals(
            "I couldn't confirm that took effect — the temperature reads 27 °C, and you asked for 24 °C. Please double-check the setting.",
            response.text,
        )
    }

    /** ADR-133: "close" is reported as what the car read, and with no reading nothing is invented. */
    @Test
    fun `a close match or a timeout is never success and only a reading is stated`() {
        val command = verified(VerificationState.MATCHED).command
        fun pending() = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.BOUNDED_POLLING,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = com.aurocopilot.domain.ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = t0,
        ).transitionTo(VerificationState.OBSERVING, t0)

        val close = CommandResult.ExecutedUnverified(command, pending().withObservation(Value.NumberValue(25.5), VerificationState.CLOSE_MATCH, t0))
        assertEquals(
            "I couldn't confirm that took effect — the temperature reads 25.5 °C, and you asked for 24 °C. Please double-check the setting.",
            responder.respondToCommand(close, Language.EN).text,
        )
        assertEquals(
            "Tasdeeq nahi ho saki — temperature abhi 25.5 °C hai, aap ne 24 °C kaha tha. Meharbani kar ke check kar lein.",
            responder.respondToCommand(close, Language.ROMAN_UR).text,
        )

        val timedOut = CommandResult.ExecutedUnverified(command, pending().withObservation(null, VerificationState.TIMEOUT, t0))
        assertEquals(
            "I couldn't confirm that took effect — please double-check the setting.",
            responder.respondToCommand(timedOut, Language.EN).text,
        )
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

    /** ADR-133: even a Verified carrying CLOSE_MATCH, which the executor no longer produces, gets no "Done". */
    @Test
    fun `a close match wrapped as verified is defused to the unverified family`() {
        val response = responder.respondToCommand(verified(VerificationState.CLOSE_MATCH), Language.EN)
        assertTrue(!response.text.contains("Done"), response.text)
        assertTrue(response.text.contains("couldn't confirm"), response.text)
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
