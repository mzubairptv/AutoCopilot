package com.aurocopilot.ui

import com.aurocopilot.agent.conversation.ConversationRecorder
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.memory.ConversationSpeaker
import com.aurocopilot.memory.MemoryStoreId
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.RefusalReason
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * L1 presentation-layer tests (ADR-025 D1): the mapper derives screen state ONLY from the
 * pinned shapes — success on the L1 surface exists only where the chain licensed it
 * (Phase 0.5 §14), and every executor outcome maps to exactly one closed UI arm.
 */
class UiStateMapperTest {

    private val mapper = UiStateMapper()

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private val command = VehicleCommand(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = UUID.randomUUID(),
        correlationId = UUID.randomUUID(),
        capability = "hvac_temperature_control",
        action = CommandAction.SET,
        arguments = mapOf("temperature" to Value.NumberValue(24.0)),
        safetyClassification = SafetyClassification.COMFORT,
        authorizationRef = UUID.randomUUID(),
        timestamp = t0,
        timeout = 5000,
    )

    private fun record(state: VerificationState): VerificationRecord = VerificationRecord(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        commandId = command.commandId,
        propertyId = "hvac_temperature_control",
        strategy = VerificationStrategy.EVENT_DRIVEN,
        state = state,
        targetValue = Value.NumberValue(24.0),
        observedValue = if (state == VerificationState.MISMATCH) Value.NumberValue(27.0) else Value.NumberValue(24.0),
        toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
        startedAt = t0,
        resolvedAt = t0,
    )

    private fun decision(outcome: PolicyOutcome, reason: ErrorType?): PolicyDecision = PolicyDecision(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        decisionId = UUID.randomUUID(),
        toolCallId = UUID.randomUUID(),
        outcome = outcome,
        denyReason = reason,
        // Phase 0.5 §7: NEEDS_CONFIRMATION must carry its binding correlation id.
        confirmationCorrelationId = if (outcome == PolicyOutcome.NEEDS_CONFIRMATION) UUID.randomUUID() else null,
        authorizationRef = null,
        timestamp = t0,
    )

    // --------------------------------------------------------------- conversation

    @Test
    fun `conversation maps utterances and replies in order`() {
        val state = mapper.map(
            turns = listOf(
                "set the temperature to 22" to TurnResponse("Done — hvac temperature control set to 22.0", Language.EN, ResponseMode.CONFIRM_RESULT),
                "what is the hvac state" to TurnResponse("Currently — 22.0", Language.EN, ResponseMode.CONFIRM_RESULT),
            ),
            lastResult = null,
        )
        assertEquals(2, state.conversation.size)
        assertEquals("set the temperature to 22", state.conversation[0].utterance)
        assertEquals("Done — hvac temperature control set to 22.0", state.conversation[0].reply.text)
        assertEquals(Language.EN, state.conversation[1].reply.language)
        assertNull(state.lastOutcome)
    }

    // ------------------------------------------------------------------ outcomes

    @Test
    fun `verified outcome carries the licensing claim and the observed value`() {
        val result = CommandResult.Verified(command, record(VerificationState.MATCHED))
        val state = mapper.map(emptyList(), result)

        val outcome = assertIs<UiCommandOutcome.VerifiedOutcome>(state.lastOutcome)
        assertTrue(outcome.claimed)
        assertTrue(outcome.verified)
        assertEquals(VerificationState.MATCHED, outcome.state)
        // ADR-113: the badge value is digits without ".0" (this fixture's lower-case capability id is
        // not in the closed wording table, so no unit is added — the table never guesses one).
        assertEquals("24", outcome.target)
        assertEquals("24", outcome.observed)
        assertEquals("hvac_temperature_control", outcome.capability)
    }

    /** ADR-133: "close" claims nothing, and the badge keeps both values because they say more than "unverified". */
    @Test
    fun `a close match claims nothing and keeps both values for the badge`() {
        val result = CommandResult.ExecutedUnverified(command, record(VerificationState.CLOSE_MATCH))
        val state = mapper.map(emptyList(), result)

        val outcome = assertIs<UiCommandOutcome.VerifiedOutcome>(state.lastOutcome)
        assertFalse(outcome.claimed)
        assertFalse(outcome.verified)
        assertEquals(VerificationState.CLOSE_MATCH, outcome.state)
        assertEquals("24", outcome.target)
        assertEquals("24", outcome.observed)
    }

    @Test
    fun `a close match wrapped as verified still claims nothing`() {
        val result = CommandResult.Verified(command, record(VerificationState.CLOSE_MATCH))
        assertFalse(assertIs<UiCommandOutcome.VerifiedOutcome>(mapper.map(emptyList(), result).lastOutcome).claimed)
    }

    @Test
    fun `mismatch outcome can never claim success`() {
        val result = CommandResult.ExecutedUnverified(command, record(VerificationState.MISMATCH))
        val state = mapper.map(emptyList(), result)

        val outcome = assertIs<UiCommandOutcome.UnverifiedOutcome>(state.lastOutcome)
        assertFalse(outcome.verified)
    }

    @Test
    fun `denied outcome maps to its own arm`() {
        val result = CommandResult.Denied(
            decision = decision(PolicyOutcome.DENY, ErrorType.PERMISSION_ERROR),
            permissionDenial = DenyReason.PERMISSION_NOT_GRANTED,
        )
        val state = mapper.map(emptyList(), result)

        assertIs<UiCommandOutcome.DeniedOutcome>(state.lastOutcome)
        assertFalse(state.lastOutcome!!.verified)
    }

    /**
     * ADR-067: the taxonomy crosses this seam UNCHANGED, and that is asserted at the seam rather
     * than inferred from the shell's own tests.
     *
     * The shell tests build a `DeniedOutcome` by hand, so they cannot fail if the mapper drops or
     * reorders the reason — every denial would then reach the driver as the generic "denied by
     * policy" with three perfectly green shell test files above it. This is the test that owns the
     * crossing: each member arrives as itself, and an unclassified refusal arrives as no member at
     * all (the mapper must not invent one for a capability/validation denial).
     */
    @Test
    fun `the denial reason survives the mapping to the L1 surface`() {
        DenyReason.entries.forEach { reason ->
            val result = CommandResult.Denied(
                decision = decision(PolicyOutcome.DENY, ErrorType.PERMISSION_ERROR),
                permissionDenial = reason,
            )
            val outcome = assertIs<UiCommandOutcome.DeniedOutcome>(
                mapper.map(emptyList(), result).lastOutcome,
            )
            assertEquals(reason, outcome.reason, "$reason must reach the surface as itself")
            assertFalse(outcome.verified, "a denial is never a success claim, whatever its reason")
        }

        val unclassified = CommandResult.Denied(
            decision = decision(PolicyOutcome.DENY, ErrorType.CAPABILITY_ERROR),
            permissionDenial = null,
        )
        assertNull(
            assertIs<UiCommandOutcome.DeniedOutcome>(
                mapper.map(emptyList(), unclassified).lastOutcome,
            ).reason,
            "a refusal that was never a grantability question carries no taxonomy member",
        )
    }

    @Test
    fun `confirmation and refusal map to their own arms`() {
        val confirmation = mapper.map(
            emptyList(),
            CommandResult.ConfirmationRequired(decision(PolicyOutcome.NEEDS_CONFIRMATION, null)),
        )
        assertIs<UiCommandOutcome.ConfirmationOutcome>(confirmation.lastOutcome)
        assertFalse(confirmation.lastOutcome!!.verified)

        val refused = mapper.map(emptyList(), CommandResult.Refused(RefusalReason.EXECUTION_FAILED, null))
        assertIs<UiCommandOutcome.RefusedOutcome>(refused.lastOutcome)
        assertFalse(refused.lastOutcome!!.verified)
    }

    @Test
    fun `read outcome reports the observed value and never an outcome claim`() {
        val state = mapper.map(emptyList(), CommandResult.ReadResult(UUID.randomUUID(), Value.NumberValue(22.0)))

        val outcome = assertIs<UiCommandOutcome.ReadOutcome>(state.lastOutcome)
        // ADR-113: a read's value without ".0" (a group-level read carries no single unit).
        assertEquals("22", outcome.observed)
        assertFalse(outcome.verified)
    }

    // ------------------------------------------------------- §20 memory surface (ADR-037)

    @Test
    fun `no bound control means no memory rows and no failure`() {
        val state = mapper.map(emptyList(), null)

        assertTrue(state.memoryPersistence.isEmpty(), "the JVM demo binds no control, so it shows none")
        assertEquals(0, state.storedTurns)
        assertNull(state.memoryWriteFailure)
    }

    @Test
    fun `memory scopes map to labelled rows carrying their own consent state`() {
        val state = mapper.map(
            turns = emptyList(),
            lastResult = null,
            persistence = linkedMapOf(
                MemoryStoreId.CONVERSATION to true,
                MemoryStoreId.PREFERENCE to false,
            ),
            storedTurns = 7,
        )

        assertEquals(7, state.storedTurns)
        assertEquals(
            listOf("Conversation memory", "Preference memory"),
            state.memoryPersistence.map { it.label },
            "a scope is labelled for the driver, never named by its file",
        )
        assertTrue(state.memoryPersistence.first { it.store == MemoryStoreId.CONVERSATION }.allowed)
        assertFalse(state.memoryPersistence.first { it.store == MemoryStoreId.PREFERENCE }.allowed)
    }

    @Test
    fun `a memory write failure surfaces the diagnostic but never the exception message`() {
        val state = mapper.map(
            turns = emptyList(),
            lastResult = null,
            writeFailure = ConversationRecorder.WriteFailure(
                sessionId = UUID.randomUUID(),
                speaker = ConversationSpeaker.ASSISTANT,
                cause = "IOException",
            ),
        )

        val failure = assertNotNull(state.memoryWriteFailure, "a non-fatal store failure must be visible")
        assertEquals("ASSISTANT", failure.speaker)
        assertEquals("IOException", failure.cause)
    }

    // ------------------------------------------------------------------ ADR-143: the prompt in words

    private fun pending(tool: String, target: Value, args: Set<String> = setOf("value")) = com.aurocopilot.agent.conversation.PendingConfirmation(
        correlationId = UUID.randomUUID(), toolName = tool, argumentsSummary = "raw", targetValue = target, boundArgumentNames = args,
    )

    @Test
    fun `a pending write carries its catalog capability and the value as the badge shows it`() {
        val prompt = assertNotNull(mapper.map(emptyList(), null, pendingConfirmation = pending("set_hvac_temperature", Value.NumberValue(20.0))).confirmation)
        assertEquals("HVAC_TEMPERATURE_CONTROL", prompt.capability)
        assertEquals("20 °C", prompt.target)
        assertEquals(null, prompt.switchedOn)
        assertEquals("set_hvac_temperature", prompt.toolName)
    }

    @Test
    fun `an on-off write carries the state asked for and no value text`() {
        val prompt = assertNotNull(mapper.map(emptyList(), null, pendingConfirmation = pending("set_hvac_power", Value.BooleanValue(true))).confirmation)
        assertEquals("HVAC_POWER_CONTROL", prompt.capability)
        assertEquals(true, prompt.switchedOn)
        assertEquals(null, prompt.target)
    }

    @Test
    fun `a tool outside the catalog gets no capability, so no guessed name`() {
        val prompt = assertNotNull(mapper.map(emptyList(), null, pendingConfirmation = pending("open_sunroof", Value.NumberValue(1.0))).confirmation)
        assertEquals(null, prompt.capability)
        assertEquals(null, prompt.target)
        assertEquals(null, prompt.switchedOn)
    }

    @Test
    fun `a write that binds a zone too is not worded, so the prompt never states less than the command`() {
        val prompt = assertNotNull(
            mapper.map(emptyList(), null, pendingConfirmation = pending("set_hvac_temperature", Value.NumberValue(20.0), setOf("temperature", "zone"))).confirmation,
        )
        assertEquals(null, prompt.capability)
        assertEquals(null, prompt.target)
    }

    @Test
    fun `a value the display would round is not worded`() {
        val prompt = assertNotNull(mapper.map(emptyList(), null, pendingConfirmation = pending("set_hvac_temperature", Value.NumberValue(20.25))).confirmation)
        assertEquals("HVAC_TEMPERATURE_CONTROL", prompt.capability)
        assertEquals(null, prompt.target, "20.25 would show as 20.3, so the raw summary is kept")
    }

    @Test
    fun `a value-less write gives no value text`() {
        val prompt = assertNotNull(mapper.map(emptyList(), null, pendingConfirmation = pending("set_fan_speed", Value.NullValue)).confirmation)
        assertEquals(null, prompt.target)
        assertEquals(null, prompt.switchedOn)
    }
}