package com.aurocopilot.app

import com.aurocopilot.agent.context.DrivingContext
import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.SafetyLevel
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleCommand
import com.aurocopilot.domain.VehicleCommandResult
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.VehicleStateSnapshot
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P10 (ADR-054) + ADR-062: the driving-context seam's production source — fail-closed by
 * construction.
 *
 * The rules pinned here:
 *  1. **Speed capability present and readable → the context carries the real speed** (spec
 *     §9's `DrivingContext { speed, gear, uxMode }`; gear stays null — nothing in the frozen
 *     catalog exposes a gear property, and a guessed gear would be worse than none).
 *  2. **A read failure → context ABSENT, never a guessed value** — a null is the honest
 *     "not safety-relevant / not readable" answer; the assembler treats it as absent.
 *  3. **No speed capability → no speed read at all** — the capability registry's discovery
 *     wins (§14), and a vehicle that does not report speed gets no speed reads.
 *  4. **The driving state flows independently (ADR-062):** a known uxMode produces a
 *     context even when the speed capability is absent, and a failed speed read does not
 *     erase it; UNKNOWN with no speed yields ABSENT context (no source answered), never a
 *     guessed value. When a context exists its uxMode rides verbatim, UNKNOWN included.
 */
class DrivingContextWiringTest {

    private class SpeedAdapter(
        private val mode: () -> com.aurocopilot.domain.UxMode = { com.aurocopilot.domain.UxMode.UNKNOWN },
        // Rung 2 (ADR-083): the gear read is the SECOND independent read — vehicles expose
        // GEAR_SELECTION only sometimes, so the tests can turn it on to prove the wiring.
        // Ordered so the pre-rung positional trailing-lambda call sites still bind `behaviour`.
        private val gearCapabilityPresent: Boolean = false,
        private val gearBehaviour: () -> Value = { Value.NumberValue(4.0) },
        private val speedCapabilityPresent: Boolean = true,
        private val behaviour: () -> Value = { Value.NumberValue(0.0) },
    ) : VehicleAdapter {
        override fun getCapabilities(): List<VehicleCapability> {
            val speedCapabilities: List<VehicleCapability> = if (!speedCapabilityPresent) emptyList() else listOf(
                VehicleCapability(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    id = "VEHICLE_SPEED",
                    category = "DRIVING",
                    readable = true,
                    writable = false,
                    supported = true,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    grantableToThisApp = true,
                    dataType = CapabilityDataType.FLOAT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
            )
            val gearCapabilities: List<VehicleCapability> = if (!gearCapabilityPresent) emptyList() else listOf(
                VehicleCapability(
                    schemaVersion = CURRENT_SCHEMA_VERSION,
                    id = "GEAR_SELECTION",
                    category = "POWERTRAIN",
                    readable = true,
                    writable = false,
                    supported = true,
                    protectionLevel = ProtectionLevel.DANGEROUS,
                    safetyLevel = SafetyLevel.SAFETY_RESTRICTED,
                    grantableToThisApp = true,
                    dataType = CapabilityDataType.INT,
                    unit = null,
                    source = CapabilitySource.SYSTEM,
                ),
            )
            return speedCapabilities + gearCapabilities
        }
        override fun getProperty(id: String): Value = when (id) {
            "GEAR_SELECTION" -> gearBehaviour()
            else -> behaviour()
        }
        override fun setProperty(id: String, value: Value): VehicleCommandResult =
            throw UnsupportedOperationException("speed is read-only")

        override fun subscribeToProperty(id: String) = flowOf<Value>()
        override val subscriptionErrors = MutableSharedFlow<VehicleError>()
        override fun executeCommand(cmd: VehicleCommand): VehicleCommandResult =
            throw UnsupportedOperationException("reads only in this test")

        override fun getVehicleState(): VehicleStateSnapshot = emptyMap()

        override fun drivingState(): com.aurocopilot.domain.UxMode = mode()
    }

    private fun graphWith(adapter: VehicleAdapter): AuroCopilotGraph =
        AuroCopilotGraph(
            adapter = adapter,
            modelScript = DemoSlmScripts.standard(),
            policyConfiguration = com.aurocopilot.domain.PolicyConfiguration(
                confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
            ),
        )

    @Test
    fun `a readable speed becomes driving context with a real value and no guessed gear`() {
        val g = graphWith(SpeedAdapter { Value.NumberValue(8.0) })
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext, "speed capability present: context must exist")
        assertEquals(Value.NumberValue(8.0), context.speed)
        assertNull(context.gear)
    }

    @Test
    fun `a failed speed read yields ABSENT context - never a guessed value`() {
        val g = graphWith(SpeedAdapter { throw VehicleAdapterException("read refused") })
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)

        assertNull(pack.drivingContext, "a failed read must leave the context absent")
    }

    @Test
    fun `a known driving state flows even when the speed capability is absent`() {
        val g = graphWith(
            SpeedAdapter(
                mode = { com.aurocopilot.domain.UxMode.PARKED },
                speedCapabilityPresent = false,
            ),
        )
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext, "a known uxMode is safety-relevant on its own")
        assertNull(context.speed, "no speed capability: no speed was read")
        assertEquals(com.aurocopilot.domain.UxMode.PARKED, context.uxMode)
    }

    @Test
    fun `UNKNOWN with no speed keeps the context absent - never a guessed value`() {
        val g = graphWith(SpeedAdapter(speedCapabilityPresent = false))
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)

        assertNull(pack.drivingContext, "no answer and no speed is not a driving context")
    }

    @Test
    fun `a failed speed read does not erase a known driving state`() {
        val g = graphWith(
            SpeedAdapter(
                mode = { com.aurocopilot.domain.UxMode.DRIVING },
                behaviour = { throw VehicleAdapterException("read refused") },
            ),
        )
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext, "the state read is independent of the speed read")
        assertNull(context.speed, "the failed speed read yields no value")
        assertEquals(com.aurocopilot.domain.UxMode.DRIVING, context.uxMode)
    }

    @Test
    fun `a context with speed carries the adapter's UNKNOWN verbatim - never PARKED`() {
        val g = graphWith(SpeedAdapter { Value.NumberValue(8.0) })
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext)
        assertEquals(com.aurocopilot.domain.UxMode.UNKNOWN, context.uxMode)
        kotlin.test.assertNotEquals(com.aurocopilot.domain.UxMode.PARKED, context.uxMode)
    }

    // ---- Rung 2 (ADR-083, ADR-070 ACR-E): DrivingContext.gear's first real source ----

    @Test
    fun `a readable gear capability flows the raw VHAL code verbatim into the context`() {
        val g = graphWith(
            SpeedAdapter(
                { com.aurocopilot.domain.UxMode.PARKED },
                speedCapabilityPresent = false,
                gearCapabilityPresent = true,
                gearBehaviour = { Value.NumberValue(4.0) }, // VehicleGear.PARK (ADR-097) — raw code
            ),
        )
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext, "a readable gear is safety-relevant on its own")
        assertEquals(Value.NumberValue(4.0), context.gear, "the RAW code rides verbatim — labelling is presentation's job")
    }

    @Test
    fun `a failed gear read erases only the gear - never a guessed value and never the rest of the context`() {
        val g = graphWith(
            SpeedAdapter(
                { com.aurocopilot.domain.UxMode.PARKED },
                speedCapabilityPresent = true,
                behaviour = { Value.NumberValue(8.0) },
                gearCapabilityPresent = true,
                gearBehaviour = { throw VehicleAdapterException("gear read refused") },
            ),
        )
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext)
        assertEquals(Value.NumberValue(8.0), context.speed, "the failed GEAR read erases only the gear")
        assertNull(context.gear, "a refused gear read yields honest absence, never a neighbouring gear")
    }

    @Test
    fun `no gear capability means no gear read at all - discovery wins just like speed`() {
        val g = graphWith(SpeedAdapter { Value.NumberValue(8.0) })
        val session = g.textTurns.openSession()
        val turn = g.conversationManager.startTurn(session, "what is the hvac state", com.aurocopilot.domain.Language.EN)

        val pack = g.assembler.assemble(session, turn.turnId, "what is the hvac state")
        g.conversationManager.completeTurn(turn.turnId)
        val context = pack.drivingContext

        assertTrue(context is DrivingContext)
        assertNull(context.gear, "a vehicle without the gear property yields gear = null — ADR-054 D2's honest absence")
    }

    private fun VehicleAdapterException(message: String) =
        com.aurocopilot.domain.VehicleAdapterException(
            com.aurocopilot.domain.VehicleError(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                errorId = java.util.UUID.randomUUID(),
                type = com.aurocopilot.domain.ErrorType.CAPABILITY_ERROR,
                internalDetail = message,
                userTemplateKey = "error.capability",
                correlationId = null,
                layer = "L2",
                timestamp = java.time.Instant.now(),
            ),
        )
}
