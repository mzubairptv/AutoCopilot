package com.aurocopilot.agent.routing

import com.aurocopilot.domain.ParameterType
import com.aurocopilot.rag.TermVectorEmbeddingProvider
import com.aurocopilot.tooling.ToolRegistry

/** One retrieved tool. [score] is a cosine over [ToolDescriptors]' terms, or 0 for a bare-number candidate. */
data class ScoredTool(val tool: String, val score: Float)

/** The tools worth offering the model for one sentence, best first. Empty means no tool is relevant. */
data class ToolRetrieval(val candidates: List<ScoredTool>) {
    val noMatch: Boolean get() = candidates.isEmpty()
    val toolNames: List<String> get() = candidates.map { it.tool }
}

/**
 * ADR-129: local tool retrieval, run before the model selects a tool. It reuses `:rag`'s fitted
 * [TermVectorEmbeddingProvider] over [ToolDescriptors], so there is no model file, no new dependency and
 * no network. It matches words, not meanings: a paraphrase using no listed word is a no-match.
 *
 * A no-match loses no write the driver actually named. A sentence with a digit always keeps the numeric writes
 * as candidates ("make it 24"). "on" and "off" are not terms, because they also appear in "turn off the
 * lights", so "turn it off" is matched by its own closed form and reaches the question it deserves.
 * An on/off word beside some other noun is a no-match: "turn off the thing" names nothing the car has.
 *
 * Pure and deterministic. The result narrows the model's choice; it authorizes nothing.
 */
class ToolRetriever(
    registry: ToolRegistry,
    private val topK: Int = DEFAULT_TOP_K,
    private val minScore: Float = DEFAULT_MIN_SCORE,
) {

    init {
        require(topK > 0) { "ToolRetriever.topK must be > 0, was: $topK" }
    }

    private val tools: List<String> = registry.all.map { it.name }

    private val documents: List<String> = tools.map { tool ->
        // Fail at composition, not at a turn: a tool with no terms could never be retrieved.
        requireNotNull(ToolDescriptors.of(tool)) { "ToolDescriptors has no entry for catalog tool '$tool'" }
            .terms.joinToString(" ")
    }

    private val embedder = TermVectorEmbeddingProvider.fit(documents.map(::clean))

    private val vectors: List<FloatArray> = documents.map { embedder.embed(clean(it)) }

    private val valueTools: List<String> = registry.all
        .filter { tool -> tool.schema.parameters.values.any { it.required && it.type == ParameterType.NUMBER } }
        .map { it.name }

    /** [normalized] is the TextNormalizer output: the same text the model and the validator read. */
    fun retrieve(normalized: String): ToolRetrieval {
        // The normalizer folds "AC" and "a/c" but not "a.c.", which the tokenizer would split in two.
        val query = embedder.embed(clean(normalized).replace(SPELLED_AC, "ac"))
        val matched = tools.indices
            .map { i -> ScoredTool(tools[i], dot(query, vectors[i])) }
            .filter { it.score > 0f && it.score >= minScore }
            // Stable sort: equal scores keep catalog order, so the result is reproducible.
            .sortedByDescending { it.score }
            .take(topK)
        if (matched.isNotEmpty()) return ToolRetrieval(matched)
        if (normalized.any { it.isDigit() }) return ToolRetrieval(valueTools.map { ScoredTool(it, 0f) })
        // "turn it off", "on kar do": a switch with no target. The critic then asks what to switch.
        if (BARE_SWITCH.containsMatchIn(normalized)) return ToolRetrieval(listOf(ScoredTool(SWITCH_TOOL, 0f)))
        return ToolRetrieval(emptyList())
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    /** Urdu diacritics and format characters would split one word in two for the tokenizer. */
    private fun clean(text: String): String = text.replace(INVISIBLE, "")

    companion object {
        /** Four: a device's write, its read, and the two general reads that share "speed" or "state". */
        const val DEFAULT_TOP_K: Int = 4

        /** Only a floor against rounding: any listed word scores far above it on this small vocabulary. */
        const val DEFAULT_MIN_SCORE: Float = 0.01f

        private val INVISIBLE = Regex("""[\p{M}\p{Cf}]""")

        private val BARE_SWITCH = Regex(
            """\b(it|that|this|ise|isay|isko|use|usay|usko)\s+(on|off)\b|^\s*(on|off)\s+(kar|karo|kardo|karein|kijiye)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val SPELLED_AC = Regex("""\ba[.\s]\s*c\b\.?""", RegexOption.IGNORE_CASE)

        private const val SWITCH_TOOL = "set_hvac_power"
    }
}
