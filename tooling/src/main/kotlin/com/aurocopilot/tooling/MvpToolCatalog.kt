package com.aurocopilot.tooling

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
import com.aurocopilot.domain.VehicleZone

/**
 * The MVP Tool Catalog — the eight FROZEN tool instances of contract spec §3.1
 * (Phase 0.3 §8.1), transcribed field-for-field. This is a closed catalog:
 *
 *  - NO lighting entry (`get_lighting_state` / `set_interior_light`) — stays outside the
 *    smallest MVP and must not be added to the live catalog without an explicit scope
 *    decision (spec §3.1).
 *  - NO entry, and none may ever be added, for steering / braking / accelerator / ADAS /
 *    airbag / autonomous-driving / emergency-system / immobilizer control (§8.1 exclusion
 *    list, ADR-008). No tool in this catalog (or any catalog) may carry
 *    [SafetyClassification.SAFETY_CRITICAL].
 *
 * The `min`/`max` argument-range bounds (16–30, 0–7, 0–100) are the spec §3.1 placeholder
 * sanity bounds ("NEW — NAMED HERE", adjustable constants pre-benchmark) — they are NOT the
 * Phase 0.3 §15.3 physical tolerance values, which stay OPEN — EXPERIMENT REQUIRED.
 *
 * For the READ_ONLY entries the spec's `verify: NONE` carries no toleranceClass; the pinned
 * VerificationSemantics shape requires one, so the semantically-unused EXACT_MATCH is
 * carried (spec §3 convention; see [VerificationSemantics]).
 */
object MvpToolCatalog {

    private val ZONE_VALUES: List<String> = VehicleZone.entries.map { it.wire }

    val GET_VEHICLE_CAPABILITIES: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_vehicle_capabilities",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "*",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val GET_VEHICLE_STATE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_vehicle_state",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "*",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val GET_HVAC_STATE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_hvac_state",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "HVAC",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val GET_AUDIO_STATE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "get_audio_state",
        schema = ToolSchema(parameters = emptyMap()),
        capability = "AUDIO",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    val SET_HVAC_TEMPERATURE: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_hvac_temperature",
        schema = ToolSchema(
            parameters = mapOf(
                "temperature" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = true,
                    enumValues = null,
                    min = 16.0,
                    max = 30.0,
                ),
                "zone" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = false,
                    enumValues = ZONE_VALUES,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "HVAC_TEMPERATURE_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.EVENT_DRIVEN, ToleranceClass.NUMERIC_TOLERANCE),
    )

    val SET_HVAC_POWER: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_hvac_power",
        schema = ToolSchema(
            parameters = mapOf(
                "power" to ParameterSpec(
                    type = ParameterType.BOOLEAN,
                    required = true,
                    enumValues = null,
                    min = null,
                    max = null,
                ),
                "zone" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = false,
                    enumValues = ZONE_VALUES,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "HVAC_POWER_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.EVENT_DRIVEN, ToleranceClass.EXACT_MATCH),
    )

    val SET_FAN_SPEED: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_fan_speed",
        schema = ToolSchema(
            parameters = mapOf(
                "speed" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = true,
                    enumValues = null,
                    min = 0.0,
                    max = 7.0,
                ),
                "zone" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = false,
                    enumValues = ZONE_VALUES,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "HVAC_FAN_CONTROL",
        safetyClassification = SafetyClassification.COMFORT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.EVENT_DRIVEN, ToleranceClass.EXACT_MATCH),
    )

    val SET_AUDIO_VOLUME: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "set_audio_volume",
        schema = ToolSchema(
            parameters = mapOf(
                "level" to ParameterSpec(
                    type = ParameterType.NUMBER,
                    required = true,
                    enumValues = null,
                    min = 0.0,
                    max = 100.0,
                ),
            ),
        ),
        capability = "AUDIO_VOLUME_CONTROL",
        safetyClassification = SafetyClassification.INFOTAINMENT,
        execution = ExecutionSemantics.SET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.BOUNDED_POLLING, ToleranceClass.EXACT_MATCH),
    )

    /**
     * ACR-N1 (the accepted ninth tool): the twelve CLOSED analytics query kinds the one
     * read-only tool's `kind` argument may carry. The twelve wire ids are NAME-IDENTICAL
     * with `:agent-analytics`'s `AnalyticsQueryKind` members — the correspondence is pinned
     * by a test THERE (the differential-pin pattern the §7 denyReason mapping uses), because
     * no `:tooling`→`:agent-analytics` edge may exist (it would be a cycle). The list is
     * closed data, like [ZONE_VALUES]: a new member must land here AND there in one record.
     */
    val QUERY_VEHICLE_ANALYTICS_KINDS: List<String> = listOf(
        "VEHICLE_STATUS",
        "CURRENT_SPEED",
        "CURRENT_RPM",
        "LAST_TRIP",
        "AVERAGE_SPEED",
        "EFFICIENCY",
        "DRIVING_SCORE",
        "SCORE_EXPLANATION",
        "TRIP_COMPARISON",
        "DISTANCE_OVER_PERIOD",
        "TREND",
        "VEHICLE_HEALTH",
    )

    /**
     * ACR-N1: the accept-recorded NINTH tool — one READ-ONLY entry whose single required
     * `kind` argument carries one of the twelve already-closed analytics query kinds. It
     * is a GET-property-class read (an analytics roll-up over existing signals/history),
     * never a control surface: no kind sets, turns, unlocks or clears anything (ADR-008),
     * and the wire `denyReason` family it can land in is the generic refusal the L4 badge
     * already renders (ADR-067). Executed through the SAME policy → authorize → observe
     * chain as every other GET — the executor's analytics arm runs only AFTER the policy
     * gate, never beside it.
     */
    val QUERY_VEHICLE_ANALYTICS: Tool = Tool(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        name = "query_vehicle_analytics",
        schema = ToolSchema(
            parameters = mapOf(
                "kind" to ParameterSpec(
                    type = ParameterType.ENUM,
                    required = true,
                    // A new member is a compile-visible data change here AND in
                    // :agent-analytics in the same record — never one side only.
                    enumValues = QUERY_VEHICLE_ANALYTICS_KINDS,
                    min = null,
                    max = null,
                ),
            ),
        ),
        capability = "*",
        safetyClassification = SafetyClassification.READ_ONLY,
        execution = ExecutionSemantics.GET_PROPERTY,
        verification = VerificationSemantics(ToolVerificationStrategy.NONE, ToleranceClass.EXACT_MATCH),
    )

    /** The catalog, exactly as pinned by spec §3.1 as accepted (9 tools after ACR-N1). */
    val ALL: List<Tool> = listOf(
        GET_VEHICLE_CAPABILITIES,
        GET_VEHICLE_STATE,
        GET_HVAC_STATE,
        GET_AUDIO_STATE,
        SET_HVAC_TEMPERATURE,
        SET_HVAC_POWER,
        SET_FAN_SPEED,
        SET_AUDIO_VOLUME,
        QUERY_VEHICLE_ANALYTICS,
    )
}
