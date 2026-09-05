package com.aurocopilot.agent.respond

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.EntityValue
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

        assertEquals("Maaf kijiye, dobara kahiye?", roman.text)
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
        // §30.6: no success wording is possible from this responder at all.
        assertFalse(
            listOf("done", "set to 22", "completed", "success").any { response.text.contains(it, ignoreCase = true) },
            "restatement must not drift into success language: ${response.text}",
        )
    }
}
