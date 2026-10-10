package com.aurocopilot.domain.analytics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** OBD-UI plan P4: a trouble code is exactly the five-character shape, and its structure decodes. */
class TroubleCodeTest {

    @Test
    fun `well-formed codes are accepted and decode their system`() {
        assertEquals(DtcSystem.POWERTRAIN, TroubleCode("P0301").system)
        assertEquals(DtcSystem.BODY, TroubleCode("B1002").system)
        assertEquals(DtcSystem.CHASSIS, TroubleCode("C0035").system)
        assertEquals(DtcSystem.NETWORK, TroubleCode("U0100").system)
        assertEquals(DtcSystem.POWERTRAIN, TroubleCode("P2A0F").system)
    }

    @Test
    fun `the second character decides who defined the code`() {
        assertTrue(TroubleCode("P1001").isManufacturerSpecific)
        assertFalse(TroubleCode("P0301").isManufacturerSpecific)
        assertFalse(TroubleCode("P2002").isManufacturerSpecific)
    }

    @Test
    fun `malformed codes are rejected, never coerced`() {
        listOf("", "P030", "P03011", "p0301", "X0301", "P4301", "P03G1", " P0301").forEach { bad ->
            assertFailsWith<IllegalArgumentException>(bad) { TroubleCode(bad) }
        }
    }

    @Test
    fun `every system letter is distinct and covered by the pattern`() {
        assertEquals(DtcSystem.entries.size, DtcSystem.entries.map { it.letter }.toSet().size)
        DtcSystem.entries.forEach { assertTrue(TROUBLE_CODE_PATTERN.matches("${it.letter}0000")) }
    }
}
