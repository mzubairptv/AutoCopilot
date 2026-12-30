package com.aurocopilot.agent.slm

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.ResponseMode

/**
 * ADR-164: which answer a model was trained to write. The [com.aurocopilot.domain.Intent] both decode to is the same.
 *
 * A fine-tuned model writes the shape it was trained on, so the shape belongs to the model file and is never a free setting.
 */
enum class EnvelopeShape {
    /** Eight fields: every model until round 3, and any name that is not round 3 or 4. */
    FULL,

    /**
     * Five fields: `requestedTool`, `arguments`, `ambiguityState`, `confidence`, `language`, all required. What it leaves out
     * the app already knows: `intent` repeats the tool, `target` is read by no rule, `responseMode` follows from the state.
     */
    COMPACT,
    ;

    companion object {
        private val COMPACT_NAME = Regex("""(?i)-(?:round|r)[34](?![0-9])""")

        /** The shape [model] (a model id or file name) was trained on. A name that says nothing is [FULL]. */
        fun forModel(model: String?): EnvelopeShape =
            if (model != null && COMPACT_NAME.containsMatchIn(model)) COMPACT else FULL

        /** The `intent` a [COMPACT] answer stands for: the names the full envelope was trained with. */
        internal fun intentName(tool: String?, state: AmbiguityState): String =
            tool ?: if (state == AmbiguityState.NEEDS_CLARIFICATION) "ambiguous_request" else "unsupported_request"

        /** The `responseMode` a [COMPACT] answer stands for. */
        internal fun responseMode(tool: String?, state: AmbiguityState): ResponseMode = when {
            state == AmbiguityState.NEEDS_CLARIFICATION -> ResponseMode.ASK_CLARIFICATION
            tool == null -> ResponseMode.SILENT
            else -> ResponseMode.CONFIRM_RESULT
        }
    }
}
