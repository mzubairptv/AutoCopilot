package com.aurocopilot.tooling

import com.aurocopilot.domain.CommandLifecycleState
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.safety.SecurityInvariant
import java.time.Instant
import java.util.UUID

/**
 * Illegal lifecycle movement. Carries the offending ids so the structured-logging seam can
 * record the refusal without leaking user-facing text (Part 21).
 */
open class CommandLifecycleException(message: String) : IllegalStateException(message)

/**
 * Replay of an already-known [VehicleCommand.commandId] (Phase 0.5 invariant: "Replay
 * detected -> DENY"). Callers translate this into a denial for the duplicate submission.
 */
class CommandReplayException(val commandId: UUID, message: String) : CommandLifecycleException(message)

/**
 * A transition was attempted on an expired command (Phase 0.5 invariant: "Expired command
 * -> DENY"). Callers translate this into [CommandLifecycleTracker.denyForExpiry].
 */
class CommandExpiredException(val commandId: UUID, message: String) : CommandLifecycleException(message)

/**
 * Command lifecycle, contract spec §13.1 (Phase 0.3 §14, as states) — the pinned state
 * machine every [VehicleCommand] moves through:
 *
 * ```
 * CREATED -> VALIDATED -> POLICY_CHECKED -> AUTHORIZED -> EXECUTING -> REPORTED -> VERIFYING -> VERIFIED
 *             \                                                        \
 *              -> DENIED (terminal)                                     -> EXECUTION_FAILED (terminal)
 * ```
 *
 * Any transition not drawn there is illegal and is REJECTED, never coerced. A command may
 * never move from CREATED directly to EXECUTING — the structural form of Part 9's
 * "no shortcut" rule.
 *
 * Pinned transition graph (exactly as drawn, per contract spec §13.1 amended by
 * ADR-018 D2/D3; the escapes are DENIED and EXECUTION_FAILED):
 *
 * ```
 * CREATED      -> { VALIDATED }
 * VALIDATED    -> { POLICY_CHECKED, DENIED }
 * POLICY_CHECKED -> { AUTHORIZED, DENIED }
 * AUTHORIZED   -> { EXECUTING, DENIED }
 * EXECUTING    -> { REPORTED, EXECUTION_FAILED }
 * REPORTED     -> { VERIFYING }
 * VERIFYING    -> { VERIFIED, EXECUTION_FAILED }  // verification failure escape: ADR-018 D3
 * VERIFIED / DENIED / EXECUTION_FAILED -> terminal
 * ```
 *
 * INTERPRETATION FLAG (Sprint 2, flagged in the sprint report; RESOLVED by ADR-018 D2):
 * the spec's ASCII diagram draws a single `↘ DENIED` whose attachment point is ambiguous
 * (it sits under the VALIDATED..AUTHORIZED chain). ADR-018 D2 pins the fail-closed denial
 * escape from exactly the three pre-execution gates (VALIDATED, POLICY_CHECKED, AUTHORIZED
 * — a denial can be produced by validation, policy, or authorization); CREATED -> DENIED
 * stays illegal (expiry denial of a still-CREATED command goes through the dedicated
 * denyForExpiry operation, not a graph edge), and post-execution failures are
 * EXECUTION_FAILED, never DENIED. Relaxing nothing else: every stage transition must still
 * occur in the pinned order, and CREATED can never skip to EXECUTING.
 *
 * Phase 0.5 invariants enforced mechanically:
 *  - **Replay detected -> DENY**: registering a [VehicleCommand.commandId] that is already
 *    tracked throws [CommandReplayException].
 *  - **Expired command -> DENY**: a transition up to EXECUTING, or to VERIFIED, on a command
 *    whose `timestamp + timeout` has passed throws [CommandExpiredException]; the explicit
 *    [denyForExpiry] moves an expired pre-execution command to the terminal DENIED state.
 *    REPORTED and VERIFYING are exempt (ADR-133): they record a write already sent.
 *
 * Sprint 8 (roadmap §26, ADR-021 D2): the refusal paths this tracker OWNS are audited into
 * the §23 security log — register-collision emits REPLAY_REJECTED; [denyForExpiry] emits
 * POLICY_DENIAL with the §4 EXPIRED_COMMAND invariant. Both events carry the commandId as
 * correlationId. The audit sink is OPTIONAL (null = no-op): existing callers are
 * unaffected; the tracker behaves identically when no log is wired.
 */
class CommandLifecycleTracker(
    private val clock: () -> Instant = { Instant.now() },
    private val audit: SecurityAuditLog? = null,
) {

    private val states = LinkedHashMap<UUID, CommandLifecycleState>()
    private val commands = LinkedHashMap<UUID, VehicleCommand>()

    /**
     * Registers [command] in the initial CREATED state. A commandId that is already tracked
     * is a replay (Phase 0.5) and is refused with [CommandReplayException].
     */
    fun register(command: VehicleCommand): CommandLifecycleState {
        if (command.commandId in commands) {
            // §23 REPLAY_REJECTED: the refusal is audited here because this tracker is the
            // gate that DETECTED the replay (ADR-021 D2 — emitters are the gates that own
            // the refusal, not their future callers).
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.REPLAY_REJECTED,
                    occurredAt = clock(),
                    correlationId = command.commandId,
                )
            )
            throw CommandReplayException(
                command.commandId,
                "CommandLifecycle: commandId ${command.commandId} already registered — " +
                    "replay detected (Phase 0.5 invariant), refusing re-registration",
            )
        }
        commands[command.commandId] = command
        states[command.commandId] = CommandLifecycleState.CREATED
        return CommandLifecycleState.CREATED
    }

    /** Unknown id -> `null` (fail-closed; callers must not act on untracked commands). */
    fun state(commandId: UUID): CommandLifecycleState? = states[commandId]

    /** The registered command record for [commandId], or `null` if untracked. */
    fun command(commandId: UUID): VehicleCommand? = commands[commandId]

    fun isTerminal(commandId: UUID): Boolean = states[commandId]?.isTerminal ?: false

    /** ADR-133: whether [commandId]'s deadline has passed. Unknown id -> false (nothing to expire). */
    fun isExpired(commandId: UUID): Boolean {
        val command = commands[commandId] ?: return false
        return clock().isAfter(command.timestamp.plusMillis(command.timeout.toLong()))
    }

    /**
     * Moves the tracked command to [target], enforcing the pinned §13.1 graph and the
     * expiry invariant. Returns the new state.
     *
     * @throws CommandExpiredException if the command's deadline has passed and [target] needs
     *   a live one: everything except DENIED, EXECUTION_FAILED, REPORTED and VERIFYING (ADR-133)
     * @throws CommandLifecycleException for untracked commands and illegal transitions
     */
    fun transition(commandId: UUID, target: CommandLifecycleState): CommandLifecycleState {
        val current = states[commandId]
            ?: throw CommandLifecycleException(
                "CommandLifecycle: unknown commandId $commandId — refusing to transition an " +
                    "untracked command"
            )
        val legalTargets = CommandLifecycleState.LEGAL_TRANSITIONS[current]
            ?: throw CommandLifecycleException(
                "CommandLifecycle: no outgoing transitions from terminal state $current " +
                    "(spec §13.1)"
            )
        if (target !in legalTargets) {
            throw CommandLifecycleException(
                "CommandLifecycle: illegal transition $current -> $target (spec §13.1); " +
                    "legal targets: $legalTargets"
            )
        }
        if (target !in NO_LIVE_DEADLINE_NEEDED) {
            // Everything else requires a live deadline (Phase 0.5: expired command -> DENY).
            ensureNotExpired(commandId)
        }
        states[commandId] = target
        return target
    }

    /**
     * Drives a command one deterministic step forward along the happy path — the pinned
     * successor of its current state (CREATED -> VALIDATED -> POLICY_CHECKED -> AUTHORIZED
     * -> EXECUTING -> REPORTED -> VERIFYING -> VERIFIED). Terminal and DENIED states have
     * no successor. Returns the new state.
     */
    fun advance(commandId: UUID): CommandLifecycleState {
        val current = states[commandId]
            ?: throw CommandLifecycleException(
                "CommandLifecycle: unknown commandId $commandId"
            )
        val successor = current.successor
            ?: throw CommandLifecycleException(
                "CommandLifecycle: $current has no happy-path successor (spec §13.1)"
            )
        return transition(commandId, successor)
    }

    /**
     * Fail-closed denial escape for an expired command (Phase 0.5: "Expired command ->
     * DENY"). Legal only while the command is pre-execution (CREATED..AUTHORIZED): once
     * execution has begun, a deadline overrun surfaces through the adapter result /
     * verification states, not as a lifecycle denial.
     */
    fun denyForExpiry(commandId: UUID): CommandLifecycleState {
        val current = states[commandId]
            ?: throw CommandLifecycleException(
                "CommandLifecycle: unknown commandId $commandId"
            )
        check(current in EXPIRY_DENYABLE_STATES) {
            "CommandLifecycle: expiry denial not applicable from $current — execution-stage " +
                "timeouts surface via the adapter result / verification states (spec §13.1)"
        }
        val command = commands.getValue(commandId)
        val deadline = command.timestamp.plusMillis(command.timeout.toLong())
        check(clock().isAfter(deadline)) {
            "CommandLifecycle: command $commandId has not expired (deadline $deadline) — " +
                "denyForExpiry is only for the Phase 0.5 expired-command denial path"
        }
        states[commandId] = CommandLifecycleState.DENIED
        // §23 POLICY_DENIAL with the §4 EXPIRED_COMMAND invariant: the lifecycle's own
        // fail-closed expiry denial (ADR-021 D4 — the §4 row has no domain ErrorType and
        // audits under the denial family).
        audit?.record(
            SecurityEvent.of(
                type = SecurityEventType.POLICY_DENIAL,
                occurredAt = clock(),
                correlationId = commandId,
                invariant = SecurityInvariant.EXPIRED_COMMAND,
            )
        )
        return CommandLifecycleState.DENIED
    }

    private fun ensureNotExpired(commandId: UUID) {
        val command = commands.getValue(commandId)
        val deadline = command.timestamp.plusMillis(command.timeout.toLong())
        if (clock().isAfter(deadline)) {
            throw CommandExpiredException(
                commandId,
                "CommandLifecycle: command $commandId expired at $deadline (timestamp " +
                    "${command.timestamp} + timeout ${command.timeout}ms) — expired command " +
                    "-> DENY (Phase 0.5 invariant)",
            )
        }
    }

    private companion object {
        /**
         * DENIED and EXECUTION_FAILED are escapes, not progress. ADR-133: REPORTED and VERIFYING record what
         * already happened to a write that was sent, so a command that overran can still walk to a terminal
         * state instead of being stranded. VERIFIED, the only success, still needs a live deadline.
         */
        val NO_LIVE_DEADLINE_NEEDED: Set<CommandLifecycleState> = setOf(
            CommandLifecycleState.DENIED,
            CommandLifecycleState.EXECUTION_FAILED,
            CommandLifecycleState.REPORTED,
            CommandLifecycleState.VERIFYING,
        )

        val EXPIRY_DENYABLE_STATES: Set<CommandLifecycleState> = setOf(
            CommandLifecycleState.CREATED,
            CommandLifecycleState.VALIDATED,
            CommandLifecycleState.POLICY_CHECKED,
            CommandLifecycleState.AUTHORIZED,
        )
    }
}
