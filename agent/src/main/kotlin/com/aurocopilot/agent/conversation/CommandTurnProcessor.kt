package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.GroupEntry
import com.aurocopilot.tooling.GroupReadExecutor
import com.aurocopilot.tooling.GroupReadResult
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.ToolRegistry
import java.time.Instant
import java.util.UUID

/**
 * The Sprint 12 L3 text-turn pipeline (ADR-025 D1/D3): the production orchestrator that
 * CLOSES the frozen chain for text input — normalize → startTurn → context assembly →
 * local model → decode+validate → policy/authorize/execute/observe/verify → deterministic
 * reply — where Sprint 6's [VoiceTurnProcessor] stopped at the model (no executor existed
 * yet) and Sprint 10/11 proved the executor at the test rung only.
 *
 * Pipeline (mirrors [VoiceTurnProcessor]'s shape, extends it through L5→L7):
 *
 * ```text
 * process(session, utterance, language?)
 *   ├─ TextNormalizer.normalize(text)     → canonical utterance (ADR-009 / §24–§27)
 *   ├─ ConversationManager.startTurn(+language)   (ADR-020 D1 additive channel)
 *   ├─ ContextAssembler.assemble(...)     → spec §9 pack (vehicle read whole-snapshot
 *   │                                        fail-closed per ADR-019 D2)
 *   ├─ LocalModelProvider.generate(pack)  → Intent (untrusted model output)
 *   ├─ StructuredGenerationParser.validate → IntentValidationResult (spec §2: the ONLY
 *   │                                        path that produces a ToolCall)
 *   │    ├─ Rejected → closed reply family by the intent's terminal state:
 *   │    │     REJECTED   → unsupported (nothing in the frozen catalog matched, §8.1)
 *   │    │     AMBIGUOUS  → clarification (spec §1 boundary rule)
 *   │    │     INVALID    → not-understood (schema/argument violation, fail-closed)
 *   │    │     UNPARSED   → not-understood (decode refusal / AI_ERROR)
 *   │    └─ Accepted  → CommandExecutor.execute(toolCall, action, targetValue)
 *   │                    (freeze-§8 chain: policy → authorize → execute → observe → verify)
 *   │                    → CommandResult → TurnResponder.respondToCommand (ADR-023 D4:
 *   │                    production outcome→reply routing; success wording ONLY from a
 *   │                    licensing VerificationRecord — ADR-022 D3 / Phase 0.5 §14)
 *   └─ completeTurn → CommandTurnOutcome(turnId, reply, result)
 * ```
 *
 * Action/target derivation is schema-driven, never free text: a tool with no required
 * parameters is a GET (read branch, no execution — ADR-022 D1); a tool with a required
 * parameter is a SET whose verification target is that parameter's bound value. The frozen
 * 8-tool catalog has exactly this shape (spec §3.1).
 *
 * Fail-closed notes (same discipline as [VoiceTurnProcessor]):
 *  - a provider-level failure ([SlmProviderException]) completes the turn and falls back
 *    to the deterministic not-understood reply; it is audited as §23 MODEL_FAILURE with
 *    the turnId as correlationId (ADR-021 D2);
 *  - rejection NEVER reaches L5: the validator's state-advanced Intent is the terminal
 *    evidence, and no success wording is possible from any non-verified outcome;
 *  - the normalized text is what the turn records, what reaches the model, and what the
 *    responder's restatement echoes.
 *
 * @param conversationManager owner of the session/turn lifecycle (spec §10)
 * @param assembler context assembly (spec §9)
 * @param model the [LocalModelProvider] port (Sprint 12 binds the deterministic fake;
 *   the real engine replaces it at the same seam — ADR-025 D2)
 * @param parser decode + validate (spec §2 gate)
 * @param executor the freeze-§8 chain (policy → authorize → execute → observe → verify)
 * @param responder deterministic register-adaptive reply families (ADR-020 D2 / ADR-023 D4)
 * @param groupRead the Sprint 11 group-read binding (ADR-023 D1): the frozen catalog's
 *   READ_ONLY tools all carry GROUP capability specifiers (`"HVAC"`/`"AUDIO"`/`"*"` —
 *   Tool.kt keeps the spec's own wording), so every read through this processor expands
 *   through [GroupReadExecutor] against the registry — never a single-capability GET
 *   (policy would DENY a category label, and no read tool names a concrete id).
 *   Null is a structural-defect marker: a validated read tool without this binding
 *   fails closed rather than minting a wrong read. NOTE: ADR-023 D1 pinned the
 *   GroupReadResult vocabulary internal to `:tooling`; this processor consumes it at
 *   the L3 seam — the crossing was accepted by the human ACR (ADR-025 D5, 2026-09-09)
 *   and the L3 read-out shape is pinned in the contract spec §10 as `GroupReadOutcome`;
 *   consumers outside `:tooling` receive only that shape, never the `:tooling` vocabulary.
 * @param normalizer L3 normalization stage (ADR-009)
 * @param audit optional §23 security audit (null = no-op)
 */
class CommandTurnProcessor(
    private val conversationManager: ConversationManager,
    private val assembler: ContextAssembler,
    private val model: LocalModelProvider,
    private val parser: StructuredGenerationParser,
    private val executor: CommandExecutor,
    private val responder: TurnResponder,
    private val toolRegistry: ToolRegistry,
    private val groupRead: GroupReadExecutor? = null,
    private val normalizer: TextNormalizer = TextNormalizer(),
    private val audit: SecurityAuditLog? = null,
) {

    /** Opens a fresh conversation session for a text interaction. */
    fun openSession(): UUID = conversationManager.createSession().sessionId

    /**
     * Processes one utterance through the FULL deterministic chain and returns the
     * executor outcome (when one ran) plus the deterministic reply. The outcome is what
     * the L1 surface maps for the "verification result of the last command" (ADR-025 D1).
     */
    fun process(
        sessionId: UUID,
        utterance: String,
        language: Language? = null,
    ): CommandTurnOutcome {
        require(utterance.isNotBlank()) { "process: utterance must not be blank" }

        val normalized = normalizer.normalize(utterance).text
        val turn = conversationManager.startTurn(sessionId, normalized, language)
        return try {
            val pack = assembler.assemble(sessionId, turn.turnId, normalized)
            val intent = model.generate(pack)
            conversationManager.attachIntent(turn.turnId, intent.intentId)
            route(intent, language, turn.turnId)
        } catch (e: SlmProviderException) {
            // §23 MODEL_FAILURE (ADR-021 D2): the provider's closed error type is the
            // event's errorType; the turn completes so the lifecycle never leaks an open
            // turn, and the user gets the deterministic not-understood reply.
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.MODEL_FAILURE,
                    occurredAt = Instant.now(),
                    correlationId = turn.turnId,
                    errorType = e.error.type,
                )
            )
            conversationManager.completeTurn(turn.turnId)
            CommandTurnOutcome(turnId = turn.turnId, response = responder.notUnderstood(language), result = null)
        }
    }

    private fun route(intent: com.aurocopilot.domain.Intent, language: Language?, turnId: UUID): CommandTurnOutcome {
        val validation = parser.validate(intent)
        if (validation is IntentValidationResult.Rejected) {
            // The validator's state-advanced Intent is the terminal evidence; the reply
            // family follows the terminal state (see class KDoc) — no L5 execution.
            val response = when (validation.intent.state) {
                IntentState.REJECTED -> responder.unsupported(language)
                IntentState.AMBIGUOUS -> responder.clarification(language)
                else -> responder.notUnderstood(language) // INVALID / UNPARSED, fail-closed
            }
            conversationManager.completeTurn(turnId)
            return CommandTurnOutcome(turnId = turnId, response = response, result = null)
        }

        val accepted = validation as IntentValidationResult.Accepted
        conversationManager.attachToolCall(turnId, accepted.toolCall.toolCallId)

        // Schema-driven action/target derivation (see class KDoc).
        val tool = requireNotNull(toolRegistry.lookup(accepted.toolCall.toolName)) {
            "CommandTurnProcessor: validated ToolCall names a tool missing from the registry — structural defect"
        }
        val isRead = tool.schema.parameters.values.none { it.required }
        if (isRead) {
            return readRoute(accepted.toolCall, tool.capability, language, turnId)
        }
        val action = CommandAction.SET
        val requiredParameter = tool.schema.parameters.entries.firstOrNull { it.value.required }?.key
        val targetValue = requiredParameter?.let { accepted.toolCall.boundArguments[it] }

        val result = executor.execute(accepted.toolCall, action, targetValue)
        val response = responder.respondToCommand(result, language)
        conversationManager.completeTurn(turnId)
        return CommandTurnOutcome(turnId = turnId, response = response, result = result)
    }

    /**
     * The read branch (ADR-023 D1): the frozen catalog's READ_ONLY tools all carry GROUP
     * capability specifiers, so every read expands through [GroupReadExecutor] against the
     * capability registry (deterministic discovery — freeze principle 2). Each readable,
     * supported member is read through the executor's gated read branch (policy first, no
     * write lifecycle); a denied/refused member is carried with `observed = null` — never
     * a synthesized value. A zero-member/unknown group denies fail-closed into the
     * unsupported family.
     */
    private fun readRoute(
        toolCall: com.aurocopilot.domain.ToolCall,
        groupSpecifier: String,
        language: Language?,
        turnId: UUID,
    ): CommandTurnOutcome {
        val groupRead = requireNotNull(groupRead) {
            "CommandTurnProcessor: a validated read tool ('${toolCall.toolName}') has no " +
                "group-read binding — structural defect (ADR-023 D1); refusing to mint a " +
                "single-capability GET for group specifier '$groupSpecifier'"
        }
        return when (val result = groupRead.readGroup(toolCall.toolName, groupSpecifier)) {
            is GroupReadResult.GroupDenied -> {
                val response = responder.unsupported(language)
                conversationManager.completeTurn(turnId)
                CommandTurnOutcome(turnId = turnId, response = response, result = null)
            }

            is GroupReadResult.GroupRead -> {
                val entries = result.entries.map { entry ->
                    GroupReadOutcome(
                        capabilityId = when (entry) {
                            is GroupEntry.Read -> entry.capabilityId
                            is GroupEntry.Denied -> entry.capabilityId
                            is GroupEntry.Refused -> entry.capabilityId
                        },
                        observed = (entry as? GroupEntry.Read)?.observed,
                    )
                }
                val read = entries.filter { it.observed != null }.map { it.capabilityId to it.observed!! }
                val response = responder.groupReadOut(read, language)
                conversationManager.completeTurn(turnId)
                CommandTurnOutcome(turnId = turnId, response = response, result = null, groupRead = entries)
            }
        }
    }
}

/**
 * One member's outcome inside a group-label read ([CommandTurnOutcome.groupRead]).
 * [observed] is null when the member was denied or refused — the outcome reports the
 * member honestly, never a synthesized value (ADR-023 D1 posture).
 */
data class GroupReadOutcome(
    val capabilityId: String,
    val observed: Value?,
)

/**
 * Result of one text turn through [CommandTurnProcessor]. [result] is null when the turn
 * was refused before execution (rejection / provider failure); otherwise it is the typed
 * [CommandResult] — [CommandResult.Verified] carries the [com.aurocopilot.domain.VerificationRecord]
 * that the L1 surface maps for the "verification result of the last command" (ADR-025 D1).
 */
data class CommandTurnOutcome(
    val turnId: UUID,
    val response: TurnResponse,
    val result: CommandResult?,
    /** Non-null when the turn ran a group-label read tool (ADR-023 D1 binding). */
    val groupRead: List<GroupReadOutcome>? = null,
)