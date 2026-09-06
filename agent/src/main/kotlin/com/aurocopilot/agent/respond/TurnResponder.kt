package com.aurocopilot.agent.respond

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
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
) {

    /** Repeat-request reply for low-confidence / inaudible audio (§30: "request repetition"). */
    fun repeatRequest(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.repeatRequest }, ResponseMode.ASK_CLARIFICATION)

    /** Clarification reply for ambiguous or needs-clarification turns (§30 / spec §1). */
    fun clarification(language: Language? = null): TurnResponse =
        reply(registerOf(language), { it.clarification }, ResponseMode.ASK_CLARIFICATION)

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
        val property = result.command.capability.lowercase().replace('_', ' ')
        val observed = record.observedValue ?: record.targetValue
        val base = "$prefix$property set to ${display(observed)}"
        val text = if (record.state == VerificationState.CLOSE_MATCH) {
            // §15.5: on but not exactly — the caveat is part of the wording, not an afterthought.
            "$base — close to your requested ${display(record.targetValue)}"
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
     * §29 register resolution, first arm of the priority chain: the request's own detected
     * register wins; null (text input without voice metadata) resolves to EN — never coerced
     * from a REJECTED intent's filler language (see [respondTo]).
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
         * Fixture-grade register content (ADR-020 D2): three registers ship deterministically
         * (EN / ROMAN_UR / UR_SCRIPT); MIXED resolves to ROMAN_UR via [requestedRegister].
         * Full translation quality is an evaluation-track concern (Phase 0.6), not a claim here.
         */
        val DEFAULT_REGISTER_TEXTS: Map<Language, RegisterTexts> = mapOf(
            Language.EN to RegisterTexts(
                repeatRequest = "Sorry, I didn't catch that. Could you say it again?",
                clarification = "Could you please tell me more clearly what you'd like me to do?",
                notUnderstood = "Sorry, I didn't understand that. Could you rephrase it?",
                unsupported = "That isn't something I can do yet.",
                requestReceived = "Understood: ",
            ),
            Language.ROMAN_UR to RegisterTexts(
                repeatRequest = "Maaf kijiye, dobara kahiye?",
                clarification = "Kya aap thora saaf karke bata sakte hain?",
                notUnderstood = "Maaf kijiye, samajh nahi aaya. Dobara kuch aur andaz mein kahiye?",
                unsupported = "Ye kaam abhi main nahi kar sakta.",
                requestReceived = "Samajh gaya: ",
            ),
            Language.UR_SCRIPT to RegisterTexts(
                repeatRequest = "معاف کیجیے، دوبارہ کہیے؟",
                clarification = "کیا آپ مزید واضح کر کے بتا سکتے ہیں؟",
                notUnderstood = "معاف کیجیے، مجھے سمجھ نہیں آیا۔ براہ کرم دوبارہ کہیے۔",
                unsupported = "یہ کام ابھی میرے لیے ممکن نہیں۔",
                requestReceived = "سمجھ گیا: ",
            ),
        )
    }
}

/** One register's five reply templates (see [TurnResponder] KDoc for the closed family set). */
data class RegisterTexts(
    val repeatRequest: String,
    val clarification: String,
    val notUnderstood: String,
    val unsupported: String,
    val requestReceived: String,
)
