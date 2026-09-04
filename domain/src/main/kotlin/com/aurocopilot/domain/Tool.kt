package com.aurocopilot.domain

/**
 * Tool / ToolSchema definitions, contract spec §3 (pins Phase 0.3 §8's structure into exact
 * per-tool records). Wire-boundary contract types: they are carried on [ToolCall] (§2) and
 * referenced by the L5 Tool Registry, so they live in :domain next to the other wire types
 * (ADR-016: the Tool Catalog is the single source of truth for each argument map's shape).
 *
 * @property schemaVersion wire-contract version (ADR-015)
 * @property name the tool's declared intent name, e.g. "set_hvac_temperature" — the value
 *   an `Intent.intent` / `Intent.requestedTool` must match exactly
 * @property capability maps to one VehicleCapability.id (Part 4). NOTE: the frozen MVP
 *   catalog (spec §3.1) uses "*" / category labels ("HVAC", "AUDIO") for its READ_ONLY
 *   GET_PROPERTY entries; exact property ids appear only on the writable entries. This is
 *   the spec's own wording, kept verbatim.
 * @property safetyClassification copied from the catalog entry at call time, never re-derived
 *   later. No catalog entry may ever carry SAFETY_CRITICAL (ADR-008).
 * @property verification when strategy is NONE, the entry is a GET_PROPERTY tool (enforced
 *   below: "NONE only valid for GET_PROPERTY tools", spec §3)
 */
data class Tool(
    val schemaVersion: Int,
    val name: String,
    val schema: ToolSchema,
    val capability: String,
    val safetyClassification: SafetyClassification,
    val execution: ExecutionSemantics,
    val verification: VerificationSemantics,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(name.isNotBlank()) { "Tool.name must not be blank" }
        require(capability.isNotBlank()) { "Tool.capability must not be blank" }
        check(
            verification.strategy != ToolVerificationStrategy.NONE ||
                execution == ExecutionSemantics.GET_PROPERTY
        ) {
            "Tool '$name': VerificationSemantics.strategy NONE is only valid for " +
                "GET_PROPERTY tools (contract spec §3), but execution is $execution"
        }
    }
}

/** spec §3: `ToolSchema { parameters : Map<String, ParameterSpec> }`. */
data class ToolSchema(
    val parameters: Map<String, ParameterSpec>,
)

/**
 * spec §3: per-parameter record. Field-presence invariants are enforced at construction:
 *  - [enumValues] present only when [type] == ENUM
 *  - [min] / [max] present only when [type] == NUMBER
 */
data class ParameterSpec(
    val type: ParameterType,
    val required: Boolean,
    val enumValues: List<String>?,
    val min: Double?,
    val max: Double?,
) {
    init {
        check((type == ParameterType.ENUM) == (enumValues != null)) {
            "ParameterSpec.enumValues must be present iff type == ENUM (contract spec §3), " +
                "was type=$type enumValues=$enumValues"
        }
        check((type == ParameterType.NUMBER) == (min != null || max != null)) {
            "ParameterSpec.min/max must be present only when type == NUMBER (contract spec §3), " +
                "was type=$type min=$min max=$max"
        }
        check(min == null || max == null || min <= max) {
            "ParameterSpec.min ($min) must be <= max ($max)"
        }
        if (enumValues != null) {
            check(enumValues.isNotEmpty()) { "ParameterSpec.enumValues must not be empty when present" }
        }
    }
}

/** spec §3: `type : "number" | "boolean" | "string" | "enum"` — closed set of wire literals. */
enum class ParameterType(val wire: String) {
    NUMBER("number"),
    BOOLEAN("boolean"),
    STRING("string"),
    ENUM("enum");

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ParameterType =
            entries.firstOrNull { it.wire == raw }
                ?: throw IllegalArgumentException(
                    "Unknown ParameterType '$raw' — closed set per contract spec §3"
                )
    }
}

/** spec §3: `enum ExecutionSemantics { SET_PROPERTY, GET_PROPERTY, EXECUTE_COMMAND }` — closed set. */
enum class ExecutionSemantics {
    SET_PROPERTY,
    GET_PROPERTY,
    EXECUTE_COMMAND;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ExecutionSemantics = parseClosedEnum(raw, "ExecutionSemantics")
    }
}

/**
 * spec §3: `strategy : "EVENT_DRIVEN" | "BOUNDED_POLLING" | "NONE"` — closed set. The
 * tool-level strategy adds NONE (read-only tools verify nothing); the per-command
 * [VerificationRecord.strategy] (spec §8) deliberately only admits the two observing
 * strategies, and that is enforced by [VerificationStrategy].
 */
enum class ToolVerificationStrategy {
    EVENT_DRIVEN,
    BOUNDED_POLLING,
    NONE;

    companion object {
        /** Closed-enum parse per spec §0: unknown values are rejected, never coerced. */
        fun fromWire(raw: String): ToolVerificationStrategy =
            parseClosedEnum(raw, "ToolVerificationStrategy")
    }
}

/**
 * spec §3: `VerificationSemantics { strategy, toleranceClass }`. For strategy NONE the
 * toleranceClass is still required by the pinned shape but is semantically unused; the
 * catalog conventionally carries EXACT_MATCH for those entries. The numeric constants
 * feeding NUMERIC_TOLERANCE remain OPEN — EXPERIMENT REQUIRED (see [ToleranceConfiguration]).
 */
data class VerificationSemantics(
    val strategy: ToolVerificationStrategy,
    val toleranceClass: ToleranceClass,
)
