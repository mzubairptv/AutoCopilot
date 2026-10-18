package com.aurocopilot.tooling

import com.aurocopilot.domain.AmbiguityState
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.ExecutionSemantics
import com.aurocopilot.domain.Intent
import com.aurocopilot.domain.IntentState
import com.aurocopilot.domain.Language
import com.aurocopilot.domain.ParameterType
import com.aurocopilot.domain.PermissionState
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.ResponseMode
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.ToolVerificationStrategy
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.safety.InMemoryBoundedAuditLog
import com.aurocopilot.safety.SecurityEventType
import com.aurocopilot.tooling.mock.MockSlmOutput
import com.aurocopilot.vehicleintegration.MockVehicleAdapter
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * ACR-N1 (the accepted ninth tool): `query_vehicle_analytics` — its catalog entry, the L5
 * validator's closed-kind enforcement, and the executor's analytics arm.
 *
 * The authorization tests are the ACR's "routes through the EXISTING policy → authorize path"
 * proof: the entry carries the `"*"` group specifier, which no registry entry is literally
 * named, so the arm authorizes over the registry's readable members with the unchanged
 * [com.aurocopilot.domain.PolicyEngine] — exactly how a `"*"` group read is authorized.
 */
class QueryVehicleAnalyticsToolTest {

    private val t0 = Instant.parse("2026-01-01T00:00:00Z")
    private var idCounter = 0
    private fun nextId(): UUID = UUID.nameUUIDFromBytes("analytics-tool-${idCounter++}".toByteArray())

    private val tool = MvpToolCatalog.QUERY_VEHICLE_ANALYTICS

    private val grantAll = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = true
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = true
    }
    private val grantNothing = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = false
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = false
    }

    /** Runtime-granted capabilities: the level at which a permission state can actually deny. */
    private val dangerous = MockVehicleAdapter.DEFAULT_CAPABILITIES.map { it.copy(protectionLevel = ProtectionLevel.DANGEROUS) }

    private class RecordingSource(private val failure: RuntimeException? = null) : AnalyticsQuerySource {
        val asked = mutableListOf<Pair<String, Language?>>()
        override fun answer(kind: String, language: Language?): AnalyticsQueryAnswer {
            asked += kind to language
            failure?.let { throw it }
            return AnalyticsQueryAnswer(kind, "answer for $kind")
        }
    }

    private fun executor(
        permissions: PermissionState = grantAll,
        caps: List<VehicleCapability> = MockVehicleAdapter.DEFAULT_CAPABILITIES,
        source: AnalyticsQuerySource? = RecordingSource(),
        audit: InMemoryBoundedAuditLog = InMemoryBoundedAuditLog(capacity = 64),
    ): CommandExecutor = CommandExecutor(
        adapter = MockVehicleAdapter(capabilities = caps, clock = { t0 }, idGenerator = ::nextId),
        capabilityRegistry = CapabilityRegistry().apply { refresh(caps) },
        permissionState = permissions,
        lifecycle = CommandLifecycleTracker(clock = { t0 }, audit = audit),
        idGenerator = ::nextId,
        clock = { t0 },
        audit = audit,
        analytics = source,
    )

    private fun call(kind: Value? = Value.StringValue("LAST_TRIP")): ToolCall = ToolCall(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        toolCallId = nextId(),
        intentId = nextId(),
        toolName = tool.name,
        boundArguments = kind?.let { mapOf("kind" to it) } ?: emptyMap(),
        requiredCapability = tool.capability,
        safetyClassification = tool.safetyClassification,
        timestamp = t0,
    )

    private fun intent(arguments: Map<String, Value>) = Intent(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        intentId = nextId(),
        turnId = nextId(),
        userRequestId = nextId(),
        intent = tool.name,
        target = "VEHICLE",
        entities = emptyMap(),
        arguments = arguments,
        contextRequirements = emptyList(),
        requestedTool = tool.name,
        confidence = MockSlmOutput.MOCK_CONFIDENCE,
        ambiguityState = AmbiguityState.RESOLVED,
        responseMode = ResponseMode.CONFIRM_RESULT,
        rawUtterance = "how far did i drive on my last trip",
        language = Language.EN,
        state = IntentState.PARSED,
        timestamp = t0,
    )

    // ---- the catalog entry ----

    @Test
    fun `the entry is one read-only GET with one required closed kind of twelve members`() {
        assertEquals(SafetyClassification.READ_ONLY, tool.safetyClassification)
        assertEquals(ExecutionSemantics.GET_PROPERTY, tool.execution)
        assertEquals(ToolVerificationStrategy.NONE, tool.verification.strategy)
        assertEquals("*", tool.capability)
        val kind = tool.schema.parameters.getValue("kind")
        assertEquals(setOf("kind"), tool.schema.parameters.keys)
        assertEquals(ParameterType.ENUM, kind.type)
        assertTrue(kind.required)
        assertEquals(MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS, kind.enumValues)
        assertEquals(12, MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS.toSet().size)
    }

    @Test
    fun `no kind names a control verb - the entry stays legal under ADR-008`() {
        val controlVerbs = listOf("SET", "TURN", "UNLOCK", "LOCK", "CLEAR", "RESET", "START", "STOP", "ENABLE", "DISABLE")
        MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS.forEach { kind ->
            assertTrue(controlVerbs.none { kind.startsWith(it) }, "kind $kind reads like a control")
        }
    }

    // ---- L5: the kind is closed ----

    @Test
    fun `every closed kind validates into a ToolCall bound to the group specifier`() {
        val validator = IntentValidator(ToolRegistry(), ::nextId) { t0 }
        MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS.forEach { kind ->
            val accepted = assertIs<IntentValidationResult.Accepted>(
                validator.validate(intent(mapOf("kind" to Value.StringValue(kind)))),
            )
            assertEquals("*", accepted.toolCall.requiredCapability)
            assertEquals(Value.StringValue(kind), accepted.toolCall.boundArguments["kind"])
        }
    }

    @Test
    fun `a kind outside the twelve, a missing kind and a non-string kind are rejected, never coerced`() {
        val validator = IntentValidator(ToolRegistry(), ::nextId) { t0 }
        listOf(
            mapOf("kind" to Value.StringValue("FUEL_COST")),
            mapOf("kind" to Value.StringValue("last_trip")),
            emptyMap(),
            mapOf("kind" to Value.NumberValue(3.0)),
        ).forEach { arguments ->
            val rejected = assertIs<IntentValidationResult.Rejected>(validator.validate(intent(arguments)), "$arguments")
            assertEquals(IntentState.INVALID, rejected.intent.state)
        }
    }

    // ---- the executor arm: authorized first, then answered ----

    @Test
    fun `an authorized read is answered by the bound source in the request's register`() {
        val source = RecordingSource()
        val result = executor(source = source).execute(call(), CommandAction.GET, null, Language.ROMAN_UR)

        val read = assertIs<CommandResult.ReadResult>(result)
        assertEquals(Value.StringValue("answer for LAST_TRIP"), read.observed)
        assertEquals<List<Pair<String, Language?>>>(listOf("LAST_TRIP" to Language.ROMAN_UR), source.asked)
    }

    @Test
    fun `a vehicle that grants nothing denies the read before the source is asked, and audits it`() {
        val source = RecordingSource()
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val result = executor(permissions = grantNothing, caps = dangerous, source = source, audit = audit)
            .execute(call(), CommandAction.GET, null, Language.EN)

        val denied = assertIs<CommandResult.Denied>(result)
        assertEquals(ErrorType.PERMISSION_ERROR, denied.decision.denyReason)
        assertTrue(source.asked.isEmpty())
        assertEquals(1, audit.events().count { it.type == SecurityEventType.PERMISSION_DENIAL }, "one denial, one event")
    }

    @Test
    fun `a vehicle with no readable capability denies as a capability error`() {
        val source = RecordingSource()
        val result = executor(caps = emptyList(), source = source).execute(call(), CommandAction.GET, null)

        assertEquals(ErrorType.CAPABILITY_ERROR, assertIs<CommandResult.Denied>(result).decision.denyReason)
        assertTrue(source.asked.isEmpty())
    }

    @Test
    fun `the group authorization is any-of - one granted member authorizes the read (ADR-087 D2)`() {
        val firstOnly = object : PermissionState {
            val allowed = dangerous.first().id
            override fun granted(capabilityId: String): Boolean? = capabilityId == allowed
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = capabilityId == allowed
        }
        val result = executor(permissions = firstOnly, caps = dangerous).execute(call(), CommandAction.GET, null)
        assertIs<CommandResult.ReadResult>(result)
    }

    @Test
    fun `the kind argument is never type-checked against a signal's data type`() {
        // Policy step 5 would deny a string argument against a FLOAT member. The kind selects a
        // query; it is not written to any property, so members are asked with no arguments.
        val result = executor().execute(call(Value.StringValue("TREND")), CommandAction.GET, null)
        assertIs<CommandResult.ReadResult>(result)
    }

    @Test
    fun `no source bound refuses as a stated observation failure instead of crashing the turn`() {
        val result = executor(source = null).execute(call(), CommandAction.GET, null)
        assertEquals(RefusalReason.OBSERVATION_FAILED, assertIs<CommandResult.Refused>(result).reason)
    }

    @Test
    fun `a source fault refuses rather than inventing an answer`() {
        val result = executor(source = RecordingSource(IllegalStateException("repository gone")))
            .execute(call(), CommandAction.GET, null)
        assertEquals(RefusalReason.OBSERVATION_FAILED, assertIs<CommandResult.Refused>(result).reason)
    }

    @Test
    fun `a kind decoded as a non-string is a structural defect, not a guess`() {
        assertFailsWith<IllegalArgumentException> {
            executor().execute(call(Value.NumberValue(1.0)), CommandAction.GET, null)
        }
    }

    // ---- ADR-092: each kind is authorized on exactly the sensors it reads ----

    private fun sensor(id: String) = MockVehicleAdapter.DEFAULT_CAPABILITIES.first().copy(
        id = id,
        category = "POWERTRAIN",
        writable = false,
        protectionLevel = ProtectionLevel.DANGEROUS,
    )

    /** Speed, RPM and fuel rate exposed; HVAC + audio too. Only the ids in [allowed] are granted. */
    private val drivetrain = dangerous + listOf("VEHICLE_SPEED", "ENGINE_RPM", "ENGINE_FUEL_RATE").map(::sensor)

    private fun granting(vararg allowed: String) = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = capabilityId in allowed
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = capabilityId in allowed
    }

    @Test
    fun `ADR-092 - a speed answer needs speed - another granted signal no longer authorizes it`() {
        val source = RecordingSource()
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val result = executor(permissions = granting("HVAC_TEMPERATURE_CONTROL"), caps = drivetrain, source = source, audit = audit)
            .execute(call(Value.StringValue("CURRENT_SPEED")), CommandAction.GET, null)

        assertEquals(ErrorType.PERMISSION_ERROR, assertIs<CommandResult.Denied>(result).decision.denyReason)
        assertTrue(source.asked.isEmpty(), "the source is never asked for a denied sensor's answer")
        assertEquals(1, audit.events().count { it.type == SecurityEventType.PERMISSION_DENIAL })
    }

    @Test
    fun `ADR-092 - the granted sensor answers its own kind, and only its own`() {
        val e = executor(permissions = granting("VEHICLE_SPEED"), caps = drivetrain)
        assertIs<CommandResult.ReadResult>(e.execute(call(Value.StringValue("CURRENT_SPEED")), CommandAction.GET, null))
        assertIs<CommandResult.Denied>(e.execute(call(Value.StringValue("CURRENT_RPM")), CommandAction.GET, null))
    }

    @Test
    fun `ADR-092 - a trip answer that can carry consumption needs the exposed fuel-rate sensor too`() {
        val withoutFuel = executor(permissions = granting("VEHICLE_SPEED"), caps = drivetrain)
        assertIs<CommandResult.Denied>(withoutFuel.execute(call(Value.StringValue("LAST_TRIP")), CommandAction.GET, null))
        assertIs<CommandResult.ReadResult>(withoutFuel.execute(call(Value.StringValue("DISTANCE_OVER_PERIOD")), CommandAction.GET, null))

        val withFuel = executor(permissions = granting("VEHICLE_SPEED", "ENGINE_FUEL_RATE"), caps = drivetrain)
        assertIs<CommandResult.ReadResult>(withFuel.execute(call(Value.StringValue("LAST_TRIP")), CommandAction.GET, null))
    }

    @Test
    fun `ADR-092 - a sensor the vehicle does not expose needs no grant, and a roll-up is filtered downstream`() {
        // No battery-power signal on this car: LAST_TRIP cannot contain its data, so it is not asked.
        val e = executor(permissions = granting("VEHICLE_SPEED", "ENGINE_FUEL_RATE"), caps = drivetrain)
        assertIs<CommandResult.ReadResult>(e.execute(call(Value.StringValue("LAST_TRIP")), CommandAction.GET, null))
        // VEHICLE_STATUS keeps ADR-087 D2's any-of precondition; the narrator shows permitted signals only.
        assertIs<CommandResult.ReadResult>(e.execute(call(Value.StringValue("VEHICLE_STATUS")), CommandAction.GET, null))
    }

    @Test
    fun `ADR-092 - the narrator's gate asks the same policy - permitted, denied (audited), or not present`() {
        val audit = InMemoryBoundedAuditLog(capacity = 64)
        val e = executor(permissions = granting("VEHICLE_SPEED"), caps = drivetrain, audit = audit)
        val turn = nextId()
        assertEquals(SensorAccess.PERMITTED, e.analyticsSensorAccess("VEHICLE_SPEED", turn))
        assertEquals(SensorAccess.DENIED, e.analyticsSensorAccess("ENGINE_RPM", turn))
        assertEquals(SensorAccess.NOT_PRESENT, e.analyticsSensorAccess("HV_BATTERY_POWER_KW", turn))
        assertEquals(1, audit.events().count { it.type == SecurityEventType.PERMISSION_DENIAL && it.correlationId == turn })
    }

    @Test
    fun `ADR-092 - the sensor map covers exactly the twelve closed kinds, and nothing else`() {
        MvpToolCatalog.QUERY_VEHICLE_ANALYTICS_KINDS.forEach { kind ->
            assertTrue(AnalyticsSensorRequirements.forKind(kind) != null, "no sensor set for $kind")
        }
        assertEquals(null, AnalyticsSensorRequirements.forKind("FUEL_COST"))
        assertEquals(null, AnalyticsSensorRequirements.forKind("last_trip"))
    }

    @Test
    fun `ADR-092 - a kind outside the twelve that bypassed the validator refuses before the source`() {
        val source = RecordingSource()
        val result = executor(source = source).execute(call(Value.StringValue("FUEL_COST")), CommandAction.GET, null)
        assertEquals(RefusalReason.OBSERVATION_FAILED, assertIs<CommandResult.Refused>(result).reason)
        assertTrue(source.asked.isEmpty())
    }

    @Test
    fun `a single-capability read is unchanged by the analytics arm`() {
        val source = RecordingSource()
        val hvac = ToolCall(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            toolCallId = nextId(),
            intentId = nextId(),
            toolName = "get_hvac_state",
            boundArguments = emptyMap(),
            requiredCapability = "HVAC_TEMPERATURE_CONTROL",
            safetyClassification = SafetyClassification.READ_ONLY,
            timestamp = t0,
        )
        val read = assertIs<CommandResult.ReadResult>(executor(source = source).execute(hvac, CommandAction.GET, null))
        assertEquals(Value.NumberValue(22.0), read.observed)
        assertTrue(source.asked.isEmpty(), "a vehicle read never consults the analytics source")
    }
}
