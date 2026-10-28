package com.aurocopilot.aaos

import com.aurocopilot.domain.analytics.ObdCommandPolicy
import com.aurocopilot.domain.analytics.ObdReply
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import com.aurocopilot.vehicleintegration.obd.PidDecoder
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ADR-110: the ELM327 setup list, the read-only command allowlist and the reply cleaner each have ONE
 * canonical copy, in `:domain-analytics` (`ObdCommandPolicy`, `ObdReply`). `:vehicle-integration` may
 * depend only on `:domain` (ModuleBoundaryTest), so the live adapter keeps a mirror of each. This module
 * sees both, so the mirrors are pinned here: any drift — a setup command added on one side, mode 04
 * allowed on one side, a reply cleaned differently — fails the build. ACR-P1 (review-pack proposal)
 * would remove the mirrors.
 */
class ObdPolicyParityTest {

    @Test
    fun `the live adapter's setup list is the policy's`() {
        assertEquals(ObdCommandPolicy.SETUP, ObdLiveVehicleAdapter.SETUP)
    }

    @Test
    fun `the live adapter allows exactly what the policy allows`() {
        val commands = listOf(
            "ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0", "ATSP6", "ATRV", "ATMA", "ATD",
            "0100", "010C", "0120", "01", "02", "0200", "03", "0300",
            "04", "0400", "05", "07", "09", "0902", "0A", "10", "22F190", "2E", "3E00", "",
            "01 0C", "010c", "0x01", "ATZ\r", "03\n04",
        )
        for (command in commands) {
            assertEquals(ObdCommandPolicy.isAllowed(command), ObdLiveVehicleAdapter.isReadOnly(command), "'$command'")
        }
        // The hard line both enforce: mode 04 (clear codes) is refused on both sides.
        assertEquals(false, ObdLiveVehicleAdapter.isReadOnly("04"))
    }

    @Test
    fun `the live decoder cleans a reply exactly as the analytics decoders do`() {
        val replies = listOf(
            "41 0C 1A F8\r\r",
            "SEARCHING...\r41 0D 32\r",
            "searching...\r41 0d 32",
            "NO DATA\r\r",
            "43 01 33 00 00 00 00\r>",
            "00A\r0: 43 04 01 33\r1: 01 34 01 35 01\r2: 36 00 00 00 00 00 00\r",
            "41 00 BE 3E B8 11\r41 00 98 18 80 01\r",
            "  \r\n  ",
            "",
            "?\r",
            "UNABLE TO CONNECT\r",
        )
        for (reply in replies) {
            assertEquals(ObdReply.lines(reply), PidDecoder.replyLines(reply), "'$reply'")
        }
    }
}
