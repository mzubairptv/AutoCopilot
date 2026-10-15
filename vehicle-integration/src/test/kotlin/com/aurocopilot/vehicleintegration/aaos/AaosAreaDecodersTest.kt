package com.aurocopilot.vehicleintegration.aaos

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Rung 2 (ADR-083, ADR-070 ACR-E): the ONE shared bitmask decoder — completeness (every
 * platform bit decodes non-blank, the two port-source GAPS included: gear 32/seat 512 from
 * the reconciliation) and unknown-bit rejection (spec §0: never coerced, never blank),
 * per the decode-table completeness rule in the port skill.
 */
class AaosAreaDecodersTest {

    @Test
    fun `every VehicleAreaSeat bit decodes to a non-blank label - including the port-source gap 512`() {
        for (bit in AaosAreaDecoders.ALL_SEAT_BITS) {
            val labels = AaosAreaDecoders.seatMaskLabels(bit)
            assertEquals(1, labels.size, "single bit $bit decodes to exactly one label")
            assertTrue(labels.single().isNotBlank(), "bit $bit label must not be blank")
        }
        // The gap AndroidAutomotive's table missed: 0x0200 (512) is ROW_3 CENTER.
        assertEquals(
            listOf("Row 3 center"),
            AaosAreaDecoders.seatMaskLabels(0x0200),
            "seat 0x0200 (512) must decode — the reconciliation fixes the source gap",
        )
    }

    @Test
    fun `a combined mask decodes to joined labels in ascending bit order`() {
        val mask = AaosAreaDecoders.ROW_1_LEFT or AaosAreaDecoders.ROW_1_RIGHT
        assertEquals(listOf("Row 1 left", "Row 1 right"), AaosAreaDecoders.seatMaskLabels(mask))
    }

    @Test
    fun `an unknown bit is a typed rejection - never a neighbouring seat, never blank`() {
        val error = assertFailsWith<IllegalArgumentException> {
            AaosAreaDecoders.seatMaskLabels(0x0008) // bit 0x0008 is NOT a VehicleAreaSeat value
        }
        assertTrue(
            error.message!!.contains("Unknown VehicleAreaSeat bit"),
            "rejection names the closed-enum rule: ${error.message}",
        )
        assertTrue(
            error.message!!.contains("0x00000008"),
            "the offending bit is named: ${error.message}",
        )
    }

    @Test
    fun `an all-seats mask decodes to nine labels in order`() {
        val labels = AaosAreaDecoders.seatMaskLabels(0x0777)
        assertEquals(9, labels.size)
        assertEquals("Row 1 left", labels.first())
        assertEquals("Row 3 right", labels.last())
    }

    @Test
    fun `zero decodes to an honest empty list not a fabricated seat`() {
        assertEquals(emptyList(), AaosAreaDecoders.seatMaskLabels(0))
    }
}
