package com.aurocopilot.agent.conversation

import com.aurocopilot.agent.context.ContextAssembler
import com.aurocopilot.agent.respond.TurnResponder
import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.agent.slm.FakeSlmProvider
import com.aurocopilot.agent.slm.LocalModelProvider
import com.aurocopilot.agent.slm.PartialToken
import com.aurocopilot.agent.slm.StructuredGenerationParser
import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CommandOutcome
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleState
import com.aurocopilot.domain.VerificationState
import com.aurocopilot.domain.licensesSuccessClaim
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.AnalyticsQueryAnswer
import com.aurocopilot.tooling.AnalyticsQuerySource
import com.aurocopilot.tooling.CommandExecutor
import com.aurocopilot.tooling.CommandLifecycleTracker
import com.aurocopilot.tooling.CommandResult
import com.aurocopilot.tooling.GroupReadExecutor
import com.aurocopilot.tooling.ToolRegistry
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Sprint 12 L3 text-turn pipeline tests (ADR-025 D1): the orchestrator closes the frozen
 * chain (normalize → turn → assemble → model → validate → execute → verify → reply) with
 * the same fail-closed discipline as the voice leg — success wording ONLY from a licensing
 * record, terminal states mapped to the closed reply families, MODEL_FAILURE audited.
 */
class CommandTurnProcessorTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0
    private val clock = { now }

    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("processor-test-${idCounter++}".toByteArray())

    private val hvacCapability = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = "HVAC_TEMPERATURE_CONTROL",
        category = "HVAC",
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = ProtectionLevel.NORMAL,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = CapabilityDataType.FLOAT,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )
    private val audioCapability = hvacCapability.copy(
        id = "AUDIO_VOLUME_CONTROL",
        category = "AUDIO",
        dataType = CapabilityDataType.INT,
    )
    private val capabilities = listOf(hvacCapability, audioCapability)

    private val grantAll = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }
    private val denyAll = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    private fun harness(
        script: Map<String, String>,
        permissions: PermissionState = grantAll,
        caps: List<VehicleCapability> = capabilities,
        model: LocalModelProvider? = null,
        decodeProgress: ((turnId: UUID, partial: PartialToken) -> Unit)? = null,
        analytics: AnalyticsTurnLeg? = null,
        analyticsSource: AnalyticsQuerySource? = null,
        turnObserver: ((CommandTurnOutcome, TurnChannel) -> Unit)? = null,
    ): Harness {
        val adapter = MapVehicleAdapter(caps, ids = ::nextId, clock = clock)
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val manager = ConversationManager(idGenerator = ::nextId, clock = clock)
        val registry = CapabilityRegistry().apply { refresh(caps) }
        val toolRegistry = ToolRegistry()
        val parser = StructuredGenerationParser(toolRegistry, ::nextId, clock)
        val executor = CommandExecutor(
            adapter = adapter,
            capabilityRegistry = registry,
            permissionState = permissions,
            lifecycle = CommandLifecycleTracker(clock = clock, audit = audit),
            idGenerator = ::nextId,
            clock = clock,
            audit = audit,
            analytics = analyticsSource,
        )
        val assembler = ContextAssembler(
            adapter = adapter,
            capabilityRegistry = registry,
            conversationManager = manager,
            clock = clock,
        )
        val groupRead = GroupReadExecutor(
            commandExecutor = executor,
            capabilityRegistry = registry,
            idGenerator = ::nextId,
            clock = clock,
        )
        val processor = CommandTurnProcessor(
            conversationManager = manager,
            assembler = assembler,
            model = model ?: FakeSlmProvider(script = script, idGenerator = ::nextId, clock = clock, audit = audit),
            parser = parser,
            executor = executor,
            responder = TurnResponder(),
            toolRegistry = toolRegistry,
            groupRead = groupRead,
            audit = audit,
            decodeProgress = decodeProgress,
            analytics = analytics,
            turnObserver = turnObserver,
        )
        return Harness(adapter, manager, processor, audit)
    }

    private class Harness(
        val adapter: MapVehicleAdapter,
        val manager: ConversationManager,
        val processor: CommandTurnProcessor,
        val audit: InMemoryBoundedAuditLog,
    )

    private val script = mapOf(
        // Each envelope is ONE raw string (no concatenation): a split literal is where a
        // quote silently lands in the wrong fragment and the JSON turns malformed.
        "set the temperature to 22" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.97,"language":"EN","arguments":{"temperature":22.0}}""",
        "temperature 22 pe set kar do" to
            """{"intent":"set_hvac_temperature","requestedTool":"set_hvac_temperature","target":"HVAC","confidence":0.93,"language":"ROMAN_UR","arguments":{"temperature":22.0}}""",
        "what is the hvac state" to
            """{"intent":"get_hvac_state","requestedTool":"get_hvac_state","target":"HVAC","confidence":0.98,"language":"EN","arguments":{}}""",
        "turn on the interior lights" to FakeSlmProvider.UNKNOWN_TOOL_OUTPUT,
        "set the temperature to 99" to FakeSlmProvider.OUT_OF_RANGE_OUTPUT,
        "make it comfortable" to
            """{"intent":"clarify","requestedTool":null,"target":"","confidence":0.6,"language":"EN","ambiguityState":"NEEDS_CLARIFICATION","arguments":{}}""",
        // ACR-N1: the model routes an analytics question through the ninth tool...
        "what was my average speed" to
            """{"intent":"query_vehicle_analytics","requestedTool":"query_vehicle_analytics","target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{"kind":"AVERAGE_SPEED"}}""",
        // ADR-087 D3: what the bound model ACTUALLY did on set 5 — an analytics question
        // decoded to a group read.
        "what was my average speed on the last trip" to
            """{"intent":"get_vehicle_state","requestedTool":"get_vehicle_state","target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{}}""",
        // ...and with a kind outside the closed twelve, which L5 must reject, never coerce.
        "what did fuel cost me" to
            """{"intent":"query_vehicle_analytics","requestedTool":"query_vehicle_analytics","target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{"kind":"FUEL_COST"}}""",
        // ADR-126: a question and a negation the model decoded as a write.
        "what did fan 3 mean" to
            """{"intent":"set_fan_speed","requestedTool":"set_fan_speed","target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":3.0}}""",
        "fan 3 mat karo" to
            """{"intent":"set_fan_speed","requestedTool":"set_fan_speed","target":"HVAC","confidence":0.9,"language":"EN","arguments":{"speed":3.0}}""",
        // ADR-123: the same two shapes with a NUMBER in them, which the pre-model route declines, so
        // the post-model exits (ADR-087 D3's redirect, the L5 rejection fallback) stay under test.
        "what was my average speed on trip 2" to
            """{"intent":"get_vehicle_state","requestedTool":"get_vehicle_state","target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{}}""",
        "what did fuel cost me on 2 trips" to
            """{"intent":"query_vehicle_analytics","requestedTool":"query_vehicle_analytics","target":"VEHICLE","confidence":0.9,"language":"EN","arguments":{"kind":"FUEL_COST"}}""",
    )

    // ------------------------------------------------------------- verified path

    @Test
    fun `verified command speaks success wording from the licensing record and completes the turn`() {
        val h = harness(script)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "set the temperature to 22", Language.EN)

        val verified = assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(licensesSuccessClaim(verified.record), "success wording requires a licensing record")
        assertEquals(VerificationState.MATCHED, verified.record.state)
        // ADR-133: this harness starts at 22, so the state holds and nothing moved.
        assertTrue(verified.alreadyAtTarget)
        assertTrue(outcome.response.text.startsWith("No change needed — "), "EN no-change prefix")
        assertEquals(Language.EN, outcome.response.language)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"))
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted, "turn must complete")
    }

    @Test
    fun `register channel flows through - roman urdu command is answered in roman urdu`() {
        val h = harness(script)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "temperature 22 pe set kar do", Language.ROMAN_UR)

        assertIs<CommandResult.Verified>(outcome.result)
        assertEquals(Language.ROMAN_UR, outcome.response.language)
        assertTrue(outcome.response.text.startsWith("Tabdeeli ki zaroorat nahi — "))
    }

    // ------------------------------ register resolution, second arm (ADR-050 D8)

    @Test
    fun `a typed turn with no caller language is answered in the register the model decoded`() {
        val h = harness(script)
        val session = h.processor.openSession()

        // EXACTLY the shell's text call: `process(sessionId, text)`, no language argument at
        // all. Before ADR-050 D8 this answered in EN however the turn was typed, because the
        // signal the decoder had already produced (`Intent.language`) was dropped between the
        // decode and the first responder that needed it. This is that defect's pin.
        val outcome = h.processor.process(session, "temperature 22 pe set kar do")

        assertIs<CommandResult.Verified>(outcome.result)
        assertEquals(
            Language.ROMAN_UR,
            outcome.response.language,
            "the decoded Intent.language must ride the reply when the caller supplied none",
        )
        assertTrue(outcome.response.text.startsWith("Tabdeeli ki zaroorat nahi — "), outcome.response.text)
    }

    @Test
    fun `the caller's register still wins over the decoded one`() {
        val h = harness(script)
        val session = h.processor.openSession()

        // The second arm is a FALLBACK, not a new precedence: the envelope below decodes to
        // ROMAN_UR, and a caller that says EN (a voice turn's LangID) must still get EN. This
        // is the half a `intent.language ?: language` implementation would get wrong.
        val outcome = h.processor.process(session, "temperature 22 pe set kar do", Language.EN)

        assertEquals(
            Language.EN,
            outcome.response.language,
            "the caller's register must not be overridden by the decoded intent's",
        )
    }

    @Test
    fun `a rejected decode's language is NOT adopted - the reply falls back to english`() {
        val h = harness(script, model = languageBearingRejectedModel(Language.ROMAN_UR))
        val session = h.processor.openSession()

        val outcome = h.processor.process(session, "temperature 22 pe set kar do")

        assertNull(outcome.result, "a rejected intent never executes")
        assertEquals(
            Language.EN,
            outcome.response.language,
            "a REJECTED decode's language is filler and must never ride the reply (ADR-020 D1)",
        )
        assertEquals("That isn't something I can do yet.", outcome.response.text)
    }

    /**
     * The shape ADR-050 D8's gate defends against: a decode whose state is one the register
     * must NOT be read from, carrying a NON-English [language].
     *
     * **The current decoder cannot emit this shape, and that is why it needs pinning.**
     * `SlmOutputDecoder.rejectedIntent` hardcodes `language = Language.EN` as the "inert filler
     * on a terminal REJECTED intent", so today a rejected decode's language is EN and dropping
     * the gate would change nothing observable — a defence that would arrive silently. But the
     * port's own contract ([LocalModelProvider.generate]: "PARSED … or REJECTED") says nothing
     * about the filler's VALUE, so a provider whose filler is a real register, or a future
     * decoder that stops filling at all, would hand a rejected utterance an Urdu reply with no
     * test to notice. The port is the boundary the gate is written against, so the port is where
     * the assertion is made.
     */
    private fun languageBearingRejectedModel(language: Language): LocalModelProvider =
        object : LocalModelProvider by FakeSlmProvider(
            script = emptyMap(),
            idGenerator = ::nextId,
            clock = clock,
        ) {
            override fun generate(prompt: ContextPack): Intent = Intent(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                intentId = nextId(),
                turnId = prompt.turnId,
                userRequestId = nextId(),
                intent = "set_hvac_temperature",
                target = "HVAC",
                entities = emptyMap(),
                arguments = emptyMap(),
                contextRequirements = emptyList(),
                requestedTool = null,
                confidence = 0.0f,
                ambiguityState = AmbiguityState.RESOLVED,
                responseMode = ResponseMode.CONFIRM_RESULT,
                rawUtterance = "temperature 22 pe set kar do",
                language = language,
                state = IntentState.REJECTED,
                timestamp = clock(),
            )
        }

    @Test
    fun `read request binds through the group executor and never mints a command`() {
        val h = harness(script)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "what is the hvac state", Language.EN)

        // Frozen catalog read tools carry GROUP capability specifiers (spec §3.1, Tool.kt),
        // so the read expands through the ADR-023 D1 group binding — no single command/result.
        assertNull(outcome.result, "a group read never produces a single-command result")
        val group = assertNotNull(outcome.groupRead, "read tools resolve to the group outcome")
        val temperature = group.firstOrNull { it.capabilityId == "HVAC_TEMPERATURE_CONTROL" }
        assertEquals(22.0, assertIs<Value.NumberValue>(temperature?.observed).v)
        assertTrue(outcome.response.text.startsWith("Currently — "), outcome.response.text)
    }

    // ------------------------------------------------------------- rejection families

    @Test
    fun `catalog miss is refused before L5 and answered with the unsupported family`() {
        val h = harness(script)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "turn on the interior lights", Language.EN)

        assertNull(outcome.result, "a rejected intent never executes")
        assertEquals("That isn't something I can do yet.", outcome.response.text)
        assertEquals(Value.NumberValue(22.0), h.adapter.getProperty("HVAC_TEMPERATURE_CONTROL"), "vehicle untouched")
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    @Test
    fun `out of range arguments are refused with the not-understood family`() {
        val h = harness(script)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "set the temperature to 99", Language.EN)

        assertNull(outcome.result)
        assertEquals(
            "Sorry, I didn't understand that. Could you rephrase it?",
            outcome.response.text,
        )
    }

    @Test
    fun `needs-clarification never reaches L5 and is answered with the clarification family`() {
        val h = harness(script)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "make it comfortable", Language.EN)

        assertNull(outcome.result)
        assertEquals(
            "Could you please tell me more clearly what you'd like me to do?",
            outcome.response.text,
        )
    }

    // ------------------------------------------------------------- denial / failure

    @Test
    fun `permission denial maps to the denial family and audits the event`() {
        // The mock's NORMAL capabilities are held under this test's permission state (spec §4 as
        // amended by ADR-095), so promote one to DANGEROUS, like the demo's scenario 8.
        val dangerous = capabilities.map {
            if (it.id == "HVAC_TEMPERATURE_CONTROL") {
                it.copy(protectionLevel = ProtectionLevel.DANGEROUS)
            } else {
                it
            }
        }
        val h = harness(script, permissions = denyAll, caps = dangerous)
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "set the temperature to 22", Language.EN)

        val denied = assertIs<CommandResult.Denied>(outcome.result)
        assertEquals(ErrorType.PERMISSION_ERROR, denied.decision.denyReason)
        // ADR-131: a classified refusal of a named control says what was refused and that nothing changed.
        assertEquals("This app isn't permitted to control climate on this car, so nothing was changed.", outcome.response.text)
        assertTrue(h.audit.events().any { it.type == SecurityEventType.PERMISSION_DENIAL })
    }

    @Test
    fun `model failure falls back to not-understood and audits MODEL_FAILURE`() {
        // Empty script: FakeSlmProvider raises (never guesses).
        val h = harness(script = emptyMap())
        val session = h.processor.openSession()
        val outcome = h.processor.process(session, "set the temperature to 22", Language.EN)

        assertNull(outcome.result)
        assertEquals(
            "Sorry, I didn't understand that. Could you rephrase it?",
            outcome.response.text,
        )
        assertTrue(h.audit.events().any { it.type == SecurityEventType.MODEL_FAILURE })
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted, "no leaked open turn")
    }

    @Test
    fun `blank utterance is refused`() {
        val h = harness(script)
        val session = h.processor.openSession()
        assertFailsWith<IllegalArgumentException> { h.processor.process(session, "   ") }
    }

    // ------------------------------------------------------------- streaming leg (rung 26)

    @Test
    fun `interrupting the streaming leg cancels upstream, closes the turn lifecycle, and rethrows`() {
        var emitted = 0
        val streamingModel =
            object : LocalModelProvider by FakeSlmProvider(script = script, idGenerator = ::nextId, clock = clock) {
                override fun streamGenerate(prompt: ContextPack): Flow<PartialToken> = flow {
                    repeat(1_000_000) { i ->
                        emitted += 1
                        emit(PartialToken(token = "d$i", index = i, isFinal = false))
                    }
                }
            }
        val firstTokens = CountDownLatch(4)
        var seenTurnId: UUID? = null
        val h = harness(
            script,
            model = streamingModel,
            decodeProgress = { turnId, _ ->
                seenTurnId = turnId
                firstTokens.countDown()
            },
        )
        val session = h.processor.openSession()

        var captured: Throwable? = null
        val worker = Thread {
            try {
                h.processor.process(session, "set the temperature to 22", Language.EN)
            } catch (t: Throwable) {
                captured = t
            }
        }
        worker.start()
        assertTrue(firstTokens.await(5, TimeUnit.SECONDS), "the stream never produced partials")
        worker.interrupt()
        worker.join(5_000)
        assertTrue(!worker.isAlive, "the worker hung — the interrupt bridge never reached the collect")

        val cancellation = assertIs<CancellationException>(captured)
        assertTrue("interrupted" in (cancellation.message ?: ""), cancellation.message)
        assertTrue(emitted < 1_000_000, "upstream must stop — a cancelled collect cannot keep the engine decoding")
        assertTrue(
            h.manager.turn(assertNotNull(seenTurnId))!!.isCompleted,
            "an abandoned turn still closes its lifecycle (no open §10 turn leaks)",
        )
    }

    // ------------------------------- the analytics turn leg (ADR-070 ACR-A/ACR-E)

    /**
     * A leg that owns exactly one utterance and hands back a fixed answer. Deliberately a
     * dumb stub: what is under test is the SPINE's handling of the seam (does it run
     * first, does it bypass the model, does a fault degrade safely), not the narrator —
     * that has its own suite in `:agent-analytics`.
     */
    private class StubAnalyticsLeg(
        private val owns: Set<String>,
        private val answer: AnalyticsTurnAnswer? = null,
        private val fault: RuntimeException? = null,
    ) : AnalyticsTurnLeg {
        var calls = 0

        override fun answer(utterance: String, language: Language?): AnalyticsTurnAnswer? {
            calls++
            fault?.let { throw it }
            if (utterance.lowercase() !in owns) return null
            return answer ?: AnalyticsTurnAnswer(
                text = "Your last trip was 18.4 km.",
                queryKind = "LAST_TRIP",
                grounded = true,
                facts = listOf(
                    AnalyticsFact("trip.distanceKm", AnalyticsValue.Number(18.4), "km", AnalyticsFactProvenance.HISTORICAL),
                ),
                language = language ?: Language.EN,
            )
        }
    }

    @Test
    fun `an analytics question is answered by the leg before the model (ADR-123)`() {
        val leg = StubAnalyticsLeg(owns = setOf("how was my last trip"))
        val h = harness(script, analytics = leg)
        val outcome = h.processor.process(h.processor.openSession(), "how was my last trip", Language.EN)

        assertEquals("LAST_TRIP", assertNotNull(outcome.analytics).queryKind)
        assertEquals(1, leg.calls)
        // No decode ran: the turn never had an intent attached, and no model failure was audited.
        assertNull(h.manager.turn(outcome.turnId)!!.intentId, "the model must not be consulted")
        assertTrue(h.audit.events().none { it.type == SecurityEventType.MODEL_FAILURE })
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    @Test
    fun `an utterance with a number or a command verb is never offered to the leg before the model (ADR-123)`() {
        // The leg here would claim every one of them; the shape gate must keep them on the chain.
        val said = listOf("set the temperature to 22", "temperature 22 pe set kar do")
        val leg = StubAnalyticsLeg(owns = said.toSet())
        val h = harness(script, analytics = leg)
        for (utterance in said) {
            val outcome = h.processor.process(h.processor.openSession(), utterance, Language.EN)
            assertIs<CommandResult.Verified>(outcome.result, utterance)
            assertNull(outcome.analytics, utterance)
        }
        assertEquals(0, leg.calls, "a command is never offered to the leg")
    }

    @Test
    fun `the pre-model shape gate - questions pass, commands in every register do not (ADR-123)`() {
        listOf(
            "what was my average speed on the last trip",
            "pichle safar ka average speed kya tha",
            "why was my score lower",
            "آخری سفر کیسا تھا؟",
            "میری اوسط رفتار کیا تھی",
            "how is my car",
            // Guardian re-audit (informational): important questions the verb list had closed.
            "میرا اسکور کیوں کم ہوا",
            "score kam kyun hua",
            "show my speed trend",
        ).forEach { assertTrue(CommandTurnProcessor.isAnalyticsQuestionShape(it), it) }
        listOf(
            // The case the gate exists for: the matcher reads "رفتار" as a speed question.
            "پنکھے کی رفتار تین کر دے",
            "پنکھے کی رفتار 3 کر دے",
            "fan speed 4 kar do",
            "volume barha do",
            "temperature kam karo",
            "turn it up",
            "switch off the climate",
            "اے سی بند کرو",
            "اے سی آن کریں",
            "what was my average speed on trip 2",
            // Guardian B1 (ADR-123 follow-up): fan commands with no digit and a verb form no list
            // held. A control NOUN now closes the gate, whatever the verb.
            "پنکھے کی رفتار بڑھائیں",
            "پنکھے کی رفتار بڑھا دیں",
            "پنکھے کی رفتار بڑھا دے",
            "پنکھے کی اسپیڈ بڑھائیں",
            "پنکھے کی رفتار دو",
            "pankhe ki raftar barha dein",
            "pankhe ki raftar barhaein",
            "pankhe ki raftar badha do",
            "pankha tez karo",
            "آواز بڑھائیں",
            "awaz thori barhaein",
            "ٹمپریچر کم کیجیے",
            "درجہ حرارت بڑھائیں",
            "heater chalaein",
            // Guardian re-audit: commands that avoided every word list. They carry no question word,
            // and since the gate now requires one, no list has to anticipate them.
            "hawa ki raftar halki rakhein",
            "ہوا کی رفتار ہلکی رکھیں",
            "ہوا کی رفتار تھوڑی اوپر",
            "فن کی رفتار ہلکی رکھیں",
            "اےسی کی رفتار ہلکی رکھیں",
            "gaari thandi rakho",
            "meri gaadi thandi rakho",
            "aaj gaari thandi rakhna",
            "آج گاڑی ٹھنڈی رکھو",
            // A question word does not reopen the gate for a command that names what it controls.
            "kya fan tez kar sakte ho",
            "what if you set the temperature",
            // Guardian third pass: the polite request form, with the target in unlisted words. The
            // modal ("can / سکتے / sakte") marks a request to act, whatever the target is called.
            "کیا آپ ہوا کی اسپیڈ کم کر سکتے ہیں",
            "kya aap hava ki raftar kam kar sakte hain",
            "کیا ایئر کنڈیشنر کی رفتار کم ہو سکتی ہے",
            "kya a.c. ki raftar kam ho sakti hai",
            "could you slow the air speed please",
            "ذرا ہوا کی اسپیڈ کیا ہے",
            // Informational (DESIGN CLARIFICATION): a comfort complaint is not a distance question.
            "it is too cold today",
            // Guardian fourth pass: rare synonyms in a future-tense question.
            "کیا بلوئر کی رفتار کم ہو جائے گی",
            "کیا ہوا کے بہاؤ کی رفتار کم ہو جائے گی",
        ).forEach { assertFalse(CommandTurnProcessor.isAnalyticsQuestionShape(it), it) }
    }

    @Test
    fun `an analytics turn the decode refused is answered by the leg (ACR-N1 fallback)`() {
        // ADR-123: a NUMBER keeps this off the pre-model route, so the turn still runs the model,
        // which has no entry for it, lands at the REFUSAL-closed exit, and the matcher answers there.
        val leg = StubAnalyticsLeg(owns = setOf("how was trip 2"))
        val h = harness(script, analytics = leg)
        val session = h.processor.openSession()

        val outcome = h.processor.process(session, "how was trip 2", Language.EN)

        assertEquals(1, leg.calls)
        val answer = assertNotNull(outcome.analytics)
        assertEquals("LAST_TRIP", answer.queryKind)
        assertNull(outcome.result, "an analytics read runs no vehicle command")
        assertNull(outcome.groupRead, "and no frozen read tool either")
        assertEquals(answer.text, outcome.response.text)
        assertEquals(Language.EN, outcome.response.language)
        assertEquals(ResponseMode.CONFIRM_RESULT, outcome.response.mode)
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted, "the turn lifecycle still closes")
    }

    @Test
    fun `the structured fact ledger rides the outcome, not just the prose`() {
        val h = harness(script, analytics = StubAnalyticsLeg(owns = setOf("how was my last trip")))
        val outcome = h.processor.process(h.processor.openSession(), "how was my last trip", Language.EN)

        val fact = assertNotNull(assertNotNull(outcome.analytics).facts.singleOrNull())
        assertEquals("trip.distanceKm", fact.key)
        assertEquals(AnalyticsFactProvenance.HISTORICAL, fact.provenance)
        assertEquals("km", fact.unit)
    }

    @Test
    fun `the reply keeps the register the leg answered in`() {
        val h = harness(script, analytics = StubAnalyticsLeg(owns = setOf("meri last trip kaisi thi")))
        val outcome = h.processor.process(h.processor.openSession(), "meri last trip kaisi thi", Language.ROMAN_UR)

        assertEquals(Language.ROMAN_UR, assertNotNull(outcome.analytics).language)
        assertEquals(Language.ROMAN_UR, outcome.response.language)
    }

    @Test
    fun `a vehicle-control turn still reaches the frozen catalog with a leg bound`() {
        // The leg DECLINES (owns = nothing): a control utterance is the one thing the real
        // leg's guard refuses, and this stub has no vocabulary of its own. What the spine
        // must guarantee is that a declining leg changes nothing about control traffic.
        val leg = StubAnalyticsLeg(owns = emptySet())
        val h = harness(script, analytics = leg)
        val outcome = h.processor.process(h.processor.openSession(), "set the temperature to 22", Language.EN)

        assertNull(outcome.analytics, "a control turn must not be answered as analytics")
        assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(licensesSuccessClaim(outcome.result.record))
        // Post-ACR-N1: a decode that SUCCEEDED never consults the leg at all (it used to be
        // consulted pre-model and decline). The leg is the fallback for refusals, so a clean
        // control turn reaching the frozen catalog touches nothing outside the chain.
        assertEquals(0, leg.calls, "a decodable turn must not consult the fallback leg")
    }

    @Test
    fun `an utterance the leg declines runs the ordinary chain unchanged`() {
        val h = harness(script, analytics = StubAnalyticsLeg(owns = emptySet()))
        val outcome = h.processor.process(h.processor.openSession(), "what is the hvac state", Language.EN)

        assertNull(outcome.analytics)
        assertNotNull(outcome.groupRead, "the frozen read path still runs")
        // ADR-113 (U1): the read names the capability as a driver says it, not by its id.
        assertTrue(outcome.response.text.contains("the temperature 22 °C"), outcome.response.text)
    }

    @Test
    fun `a leg fault at a post-model exit is audited and the turn keeps the chain's reply (ADR-123 guardian 4)`() {
        // The number keeps this off the pre-model route. The scripted model has no entry for it and
        // fails, which is the post-model exit where the leg is consulted, and it faults there.
        val h = harness(
            script,
            analytics = StubAnalyticsLeg(owns = emptySet(), fault = IllegalStateException("repository gone")),
        )
        val outcome = h.processor.process(h.processor.openSession(), "meri gareeb trip 2", Language.EN)
        assertTrue(h.audit.events().any { it.type == SecurityEventType.MODEL_FAILURE }, "the model was reached")
        assertEquals(1, h.audit.events().count { it.type == SecurityEventType.UNEXPECTED_GRAPH_TERMINATION })
        assertNull(outcome.analytics)
        assertNull(outcome.result)
        assertTrue(outcome.response.text.isNotBlank())
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    @Test
    fun `a leg fault is audited and the turn degrades to the ordinary chain`() {
        val h = harness(
            script,
            analytics = StubAnalyticsLeg(owns = emptySet(), fault = IllegalStateException("repository gone")),
        )
        // ADR-123: a question shape ("kaisi"), so the pre-model route asks the leg, which faults; it is
        // audited once and not asked again, and the turn runs the ordinary chain (unscripted on purpose).
        val said = "meri gareeb trip kaisi thi"
        assertTrue(CommandTurnProcessor.isAnalyticsQuestionShape(said), "this test must exercise the pre-route")
        val outcome = h.processor.process(h.processor.openSession(), said, Language.EN)
        assertEquals(
            1,
            h.audit.events().count { it.type == SecurityEventType.UNEXPECTED_GRAPH_TERMINATION },
            "a faulted leg is asked once per turn",
        )

        assertTrue(
            h.audit.events().any { it.type == SecurityEventType.UNEXPECTED_GRAPH_TERMINATION },
            "a pipeline-component fault must be audited, not silently swallowed",
        )
        assertTrue(
            h.audit.events().all { it.correlationId == outcome.turnId },
            "the audit event carries the turn id as its correlation (§22: no user text)",
        )
        assertNull(outcome.analytics)
        assertNull(outcome.result, "the degraded turn ran no command")
        assertTrue(outcome.response.text.isNotBlank())
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    // ------------------------------------------------- the ninth tool (ACR-N1)

    /** Records what the executor asked; answers with a fixed sentence per kind. */
    private class RecordingAnalyticsSource : AnalyticsQuerySource {
        val asked = mutableListOf<Pair<String, Language?>>()
        override fun answer(kind: String, language: Language?): AnalyticsQueryAnswer {
            asked += kind to language
            return AnalyticsQueryAnswer(kind, "Your average speed over the last trip was 42 km/h.")
        }
    }

    @Test
    fun `a model-selected analytics read is answered by the bound source without the live-read prefix`() {
        val source = RecordingAnalyticsSource()
        val h = harness(script, analyticsSource = source)
        val outcome = h.processor.process(h.processor.openSession(), "what was my average speed", Language.EN)

        assertEquals<List<Pair<String, Language?>>>(listOf("AVERAGE_SPEED" to Language.EN), source.asked)
        assertIs<CommandResult.ReadResult>(outcome.result)
        // The narrator's sentence verbatim: a last-trip figure is not a live value, so the read
        // family's "Currently —" prefix must not be put in front of it.
        assertEquals("Your average speed over the last trip was 42 km/h.", outcome.response.text)
        assertEquals(Language.EN, outcome.response.language)
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    @Test
    fun `a MIXED request is labelled MIXED on the tool path, as the narrator labels it`() {
        val h = harness(script, analyticsSource = RecordingAnalyticsSource())
        val outcome = h.processor.process(h.processor.openSession(), "what was my average speed", Language.MIXED)
        assertIs<CommandResult.ReadResult>(outcome.result)
        assertEquals(Language.MIXED, outcome.response.language)
    }

    @Test
    fun `the analytics read is policy-gated - a vehicle that grants nothing gets no answer from the source`() {
        val source = RecordingAnalyticsSource()
        val runtimeGranted = capabilities.map { it.copy(protectionLevel = ProtectionLevel.DANGEROUS) }
        val h = harness(script, permissions = denyAll, caps = runtimeGranted, analyticsSource = source)
        val outcome = h.processor.process(h.processor.openSession(), "what was my average speed", Language.EN)

        assertIs<CommandResult.Denied>(outcome.result)
        assertTrue(source.asked.isEmpty(), "a denied read must never reach the analytics source")
        assertTrue(h.audit.events().any { it.type == SecurityEventType.PERMISSION_DENIAL })
        assertTrue(!outcome.response.text.contains("42"), outcome.response.text)
    }

    @Test
    fun `an analytics decode with a kind outside the closed twelve is rejected and falls back to the leg`() {
        val source = RecordingAnalyticsSource()
        // ADR-123: the number keeps it off the pre-model route, so the model's bad kind is what L5 sees.
        val leg = StubAnalyticsLeg(owns = setOf("what did fuel cost me on 2 trips"))
        val h = harness(script, analytics = leg, analyticsSource = source)
        val outcome = h.processor.process(h.processor.openSession(), "what did fuel cost me on 2 trips", Language.EN)

        assertTrue(source.asked.isEmpty(), "an unknown kind is never coerced to a sibling and executed")
        assertNull(outcome.result)
        assertEquals(1, leg.calls, "the validator's rejection is the leg's fallback exit")
        assertEquals(assertNotNull(outcome.analytics).text, outcome.response.text)
    }

    @Test
    fun `a decoded group read whose words the leg owns is answered by the leg, not a state readout`() {
        // ADR-123: with a number in it this skips the pre-model route, so ADR-087 D3's redirect of the
        // decoded state read is what answers.
        val leg = StubAnalyticsLeg(owns = setOf("what was my average speed on trip 2"))
        val h = harness(script, analytics = leg)
        val outcome = h.processor.process(h.processor.openSession(), "what was my average speed on trip 2", Language.EN)

        assertEquals(1, leg.calls)
        assertNotNull(h.manager.turn(outcome.turnId)!!.intentId, "the model decoded this turn")
        assertEquals(assertNotNull(outcome.analytics).text, outcome.response.text)
        assertNull(outcome.groupRead, "the substituted state read must not run")
        assertNull(outcome.result)
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    @Test
    fun `a question decoded as a write keeps its read-only answer, and a negation does not reach the leg (ADR-126 guardian F4)`() {
        val leg = StubAnalyticsLeg(owns = setOf("what did fan 3 mean", "fan 3 mat karo"))
        val h = harness(script, analytics = leg)

        val question = h.processor.process(h.processor.openSession(), "what did fan 3 mean", Language.EN)
        assertEquals(assertNotNull(question.analytics).text, question.response.text)
        assertNull(question.result)
        assertEquals(1, leg.calls)

        val negated = h.processor.process(h.processor.openSession(), "fan 3 mat karo", Language.EN)
        assertNull(negated.analytics, "a negation asks nothing")
        assertNull(negated.result)
        assertEquals(1, leg.calls, "and is not offered to the leg")
        assertTrue(negated.response.text.startsWith("I didn't change anything"), negated.response.text)
    }

    @Test
    fun `who decided a turn is derived from the outcome, so it cannot disagree with it (ADR-127)`() {
        val base = CommandTurnOutcome(
            turnId = java.util.UUID.randomUUID(),
            response = com.aurocopilot.agent.respond.TurnResponse(text = "x", language = Language.EN, mode = ResponseMode.CONFIRM_RESULT),
            result = null,
        )
        assertEquals(TurnDecider.MODEL, base.decidedBy)
        assertEquals(TurnDecider.RULE_PARSER, base.copy(decidedAhead = TurnDecider.RULE_PARSER).decidedBy)
        assertEquals(TurnDecider.NICETY, base.copy(decidedAhead = TurnDecider.NICETY).decidedBy)
        assertEquals(TurnDecider.CONFIRMATION, base.copy(decidedAhead = TurnDecider.CONFIRMATION).decidedBy)
    }

    @Test
    fun `a decoded write is never redirected to the leg, whatever its words`() {
        val leg = StubAnalyticsLeg(owns = setOf("set the temperature to 22"))
        val h = harness(script, analytics = leg)
        val outcome = h.processor.process(h.processor.openSession(), "set the temperature to 22", Language.EN)

        assertIs<CommandResult.Verified>(outcome.result)
        assertNull(outcome.analytics)
        assertEquals(0, leg.calls, "a write never consults the leg")
    }

    @Test
    fun `a decoded group read the leg declines still runs the read`() {
        val leg = StubAnalyticsLeg(owns = emptySet())
        val h = harness(script, analytics = leg)
        val outcome = h.processor.process(h.processor.openSession(), "what is the hvac state", Language.EN)

        assertEquals(1, leg.calls, "the leg is asked about a read")
        assertNotNull(outcome.groupRead)
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    @Test
    fun `a model failure still gets the deterministic analytics answer`() {
        // ADR-123: a number keeps it on the chain, so the model is reached and fails.
        val leg = StubAnalyticsLeg(owns = setOf("how was trip 2"))
        val h = harness(script = emptyMap(), analytics = leg)
        val outcome = h.processor.process(h.processor.openSession(), "how was trip 2", Language.EN)

        assertTrue(h.audit.events().any { it.type == SecurityEventType.MODEL_FAILURE })
        assertEquals("LAST_TRIP", assertNotNull(outcome.analytics).queryKind)
        assertTrue(h.manager.turn(outcome.turnId)!!.isCompleted)
    }

    // ------------------------------------------------- the turn observer (ADR-089)

    @Test
    fun `the observer sees each completed turn with its channel and the tool it ran`() {
        val seen = mutableListOf<Triple<String?, TurnChannel, CommandResult?>>()
        val h = harness(script, turnObserver = { outcome, channel -> seen += Triple(outcome.toolName, channel, outcome.result) })
        val session = h.processor.openSession()
        h.processor.process(session, "set the temperature to 22", Language.EN)
        h.processor.process(session, "what is the hvac state", Language.EN, TurnChannel.VOICE)

        assertEquals("set_hvac_temperature", seen[0].first)
        assertEquals(TurnChannel.TEXT, seen[0].second)
        assertIs<CommandResult.Verified>(seen[0].third)
        assertEquals("get_hvac_state", seen[1].first)
        assertEquals(TurnChannel.VOICE, seen[1].second)
    }

    @Test
    fun `a throwing observer never breaks the driver's turn`() {
        val h = harness(script, turnObserver = { _, _ -> throw IllegalStateException("activity log broken") })
        val outcome = h.processor.process(h.processor.openSession(), "set the temperature to 22", Language.EN)
        assertIs<CommandResult.Verified>(outcome.result)
        assertTrue(outcome.response.text.startsWith("No change needed — "))
    }

    @Test
    fun `a turn that ran no tool carries no tool name`() {
        var toolName: String? = "unset"
        val h = harness(script, turnObserver = { outcome, _ -> toolName = outcome.toolName })
        h.processor.process(h.processor.openSession(), "turn on the interior lights", Language.EN)
        assertNull(toolName)
    }

    @Test
    fun `with no leg bound the processor behaves exactly as before`() {
        val h = harness(script, analytics = null)
        val outcome = h.processor.process(h.processor.openSession(), "what is the hvac state", Language.EN)
        assertNull(outcome.analytics)
        // ADR-113 (U1): the read names the capability as a driver says it, not by its id.
        assertTrue(outcome.response.text.contains("the temperature 22 °C"), outcome.response.text)
    }
}

/** Minimal map-backed adapter for :agent tests (mirrors the mock's write/read contract). */
private class MapVehicleAdapter(
    private val capabilities: List<VehicleCapability>,
    private val ids: () -> UUID,
    private val clock: () -> Instant,
) : VehicleAdapter {

    private val values: MutableMap<String, Value> = LinkedHashMap(
        mapOf("HVAC_TEMPERATURE_CONTROL" to Value.NumberValue(22.0), "AUDIO_VOLUME_CONTROL" to Value.NumberValue(20.0))
    )

    override fun getCapabilities(): List<VehicleCapability> = capabilities

    override fun getProperty(id: String): Value =
        values[id] ?: throw IllegalArgumentException("unknown property $id")

    override fun setProperty(id: String, value: Value): VehicleCommandResult {
        values[id] = value
        return VehicleCommandResult(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            commandId = ids(),
            correlationId = ids(),
            outcome = CommandOutcome.REPORTED_SUCCESS,
            reportedValue = value,
            errorRef = null,
            timestamp = clock(),
        )
    }

    override fun subscribeToProperty(id: String): Flow<Value> = flowOf()

    override val subscriptionErrors: MutableSharedFlow<VehicleError> = MutableSharedFlow()

    override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
        setProperty(cmd.capability, cmd.arguments.values.firstOrNull() ?: Value.NullValue)

    override fun getVehicleState(): Map<String, VehicleState> = values.mapValues { (id, value) ->
        VehicleState(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            propertyId = id,
            desired = null,
            current = value,
            reported = null,
            verified = null,
            consistent = true,
            freshness = clock(),
            status = StateStatus.FRESH,
        )
    }
}