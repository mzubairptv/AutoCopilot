package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Unit Tests layer (Phase 0.2 Part 26): PolicyDecision (spec §7, Phase 0.5 §5-§7).
 *
 * The field-presence invariants are the L6 wire contract: what each outcome may and must
 * carry is pinned, in both directions — an ALLOW without authorizationRef can never become
 * a command, and a DENY with an authorizationRef would be a bypass waiting to happen.
 */
class PolicyDecisionTest {

    private val decisionId = UUID.nameUUIDFromBytes("decision".toByteArray())
    private val someUuid = UUID.nameUUIDFromBytes("some".toByteArray())

    private fun decision(
        outcome: PolicyOutcome,
        denyReason: ErrorType? = null,
        confirmationCorrelationId: UUID? = null,
        authorizationRef: UUID? = null,
        schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    ) = PolicyDecision(
        schemaVersion = schemaVersion,
        decisionId = decisionId,
        toolCallId = UUID.nameUUIDFromBytes("toolCall".toByteArray()),
        outcome = outcome,
        denyReason = denyReason,
        confirmationCorrelationId = confirmationCorrelationId,
        authorizationRef = authorizationRef,
        timestamp = Instant.parse("2026-01-01T00:00:00Z"),
    )

    // ---- ALLOW ----

    @Test
    fun allowCarriesOnlyAuthorizationRef() {
        val allow = decision(PolicyOutcome.ALLOW, authorizationRef = someUuid)
        assertEquals(someUuid, allow.authorizationRef)
        kotlin.test.assertNull(allow.denyReason)
        kotlin.test.assertNull(allow.confirmationCorrelationId)
    }

    @Test
    fun allowWithoutAuthorizationRefIsRejected() {
        assertFailsWith<IllegalStateException> { decision(PolicyOutcome.ALLOW) }
    }

    @Test
    fun allowWithDenyReasonIsRejected() {
        assertFailsWith<IllegalStateException> {
            decision(PolicyOutcome.ALLOW, denyReason = ErrorType.POLICY_ERROR, authorizationRef = someUuid)
        }
    }

    @Test
    fun allowWithConfirmationCorrelationIdIsRejected() {
        assertFailsWith<IllegalStateException> {
            decision(
                PolicyOutcome.ALLOW,
                confirmationCorrelationId = someUuid,
                authorizationRef = someUuid,
            )
        }
    }

    // ---- DENY ----

    @Test
    fun denyCarriesOnlyDenyReason() {
        val deny = decision(PolicyOutcome.DENY, denyReason = ErrorType.PERMISSION_ERROR)
        assertEquals(ErrorType.PERMISSION_ERROR, deny.denyReason)
        kotlin.test.assertNull(deny.authorizationRef)
        kotlin.test.assertNull(deny.confirmationCorrelationId)
    }

    @Test
    fun denyWithoutDenyReasonIsRejected() {
        assertFailsWith<IllegalStateException> { decision(PolicyOutcome.DENY) }
    }

    @Test
    fun denyReasonIsRestrictedToTheSpecSubset() {
        // spec §7: denyReason restricted to POLICY_ERROR | PERMISSION_ERROR |
        // CAPABILITY_ERROR | VALIDATION_ERROR. TIMEOUT is a real ErrorType but not a
        // legal deny reason.
        for (allowed in PolicyDecision.DENY_REASONS) {
            assertEquals(allowed, decision(PolicyOutcome.DENY, denyReason = allowed).denyReason)
        }
        assertFailsWith<IllegalStateException> {
            decision(PolicyOutcome.DENY, denyReason = ErrorType.TIMEOUT)
        }
        assertFailsWith<IllegalStateException> {
            decision(PolicyOutcome.DENY, denyReason = ErrorType.AI_ERROR)
        }
    }

    @Test
    fun denyReasonSetIsPinned() {
        assertEquals(
            setOf(
                ErrorType.POLICY_ERROR,
                ErrorType.PERMISSION_ERROR,
                ErrorType.CAPABILITY_ERROR,
                ErrorType.VALIDATION_ERROR,
            ),
            PolicyDecision.DENY_REASONS,
        )
    }

    @Test
    fun denyWithAuthorizationRefIsRejected() {
        assertFailsWith<IllegalStateException> {
            decision(PolicyOutcome.DENY, denyReason = ErrorType.POLICY_ERROR, authorizationRef = someUuid)
        }
    }

    // ---- NEEDS_CONFIRMATION ----

    @Test
    fun needsConfirmationCarriesOnlyConfirmationCorrelationId() {
        val pending = decision(PolicyOutcome.NEEDS_CONFIRMATION, confirmationCorrelationId = someUuid)
        assertEquals(someUuid, pending.confirmationCorrelationId)
        kotlin.test.assertNull(pending.denyReason)
        kotlin.test.assertNull(pending.authorizationRef)
    }

    @Test
    fun needsConfirmationWithoutCorrelationIdIsRejected() {
        // Phase 0.5 §7: the binding token ties confirmation to the exact pending request.
        assertFailsWith<IllegalStateException> { decision(PolicyOutcome.NEEDS_CONFIRMATION) }
    }

    @Test
    fun needsConfirmationWithAuthorizationRefIsRejected() {
        assertFailsWith<IllegalStateException> {
            decision(
                PolicyOutcome.NEEDS_CONFIRMATION,
                confirmationCorrelationId = someUuid,
                authorizationRef = someUuid,
            )
        }
    }

    // ---- closed sets + wire guards ----

    @Test
    fun zeroSchemaVersionIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            decision(PolicyOutcome.ALLOW, authorizationRef = someUuid, schemaVersion = 0)
        }
    }

    @Test
    fun policyOutcomeClosedSetIsPinned() {
        assertEquals(
            setOf("ALLOW", "DENY", "NEEDS_CONFIRMATION"),
            PolicyOutcome.entries.map { it.name }.toSet(),
        )
    }

    @Test
    fun safetyClassificationClosedSetIsPinned() {
        assertEquals(
            setOf(
                "READ_ONLY",
                "COMFORT",
                "INFOTAINMENT",
                "CONVENIENCE",
                "SAFETY_RESTRICTED",
                "SAFETY_CRITICAL",
            ),
            SafetyClassification.entries.map { it.name }.toSet(),
        )
    }
}
