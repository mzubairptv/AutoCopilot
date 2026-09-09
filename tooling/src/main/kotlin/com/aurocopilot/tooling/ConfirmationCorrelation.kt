package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.PolicyOutcome
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.domain.ErrorType
import java.time.Instant
import java.util.UUID

/**
 * §13.2 confirmation correlation, production-realized (Sprint 11, ADR-023 D2; closes the
 * "confirmation UX un-driven" seam ADR-022 recorded).
 *
 * The spec state machine:
 *
 * ```text
 * INTENT_A_PENDING_CONFIRMATION → USER_CONFIRMS(correlationId) → matches? → EXECUTE(A) : DISCARD
 * ```
 *
 * The registry holds the currently-pending confirmation per correlation id. A confirmation
 * whose id does not match a pending entry is **DISCARDED** — never applied to whatever else
 * is pending (the exact failure §13.2 exists to prevent: "yes" confirming the wrong action).
 * A correlation id is SINGLE-USE: once consumed, the entry is removed, so a replayed
 * confirmation finds no match and is likewise discarded. Entries expire on the injected
 * [clock] (same deadline posture as commands, Phase 0.2 Part 3/21); an expired entry is
 * removed and its confirmation discarded.
 *
 * `:domain` types ([PolicyDecision], [ToolCall]) are stored as-is — no re-shaping, no
 * `:domain` change; the registry is internal to `:tooling` and never crosses a wire
 * boundary itself.
 *
 * @param confirmationTimeoutMillis pending-confirmation deadline (ms) — MVP constant seam,
 *   tuned in the app/AAOS phase (same posture as [CommandExecutor.DEFAULT_TIMEOUT_MILLIS]).
 */
class ConfirmationCorrelationRegistry(
    private val confirmationTimeoutMillis: Long = DEFAULT_CONFIRMATION_TIMEOUT_MILLIS,
    private val clock: () -> Instant = { Instant.now() },
) {

    /** One pending confirmation: the decision that asked, plus the call it belongs to. */
    private data class PendingConfirmation(
        val decision: PolicyDecision,
        val toolCall: ToolCall,
        val requestedAt: Instant,
    )

    private val lock = Any()
    private val pending = LinkedHashMap<UUID, PendingConfirmation>()

    /**
     * Records a pending confirmation. Only a decision whose outcome is NEEDS_CONFIRMATION
     * with its own correlation id may be registered — anything else is a defect and throws.
     */
    fun registerPending(decision: PolicyDecision, toolCall: ToolCall) {
        require(decision.outcome == PolicyOutcome.NEEDS_CONFIRMATION) {
            "ConfirmationCorrelationRegistry.registerPending: only a NEEDS_CONFIRMATION " +
                "decision may be registered (was ${decision.outcome})"
        }
        val correlationId = requireNotNull(decision.confirmationCorrelationId) {
            "ConfirmationCorrelationRegistry.registerPending: NEEDS_CONFIRMATION without a " +
                "confirmationCorrelationId is structurally impossible (spec §7)"
        }
        synchronized(lock) {
            purgeExpired()
            pending[correlationId] = PendingConfirmation(
                decision = decision,
                toolCall = toolCall,
                requestedAt = clock(),
            )
        }
    }

    /**
     * §13.2 match arm. Consumes the pending entry whose id equals [correlationId]:
     *
     *  - unknown id → `null` (DISCARD — never applied to any other pending confirmation)
     *  - expired id → entry removed, `null` (DISCARD)
     *  - match → entry REMOVED (single-use; a replayed id then discards), and the exact
     *    [PendingConfirmationResult] that was confirmed is returned
     */
    fun consume(correlationId: UUID): PendingConfirmationResult? {
        val now = clock()
        return synchronized(lock) {
            purgeExpired(now)
            val entry = pending.remove(correlationId) ?: return@synchronized null
            PendingConfirmationResult(toolCall = entry.toolCall, decidedAt = entry.requestedAt)
        }
    }

    /** Number of currently-pending (unexpired) confirmations — test/observability surface. */
    fun pendingCount(): Int = synchronized(lock) {
        purgeExpired()
        pending.size
    }

    private fun purgeExpired(now: Instant = clock()) {
        val deadlineMillis = confirmationTimeoutMillis
        val expired = pending.entries
            .filter { now.toEpochMilli() - it.value.requestedAt.toEpochMilli() > deadlineMillis }
            .map { it.key }
        for (id in expired) {
            pending.remove(id)
        }
    }

    /** What a matched confirmation returns: the exact call that was awaiting the user. */
    data class PendingConfirmationResult(
        val toolCall: ToolCall,
        val decidedAt: Instant,
    )

    companion object {
        /** MVP confirmation deadline (ms); a constant seam, tuned in the app/AAOS phase. */
        const val DEFAULT_CONFIRMATION_TIMEOUT_MILLIS: Long = 30_000
    }
}

/**
 * Executor-side §13.2 closure (Sprint 11, ADR-023 D2): after the user confirms, the pending
 * decision is CONSUMED from [registry] (single-use, discard-on-mismatch) and the request is
 * re-driven through the FULL frozen chain from policy — the user's "yes" never caches the
 * earlier ALLOW-eligible evaluation (Phase 0.5 §5 re-derivation; freeze §8 no-shortcut).
 *
 * Deny paths audit through the same caller-side rows as [CommandExecutor.execute] (§23
 * PERMISSION_DENIAL / POLICY_DENIAL, ADR-022 D2).
 */
class ConfirmationExecutor(
    private val commandExecutor: CommandExecutor,
    private val registry: ConfirmationCorrelationRegistry,
    private val audit: SecurityAuditLog? = null,
    private val clock: () -> Instant = { Instant.now() },
) {

    /**
     * Sprint 14 (ADR-027 D1): the pending arm's registration entry. The turn pipeline
     * records a NEEDS_CONFIRMATION decision (with its ToolCall) here the moment the
     * executor returns pending, so a later confirmation turn can consume it through
     * [executeConfirmed] / [denyConfirmed]. Delegates to the registry's fail-closed
     * validation (only a NEEDS_CONFIRMATION decision with a correlation id registers).
     */
    fun registerPending(decision: PolicyDecision, toolCall: ToolCall) {
        registry.registerPending(decision, toolCall)
    }

    /**
     * Consumes the pending confirmation for [correlationId] and, on a match, re-executes the
     * confirmed [ToolCall] from policy. Returns exactly what the underlying chain produced:
     * a licensing [CommandResult.Verified] on success; [CommandResult.Denied] if policy (re-)
     * denies after the confirmation; [CommandResult.Refused] on any mid-chain refusal.
     */
    fun executeConfirmed(
        correlationId: UUID,
        action: CommandAction,
        targetValue: Value?,
    ): CommandResult {
        // §13.2 match arm: no pending entry for this id -> DISCARD (nothing executes).
        val pending = registry.consume(correlationId)
            ?: return CommandResult.Refused(RefusalReason.CONFIRMATION_NOT_PENDING, commandId = null)

        // Re-drive the FULL chain from policy — the consumed confirmation satisfies exactly
        // the one confirmation gate; every other gate (capability, permission, arguments,
        // lifecycle, verification) re-runs. Never a cached ALLOW.
        return commandExecutor.executeAfterConfirmation(pending, action, targetValue)
    }

    /**
     * Explicit refusal of a pending confirmation (user says no / cancels). Consumes the
     * entry (single-use either way) and audits the §23 row; an unknown id is discarded
     * silently (nothing was pending).
     */
    fun denyConfirmed(correlationId: UUID) {
        val pending = registry.consume(correlationId) ?: return
        audit?.record(
            SecurityEvent.of(
                type = SecurityEventType.POLICY_DENIAL,
                occurredAt = clock(),
                correlationId = correlationId,
                errorType = ErrorType.PERMISSION_ERROR,
            )
        )
        // pending.toolCall is intentionally not executed — the §13.2 DISCARD arm.
    }
}
