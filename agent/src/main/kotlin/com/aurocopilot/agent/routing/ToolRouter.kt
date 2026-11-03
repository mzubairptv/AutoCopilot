package com.aurocopilot.agent.routing

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.ToolRegistry
import java.time.Instant
import java.util.UUID

/**
 * What happens to a call L5 accepted. EXECUTE means "continue down the chain as if this gate were not
 * here": policy, spoken confirmation, execution and verification all still run. It never means "skip".
 */
enum class RoutingVerdict { EXECUTE, CLARIFY, ABSTAIN }

/** A verdict and why. [calibratedConfidence] is null when no calibration was consulted. */
data class RoutingDecision(
    val verdict: RoutingVerdict,
    val finding: CriticFinding? = null,
    val calibratedConfidence: Float? = null,
)

/** ADR-129: every routing knob, in one place. Null at the composition root means routing is off. */
data class ToolRoutingConfig(
    val topK: Int = ToolRetriever.DEFAULT_TOP_K,
    val minRetrievalScore: Float = ToolRetriever.DEFAULT_MIN_SCORE,
    /** Limit the model's `requestedTool` grammar to the retrieved tools. The prompt text stays unchanged. */
    val narrowGrammar: Boolean = true,
    val thresholds: RoutingThresholds = RoutingThresholds(),
    /** Null until an eval has measured the bound model: its reported confidence is then ignored. */
    val calibration: ConfidenceCalibration? = null,
)

/**
 * ADR-129: retrieval before the model, verification after it. Holds no vehicle access, no policy and no
 * confirmation authority. Its only output is whether a call may continue to the chain that decides.
 */
class ToolRouter(
    registry: ToolRegistry,
    private val config: ToolRoutingConfig = ToolRoutingConfig(),
    private val ids: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    private val retriever = ToolRetriever(registry, config.topK, config.minRetrievalScore)
    private val critic = ToolCritic(registry)

    val narrowGrammar: Boolean get() = config.narrowGrammar

    fun retrieve(normalized: String): ToolRetrieval = retriever.retrieve(normalized)

    /**
     * A no-match as a proposal the frozen chain takes: "no tool matched" (spec §1). The validator still
     * reads the words, so "turn it up" asks a question and "open the windows" is refused as unsupported,
     * exactly as they are when a model proposes something. Its confidence is 0: no model reported it.
     */
    fun noMatchIntent(normalized: String, turnId: UUID, language: Language): Intent = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = ids(),
        turnId = turnId,
        userRequestId = ids(),
        intent = NO_TOOL_MATCHED,
        target = "",
        entities = emptyMap(),
        arguments = emptyMap(),
        contextRequirements = emptyList(),
        requestedTool = null,
        confidence = 0f,
        ambiguityState = AmbiguityState.RESOLVED,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = normalized,
        language = language,
        state = IntentState.PARSED,
        timestamp = clock(),
    )

    /**
     * Verifies a call L5 accepted. The critic goes first, and a finding always asks: a contradiction is
     * not settled by a high score. Then, only for a [modelDecided] proposal with a bound calibration, the
     * measured probability picks the verdict. The result can never loosen anything downstream.
     */
    fun verify(
        intent: Intent,
        tool: Tool,
        arguments: Map<String, Value>,
        normalized: String,
        retrieval: ToolRetrieval?,
        modelDecided: Boolean,
    ): RoutingDecision {
        critic.firstFinding(intent, tool, arguments, normalized, retrieval?.toolNames)?.let { finding ->
            return RoutingDecision(RoutingVerdict.CLARIFY, finding = finding)
        }
        val calibration = config.calibration
        if (!modelDecided || calibration == null) return RoutingDecision(RoutingVerdict.EXECUTE)
        val probability = calibration.calibrated(intent.confidence)
        return RoutingDecision(config.thresholds.verdictFor(probability), calibratedConfidence = probability)
    }

    companion object {
        /** Deliberately not a catalog name: L5's lookup misses it, which is the point. */
        const val NO_TOOL_MATCHED: String = "no_tool_matched"
    }
}
