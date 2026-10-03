package com.aurocopilot.agent.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.ParameterSpec
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToleranceClass
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.ToolSchema
import com.aurocopilot.domain.ToolVerificationStrategy
import com.aurocopilot.domain.VerificationSemantics

/**
 * The analytics tool surface the analytics rung prepares — DEFINITIONS ONLY, deliberately
 * NOT registered into any production [com.aurocopilot.tooling.ToolRegistry].
 *
 * Why this file exists and is not wired: the MVP Tool Catalog is FROZEN at eight entries
 * (spec §3.1; ADR-070 ACR-A restates the posture: "the tool catalog frozen at eight"), and
 * the model's decode grammar is built from that catalog, so adding callable tools is a
 * frozen-boundary change. The platform's own rule (AGENTS.md / freeze §15) is that such a
 * change lands through an accepted ACR — a human decision — never as a side effect of a
 * feature rung. The rung's report names the exact ACR this wiring needs; until then the
 * analytics numbers reach the agent through the query API ([AnalyticsQueries]) only.
 *
 * Every entry here is READ_ONLY (ADR-008's safety-critical exclusion is untouched) and
 * shaped field-for-field like the frozen catalog entries, so accepting the ACR is a wiring
 * change, not a redesign.
 */
object AnalyticsToolDefinitions {

    const val GET_VEHICLE_STATUS: String = "get_vehicle_status"
    const val GET_CURRENT_TRIP: String = "get_current_trip"
    const val GET_TRIP_HISTORY: String = "get_trip_history"
    const val GET_DRIVING_ANALYTICS: String = "get_driving_analytics"
    const val GET_DRIVING_SCORE: String = "get_driving_score"
    const val GET_EFFICIENCY: String = "get_efficiency"
    const val GET_VEHICLE_HEALTH: String = "get_vehicle_health"
    const val GET_METRIC_HISTORY: String = "get_metric_history"
    const val COMPARE_TRIPS: String = "compare_trips"

    /** All definitions, in the order the future catalog would list them. */
    val all: List<Tool> = listOf(
        readTool(GET_VEHICLE_STATUS),
        readTool(GET_CURRENT_TRIP),
        readTool(
            GET_TRIP_HISTORY,
            parameters = mapOf(
                "limit" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = false,
                    enumValues = null,
                    min = 1.0,
                    max = AnalyticsQueries.MAX_TRIP_LIST.toDouble(),
                ),
            ),
        ),
        readTool(GET_DRIVING_ANALYTICS),
        readTool(GET_DRIVING_SCORE),
        readTool(GET_EFFICIENCY),
        readTool(GET_VEHICLE_HEALTH),
        readTool(
            GET_METRIC_HISTORY,
            parameters = mapOf(
                "metric" to ParameterSpec(
                    type = ParameterType.STRING,
                    required = true,
                    enumValues = null,
                    min = null,
                    max = null,
                ),
            ),
        ),
        readTool(
            COMPARE_TRIPS,
            parameters = mapOf(
                "tripA" to ParameterSpec(
                    type = ParameterType.STRING,
                    required = true,
                    enumValues = null,
                    min = null,
                    max = null,
                ),
                "tripB" to ParameterSpec(
                    type = ParameterType.STRING,
                    required = true,
                    enumValues = null,
                    min = null,
                    max = null,
                ),
            ),
        ),
    )

    private fun readTool(
        name: String,
        parameters: Map<String, ParameterSpec> = emptyMap(),
    ): Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = name,
        schema = ToolSchema(parameters = parameters),
        capability = "ANALYTICS",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(
            strategy = ToolVerificationStrategy.NONE,
            // Read-only entries carry the semantically-unused tolerance class, exactly as
            // the frozen catalog's READ_ONLY entries do (spec §3 convention).
            toleranceClass = ToleranceClass.EXACT_MATCH,
        ),
    )
}
