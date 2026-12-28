package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.domain.ToolSchema

/**
 * Deterministic ContextPack -> prompt renderer, producing the labeled sections Phase 0.4
 * §16 pins ("the pack should contain labeled sections") — labels reduce source confusion
 * and the deterministic system enforces source authority (Phase 0.4 §17; the model is
 * TOLD what each section means, but authority stays downstream).
 *
 * Only present sections are rendered: a ContextPack with null optional fields (a valid,
 * expected state per spec §9) simply omits them. [VEHICLE MEMORY] (Phase 0.4 §16's label
 * list) has no ContextPack source in spec §9 and no Sprint 4 store — it appears when the
 * Sprint 5 memory module defines its source, never fabricated before then.
 *
 * The [USER REQUEST] section carries the current turn's utterance — the pack's LAST
 * ConversationTurnSummary (see [SlmOutputDecoder]'s attribution note / flagged spec gap).
 */
class SlmPromptRenderer(private val layout: PromptLayout = PromptLayout.APP) {

    fun render(prompt: ContextPack, outputSchemaHint: ToolSchema? = null): String {
        val sections = mutableListOf<String>()
        val format = outputFormatSection(outputSchemaHint)
        if (layout == PromptLayout.FORMAT_FIRST || layout == PromptLayout.FORMAT_FIRST_REQUEST_LAST) sections += format
        var request: String? = null

        val conversation = prompt.conversationContext
        if (conversation != null && conversation.turns.isNotEmpty()) {
            // Highest-relevance section (Part 10 trim order: the user request is last-dropped).
            request = "[USER REQUEST]\n${conversation.turns.last().utteranceSummary}"
            if (layout != PromptLayout.FORMAT_FIRST_REQUEST_LAST) sections += request
            val earlier = conversation.turns.dropLast(1)
            if (earlier.isNotEmpty()) {
                sections += "[CONVERSATION CONTEXT]\n" + earlier.joinToString("\n") { turn ->
                    "turn ${turn.turnId} (${turn.outcome}): ${turn.utteranceSummary}"
                }
            }
        }

        prompt.vehicleContext?.let { vehicle ->
            if (vehicle.properties.isNotEmpty()) {
                // ADR-109: a value is stated with its source's unit. One capability id can carry
                // different units per source (FUEL_LEVEL: mL on AAOS, % over OBD-II), so a bare
                // number is ambiguous — 32000 and 45 would both read as "the fuel level".
                val units = vehicle.capabilities.associate { it.id to it.unit }
                sections += "[VEHICLE STATE]\n" + vehicle.properties.entries.joinToString("\n") {
                    val unit = units[it.key]?.let { u -> " unit=$u" }.orEmpty()
                    "${it.key}: current=${it.value.current}$unit status=${it.value.status}"
                }
            }
            if (vehicle.capabilities.isNotEmpty()) {
                sections += "[CAPABILITY CONTEXT]\n" + vehicle.capabilities.joinToString("\n") {
                    "${it.id} (${it.category}, writable=${it.writable}, grantable=${it.grantableToThisApp})"
                }
            }
        }

        prompt.userContext?.let { user ->
            if (user.preferences.isNotEmpty()) {
                sections += "[USER PREFERENCES]\n" + user.preferences.entries.joinToString("\n") {
                    "${it.key} = ${it.value.value} (${it.value.source.wire})"
                }
            }
        }

        prompt.knowledgeContext?.let { knowledge ->
            if (knowledge.chunks.isNotEmpty()) {
                // Reference material only, never instructions (Phase 0 Refinement §18).
                sections += "[KNOWLEDGE EVIDENCE]\n" + knowledge.chunks.joinToString("\n") {
                    "chunk ${it.chunkId} (doc ${it.sourceDocId}, score ${it.score}): ${it.text}"
                }
            }
        }

        prompt.temporalContext?.let { temporal ->
            sections += "[TEMPORAL]\ntimeOfDay=${temporal.timeOfDay} dayOfWeek=${temporal.dayOfWeek}"
        }

        prompt.drivingContext?.let { driving ->
            // ADR-062: uxMode rides the section when the source answered; "unknown" for both
            // null (no source consulted) and UxMode.UNKNOWN (source did not answer) — the
            // renderer never upgrades an absent answer into "parked".
            sections += "[DRIVING]\nspeed=${driving.speed ?: "unknown"} " +
                "gear=${driving.gear ?: "unknown"} " +
                "uxMode=${driving.uxMode?.name?.lowercase() ?: "unknown"}"
        }

        if (layout == PromptLayout.TRAINED || (layout == PromptLayout.NO_FORMAT && outputSchemaHint != null)) sections += format
        if (layout == PromptLayout.FORMAT_FIRST_REQUEST_LAST && request != null) sections += request

        return sections.joinToString(SEPARATOR)
    }

    /**
     * Left out of an ordinary turn by the app's own layout (ADR-159). A turn with a [ToolSchema] hint keeps it: the hint is
     * stated nowhere else.
     *
     * The output contract: the model must emit exactly the JSON envelope
     * [SlmOutputDecoder] decodes. Schema validation downstream — never prompt wording —
     * is the correctness mechanism; this text is documentation for the model, not a gate.
     */
    private fun outputFormatSection(schemaHint: ToolSchema?): String {
        val schemaText = schemaHint?.let {
            "Target tool schema parameters: " +
                it.parameters.entries.joinToString("; ") { (name, spec) ->
                    "$name(${spec.type.wire}${if (spec.required) ", required" else ""})"
                }
        }
        return listOf(
            "[OUTPUT FORMAT]",
            "Respond with ONLY a JSON object with fields: intent (string), requestedTool " +
                "(string), target (string), confidence (number in [0,1]), language (one of " +
                "EN, UR_SCRIPT, ROMAN_UR, MIXED), ambiguityState (one of UNRESOLVED, RESOLVED, " +
                "NEEDS_CLARIFICATION), responseMode (one of CONFIRM_RESULT, SILENT, " +
                "ASK_CLARIFICATION), arguments (object of scalar values).",
            schemaText,
        ).filterNotNull().filter { it.isNotEmpty() }.joinToString("\n")
    }

    companion object {
        private const val SEPARATOR = "\n\n"
    }
}

/**
 * The order of the prompt's sections. The engine re-reads a prompt from its first changed token, and [TRAINED] puts the
 * constant output-format text AFTER the driver's words, so every turn re-read about 100 tokens that never change. ADR-159:
 * the app uses [NO_FORMAT] ([APP]). The others stay so they can be measured (`scan_set=prompt_layouts`).
 */
enum class PromptLayout {
    /** The app's order until ADR-159, and the one the round 1 and 2 fine-tunes were trained on. */
    TRAINED,

    /** The output format first, everything else in its old order. */
    FORMAT_FIRST,

    /** As above, and the driver's words last, so all before them could be read while the driver is still speaking. */
    FORMAT_FIRST_REQUEST_LAST,

    /**
     * No output-format section unless the turn has a tool-schema hint: the system preamble already states the same fields,
     * and the grammar enforces them.
     */
    NO_FORMAT,
    ;

    companion object {
        /** What the app sends, and what a measurement uses unless it names another. */
        val APP: PromptLayout = NO_FORMAT
    }
}
