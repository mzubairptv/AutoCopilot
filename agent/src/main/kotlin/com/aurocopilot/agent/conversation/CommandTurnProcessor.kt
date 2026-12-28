package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.language.TextNormalizer
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.respond.TurnResponse
import com.aurocopilot.agent.command.CommandPatternParser
import com.aurocopilot.agent.command.RelativeCommandLeg
import com.aurocopilot.agent.command.RelativeCommandParser
import com.aurocopilot.agent.command.StateQuestionParser
import com.aurocopilot.agent.routing.RoutingDecision
import com.aurocopilot.agent.routing.RoutingVerdict
import com.aurocopilot.agent.routing.ToolRouter
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.PartialToken
import com.aurocopilot.agent.slm.SlmProviderException
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.Value
import com.aurocopilot.safety.SecurityAuditLog
import com.aurocopilot.safety.SecurityEvent
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.ConfirmationCorrelationRegistry
import com.aurocopilot.tooling.ConfirmationExecutor
import com.aurocopilot.tooling.GroupEntry
import com.aurocopilot.tooling.GroupReadExecutor
import com.aurocopilot.tooling.GroupReadResult
import com.aurocopilot.tooling.IntentValidationResult
import com.aurocopilot.tooling.MvpToolCatalog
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
    /**
     * Sprint 14 (ADR-027): the §13.2 confirmation closure — the pending arm registers with
     * it (fail-closed: a confirmable outcome without this binding is a structural defect),
     * a match consumes the pending entry and re-drives the FULL chain, and `denyConfirmed`
     * consumes and audits POLICY_DENIAL. Null = no confirmation handling (see
     * [processConfirmation]).
     */
    private val confirmations: ConfirmationExecutor? = null,
    private val normalizer: TextNormalizer = TextNormalizer(),
    private val audit: SecurityAuditLog? = null,
    /**
     * Sprint 21 (ADR-037): the L4 conversation write path — the recorder appends both
     * speakers' turns once a turn COMPLETES. Null (the default) = no recording, so every
     * pre-existing construction site keeps its exact behaviour and the write path is opt-in
     * at the composition root like every other provider binding (freeze principle 10).
     */
    private val recorder: ConversationRecorder? = null,
    /**
     * Rung 26 (ADR-042 D4): the L1 partial-decode surface. Null (the default) keeps the
     * exact pre-existing behaviour — [runTurn] calls [LocalModelProvider.generate] and no
     * partial reaches anyone. Non-null: the turn runs through [LocalModelProvider.streamGenerate],
     * every partial token is forwarded with its turnId, and the FINAL token's decoded
     * envelope feeds the identical chain (validate → policy → execute → verify → respond).
     * The listener is a mirror, not a decision point: what the L1 surface does with partials
     * is presentation, and it can never alter the turn's outcome.
     */
    private val decodeProgress: ((turnId: UUID, partial: PartialToken) -> Unit)? = null,
    /**
     * ADR-089: told about every COMPLETED turn and the channel it came in on (the activity log's
     * producer). A mirror, like [decodeProgress]: it cannot alter the outcome, and a fault in it
     * is contained — a broken activity log must never break the driver's turn. Null = none.
     */
    private val turnObserver: ((CommandTurnOutcome, TurnChannel) -> Unit)? = null,
    /**
     * The analytics turn leg (ADR-070 ACR-A/ACR-E pathway): a deterministic,
     * analytics-shaped answer for the utterance, or null when this turn is not an analytics
     * question.
     *
     * ## Where it sits and WHY it sits before the model
     *
     * It runs first, on the normalized utterance, for three reasons that are all
     * architectural rather than convenience:
     *
     *  1. **The catalog is frozen.** Analytics data is CONTEXT under ADR-070's ACR-A and
     *     ACR-E ("additive, schema-versioned context fields — never tools"), so there is no
     *     ninth tool for the model to select. Selection therefore has to be deterministic,
     *     and a deterministic leg that runs after the model could only ever be second
     *     guessing it.
     *  2. **No number may come from the model.** Every figure in an [AnalyticsTurnAnswer]
     *     originates in recorded telemetry or the deterministic analytics engine. Running
     *     the leg first makes that structural: the model is never asked for a number at all.
     *  3. **A vehicle-control turn must never be shadowed.** The leg's matcher short-circuits
     *     to null on its control vocabulary, so a "set the temperature" turn is untouched and
     *     still reaches the frozen catalog exactly as before.
     *
     * Null (the default at every construction site) = analytics is not bound, and this
     * processor behaves byte-for-byte as it did before the leg existed.
     *
     * Fail-closed on a leg fault: a thrown leg is audited (§23
     * UNEXPECTED_GRAPH_TERMINATION) and the turn FALLS THROUGH to the ordinary
     * model → tool chain. Analytics is read-only and advisory, so degrading to the
     * pre-existing chain is the safe outcome; swallowing the fault silently is not, which
     * is why the audit event is not optional here.
     */
    private val analytics: AnalyticsTurnLeg? = null,
    /**
     * Plan Phase 4: the knowledge leg (see [KnowledgeTurnLeg]). Unlike [analytics] it runs LAST,
     * as a fallback, and only at the two exits where the chain produced no command: a model
     * failure and a validator rejection (unsupported / not understood). An AMBIGUOUS decode keeps
     * its clarification. A turn the chain answers is therefore never shadowed by retrieval, and
     * with the leg unbound (the default) this processor is byte-for-byte unchanged.
     *
     * A leg fault is audited (§23 UNEXPECTED_GRAPH_TERMINATION) and the chain keeps its own reply.
     */
    private val knowledge: KnowledgeTurnLeg? = null,
    /**
     * ACR-F1 step 2 (ADR-127): the deterministic parser for closed single-value commands. Null (the default
     * at every construction site but the graph) keeps every turn on the model. It runs after the nicety,
     * explanation and analytics routes and before the model; a claim goes through the same [route] a
     * decoded intent does, so it holds no authority of its own.
     */
    private val commandParser: CommandPatternParser? = null,
    /**
     * ADR-129: retrieval before the model and verification after it. Null (the default at every construction
     * site but the shell's) keeps the model path exactly as it was. The router can only stop a call or
     * skip a model run; it never reaches policy, confirmation or execution.
     */
    private val toolRouter: ToolRouter? = null,
    /**
     * ACR-F2 (ADR-134): the deterministic parser for closed questions about a read tool's own state. Null (the default
     * at every construction site but the graph) keeps those turns on the model. It runs straight after the command
     * parser, and a claim goes through the same [route] a decoded read does. It can only name read tools.
     */
    private val stateQuestions: StateQuestionParser? = null,
    /**
     * ACR-R1: the deterministic leg for relative commands ("awaz thori kam kar do", "pankha tez kar do"). Null (the
     * default at every construction site but the graph) keeps those turns on the model, where ADR-125 rule 2, as
     * ACR-R1 narrowed it, asks for the number. It runs straight after the command parser declines, and before the
     * model; a claim becomes an ordinary absolute write, one step from the vehicle's own reading, through the same
     * [route]. With no usable reading, or a strong word ("bohat"), it asks for the number and never reaches the model.
     */
    private val relativeCommands: RelativeCommandLeg? = null,
) {

    /** ADR-129: every MCP call is verified, whether or not model-path routing is bound. No model, so no calibration. */
    private val toolCallVerifier: ToolRouter by lazy { ToolRouter(toolRegistry) }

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
        channel: TurnChannel = TurnChannel.TEXT,
        /**
         * ADR-112: a spoken write is confirmed first. ACR-S1 (ADR-117): the voice processor passes
         * false ONLY when a calibrated confidence cleared its measured gate. Text never confirms here.
         */
        confirmSpokenWrites: Boolean = channel == TurnChannel.VOICE,
    ): CommandTurnOutcome {
        require(utterance.isNotBlank()) { "process: utterance must not be blank" }

        val outcome = processInternal(sessionId, utterance, language, spoken = channel == TurnChannel.VOICE && confirmSpokenWrites)
        // Sprint 21 (ADR-037): record only a COMPLETED turn. A pipeline that threw records
        // nothing — there is no reply to pair with the utterance (ConversationRecorder).
        recorder?.recordTurn(sessionId, utterance, outcome)
        observe(outcome, channel)
        return outcome
    }

    /**
     * ADR-129: the MCP `tools/call` arm. The named tool becomes a proposal in state PARSED, as a parser claim
     * does, and enters the same [route]: L5 validation and write grounding against [utterance], the critic,
     * policy, execution and verification. A write always takes the spoken branch, so it asks the driver
     * first; the answer comes through [processConfirmation], which nothing on the MCP surface can call.
     *
     * Unlike a turn it does exactly what was asked or says why not: no parser, no model, and no read-only
     * exit answering something else. It takes no channel, so the activity log records it as a text request.
     * The client asserts [utterance], so it is not written to conversation memory as something the driver
     * said: the model would read it back as context on later turns.
     */
    fun invokeTool(
        sessionId: UUID,
        toolName: String,
        arguments: Map<String, Value>,
        utterance: String,
        language: Language? = null,
    ): CommandTurnOutcome {
        require(utterance.isNotBlank()) { "invokeTool: utterance must not be blank" }
        val normalized = normalizer.normalize(utterance).text
        val turn = conversationManager.startTurn(sessionId, normalized, language)
        val register = language ?: (commandParser ?: CommandPatternParser()).registerOf(utterance)
        val intent = Intent(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            intentId = UUID.randomUUID(),
            turnId = turn.turnId,
            userRequestId = UUID.randomUUID(),
            intent = toolName,
            target = "",
            entities = emptyMap(),
            arguments = arguments,
            contextRequirements = emptyList(),
            requestedTool = toolName,
            // Nothing reads this (no model decided, so no calibration applies). Zero claims nothing.
            confidence = 0f,
            ambiguityState = AmbiguityState.RESOLVED,
            responseMode = ResponseMode.CONFIRM_RESULT,
            rawUtterance = normalized,
            language = register,
            state = IntentState.PARSED,
            timestamp = Instant.now(),
        )
        conversationManager.attachIntent(turn.turnId, intent.intentId)
        val outcome = route(
            intent,
            register,
            turn.turnId,
            normalized,
            spoken = true,
            legAsked = true,
            gate = { proposal, tool, bound ->
                toolCallVerifier.verify(proposal, tool, bound, normalized, retrieval = null, modelDecided = false)
            },
            readOnlyExits = false,
        )
        observe(outcome, TurnChannel.TEXT)
        return outcome
    }

    /** ADR-089: the observer sees completed turns only; its own fault is contained. */
    private fun observe(outcome: CommandTurnOutcome, channel: TurnChannel) {
        val observer = turnObserver ?: return
        try {
            observer(outcome, channel)
        } catch (_: RuntimeException) {
            // A mirror that throws loses its own record, never the driver's turn.
        }
    }

    /** The turn spine, separated so [process] has exactly one place to record from. */
    private fun processInternal(
        sessionId: UUID,
        utterance: String,
        language: Language?,
        spoken: Boolean,
    ): CommandTurnOutcome {
        val normalized = normalizer.normalize(utterance).text
        val turn = conversationManager.startTurn(sessionId, normalized, language)
        return runTurn(sessionId, turn, normalized, language, spoken, written = utterance)
    }

    /**
     * Sprint 14 (ADR-027): the §13.2 confirmation turn — the user's answer to a pending
     * confirmation. The closed-set classification is deterministic (NEVER the SLM: §13.2
     * correlation is a state machine, not an intent):
     *
     *  - affirmative  → the pending entry is CONSUMED and the confirmed request re-drives
     *    the FULL frozen chain from policy (ADR-023 D2's [ConfirmationExecutor]): every
     *    gate re-runs, the "yes" satisfies exactly the confirmation gate, and the reply
     *    wording is whatever the re-driven outcome licenses — success only via a fresh
     *    licensing verification record.
     *  - negative     → the entry is consumed and the denial is acknowledged
     *    ([TurnResponder.confirmationDenied]); nothing executes; POLICY_DENIAL is audited
     *    by the executor's `denyConfirmed`.
     *  - neither      → the utterance is an ORDINARY turn: it runs the full pipeline in
     *    this turn slot ([runTurn]) and the pending entry stays pending in the registry
     *    until consumed or expired on the injected clock (ADR-023 D2 — no "yes?" loop).
     *
     * Fail-closed: without a [ConfirmationExecutor] binding (confirmations = null) this
     * entry throws — a pending correlation id can never be consumed through an unbound
     * processor (the pending arm never mints a [PendingConfirmation] in that state).
     *
     * @param pending the pending confirmation as carried on the turn outcome that asked
     */
    fun processConfirmation(
        sessionId: UUID,
        utterance: String,
        pending: PendingConfirmation,
        language: Language? = null,
        channel: TurnChannel = TurnChannel.TEXT,
    ): CommandTurnOutcome {
        // The fail-closed binding check runs inside the internal function, so a caller with
        // no §13.2 authority still throws BEFORE anything is recorded (ADR-037).
        val outcome = processConfirmationInternal(sessionId, utterance, pending, language, channel)
        recorder?.recordTurn(sessionId, utterance, outcome)
        observe(outcome, channel)
        return outcome
    }

    /** The §13.2 answer spine; see [processConfirmation] for the recording boundary. */
    private fun processConfirmationInternal(
        sessionId: UUID,
        utterance: String,
        pending: PendingConfirmation,
        language: Language?,
        channel: TurnChannel,
    ): CommandTurnOutcome {
        val confirmationExecutor = requireNotNull(confirmations) {
            "CommandTurnProcessor: processConfirmation with no confirmation binding — a " +
                "pending confirmation cannot be consumed (fail closed)"
        }
        require(utterance.isNotBlank()) { "processConfirmation: utterance must not be blank" }

        val normalized = normalizer.normalize(utterance).text
        val turn = conversationManager.startTurn(sessionId, normalized, language)
        // ADR-155: a SPOKEN answer that is only "jee" asks again. Whisper has heard the owner's "jee nahin" (no) as
        // "jee" (owner check, 2026-12-24), and "jee" alone counts as yes, so a dropped "nahin" would turn a no into a
        // yes. Typed "jee" is what the driver wrote and still confirms.
        val verdict = classifyConfirmation(normalized).let { v ->
            if (v == ConfirmationVerdict.CONFIRM && channel == TurnChannel.VOICE && isBareJee(normalized)) ConfirmationVerdict.ASK_AGAIN else v
        }
        return when (verdict) {
            ConfirmationVerdict.ASK_AGAIN -> {
                // Nothing is consumed or executed: the pending entry stays in the registry (until it expires on the
                // injected clock) and the outcome carries it again, so the next answer is read as an answer.
                conversationManager.completeTurn(turn.turnId)
                CommandTurnOutcome(
                    turnId = turn.turnId,
                    response = responder.confirmationAgain(language),
                    result = null,
                    pendingConfirmation = pending,
                    decidedAhead = TurnDecider.CONFIRMATION,
                )
            }

            ConfirmationVerdict.CONFIRM -> {
                val reDriven = confirmationExecutor.executeConfirmed(
                    correlationId = pending.correlationId,
                    action = CommandAction.SET,
                    targetValue = pending.targetValue,
                )
                // ADR-131: a "yes" that policy then denies names what was refused, as a first ask does.
                val response = responder.respondToCommand(reDriven, language, capability = toolRegistry.lookup(pending.toolName)?.capability)
                conversationManager.completeTurn(turn.turnId)
                CommandTurnOutcome(turnId = turn.turnId, response = response, result = reDriven, decidedAhead = TurnDecider.CONFIRMATION, toolName = pending.toolName)
            }

            ConfirmationVerdict.DENY -> {
                confirmationExecutor.denyConfirmed(pending.correlationId)
                val response = responder.confirmationDenied(language)
                conversationManager.completeTurn(turn.turnId)
                CommandTurnOutcome(turnId = turn.turnId, response = response, result = null, decidedAhead = TurnDecider.CONFIRMATION)
            }

            ConfirmationVerdict.NOT_A_CONFIRMATION ->
                // An ordinary utterance while a confirmation happens to be pending: full
                // pipeline treatment; the registry keeps the entry until consumed/expired.
                runTurn(sessionId, turn, normalized, language, spoken = channel == TurnChannel.VOICE, written = utterance)
        }
    }

    /**
     * The analytics leg's answer for this turn, or null to hand the turn to the ordinary
     * chain. Three outcomes, all deliberate:
     *
     *  - no leg bound → null (no behaviour change at all);
     *  - leg declines the utterance → null (it is not an analytics question);
     *  - leg threw → audited and null, so a read-only advisory fault can never take the
     *    driver down a different path than the one that existed before the leg.
     */
    private fun analyticsAnswerFor(
        normalized: String,
        language: Language?,
        turnId: UUID,
    ): AnalyticsTurnAnswer? {
        val leg = analytics ?: return null
        return try {
            leg.answer(normalized, language, turnId)
        } catch (_: RuntimeException) {
            // §23 (ADR-021 D2): the leg is a pipeline component, so a fault in it is a
            // pipeline fault. correlationId is the turnId the caller already owns — the
            // event carries no free text, so the utterance is never logged (§22).
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.UNEXPECTED_GRAPH_TERMINATION,
                    occurredAt = Instant.now(),
                    correlationId = turnId,
                    errorType = null,
                )
            )
            null
        }
    }

    /**
     * ACR-N1 migration: the analytics leg's answer as a turn outcome, at the two exits where
     * the chain produced no command — a validator rejection (the REFUSAL-closed decode) and a
     * model failure. Null when the leg is unbound, declines the utterance, or faults (the
     * fault is audited inside [analyticsAnswerFor], never swallowed). Analytics takes the
     * rejection exits before the knowledge leg, matching the leg's historical precedence.
     */
    private fun analyticsOutcomeFor(
        normalized: String,
        language: Language?,
        turnId: UUID,
    ): CommandTurnOutcome? {
        // Like knowledgeOutcomeFor: both call sites complete the turn BEFORE the leg is
        // consulted, so this builder only shapes the outcome — it must never re-complete
        // a turn the caller already closed (ConversationManager refuses a second close).
        return analyticsAnswerFor(normalized, language, turnId)?.let { analyticsOutcome(it, turnId) }
    }

    private fun analyticsOutcome(answer: AnalyticsTurnAnswer, turnId: UUID): CommandTurnOutcome =
        CommandTurnOutcome(
            turnId = turnId,
            response = TurnResponse(
                text = answer.text,
                language = answer.language,
                mode = ResponseMode.CONFIRM_RESULT,
            ),
            result = null,
            analytics = answer,
        )

    /**
     * ACR-N1: the ninth tool's read route — through the executor, whose policy gate decides
     * first, and whose analytics arm (bound source or the fail-closed refusal) answers after.
     * The answer text is the narrator's own sentence; the responder returns it without the
     * live-read prefix, and denials/refusals take the ordinary command families.
     */
    private fun analyticsReadRoute(
        toolCall: com.aurocopilot.domain.ToolCall,
        language: Language?,
        turnId: UUID,
    ): CommandTurnOutcome {
        val result = executor.execute(toolCall, CommandAction.GET, null, language)
        val response = responder.respondToAnalyticsRead(result, language)
        conversationManager.completeTurn(turnId)
        return CommandTurnOutcome(turnId = turnId, response = response, result = result)
    }

    /** The shared turn spine (assemble → model → decode/validate → route), try/caught. */
    private fun runTurn(
        sessionId: UUID,
        turn: ConversationTurn,
        normalized: String,
        language: Language?,
        spoken: Boolean = false,
        /** ADR-127: what the driver wrote, before normalization erased its register. */
        written: String = normalized,
    ): CommandTurnOutcome {
        // ADR-104: a conversational nicety ("hello", "thanks", "who are you") is answered from the
        // leg's closed tables before the model — an exact-match table, so a command never matches
        // it, and the answer is fixed text that carries no tool call. A leg without small talk
        // answers null and the turn proceeds unchanged.
        knowledge?.let { leg ->
            val nicety = try { leg.smallTalk(normalized, language) } catch (_: RuntimeException) { null }
            if (nicety != null) {
                conversationManager.completeTurn(turn.turnId)
                return CommandTurnOutcome(
                    turnId = turn.turnId,
                    response = TurnResponse(text = nicety.text, language = nicety.language, mode = ResponseMode.CONFIRM_RESULT),
                    result = null,
                    knowledge = nicety,
                    decidedAhead = TurnDecider.NICETY,
                )
            }
        }
        // ADR-107: an EXPLANATION question ("how is idle time calculated", "what does amber mean",
        // "کیسے / مطلب", "kaise / matlab") is never a command, so it is answered from the bundle before
        // the intent model — which, replayed with the spoken Urdu corpus on gemma, read such questions
        // as vehicle-state reads and answered with a state dump. Only a GROUNDED answer is taken (a
        // question the bundle cannot answer still reaches the model), the closed rule excludes anything
        // with a number or an on/off word, and the knowledge leg holds no tool: nothing can act here.
        if (knowledge != null && RagKnowledgeTurnLeg.isExplanationQuestion(normalized)) {
            knowledgeOutcomeFor(normalized, language, turn.turnId, allowAbstain = false)?.let { explained ->
                conversationManager.completeTurn(turn.turnId)
                return explained
            }
        }
        // ADR-123: an analytics QUESTION is answered by the closed matcher before the model. The
        // bound model routes these to a state read (set 5: both analytics rows), and ADR-087 D3's
        // redirect already replaced that read with the matcher's answer — so the driver got the right
        // answer only after a 20–34 s decode that decided nothing. Two gates keep a command from ever
        // landing here: the matcher's own control guard, and [isAnalyticsQuestionShape] (no number, no
        // command verb in any register — the matcher's guard has no Urdu "کر دو"). A declined or
        // faulted leg is not asked again further down this turn.
        val legAsked = analytics != null && isAnalyticsQuestionShape(normalized)
        if (legAsked) {
            analyticsAnswerFor(normalized, language, turn.turnId)?.let { answer ->
                conversationManager.completeTurn(turn.turnId)
                return analyticsOutcome(answer, turn.turnId)
            }
        }
        // ADR-127: a command fully determined by closed words needs no model, and the model is measured to
        // misread some of them (ur-cmd-fan). The claim runs the unchanged chain: validation, policy,
        // spoken confirmation, execution, verification. A decline runs the model exactly as before.
        commandParser?.let { rules ->
            val claim = rules.decide(normalized) as? CommandPatternParser.Decision.Claim ?: return@let
            val replyLanguage = language ?: rules.registerOf(written)
            val intent = rules.intentFor(claim, normalized, turn.turnId, replyLanguage)
            conversationManager.attachIntent(turn.turnId, intent.intentId)
            val routed = route(intent, replyLanguage, turn.turnId, normalized, spoken, legAsked)
            // A refused claim can still end in a read-only answer: then that leg decided what was said.
            return if (routed.analytics == null && routed.knowledge == null) {
                routed.copy(decidedAhead = TurnDecider.RULE_PARSER)
            } else {
                routed
            }
        }
        relativeCommands?.let { leg -> relativeOutcomeFor(leg, normalized, written, language, turn.turnId, spoken, legAsked)?.let { return it } }
        // ADR-134: a question about a state, fully determined by closed words, needs no model, and light models miss
        // these most. A read holds no authority to act, and a decline runs the model exactly as before.
        stateQuestions?.let { rules ->
            val tool = rules.decide(normalized) ?: return@let
            val replyLanguage = language ?: rules.registerOf(written)
            val intent = rules.intentFor(tool, normalized, turn.turnId, replyLanguage)
            conversationManager.attachIntent(turn.turnId, intent.intentId)
            val routed = route(intent, replyLanguage, turn.turnId, normalized, spoken, legAsked)
            return if (routed.analytics == null && routed.knowledge == null) {
                routed.copy(decidedAhead = TurnDecider.RULE_PARSER)
            } else {
                routed
            }
        }
        // ADR-129: no tool is relevant, so the model is not asked to choose one (about 20 s a turn on the
        // committed set-5 report, where it named a tool on all 8 rows that should name none). The no-match still takes
        // the chain's route: the validator reads the words, and the read-only legs may still answer.
        val retrieval = toolRouter?.retrieve(normalized)
        if (toolRouter != null && retrieval != null && retrieval.noMatch) {
            val replyLanguage = language ?: (commandParser ?: CommandPatternParser()).registerOf(written)
            val intent = toolRouter.noMatchIntent(normalized, turn.turnId, replyLanguage)
            conversationManager.attachIntent(turn.turnId, intent.intentId)
            val routed = route(intent, replyLanguage, turn.turnId, normalized, spoken, legAsked, noToolMatched = true)
            return if (routed.analytics == null && routed.knowledge == null) {
                routed.copy(decidedAhead = TurnDecider.TOOL_RETRIEVAL)
            } else {
                routed
            }
        }
        return try {
            // ACR-N1 migration: the analytics leg NO LONGER preempts the model. It used to
            // answer before context assembly — but that ordering (a) kept a parallel
            // success-wording authority authoritative while the frozen chain also existed, and
            // (b) made the ninth tool's selection permanently unscoreable, because a turn the
            // leg owns never reaches the model. Now the tool path gets the turn first: analytics
            // questions can be SELECTED by the model through the closed ninth tool, and the
            // deterministic matcher answers only at the two exits where the chain produced no
            // command (a validator rejection / a model failure) — the same exits the knowledge
            // leg uses, and analytics takes them first.
            val assembled = assembler.assemble(sessionId, turn.turnId, normalized)
            // ADR-129: only the decode shape narrows. The prompt text stays as measured (ADR-034 D6).
            val pack = if (retrieval != null && toolRouter?.narrowGrammar == true) {
                assembled.copy(candidateTools = retrieval.toolNames)
            } else {
                assembled
            }
            val intent = if (decodeProgress != null) {
                // Streaming leg (rung 26, ADR-042 D4): block on the streamed turn, mirror
                // every partial to the L1 surface, and take the envelope from the FINAL
                // token. runBlocking is honest here — runTurn is already a blocking JVM
                // function (this is a text-turn spine, not a coroutine pipeline), and the
                // alternative would be an async rework of a frozen call chain for zero
                // behavioural gain.
                //
                // Cancellation bridge: runBlocking runs its event loop on THIS thread, so
                // a caller that interrupts the thread (barge-in's mechanic for a blocking
                // spine) does not reach the suspend points on its own — the flag is checked
                // per token instead, bounding the engine's wasted decode to one delta. The
                // thrown cancellation unwinds the collect (upstream emission stops, the
                // engine seam's disconnect runs), the turn lifecycle is closed below, and
                // the exception is RETHROWN: the interrupting caller owns the outcome, and
                // speaking a not-understood reply over a driver who just interrupted would
                // be the wrong behaviour.
                var decoded: Intent? = null
                try {
                    kotlinx.coroutines.runBlocking {
                        model.streamGenerate(pack).collect { partial ->
                            if (Thread.currentThread().isInterrupted) {
                                throw kotlinx.coroutines.CancellationException(
                                    "streaming leg interrupted mid-turn ${turn.turnId} (ADR-042 D4)"
                                )
                            }
                            decodeProgress.invoke(turn.turnId, partial)
                            if (partial.isFinal) decoded = partial.decoded
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    conversationManager.completeTurn(turn.turnId)
                    throw e
                }
                requireNotNull(decoded) {
                    "streamGenerate terminated without a final decoded envelope — the " +
                        "provider contract (ADR-042 D3) makes that a provider defect"
                }
            } else {
                model.generate(pack)
            }
            conversationManager.attachIntent(turn.turnId, intent.intentId)
            // Register resolution, second arm (ADR-020 D1; spec §10 `utteranceLanguage`):
            // the caller's register wins when it supplied one (voice LangID), and otherwise the
            // register the MODEL itself decoded rides the reply. The frozen text is explicit that
            // null is "never coerced to EN" — before this arm existed the shell's text path passed
            // no language at all, so `Intent.language` (already decoded and validated at
            // domain Intent.kt:141) was dropped on the floor and every typed turn was answered in
            // English however it was typed.
            //
            // Deliberately NOT read from a REJECTED/UNPARSED intent: see TurnResponder.registerOf
            // — a rejected intent's language is filler and stays untrusted. Only a VALIDATED
            // decode's register is adopted here, which is the distinction the responder's KDoc
            // names and this arm now actually enforces.
            val replyLanguage = language ?: intent.language.takeIf {
                intent.state != IntentState.REJECTED &&
                    intent.state != IntentState.INVALID &&
                    intent.state != IntentState.UNPARSED
            }
            route(
                intent,
                replyLanguage,
                turn.turnId,
                normalized,
                spoken,
                legAsked,
                gate = toolRouter?.let { router ->
                    { proposal: Intent, tool: Tool, bound: Map<String, Value> ->
                        router.verify(proposal, tool, bound, normalized, retrieval, modelDecided = true)
                    }
                },
            )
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
            // ACR-N1 migration: a model FAILURE is the other no-command exit the matcher covers
            // (it answered these turns before, when it ran pre-model) — an analytics question
            // must not lose its deterministic answer because the model could not be reached.
            // ADR-123: unless the pre-model route already asked the leg about this utterance.
            if (!legAsked) analyticsOutcomeFor(normalized, language, turn.turnId)?.let { return it }
            // Plan Phase 4: a question the model could not handle may still be answerable from
            // the local corpus; the audit event above is recorded either way.
            knowledgeOutcomeFor(normalized, language, turn.turnId, allowAbstain = true)
                ?: CommandTurnOutcome(turnId = turn.turnId, response = responder.notUnderstood(language), result = null)
        }
    }

    /**
     * The knowledge leg's answer as a turn outcome, or null when the leg is unbound, declines
     * (not a question), or faults — the caller then keeps the reply it already chose.
     *
     * [allowAbstain] says whether the leg's "I don't have local information" may replace the
     * caller's reply. Only where that reply is the GENERIC not-understood one: a specific refusal
     * ("That isn't something I can do yet") is more informative than an abstain and keeps its place
     * (guardian review P4-2). A GROUNDED answer may replace either.
     */
    private fun knowledgeOutcomeFor(
        normalized: String,
        language: Language?,
        turnId: UUID,
        allowAbstain: Boolean,
    ): CommandTurnOutcome? {
        val leg = knowledge ?: return null
        val answer = try {
            leg.answer(normalized, language)
        } catch (_: RuntimeException) {
            audit?.record(
                SecurityEvent.of(
                    type = SecurityEventType.UNEXPECTED_GRAPH_TERMINATION,
                    occurredAt = Instant.now(),
                    correlationId = turnId,
                    errorType = null,
                )
            )
            null
        } ?: return null
        if (!answer.grounded && !allowAbstain) return null
        return CommandTurnOutcome(
            turnId = turnId,
            response = TurnResponse(text = answer.text, language = answer.language, mode = ResponseMode.CONFIRM_RESULT),
            result = null,
            knowledge = answer,
        )
    }

    /** ADR-161: a GROUNDED answer to a reference question that would otherwise hear a clarification; else null. */
    private fun documentedAnswerFor(normalized: String, language: Language?, turnId: UUID): CommandTurnOutcome? =
        if (RagKnowledgeTurnLeg.isReferenceQuestion(normalized)) {
            knowledgeOutcomeFor(normalized, language, turnId, allowAbstain = false)
        } else {
            null
        }

    /**
     * Closed §13.2 answer classification (ADR-027): exact-match against a CLOSED set of
     * affirmations and negations in the three registers (EN / Roman Urdu / Urdu script).
     * Unknown text is NOT_A_CONFIRMATION — never coerced to an answer (spec §0: closed
     * sets reject, never default). Extending the set is a code change, not model behavior.
     *
     * Sentence punctuation is removed before the match, because recognizers write it: whisper
     * transcribed the owner's spoken "yes" as "Yes." (eval/audio-owner, 2026-11-17), which never
     * matched. Only the punctuation goes; the words must still be exactly a listed answer, so
     * "yes, no, wait" is still not an answer. '?' is kept: "haan?" can mean "what?", and a
     * question is not an answer.
     */
    private fun classifyConfirmation(text: String): ConfirmationVerdict =
        when (withoutAnswerPunctuation(text).lowercase()) {
            "yes", "yeah", "y", "confirm", "confirmed", "proceed", "do it",
            "haan", "ha", "ji", "ji haan", "theek hai", "thik hai", "karo", "kar do",
            "ہاں", "جی", "جی ہاں", "ٹھیک ہے", "کرو",
            -> ConfirmationVerdict.CONFIRM

            "no", "nope", "n", "cancel", "don't", "dont", "stop",
            "nahi", "nahin", "nhi", "ji nahi", "nahi karo", "mat karo", "cancel kar do",
            "نہیں", "جی نہیں", "مت کرو", "منسوخ",
            -> ConfirmationVerdict.DENY

            else -> ConfirmationVerdict.NOT_A_CONFIRMATION
        }

    /** The answer with its sentence punctuation replaced by spaces and the spaces collapsed. */
    private fun withoutAnswerPunctuation(text: String): String =
        text.map { if (it in ANSWER_PUNCTUATION) ' ' else it }.joinToString("")
            .trim().replace(WHITESPACE_RUN, " ")

    /** ADR-155: the answer is only "jee", in the spellings the confirm table accepts, after punctuation is removed. */
    private fun isBareJee(text: String): Boolean = withoutAnswerPunctuation(text).lowercase() in BARE_JEE

    private enum class ConfirmationVerdict { CONFIRM, DENY, NOT_A_CONFIRMATION, ASK_AGAIN }

    /**
     * ACR-R1: the relative leg's turn, or null when its parser declines (the turn goes on as before). A claim never
     * falls through to the model: it writes one step, states the limit, or asks for the number.
     */
    private fun relativeOutcomeFor(
        leg: RelativeCommandLeg,
        normalized: String,
        written: String,
        language: Language?,
        turnId: UUID,
        spoken: Boolean,
        legAsked: Boolean,
    ): CommandTurnOutcome? {
        val decision = leg.parser.decide(normalized)
        if (decision is RelativeCommandParser.Decision.Decline) return null
        val rules = commandParser ?: CommandPatternParser()
        val replyLanguage = language ?: rules.registerOf(written)
        fun asked(response: TurnResponse): CommandTurnOutcome {
            conversationManager.completeTurn(turnId)
            return CommandTurnOutcome(turnId = turnId, response = response, result = null, decidedAhead = TurnDecider.RULE_PARSER)
        }
        val claim = when (decision) {
            is RelativeCommandParser.Decision.AskForNumber -> return asked(responder.valueQuestion(decision.tool, replyLanguage))
            is RelativeCommandParser.Decision.Claim -> decision
            is RelativeCommandParser.Decision.Decline -> return null
        }
        return when (val plan = leg.plan(claim)) {
            is RelativeCommandLeg.Plan.NoReading -> asked(responder.valueQuestion(claim.tool, replyLanguage))
            is RelativeCommandLeg.Plan.AtLimit -> asked(
                responder.atLimit(claim.tool, claim.direction == RelativeCommandParser.Direction.UP, plan.current, replyLanguage),
            )
            is RelativeCommandLeg.Plan.Write -> {
                val absolute = CommandPatternParser.Decision.Claim(claim.tool, claim.argument, Value.NumberValue(plan.target))
                val intent = rules.intentFor(absolute, normalized, turnId, replyLanguage)
                conversationManager.attachIntent(turnId, intent.intentId)
                val routed = route(intent, replyLanguage, turnId, normalized, spoken, legAsked, steppedValue = plan.target)
                if (routed.analytics == null && routed.knowledge == null) routed.copy(decidedAhead = TurnDecider.RULE_PARSER) else routed
            }
        }
    }

    private fun route(
        intent: com.aurocopilot.domain.Intent,
        language: Language?,
        turnId: UUID,
        normalized: String,
        spoken: Boolean = false,
        /** ADR-123: the pre-model route already asked the analytics leg, and it declined or faulted. */
        legAsked: Boolean = false,
        /** ADR-129: runs after L5 accepts and before anything else; it can only stop the call. Null = none. */
        gate: ((Intent, Tool, Map<String, Value>) -> RoutingDecision)? = null,
        /** ADR-129: false when the caller asked for one named tool, so no other leg may answer instead. */
        readOnlyExits: Boolean = true,
        /** ADR-129: retrieval found no tool: a question may hear "no local information" rather than "can't do that". */
        noToolMatched: Boolean = false,
        /** ACR-R1: the relative leg's step from the vehicle's reading; null on every other route. */
        steppedValue: Double? = null,
    ): CommandTurnOutcome {
        val validation = parser.validate(intent, steppedValue)
        if (validation is IntentValidationResult.Rejected) {
            // The validator's state-advanced Intent is the terminal evidence; the reply
            // family follows the terminal state (see class KDoc) — no L5 execution.
            val response = when (validation.intent.state) {
                IntentState.REJECTED -> responder.unsupported(language)
                // ADR-126: the driver named the device without a usable number: ask for the number.
                IntentState.AMBIGUOUS -> when {
                    validation.missingValueOf != null -> responder.valueQuestion(validation.missingValueOf!!, language)
                    validation.noChangeAsked != null -> responder.nothingChanged(language)
                    else -> responder.clarification(language)
                }
                else -> responder.notUnderstood(language) // INVALID / UNPARSED, fail-closed
            }
            conversationManager.completeTurn(turnId)
            // Plan Phase 4: an ambiguous COMMAND keeps its clarification; an unsupported or
            // not-understood turn that is phrased as a question may be a knowledge question.
            // ADR-126 (guardian F4): a QUESTION the model decoded as a write is not an ambiguous command,
            // so it keeps its read-only exits, grounded answers only.
            val isQuestion = validation.noChangeAsked == com.aurocopilot.tooling.NoChangeForm.QUESTION
            if (readOnlyExits && (validation.intent.state != IntentState.AMBIGUOUS || isQuestion)) {
                // ACR-N1 migration: a decode the validator refused is exactly the REFUSAL-closed
                // exit the matcher became the fallback for — an analytics question the model
                // declined to route still gets its deterministic answer here. Analytics takes
                // the refusal exits before the knowledge leg, matching the leg's historical
                // precedence (it used to run before the model itself).
                if (!legAsked) analyticsOutcomeFor(normalized, language, turnId)?.let { return it }
                val allowAbstain = noToolMatched || (validation.intent.state != IntentState.REJECTED && !isQuestion)
                knowledgeOutcomeFor(normalized, language, turnId, allowAbstain)?.let { return it }
            } else if (readOnlyExits && validation.missingValueOf == null && validation.noChangeAsked == null) {
                // ADR-161: before asking for a clearer wording, a question the documents answer is answered.
                documentedAnswerFor(normalized, language, turnId)?.let { return it }
            }
            return CommandTurnOutcome(turnId = turnId, response = response, result = null)
        }

        val accepted = validation as IntentValidationResult.Accepted
        val tool = requireNotNull(toolRegistry.lookup(accepted.toolCall.toolName)) {
            "CommandTurnProcessor: validated ToolCall names a tool missing from the registry — structural defect"
        }
        // ADR-129: a valid call that does not fit what was said, or a model too unsure of it, stops here:
        // no tool ran, and no "EXECUTE" can loosen what follows. Spoken confirmation below ignores this.
        val routing = gate?.invoke(accepted.intent, tool, accepted.toolCall.boundArguments)
        if (routing != null && routing.verdict != RoutingVerdict.EXECUTE) {
            conversationManager.completeTurn(turnId)
            // A stopped READ keeps ADR-087 D3's answer: the closed matcher still owns "pichle safar ka score",
            // which the model measurably reads as a state read and the critic would otherwise turn into a question.
            val stoppedRead = tool.execution == ExecutionSemantics.GET_PROPERTY
            if (readOnlyExits && !legAsked && (stoppedRead || routing.verdict == RoutingVerdict.ABSTAIN)) {
                analyticsOutcomeFor(normalized, language, turnId)?.let { return it.copy(routing = routing) }
            }
            if (routing.verdict == RoutingVerdict.ABSTAIN && readOnlyExits) {
                knowledgeOutcomeFor(normalized, language, turnId, allowAbstain = true)?.let { return it.copy(routing = routing) }
            }
            if (routing.verdict == RoutingVerdict.CLARIFY && readOnlyExits) { // ADR-161
                documentedAnswerFor(normalized, language, turnId)?.let { return it.copy(routing = routing) }
            }
            val response = if (routing.verdict == RoutingVerdict.CLARIFY) {
                responder.clarification(language)
            } else {
                responder.notUnderstood(language)
            }
            return CommandTurnOutcome(turnId = turnId, response = response, result = null, routing = routing)
        }
        conversationManager.attachToolCall(turnId, accepted.toolCall.toolCallId)

        // Schema-driven action/target derivation (see class KDoc).
        val isRead = tool.schema.parameters.values.none { it.required } ||
            tool.execution == ExecutionSemantics.GET_PROPERTY
        if (isRead) {
            // ACR-N1: the ninth tool is a GET-property-class read WITH a required argument —
            // the read family with its `kind` bound. It needs the executor (its policy gate),
            // not a group-read binding, which is why the branch is keyed on the accepted entry
            // rather than folded into readRoute's group-read shape.
            if (accepted.toolCall.toolName == MvpToolCatalog.QUERY_VEHICLE_ANALYTICS.name) {
                return analyticsReadRoute(accepted.toolCall, language, turnId).copy(toolName = accepted.toolCall.toolName)
            }
            // ADR-087 D3 (a measured deviation from ACR-N1's migration text, recorded there): the
            // bound model routes analytics QUESTIONS to a group read — set 5 measured both
            // analytics rows decoding to get_vehicle_state — and a decode that succeeds never
            // reaches the refusal exits where the matcher answers. So a decoded group READ whose
            // utterance the closed matcher owns is answered by the matcher instead: a last-trip
            // average is not a current-state readout. Reads only — a decoded WRITE is never
            // redirected, and the matcher's own control guard declines control utterances.
            if (!legAsked) {
                analyticsAnswerFor(normalized, language, turnId)?.let { answer ->
                    conversationManager.completeTurn(turnId)
                    return analyticsOutcome(answer, turnId)
                }
            }
            return readRoute(accepted.toolCall, tool.capability, language, turnId).copy(toolName = accepted.toolCall.toolName)
        }
        val action = CommandAction.SET
        val requiredParameter = tool.schema.parameters.entries.firstOrNull { it.value.required }?.key
        val targetValue = requiredParameter?.let { accepted.toolCall.boundArguments[it] }

        val result = executor.execute(accepted.toolCall, action, targetValue, spoken = spoken)
        // ADR-112: a confirmation names what it will do and the value it heard, so a misheard
        // number is caught by the driver ("Set the temperature to 20? Say yes or no.").
        val response = if (result is CommandResult.ConfirmationRequired && targetValue != null) {
            responder.confirmationPrompt(accepted.toolCall.toolName, targetValue, language)
        } else {
            responder.respondToCommand(result, language, capability = tool.capability)
        }
        // Sprint 14 (ADR-027): a NEEDS_CONFIRMATION outcome is REGISTERED with the §13.2
        // registry (fail-closed without a binding — never an untracked pending state) and
        // its correlation rides the turn outcome so a later "yes"/"no" turn can re-drive
        // or deny it through the machine.
        val pending = (result as? CommandResult.ConfirmationRequired)?.let {
            // Fail closed: a NEEDS_CONFIRMATION outcome with no §13.2 binding is a structural
            // defect — the pending entry must ALWAYS be tracked, never silently untracked.
            val confirmationExecutor = requireNotNull(confirmations) {
                "CommandTurnProcessor: a confirmed-capable outcome with no confirmation " +
                    "binding — the pending entry would be untracked (fail closed)"
            }
            confirmationExecutor.registerPending(it.decision, accepted.toolCall)
            confirmationFor(accepted.toolCall, it, targetValue)
        }
        conversationManager.completeTurn(turnId)
        return CommandTurnOutcome(
            turnId = turnId,
            response = response,
            result = result,
            pendingConfirmation = pending,
            toolName = accepted.toolCall.toolName,
        )
    }

    /**
     * Sprint 14 (ADR-027): the turn-outcome form of a §13.2 pending confirmation, derived
     * from the executor's NEEDS_CONFIRMATION decision. Fail-closed: the pending registry
     * binding (and with it session scoping) is a constructor concern — [confirmations] is
     * the single §13.2 authority; when it is not bound, NO pending form exists and the
     * correlation id can never be consumed.
     */
    private fun confirmationFor(
        toolCall: com.aurocopilot.domain.ToolCall,
        required: CommandResult.ConfirmationRequired,
        targetValue: Value?,
    ): PendingConfirmation {
        val decision = required.decision
        return PendingConfirmation(
            correlationId = requireNotNull(decision.confirmationCorrelationId) {
                "CommandTurnProcessor: NEEDS_CONFIRMATION without a confirmationCorrelationId — " +
                    "structurally impossible (spec §7)"
            },
            toolName = toolCall.toolName,
            argumentsSummary = toolCall.boundArguments.entries.joinToString(", ") { (k, v) ->
                "$k=${displayValue(v)}"
            },
            // The re-drive's verification target: exactly the value the original request
            // carried (never a re-invented one). Not a cached ALLOW — policy re-derives.
            targetValue = requireNotNull(targetValue) {
                "CommandTurnProcessor: a pending confirmation without a verification target " +
                    "— structurally impossible (SET requires one, Phase 0.5 §4)"
            },
            boundArgumentNames = toolCall.boundArguments.keys.toSet(),
        )
    }

    /** Readable one-line form of a bound argument (same discipline as the responder's display). */
    private fun displayValue(value: Value): String = when (value) {
        is Value.StringValue -> value.v
        is Value.NumberValue -> value.v.toString()
        is Value.BooleanValue -> value.v.toString()
        is Value.NullValue -> "null"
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
                val units = read.associate { (id, _) -> id to groupRead.unitOf(id) }
                val response = responder.groupReadOut(read, language, units)
                conversationManager.completeTurn(turnId)
                CommandTurnOutcome(turnId = turnId, response = response, result = null, groupRead = entries)
            }
        }
    }

    companion object {
        /** Sentence punctuation a recognizer adds to a spoken yes/no; '?' is deliberately absent. */
        private val ANSWER_PUNCTUATION: Set<Char> = setOf('.', ',', '!', ';', ':', '…', '"', '۔', '،', '؛')
        private val WHITESPACE_RUN = Regex("\\s+")

        /** ADR-155: a spoken "jee" alone. Typed, it still confirms; spoken, it asks again (see processConfirmationInternal). */
        private val BARE_JEE: Set<String> = setOf("ji", "جی")   // the two spellings classifyConfirmation reads as yes

        /**
         * ADR-123: whether [normalized] may be offered to the analytics leg BEFORE the model — a
         * question shape, decided on closed lists. True only when the text carries POSITIVE question
         * evidence ([QUESTION_WORDS]: what / kya / کیا …) AND has no number (a command value or a
         * setpoint) AND names no controllable thing and holds no command verb ([COMMAND_MARKERS]).
         *
         * Why the positive arm (guardian re-audit of ADR-123): a list of command words can never be
         * complete — "hawa ki raftar halki rakhein", "فن کی رفتار ہلکی رکھیں", "gaari thandi rakho" each
         * avoided every list, and the matcher read them as speed or status questions. A command is an
         * imperative and carries no question word, so requiring one closes the class rather than the
         * instances; [COMMAND_MARKERS] stays as the second net for a command phrased as a question
         * ("kya fan tez kar sakte ho"). A false here is always safe — the turn runs the chain exactly
         * as before, and ADR-087 D3's redirect still answers a decoded read.
         */
        internal fun isAnalyticsQuestionShape(normalized: String): Boolean {
            val text = " " + normalized.lowercase().replace(NON_WORD, " ").replace(SPACES, " ").trim() + " "
            if (text.any { it.isDigit() }) return false
            if (QUESTION_WORDS.none { text.contains(" $it ") }) return false
            return COMMAND_MARKERS.none { text.contains(" $it ") }
        }

        /**
         * Closed question evidence, whole words. Interrogatives, the copulas an English question opens
         * with, and the "tell / show me" requests a driver uses for a figure. Not "do": in Roman Urdu it
         * is the verb in "kar do". Not "can"/"could": "can you set …" is a request to act.
         */
        internal val QUESTION_WORDS: List<String> = listOf(
            // English
            "what", "whats", "how", "hows", "why", "which", "when", "where", "who",
            "is", "are", "was", "were", "did", "does", "tell", "show",
            // Roman Urdu
            "kya", "kia", "kitna", "kitni", "kitne", "kaisa", "kaisi", "kaise", "kaisay", "kyun", "kyu", "kyon",
            "kab", "kahan", "kaun", "konsa", "konsi", "batao", "bataen", "bataiye", "dikhao",
            // Urdu script
            "کیا", "کتنا", "کتنی", "کتنے", "کیسا", "کیسی", "کیسے", "کیوں", "کب", "کہاں", "کون", "کونسا", "کونسی",
            "بتاؤ", "بتائیں", "بتایئے", "بتا", "دکھاؤ", "دکھائیں",
        )

        private val NON_WORD = Regex("[^\\p{L}\\p{N}\\s]+")
        private val SPACES = Regex("\\s+")

        /**
         * The second net, whole words or phrases: the CONTROLLABLE things (fan, volume, cabin
         * temperature, climate) and command verbs, in three registers. They close the gate even for a
         * question-shaped utterance, so a command phrased as a question ("kya fan tez kar sakte ho")
         * still reaches the model. No analytics question needs a control noun (the matcher's own guard
         * already refuses "fan", "volume", "temperature", "climate", "ac"). Never a word an analytics
         * question needs: no "speed"/"رفتار", no bare "on"/"off", no "lower", and — since the question
         * arm now carries the guarantee — no "kam"/"کم" ("score kam kyun hua" is the most important
         * analytics question). A marker that is also an everyday word ("فن", art) costs only latency.
         */
        internal val COMMAND_MARKERS: List<String> = listOf(
            // The controllable things (guardian B1). English first.
            "fan", "volume", "temperature", "climate", "ac", "heater", "hvac", "blower",
            // Roman Urdu
            "pankha", "pankhe", "pankhay", "awaz", "awaaz", "garmi", "thand", "thanda", "thandi", "hararat",
            "temprature", "hawa ki raftar",
            // Urdu script; "فین" / "فن" are the dictionary and the heard spelling of "fan".
            "پنکھا", "پنکھے", "فین", "فن", "آواز", "والیوم", "ٹمپریچر", "تمپریچر", "ٹیمپریٹر", "تمپریٹر", "حرارت",
            "اے سی", "اےسی", "ہیٹر", "کلائمیٹ", "ٹھنڈا", "ٹھنڈی", "گرم", "ہوا کی رفتار",
            // Keeping a setting: "rakho / رکھیں" (guardian re-audit).
            "rakho", "rakhein", "rakhna", "رکھو", "رکھیں",
            // Guardian third pass: the polite-request class. A modal or "please" marks a request to
            // act ("کیا آپ ہوا کی اسپیڈ کم کر سکتے ہیں"), whatever the target is called; no analytics
            // question needs one ("can you tell me my speed" just takes the model path).
            "can", "could", "would", "please", "sakte", "sakti", "sakta", "zara",
            "سکتے", "سکتی", "سکتا", "ذرا", "براہ کرم",
            // ...and the target words that pass found unlisted ("a.c." reaches here as "a c").
            "hava ki raftar", "hawa ki speed", "hava ki speed", "air conditioner", "a c",
            "ہوا کی اسپیڈ", "ہوا کی سپیڈ", "ایئر کنڈیشنر", "ائیر کنڈیشنر",
            // Guardian fourth pass (optional hardening): the rarer fan synonyms.
            "بلوئر", "بلوور", "ہوا کے بہاؤ",
            // A comfort complaint is not an analytics question ("it is too cold today").
            "cold", "hot", "sardi", "سردی", "گرمی",
            // English
            "set", "turn", "switch", "make", "change", "increase", "decrease", "raise", "put", "adjust",
            // No bare "on"/"off"/"up"/"down": "average speed ON the last trip" is a question.
            // "turn"/"switch" already cover "turn on", "switch off", "turn it up".
            "start", "stop", "open", "close", "enable", "disable",
            // Roman Urdu
            "kar do", "kardo", "karo", "kar dein", "karein", "kijiye", "kijie", "chala do", "chalao",
            "band", "laga do", "lagao", "barha do", "barhao", "ghata do", "ghatao", "tez", "ahista", "zyada",
            // Guardian B1: the polite and alternate-spelling forms of the same verbs.
            "barha dein", "barhaein", "barhayen", "badha do", "badhao", "badha dein", "badhaein",
            "ghata dein", "ghataein", "chala dein", "chalaein", "laga dein", "lagaein", "kijiyega",
            // Urdu script
            "کر دو", "کر دیں", "کر دے", "کردو", "کردیں", "کردے", "کرو", "کریں", "کیجیے", "کیجئے",
            "چلا دو", "چلاؤ", "بند", "لگا دو", "لگاؤ", "بڑھا دو", "بڑھاؤ", "گھٹا دو", "گھٹاؤ", "زیادہ",
            "آن", "آف",
            // Guardian B1: polite and singular forms, and the speed words a command uses as verbs.
            "بڑھا دیں", "بڑھا دے", "بڑھائیں", "گھٹا دیں", "گھٹا دے", "گھٹائیں", "چلا دیں", "چلائیں",
            "لگا دیں", "لگائیں", "تیز", "آہستہ",
        )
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
    /**
     * Sprint 14 (ADR-027): non-null when the turn ended in the §13.2
     * confirmation-pending state — the id a later "yes"/"no" turn must present, plus a
     * deterministic summary of what awaits confirmation. Null on every other arm.
     */
    val pendingConfirmation: PendingConfirmation? = null,
    /**
     * Non-null when the analytics leg answered this turn. Carries the STRUCTURED fact
     * ledger behind the reply, so a surface (dashboard, voice, a test, a guardian) can read
     * which figure was observed, which was calculated, and which was unavailable — not just
     * the prose. Null on every other arm.
     */
    val analytics: AnalyticsTurnAnswer? = null,
    /**
     * Plan Phase 4: non-null when the knowledge leg answered — the reply text plus the cited
     * sections ([KnowledgeTurnAnswer.sources]) a surface shows. Null on every other arm.
     */
    val knowledge: KnowledgeTurnAnswer? = null,
    /**
     * ADR-089: the catalog id of the tool the turn ran (or re-drove), when it ran one — a closed
     * id, for the activity log. Null when no tool ran.
     */
    val toolName: String? = null,
    /** ADR-127: set only by the exits that decide with no model: the nicety table, the parser, a yes or no. */
    val decidedAhead: TurnDecider? = null,
    /** ADR-129: set when the routing gate stopped this call: the verdict and the critic's finding. Null otherwise. */
    val routing: RoutingDecision? = null,
) {
    /** ADR-127: who decided this turn, for the eval reports. Derived from the outcome's own fields. */
    val decidedBy: TurnDecider
        get() = when {
            decidedAhead != null -> decidedAhead
            analytics != null -> TurnDecider.ANALYTICS
            knowledge != null -> TurnDecider.KNOWLEDGE
            else -> TurnDecider.MODEL
        }
}

/**
 * ADR-127: which part of the spine decided a turn. MODEL includes a turn the model failed. CONFIRMATION is
 * a yes or no answering a pending question, which ACR-F1's list omitted: no model ran, so MODEL would be false.
 * TOOL_RETRIEVAL (ADR-129) is a turn retrieval found no tool for, so no model ran. Closed.
 */
enum class TurnDecider { MODEL, RULE_PARSER, ANALYTICS, KNOWLEDGE, NICETY, CONFIRMATION, TOOL_RETRIEVAL }

/** ADR-089: how a turn reached the processor — closed. */
enum class TurnChannel { TEXT, VOICE }

/**
 * Sprint 14 (ADR-027): the turn-outcome form of a §13.2 pending confirmation. All fields
 * are in-process (no schemaVersion — same posture as [GroupReadOutcome]).
 */
data class PendingConfirmation(
    val correlationId: UUID,
    val toolName: String,
    val argumentsSummary: String,
    /** The verification target the re-drive replays (SET — Phase 0.5 §4). */
    val targetValue: Value,
    /**
     * ADR-143: the names of the bound arguments. A surface may word the prompt only when the write binds
     * exactly one value; a zone or any other extra argument keeps the full raw summary.
     */
    val boundArgumentNames: Set<String> = emptySet(),
)