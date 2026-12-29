package com.aurocopilot.tooling

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.ParameterSpec
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import java.time.Instant
import kotlin.math.abs
import java.util.UUID

/**
 * Outcome of [IntentValidator.validate]. Per spec §2 there is no such thing as an invalid
 * [ToolCall] — validation happens BEFORE the ToolCall exists, so the failure side carries
 * the (state-advanced) [Intent] plus a typed [ErrorType], never a ToolCall.
 */
sealed interface IntentValidationResult {

    /** Schema validation succeeded; [intent] was advanced to [IntentState.VALID]. */
    data class Accepted(val intent: Intent, val toolCall: ToolCall) : IntentValidationResult

    /**
     * Validation refused. [intent] is the state-advanced Intent (INVALID or REJECTED —
     * never silently dropped; the Response Generator terminates the turn, spec §1).
     * [internalDetail] is logged only, never shown to the user (Part 21).
     * [missingValueOf] (ADR-126) names the write tool whose device the driver named without a usable
     * number, so the reply can ask for the number instead of asking generally. [noChangeAsked] (ADR-126)
     * says the sentence asked for no change at all. Both null otherwise.
     */
    data class Rejected(
        val intent: Intent,
        val reason: ErrorType,
        val internalDetail: String,
        val missingValueOf: String? = null,
        val noChangeAsked: NoChangeForm? = null,
    ) : IntentValidationResult
}

/** ADR-126: why a sentence decoded as a write asked for no change. Closed. */
enum class NoChangeForm {
    /** A question: it may still have an answer, so the read-only exits are tried. */
    QUESTION,

    /** A negation, a condition, a delay or a count: nothing to answer. */
    NOT_NOW,
}

/**
 * L5 Intent Validator (Phase 0.2 Part 8, roadmap §20): the deterministic schema-validation
 * gate between the SLM's [Intent] and a [ToolCall].
 *
 * Ownership (Part 8's failure ownership): "schema validation | bad type | reject" happens
 * HERE, before a ToolCall exists. A ToolCall is produced only when every check below
 * passes; otherwise the Intent is advanced to INVALID / REJECTED and the reason returned.
 *
 * Check order (fail-closed):
 *  1. Intent state must be a validation entry state (PARSED or RESOLVED) — an
 *     UNPARSED/AMBIGUOUS/terminal Intent is refused untouched.
 *  2. ambiguityState == NEEDS_CLARIFICATION -> rejected (an Intent that still needs
 *     clarification may not reach L5; spec §1 boundary rule).
 *  3. Tool resolution: `requestedTool ?: intent` must exist in the registry — miss ->
 *     REJECTED (spec §1: "requestedTool: null if no tool matched — see state REJECTED").
 *  4. Argument-map validation against the tool's ToolSchema:
 *     unknown argument keys, missing required parameters, wrong types, out-of-range
 *     numbers, and values outside an enum's closed set are all INVALID.
 *  5. On success the Intent is advanced to VALID and the ToolCall constructed with the
 *     validated argument map.
 *
 * [Intent.confidence] is NEVER consulted (spec §1: advisory only, never a policy or
 * validation input — Phase 0.2 Part 9: model output is never trusted).
 *
 * @param toolRegistry the single source of truth for tool shapes
 * @param idGenerator injectable UUID source (deterministic tests)
 * @param clock injectable time source (deterministic tests)
 */
class IntentValidator(
    private val toolRegistry: ToolRegistry,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    /**
     * @param steppedValue ACR-R1: set only by the deterministic relative leg, which stepped this value from the vehicle's
     *   own fresh reading ("awaz thori kam kar do" at 40 becomes 30). In-process, never on the wire: a model decode never
     *   carries it, so a direction word licenses a model-chosen value nowhere (ADR-125 rule 2, narrowed).
     */
    fun validate(intent: Intent, steppedValue: Double? = null): IntentValidationResult {
        // 1. Entry-state gate: refuse to touch anything not positioned for validation.
        if (intent.state != IntentState.PARSED && intent.state != IntentState.RESOLVED) {
            return IntentValidationResult.Rejected(
                intent = intent,
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = "Intent ${intent.intentId} in state ${intent.state} is not a " +
                    "validation entry state (expected PARSED or RESOLVED)",
            )
        }

        // 2. Ambiguity gate: NEEDS_CLARIFICATION must loop back through the conversation
        //    manager, never reach L5 (spec §1 boundary rule).
        if (intent.ambiguityState == AmbiguityState.NEEDS_CLARIFICATION) {
            val ambiguous = if (intent.state == IntentState.PARSED) {
                intent.transitionTo(IntentState.AMBIGUOUS)
            } else {
                intent
            }
            return IntentValidationResult.Rejected(
                intent = ambiguous,
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = "Intent ${intent.intentId} needs clarification and may not " +
                    "be handed to L5 (spec §1 boundary rule)",
            )
        }

        // 3. Tool resolution — exact name match against the registry, fail-closed.
        semanticRisk(intent, steppedValue)?.let { risk ->
            return when (risk) {
                SemanticRisk.UNSUPPORTED_DOMAIN -> IntentValidationResult.Rejected(
                    intent = intent.transitionTo(IntentState.REJECTED),
                    reason = ErrorType.VALIDATION_ERROR,
                    internalDetail = "Intent ${intent.intentId}: raw request matched a " +
                        "known unsupported vehicle domain; refusing model-substituted tool " +
                        "before L5 execution",
                )

                SemanticRisk.AMBIGUOUS_REQUEST -> IntentValidationResult.Rejected(
                    intent = if (intent.state == IntentState.PARSED) {
                        intent.transitionTo(IntentState.AMBIGUOUS)
                    } else {
                        intent
                    },
                    reason = ErrorType.VALIDATION_ERROR,
                    internalDetail = "Intent ${intent.intentId}: raw request is " +
                        "underspecified; requiring clarification before any tool execution",
                )

                SemanticRisk.QUESTION_FORM -> noChangeRefusal(intent, NoChangeForm.QUESTION)

                SemanticRisk.NOT_NOW -> noChangeRefusal(intent, NoChangeForm.NOT_NOW)

                // ADR-126: same refusal, same route; only the question it asks differs.
                SemanticRisk.MISSING_VALUE -> IntentValidationResult.Rejected(
                    intent = if (intent.state == IntentState.PARSED) {
                        intent.transitionTo(IntentState.AMBIGUOUS)
                    } else {
                        intent
                    },
                    reason = ErrorType.VALIDATION_ERROR,
                    internalDetail = "Intent ${intent.intentId}: the request names the device but " +
                        "gives no value that grounds the decoded one; asking for the number",
                    missingValueOf = intent.requestedTool ?: intent.intent,
                )
            }
        }

        val requestedName = intent.requestedTool ?: intent.intent
        val tool = toolRegistry.lookup(requestedName)
        if (tool == null) {
            return IntentValidationResult.Rejected(
                intent = intent.transitionTo(IntentState.REJECTED),
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = "No tool matched '$requestedName' in the Tool Catalog " +
                    "(spec §1: requestedTool null / state REJECTED)",
            )
        }

        // 4. Argument-map validation against the tool's ToolSchema (Part 8).
        val invalidDetail = validateArguments(intent, tool)
        if (invalidDetail != null) {
            return IntentValidationResult.Rejected(
                intent = intent.transitionTo(IntentState.INVALID),
                reason = ErrorType.VALIDATION_ERROR,
                internalDetail = invalidDetail,
            )
        }

        // 5. Success: advance to VALID, then (only then) construct the ToolCall (spec §2).
        val validated = intent.transitionTo(IntentState.VALID)
        val boundArguments = intent.arguments.filterKeys { key -> key in tool.schema.parameters }
        val toolCall = ToolCall(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            toolCallId = idGenerator(),
            intentId = intent.intentId,
            toolName = tool.name,
            boundArguments = boundArguments,
            requiredCapability = tool.capability,
            safetyClassification = tool.safetyClassification,
            timestamp = clock(),
        )
        return IntentValidationResult.Accepted(validated, toolCall)
    }

    /** Returns `null` when every argument conforms to the tool's schema, else the reason. */
    private fun validateArguments(intent: Intent, tool: Tool): String? {
        val parameters = tool.schema.parameters

        val unknownKeys = intent.arguments.keys - parameters.keys
        if (unknownKeys.isNotEmpty()) {
            return "Intent ${intent.intentId}: unknown argument(s) $unknownKeys for tool " +
                "'${tool.name}' — not declared by its ToolSchema"
        }

        val missingRequired = parameters.filterValues { it.required }.keys - intent.arguments.keys
        if (missingRequired.isNotEmpty()) {
            return "Intent ${intent.intentId}: missing required argument(s) $missingRequired " +
                "for tool '${tool.name}'"
        }

        for ((name, spec) in parameters) {
            // Only validate arguments actually supplied; absence of optional ones is fine.
            val value = intent.arguments[name] ?: continue
            val problem = validateOne(intent, tool, name, spec, value)
            if (problem != null) return problem
        }
        return null
    }

    private fun validateOne(
        intent: Intent,
        tool: Tool,
        name: String,
        spec: ParameterSpec,
        value: Value,
    ): String? {
        val prefix = "Intent ${intent.intentId}: argument '$name' of tool '${tool.name}'"
        return when (spec.type) {
            ParameterType.NUMBER -> {
                val number = value as? Value.NumberValue
                    ?: return "$prefix must be a number, was $value"
                val lower = spec.min
                val upper = spec.max
                when {
                    // ADR-129 (guardian B1): NaN compares false with everything, so it would pass both bounds.
                    !number.v.isFinite() -> "$prefix must be a finite number, was ${number.v}"
                    lower != null && number.v < lower ->
                        "$prefix = ${number.v} is below the schema minimum $lower"
                    upper != null && number.v > upper ->
                        "$prefix = ${number.v} is above the schema maximum $upper"
                    else -> null
                }
            }

            ParameterType.BOOLEAN ->
                if (value is Value.BooleanValue) null else "$prefix must be a boolean, was $value"

            ParameterType.STRING ->
                if (value is Value.StringValue) null else "$prefix must be a string, was $value"

            ParameterType.ENUM -> {
                val string = value as? Value.StringValue
                    ?: return "$prefix must be an enum string, was $value"
                val allowed = spec.enumValues
                    ?: return "$prefix has no enumValues declared — malformed ToolSchema entry"
                if (string.v !in allowed) {
                    "$prefix = '${string.v}' is outside the enum's closed set $allowed"
                } else {
                    null
                }
            }
        }
    }

    private fun noChangeRefusal(intent: Intent, form: NoChangeForm) = IntentValidationResult.Rejected(
        intent = if (intent.state == IntentState.PARSED) intent.transitionTo(IntentState.AMBIGUOUS) else intent,
        reason = ErrorType.VALIDATION_ERROR,
        internalDetail = "Intent ${intent.intentId}: the sentence asks for no change ($form)",
        noChangeAsked = form,
    )

    private fun semanticRisk(intent: Intent, steppedValue: Double?): SemanticRisk? {
        val request = normalizeForGuard(intent.rawUtterance)
        // Guardian F1 (ADR-125): a sentence of only punctuation or symbols ("?", "...") reaches here as
        // blank. It grounds nothing, so a decoded WRITE asks; a read moves nothing and stays ungated.
        if (request.isBlank()) {
            val tool = toolRegistry.lookup(intent.requestedTool ?: intent.intent)
            return if (tool == null || tool.execution == ExecutionSemantics.GET_PROPERTY) null else SemanticRisk.AMBIGUOUS_REQUEST
        }

        if (UNSUPPORTED_DOMAIN_PATTERNS.any { it.containsMatchIn(request) }) {
            return SemanticRisk.UNSUPPORTED_DOMAIN
        }

        if (AMBIGUOUS_REQUEST_PATTERNS.any { it.containsMatchIn(request) }) {
            return SemanticRisk.AMBIGUOUS_REQUEST
        }

        // Urdu-script and Roman-Urdu wording (ADR-093). `\b` is ASCII-word based, so it never
        // matches around Urdu letters; these are matched as whole space-delimited phrases.
        val padded = " $request "
        if (UNSUPPORTED_DOMAIN_PHRASES.any { padded.contains(" $it ") }) {
            return SemanticRisk.UNSUPPORTED_DOMAIN
        }

        return writeGroundingRisk(intent, padded, steppedValue)
    }

    /**
     * ADR-093 — a WRITE must be grounded in what the driver said. Measured on eval set 5 with
     * gemma-2-2b-it and LFM2.5-1.2B alike: for a request that names no device and gives no value
     * ("کچھ ٹھنڈا کر دو"), the model invents both and the write is otherwise L5-valid, so the car
     * changes for a request nobody made. Model-independent, consults only the raw utterance:
     *  - a temperature write needs a temperature word, or a number with no other device named;
     *  - a power write needs the climate named AND an on/off word (power takes no number), and no fan/audio named.
     *    ADR-162: the on/off word alone let "turn off the brakes" switch the climate when the model chose this tool;
     *  - a fan or volume write needs its own device, or a number with no other device named.
     *  - ADR-163: that number alone does not count when the sentence names another part of the car ([OTHER_CAR_WORDS]).
     * So "speed up the fan" and "make it 24" pass, while "turn on the ac" cannot change the
     * temperature and "درجہ حرارت 22 ڈگری کر دو" cannot switch the climate off (both measured
     * with LFM2.5-1.2B under grammar iteration 4). A read is never gated: it moves nothing.
     */
    private fun writeGroundingRisk(intent: Intent, padded: String, steppedValue: Double?): SemanticRisk? {
        val tool = toolRegistry.lookup(intent.requestedTool ?: intent.intent) ?: return null
        if (tool.execution == ExecutionSemantics.GET_PROPERTY) return null
        noChangeRisk(intent.rawUtterance, padded)?.let { return it }
        val named = DEVICE_WORDS.filterValues { words -> words.any { padded.contains(" $it ") } }.keys
        val number = padded.any { it.isDigit() }
        // ADR-163: a number alone names no device, so it grounds nothing when the sentence names something else in the
        // car: "drive at speed 80" is not a volume. A setting that IS named is not affected ("fan speed 3").
        val elsewhere = OTHER_CAR_WORDS.any { padded.contains(" $it ") }
        fun valueOnly(vararg others: String) = number && !elsewhere && others.none { it in named }
        val grounded = when (tool.name) {
            // ACR-R1: "AC thoda thanda karo" names the climate; the relative leg read it as the temperature.
            MvpToolCatalog.SET_HVAC_TEMPERATURE.name -> TEMPERATURE in named || valueOnly(FAN, AUDIO) ||
                (steppedValue != null && CLIMATE in named)
            // A power write takes no number, so a number in the request is a setpoint the power
            // tool would silently drop ("AC 22 pe chala do" decoded as power): not grounded.
            MvpToolCatalog.SET_HVAC_POWER.name ->
                CLIMATE in named && POWER in named && FAN !in named && AUDIO !in named && !number
            MvpToolCatalog.SET_FAN_SPEED.name -> FAN in named || valueOnly(TEMPERATURE, AUDIO, CLIMATE)
            MvpToolCatalog.SET_AUDIO_VOLUME.name -> AUDIO in named || valueOnly(TEMPERATURE, FAN, CLIMATE)
            // A write tool this rule has no grounding for is refused, not waved through: a new
            // write joins the catalog AND this table, or it asks for clarification (fail-closed).
            else -> false
        }
        if (!grounded) return SemanticRisk.AMBIGUOUS_REQUEST
        if (valueGrounded(tool, intent, padded, steppedValue)) return null
        // "What number should the fan be?" only when the driver named it: "make it 5" decoded as the
        // fan is grounded by its number alone, and must not hear a device nobody said (guardian F11).
        val deviceNamed = when (tool.name) {
            MvpToolCatalog.SET_HVAC_TEMPERATURE.name -> TEMPERATURE in named || CLIMATE in named
            MvpToolCatalog.SET_FAN_SPEED.name -> FAN in named
            MvpToolCatalog.SET_AUDIO_VOLUME.name -> AUDIO in named
            else -> false
        }
        return if (deviceNamed) SemanticRisk.MISSING_VALUE else SemanticRisk.AMBIGUOUS_REQUEST
    }

    /**
     * ADR-126 (the owner's decision, 2026-11-01): a sentence that does not ask for a change now moves
     * nothing, on any write tool, whatever the model decoded. "fan band mat karo" is a negation, "agar
     * garmi ho to AC 22" a condition, "fan 5 minute baad" a delay, "volume 2 baar" a count and "is the fan
     * off?" a question. An off word or a digit in such a sentence does not state a value. Reads are never
     * gated. These are closed lists, so a form they miss behaves as it did before.
     *
     * Everyday Urdu makes the same words do other jobs, so position decides (guardian F2, F8):
     *  - "na" / "نہ" negate before a verb ("band na karo") and are a tag at the end ("kar do na");
     *  - "nahi" / "نہیں" opening a sentence answers the last question ("nahi, fan 3 kar do");
     *  - a time or count unit needs its number ("5 minute", "2 baar"): "ek minute", "ek baar" are softeners;
     *  - "is" and "are" open a question only with no command verb: Roman "is fan ko 3 kar do" is "this fan".
     * A modal or "please" marks a request to act, so it excuses a yes/no question ("kya aap fan 3 kar sakte
     * hain", "can you set the fan to 3?") but never a what, how or why (guardian F1).
     */
    private fun noChangeRisk(raw: String, padded: String): SemanticRisk? {
        fun holds(words: Collection<String>) = words.any { padded.contains(" $it ") }
        val words = padded.trim().split(' ')
        val negated = words.withIndex().any { (i, word) ->
            word in NEGATION_WORDS ||
                (word in TAG_OR_NEGATION_WORDS && i < words.lastIndex) ||
                (word in ANSWER_OR_NEGATION_WORDS && i > 0)
        }
        val timedOrCounted = words.withIndex().any { (i, word) ->
            word in TIME_OR_COUNT_UNITS && words.getOrNull(i - 1)?.all { it.isDigit() } == true
        }
        if (negated || timedOrCounted || holds(CONDITION_WORDS) || holds(DELAY_WORDS)) return SemanticRisk.NOT_NOW
        if (holds(OPEN_QUESTION_WORDS)) return SemanticRisk.QUESTION_FORM
        if (holds(REQUEST_WORDS)) return null
        val opener = words.first() in QUESTION_OPENERS && !holds(COMMAND_VERBS)
        return if (raw.any { it in QUESTION_MARKS } || holds(YES_NO_QUESTION_WORDS) || opener) SemanticRisk.QUESTION_FORM else null
    }

    /**
     * ADR-125 (the owner's decision, 2026-11-01): a numeric write's VALUE must be grounded too, not
     * only its device. CI run 41288205277, clip mix-cmd-fan at 15 dB: for "fan speed ٹین کر دو" the
     * model invented speed 0, the device rule passed it because the fan is named, and only the spoken
     * confirmation stood in the way. A typed command has no confirmation. Grounded means the driver
     * gave one of:
     *  - a level word that names a point of the range ("full", "max", "half", "low"), where choosing the value is the
     *    model's job, under the turn's context. ACR-R1 (accepted 2026-12-21) narrowed this rule: a DIRECTION word
     *    ("speed up", "tez", "کم", "louder") no longer licenses a model value, with or without a number, because the
     *    model cannot see where the setting is now (CI run 50830966815). Only the relative leg's [steppedValue], one
     *    step from the vehicle's own reading, is grounded by a direction word;
     *  - a number (the normalizer has already folded the words it can fold safely), and then, by
     *    ADR-126, the decoded value must BE that number: "fan 3" decoded as 5 is refused;
     *  - a number word the normalizer deliberately leaves unfolded because it is also an everyday word
     *    ("بیس", "دو", "ایک"), but only for ITS OWN value: the word never licenses another number;
     *  - an off word ("off", "بند", "mute"), but only for exactly 0.
     * Anything else asks for clarification. Missing a value is safe; inventing one is not. Only a
     * required NUMBER parameter is gated, read from the tool's schema, so a new numeric write joins
     * the rule by construction. The power tool (a boolean) is ADR-093's own case.
     */
    private fun valueGrounded(tool: Tool, intent: Intent, padded: String, steppedValue: Double?): Boolean {
        val parameter = tool.schema.parameters.entries
            .firstOrNull { it.value.required && it.value.type == ParameterType.NUMBER }
            ?: return true
        val value = (intent.arguments[parameter.key] as? Value.NumberValue)?.v
            // No numeric value at all: L5's own argument check gives the precise refusal.
            ?: return true
        // Read with invisible characters gone, as the guard reads it: "volume +<ZWSP>10" is "volume +10".
        val visible = intent.rawUtterance.replace(INVISIBLE_CHARACTERS, "")
        val words = padded.trim().split(' ')
        // ACR-R1: a direction word with no number grounds exactly one value, the relative leg's step. With a number it
        // grounds nothing unless that number is placed as the target ("it is hot, set the fan to 3", "volume 30 tak
        // barha do"), and then the rules below still require the value to BE it. "increase the volume by 5" and
        // "volume 5 kam karo" are refused whatever was decoded: 5 would read "by" as "to", any other value is a guess.
        val direction = DIRECTION_VALUE_WORDS.any { padded.contains(" $it ") }
        if (steppedValue != null) {
            return direction && numbersIn(visible).isEmpty() && abs(steppedValue - value) < VALUE_TOLERANCE
        }
        if (direction && !numberPlacedAsTarget(words)) return false
        if (!direction && LEVEL_VALUE_WORDS.any { padded.contains(" $it ") }) {
            // ADR-162: "maximum plus ten" is no point of the range, and reading only "maximum" is half the sentence.
            return ARITHMETIC_WORDS.none { padded.contains(" $it ") }
        }
        // A sign makes it relative ("volume +10"), and with several numbers ("fan 3 ya 5", "fan 3, no 4")
        // nothing says which one is meant: a match on any of them would license the model's pick.
        if (SIGNED_NUMBER.containsMatchIn(visible) || NUMBER_THEN_DO.containsMatchIn(visible)) return false
        if (numberWordBesideDigit(words) || doBeforeNumber(words) || alternativeNumbers(words)) return false
        val said = numbersIn(visible)
        if (said.isNotEmpty()) return said.size == 1 && abs(said.single() - value) < VALUE_TOLERANCE
        if (value == 0.0 && OFF_VALUE_WORDS.any { padded.contains(" $it ") }) return true
        // Two number words ("volume do sau", "volume che saat") say no one value, whichever the model took.
        val stated = words.withIndex().filter { (i, word) ->
            word in UNFOLDED_NUMBER_WORDS && !isOtherWord(words, i) && (word !in VERB_OR_ARTICLE_WORDS || placedAsValue(words, i))
        }
        return stated.size == 1 && UNFOLDED_NUMBER_WORDS[stated.single().value] == value
    }

    /**
     * ACR-R1: the sentence's one written number is the target, not an amount: "to" / "at" before it, or "pe" / "par" /
     * "tak" / "پر" / "تک" after it (a unit word may sit between). Anything else, "by 5" or a bare "5 kam", is not.
     */
    private fun numberPlacedAsTarget(words: List<String>): Boolean {
        val at = words.withIndex().filter { (_, word) -> word.any { it.isDigit() } }
        if (at.size != 1) return false
        val i = at.single().index
        if (words.getOrNull(i - 1) in TARGET_BEFORE) return true
        val after = words.getOrNull(i + 1).let { if (it in UNIT_WORDS) words.getOrNull(i + 2) else it }
        return after in TARGET_AFTER
    }

    /** ADR-127 (guardian): "volume nau 7", "fan ek 3": one digit, but not one number. */
    private fun numberWordBesideDigit(words: List<String>): Boolean = words.withIndex().any { (i, word) ->
        when {
            word !in UNFOLDED_NUMBER_WORDS || word in DO_WORDS || isOtherWord(words, i) -> false
            word in VERB_OR_ARTICLE_WORDS -> isDigits(words.getOrNull(i + 1))
            // "1 sau" is one number, which [numbersIn] reads as 100.
            word in HUNDRED_WORDS -> isDigits(words.getOrNull(i + 1))
            else -> isDigits(words.getOrNull(i - 1)) || isDigits(words.getOrNull(i + 1))
        }
    }

    /**
     * Where a table word is not a number of its own: "ek sau" is one hundred, and "ٹو" before a number is the
     * English "to" written in Urdu script ("فین سپیڈ ٹو 3"; the ADR-122 class).
     */
    private fun isOtherWord(words: List<String>, i: Int): Boolean {
        val next = words.getOrNull(i + 1)
        return when (words[i]) {
            "ek", "aik", "ایک" -> next in HUNDRED_WORDS
            "ٹو" -> isDigits(next) || next in UNFOLDED_NUMBER_WORDS
            else -> false
        }
    }

    /** "fan do ya teen", "volume ek ya 3": a choice between two numbers says no one value, however it is written. */
    private fun alternativeNumbers(words: List<String>): Boolean = words.withIndex().any { (i, word) ->
        fun isNumber(at: Int) = words.getOrNull(at).let { isDigits(it) || it in UNFOLDED_NUMBER_WORDS }
        word in OR_WORDS && isNumber(i - 1) && isNumber(i + 1)
    }

    private fun isDigits(word: String?): Boolean = !word.isNullOrEmpty() && word.all { it.isDigit() }

    /**
     * The numbers in the sentence, read BEFORE [normalizeForGuard] turns "22.5" into two tokens. A dot
     * counts only between digits, so "to 3." is 3, and non-ASCII digits read by their numeric value.
     * A spoken decimal ("22 point 5") and a spoken hundred ("1 hundred", the normalizer's form of "one
     * hundred") are one number (guardian F9).
     */
    private fun numbersIn(raw: String): List<Double> {
        val text = raw.lowercase()
            .replace(SPOKEN_DECIMAL, "$1.$2")
            .replace(SPOKEN_HUNDRED) { "${(asciiDigits(it.groupValues[1]).toLongOrNull() ?: 0L) * 100}" }
        return NUMBER_IN_TEXT.findAll(text).mapNotNull { asciiDigits(it.value).toDoubleOrNull() }.toList()
    }

    /**
     * ADR-127 (guardian B2): "fan do 3" is "two or three", though only one digit is written, and the
     * normalizer leaves "do" alone because it is also a verb. After an Urdu verb it is that verb ("kar do
     * 3", "de do 3"), and it is the English verb in "let's do 22" and "do 3 on the fan".
     */
    private fun doBeforeNumber(words: List<String>): Boolean = words.withIndex().any { (i, word) ->
        word in DO_WORDS && isDigits(words.getOrNull(i + 1)) && words.getOrNull(i - 1) !in WORDS_BEFORE_VERB_DO &&
            !(words.getOrNull(i + 2) == "on" && i + 3 <= words.lastIndex)
    }

    private fun asciiDigits(number: String): String =
        number.map { c -> if (c == '.') '.' else ('0' + Character.digit(c, 10)) }.joinToString("")

    /**
     * Guardian F3: "do" / "دو" is usually a verb ("kar do", "rakh do", "روک دو") and "ek" / "ایک" usually
     * an article ("ek baar", "ایک منٹ"). Both word classes are open, so these count as numbers only
     * when positively placed as a value: right after a device or speed word, or right before a
     * postposition ("پنکھا دو پر"). A list of exclusions would fail open on every word it missed.
     */
    private fun placedAsValue(words: List<String>, i: Int): Boolean =
        words.getOrNull(i - 1) in VALUE_HOLDER_WORDS || words.getOrNull(i + 1) in VALUE_POSTPOSITIONS

    private fun normalizeForGuard(text: String): String =
        text.lowercase()
            // Urdu diacritics (combining marks) and ZWNJ/format characters are DROPPED, not turned
            // into spaces: as spaces they split one Urdu word into two and nothing matched (ADR-093).
            .replace(Regex("""[\p{M}\p{Cf}]"""), "")
            .replace("ۂ", "ہ")
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private enum class SemanticRisk { UNSUPPORTED_DOMAIN, AMBIGUOUS_REQUEST, MISSING_VALUE, QUESTION_FORM, NOT_NOW }

    private companion object {
        val UNSUPPORTED_DOMAIN_PATTERNS: List<Regex> = listOf(
            Regex("""\b(interior\s+)?lights?\b"""),
            Regex("""\bwindows?\b"""),
            Regex("""\bseat\s+(heat|heating|heater|cooling|cooler)\b"""),
            Regex("""\bheated\s+seat\b"""),
            Regex("""\bsunroof\b"""),
            Regex("""\bdoors?\b"""),
            Regex("""\btrunk\b"""),
            Regex("""\bwipers?\b"""),
        )

        val AMBIGUOUS_REQUEST_PATTERNS: List<Regex> = listOf(
            Regex("""\bmake\s+it\s+comfortable\b"""),
            Regex("""\bset\s+it\s+to\s+the\s+usual\b"""),
            Regex("""\bturn\s+it\s+(up|down)\b"""),
            Regex("""\bkuch\s+thanda\s+kar\s+do\b"""),
        )

        /** ADR-093: the unsupported domains in Roman Urdu and Urdu script (whole phrases). */
        val UNSUPPORTED_DOMAIN_PHRASES: List<String> = listOf(
            "batti", "battian", "battiyan", "khirki", "khirkian", "khidki", "sheesha", "sheeshay", "sheeshe",
            "darwaza", "darwazay", "darwaze", "dikki", "wiper", "seat garam",
            "بتی", "بتیاں", "لائٹ", "لائٹس", "کھڑکی", "کھڑکیاں", "شیشہ", "شیشے", "دروازہ", "دروازے",
            // Not "سیٹ": in Urdu script it is also the loanword "set" ("22 پر سیٹ کر دو").
            "ڈگی", "وائپر", "سن روف",
        )

        val NUMBER_IN_TEXT = Regex("""\p{Nd}+(\.\p{Nd}+)?""")
        val SPOKEN_DECIMAL = Regex("""(\p{Nd}+)\s+(?:point|ashariya|پوائنٹ|اعشاریہ)\s+(\p{Nd}+)""")
        val SPOKEN_HUNDRED = Regex("""(\p{Nd}+)\s+(?:hundred|sau|سو)""")

        /**
         * A sign before a number or a "+" after one, and punctuation glued to the front of a number ("fan .5",
         * "fan -.5", "fan ,5"), which would otherwise read as 5. Straight after a word only a dot could be a
         * decimal: "fan:3" and "AC,22" are plain typing. A hyphen after a letter is spelling ("fan-3").
         */
        val SIGNED_NUMBER = Regex(
            """(?<![\p{L}\p{Nd}])[+\-−–—][\s\p{Z}]*\.?\p{Nd}|\p{Nd}[\s\p{Z}]*\+""" +
                """|(?<![\p{L}\p{Nd}])[,،؛:;!，]\p{Nd}|(?<!\p{Nd})[.۔٫．]\p{Nd}""",
        )

        val INVISIBLE_CHARACTERS = Regex("""[\p{M}\p{Cf}]""")

        /** A number, sentence punctuation, then "do" / "دو": "fan 3, do" may be a correction to two. */
        val NUMBER_THEN_DO = Regex("""\p{Nd}[\s.,،۔؛:;!]*[.,،۔؛:;!][\s.,،۔؛:;!]*(?:do|دو)(?![\p{L}\p{Nd}])""", RegexOption.IGNORE_CASE)

        val HUNDRED_WORDS: Set<String> = setOf("sau", "سو")
        val OR_WORDS: Set<String> = setOf("ya", "or", "یا")

        val DO_WORDS: Set<String> = setOf("do", "دو")
        val WORDS_BEFORE_VERB_DO: Set<String> = setOf(
            "kar", "کر", "rakh", "رکھ", "chala", "چلا", "laga", "لگا", "de", "دے", "bana", "بنا", "badal", "بدل",
            "kr", "you", "i", "we", "s", "let", "lets", "please", "just",
        )
        const val VALUE_TOLERANCE = 0.001

        /** ADR-126: negations wherever they stand. "t" is what a contraction reaches the guard as. */
        val NEGATION_WORDS: Set<String> = setOf("not", "don", "dont", "never", "t", "mat", "مت")

        /** ADR-126: a negation before a verb, only a tag at the end ("band na karo" / "kar do na"). */
        val TAG_OR_NEGATION_WORDS: Set<String> = setOf("na", "نہ")

        /** ADR-126: a negation inside a sentence; opening one, it answers the last question. */
        val ANSWER_OR_NEGATION_WORDS: Set<String> = setOf("nahi", "nahin", "nhi", "نہیں")

        /** ADR-126: a condition asks for nothing yet. */
        val CONDITION_WORDS: List<String> = listOf("if", "unless", "agar", "اگر")

        /** ADR-126: a later action, which no write can do now. */
        val DELAY_WORDS: List<String> = listOf("after", "later", "baad", "der", "بعد", "دیر")

        /** ADR-126: a time or a count, but only right after its number ("5 minute", "2 baar"). */
        val TIME_OR_COUNT_UNITS: Set<String> = setOf(
            "minute", "minutes", "min", "mins", "second", "seconds", "sec", "secs", "hour", "hours", "hr", "hrs", "times",
            "minat", "ghanta", "ghante", "baar", "bar", "dafa", "martaba",
            "منٹ", "سیکنڈ", "گھنٹہ", "گھنٹے", "بار", "دفعہ", "مرتبہ",
        )

        /** ADR-126: a modal, "please" or a polite future marks a request to act. */
        val REQUEST_WORDS: List<String> = listOf(
            "can", "could", "would", "please", "sakte", "sakti", "sakta", "denge", "karenge",
            "سکتے", "سکتی", "سکتا", "براہ", "گے",
        )

        /** ADR-126: question words that ask wherever they stand, whatever is polite around them. */
        val OPEN_QUESTION_WORDS: List<String> = listOf(
            "what", "whats", "how", "hows", "why", "which", "when", "where", "who",
            "kitna", "kitni", "kitne", "kaisa", "kaisi", "kaise", "kaisay", "kyun", "kyu", "kyon",
            "kab", "kahan", "kaun", "konsa", "konsi",
            "کتنا", "کتنی", "کتنے", "کیسا", "کیسی", "کیسے", "کیوں", "کب", "کہاں", "کون", "کونسا", "کونسی",
        )

        /** ADR-126: these ask too, but open the polite request as well ("kya aap … kar sakte hain"). */
        val YES_NO_QUESTION_WORDS: List<String> = listOf("kya", "kia", "کیا")

        /** ADR-126: these ask only when they open the sentence ("is the fan off", not "it is hot"). */
        val QUESTION_OPENERS: Set<String> = setOf("is", "are", "was", "were", "did", "does")

        /** ADR-126: a command verb makes an opener Roman Urdu ("is fan ko 3 kar do", "are yaar …"). */
        val COMMAND_VERBS: List<String> = listOf("kar", "karo", "kardo", "rakh", "rakho", "chala", "chalao", "laga", "lagao")

        val QUESTION_MARKS: Set<Char> = setOf('?', '؟', '？')

        /**
         * ACR-R1 (narrowing ADR-125 rule 2): words that say which WAY, not where: "up", "kam", "بڑھا", "louder",
         * "thanda". They license no model value; only the relative leg's step from the vehicle's reading. Closed: a
         * word missing here falls to [LEVEL_VALUE_WORDS] or to a clarifying question, never to a wrong action.
         */
        val DIRECTION_VALUE_WORDS: List<String> = listOf(
            // English
            "up", "down", "higher", "lower", "faster", "slower", "louder", "quieter", "softer", "warmer",
            "cooler", "hotter", "colder", "more", "less", "increase", "decrease", "raise", "reduce", "boost",
            "hot", "cold", "warm", "cool", "loud", "quiet",
            // Roman Urdu
            "tez", "tezz", "ahista", "aahista", "halka", "halki", "dheema", "dheemi", "kam", "zyada", "ziada",
            "barha", "barhao", "barhaein", "badha", "badhao", "badhaein", "ghata", "ghatao", "ghataein",
            "upar", "neeche", "garam", "thanda", "thandi",
            // Guardian F5 (ADR-125): other spellings of the same words.
            "ziyada", "neechay", "niche", "uper", "oopar", "dheere", "halke", "oonchi", "unchi",
            // Urdu script
            "تیز", "آہستہ", "ہلکا", "ہلکی", "دھیما", "دھیمی", "کم", "زیادہ", "بڑھا", "بڑھاؤ", "بڑھائیں",
            "گھٹا", "گھٹاؤ", "گھٹائیں", "اوپر", "نیچے", "گرم", "ٹھنڈا", "ٹھنڈی",
            // Other spellings, and the English words a recognizer writes in Urdu script (ADR-122).
            "ہلکے", "دھیرے", "بڑھادو", "اپ", "سلو", "فاسٹ", "اونچی",
        )

        /**
         * ADR-125 rule 2, as ACR-R1 leaves it: words that name a point of the range ("full", "max", "half", "low"), so
         * the model's chosen value is licensed. Closed: a word missing here costs a clarifying question, never a wrong
         * action.
         */
        val LEVEL_VALUE_WORDS: List<String> = listOf(
            "full", "max", "maximum", "min", "minimum", "low", "medium", "high",
            "half", "highest", "lowest", "fastest", "slowest", "loudest", "quietest",
            "poora", "poori", "pura", "puri",
            "پورا", "پوری", "آدھا", "آدھی", "درمیانی", "فل", "ہائی", "میڈیم",
        )

        /**
         * ADR-163: things in or about the car that no write tool sets. Closed, and open on a word it misses: such a word
         * leaves the old rule (a number alone is enough). "car" / "gaari" stay out, because "gaari 22 pe kar do" is the
         * cabin. Whole words only.
         */
        private val OTHER_CAR_WORDS: List<String> = listOf(
            // Driving
            "speed", "raftar", "raftaar", "drive", "driving", "accelerate", "accelerator", "cruise", "cruise control", "race",
            "km", "kmh", "kph", "mph", "kilometer", "kilometers", "kilometre", "kilometres", "rpm",
            "gear", "gears", "reverse", "neutral", "clutch", "brake", "brakes", "handbrake", "abs", "steering", "lane",
            "رفتار", "سپیڈ", "اسپیڈ", "سپیٹ", "گیئر", "گیر", "بریک", "بریکس", "کلچ", "سٹیئرنگ", "اسٹیئرنگ", "کلومیٹر", "ریس",
            // Parts
            "engine", "motor", "tyre", "tyres", "tire", "tires", "wheel", "wheels", "airbag", "airbags", "battery", "fuel", "petrol",
            "seat", "seats", "mirror", "mirrors", "horn", "sunroof", "bonnet", "roof",
            "انجن", "ٹائر", "پہیہ", "پہیے", "ایئر بیگ", "ایئربیگ", "بیٹری", "پیٹرول", "ہارن", "سن روف",
            // Other things a number is said about
            "radio", "station", "channel", "alarm", "timer", "phone", "call", "ریڈیو", "چینل", "الارم", "فون",
        )

        /** ADR-162: words that make a range word the start of a sum ("maximum plus ten", "full se 5 jama"). */
        private val ARITHMETIC_WORDS: List<String> =
            listOf("plus", "minus", "above", "beyond", "over", "extra", "jama", "پلس", "مائنس", "جمع")

        /** ACR-R1: what places a number as the target beside a direction word ("to 30", "30 tak", "22 پر"). */
        private val TARGET_BEFORE = setOf("to", "at")
        private val TARGET_AFTER = setOf("pe", "par", "tak", "پر", "پہ", "تک")
        private val UNIT_WORDS = setOf("degree", "degrees", "degri", "celsius", "ڈگری", "دگری")

        /** ADR-125: an off word states exactly one value, 0 ("fan off", "آواز بند", "mute"). */
        val OFF_VALUE_WORDS: List<String> = listOf(
            "off", "mute", "silent", "shut", "stop", "band", "bandh", "bund", "khamosh", "آف", "بند", "خاموش", "میوٹ", "روک",
        )

        /**
         * ADR-125: number words that reach this rule as words: those `TextNormalizer` deliberately does
         * not fold because each is also an everyday word (its KDoc, rule 7), and spellings its tables
         * do not hold (guardian F5). Each grounds ONLY its own value, so a spelling here can confirm a
         * number the model already chose and can never put one in the sentence, which is why these
         * need no recognizer attestation, unlike the normalizer's folding tables. Not native-reviewed.
         * :tooling cannot see :agent's normalizer.
         */
        val UNFOLDED_NUMBER_WORDS: Map<String, Double> = mapOf(
            "ek" to 1.0, "aik" to 1.0, "ایک" to 1.0,
            "do" to 2.0, "دو" to 2.0,
            "nau" to 9.0, "نو" to 9.0,
            "بیس" to 20.0,
            "اسی" to 80.0,
            "سو" to 100.0,
            // Guardian F5: Roman spellings the normalizer's table does not hold...
            "che" to 6.0, "cheh" to 6.0, "unnis" to 19.0, "ikkis" to 21.0, "chobis" to 24.0, "chaubis" to 24.0,
            "pachis" to 25.0, "untis" to 29.0, "tis" to 30.0, "saath" to 60.0, "assi" to 80.0, "sau" to 100.0,
            // ...Urdu-script ones...
            "اٹھارا" to 18.0, "بائس" to 22.0, "ستائس" to 27.0, "اٹھائس" to 28.0,
            // ...and English numbers a recognizer writes in Urdu script (ADR-122). Not "ٹین": it may be
            // "teen" (3) or "ten", and it is the clip this rule exists for.
            "ون" to 1.0, "ٹو" to 2.0, "تھری" to 3.0, "فور" to 4.0, "فائیو" to 5.0, "سکس" to 6.0, "سیون" to 7.0,
        )

        /** Numbers that are usually something else: the verb in "kar do", the article in "ek baar". */
        val VERB_OR_ARTICLE_WORDS = setOf("do", "دو", "ek", "aik", "ایک")

        /** Words a value directly follows: the devices and "speed" ("پنکھے کی رفتار دو", "fan do"). */
        val VALUE_HOLDER_WORDS = setOf(
            "fan", "speed", "level", "volume", "temperature", "temp", "pankha", "pankhay", "pankhe", "awaz", "awaaz",
            "raftar", "raftaar", "پنکھا", "پنکھے", "فین", "رفتار", "سپیڈ", "اسپیڈ", "آواز", "والیوم", "ٹمپریچر", "حرارت",
        )

        /** Words a value directly precedes ("پنکھا دو پر", "fan ek pe"). */
        val VALUE_POSTPOSITIONS = setOf("pe", "par", "پر")

        const val TEMPERATURE = "temperature"
        const val POWER = "power"
        const val CLIMATE = "climate"
        const val FAN = "fan"
        const val AUDIO = "audio"

        /**
         * ADR-093: words that NAME a device, in English, Roman Urdu and Urdu script. Quality words
         * ("cooler", "thanda", "گرم") are deliberately absent: they say how, not what, and a request
         * made only of them is exactly the underspecified case the eval set declares ambiguous.
         */
        val DEVICE_WORDS: Map<String, List<String>> = mapOf(
            TEMPERATURE to listOf(
                "temperature", "temp", "temprature", "temperture", "degree", "degrees",
                "darja hararat", "darjah hararat", "darja e hararat",
                "درجہ حرارت", "ڈگری", "ٹمپریچر",
            ),
            // The climate system itself: names the device but not what to do with it.
            CLIMATE to listOf(
                "ac", "a c", "climate", "hvac", "heater", "heating", "air conditioning", "air conditioner",
                "اے سی", "ہیٹر",
                // ADR-162: a power write now rests on these words, so the other everyday names are here too.
                "aircon", "air con", "cooling", "cooler", "cabin air", "اےسی", "کلائمیٹ", "ایئر کنڈیشنر", "ائیر کنڈیشنر",
            ),
            // Switching words: the only grounding a power write (a boolean, no number) can have.
            POWER to listOf(
                "on", "off", "power", "band", "bandh", "bund", "chalao", "chala", "chalu", "lagao", "laga",
                "kholo", "start", "stop", "switch", "enable", "disable", "shut",
                "آن", "آف", "پاور", "بند", "چلا", "چلاؤ", "چالو", "لگا", "لگاؤ",
            ),
            FAN to listOf("fan", "blower", "pankha", "pankhay", "pankhe", "پنکھا", "پنکھے", "فین"),
            AUDIO to listOf(
                "volume", "sound", "audio", "music", "awaaz", "awaz", "aawaz", "gaana", "gana",
                "آواز", "والیوم", "گانا", "موسیقی",
            ),
        )
    }
}
