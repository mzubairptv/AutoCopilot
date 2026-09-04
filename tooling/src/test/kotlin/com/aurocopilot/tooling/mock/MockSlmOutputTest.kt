package com.aurocopilot.tooling.mock

import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the deterministic mock SLM output fixture
 * (roadmap §20). Pins that it is scripted, language-tagged, produces PARSED intents with
 * UNTRUSTED arguments, and never guesses a tool for unknown utterances.
 */
class MockSlmOutputTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var idCounter = 0
    private val nextId = { UUID.nameUUIDFromBytes("mock-id-${idCounter++}".toByteArray()) }

    private val mock = MockSlmOutput(idGenerator = nextId, clock = { t0 })

    @Test
    fun `scripted utterances map to the frozen MVP catalog tool names`() {
        val expected = mapOf(
            "set the temperature to 22" to "set_hvac_temperature",
            "turn on the ac" to "set_hvac_power",
            "set fan speed to 5" to "set_fan_speed",
            "set the volume to 50" to "set_audio_volume",
            "what is the hvac state" to "get_hvac_state",
            "what is the audio state" to "get_audio_state",
            "what can you control" to "get_vehicle_capabilities",
            "what is the vehicle state" to "get_vehicle_state",
        )
        for ((utterance, toolName) in expected) {
            val intent = mock.fromUtterance(utterance)
            assertTrue(intent != null, "no fixture for '$utterance'")
            assertEquals(toolName, intent.requestedTool)
            assertEquals(toolName, intent.intent)
        }
    }

    @Test
    fun `unknown utterances yield null - the mock never guesses a tool`() {
        assertNull(mock.fromUtterance("open the sunroof"))
        assertNull(mock.fromUtterance("steer left"))
    }

    @Test
    fun `emitted intents are PARSED with resolved ambiguity and untrusted arguments`() {
        val intent = mock.fromUtterance("set the temperature to 22")
        assertEquals(IntentState.PARSED, intent!!.state)
        assertEquals(com.aurocopilot.domain.AmbiguityState.RESOLVED, intent.ambiguityState)
        assertEquals(mapOf("temperature" to Value.NumberValue(22.0)), intent.arguments)
        assertEquals(ResponseMode.CONFIRM_RESULT, intent.responseMode)
        assertEquals(Language.EN, intent.language)
        assertEquals(t0, intent.timestamp)
    }

    @Test
    fun `raw slot extraction mirrors the coerced arguments without null slots`() {
        val intent = mock.intent("set_hvac_power", mapOf("power" to Value.BooleanValue(true)))
        assertEquals(
            com.aurocopilot.domain.EntityValue.BooleanValue(true),
            intent.entities.getValue("power"),
        )
        assertFailsWith<IllegalArgumentException> {
            mock.intent("set_hvac_power", mapOf("power" to Value.NullValue))
        }
    }

    @Test
    fun `builder intents default to English confirm-result mode with fixed confidence`() {
        val intent = mock.intent("get_hvac_state")
        assertEquals("get_hvac_state", intent.requestedTool)
        assertEquals(Language.EN, intent.language)
        assertEquals(ResponseMode.CONFIRM_RESULT, intent.responseMode)
        assertEquals(MockSlmOutput.MOCK_CONFIDENCE, intent.confidence)
    }

    @Test
    fun `output is deterministic under injected id and clock`() {
        val first = mock.fromUtterance("set the volume to 50")!!
        val second = mock.fromUtterance("set the volume to 50")!!
        // Same scripted shape...
        assertEquals(first.intent, second.intent)
        assertEquals(first.arguments, second.arguments)
        assertEquals(first.timestamp, second.timestamp)
        // ...but each emission is a fresh intent identity (fresh UUIDs per emission).
        assertTrue(first.intentId != second.intentId)
    }
}
