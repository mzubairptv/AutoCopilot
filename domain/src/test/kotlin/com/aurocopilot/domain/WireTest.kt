package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * Unit Tests layer (Phase 0.2 Part 26): wire-contract conventions, contract spec §0 + ADR-15.
 *
 * Every wire-boundary object carries `schemaVersion: Int` starting at 1, and closed enums
 * REJECT unknown values — never coerce them onto a default (spec §0). A parser that silently
 * maps an unrecognized value onto a default is itself a fail-closed violation, so the
 * rejection (thrown) behavior is asserted here, not just acceptance.
 */
class WireTest {

    // ---- schemaVersion field name / current value (spec §0, ADR-15) ----

    @Test
    fun schemaVersionFieldNameIsPinned() {
        assertEquals("schemaVersion", SCHEMA_VERSION_FIELD)
    }

    @Test
    fun currentSchemaVersionIsOne() {
        assertEquals(1, CURRENT_SCHEMA_VERSION)
    }

    // ---- requireSchemaVersion fail-closed guard ----

    @Test
    fun schemaVersionOneIsAccepted() {
        // Must not throw for the current schema version.
        requireSchemaVersion(CURRENT_SCHEMA_VERSION)
    }

    @Test
    fun unknownFutureSchemaVersionIsRejected() {
        // A value from a future schema version (e.g. 2 after a breaking bump) describes a
        // shape this receiver cannot interpret — reject at parse time (ADR-015, spec §0).
        assertFailsWith<IllegalArgumentException> { requireSchemaVersion(2) }
        assertFailsWith<IllegalArgumentException> { requireSchemaVersion(CURRENT_SCHEMA_VERSION + 1) }
        assertFailsWith<IllegalArgumentException> { requireSchemaVersion(Int.MAX_VALUE) }
    }

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { requireSchemaVersion(0) }
    }

    @Test
    fun negativeSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> { requireSchemaVersion(-1) }
    }

    // ---- parseClosedEnum: reject unknown, never coerce (spec §0) ----

    private enum class Sample { ALPHA, BETA }

    @Test
    fun parsesExactEnumName() {
        assertSame(Sample.ALPHA, parseClosedEnum<Sample>("ALPHA", "Sample"))
        assertSame(Sample.BETA, parseClosedEnum<Sample>("BETA", "Sample"))
    }

    @Test
    fun unknownEnumValueIsRejectedNotCoerced() {
        assertFailsWith<IllegalArgumentException> {
            parseClosedEnum<Sample>("GAMMA", "Sample")
        }
    }

    @Test
    fun caseMismatchIsRejectedNotNormalized() {
        // Case-insensitive matching would manufacture a value the sender never asserted.
        assertFailsWith<IllegalArgumentException> { parseClosedEnum<Sample>("alpha", "Sample") }
        assertFailsWith<IllegalArgumentException> { parseClosedEnum<Sample>("Alpha", "Sample") }
    }

    @Test
    fun blankEnumValueIsRejected() {
        assertFailsWith<IllegalArgumentException> { parseClosedEnum<Sample>("", "Sample") }
    }

    // ---- every closed enum type in :domain rejects unknown wire values (spec §0) ----

    @Test
    fun commandActionRejectsUnknown() {
        assertEquals(CommandAction.GET, CommandAction.fromWire("GET"))
        assertEquals(CommandAction.SET, CommandAction.fromWire("SET"))
        assertEquals(CommandAction.EXECUTE, CommandAction.fromWire("EXECUTE"))
        assertFailsWith<IllegalArgumentException> { CommandAction.fromWire("DELETE") }
    }

    @Test
    fun commandOutcomeRejectsUnknown() {
        assertEquals(CommandOutcome.REPORTED_SUCCESS, CommandOutcome.fromWire("REPORTED_SUCCESS"))
        assertEquals(CommandOutcome.REPORTED_FAILURE, CommandOutcome.fromWire("REPORTED_FAILURE"))
        assertEquals(CommandOutcome.TIMEOUT, CommandOutcome.fromWire("TIMEOUT"))
        assertFailsWith<IllegalArgumentException> { CommandOutcome.fromWire("SUCCESS") }
    }

    @Test
    fun errorTypeRejectsUnknown() {
        assertEquals(ErrorType.TIMEOUT, ErrorType.fromWire("TIMEOUT"))
        assertFailsWith<IllegalArgumentException> { ErrorType.fromWire("GENERIC_ERROR") }
    }

    @Test
    fun policyOutcomeRejectsUnknown() {
        assertEquals(PolicyOutcome.ALLOW, PolicyOutcome.fromWire("ALLOW"))
        assertEquals(PolicyOutcome.DENY, PolicyOutcome.fromWire("DENY"))
        assertEquals(PolicyOutcome.NEEDS_CONFIRMATION, PolicyOutcome.fromWire("NEEDS_CONFIRMATION"))
        assertFailsWith<IllegalArgumentException> { PolicyOutcome.fromWire("MAYBE") }
    }

    @Test
    fun safetyClassificationRejectsUnknown() {
        assertEquals(SafetyClassification.COMFORT, SafetyClassification.fromWire("COMFORT"))
        assertFailsWith<IllegalArgumentException> { SafetyClassification.fromWire("CRITICAL") }
    }

    @Test
    fun verificationStateRejectsUnknown() {
        assertEquals(VerificationState.MATCHED, VerificationState.fromWire("MATCHED"))
        assertEquals(VerificationState.CLOSE_MATCH, VerificationState.fromWire("CLOSE_MATCH"))
        // A parser that coerced "matched" onto MATCHED would manufacture a success state.
        assertFailsWith<IllegalArgumentException> { VerificationState.fromWire("matched") }
        assertFailsWith<IllegalArgumentException> { VerificationState.fromWire("OK") }
    }

    @Test
    fun verificationStrategyRejectsUnknown() {
        assertEquals(VerificationStrategy.EVENT_DRIVEN, VerificationStrategy.fromWire("EVENT_DRIVEN"))
        assertEquals(VerificationStrategy.BOUNDED_POLLING, VerificationStrategy.fromWire("BOUNDED_POLLING"))
        assertFailsWith<IllegalArgumentException> { VerificationStrategy.fromWire("POLLING") }
    }

    @Test
    fun toleranceClassRejectsUnknown() {
        assertEquals(ToleranceClass.EXACT_MATCH, ToleranceClass.fromWire("EXACT_MATCH"))
        assertEquals(ToleranceClass.NUMERIC_TOLERANCE, ToleranceClass.fromWire("NUMERIC_TOLERANCE"))
        assertEquals(ToleranceClass.ENUM_MATCH, ToleranceClass.fromWire("ENUM_MATCH"))
        assertFailsWith<IllegalArgumentException> { ToleranceClass.fromWire("FUZZY") }
    }

    @Test
    fun capabilityDataTypeRejectsUnknownWireSpelling() {
        assertEquals(CapabilityDataType.FLOAT, CapabilityDataType.fromWire("float"))
        assertEquals(CapabilityDataType.INT, CapabilityDataType.fromWire("int"))
        assertEquals(CapabilityDataType.BOOLEAN, CapabilityDataType.fromWire("boolean"))
        assertEquals(CapabilityDataType.ENUM, CapabilityDataType.fromWire("enum"))
        // Wire spellings are lowercase per spec §4; the uppercase name must NOT parse.
        assertFailsWith<IllegalArgumentException> { CapabilityDataType.fromWire("FLOAT") }
        assertFailsWith<IllegalArgumentException> { CapabilityDataType.fromWire("string") }
    }

    @Test
    fun capabilitySourceRejectsUnknownWireSpelling() {
        assertEquals(CapabilitySource.SYSTEM, CapabilitySource.fromWire("system"))
        assertEquals(CapabilitySource.VENDOR, CapabilitySource.fromWire("vendor"))
        assertFailsWith<IllegalArgumentException> { CapabilitySource.fromWire("cloud") }
    }

    @Test
    fun uxModeRejectsUnknown() {
        // ADR-062 (ACR accepted 2026-09-27): three-valued closed set. Coercing an
        // unrecognized driving state onto PARKED would silently relax a restriction, so
        // every non-member — including the source app's PARKING spelling — must throw.
        assertEquals(UxMode.DRIVING, UxMode.fromWire("DRIVING"))
        assertEquals(UxMode.PARKED, UxMode.fromWire("PARKED"))
        assertEquals(UxMode.UNKNOWN, UxMode.fromWire("UNKNOWN"))
        assertFailsWith<IllegalArgumentException> { UxMode.fromWire("PARKING") }
        assertFailsWith<IllegalArgumentException> { UxMode.fromWire("parked") }
        assertFailsWith<IllegalArgumentException> { UxMode.fromWire("MOVING") }
        assertFailsWith<IllegalArgumentException> { UxMode.fromWire("") }
    }

    @Test
    fun stateStatusEnumSpellingsArePinned() {
        // spec §5: status : "FRESH" | "STALE" | "UNKNOWN" — the closed set, by exact spelling.
        assertEquals(setOf("FRESH", "STALE", "UNKNOWN"), StateStatus.entries.map { it.name }.toSet())
    }
}
