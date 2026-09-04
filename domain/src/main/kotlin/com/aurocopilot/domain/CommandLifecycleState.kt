package com.aurocopilot.domain

/**
 * Command lifecycle states, contract spec §13.1 (Phase 0.3 §14, as states). The pinned
 * machine lives with the other state-machine vocabulary ([VerificationState], [IntentState])
 * in :domain; the tracker that enforces it sits in :tooling (L5).
 *
 * ```
 * CREATED -> VALIDATED -> POLICY_CHECKED -> AUTHORIZED -> EXECUTING -> REPORTED -> VERIFYING -> VERIFIED
 * ```
 *
 * with the terminal escapes DENIED and EXECUTION_FAILED. Any transition not drawn in
 * §13.1 (as amended by ADR-018 D3) is illegal. A command may never move from CREATED
 * directly to EXECUTING — the structural form of Phase 0.2 Part 9's "no shortcut" rule.
 *
 * The spec's ASCII diagram draws the `↘ DENIED` escape beside the VALIDATED..AUTHORIZED
 * chain; because a fail-closed denial can be produced by validation, policy, or
 * authorization alike, DENIED is legal from every pre-execution stage, while execution-stage
 * failures are EXECUTION_FAILED (interpretation flagged in the Sprint 2 notes).
 *
 * ADR-018 D3: the spec's §13.1 diagram draws no escape from VERIFYING on a failed
 * verification, which would strand the command in a non-terminal state. A verification
 * failure (a MISMATCH/TIMEOUT/STALE [VerificationRecord] attached) is an execution failure:
 * `VERIFYING -> EXECUTION_FAILED` is therefore a legal edge. [VERIFIED] remains the ONLY
 * success terminal; the VERIFIED path still requires the full REPORTED -> VERIFYING walk,
 * so the edge cannot be used to skip REPORTED.
 */
enum class CommandLifecycleState {
    CREATED,
    VALIDATED,
    POLICY_CHECKED,
    AUTHORIZED,
    EXECUTING,
    REPORTED,
    VERIFYING,
    VERIFIED,
    DENIED,
    EXECUTION_FAILED;

    /** spec §13.1: DENIED and EXECUTION_FAILED are terminal; VERIFIED is the success terminal. */
    val isTerminal: Boolean
        get() = this in TERMINAL_STATES

    /** The next state along the pinned happy path, `null` for terminal / DENIED states. */
    val successor: CommandLifecycleState?
        get() = when (this) {
            CREATED -> VALIDATED
            VALIDATED -> POLICY_CHECKED
            POLICY_CHECKED -> AUTHORIZED
            AUTHORIZED -> EXECUTING
            EXECUTING -> REPORTED
            REPORTED -> VERIFYING
            VERIFYING -> VERIFIED
            VERIFIED, DENIED, EXECUTION_FAILED -> null
        }

    companion object {
        val TERMINAL_STATES: Set<CommandLifecycleState> = setOf(VERIFIED, DENIED, EXECUTION_FAILED)

        /**
         * spec §13.1 transition graph, exactly as pinned (see class KDoc for the DENIED note
         * and the VERIFYING -> EXECUTION_FAILED verification-failure escape, ADR-018 D3).
         */
        val LEGAL_TRANSITIONS: Map<CommandLifecycleState, Set<CommandLifecycleState>> = mapOf(
            CREATED to setOf(VALIDATED),
            VALIDATED to setOf(POLICY_CHECKED, DENIED),
            POLICY_CHECKED to setOf(AUTHORIZED, DENIED),
            AUTHORIZED to setOf(EXECUTING, DENIED),
            EXECUTING to setOf(REPORTED, EXECUTION_FAILED),
            REPORTED to setOf(VERIFYING),
            VERIFYING to setOf(VERIFIED, EXECUTION_FAILED), // failure escape: ADR-018 D3
            VERIFIED to emptySet(),
            DENIED to emptySet(),
            EXECUTION_FAILED to emptySet(),
        )
    }
}
