package com.aurocopilot.vehicleintegration.aaos

import android.car.VehiclePropertyIds
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.VerificationRecord
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.VerificationStrategy
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.Value.NumberValue
import com.aurocopilot.domain.licensesSuccessClaim
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACK-level result semantics (Phase 0 Refinement §9; contract spec §8):
 * REPORTED_SUCCESS means "the write was accepted" — never "done", never "observed".
 *
 * These tests are deliberately adversarial about the future: if anyone later "helpfully"
 * populates `verified` on the adapter's state, self-approves a result after the fact, or
 * upgrades the ACK into an observation, one of these assertions fails.
 */
class AaosAckSemanticsTest {

    // ---- ACK is acceptance, not observation ----

    @Test
    fun `an ACKed write that the panel then overrides still reports only ACK success - and honest verification is a MISMATCH`() {
        val env = Sprint3VehicleTestEnvironment()

        val result = env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))
        assertEquals(CommandOutcome.REPORTED_SUCCESS, result.outcome, "the write was accepted")

        // The emulator "Vhal properties" panel overrides the value AFTER the ACK — exactly
        // the situation in which an ACK must NOT be retroactively read as "observed 24.0".
        env.hardware.injectPropertyValue(
            VehiclePropertyIds.HVAC_TEMPERATURE_SET,
            AaosAreaIds.SEAT_ROW_1_LEFT,
            27.0f,
        )

        // The ACK result is frozen at what it said at accept time: the requested value,
        // no error — nothing about it claims an observation happened.
        assertEquals(NumberValue(24.0), result.reportedValue)
        assertNull(result.errorRef)

        // And nothing anywhere in the adapter claims the property was verified:
        val state = env.adapter.getVehicleState().getValue("HVAC_TEMPERATURE_CONTROL")
        assertNull(state.verified, "an adapter NEVER self-verifies (spec §8); verified belongs upstream")
        assertEquals(NumberValue(27.0), state.current, "the observed value is the panel's, not the ACK's")

        // Honest verification against the REAL observed value is a MISMATCH: the earlier
        // REPORTED_SUCCESS licenses no success wording whatsoever.
        val record = VerificationRecord.pending(
            commandId = result.commandId,
            propertyId = "HVAC_TEMPERATURE_CONTROL",
            strategy = VerificationStrategy.EVENT_DRIVEN,
            targetValue = NumberValue(24.0),
            toleranceClass = ToleranceClass.NUMERIC_TOLERANCE,
            startedAt = env.clock.tickMillis(),
        ).transitionTo(VerificationState.OBSERVING, env.clock.tickMillis())
            .withObservation(
                env.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"),
                VerificationState.MISMATCH,
                env.clock.tickMillis(),
            )
        assertTrue(!licensesSuccessClaim(record), "ACK + panel override must never yield a success claim")
    }

    // ---- ACK result wire shape (spec §6: schemaVersion, errorRef iff failure) ----

    @Test
    fun `ACK results carry the pinned wire shape for both setProperty and executeCommand`() {
        val env = Sprint3VehicleTestEnvironment()

        val setResult = env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0))
        assertEquals(CURRENT_SCHEMA_VERSION, setResult.schemaVersion)
        assertEquals(CommandOutcome.REPORTED_SUCCESS, setResult.outcome)
        assertNull(setResult.errorRef, "errorRef is present iff outcome != REPORTED_SUCCESS (spec §6)")
        assertEquals(NumberValue(24.0), setResult.reportedValue)
        // Deterministic: the environment's clock starts at this epoch millisecond and
        // setProperty is its first consumer in this test (spec §6 timestamps).
        assertEquals(java.time.Instant.ofEpochMilli(1_700_000_000_000L), setResult.timestamp)

        val getResult = env.adapter.executeCommand(
            env.getCommand(action = CommandAction.GET, capability = "HVAC_TEMPERATURE_CONTROL"),
        )
        assertEquals(CURRENT_SCHEMA_VERSION, getResult.schemaVersion)
        assertEquals(CommandOutcome.REPORTED_SUCCESS, getResult.outcome)
        assertNull(getResult.errorRef)
        assertEquals(NumberValue(24.0), getResult.reportedValue, "GET's reportedValue is the value observed after the ACKed write")
    }

    // ---- no self-verification seam to hijack, across every adapter surface ----

    @Test
    fun `verified stays null after an ACKed write and an ACKed GET - the only place verified may be set is upstream verification`() {
        val env = Sprint3VehicleTestEnvironment()

        // ACKed write...
        assertEquals(
            CommandOutcome.REPORTED_SUCCESS,
            env.adapter.setProperty("HVAC_TEMPERATURE_CONTROL", NumberValue(24.0)).outcome,
        )
        // ...ACKed read...
        assertEquals(
            CommandOutcome.REPORTED_SUCCESS,
            env.adapter.executeCommand(
                env.getCommand(action = CommandAction.GET, capability = "HVAC_POWER_CONTROL"),
            ).outcome,
        )
        // ...and still: no adapter path may populate `verified`.
        val snapshot = env.adapter.getVehicleState()
        for ((id, state) in snapshot) {
            assertNull(state.verified, "$id: verified must stay null at the adapter boundary")
            assertEquals(StateStatus.FRESH, state.status)
            assertEquals(CURRENT_SCHEMA_VERSION, state.schemaVersion)
            assertEquals(state.current, state.reported, "reported mirrors what the vehicle holds")
            assertNull(state.desired, "desired belongs to the upstream state manager (ADR-011)")
        }
    }
}
