package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.vehicleintegration.obd.ObdLink
import com.aurocopilot.vehicleintegration.obd.ObdLinkOpener
import com.aurocopilot.vehicleintegration.obd.ObdLiveVehicleAdapter
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * ADR-111, end to end on a head-unit graph (OBD_ADAPTER over a connected ELM327): "set the temperature
 * to 22" in English, Roman Urdu and Urdu. The OBD-II link reads the engine and controls nothing, so the
 * command is DENIED, never executed, and the driver hears plainly what this connection can and cannot
 * do and that nothing was changed — not the generic "That isn't something I can do yet."
 */
class HeadUnitClimateRefusalTest {

    private val now = Instant.parse("2026-10-28T08:00:00Z")

    /** A connected ELM327 that reports only vehicle speed (PID 0D) as supported. */
    private class Elm : ObdLink {
        val sent = mutableListOf<String>()
        override fun send(command: String): String {
            sent += command
            return when (command) {
                "0100" -> "4100" + "%08X".format(1L shl (31 - (0x0D - 1))) + "\r"
                "010D" -> "410D00\r"
                else -> "OK\r"
            }
        }
        override fun close() = Unit
    }

    private object BluetoothHeld : PermissionState {
        override fun granted(capabilityId: String): Boolean = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = null
    }

    private fun headUnit(elm: Elm): AuroCopilotGraph {
        val obd = ObdLiveVehicleAdapter(ObdLinkOpener { elm }, BluetoothHeld, clock = { now })
        obd.connect()
        return AuroCopilotGraph(adapter = obd, modelScript = DemoSlmScripts.standard(), clock = { now }, dataOrigin = VehicleDataOrigin.OBD_ADAPTER)
    }

    private fun assertRefusedPlainly(utterance: String, language: Language, expected: String) {
        val elm = Elm()
        val g = headUnit(elm)
        val sentBefore = elm.sent.toList()
        val outcome = g.textTurns.process(g.textTurns.openSession(), utterance, language)

        val denied = assertIs<CommandResult.Denied>(outcome.result, outcome.response.text)
        assertEquals(ErrorType.CAPABILITY_ERROR, denied.decision.denyReason)
        assertEquals(expected, outcome.response.text)
        // Nothing reached the car: the turn sent no command at all over the link.
        assertEquals(sentBefore, elm.sent)
        assertTrue(elm.sent.all { it.startsWith("AT") || it.startsWith("01") }, "${elm.sent}")
    }

    @Test
    fun `English - the reply says the connection reads the engine, cannot control climate, changed nothing`() =
        assertRefusedPlainly(
            "set the temperature to 22",
            Language.EN,
            "This car connection can read the engine but can't control climate — nothing was changed.",
        )

    @Test
    fun `Roman Urdu - the same, in Roman Urdu`() =
        assertRefusedPlainly(
            "temperature 22 kar do",
            Language.ROMAN_UR,
            "Ye car connection engine ki maloomat parh sakta hai, lekin AC aur temperature control nahi kar sakta — kuch nahi badla.",
        )

    @Test
    fun `Urdu - the same, in Urdu script`() =
        assertRefusedPlainly(
            "درجہ حرارت 22 کر دو",
            Language.UR_SCRIPT,
            "یہ کار کنکشن انجن کی معلومات پڑھ سکتا ہے، لیکن اے سی اور درجہ حرارت کنٹرول نہیں کر سکتا — کچھ نہیں بدلا۔",
        )

    @Test
    fun `a car with climate control keeps the ordinary reply path`() {
        // The platform (AAOS) graph executes the same command; the read-only wording is head-unit only.
        val g = AuroCopilotGraph(adapter = platformWiringStandIn(), permissions = platformWiringPermissions, modelScript = DemoSlmScripts.standard(), clock = { now }, dataOrigin = VehicleDataOrigin.PLATFORM)
        val outcome = g.textTurns.process(g.textTurns.openSession(), "set the temperature to 22", Language.EN)
        assertTrue("car connection" !in outcome.response.text, outcome.response.text)
    }
}
