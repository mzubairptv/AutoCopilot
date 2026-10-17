package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.Tool
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the frozen MVP Tool Catalog (spec §3.1) and the
 * fail-closed Tool Registry, including the ADR-008 exclusion guarantees.
 */
class ToolRegistryTest {

    @Test
    fun `catalog holds exactly the nine accepted tools (spec 3-1 after ACR-N1)`() {
        assertEquals(9, MvpToolCatalog.ALL.size)
        assertEquals(
            setOf(
                "get_vehicle_capabilities",
                "get_vehicle_state",
                "get_hvac_state",
                "get_audio_state",
                "set_hvac_temperature",
                "set_hvac_power",
                "set_fan_speed",
                "set_audio_volume",
                "query_vehicle_analytics",
            ),
            MvpToolCatalog.ALL.map { it.name }.toSet(),
        )
    }

    @Test
    fun `no lighting entry exists in the catalog (spec 3-1 scope decision)`() {
        assertFalse(MvpToolCatalog.ALL.any { it.name.contains("light") })
    }

    @Test
    fun `no safety-critical entry exists and none can be registered (ADR-008)`() {
        assertFalse(
            MvpToolCatalog.ALL.any { it.safetyClassification == SafetyClassification.SAFETY_CRITICAL }
        )
        val forbidden = MvpToolCatalog.SET_HVAC_TEMPERATURE.copy(
            safetyClassification = SafetyClassification.SAFETY_CRITICAL,
        )
        val registry = ToolRegistry(initial = emptyList())
        assertFailsWith<IllegalStateException> { registry.register(forbidden) }
    }

    @Test
    fun `writable entries carry exact capability ids and COMFORT or INFOTAINMENT classification`() {
        val byName = MvpToolCatalog.ALL.associateBy { it.name }
        assertEquals("HVAC_TEMPERATURE_CONTROL", byName.getValue("set_hvac_temperature").capability)
        assertEquals("HVAC_POWER_CONTROL", byName.getValue("set_hvac_power").capability)
        assertEquals("HVAC_FAN_CONTROL", byName.getValue("set_fan_speed").capability)
        assertEquals("AUDIO_VOLUME_CONTROL", byName.getValue("set_audio_volume").capability)
        assertEquals(SafetyClassification.COMFORT, byName.getValue("set_hvac_temperature").safetyClassification)
        assertEquals(SafetyClassification.INFOTAINMENT, byName.getValue("set_audio_volume").safetyClassification)
    }

    @Test
    fun `writable entries carry the spec argument ranges and verification strategies`() {
        val temperature = MvpToolCatalog.SET_HVAC_TEMPERATURE
        val temperatureSpec = temperature.schema.parameters.getValue("temperature")
        assertEquals(16.0, temperatureSpec.min)
        assertEquals(30.0, temperatureSpec.max)
        assertEquals(ExecutionSemantics.SET_PROPERTY, temperature.execution)
        assertEquals(
            ToolVerificationExpected.EVENT_DRIVEN_NUMERIC,
            temperature.verification.strategy to temperature.verification.toleranceClass,
        )

        val volume = MvpToolCatalog.SET_AUDIO_VOLUME
        assertEquals(
            ToolVerificationExpected.BOUNDED_POLLING_EXACT,
            volume.verification.strategy to volume.verification.toleranceClass,
        )
        assertEquals(0.0, volume.schema.parameters.getValue("level").min)
        assertEquals(100.0, volume.schema.parameters.getValue("level").max)
    }

    @Test
    fun `zone parameter is the optional closed VehicleZone enum on the three hvac setters`() {
        for (tool in listOf(
            MvpToolCatalog.SET_HVAC_TEMPERATURE,
            MvpToolCatalog.SET_HVAC_POWER,
            MvpToolCatalog.SET_FAN_SPEED,
        )) {
            val zone = tool.schema.parameters.getValue("zone")
            assertFalse(zone.required)
            assertEquals(listOf("DRIVER", "FRONT_PASSENGER", "ALL"), zone.enumValues)
        }
    }

    @Test
    fun `registry defaults to the accepted catalog and resolves by exact name`() {
        val registry = ToolRegistry()
        assertEquals(9, registry.all.size)
        assertEquals(
            MvpToolCatalog.SET_HVAC_TEMPERATURE,
            registry.lookup("set_hvac_temperature"),
        )
    }

    @Test
    fun `unknown tool name yields null - fail-closed, never guessed`() {
        val registry = ToolRegistry()
        assertNull(registry.lookup("set_interior_light"))
        assertNull(registry.lookup("steer_left"))
        assertNull(registry.lookup("SET_HVAC_TEMPERATURE")) // exact match only, no coercion
        assertFalse(registry.isKnown("open_sunroof"))
        assertTrue(registry.isKnown("set_fan_speed"))
    }

    @Test
    fun `duplicate tool names are refused`() {
        val registry = ToolRegistry(initial = emptyList())
        registry.register(MvpToolCatalog.GET_HVAC_STATE)
        assertFailsWith<IllegalStateException> {
            registry.register(
                MvpToolCatalog.GET_HVAC_STATE.copy(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                )
            )
        }
    }

    // Tiny helper so the pair assertions above read as spec wording.
    private object ToolVerificationExpected {
        val EVENT_DRIVEN_NUMERIC =
            com.aurocopilot.domain.ToolVerificationStrategy.EVENT_DRIVEN to
                com.aurocopilot.domain.ToleranceClass.NUMERIC_TOLERANCE
        val BOUNDED_POLLING_EXACT =
            com.aurocopilot.domain.ToolVerificationStrategy.BOUNDED_POLLING to
                com.aurocopilot.domain.ToleranceClass.EXACT_MATCH
    }
}
