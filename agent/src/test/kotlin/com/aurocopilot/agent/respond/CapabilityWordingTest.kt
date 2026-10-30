package com.aurocopilot.agent.respond

import com.aurocopilot.domain.Language
import com.aurocopilot.domain.Value
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * ADR-113 (U1): replies name a capability, its unit and its on/off state as a driver says them, in
 * the three shipped registers — never the raw id or "true"/"false".
 */
class CapabilityWordingTest {

    private val writes = listOf(
        "HVAC_TEMPERATURE_CONTROL" to Value.NumberValue(22.0),
        "HVAC_POWER_CONTROL" to Value.BooleanValue(true),
        "HVAC_POWER_CONTROL" to Value.BooleanValue(false),
        "HVAC_FAN_CONTROL" to Value.NumberValue(3.0),
        "AUDIO_VOLUME_CONTROL" to Value.NumberValue(40.0),
    )

    @Test
    fun `the verified sentence is said in words in every register`() {
        assertEquals("climate is on", CapabilityWording.verifiedBody("HVAC_POWER_CONTROL", Value.BooleanValue(true), Language.EN))
        assertEquals("climate is off", CapabilityWording.verifiedBody("HVAC_POWER_CONTROL", Value.BooleanValue(false), Language.EN))
        assertEquals("the temperature is set to 22 °C", CapabilityWording.verifiedBody("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0), Language.EN))
        assertEquals("fan speed is set to 3", CapabilityWording.verifiedBody("HVAC_FAN_CONTROL", Value.NumberValue(3.0), Language.EN))
        assertEquals("AC on hai", CapabilityWording.verifiedBody("HVAC_POWER_CONTROL", Value.BooleanValue(true), Language.ROMAN_UR))
        assertEquals("AC band hai", CapabilityWording.verifiedBody("HVAC_POWER_CONTROL", Value.BooleanValue(false), Language.ROMAN_UR))
        assertEquals("temperature 22 °C par set hai", CapabilityWording.verifiedBody("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0), Language.ROMAN_UR))
        assertEquals("اے سی آن ہے", CapabilityWording.verifiedBody("HVAC_POWER_CONTROL", Value.BooleanValue(true), Language.UR_SCRIPT))
        assertEquals("درجہ حرارت 22 °C پر ہے", CapabilityWording.verifiedBody("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0), Language.UR_SCRIPT))
        assertEquals("آواز 40 پر ہے", CapabilityWording.verifiedBody("AUDIO_VOLUME_CONTROL", Value.NumberValue(40.0), Language.UR_SCRIPT))
    }

    @Test
    fun `no register says a raw id or true or false`() {
        val rawId = Regex("[A-Z]{3,}_[A-Z_]+")
        for (register in Language.entries) {
            for ((id, value) in writes) {
                val text = CapabilityWording.verifiedBody(id, value, register) +
                    CapabilityWording.closeCaveat(id, value, register) +
                    CapabilityWording.readItem(id, value, register)
                assertFalse(rawId.containsMatchIn(text), "$register: $text")
                assertFalse(Regex("\\b(true|false)\\b").containsMatchIn(text), "$register: $text")
                assertFalse(".0 " in "$text ", "$register: whole numbers lose .0: $text")
            }
        }
        // A capability outside the table: the Urdu registers say a generic phrase, never the id.
        assertEquals("یہ سیٹنگ", CapabilityWording.name("SEAT_HEATER_LEVEL", Language.UR_SCRIPT))
        assertEquals("ye setting", CapabilityWording.name("SEAT_HEATER_LEVEL", Language.ROMAN_UR))
    }

    @Test
    fun `the caveat stays in the register and a source unit wins over the table`() {
        assertEquals(" — close to your requested 22 °C", CapabilityWording.closeCaveat("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0), Language.EN))
        assertEquals(" — آپ کے کہے ہوئے 22 °C کے قریب", CapabilityWording.closeCaveat("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0), Language.UR_SCRIPT))
        // ADR-109: FUEL_LEVEL in mL on AAOS and % over OBD — the capability's own unit is stated.
        assertEquals("fuel level 32000 mL", CapabilityWording.readItem("FUEL_LEVEL", Value.NumberValue(32000.0), Language.EN, "mL"))
        assertEquals("fuel level 45.5 %", CapabilityWording.readItem("FUEL_LEVEL", Value.NumberValue(45.5), Language.EN, "%"))
        assertEquals("22 °C", CapabilityWording.neutralValue("HVAC_TEMPERATURE_CONTROL", Value.NumberValue(22.0)))
        assertEquals(null, CapabilityWording.neutralValue("HVAC_POWER_CONTROL", Value.BooleanValue(true)))
    }
}
