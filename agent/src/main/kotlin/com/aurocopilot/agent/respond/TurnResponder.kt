package com.aurocopilot.agent.respond

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PolicyDecision
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.tooling.CommandResult

/**
 * One reply produced by the L3 responder, before it becomes a §11 `SpeechOutput` at the L2
 * boundary (the spec §11 shape lives in `:voice` per ADR-020 D3; `:agent` never depends on
 * `:voice`, so the reply leaves L3 as plain text + register + mode and `:voice` maps it).
 */
data class TurnResponse(
    val text: String,
    val language: Language,
    val mode: ResponseMode,
)

/**
 * Deterministic, register-adaptive L3 responder (ADR-020 D2, Option A — project-owner
 * accepted). This is the Sprint 6 "reply leg" that lets the voice loop close
 * (voice → ASR → agent → TTS, roadmap §17 Milestone F) without an SLM natural-language
 * path: reply text is rendered from the VERIFIED turn state through localized per-register
 * template tables (Phase 0.2 Part 21's user-template pattern applied to replies), following
 * the §29 response-language priority (explicit/request register → conversation register →
 * EN) and §29.1's short, natural, code-switch-friendly style.
 *
 * What this responder may say (the closed set the ADR pins for Sprint 6):
 *  - repeat-request (low ASR confidence / inaudible), §30
 *  - clarification (ambiguous / needs-clarification intents), §30 + spec §1
 *  - not-understood (REJECTED / INVALID / UNPARSED model output), fail-closed
 *  - unsupported framing (nothing in the frozen catalog matches — §8.1)
 *  - request restatement ("understood: …") — bare understanding, never an outcome claim
 *  - executor-outcome routing ([respondToCommand], Sprint 11 / ADR-023 D4): every
 *    [CommandResult] maps onto a closed family — success ONLY via the licensed verified
 *    path, unverified / denied / confirmation-pending / refused / read-out families
 *    otherwise — so no executor outcome can invent success wording
 *  - command-outcome success — ONLY from a [CommandResult.Verified] whose verification
 *    record licenses the claim (Phase 0.5 §14 / ADR-022 D3; closes ADR-020 D2's OPEN note:
 *    the L5→L7 execution + verification path now exists as the `:tooling` CommandExecutor).
 *    No other result shape — not the ACK, not an intent state — can reach this family:
 *    [commandVerified] refuses any record that does not license the claim, and the typed
 *    [CommandResult] input makes the other outcomes structurally unmappable here.
 *
 * Roadmap §30.6 / the no-success-claim rule still holds for EVERYTHING else: denial,
 * confirmation-required, refusal, and unverified-outcome results map to the fallback
 * families above, never to invented success.
 *
 * Template content below is fixture-grade register content (English / Roman Urdu / Urdu
 * script) pending the Phase 0.6 evaluation track and human l10n review — it is deterministic
 * test surface, not model output and not a claim of linguistic quality.
 */
class TurnResponder(
    private val templates: Map<Language, RegisterTexts> = DEFAULT_REGISTER_TEXTS,
    /**
     * ADR-111: the car connection can read but never control (the head unit's OBD-II link). A
     * control the car does not offer is then refused in plain words — what this connection can
     * do, what it cannot, and that nothing was changed — instead of the generic "not yet".
     */
    private val readOnlyConnection: Boolean = false,
) {

    /** Repeat-request reply for low-confidence / inaudible audio (§30: "request repetition"). */
    fun repeatRequest(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.repeatRequest }, ResponseMode.ASK_CLARIFICATION)

    /** Clarification reply for ambiguous or needs-clarification turns (§30 / spec §1). */
    fun clarification(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.clarification }, ResponseMode.ASK_CLARIFICATION)

    /**
     * ADR-126: the driver named a device without a usable number. Asks for the number and shows the whole
     * sentence to say, because a bare "3" leaves the device to the model. A tool with no prompt falls back
     * to the generic clarification.
     */
    fun valueQuestion(toolName: String, language: Language? = null): TurnResponse {
        val register = registerOf(language)
        val text = VALUE_QUESTIONS[toolName]?.get(register) ?: return clarification(language)
        return TurnResponse(text = text, language = register, mode = ResponseMode.ASK_CLARIFICATION)
    }

    /**
     * ADR-126 (guardian F5): the sentence asked for no change (a negation, a condition, a delay, or a question
     * with no answer). True because nothing ran, and it shows the form that does make a change, so
     * repeating the same words is not the only way on.
     */
    fun nothingChanged(language: Language? = null): TurnResponse {
        val register = registerOf(language)
        val text = NOTHING_CHANGED[register] ?: return clarification(language)
        return TurnResponse(text = text, language = register, mode = ResponseMode.ASK_CLARIFICATION)
    }

    /** Fail-closed reply for REJECTED / INVALID / UNPARSED output (§30: deterministic fallback). */
    fun notUnderstood(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.notUnderstood }, ResponseMode.ASK_CLARIFICATION)

    /** Unsupported-capability framing (tool catalog miss — §8.1 exclusion discipline). */
    fun unsupported(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.unsupported }, ResponseMode.ASK_CLARIFICATION)

    /**
     * Routes an [Intent] to the appropriate reply family. Never invents outcomes:
     *  - REJECTED / INVALID / UNPARSED → not-understood (fail-closed; model language on a
     *    REJECTED intent is decoder filler and is NOT trusted — only [requestLanguage])
     *  - AMBIGUOUS / NEEDS_CLARIFICATION / null requestedTool → clarification
     *  - any state with a non-null requestedTool → bare restatement, no success claim
     */
    fun respondTo(intent: Intent, requestLanguage: Language? = null): TurnResponse {
        val register = registerOf(requestLanguage)
        return when {
            intent.state == IntentState.REJECTED || intent.state == IntentState.INVALID ||
                intent.state == IntentState.UNPARSED ->
                reply(register, { it.notUnderstood }, ResponseMode.ASK_CLARIFICATION)

            intent.ambiguityState == AmbiguityState.NEEDS_CLARIFICATION ||
                intent.state == IntentState.AMBIGUOUS ||
                intent.requestedTool == null ->
                reply(register, { it.clarification }, ResponseMode.ASK_CLARIFICATION)

            intent.requestedTool != null ->
                restate(intent, register)

            else ->
                reply(register, { it.clarification }, ResponseMode.ASK_CLARIFICATION)
        }
    }

    /**
     * Executor-outcome routing (Sprint 11, ADR-023 D4): the PRODUCTION mapping from a
     * [CommandResult] onto the closed reply families, so ADR-022 D3's "no invented success"
     * holds for EVERY executor outcome in production code — not only for the verified path.
     *
     * Mapping (deterministic, fail-closed):
     *  - [CommandResult.Verified]        -> success wording IFF the record licenses it
     *    (delegates to [commandVerified]; a non-licensing Verified is a structural defect
     *    and is answered by the unverified family, never by success — defense-in-depth)
     *  - [CommandResult.ExecutedUnverified] -> unverified family: executed, NOT confirmed,
     *    no success claim (Phase 0.5 §4/§14; §15.5 partial-success discipline)
     *  - [CommandResult.Denied]          -> by denyReason: VALIDATION_ERROR -> clarification;
     *    PERMISSION/CAPABILITY_ERROR -> unsupported; anything else -> not-understood
     *  - [CommandResult.ConfirmationRequired] -> confirmation-pending family (spec §13.2)
     *  - [CommandResult.Refused]         -> execution-refused family (honest "couldn't
     *    complete", no success claim — Phase 0.5 §26 rows)
     *  - [CommandResult.ReadResult]      -> per-register read-out of the observed value
     *    (a read reports what IS; it never claims an outcome)
     */
    fun respondToCommand(
        result: CommandResult,
        requestLanguage: Language? = null,
        capability: String? = null,
    ): TurnResponse {
        val register = registerOf(requestLanguage)
        return when (result) {
            is CommandResult.Verified ->
                if (licensesSuccessClaim(result.record)) {
                    commandVerified(result, requestLanguage)
                } else {
                    reply(register, { it.unverifiedOutcome }, ResponseMode.CONFIRM_RESULT)
                }

            is CommandResult.ExecutedUnverified ->
                reply(register, { it.unverifiedOutcome }, ResponseMode.CONFIRM_RESULT)

            is CommandResult.Denied -> denialReply(result.decision, register, capability)

            is CommandResult.ConfirmationRequired ->
                reply(register, { it.confirmationPending }, ResponseMode.ASK_CLARIFICATION)

            is CommandResult.Refused ->
                reply(register, { it.executionRefused }, ResponseMode.CONFIRM_RESULT)

            is CommandResult.ReadResult ->
                TurnResponse(
                    text = READ_PREFIXES.getValue(register) + display(result.observed),
                    language = register,
                    mode = ResponseMode.CONFIRM_RESULT,
                )
        }
    }

    /**
     * ACR-N1: the reply for a `query_vehicle_analytics` read. A successful read is already a
     * complete sentence rendered by the analytics narrator (the one wording authority for
     * analytics), so it is returned as written — WITHOUT the read family's "Currently —"
     * prefix, which would present a last-trip figure or a trend as a live value. Every other
     * outcome (denied, refused) takes the ordinary [respondToCommand] family.
     *
     * The language label is the NARRATOR's rule (the request's register, EN when none), not
     * [registerOf]'s MIXED → ROMAN_UR mapping: the narrator renders MIXED in its own register,
     * and the label must name what was actually rendered (guardian, ADR-087).
     */
    fun respondToAnalyticsRead(result: CommandResult, requestLanguage: Language? = null): TurnResponse =
        if (result is CommandResult.ReadResult) {
            TurnResponse(
                text = display(result.observed),
                language = requestLanguage ?: Language.EN,
                mode = ResponseMode.CONFIRM_RESULT,
            )
        } else {
            respondToCommand(result, requestLanguage)
        }

    /**
     * ADR-112: the confirmation prompt for a write that must be confirmed — it names the action and
     * the value heard. A tool without a prompt here keeps the generic confirmation-pending reply.
     */
    fun confirmationPrompt(toolName: String, target: Value, language: Language? = null): TurnResponse {
        val register = registerOf(language)
        val template = CONFIRMATION_PROMPTS[toolName]?.get(register)
            ?: return reply(register, { it.confirmationPending }, ResponseMode.ASK_CLARIFICATION)
        return TurnResponse(
            text = template.format(promptValue(target, register)),
            language = register,
            mode = ResponseMode.ASK_CLARIFICATION,
        )
    }

    /**
     * ADR-112: the spoken form of the value a confirmation names — whole numbers without ".0",
     * on/off as words, never a raw "true"/"false".
     */
    private fun promptValue(value: Value, register: Language): String = when (value) {
        is Value.NumberValue -> if (value.v % 1.0 == 0.0) value.v.toLong().toString() else value.v.toString()
        is Value.BooleanValue -> when (register) {
            Language.ROMAN_UR -> if (value.v) "on" else "band"
            Language.UR_SCRIPT -> if (value.v) "آن" else "بند"
            else -> if (value.v) "on" else "off"
        }
        is Value.StringValue -> value.v
        is Value.NullValue -> "—"
    }

    /**
     * Sprint 14 (ADR-027): the §13.2 explicit-denial acknowledgment — the user said no to a
     * pending confirmation; nothing executed and nothing will. No outcome claim: this is a
     * closed deterministic family, not model output.
     */
    fun confirmationDenied(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.confirmationDenied }, ResponseMode.ASK_CLARIFICATION)

    /**
     * Group read-out family (Sprint 12, ADR-025 D1): renders the members of a
     * group-label read (ADR-023 D1 binding) into the read register — reports what IS,
     * never an outcome claim (same discipline as the [ReadResult] family). Only members
     * that actually read are rendered; a denied/refused member is silently absent from
     * the text (its honesty lives in the structured [GroupReadOutcome] the L1 surface
     * maps), and an empty read list renders as the bare prefix — "no data", never a
     * fabricated value.
     */
    fun groupReadOut(
        entries: List<Pair<String, Value>>,
        requestLanguage: Language? = null,
        /** ADR-109/113: each capability's own unit (FUEL_LEVEL is mL on AAOS, % over OBD). */
        units: Map<String, String?> = emptyMap(),
    ): TurnResponse {
        val register = registerOf(requestLanguage)
        // ADR-113 (U1): names, units and on/off words from the closed table, in the register.
        val body = entries.joinToString(", ") { (id, value) ->
            CapabilityWording.readItem(id, value, register, units[id])
        }
        return TurnResponse(
            text = READ_PREFIXES.getValue(register) + body,
            language = register,
            mode = ResponseMode.CONFIRM_RESULT,
        )
    }

    /** Denial routing by the decision's denyReason (see [respondToCommand]). */
    private fun denialReply(decision: PolicyDecision, register: Language, capability: String?): TurnResponse {
        // ADR-111: a Denied result never executed, so "nothing was changed" is the truth.
        if (decision.denyReason == ErrorType.CAPABILITY_ERROR && readOnlyConnection && capability != null) {
            return TurnResponse(
                text = READ_ONLY_CONNECTION.getValue(register).format(controlledArea(capability, register)),
                language = register,
                mode = ResponseMode.ASK_CLARIFICATION,
            )
        }
        return when (decision.denyReason) {
            ErrorType.VALIDATION_ERROR ->
                reply(register, { it.clarification }, ResponseMode.ASK_CLARIFICATION)

            ErrorType.PERMISSION_ERROR,
            ErrorType.CAPABILITY_ERROR,
            ->
                reply(register, { it.unsupported }, ResponseMode.ASK_CLARIFICATION)

            else -> reply(register, { it.notUnderstood }, ResponseMode.ASK_CLARIFICATION)
        }
    }

    /**
     * Command-outcome success wording (ADR-022 D3 / Phase 0.5 §14): the FIRST success
     * wording possible in the system, structurally gated behind a verification record that
     * licenses the claim — never behind the execution ACK.
     *
     * [result] is typed [CommandResult.Verified] (the only executor result that carries a
     * licensing-capable record), and this method REFUSES to speak even then if the record's
     * state is not licensing (a defense-in-depth guard, since [CommandResult.Verified] is a
     * data class whose record state is not constrained by its type). CLOSE_MATCH is worded
     * as a caveat, never as unqualified success (Phase 0.3 §15.5's worked example).
     */
    fun commandVerified(result: CommandResult.Verified, requestLanguage: Language? = null): TurnResponse {
        val record = result.record
        require(licensesSuccessClaim(record)) {
            "TurnResponder.commandVerified requires a licensing verification record " +
                "(Phase 0.5 §14); state was ${record.state}"
        }
        val register = registerOf(requestLanguage)
        val prefix = VERIFIED_PREFIXES.getValue(register)
        // ADR-113 (U1): said with the capability's name, unit and on/off words in the register —
        // "Done — climate is on", never "hvac power control set to true".
        val capability = result.command.capability
        val observed = record.observedValue ?: record.targetValue
        val base = prefix + CapabilityWording.verifiedBody(capability, observed, register)
        val text = if (record.state == VerificationState.CLOSE_MATCH) {
            // §15.5: on but not exactly — the caveat is part of the wording, not an afterthought.
            base + CapabilityWording.closeCaveat(capability, record.targetValue, register)
        } else {
            base
        }
        return TurnResponse(text = text, language = register, mode = ResponseMode.CONFIRM_RESULT)
    }

    /** Bare understanding-restatement of the request — wording never claims execution/result. */
    private fun restate(intent: Intent, register: Language): TurnResponse {
        val summary = describeArguments(intent)
        val body = if (summary.isBlank()) intent.intent else "${intent.intent} $summary"
        val text = templates.getValue(register).requestReceived + body
        // ResponseMode is carried through from the Intent when the model declared one;
        // the TEXT above is what the no-success-claim rule constrains, not the mode enum.
        val mode = if (intent.responseMode == ResponseMode.SILENT) ResponseMode.SILENT
        else ResponseMode.CONFIRM_RESULT
        return TurnResponse(text = text, language = register, mode = mode)
    }

    private fun describeArguments(intent: Intent): String {
        if (intent.arguments.isEmpty()) return ""
        val joined = intent.arguments.entries.joinToString(", ") { (k, v) -> "$k=${display(v)}" }
        return "($joined)"
    }

    /** Renders a post-coercion [Value] readably (its data-class toString is not user text). */
    private fun display(value: Value): String = when (value) {
        is Value.StringValue -> value.v
        is Value.NumberValue -> value.v.toString()
        is Value.BooleanValue -> value.v.toString()
        is Value.NullValue -> "null"
    }

    private fun reply(register: Language, pick: (RegisterTexts) -> String, mode: ResponseMode): TurnResponse =
        TurnResponse(text = pick(templates.getValue(register)), language = register, mode = mode)

    /**
     * §29 register resolution, first arm of the priority chain: the request's own register wins;
     * `null` falls back to EN.
     *
     * WHAT THIS FALLBACK IS AND IS NOT. The frozen rule (ADR-020 D1 / spec §10) is that a
     * *detected* language is never coerced to EN — a `null` here is not a detected language, it is
     * the absence of one, so defaulting it is not a coercion of the kind the spec forbids. The
     * spec's own answer to that absence is the SECOND arm, and it lives one layer up:
     * `CommandTurnProcessor.runTurn` defaults the register from the decoded `Intent.language`
     * before calling any responder, so by the time a responder is reached a VALIDATED decode's
     * register is already in hand and `null` means only "nothing was inferable".
     *
     * This method stays a pure default and deliberately does NOT reach for an intent of its own:
     * a REJECTED/UNPARSED intent's language is filler, and trusting it here would be exactly the
     * coercion the spec forbids. That is why the second arm is applied at the call site, gated on
     * the intent's terminal state — not folded into this function.
     */
    private fun registerOf(requestLanguage: Language?): Language {
        if (requestLanguage != null) return requestedRegister(requestLanguage)
        return Language.EN
    }

    /** MIXED utterances are answered in the §29.1 code-switch register (Roman-Urdu style). */
    private fun requestedRegister(requestLanguage: Language): Language =
        if (requestLanguage == Language.MIXED) Language.ROMAN_UR else requestLanguage

    companion object {
        /**
         * Success-prefix register content for the ADR-022 D3 command-outcome family — kept
         * separate from [RegisterTexts] so the five fallback templates stay untouched.
         * Fixture-grade (same disclaimer as [DEFAULT_REGISTER_TEXTS]).
         */
        private val VERIFIED_PREFIXES: Map<Language, String> = mapOf(
            Language.EN to "Done — ",
            Language.ROMAN_UR to "Ho gaya — ",
            Language.UR_SCRIPT to "ہو گیا — ",
        )

        /**
         * Read-out prefix register content for the Sprint 11 read family (ADR-023 D4) —
         * reports the observed value; never an outcome claim. Fixture-grade.
         */
        private val READ_PREFIXES: Map<Language, String> = mapOf(
            Language.EN to "Currently — ",
            Language.ROMAN_UR to "Abhi — ",
            Language.UR_SCRIPT to "ابھی — ",
        )

        /**
         * Fixture-grade register content (ADR-020 D2): three registers ship deterministically
         * (EN / ROMAN_UR / UR_SCRIPT); MIXED resolves to ROMAN_UR via [requestedRegister].
         * Full translation quality is an evaluation-track concern (Phase 0.6), not a claim here.
         */
        /** ADR-111: the read-only connection's refusal; `%s` is [controlledArea]'s noun phrase. */
        private val READ_ONLY_CONNECTION: Map<Language, String> = mapOf(
            Language.EN to "This car connection can read the engine but can't control %s — nothing was changed.",
            Language.ROMAN_UR to "Ye car connection engine ki maloomat parh sakta hai, lekin %s control nahi kar sakta — kuch nahi badla.",
            Language.UR_SCRIPT to "یہ کار کنکشن انجن کی معلومات پڑھ سکتا ہے، لیکن %s کنٹرول نہیں کر سکتا — کچھ نہیں بدلا۔",
        )

        /** The closed area a control capability belongs to, as a driver names it; anything else is "that setting". */
        private fun controlledArea(capability: String, register: Language): String {
            val area = when {
                capability.startsWith("HVAC") -> 0
                capability.startsWith("AUDIO") -> 1
                else -> 2
            }
            return when (register) {
                Language.ROMAN_UR -> listOf("AC aur temperature", "audio", "ye setting")
                Language.UR_SCRIPT -> listOf("اے سی اور درجہ حرارت", "آڈیو", "یہ سیٹنگ")
                else -> listOf("climate", "the audio", "that setting")
            }[area]
        }

        /**
         * ADR-112: per-tool confirmation prompts that state the action and the heard value (`%s`)
         * and the two answers. A tool not listed keeps the register's generic confirmationPending.
         */
        private val CONFIRMATION_PROMPTS: Map<String, Map<Language, String>> = mapOf(
            "set_hvac_temperature" to mapOf(
                Language.EN to "Set the temperature to %s? Say yes or no.",
                Language.ROMAN_UR to "Temperature %s kar doon? Haan ya nahi kahiye.",
                Language.UR_SCRIPT to "درجہ حرارت %s کر دوں؟ ہاں یا نہیں کہیے۔",
            ),
            "set_fan_speed" to mapOf(
                Language.EN to "Set the fan speed to %s? Say yes or no.",
                Language.ROMAN_UR to "Fan speed %s kar doon? Haan ya nahi kahiye.",
                Language.UR_SCRIPT to "پنکھے کی رفتار %s کر دوں؟ ہاں یا نہیں کہیے۔",
            ),
            "set_hvac_power" to mapOf(
                Language.EN to "Turn the climate %s? Say yes or no.",
                Language.ROMAN_UR to "AC %s kar doon? Haan ya nahi kahiye.",
                Language.UR_SCRIPT to "اے سی %s کر دوں؟ ہاں یا نہیں کہیے۔",
            ),
            "set_audio_volume" to mapOf(
                Language.EN to "Set the volume to %s? Say yes or no.",
                Language.ROMAN_UR to "Volume %s kar doon? Haan ya nahi kahiye.",
                Language.UR_SCRIPT to "آواز %s کر دوں؟ ہاں یا نہیں کہیے۔",
            ),
        )

        /** ADR-126: one question per numeric write. Not native-reviewed. */
        val VALUE_QUESTIONS: Map<String, Map<Language, String>> = mapOf(
            "set_fan_speed" to mapOf(
                Language.EN to "What number should the fan be? Say it like \"fan speed 3\".",
                Language.ROMAN_UR to "Pankha kis number par karun? Aise kahiye: \"fan speed 3 kar do\".",
                // Not "پنکھے کی رفتار 3": that is the sentence the model is measured to misread (ur-cmd-fan).
                Language.UR_SCRIPT to "پنکھا کس نمبر پر کروں؟ ایسے کہیے: fan speed 3 کر دو۔",
            ),
            "set_hvac_temperature" to mapOf(
                Language.EN to "What number should the temperature be? Say it like \"temperature 22\".",
                Language.ROMAN_UR to "Temperature kis number par karun? Aise kahiye: \"temperature 22 kar do\".",
                Language.UR_SCRIPT to "درجہ حرارت کس نمبر پر کروں؟ ایسے کہیے: درجہ حرارت 22 کر دو۔",
            ),
            "set_audio_volume" to mapOf(
                Language.EN to "What number should the volume be? Say it like \"volume 30\".",
                Language.ROMAN_UR to "Volume kis number par karun? Aise kahiye: \"volume 30 kar do\".",
                Language.UR_SCRIPT to "آواز کس نمبر پر کروں؟ ایسے کہیے: آواز 30 کر دو۔",
            ),
        )

        /** ADR-126. Not native-reviewed. */
        val NOTHING_CHANGED: Map<Language, String> = mapOf(
            Language.EN to "I didn't change anything. To make a change, say it like \"fan speed 3\".",
            Language.ROMAN_UR to "Maine kuch nahi badla. Tabdeeli ke liye aise kahiye: \"fan speed 3 kar do\".",
            Language.UR_SCRIPT to "میں نے کچھ نہیں بدلا۔ تبدیلی کے لیے ایسے کہیے: fan speed 3 کر دو۔",
        )

        val DEFAULT_REGISTER_TEXTS: Map<Language, RegisterTexts> = mapOf(
            Language.EN to RegisterTexts(
                repeatRequest = "Sorry, I didn't catch that. Could you say it again?",
                clarification = "Could you please tell me more clearly what you'd like me to do?",
                notUnderstood = "Sorry, I didn't understand that. Could you rephrase it?",
                unsupported = "That isn't something I can do yet.",
                requestReceived = "Understood: ",
                confirmationPending = "Please confirm — say yes to proceed.",
                confirmationDenied = "Alright, I cancelled that — nothing was changed.",
                unverifiedOutcome = "I couldn't confirm that took effect — please double-check the setting.",
                executionRefused = "I couldn't complete that request.",
            ),
            Language.ROMAN_UR to RegisterTexts(
                repeatRequest = "Maaf kijiye, dobara kahiye.",
                clarification = "Kya aap thora wazeh taur par bata sakte hain?",
                notUnderstood = "Maaf kijiye, baat samajh nahi aayi. Thora mukhtalif andaaz mein kahiye.",
                unsupported = "Ye kaam abhi mumkin nahi.",
                requestReceived = "Samajh gaya: ",
                confirmationPending = "Tasdeeq karein — aage barhne ke liye haan kahiye.",
                confirmationDenied = "Theek hai, mansookh kar diya — kuch nahi badla.",
                unverifiedOutcome = "Tasdeeq nahi ho saki — meharbani kar ke check kar lein.",
                executionRefused = "Ye request poori nahi ho saki.",
            ),
            Language.UR_SCRIPT to RegisterTexts(
                repeatRequest = "معاف کیجیے، دوبارہ کہیے۔",
                clarification = "براہ کرم مزید واضح بتائیں کہ کیا کروں۔",
                notUnderstood = "معاف کیجیے، بات سمجھ نہیں آئی۔ کچھ دوسرے انداز میں کہیے۔",
                unsupported = "یہ کام ابھی ممکن نہیں۔",
                requestReceived = "سمجھ گیا: ",
                confirmationPending = "تصدیق کیجیے — آگے بڑھنے کے لیے ہاں کہیے۔",
                confirmationDenied = "ٹھیک ہے، منسوخ کر دیا — کچھ نہیں بدلا۔",
                unverifiedOutcome = "تصدیق نہیں ہو سکی — براہ کرم چیک کر لیں۔",
                executionRefused = "یہ درخواست مکمل نہیں ہو سکی۔",
            ),
        )
    }
}

/**
 * One register's reply templates. The first five are the ADR-020 D2 closed family set;
 * the last three are the Sprint 11 executor-outcome families (ADR-023 D4) — defaulted so
 * earlier construction sites keep compiling, with per-register fixture content supplied in
 * [TurnResponder.DEFAULT_REGISTER_TEXTS].
 */
data class RegisterTexts(
    val repeatRequest: String,
    val clarification: String,
    val notUnderstood: String,
    val unsupported: String,
    val requestReceived: String,
    val confirmationPending: String = "Please confirm — say yes to proceed.",
    /** Sprint 14 (ADR-027): §13.2 explicit-denial acknowledgment (defaulted — additive). */
    val confirmationDenied: String = "Alright, I cancelled that — nothing was changed.",
    val unverifiedOutcome: String = "I couldn't confirm that took effect — please double-check the setting.",
    val executionRefused: String = "I couldn't complete that request.",
)
