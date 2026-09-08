package com.aurocopilot.ui

import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.tooling.CommandResult

/**
 * L1 presentation model (ADR-025 D1): display-ready screen state, mapped ONLY from the
 * pinned shapes — the §10 turn shapes (`ConversationTurn` summaries + `TurnResponse`
 * replies) and the executor's typed `CommandResult` (whose `Verified` arm carries the
 * `VerificationRecord`). Nothing here is a wire object (no schemaVersion): the L1 surface
 * renders; the wire contract lives below it and stays untouched (ADR-025 Impact).
 *
 * The vehicle-state surface is deliberately the READ path's observed value, never a direct
 * adapter touch (Part 27: `:ui` never depends on `:vehicle-integration`): a
 * `get_*` read turn's `ReadResult.observed` is what the driver sees for "current value".
 */
data class UiScreenState(
    /** The session's visible turns, oldest first: utterance + deterministic reply. */
    val conversation: List<UiConversationTurn>,
    /** Verification result of the last command, when one ran (null before any turn). */
    val lastOutcome: UiCommandOutcome?,
)

/** One visible exchange: the user's utterance and the assistant's deterministic reply. */
data class UiConversationTurn(
    val utterance: String,
    val reply: UiReply,
)

/** The reply as the L1 surface needs it: text + register + response mode. */
data class UiReply(
    val text: String,
    val language: Language,
    val mode: ResponseMode,
) {
    companion object {
        fun from(response: TurnResponse): UiReply = UiReply(
            text = response.text,
            language = response.language,
            mode = response.mode,
        )
    }
}

/**
 * The closed L1 outcome vocabulary, mapped from the sealed [CommandResult] — one arm per
 * executor outcome so a screen can never invent a state the chain did not produce.
 * [verified] is true ONLY for the licensing [CommandResult.Verified] arm (Phase 0.5 §14 /
 * ADR-022 D3); every other arm is structurally unable to claim success.
 */
sealed interface UiCommandOutcome {
    val verified: Boolean

    /** Success-licensable verification record (state + target + observed). */
    data class VerifiedOutcome(
        val state: VerificationState,
        val claimed: Boolean,
        val target: String,
        val observed: String?,
    ) : UiCommandOutcome {
        override val verified: Boolean get() = claimed
    }

    /** Executed but not confirmed — never success (Phase 0.5 §4/§14). */
    data object UnverifiedOutcome : UiCommandOutcome {
        override val verified: Boolean = false
    }

    /** Policy denied — the command never ran (Phase 0.5 §5). */
    data object DeniedOutcome : UiCommandOutcome {
        override val verified: Boolean = false
    }

    /** §13.2 confirmation pending — the turn is waiting on the user's yes. */
    data object ConfirmationOutcome : UiCommandOutcome {
        override val verified: Boolean = false
    }

    /** Execution refused — honest "couldn't complete", no success claim (Phase 0.5 §26). */
    data object RefusedOutcome : UiCommandOutcome {
        override val verified: Boolean = false
    }

    /** Read branch: reports the observed value; never an outcome claim. */
    data class ReadOutcome(
        val propertyId: String,
        val observed: String,
    ) : UiCommandOutcome {
        override val verified: Boolean = false
    }
}

/**
 * Maps the composed-turn outputs onto [UiScreenState]. Pure and deterministic — the L1
 * surface never interprets executor internals, it renders what the mapper produces.
 */
class UiStateMapper {

    /**
     * @param turns the session's visible exchanges in order (utterance + reply per turn)
     * @param lastResult the last executor outcome (null when the last turn never executed)
     */
    fun map(
        turns: List<Pair<String, TurnResponse>>,
        lastResult: CommandResult?,
    ): UiScreenState = UiScreenState(
        conversation = turns.map { (utterance, reply) ->
            UiConversationTurn(utterance = utterance, reply = UiReply.from(reply))
        },
        lastOutcome = lastResult?.let(::toUiOutcome),
    )

    private fun toUiOutcome(result: CommandResult): UiCommandOutcome = when (result) {
        is CommandResult.Verified -> {
            val record = result.record
            UiCommandOutcome.VerifiedOutcome(
                state = record.state,
                claimed = licensesSuccessClaim(record),
                target = display(record.targetValue),
                observed = record.observedValue?.let(::display),
            )
        }

        is CommandResult.ExecutedUnverified -> UiCommandOutcome.UnverifiedOutcome
        is CommandResult.Denied -> UiCommandOutcome.DeniedOutcome
        is CommandResult.ConfirmationRequired -> UiCommandOutcome.ConfirmationOutcome
        is CommandResult.Refused -> UiCommandOutcome.RefusedOutcome
        is CommandResult.ReadResult -> UiCommandOutcome.ReadOutcome(
            propertyId = "vehicle-state",
            observed = display(result.observed),
        )
    }

    /** Display rendering of a [Value] — fixture-grade, mirroring TurnResponder's display. */
    private fun display(value: Value): String = when (value) {
        is Value.StringValue -> value.v
        is Value.NumberValue -> value.v.toString()
        is Value.BooleanValue -> value.v.toString()
        is Value.NullValue -> "null"
    }
}

/**
 * The AAOS shell port (ADR-025 D4): the interface the future Compose-for-Automotive module
 * (its own module, not `:app`) implements. This sprint's "screen" is the demo runner in
 * `:app`, which implements this port as a transcript printer.
 */
fun interface UiHost {
    fun render(state: UiScreenState)
}