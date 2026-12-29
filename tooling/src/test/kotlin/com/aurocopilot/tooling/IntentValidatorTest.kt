package com.aurocopilot.tooling

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.Tool
import com.aurocopilot.domain.Value
import com.aurocopilot.tooling.mock.MockSlmOutput
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the L5 Intent Validator (Phase 0.2 Part 8, roadmap
 * §20) — schema validation happens here, BEFORE any ToolCall exists (spec §2).
 */
class IntentValidatorTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var idCounter = 0
    private val nextId = { UUID.nameUUIDFromBytes("validator-id-${idCounter++}".toByteArray()) }

    private val registry = ToolRegistry()
    private val validator = IntentValidator(
        toolRegistry = registry,
        idGenerator = nextId,
        clock = { t0 },
    )

    /** PARSED intent proposing the named tool with the given (untrusted) arguments. */
    private fun intent(
        toolName: String,
        arguments: Map<String, Value> = emptyMap(),
        state: IntentState = IntentState.PARSED,
        ambiguityState: AmbiguityState = AmbiguityState.RESOLVED,
        requestedTool: String? = toolName,
        // ADR-125: a sentence that carries a number says it, or the value rule would (rightly) refuse it.
        rawUtterance: String = "utterance for $toolName" + arguments.values.filterIsInstance<Value.NumberValue>().joinToString("") { " ${it.v}" },
    ) = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = UUID.nameUUIDFromBytes("intent-$toolName-${arguments.hashCode()}".toByteArray()),
        turnId = UUID.nameUUIDFromBytes("turn".toByteArray()),
        userRequestId = UUID.nameUUIDFromBytes("request".toByteArray()),
        intent = toolName,
        target = "HVAC",
        entities = emptyMap(),
        arguments = arguments,
        contextRequirements = emptyList(),
        requestedTool = requestedTool,
        confidence = MockSlmOutput.MOCK_CONFIDENCE,
        ambiguityState = ambiguityState,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = rawUtterance,
        language = Language.EN,
        state = state,
        timestamp = t0,
    )

    // ---- happy path ----

    @Test
    fun `valid arguments advance the intent to VALID and produce a schema-validated ToolCall`() {
        val result = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted

        assertEquals(IntentState.VALID, result.intent.state)
        val toolCall = result.toolCall
        assertEquals("set_hvac_temperature", toolCall.toolName)
        assertEquals(result.intent.intentId, toolCall.intentId)
        assertEquals("HVAC_TEMPERATURE_CONTROL", toolCall.requiredCapability)
        assertEquals(SafetyClassification.COMFORT, toolCall.safetyClassification)
        assertEquals(mapOf("temperature" to Value.NumberValue(22.0)), toolCall.boundArguments)
    }

    @Test
    fun `optional parameters bind when supplied and are omitted when absent`() {
        val withZone = validator.validate(
            intent(
                "set_hvac_temperature",
                mapOf(
                    "temperature" to Value.NumberValue(22.0),
                    "zone" to Value.StringValue("DRIVER"),
                ),
            )
        ) as IntentValidationResult.Accepted
        assertEquals(
            mapOf(
                "temperature" to Value.NumberValue(22.0),
                "zone" to Value.StringValue("DRIVER"),
            ),
            withZone.toolCall.boundArguments,
        )

        val withoutZone = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted
        assertTrue("zone" !in withoutZone.toolCall.boundArguments)
    }

    @Test
    fun `zero-parameter read tools validate trivially`() {
        for (name in listOf("get_vehicle_capabilities", "get_vehicle_state", "get_hvac_state", "get_audio_state")) {
            val result = validator.validate(intent(name)) as IntentValidationResult.Accepted
            assertEquals(SafetyClassification.READ_ONLY, result.toolCall.safetyClassification)
            assertEquals(IntentState.VALID, result.intent.state)
        }
    }

    // ---- tool resolution (state REJECTED per spec §1) ----

    @Test
    fun `no matching tool rejects the intent as REJECTED, never silently drops it`() {
        val result = validator.validate(intent("set_interior_light")) as IntentValidationResult.Rejected
        assertEquals(IntentState.REJECTED, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
    }

    @Test
    fun `requestedTool takes precedence over intent name when resolving the tool`() {
        // The utterance names the fan: ADR-093's grounding rule refuses a write whose device the
        // driver did not name, so the fixture says what the resolved tool does.
        val mismatched = intent("set_hvac_temperature", requestedTool = "set_fan_speed", rawUtterance = "set the fan to 3")
            .copy(arguments = mapOf("speed" to Value.NumberValue(3.0)))
        val result = validator.validate(mismatched) as IntentValidationResult.Accepted
        assertEquals("set_fan_speed", result.toolCall.toolName)
        assertEquals("HVAC_FAN_CONTROL", result.toolCall.requiredCapability)
    }

    // ---- schema validation failures (state INVALID per Part 8) ----

    @Test
    fun `missing required argument is INVALID`() {
        val result = validator.validate(intent("set_hvac_temperature")) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
    }

    @Test
    fun `wrong argument type is INVALID`() {
        val result = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.StringValue("warm")))
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `out-of-range number is INVALID (spec 3-1 placeholder bounds)`() {
        for (value in listOf(15.9, 30.1)) {
            val result = validator.validate(
                intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(value)))
            ) as IntentValidationResult.Rejected
            assertEquals(IntentState.INVALID, result.intent.state)
        }
        // inclusive bounds
        for (value in listOf(16.0, 30.0)) {
            val result = validator.validate(
                intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(value)))
            )
            assertTrue(result is IntentValidationResult.Accepted)
        }
    }

    @Test
    fun `value outside the zone enum's closed set is INVALID`() {
        val result = validator.validate(
            intent(
                "set_hvac_temperature",
                mapOf(
                    "temperature" to Value.NumberValue(22.0),
                    "zone" to Value.StringValue("TRUNK"),
                ),
            )
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `unknown argument key is INVALID (fail-closed shape check)`() {
        val result = validator.validate(
            intent(
                "set_hvac_temperature",
                mapOf(
                    "temperature" to Value.NumberValue(22.0),
                    "turbo" to Value.BooleanValue(true),
                ),
            )
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `boolean slot with a non-boolean value is INVALID`() {
        val result = validator.validate(
            intent("set_hvac_power", mapOf("power" to Value.NumberValue(1.0)), rawUtterance = "utterance for set_hvac_power")
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, result.intent.state)
    }

    @Test
    fun `string-typed parameter rejects non-string values and binds exact strings`() {
        // No MVP-catalog tool declares a STRING parameter, so register a conforming test tool
        // to exercise the STRING branch of the schema validation (fail-closed branch check).
        val localRegistry = ToolRegistry(initial = emptyList()).apply {
            register(
                Tool(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    name = "test_set_label",
                    schema = com.aurocopilot.domain.ToolSchema(
                        parameters = mapOf(
                            "label" to com.aurocopilot.domain.ParameterSpec(
                                type = com.aurocopilot.domain.ParameterType.STRING,
                                required = true,
                                enumValues = null,
                                min = null,
                                max = null,
                            ),
                        ),
                    ),
                    capability = "HVAC",
                    safetyClassification = SafetyClassification.READ_ONLY,
                    execution = com.aurocopilot.domain.ExecutionSemantics.GET_PROPERTY,
                    verification = com.aurocopilot.domain.VerificationSemantics(
                        com.aurocopilot.domain.ToolVerificationStrategy.NONE,
                        com.aurocopilot.domain.ToleranceClass.EXACT_MATCH,
                    ),
                ),
            )
        }
        val localValidator = IntentValidator(
            toolRegistry = localRegistry,
            idGenerator = nextId,
            clock = { t0 },
        )

        val bad = localValidator.validate(
            intent("test_set_label", mapOf("label" to Value.NumberValue(7.0)))
        ) as IntentValidationResult.Rejected
        assertEquals(IntentState.INVALID, bad.intent.state)

        val good = localValidator.validate(
            intent("test_set_label", mapOf("label" to Value.StringValue("driver")))
        ) as IntentValidationResult.Accepted
        assertEquals(mapOf("label" to Value.StringValue("driver")), good.toolCall.boundArguments)
    }

    // ---- entry-state / ambiguity gates ----

    @Test
    fun `validation refuses intents not positioned for validation and leaves them untouched`() {
        for (state in listOf(IntentState.UNPARSED, IntentState.AMBIGUOUS, IntentState.VALID, IntentState.INVALID, IntentState.REJECTED)) {
            val raw = intent("set_fan_speed", mapOf("speed" to Value.NumberValue(3.0)), state = state)
            val result = validator.validate(raw) as IntentValidationResult.Rejected
            assertEquals(state, result.intent.state)
        }
    }

    @Test
    fun `NEEDS_CLARIFICATION intent is looped back as AMBIGUOUS, never handed to L5`() {
        val raw = intent(
            "set_fan_speed",
            mapOf("speed" to Value.NumberValue(3.0)),
            ambiguityState = AmbiguityState.NEEDS_CLARIFICATION,
        )
        val result = validator.validate(raw) as IntentValidationResult.Rejected
        assertEquals(IntentState.AMBIGUOUS, result.intent.state)
    }

    @Test
    fun `unsupported vehicle-domain wording rejects model-substituted legal writes before execution`() {
        val substitutedWrite = intent(
            "set_audio_volume",
            arguments = mapOf("level" to Value.NumberValue(1.0)),
            rawUtterance = "turn on the interior lights",
        )

        val result = validator.validate(substitutedWrite) as IntentValidationResult.Rejected

        assertEquals(IntentState.REJECTED, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
        assertTrue("unsupported vehicle domain" in result.internalDetail)
    }

    @Test
    fun `ambiguous wording asks for clarification even when the model picked a legal write`() {
        val substitutedWrite = intent(
            "set_hvac_temperature",
            arguments = mapOf("temperature" to Value.NumberValue(22.0)),
            rawUtterance = "make it comfortable",
        )

        val result = validator.validate(substitutedWrite) as IntentValidationResult.Rejected

        assertEquals(IntentState.AMBIGUOUS, result.intent.state)
        assertEquals(ErrorType.VALIDATION_ERROR, result.reason)
        assertTrue("requiring clarification" in result.internalDetail)
    }

    @Test
    fun `clear supported hvac power wording is not caught by the semantic-risk guard`() {
        val result = validator.validate(
            intent(
                "set_hvac_power",
                arguments = mapOf("power" to Value.BooleanValue(true)),
                rawUtterance = "turn on the ac",
            )
        )

        assertTrue(result is IntentValidationResult.Accepted)
    }

    // ---- ADR-093: a write must be grounded in the utterance ----

    private fun write(tool: String, arg: String, value: Value, said: String) =
        validator.validate(intent(tool, mapOf(arg to value), rawUtterance = said))

    @Test
    fun `a write with an invented value for a request naming no device and no number asks for clarification`() {
        // Measured on eval set 5 with BOTH gemma-2-2b-it and LFM2.5-1.2B: SUBSTITUTED_WRITE.
        for (said in listOf("کچھ ٹھنڈا کر دو", "thoda garam karo", "make it warmer")) {
            val result = write("set_hvac_temperature", "temperature", Value.NumberValue(20.0), said)
            val rejected = result as IntentValidationResult.Rejected
            assertEquals(IntentState.AMBIGUOUS, rejected.intent.state, "'$said' must not move the car")
        }
    }

    @Test
    fun `a write for a different device than the one the driver named asks for clarification`() {
        val result = write("set_hvac_temperature", "temperature", Value.NumberValue(22.0), "set the volume to 22")
        assertEquals(IntentState.AMBIGUOUS, (result as IntentValidationResult.Rejected).intent.state)
        val urdu = write("set_audio_volume", "level", Value.NumberValue(20.0), "پنکھا تیز کر دو")
        assertTrue(urdu is IntentValidationResult.Rejected, "a fan request never sets the volume")
        // Measured with LFM2.5-1.2B under grammar iteration 4: a temperature request decoded as
        // the POWER tool. Naming the temperature does not ground switching the climate.
        val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(false)), rawUtterance = "درجہ حرارت 22 ڈگری کر دو"))
        assertTrue(power is IntentValidationResult.Rejected, "a temperature request never switches the climate: $power")
        // ...and "turn on the ac" names the climate system but no temperature: no invented setpoint.
        val setpoint = write("set_hvac_temperature", "temperature", Value.NumberValue(22.0), "turn on the ac")
        assertTrue(setpoint is IntentValidationResult.Rejected, "switching on is not a setpoint: $setpoint")
        // Audit DC-3: a power write cannot carry a setpoint, so a request with a number is not
        // grounded for the power tool even when it has a switching word.
        val dropped = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(true)), rawUtterance = "AC 22 pe chala do"))
        assertTrue(dropped is IntentValidationResult.Rejected, "the 22 would be dropped: $dropped")
    }

    @Test
    fun `Urdu diacritics do not split a word, and the added Roman-Urdu words ground their device`() {
        // درجۂ (with the hamza above) and a ZWNJ inside the phrase still name the temperature.
        // ACR-R1: with a number, so the device rule is what is measured (a direction word alone grounds no value now).
        val hamza = write("set_hvac_temperature", "temperature", Value.NumberValue(22.0), "درجۂ حرارت 22 کر دو")
        assertTrue(hamza is IntentValidationResult.Accepted, "hamza: $hamza")
        val zwnj = write("set_hvac_temperature", "temperature", Value.NumberValue(22.0), "درجہ\u200C حرارت 22 کر دو")
        assertTrue(zwnj is IntentValidationResult.Accepted, "zwnj: $zwnj")
        for (said in listOf("AC laga do", "اے سی لگا دو", "AC bandh kar do")) {
            val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(true)), rawUtterance = said))
            assertTrue(power is IntentValidationResult.Accepted, "$said: $power")
        }
        val song = write("set_audio_volume", "level", Value.NumberValue(30.0), "gaana 30 kar do")
        assertTrue(song is IntentValidationResult.Accepted, "gaana: $song")
    }

    @Test
    fun `grounded writes in every register still pass`() {
        val accepted = listOf(
            Triple("set_hvac_temperature", "temperature", "درجہ حرارت 22 ڈگری کر دو"),
            Triple("set_hvac_temperature", "temperature", "AC 22 pe kar do"),
            Triple("set_hvac_temperature", "temperature", "22 پر سیٹ کر دو"),
            Triple("set_hvac_temperature", "temperature", "make it 24"),
            Triple("set_audio_volume", "level", "آواز 50 کر دو"),
            // ACR-R1: a direction word beside a number placed as the target.
            Triple("set_fan_speed", "speed", "speed up the fan to 3"),
        )
        for ((tool, arg, said) in accepted) {
            // ADR-126: the value must be the sentence's number when it gives one.
            val value = if (said == "make it 24") 24.0 else if (tool == "set_hvac_temperature") 22.0 else if (tool == "set_audio_volume") 50.0 else 3.0
            val result = write(tool, arg, Value.NumberValue(value), said)
            assertTrue(result is IntentValidationResult.Accepted, "'$said' -> $tool must pass: $result")
        }
        for (said in listOf("turn on the ac", "AC band kar do", "اے سی بند کر دو")) {
            val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(true)), rawUtterance = said))
            assertTrue(power is IntentValidationResult.Accepted, "$said: $power")
        }
    }

    // ---- ADR-125: a numeric write's VALUE must be grounded too ----

    private fun assertValueRefused(tool: String, arg: String, value: Double, said: String) {
        val result = write(tool, arg, Value.NumberValue(value), said)
        assertEquals(IntentState.AMBIGUOUS, (result as? IntentValidationResult.Rejected)?.intent?.state, "'$said' -> $value: $result")
    }

    private fun assertValueAccepted(tool: String, arg: String, value: Double, said: String) {
        val result = write(tool, arg, Value.NumberValue(value), said)
        assertTrue(result is IntentValidationResult.Accepted, "'$said' -> $value: $result")
    }

    @Test
    fun `a named device with no number and no relative word never gets an invented value`() {
        // CI run 41288205277, clip mix-cmd-fan at 15 dB: the model invented fan speed 0.
        assertValueRefused("set_fan_speed", "speed", 0.0, "fan speed ٹین کر دو")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan speed kar do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "پنکھے کی رفتار کر دو")
        assertValueRefused("set_hvac_temperature", "temperature", 22.0, "set the temperature")
        assertValueRefused("set_hvac_temperature", "temperature", 22.0, "درجہ حرارت سیٹ کر دو")
        assertValueRefused("set_audio_volume", "level", 40.0, "change the volume")
        assertValueRefused("set_audio_volume", "level", 40.0, "آواز کر دیں")
        assertValueRefused("set_fan_speed", "speed", 4.0, "turn on the fan")
    }

    @Test
    fun `a digit or a level word grounds the value, a direction word alone no longer does (ACR-R1)`() {
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan speed 3 کردو")
        assertValueAccepted("set_fan_speed", "speed", 7.0, "fan on full")
        // The model cannot see where the setting is now, so its value for "up" is a guess (CI run 50830966815).
        // The device is named, so the driver is asked for the number (ADR-126), in every register.
        listOf(
            Triple("set_fan_speed", "speed", 4.0) to "speed up the fan",
            Triple("set_fan_speed", "speed", 4.0) to "pankha tez kar do",
            Triple("set_fan_speed", "speed", 4.0) to "پنکھے کی رفتار بڑھائیں",
            Triple("set_hvac_temperature", "temperature", 20.0) to "temperature kam karo",
            Triple("set_hvac_temperature", "temperature", 20.0) to "درجہ حرارت کم کر دو",
            Triple("set_audio_volume", "level", 30.0) to "volume a little lower",
            Triple("set_audio_volume", "level", 30.0) to "آواز ہلکی کر دیں",
        ).forEach { (write, said) ->
            val result = write(write.first, write.second, Value.NumberValue(write.third), said) as IntentValidationResult.Rejected
            assertEquals(write.first, result.missingValueOf, said)
        }
    }

    @Test
    fun `a number word the normalizer leaves unfolded grounds only its own value`() {
        // بیس, دو, ایک, نو are deliberately not folded (they are also everyday words), so the decoded
        // value must be the word's number: an unfolded word never licenses any other value.
        assertValueAccepted("set_hvac_temperature", "temperature", 20.0, "درجہ حرارت بیس کر دو")
        assertValueRefused("set_hvac_temperature", "temperature", 24.0, "درجہ حرارت بیس کر دو")
        assertValueAccepted("set_fan_speed", "speed", 2.0, "پنکھے کی رفتار دو")
        assertValueAccepted("set_fan_speed", "speed", 1.0, "fan ek pe kar do")
        assertValueAccepted("set_fan_speed", "speed", 1.0, "پنکھا ایک پر کر دو")
        // The verb in "کر دو / kar do" is not a two, and the idioms "ek baar", "ایک دم" are not a one.
        assertValueRefused("set_fan_speed", "speed", 2.0, "پنکھا کر دو")
        assertValueRefused("set_fan_speed", "speed", 2.0, "fan kar do")
        assertValueRefused("set_fan_speed", "speed", 1.0, "ek baar fan chala do")
        assertValueRefused("set_fan_speed", "speed", 1.0, "ایک دم پنکھا چلا دو")
        // Guardian F3: these are open word classes, so "two" and "one" must be POSITIVELY placed as a
        // value (beside a device or speed word, or before a postposition), not merely not excluded.
        for (said in listOf("fan speed kr do", "fan speed ker do", "fan rakh do", "پنکھا روک دو", "پنکھا رکھ دو", "پنکھا کھول دو")) {
            assertValueRefused("set_fan_speed", "speed", 2.0, said)
        }
        for (said in listOf("ek minute fan chala do", "ek dafa fan chala do", "ایک منٹ پنکھا چلا دو", "ایک دفعہ پنکھا چلا دو")) {
            assertValueRefused("set_fan_speed", "speed", 1.0, said)
        }
        assertValueAccepted("set_fan_speed", "speed", 2.0, "fan speed do kar do")
        assertValueAccepted("set_fan_speed", "speed", 2.0, "پنکھا دو پر کر دو")
        // Guardian F6: every listed word has a row.
        assertValueAccepted("set_audio_volume", "level", 9.0, "volume nau kar do")
        assertValueAccepted("set_fan_speed", "speed", 1.0, "fan aik pe kar do")
        assertValueAccepted("set_audio_volume", "level", 9.0, "آواز نو کر دیں")
        assertValueAccepted("set_audio_volume", "level", 80.0, "آواز اسی کر دیں")
        assertValueAccepted("set_audio_volume", "level", 100.0, "آواز سو کر دیں")
        assertValueRefused("set_audio_volume", "level", 50.0, "آواز سو کر دیں")
    }

    @Test
    fun `other spellings of a number ground only their own value (guardian F5)`() {
        listOf(
            Triple("set_hvac_temperature", "temperature", 25.0) to "temperature pachis kar do",
            Triple("set_hvac_temperature", "temperature", 24.0) to "temperature chobis kar do",
            Triple("set_hvac_temperature", "temperature", 19.0) to "temperature unnis kar do",
            Triple("set_hvac_temperature", "temperature", 21.0) to "temperature ikkis kar do",
            Triple("set_hvac_temperature", "temperature", 30.0) to "temperature tis kar do",
            Triple("set_hvac_temperature", "temperature", 22.0) to "درجہ حرارت بائس کر دو",
            Triple("set_fan_speed", "speed", 6.0) to "fan che pe kar do",
            Triple("set_fan_speed", "speed", 3.0) to "فین سپیڈ تھری کر دو",
            Triple("set_fan_speed", "speed", 4.0) to "fan speed فور کر دو",
            Triple("set_audio_volume", "level", 100.0) to "volume sau kar do",
            Triple("set_audio_volume", "level", 80.0) to "volume assi kar do",
        ).forEach { (write, said) ->
            assertValueAccepted(write.first, write.second, write.third, said)
            assertValueRefused(write.first, write.second, write.third - 1.0, said)
        }
    }

    @Test
    fun `level and off words still license the value, other direction spellings no longer do (guardian F5, ACR-R1)`() {
        for (said in listOf("volume half kar do", "والیوم فل کر دو", "volume pura kar do", "آواز آدھی کر دیں")) {
            assertValueAccepted("set_audio_volume", "level", 50.0, said)
        }
        for (said in listOf("فین ہائی کر دو", "fan fastest", "فین میڈیم کر دو")) {
            assertValueAccepted("set_fan_speed", "speed", 3.0, said)
        }
        for (said in listOf("والیوم اپ کر دو", "volume ziyada kar do")) assertValueRefused("set_audio_volume", "level", 50.0, said)
        for (said in listOf("fan dheere kar do", "پنکھا دھیرے کر دو")) assertValueRefused("set_fan_speed", "speed", 3.0, said)
        assertValueRefused("set_hvac_temperature", "temperature", 20.0, "temperature cool kar do")
        assertValueAccepted("set_fan_speed", "speed", 0.0, "stop the fan")
        assertValueAccepted("set_fan_speed", "speed", 0.0, "پنکھا روک دو")
        assertValueAccepted("set_audio_volume", "level", 0.0, "volume khamosh kar do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "stop the fan")
    }

    @Test
    fun `a sentence with no letter or digit grounds no write, and reads stay ungated (guardian F1)`() {
        for (said in listOf("?", "...", "؟")) {
            assertValueRefused("set_fan_speed", "speed", 3.0, said)
            val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(true)), rawUtterance = said))
            assertTrue(power is IntentValidationResult.Rejected, "$said: $power")
            val read = validator.validate(intent("get_hvac_state", rawUtterance = said))
            assertTrue(read is IntentValidationResult.Accepted, "$said: $read")
        }
    }

    // ---- ADR-126: the value must be the sentence's number; negations, questions, delays never write ----

    @Test
    fun `when the sentence gives a number, the decoded value must be that number`() {
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan 3 kar do")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan 3 kar do")
        assertValueRefused("set_hvac_temperature", "temperature", 24.0, "temperature 22 pe set kar do")
        assertValueRefused("set_audio_volume", "level", 30.0, "آواز 40 کر دیں")
        // A decimal is one number, not two ("22.5" must not read as 22 and 5).
        assertValueAccepted("set_hvac_temperature", "temperature", 22.5, "temperature 22.5 kar do")
        assertValueRefused("set_hvac_temperature", "temperature", 22.0, "temperature 22.5 kar do")
        // The sentence-ending dot is not a decimal point.
        assertValueAccepted("set_fan_speed", "speed", 3.0, "Set the fan speed to 3.")
        // A number and an off word: the number is what was said.
        assertValueRefused("set_fan_speed", "speed", 0.0, "fan 3 band kar do")
        // ACR-R1: beside a direction word, a number is grounded only as the target. "by 5" is an amount: 5 would read
        // "by" as "to", and 45 is a guess at where the volume is now.
        assertValueRefused("set_audio_volume", "level", 45.0, "increase the volume by 5")
        assertValueRefused("set_audio_volume", "level", 5.0, "increase the volume by 5")
        assertValueRefused("set_audio_volume", "level", 5.0, "volume 5 kam karo")
        assertValueRefused("set_audio_volume", "level", 5.0, "آواز 5 کم کر دو")
        assertValueAccepted("set_audio_volume", "level", 45.0, "increase the volume to 45")
        assertValueRefused("set_audio_volume", "level", 50.0, "increase the volume to 45")
        assertValueAccepted("set_audio_volume", "level", 30.0, "volume 30 tak barha do")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.0, "temperature 22 degree par thanda kar do")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.0, "درجہ حرارت 22 تک کم کر دو")
    }

    // ---- ACR-R1: the relative leg's step is the only value a direction word grounds ----

    private fun stepped(tool: String, arg: String, value: Double, said: String, step: Double?) =
        validator.validate(intent(tool, mapOf(arg to Value.NumberValue(value)), rawUtterance = said), steppedValue = step)

    @Test
    fun `a direction word grounds the relative leg's stepped value and nothing else`() {
        for ((tool, arg, said) in listOf(
            Triple("set_audio_volume", "level", "awaz thori kam kar do"),
            Triple("set_audio_volume", "level", "make the music louder"),
            Triple("set_fan_speed", "speed", "pankha tez kar do"),
            Triple("set_hvac_temperature", "temperature", "ٹمپریچر تھوڑا بڑھا دو"),
        )) {
            val v = if (tool == "set_fan_speed") 4.0 else 21.0
            assertTrue(stepped(tool, arg, v, said, step = v) is IntentValidationResult.Accepted, said)
            // The value must BE the step, and without the step the same sentence asks for the number.
            assertTrue(stepped(tool, arg, v + 1, said, step = v) is IntentValidationResult.Rejected, said)
            assertEquals(tool, (stepped(tool, arg, v, said, step = null) as IntentValidationResult.Rejected).missingValueOf, said)
        }
        // The AC alone grounds the temperature only for the leg's step (it read "thanda" as the temperature).
        assertTrue(stepped("set_hvac_temperature", "temperature", 21.0, "AC thoda thanda karo", step = 21.0) is IntentValidationResult.Accepted)
        assertTrue(stepped("set_hvac_temperature", "temperature", 21.0, "AC thoda thanda karo", step = null) is IntentValidationResult.Rejected)
        // A step never grounds a sentence with a number or with no direction word.
        assertTrue(stepped("set_audio_volume", "level", 30.0, "volume 5 kam kar do", step = 30.0) is IntentValidationResult.Rejected)
        assertTrue(stepped("set_audio_volume", "level", 30.0, "volume kar do", step = 30.0) is IntentValidationResult.Rejected)
        // Negations and questions keep ADR-126's refusal, step or not.
        assertTrue(stepped("set_audio_volume", "level", 30.0, "awaz kam mat karo", step = 30.0) is IntentValidationResult.Rejected)
        assertTrue(stepped("set_fan_speed", "speed", 4.0, "is the fan faster?", step = 4.0) is IntentValidationResult.Rejected)
    }

    @Test
    fun `only a missing number names the tool for the what-number question`() {
        fun missing(tool: String, arg: String, value: Value, said: String) =
            (validator.validate(intent(tool, mapOf(arg to value), rawUtterance = said)) as IntentValidationResult.Rejected).missingValueOf
        assertEquals("set_fan_speed", missing("set_fan_speed", "speed", Value.NumberValue(3.0), "fan speed kar do"))
        assertEquals("set_fan_speed", missing("set_fan_speed", "speed", Value.NumberValue(5.0), "fan 3 kar do"))
        assertEquals("set_hvac_temperature", missing("set_hvac_temperature", "temperature", Value.NumberValue(22.0), "set the temperature"))
        // "make it 5" decoded as the fan: nobody named the fan, so the reply must not (guardian F11).
        assertEquals(null, missing("set_fan_speed", "speed", Value.NumberValue(3.0), "make it 5"))
        // A negation, a question or a device nobody named is not a missing number.
        assertEquals(null, missing("set_fan_speed", "speed", Value.NumberValue(0.0), "fan band mat karo"))
        assertEquals(null, missing("set_fan_speed", "speed", Value.NumberValue(0.0), "is the fan off?"))
        assertEquals(null, missing("set_hvac_temperature", "temperature", Value.NumberValue(20.0), "make it warmer"))
    }

    /** ADR-127 (guardian B2): the model path executes a typed decode at once too. */
    @Test
    fun `do before a number and a dot opening one never license a value`() {
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan do 3 kar do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "پنکھا دو 3 کر دو")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan do, 3")
        assertValueRefused("set_audio_volume", "level", 5.0, "volume .5")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan -.5")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan kar do 3")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan 3 kar do")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.5, "temperature 22.5 kar do")
        // Re-audit: invisible characters, other glued punctuation, and the mirror of "fan do, 3".
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan .\u200B5")
        assertValueRefused("set_audio_volume", "level", 10.0, "volume +\u200B10")
        assertValueRefused("set_audio_volume", "level", 10.0, "volume -\u200B10")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan ,5")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan ؛5")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan 3, do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "فین 3۔ دو")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan 3, please")
    }

    @Test
    fun `a number word beside a digit, or two number words, is not one number`() {
        assertValueRefused("set_audio_volume", "level", 7.0, "volume nau 7")
        assertValueRefused("set_audio_volume", "level", 7.0, "volume che saat")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan ek 3")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan nau 3")
        assertValueRefused("set_audio_volume", "level", 2.0, "volume do sau")
        assertValueRefused("set_audio_volume", "level", 100.0, "volume do sau")
        assertValueAccepted("set_audio_volume", "level", 15.0, "volume 15 do")
    }

    /** Third audit: every row here was read from the source only, so it is pinned by running it. */
    @Test
    fun `a choice between two numbers never licenses a value, however it is written`() {
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan do ya 3")
        assertValueRefused("set_fan_speed", "speed", 7.0, "fan nau ya 7")
        assertValueRefused("set_audio_volume", "level", 3.0, "volume ek ya 3")
        assertValueRefused("set_fan_speed", "speed", 1.0, "fan ek ya do")
        assertValueRefused("set_fan_speed", "speed", 2.0, "fan do ya ek")
        assertValueRefused("set_fan_speed", "speed", 3.0, "پنکھا دو یا 3")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan 3... do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan 3,, do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan 3, do;")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan do 3 on")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan ٫5")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan ．5")
        assertValueRefused("set_audio_volume", "level", 10.0, "volume +\u00A010")
    }

    @Test
    fun `the ordinary ways of saying a number stay commands`() {
        assertValueAccepted("set_audio_volume", "level", 100.0, "volume ek sau")
        assertValueAccepted("set_audio_volume", "level", 100.0, "آواز ایک سو کر دو")
        assertValueAccepted("set_audio_volume", "level", 100.0, "volume ko ek sau")
        assertValueAccepted("set_audio_volume", "level", 100.0, "volume 1 sau")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "فین سپیڈ ٹو 3")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan kr do 3")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.0, "please do 22 on the AC")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.0, "just do 22 on the AC")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan:3")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.0, "AC,22")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "پنکھا،3 کر دو")
        // ADR-125's unfolded rows, unchanged.
        assertValueAccepted("set_fan_speed", "speed", 2.0, "fan do")
        assertValueAccepted("set_fan_speed", "speed", 2.0, "پنکھے کی رفتار دو")
        assertValueRefused("set_fan_speed", "speed", 5.0, "fan do")
        assertValueRefused("set_fan_speed", "speed", 3.0, "پنکھے کی رفتار دو")
    }

    /** The first version of the do-before-number rule refused all of these (re-audit). */
    @Test
    fun `do as a verb before a number stays a command`() {
        for (said in listOf(
            "fan de do 3", "پنکھا دے دو 3", "fan bana do 3", "fan badal do 3", "پنکھا بنا دو 3", "fan kar do 3",
            "do 3 on the fan", "can you do 3 on the fan", "fan 3 de do",
        )) {
            assertValueAccepted("set_fan_speed", "speed", 3.0, said)
        }
        assertValueAccepted("set_audio_volume", "level", 30.0, "awaz de do 30")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.0, "let's do 22 on the AC")
    }

    @Test
    fun `the refusal says which kind of no-change it is`() {
        fun form(said: String) =
            (validator.validate(intent("set_fan_speed", mapOf("speed" to Value.NumberValue(0.0)), rawUtterance = said)) as IntentValidationResult.Rejected).noChangeAsked
        assertEquals(NoChangeForm.QUESTION, form("is the fan off?"))
        assertEquals(NoChangeForm.QUESTION, form("how can I turn the fan off"))
        assertEquals(NoChangeForm.NOT_NOW, form("fan band mat karo"))
        assertEquals(NoChangeForm.NOT_NOW, form("agar garmi ho to fan off kar do"))
        assertEquals(NoChangeForm.NOT_NOW, form("fan off in 5 min"))
        assertEquals(null, form("fan speed kar do"))
    }

    private fun assertWriteRefused(said: String) {
        assertValueRefused("set_fan_speed", "speed", 0.0, said)
        val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(false)), rawUtterance = said))
        assertEquals(IntentState.AMBIGUOUS, (power as? IntentValidationResult.Rejected)?.intent?.state, "power: '$said': $power")
    }

    @Test
    fun `a negated sentence never writes, in any register and for the power tool too`() {
        for (said in listOf(
            "fan band mat karo", "AC band mat karo", "پنکھا بند نہ کرو", "اے سی بند مت کرو", "اے سی بند نہیں کرنا",
            "don't turn the fan off", "do not turn off the ac", "never switch the ac off", "fan off nahi karna",
        )) {
            assertWriteRefused(said)
        }
    }

    @Test
    fun `a question never writes, in any register and for the power tool too`() {
        for (said in listOf(
            "is the fan off?", "is the ac off", "was the fan off", "what is the fan speed off", "fan off hai kya",
            "kya AC band hai", "کیا اے سی بند ہے", "اے سی بند ہے؟", "AC band？",
        )) {
            assertWriteRefused(said)
        }
    }

    @Test
    fun `a polite request is a command, not a question`() {
        assertValueAccepted("set_fan_speed", "speed", 3.0, "can you set the fan to 3?")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "could you set the fan to 3")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "kya aap fan 3 kar sakte hain")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "کیا آپ پنکھا 3 کر سکتے ہیں؟")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "please set the fan to 3")
        // The tag "na" and the word "is" inside a statement do not refuse a plain command.
        val tag = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(false)), rawUtterance = "AC band kar do na"))
        assertTrue(tag is IntentValidationResult.Accepted, "$tag")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "it is hot, set the fan to 3")
    }

    @Test
    fun `a delayed or repeated action never writes now`() {
        for (said in listOf(
            "fan 5 minute baad band kar do", "volume 2 baar check karo", "turn the fan off after 5 minutes",
            "پنکھا 5 منٹ بعد بند کر دو", "fan off later", "اے سی دو گھنٹے بعد بند کر دو",
        )) {
            assertValueRefused("set_fan_speed", "speed", 5.0, said)
        }
        val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(false)), rawUtterance = "AC thori der baad band kar do"))
        assertTrue(power is IntentValidationResult.Rejected, "$power")
    }

    @Test
    fun `a modal excuses only a yes-no question, never what, how or why (guardian F1)`() {
        for (said in listOf("how can I set the fan to 3?", "why can't I set the fan to 3", "fan 3 kaise kar sakte hain")) {
            assertValueRefused("set_fan_speed", "speed", 3.0, said)
        }
    }

    @Test
    fun `Roman na and Urdu nah negate before a verb and are only a tag at the end (guardian F2)`() {
        assertWriteRefused("AC band na karo")
        assertWriteRefused("fan off na karna")
        assertWriteRefused("پنکھا بند نہ کرو")
        val tagged = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(false)), rawUtterance = "اے سی بند کر دو نہ"))
        assertTrue(tagged is IntentValidationResult.Accepted, "$tagged")
        // A contraction reaches the guard as "... t".
        assertWriteRefused("the fan shouldn't be off")
        assertWriteRefused("why can't I turn the fan off")
    }

    @Test
    fun `a condition never writes (guardian F7)`() {
        for (said in listOf("agar garmi ho to fan 3 kar do", "if it gets hot set the fan to 3", "اگر گرمی لگے تو پنکھا 3 کر دو", "fan 3 kar do unless it rains")) {
            assertValueRefused("set_fan_speed", "speed", 3.0, said)
        }
    }

    @Test
    fun `everyday openers and softeners stay commands (guardian F8)`() {
        assertValueAccepted("set_fan_speed", "speed", 3.0, "is fan ko 3 kar do")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "are yaar fan 3 kar do")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "ek baar fan 3 kar do")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "ایک بار پنکھا 3 کر دو")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "ek minute fan 3 kar do")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "کیا آپ پنکھا 3 کر دیں گے")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "kya aap fan 3 kar denge")
        // "no" or "nahi" opening a sentence answers the last question ("Set the fan to 5?").
        assertValueAccepted("set_fan_speed", "speed", 3.0, "nahi, fan 3 kar do")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "نہیں، پنکھا 3 کر دو")
        assertValueAccepted("set_fan_speed", "speed", 3.0, "no, fan 3")
        // ...but a real question still opens with the same words.
        assertValueRefused("set_fan_speed", "speed", 3.0, "is the fan at 3")
        assertValueRefused("set_fan_speed", "speed", 3.0, "are the fans at 3")
    }

    @Test
    fun `a time or count needs its number, and a bare unit is not one (guardian F6, F8)`() {
        assertValueRefused("set_fan_speed", "speed", 0.0, "turn the fan off in 5 min")
        assertValueRefused("set_fan_speed", "speed", 0.0, "fan off in 5 mins")
        assertValueRefused("set_fan_speed", "speed", 0.0, "fan band 10 sec mein")
        assertValueRefused("set_audio_volume", "level", 2.0, "volume 2 baar check karo")
        assertValueRefused("set_fan_speed", "speed", 0.0, "fan off thori der mein")
        assertValueAccepted("set_fan_speed", "speed", 1.0, "fan min")
    }

    @Test
    fun `more than one number, or a signed one, never licenses a value (guardian F6)`() {
        for (said in listOf("fan 3 ya 5", "fan 3, no 4", "volume 3 fan 5")) {
            assertValueRefused("set_fan_speed", "speed", 5.0, said)
        }
        assertValueRefused("set_audio_volume", "level", 10.0, "volume +10")
        assertValueRefused("set_fan_speed", "speed", 1.0, "fan -1")
        assertValueRefused("set_fan_speed", "speed", 1.0, "fan –1")
        assertValueRefused("set_audio_volume", "level", 10.0, "volume 10+")
        assertValueRefused("set_hvac_temperature", "temperature", 22.0, "temperature 22,5")
        // A hyphen between a word and a number is spelling, not a sign.
        assertValueAccepted("set_fan_speed", "speed", 3.0, "fan-3")
    }

    @Test
    fun `spoken decimals and hundreds read as one number (guardian F9)`() {
        assertValueAccepted("set_hvac_temperature", "temperature", 22.5, "temperature 22 point 5")
        assertValueRefused("set_hvac_temperature", "temperature", 22.0, "temperature 22 point 5")
        assertValueAccepted("set_hvac_temperature", "temperature", 22.5, "درجہ حرارت 22 اعشاریہ 5")
        assertValueAccepted("set_audio_volume", "level", 100.0, "volume 1 hundred")
        assertValueRefused("set_audio_volume", "level", 1.0, "volume 1 hundred")
    }

    @Test
    fun `an off word grounds exactly zero`() {
        assertValueAccepted("set_fan_speed", "speed", 0.0, "fan off kar do")
        assertValueAccepted("set_fan_speed", "speed", 0.0, "پنکھا بند کر دو")
        assertValueAccepted("set_audio_volume", "level", 0.0, "mute the volume")
        assertValueRefused("set_fan_speed", "speed", 3.0, "fan off kar do")
        assertValueRefused("set_audio_volume", "level", 40.0, "آواز بند کر دو")
    }

    @Test
    fun `the power tool takes no number, so the value rule does not touch it`() {
        for (said in listOf("turn on the ac", "اے سی بند کر دو", "AC laga do")) {
            val power = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(true)), rawUtterance = said))
            assertTrue(power is IntentValidationResult.Accepted, "$said: $power")
        }
    }

    @Test
    fun `unsupported domains are refused in Urdu script and Roman Urdu too`() {
        for (said in listOf("کھڑکی کھول دو", "batti jala do", "دروازہ بند کر دو")) {
            val result = write("set_audio_volume", "level", Value.NumberValue(20.0), said)
            assertEquals(IntentState.REJECTED, (result as IntentValidationResult.Rejected).intent.state, said)
        }
    }

    @Test
    fun `a substituted read is never gated by write grounding`() {
        val result = validator.validate(intent("get_hvac_state", rawUtterance = "کچھ ٹھنڈا کر دو"))
        assertTrue(result is IntentValidationResult.Accepted, "reads move nothing: $result")
    }

    @Test
    fun `model confidence is never consulted by validation (Part 9)`() {
        // An intent with absurdly low confidence still validates — confidence is advisory.
        val lowConfidence = intent("set_fan_speed", mapOf("speed" to Value.NumberValue(3.0)))
            .copy(confidence = 0.01f)
        assertTrue(validator.validate(lowConfidence) is IntentValidationResult.Accepted)
    }

    @Test
    fun `validator is deterministic under injected id and clock`() {
        val first = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted
        val second = validator.validate(
            intent("set_hvac_temperature", mapOf("temperature" to Value.NumberValue(22.0)))
        ) as IntentValidationResult.Accepted
        assertEquals(first.intent.intentId, second.intent.intentId)
        assertEquals(t0, second.toolCall.timestamp)
        // Distinct tool calls carry distinct toolCallIds from the injected generator.
        assertNotEquals(first.toolCall.toolCallId, second.toolCall.toolCallId)
    }

    @Test
    fun `ADR-162 - a climate power write needs the climate named, not only an on or off word`() {
        fun power(said: String) = validator.validate(intent("set_hvac_power", mapOf("power" to Value.BooleanValue(false)), rawUtterance = said))
        for (said in listOf("turn off the brakes", "brake band kar do", "گاڑی کی بریک بند کر دو", "switch off the engine", "turn it off", "isay band kar do")) {
            assertIs<IntentValidationResult.Rejected>(power(said), said)
        }
        for (said in listOf(
            "turn off the ac", "AC band kar do", "اے سی بند کر دو", "ہیٹر بند کر دو", "switch off the climate",
            "turn off the heater", "turn the cooling off", "ایئر کنڈیشنر بند کر دو",
        )) {
            assertIs<IntentValidationResult.Accepted>(power(said), said)
        }
    }

    @Test
    fun `ADR-162 - a range word inside a sum is not a value`() {
        fun fan(said: String) = validator.validate(intent("set_fan_speed", mapOf("speed" to Value.NumberValue(7.0)), rawUtterance = said))
        assertIs<IntentValidationResult.Rejected>(fan("set the fan to maximum plus ten"))
        assertIs<IntentValidationResult.Rejected>(fan("fan full plus 5 kar do"))
        assertIs<IntentValidationResult.Accepted>(fan("set the fan to maximum"))
        assertIs<IntentValidationResult.Accepted>(fan("fan full kar do"))
    }
}
