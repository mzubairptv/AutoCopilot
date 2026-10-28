package com.aurocopilot.agent.slm

import com.aurocopilot.agent.context.ContextPack
import com.aurocopilot.agent.context.VehicleContext
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CapabilitySource
import com.aurocopilot.domain.ProtectionLevel
import com.aurocopilot.domain.StateStatus
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleState
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * ADR-109: FUEL_LEVEL is one capability id with a per-source unit — millilitres on AAOS, a percentage
 * over OBD-II. The model must be told which: a bare "current=32000" and "current=45" would both read
 * as "the fuel level". A capability without a unit renders exactly as before.
 */
class SlmPromptRendererUnitTest {

    private fun capability(id: String, unit: String?) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = "POWERTRAIN",
        readable = true,
        writable = false,
        supported = true,
        protectionLevel = ProtectionLevel.DANGEROUS,
        safetyLevel = "SAFETY_RESTRICTED",
        grantableToThisApp = true,
        dataType = CapabilityDataType.FLOAT,
        unit = unit,
        source = CapabilitySource.SYSTEM,
    )

    private fun state(id: String, v: Double) = VehicleState(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        propertyId = id,
        desired = null,
        current = Value.NumberValue(v),
        reported = null,
        verified = null,
        consistent = true,
        freshness = Instant.EPOCH,
        status = StateStatus.FRESH,
    )

    private fun render(vararg rows: Triple<String, Double, String?>): String = SlmPromptRenderer().render(
        ContextPack(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            turnId = UUID.randomUUID(),
            coarseDomains = listOf("POWERTRAIN"),
            conversationContext = null,
            vehicleContext = VehicleContext(
                properties = rows.associate { (id, v, _) -> id to state(id, v) },
                capabilities = rows.map { (id, _, unit) -> capability(id, unit) },
            ),
            userContext = null,
            knowledgeContext = null,
            temporalContext = null,
            drivingContext = null,
            tokenBudget = 512,
            assembledAt = Instant.EPOCH,
        ),
    )

    @Test
    fun `the vehicle state names each value's unit, so mL and percent are never confused`() {
        val aaos = render(Triple("FUEL_LEVEL", 32_000.0, "mL"))
        val obd = render(Triple("FUEL_LEVEL", 45.0, "%"))
        assertTrue("FUEL_LEVEL: current=NumberValue(v=32000.0) unit=mL status=FRESH" in aaos, aaos)
        assertTrue("FUEL_LEVEL: current=NumberValue(v=45.0) unit=% status=FRESH" in obd, obd)
    }

    @Test
    fun `a capability without a unit renders as before`() {
        val text = render(Triple("GEAR_SELECTION", 4.0, null))
        assertTrue("GEAR_SELECTION: current=NumberValue(v=4.0) status=FRESH" in text, text)
    }
}
