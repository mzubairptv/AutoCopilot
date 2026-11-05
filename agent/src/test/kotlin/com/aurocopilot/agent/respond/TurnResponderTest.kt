package com.aurocopilot.agent.respond

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.EntityValue
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.tooling.CommandResult
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * TurnResponder tests (ADR-020 D2, Option A): the closed reply family set, register
 * adaptation (§29), and the no-success-claim rule.
 */
class TurnResponderTest {

    private val responder = TurnResponder()

    private fun intent(
        state: IntentState = IntentState.PARSED,
        requestedTool: String? = "set_hvac_temperature",
        intentName: String = "set_hvac_temperature",
        ambiguity: AmbiguityState = AmbiguityState.UNRESOLVED,
        responseMode: ResponseMode = ResponseMode.CONFIRM_RESULT,
        language: Language = Language.EN,
        arguments: Map<String, Value> = mapOf("temperature" to Value.NumberValue(22.0)),
    ): Intent = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = UUID.randomUUID(),
        turnId = UUID.randomUUID(),
        userRequestId = UUID.randomUUID(),
        intent = intentName,
        target = "HVAC",
        entities = mapOf("temperature" to EntityValue.NumberValue(22.0)),
        arguments = arguments,
        contextRequirements = emptyList(),
        requestedTool = requestedTool,
        confidence = 0.9f,
        ambiguityState = ambiguity,
        responseMode = responseMode,
        rawUtterance = "set the temperature to 22",
        language = language,
        state = state,
        timestamp = Instant.now(),
    )

    // ------------------------------------------------------------ §30 families

    @Test
    fun `rejected output maps to not-understood with ask-clarification mode`() {
        val response = responder.respondTo(intent(state = IntentState.REJECTED, requestedTool = null), Language.EN)

        assertEquals(Language.EN, response.language)
        assertEquals(ResponseMode.ASK_CLARIFICATION, response.mode)
        assertEquals("Sorry, I didn't understand that. Could you rephrase it?", response.text)
    }

    @Test
    fun `ambiguous or needs-clarification maps to the clarification family`() {
        val ambiguous = responder.respondTo(
            intent(state = IntentState.AMBIGUOUS, requestedTool = null), Language.EN,
        )
        val needsClarification = responder.respondTo(
            intent(ambiguity = AmbiguityState.NEEDS_CLARIFICATION, requestedTool = null), Language.EN,
        )

        assertEquals("Could you please tell me more clearly what you'd like me to do?", ambiguous.text)
        assertEquals(ambiguous.text, needsClarification.text)
    }

    @Test
    fun `repeat-request family is register-aware`() {
        val roman = responder.repeatRequest(Language.ROMAN_UR)
        val script = responder.repeatRequest(Language.UR_SCRIPT)

        assertEquals("Maaf kijiye, dobara kahiye.", roman.text)
        assertEquals(Language.ROMAN_UR, roman.language)
        assertTrue(script.text.isNotBlank())
        assertEquals(Language.UR_SCRIPT, script.language)
    }

    // -------------------------------------------------------- register §29

    @Test
    fun `request language drives the register - roman urdu`() {
        val response = responder.respondTo(intent(language = Language.MIXED), Language.ROMAN_UR)

        assertEquals(Language.ROMAN_UR, response.language)
        assertTrue(response.text.startsWith("Samajh gaya: "))
    }

    @Test
    fun `null request language defaults to english - never coerced from rejected filler`() {
        val response = responder.respondTo(
            intent(state = IntentState.REJECTED, requestedTool = null, language = Language.EN),
            requestLanguage = null,
        )

        assertEquals(Language.EN, response.language)
    }

    @Test
    fun `mixed request register answers in the code-switch register per section 29-1`() {
        val response = responder.repeatRequest(Language.MIXED)

        assertEquals(Language.ROMAN_UR, response.language)
    }

    // ------------------------------------------------- no-success-claim rule

    @Test
    fun `restatement never claims vehicle success - understood prefix only`() {
        val response = responder.respondTo(intent(), Language.EN)

        assertTrue(response.text.startsWith("Understood: set_hvac_temperature (temperature=22.0)"))
        // §30.6: restatement wording never claims an outcome — success language exists in
        // this responder ONLY behind the ADR-022 D3 licensing gate ([commandVerified]).
        assertFalse(
            listOf("done", "set to 22", "completed", "success").any { response.text.contains(it, ignoreCase = true) },
            "restatement must not drift into success language: ${response.text}",
        )
    }

    // --------------------------- ADR-022 D3 verified-outcome family

    private fun verifiedResult(state: VerificationState): CommandResult.Verified {
        val command = VehicleCommand(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = UUID.randomUUID(),
            correlationId = UUID.randomUUID(),
            capability = "HVAC_TEMPERATURE_CONTROL",
            action = CommandAction.SET,
            arguments = mapOf("temperature" to Value.NumberValue(24.0)),
            safetyClassification = SafetyClassification.COMFORT,
            authorizationRef = UUID.randomUUID(),
            timestamp = Instant.now(),
            timeout = 10_000,
        )
        val record = VerificationRecord.pending(
            commandId = command.commandId,
            propertyId = command.capability,
            strategy = VerificationStrategy.BOUNDED_POLLING,
            targetValue = Value.NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = command.timestamp,
        ).transitionTo(VerificationState.OBSERVING, command.timestamp)
            .withObservation(Value.NumberValue(24.0), state, command.timestamp)
        return CommandResult.Verified(command = command, record = record)
    }

    @Test
    fun `command outcome success is spoken only from a verified result`() {
        val response = responder.commandVerified(verifiedResult(VerificationState.MATCHED), Language.EN)

        assertEquals(ResponseMode.CONFIRM_RESULT, response.mode)
        // ADR-113 (U1): was "Done — hvac temperature control set to 24.0" — the raw id and ".0".
        assertEquals("Done — the temperature is set to 24 °C", response.text)
    }

    @Test
    fun `verified outcome is register aware`() {
        val roman = responder.commandVerified(verifiedResult(VerificationState.MATCHED), Language.ROMAN_UR)
        val script = responder.commandVerified(verifiedResult(VerificationState.MATCHED), Language.UR_SCRIPT)

        assertTrue(roman.text.startsWith("Ho gaya — "))
        assertEquals(Language.ROMAN_UR, roman.language)
        assertTrue(script.text.isNotBlank())
        assertEquals(Language.UR_SCRIPT, script.language)
    }

    /** ADR-133: "close" licenses nothing, so success wording cannot be reached with it at all. */
    @Test
    fun `close match cannot reach the success family`() {
        assertFailsWith<IllegalArgumentException> {
            responder.commandVerified(verifiedResult(VerificationState.CLOSE_MATCH), Language.EN)
        }
    }

    /** ADR-133: the state holds, but "Done" would claim a change nothing shows. */
    @Test
    fun `a car already at the target hears no change was needed in its register`() {
        val already = verifiedResult(VerificationState.MATCHED).copy(alreadyAtTarget = true)
        assertEquals("No change needed — the temperature is set to 24 °C", responder.commandVerified(already, Language.EN).text)
        assertTrue(responder.commandVerified(already, Language.ROMAN_UR).text.startsWith("Tabdeeli ki zaroorat nahi — "))
        assertTrue(responder.commandVerified(already, Language.UR_SCRIPT).text.startsWith("تبدیلی کی ضرورت نہیں — "))
    }

    @Test
    fun `a non licensing record cannot reach the success family`() {
        // Defense in depth: even a typed Verified result whose record does NOT license the
        // claim (e.g. MISMATCH) is refused — success wording never rides an unlicensed state.
        assertFailsWith<IllegalArgumentException> {
            responder.commandVerified(verifiedResult(VerificationState.MISMATCH), Language.EN)
        }
    }
}
