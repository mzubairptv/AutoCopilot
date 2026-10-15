package com.aurocopilot.vehicleintegration.aaos

/**
 * THE ONE shared bitmask decoder (ADR-083 Rung 2, ACR-070 ACR-E) — the reconciliation of the
 * three port sources' tables into one, per the CarToolForge pattern: the decode table and
 * its validator set are built from the SAME constants, so they can never drift.
 *
 * Sources being reconciled (cited per the port-skill requirement):
 *  - AndroidAutomotive `Constant.kt seatLocations` — the shape, but its map misses 512
 *    (ROW_3_CENTER), stated explicitly as a gap to fix in the port.
 *  - aaos-monitor — treats areas as HVAC zone constants only; its gear map's `else -> D`
 *    catch-all is the coercion smell this repo's closed-enum rule forbids.
 *  - CarToolForge — `Constants.AREA_DECODER_MAP` + `AREA_ID_MASKS` pairing: decoder and
 *    validator built from the same constants (the pattern adopted here).
 *
 * An unknown bit NEVER coerces into a neighbouring seat (spec §0: closed enums reject
 * unknown values) and never renders blank — the decode throws a typed rejection listing
 * the offending bits. A combined mask decodes to a joined, stable, ascending-bit-order
 * label list.
 */
object AaosAreaDecoders {

    /** AOSP `VehicleAreaSeat` bits (android.car.VehicleAreaSeat, verified 2026-09). */
    const val ROW_1_LEFT: Int = 0x0001
    const val ROW_1_CENTER: Int = 0x0002
    const val ROW_1_RIGHT: Int = 0x0004
    const val ROW_2_LEFT: Int = 0x0010
    const val ROW_2_CENTER: Int = 0x0020
    const val ROW_2_RIGHT: Int = 0x0040
    const val ROW_3_LEFT: Int = 0x0100
    const val ROW_3_CENTER: Int = 0x0200
    const val ROW_3_RIGHT: Int = 0x0400

    /** Every bit the platform's seat enum defines, ascending — the validator set. */
    val ALL_SEAT_BITS: List<Int> = listOf(
        ROW_1_LEFT, ROW_1_CENTER, ROW_1_RIGHT,
        ROW_2_LEFT, ROW_2_CENTER, ROW_2_RIGHT,
        ROW_3_LEFT, ROW_3_CENTER, ROW_3_RIGHT,
    )

    private const val ALL_SEAT_MASK: Int =
        ROW_1_LEFT or ROW_1_CENTER or ROW_1_RIGHT or
            ROW_2_LEFT or ROW_2_CENTER or ROW_2_RIGHT or
            ROW_3_LEFT or ROW_3_CENTER or ROW_3_RIGHT

    private val DECODE: Map<Int, String> = mapOf(
        ROW_1_LEFT to "Row 1 left",
        ROW_1_CENTER to "Row 1 center",
        ROW_1_RIGHT to "Row 1 right",
        ROW_2_LEFT to "Row 2 left",
        ROW_2_CENTER to "Row 2 center",
        ROW_2_RIGHT to "Row 2 right",
        ROW_3_LEFT to "Row 3 left",
        ROW_3_CENTER to "Row 3 center",
        ROW_3_RIGHT to "Row 3 right",
    )

    /**
     * Decodes a VehicleAreaSeat bitmask into per-seat labels in ascending bit order, or
     * throws with every unknown bit named. Zero is a legal no-seat mask (an area config
     * with one seat hint) and decodes to an empty list — absence is honest.
     */
    fun seatMaskLabels(bitmask: Int): List<String> {
        val unknownBits = bitmask and ALL_SEAT_MASK.inv()
        require(unknownBits == 0) {
            (
                "Unknown VehicleAreaSeat bit(s) in mask 0x%08X: 0x%08X — closed enum rejects " +
                    "unknowns, never coerces into a neighbouring seat"
                ).format(bitmask, unknownBits)
        }
        return ALL_SEAT_BITS
            .filter { (bitmask and it) != 0 }
            .map { DECODE.getValue(it) }
    }
}
