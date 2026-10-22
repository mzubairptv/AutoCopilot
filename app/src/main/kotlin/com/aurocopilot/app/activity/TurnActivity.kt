package com.aurocopilot.app.activity

import com.aurocopilot.agent.conversation.CommandTurnOutcome
import com.aurocopilot.agent.conversation.TurnChannel
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.MvpToolCatalog

/**
 * ADR-089: one finished turn as an activity entry — closed values only, never the words.
 *
 * The outcome mirrors the verification chain's own honesty: a MATCHED record is VERIFIED and a
 * CLOSE_MATCH record VERIFIED_CLOSE (a caveat, never plain success); an executed-but-unconfirmed command is UNVERIFIED (not a success);
 * reads, analytics and knowledge answers are ANSWERED; a pending §13.2 confirmation is
 * AWAITING_CONFIRMATION; a denial is DENIED; everything else (not understood, unsupported,
 * refused, model failure) is NOT_HANDLED.
 */
object TurnActivity {

    fun kindOf(channel: TurnChannel): ActivityKind = when (channel) {
        TurnChannel.TEXT -> ActivityKind.TEXT_REQUEST
        TurnChannel.VOICE -> ActivityKind.VOICE_REQUEST
    }

    fun outcomeOf(outcome: CommandTurnOutcome): ActivityOutcome = when (val result = outcome.result) {
        // Spec §8 / ADR-017: CLOSE_MATCH licenses a claim only WITH its caveat, so it keeps its own
        // outcome — "verified" alone would flatten it into unqualified success.
        is CommandResult.Verified -> when {
            !licensesSuccessClaim(result.record) -> ActivityOutcome.UNVERIFIED
            result.record.state == VerificationState.CLOSE_MATCH -> ActivityOutcome.VERIFIED_CLOSE
            else -> ActivityOutcome.VERIFIED
        }
        is CommandResult.ExecutedUnverified -> ActivityOutcome.UNVERIFIED
        is CommandResult.ConfirmationRequired -> ActivityOutcome.AWAITING_CONFIRMATION
        is CommandResult.Denied -> ActivityOutcome.DENIED
        is CommandResult.Refused -> ActivityOutcome.NOT_HANDLED
        is CommandResult.ReadResult -> ActivityOutcome.ANSWERED
        null -> when {
            outcome.pendingConfirmation != null -> ActivityOutcome.AWAITING_CONFIRMATION
            outcome.analytics != null || outcome.knowledge != null || outcome.groupRead != null -> ActivityOutcome.ANSWERED
            else -> ActivityOutcome.NOT_HANDLED
        }
    }

    /** A catalog tool id, or `knowledge`; null when the turn touched no tool or source. */
    fun subjectOf(outcome: CommandTurnOutcome, toolName: String?): String? = when {
        outcome.analytics != null -> MvpToolCatalog.QUERY_VEHICLE_ANALYTICS.name
        outcome.knowledge != null -> KNOWLEDGE_SUBJECT
        toolName != null && MvpToolCatalog.ALL.any { it.name == toolName } -> toolName
        else -> null
    }

    /** The subject id for an answer from the local knowledge base. */
    const val KNOWLEDGE_SUBJECT: String = "knowledge"

    /**
     * ADR-094: every subject [subjectOf] can produce — the catalog's tools plus [KNOWLEDGE_SUBJECT].
     * The Activity surface's label table lives in `:ui-analytics`, which may not see the catalog; the
     * shell's test pins that every one of these has a label, so a new tool cannot show a blank row.
     */
    val SUBJECTS: List<String> get() = MvpToolCatalog.ALL.map { it.name } + KNOWLEDGE_SUBJECT
}
