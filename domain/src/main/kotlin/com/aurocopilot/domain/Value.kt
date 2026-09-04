package com.aurocopilot.domain

/**
 * Tagged-union value type, contract spec §1 (`Value = String | Number | Boolean | null`,
 * "post-coercion, ready for schema validation") and ADR-016:
 * `Intent.arguments` / `ToolCall.boundArguments` / `VehicleCommand.arguments` use
 * `Map<String, Value>` — NOT per-tool generated classes. The Tool Catalog (spec §3,
 * Sprint 2) is the single source of truth for each argument map's shape; the generic map
 * is shape-checked against the catalog, never duplicated as typed classes.
 *
 * `Number` is modeled as [Double] (JSON-number semantics; integral values are exact
 * up to 2^53), which keeps `NumberValue(3.0)` and `NumberValue(3)` one and the same
 * value and makes the spec §8 numeric comparison well-defined.
 */
sealed interface Value {

    /** Post-coercion string value. */
    data class StringValue(val v: String) : Value

    /** Post-coercion numeric value (JSON-number semantics, see class KDoc). */
    data class NumberValue(val v: Double) : Value

    /** Post-coercion boolean value. */
    data class BooleanValue(val v: Boolean) : Value

    /** Explicit null — a present-but-null value, distinct from an absent map entry. */
    data object NullValue : Value
}

/** True iff [value] is a value this [CapabilityDataType]-typed slot would accept. */
fun Value.conformsTo(dataType: CapabilityDataType): Boolean = when (dataType) {
    CapabilityDataType.FLOAT, CapabilityDataType.INT -> this is Value.NumberValue
    CapabilityDataType.BOOLEAN -> this is Value.BooleanValue
    CapabilityDataType.ENUM -> this is Value.StringValue
}
