package com.aurocopilot.ui

import com.aurocopilot.agent.conversation.ConversationRecorder
import com.aurocopilot.agent.conversation.PendingConfirmation
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.domain.DenyReason
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.memory.MemoryStoreId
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
    /**
     * Sprint 21 (ADR-037): the Phase 0.5 §20 memory-persistence control surface — one row per
     * WIRED logical store, so the driver can see and change what the app may record. Empty
     * when no control is bound (the JVM demo, whose binding stays filesystem-free).
     */
    val memoryPersistence: List<UiMemoryScope> = emptyList(),
    /**
     * Sprint 21 (ADR-037): non-null while the last completed turn is WAITING on a §13.2
     * confirmation and the surface holds its token. Drives the accept/deny affordance; the
     * answer is submitted through the one §13.2 authority, never from here.
     */
    val confirmation: UiConfirmationPrompt? = null,
    /**
     * Sprint 21 (ADR-037): a memory-layer failure the driver must be told about — either a
     * persisted write that did not happen or a store that could not be READ (in which case
     * persistence is off and [UiMemoryError.recoverable] says whether an action exists).
     */
    val memoryError: UiMemoryError? = null,
    /** How many turns the conversation store currently holds — §20's "view" of stored data. */
    val storedTurns: Int = 0,
    /**
     * Sprint 21 (ADR-037): the most recent NON-FATAL memory write failure, or null.
     *
     * It exists because §23's audit vocabulary is closed at seven classes and none of them
     * describes a memory write that failed, so such a failure can neither be audited nor be
     * swallowed: it is disclosed here instead. The turn itself is unaffected — the command has
     * already run and its verification is the success authority — but a driver whose car has
     * stopped recording must be able to see that, rather than inferring it from a stored-turn
     * count that has quietly stopped advancing.
     */
    val memoryWriteFailure: UiMemoryWriteFailure? = null,
)

/**
 * P4 (ADR-051): the closed turn-phase vocabulary the shell renders.
 *
 * The set is deliberately three members, not five: the chain's execute→observe→verify leg
 * runs atomically inside [CommandTurnProcessor.route], so no seam between the shell and the
 * reply can distinguish "executing" from "verifying" — emitting such phases would state a
 * distinction nobody can see. What IS observable is the model leg (whose decode partials
 * tick the token count) and the whole-turn span, so:
 *
 *  - IDLE: no turn in flight (a settled turn is IDLE with its result on the surface);
 *  - IN_FLIGHT: a turn has been submitted and has not settled — liveness comes from the
 *    partial-token tick when the decode-progress mirror is bound;
 *  - FAILED: the turn threw outside the chain's closed failure vocabulary (the chain
 *    completes its own failures as deterministic replies; this is the crash the shell
 *    would otherwise die by), stated per §22 as a class name.
 *
 * The phase is LIVE activity state, deliberately NOT a [UiScreenState] field: the mapped
 * screen state is produced by [UiStateMapper.map] at settle points, while the phase changes
 * mid-turn from a background thread — carrying it through the mapper would either re-map the
 * whole state per token or show a stale phase for the whole turn.
 */
enum class UiTurnPhase {
    IDLE,
    IN_FLIGHT,
    FAILED,
}

/** P4 (ADR-051): an unexpected turn failure, as the L1 surface states it (§22 class name). */
data class UiTurnFailure(
    val cause: String,
)

/**
 * A memory write failure as the L1 surface renders it. Carries the two facts the recorder
 * exposes and nothing else — never an exception message, which could contain user text (§22:
 * no free text crosses into presentation).
 */
data class UiMemoryWriteFailure(
    /** Which speaker's record failed to store ("USER" / "ASSISTANT"). */
    val speaker: String,
    /** The exception's class name only — the diagnostic, without the message. */
    val cause: String,
)

/**
 * One §20 persistence scope as the L1 surface renders it: the CLOSED store key (so a toggle
 * can never name a store the platform does not have) plus a display label.
 *
 * Only the three stores a pipeline actually WIRES are offered: `agent_checkpoint_store` is
 * deliberately unconstructed until something consumes a checkpoint (ADR-035 D7), and a
 * control that governs nothing would be a toggle the user could flip with no effect.
 */
data class UiMemoryScope(
    val store: MemoryStoreId,
    val label: String,
    val allowed: Boolean,
)

/**
 * The §13.2 confirmation AFFORDANCE (ADR-027 / ADR-037): what the driver is being asked to
 * confirm.
 *
 * **Display-only by construction** — it carries what the prompt must SAY and never the
 * correlation id. The token stays in the layer that can submit it, so the L1 surface is
 * structurally unable to synthesize an approval: it can only ask, and the answer travels the
 * same closed-set classifier a typed or spoken "yes" does (one §13.2 authority, ADR-027).
 */
data class UiConfirmationPrompt(
    val toolName: String,
    val argumentsSummary: String,
    /** ADR-143: the capability the tool writes, from the frozen catalog (null when the tool is not in it). */
    val capability: String? = null,
    /** ADR-143: the value asked for, as the badge shows values ("20 °C"); null for an on/off write or no catalog entry. */
    val target: String? = null,
    /** ADR-143: for an on/off write, the state asked for; the surface words it per chrome language. */
    val switchedOn: Boolean? = null,
)

/**
 * A memory-layer failure, as the L1 surface states it (ADR-037 D5, ADR-035 N7).
 *
 * @property cause the exception's class name, NEVER its message — a message could carry stored
 *   user content, and Phase 0.5 §22's never-log list applies to what the platform displays too.
 * @property recoverable true when this surface has an action that fixes it (erase the stored
 *   memory and rebind); false when the driver can only be told.
 */
data class UiMemoryError(
    val cause: String,
    val recoverable: Boolean,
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
    /**
     * Plan Phase 6: the corpus sections a knowledge answer quoted (`Concept › Section` titles), so
     * the surface shows where it came from. Empty on every other reply — never invented for one.
     */
    val sources: List<String> = emptyList(),
    /**
     * ADR-104: true when the on-device model WROTE the text from [sources] (validated against them);
     * the surface then says so beside the citation. False for quoted, fixed or command replies.
     */
    val generated: Boolean = false,
) {
    init {
        require(!generated || sources.isNotEmpty()) { "UiReply: a generated reply must carry its sources" }
    }

    companion object {
        fun from(response: TurnResponse, sources: List<String> = emptyList(), generated: Boolean = false): UiReply = UiReply(
            text = response.text,
            language = response.language,
            mode = response.mode,
            sources = sources,
            generated = generated && sources.isNotEmpty(),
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

    /**
     * A verification record the badge can state values from (state + target + observed). Only a licensing
     * record has [claimed] true: ADR-133's CLOSE_MATCH also lands here, with [claimed] false.
     */
    data class VerifiedOutcome(
        val state: VerificationState,
        val claimed: Boolean,
        /** ADR-113: the value as the badge shows it — digits and the unit ("22 °C"), never an id. */
        val target: String,
        val observed: String?,
        /** ADR-113: the verified capability, so the surface can name it (null on legacy fixtures). */
        val capability: String? = null,
        /** ADR-113: for an on/off capability, the state the car reports; the badge words it per chrome language. */
        val switchedOn: Boolean? = null,
    ) : UiCommandOutcome {
        override val verified: Boolean get() = claimed
    }

    /** Executed but not confirmed — never success (Phase 0.5 §4/§14). */
    data object UnverifiedOutcome : UiCommandOutcome {
        override val verified: Boolean = false
    }

    /**
     * Policy denied — the command never ran (Phase 0.5 §5).
     *
     * [reason] is WHY, when the denial was a permission one: ADR-066's taxonomy, carried out of
     * `:tooling` by ADR-067 so the surface can say which situation the driver is in — a grant they
     * can turn on themselves, a build no driver action can fix, or a state that could not be read
     * at all. It is `null` when the refusal was a capability or validation error, which is not a
     * grantability question and so has no member in that taxonomy.
     *
     * A parameter, not a display string: the taxonomy is structured (`:domain`) and the wording
     * stays in `res/` (Phase 0.5 §21/§22).
     */
    data class DeniedOutcome(val reason: DenyReason?) : UiCommandOutcome {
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
        /** ADR-113: an on/off reading, worded per chrome language rather than "true"/"false". */
        val switchedOn: Boolean? = null,
    ) : UiCommandOutcome {
        override val verified: Boolean = false
    }
}

/**
 * Maps the composed-turn outputs onto [UiScreenState]. Pure and deterministic — the L1
 * surface never interprets executor internals, it renders what the mapper produces.
 */
class UiStateMapper {

    private companion object {
        val LEADING_NUMBER = Regex("^-?\\d+(\\.\\d+)?")
        const val EXACT_EPSILON: Double = 1e-9
    }

    /**
     * @param turns the session's visible exchanges in order (utterance + reply per turn)
     * @param lastResult the last executor outcome (null when the last turn never executed)
     */
    fun map(
        turns: List<Pair<String, TurnResponse>>,
        lastResult: CommandResult?,
        persistence: Map<MemoryStoreId, Boolean> = emptyMap(),
        storedTurns: Int = 0,
        writeFailure: ConversationRecorder.WriteFailure? = null,
        pendingConfirmation: PendingConfirmation? = null,
        memoryError: UiMemoryError? = null,
        /** Plan Phase 6: per-turn cited sections, aligned with [turns] by index (missing = none). */
        sources: List<List<String>> = emptyList(),
        /** ADR-104: per-turn "the model wrote this from its sources", aligned with [turns] (missing = false). */
        generated: List<Boolean> = emptyList(),
    ): UiScreenState = UiScreenState(
        conversation = turns.mapIndexed { index, (utterance, reply) ->
            UiConversationTurn(
                utterance = utterance,
                reply = UiReply.from(reply, sources.getOrNull(index).orEmpty(), generated.getOrNull(index) ?: false),
            )
        },
        lastOutcome = lastResult?.let(::toUiOutcome),
        memoryPersistence = persistence.map { (store, allowed) ->
            UiMemoryScope(store = store, label = labelFor(store), allowed = allowed)
        },
        storedTurns = storedTurns,
        memoryWriteFailure = writeFailure?.let {
            UiMemoryWriteFailure(speaker = it.speaker.name, cause = it.cause)
        },
        confirmation = pendingConfirmation?.let {
            // ADR-143: the capability from the frozen catalog, so the prompt can name what it asks about in
            // words — but ONLY when the words are the whole command: exactly one bound argument (a zone or any
            // other extra keeps the raw summary) and a value whose shown digits are its exact value (20.25
            // would show as 20.3). A tool outside the catalog keeps its raw summary too: never a guessed name.
            val capability = com.aurocopilot.tooling.MvpToolCatalog.ALL.firstOrNull { tool -> tool.name == it.toolName }
                ?.capability
                ?.takeIf { _ -> it.boundArgumentNames.size == 1 }
            val on = (it.targetValue as? Value.BooleanValue)?.v
            UiConfirmationPrompt(
                toolName = it.toolName,
                argumentsSummary = it.argumentsSummary,
                capability = capability,
                target = if (capability == null || on != null) null else exactDisplay(it.targetValue, capability),
                switchedOn = if (capability == null) null else on,
            )
        },
        memoryError = memoryError,
    )

    /** Display label for a §20 scope — the user-facing name of the store, not its file name. */
    private fun labelFor(store: MemoryStoreId): String = when (store) {
        MemoryStoreId.CONVERSATION -> "Conversation memory"
        MemoryStoreId.PREFERENCE -> "Preference memory"
        MemoryStoreId.VEHICLE_MEMORY -> "Vehicle memory"
        MemoryStoreId.AGENTIC_CHECKPOINT -> "Agent checkpoints"
    }

    private fun toUiOutcome(result: CommandResult): UiCommandOutcome = when (result) {
        is CommandResult.Verified -> {
            val record = result.record
            val capability = result.command.capability
            UiCommandOutcome.VerifiedOutcome(
                state = record.state,
                claimed = licensesSuccessClaim(record),
                target = display(record.targetValue, capability),
                observed = record.observedValue?.let { display(it, capability) },
                capability = capability,
                switchedOn = ((record.observedValue ?: record.targetValue) as? Value.BooleanValue)?.v,
            )
        }

        // ADR-133: a CLOSE_MATCH is not a success, but the badge still shows both values: "close" says
        // more than "unverified". It keeps the arm that carries them, with claimed = false.
        is CommandResult.ExecutedUnverified ->
            if (result.record.state == VerificationState.CLOSE_MATCH) {
                val capability = result.command.capability
                UiCommandOutcome.VerifiedOutcome(
                    state = result.record.state,
                    claimed = false,
                    target = display(result.record.targetValue, capability),
                    observed = result.record.observedValue?.let { display(it, capability) },
                    capability = capability,
                )
            } else {
                UiCommandOutcome.UnverifiedOutcome
            }

        is CommandResult.Denied -> UiCommandOutcome.DeniedOutcome(result.permissionDenial)
        is CommandResult.ConfirmationRequired -> UiCommandOutcome.ConfirmationOutcome
        is CommandResult.Refused -> UiCommandOutcome.RefusedOutcome
        is CommandResult.ReadResult -> UiCommandOutcome.ReadOutcome(
            propertyId = "vehicle-state",
            observed = display(result.observed),
            switchedOn = (result.observed as? Value.BooleanValue)?.v,
        )
    }

    /**
     * ADR-113: a [Value] as the badge shows it — whole numbers without ".0", the capability's unit,
     * and (only as a fallback; the badge words booleans itself from [switchedOn]) "on"/"off".
     */
    /**
     * ADR-143: the value as the badge shows it, only when those digits ARE the value; null otherwise (a
     * non-number, or a number the display would round), so the prompt falls back to the raw summary.
     */
    private fun exactDisplay(value: Value, capability: String): String? {
        val number = (value as? Value.NumberValue)?.v ?: return null
        val text = com.aurocopilot.agent.respond.CapabilityWording.neutralValue(capability, value) ?: return null
        val shown = LEADING_NUMBER.find(text)?.value?.toDoubleOrNull() ?: return null
        return text.takeIf { kotlin.math.abs(shown - number) < EXACT_EPSILON }
    }

    private fun display(value: Value, capability: String? = null): String =
        com.aurocopilot.agent.respond.CapabilityWording.neutralValue(capability, value)
            ?: when (value) {
                is Value.BooleanValue -> if (value.v) "on" else "off"
                else -> "—"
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