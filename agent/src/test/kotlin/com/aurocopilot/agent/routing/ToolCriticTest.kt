package com.aurocopilot.agent.routing

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.ToolRegistry
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** ADR-129: the deterministic critic, on proposals L5 would accept. */
class ToolCriticTest {

    private val registry = ToolRegistry()
    private val critic = ToolCritic(registry)

    private fun intent(
        name: String,
        requested: String?,
        said: String,
        arguments: Map<String, Value>,
    ) = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = UUID.randomUUID(),
        turnId = UUID.randomUUID(),
        userRequestId = UUID.randomUUID(),
        intent = name,
        target = "",
        entities = emptyMap(),
        arguments = arguments,
        contextRequirements = emptyList(),
        requestedTool = requested,
        confidence = 0.9f,
        ambiguityState = AmbiguityState.RESOLVED,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = said,
        language = Language.EN,
        state = IntentState.PARSED,
        timestamp = Instant.EPOCH,
    )

    private fun finding(
        tool: String,
        said: String,
        arguments: Map<String, Value> = emptyMap(),
        candidates: List<String>? = null,
    ): CriticFinding? = critic.firstFinding(
        intent(tool, tool, said, arguments),
        registry.lookup(tool)!!,
        arguments,
        said,
        candidates,
    )

    private fun power(on: Boolean) = mapOf("power" to Value.BooleanValue(on))

    @Test
    fun `a read chosen for a command is caught in each register`() {
        for (said in listOf("set the fan to 3", "fan 3 kar do", "پنکھا تیز کر دو", "turn on the AC", "AC band kar do")) {
            assertEquals(CriticFinding.READ_FOR_COMMAND, finding("get_hvac_state", said), said)
        }
    }

    @Test
    fun `a read that really asks passes in each register, even with a command word in it`() {
        for ((tool, said) in listOf(
            "get_hvac_state" to "what is the hvac state",
            "get_hvac_state" to "hvac ka state batao",
            "get_hvac_state" to "hvac کی حالت بتاؤ",
            "get_hvac_state" to "AC band hai",
            "get_hvac_state" to "is the AC off?",
            "get_audio_state" to "audio volume check karo",
            "get_audio_state" to "آڈیو کی حالت بتاؤ",
            "get_vehicle_capabilities" to "what can you control",
            "get_vehicle_capabilities" to "یہ گاڑی کیا کر سکتی ہے",
            "get_vehicle_state" to "گاڑی کی حالت بتاؤ",
        )) {
            assertNull(finding(tool, said), said)
        }
    }

    @Test
    fun `a write chosen for a request to be told is caught`() {
        assertEquals(
            CriticFinding.WRITE_FOR_READ_REQUEST,
            finding("set_hvac_power", "AC on hai ya band batao", power(true)),
        )
        assertEquals(
            CriticFinding.WRITE_FOR_READ_REQUEST,
            finding("set_hvac_power", "اے سی آن ہے یا بند بتاؤ", power(true)),
        )
    }

    @Test
    fun `a read of the wrong domain is caught, and a whole-vehicle read is not`() {
        assertEquals(CriticFinding.READ_WRONG_DOMAIN, finding("get_hvac_state", "volume kitna hai"))
        assertEquals(CriticFinding.READ_WRONG_DOMAIN, finding("get_hvac_state", "آواز کتنی ہے"))
        assertEquals(CriticFinding.READ_WRONG_DOMAIN, finding("get_audio_state", "temperature kitna hai"))
        assertEquals(CriticFinding.READ_WRONG_DOMAIN, finding("get_audio_state", "پنکھا کتنا تیز ہے"))
        assertNull(finding("get_vehicle_state", "volume kitna hai"))
    }

    @Test
    fun `the power argument must say what the sentence says`() {
        for (said in listOf("AC band kar do", "turn off the AC", "اے سی بند کرو", "heater band kar do")) {
            assertEquals(CriticFinding.POWER_CONTRADICTED, finding("set_hvac_power", said, power(true)), said)
            assertNull(finding("set_hvac_power", said, power(false)), said)
        }
        for (said in listOf("AC chalao", "turn on the AC", "اے سی آن کرو", "AC on kar do")) {
            assertEquals(CriticFinding.POWER_CONTRADICTED, finding("set_hvac_power", said, power(false)), said)
            assertNull(finding("set_hvac_power", said, power(true)), said)
        }
    }

    @Test
    fun `a power value the sentence does not state is the model's guess`() {
        assertEquals(CriticFinding.POWER_NOT_STATED, finding("set_hvac_power", "AC power", power(true)))
        assertEquals(CriticFinding.POWER_NOT_STATED, finding("set_hvac_power", "AC on ya off", power(true)))
    }

    @Test
    fun `a switching word with no climate system named does not switch the climate`() {
        for (said in listOf("brake laga do", "start the engine", "turn on the radio", "band kar do", "بریک لگا دو")) {
            assertEquals(CriticFinding.POWER_TARGET_NOT_SAID, finding("set_hvac_power", said, power(true)), said)
        }
    }

    @Test
    fun `a zone nobody said is refused and one they said is not`() {
        val driver = mapOf("temperature" to Value.NumberValue(22.0), "zone" to Value.StringValue("DRIVER"))
        assertEquals(CriticFinding.ZONE_NOT_SAID, finding("set_hvac_temperature", "temperature 22 kar do", driver))
        assertNull(finding("set_hvac_temperature", "set the driver temperature to 22", driver))
        val all = mapOf("temperature" to Value.NumberValue(22.0), "zone" to Value.StringValue("ALL"))
        assertNull(finding("set_hvac_temperature", "سب کا درجہ حرارت 22 کر دو", all))
    }

    @Test
    fun `an envelope that disagrees with itself is not acted on`() {
        val said = "fan 3"
        val arguments = mapOf("speed" to Value.NumberValue(3.0))
        val fan = registry.lookup("set_fan_speed")!!
        assertEquals(
            CriticFinding.INTENT_TOOL_CONFLICT,
            critic.firstFinding(intent("set_audio_volume", "set_fan_speed", said, arguments), fan, arguments, said),
        )
        // requestedTool null means the model declined, yet L5 falls back to `intent`.
        assertEquals(
            CriticFinding.INTENT_TOOL_CONFLICT,
            critic.firstFinding(intent("set_fan_speed", null, said, arguments), fan, arguments, said),
        )
        // A free-text intent next to a real tool is ordinary model output.
        assertNull(critic.firstFinding(intent("change fan", "set_fan_speed", said, arguments), fan, arguments, said))
    }

    /** Measured on gemma, set 5: this stopped 3 of 4 correct reads before it was limited to writes. */
    @Test
    fun `a read is judged by the tool it requested, whatever the free-form intent says`() {
        val said = "what is the hvac state"
        val read = registry.lookup("get_hvac_state")!!
        assertNull(critic.firstFinding(intent("get_vehicle_state", "get_hvac_state", said, emptyMap()), read, emptyMap(), said))
    }

    @Test
    fun `a tool retrieval did not offer is not acted on`() {
        assertEquals(
            CriticFinding.OUTSIDE_RETRIEVED_CANDIDATES,
            finding("get_audio_state", "what can you control", candidates = listOf("get_vehicle_capabilities")),
        )
        assertNull(finding("get_vehicle_capabilities", "what can you control", candidates = listOf("get_vehicle_capabilities")))
    }

    @Test
    fun `a calibration only ever judges a model's proposal`() {
        val unsure = ToolRoutingConfig(
            calibration = ConfidenceCalibration("m", "c", listOf(CalibrationBin(1f, 0.9f, 100)), "rows", "run 1"),
            thresholds = RoutingThresholds(execute = 1f, clarify = 1f),
        )
        val router = ToolRouter(registry, unsure)
        val said = "fan 3"
        val arguments = mapOf("speed" to Value.NumberValue(3.0))
        val fan = registry.lookup("set_fan_speed")!!
        val proposal = intent("set_fan_speed", "set_fan_speed", said, arguments)
        assertEquals(RoutingVerdict.ABSTAIN, router.verify(proposal, fan, arguments, said, null, modelDecided = true).verdict)
        val direct = router.verify(proposal, fan, arguments, said, null, modelDecided = false)
        assertEquals(RoutingVerdict.EXECUTE, direct.verdict)
        assertNull(direct.calibratedConfidence)
    }

    @Test
    fun `a sentence the lists do not know is left to the chain`() {
        assertNull(finding("get_hvac_state", "tell me about the cabin"))
        assertNull(finding("set_fan_speed", "fan please 3", mapOf("speed" to Value.NumberValue(3.0))))
    }
}
