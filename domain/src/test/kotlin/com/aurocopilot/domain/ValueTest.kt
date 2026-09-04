package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the `Value` tagged union (spec §1, ADR-16) and the
 * `conformsTo` type-conformance function used by the policy engine's argument check.
 */
class ValueTest {

    // ---- tagged-union shape (spec §1: Value = String | Number | Boolean | null) ----

    @Test
    fun stringValueHandling() {
        val value: Value = Value.StringValue("AUTO")
        assertTrue(value is Value.StringValue)
        assertEquals("AUTO", (value as Value.StringValue).v)
    }

    @Test
    fun numberValueIsDoubleBacked() {
        val value: Value = Value.NumberValue(22.5)
        assertTrue(value is Value.NumberValue)
        assertEquals(22.5, (value as Value.NumberValue).v)
    }

    @Test
    fun integralNumbersAreExactThroughDouble() {
        // JSON-number semantics: integral values exact up to 2^53, so 22 and 22.0 are one value.
        assertEquals(Value.NumberValue(22.0), Value.NumberValue(22.0))
        assertEquals(Value.NumberValue(22.0), Value.NumberValue(22.0.toInt().toDouble()))
    }

    @Test
    fun booleanValueHandling() {
        assertEquals(Value.BooleanValue(true), Value.BooleanValue(true))
        assertEquals(Value.BooleanValue(false), Value.BooleanValue(false))
    }

    @Test
    fun explicitNullIsDistinctFromOtherValues() {
        // NullValue is a present-but-null value, not an absent map entry and not a default.
        assertEquals(Value.NullValue, Value.NullValue)
        assertFalse(Value.NullValue.equals(Value.StringValue("null")))
    }

    @Test
    fun differentVariantsAreNeverEqual() {
        assertFalse(Value.StringValue("22").equals(Value.NumberValue(22.0)))
        assertFalse(Value.NumberValue(1.0).equals(Value.BooleanValue(true)))
    }

    // ---- conformsTo: type-conformance per CapabilityDataType (spec §4 dataType closed set) ----

    @Test
    fun floatSlotAcceptsOnlyNumbers() {
        assertTrue(Value.NumberValue(22.0).conformsTo(CapabilityDataType.FLOAT))
        assertFalse(Value.StringValue("22").conformsTo(CapabilityDataType.FLOAT))
        assertFalse(Value.BooleanValue(true).conformsTo(CapabilityDataType.FLOAT))
        assertFalse(Value.NullValue.conformsTo(CapabilityDataType.FLOAT))
    }

    @Test
    fun intSlotAcceptsOnlyNumbers() {
        assertTrue(Value.NumberValue(3.0).conformsTo(CapabilityDataType.INT))
        assertFalse(Value.StringValue("3").conformsTo(CapabilityDataType.INT))
        assertFalse(Value.NullValue.conformsTo(CapabilityDataType.INT))
    }

    @Test
    fun booleanSlotAcceptsOnlyBooleans() {
        assertTrue(Value.BooleanValue(false).conformsTo(CapabilityDataType.BOOLEAN))
        assertFalse(Value.StringValue("false").conformsTo(CapabilityDataType.BOOLEAN))
        assertFalse(Value.NumberValue(0.0).conformsTo(CapabilityDataType.BOOLEAN))
        assertFalse(Value.NullValue.conformsTo(CapabilityDataType.BOOLEAN))
    }

    @Test
    fun enumSlotAcceptsOnlyStrings() {
        assertTrue(Value.StringValue("AUTO").conformsTo(CapabilityDataType.ENUM))
        assertFalse(Value.NumberValue(1.0).conformsTo(CapabilityDataType.ENUM))
        assertFalse(Value.NullValue.conformsTo(CapabilityDataType.ENUM))
    }

    @Test
    fun explicitNullNeverConformsToAnyTypedSlot() {
        // A present-but-null argument must not silently satisfy a typed slot (fail-closed);
        // requiredness is the ToolSchema's concern (Sprint 2), but null is not a valid value.
        for (dataType in CapabilityDataType.entries) {
            assertFalse(Value.NullValue.conformsTo(dataType), "NullValue must not conform to $dataType")
        }
    }
}
