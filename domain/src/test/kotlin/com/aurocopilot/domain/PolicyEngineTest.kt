package com.aurocopilot.domain

import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): PolicyEngine (L6, Phase 0 Refinement §28 deny-by-default;
 * Phase 0.5 §4-§7 invariants).
 *
 * L6 re-derives everything from the registry and runtime permissions — it never trusts an
 * upstream "already validated" flag (Phase 0.2 Part 9). Every branch of the deny-by-default
 * table is pinned here with its typed deny reason, and the confirmation path's
 * fresh-never-reused correlation id rule is pinned mechanically via an injected id generator.
 */
class PolicyEngineTest {

    private val toolCallId = UUID.nameUUIDFromBytes("toolCall".toByteArray())
    private val t0 = Instant.parse("2026-01-01T00:00:00Z")

    private var idCounter = 0
    private val nextId = { UUID.nameUUIDFromBytes("engine-id-${idCounter++}".toByteArray()) }

    private fun capability(
        id: String,
        readable: Boolean = true,
        writable: Boolean = true,
        supported: Boolean = true,
        protectionLevel: ProtectionLevel = ProtectionLevel.NORMAL,
        dataType: CapabilityDataType = CapabilityDataType.FLOAT,
    ) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = "HVAC",
        readable = readable,
        writable = writable,
        supported = supported,
        protectionLevel = protectionLevel,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = dataType,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

    private fun registry(vararg capabilities: VehicleCapability) =
        CapabilityRegistry().apply { refresh(capabilities.toList()) }

    private fun permissions(granted: Boolean? = true, signed: Boolean? = null) =
        object : PermissionState {
            override fun granted(capabilityId: String): Boolean? = granted
            override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = signed
        }

    private fun engine(
        vararg capabilities: VehicleCapability,
        configuration: PolicyConfiguration = PolicyConfiguration(),
    ) = PolicyEngine(
        capabilityRegistry = registry(*capabilities),
        configuration = configuration,
        idGenerator = nextId,
        clock = { t0 },
    )

    private fun evaluate(
        engine: PolicyEngine,
        capabilityId: String = "HVAC_TEMPERATURE_CONTROL",
        action: CommandAction = CommandAction.SET,
        arguments: Map<String, Value> = mapOf("temperature" to Value.NumberValue(22.0)),
        classification: SafetyClassification = SafetyClassification.COMFORT,
        permissionState: PermissionState = permissions(),
    ) = engine.evaluate(
        toolCallId = toolCallId,
        capabilityId = capabilityId,
        action = action,
        arguments = arguments,
        safetyClassification = classification,
        permissionState = permissionState,
    )

    // ---- the allow path ----

    @Test
    fun comfortWritesAreAllowedByDefault() {
        val decision = evaluate(engine(capability("HVAC_TEMPERATURE_CONTROL")))
        assertEquals(PolicyOutcome.ALLOW, decision.outcome)
        assertEquals(decision.decisionId, decision.authorizationRef)
        assertNull(decision.denyReason)
        assertNull(decision.confirmationCorrelationId)
        assertEquals(t0, decision.timestamp)
    }

    @Test
    fun readOnlyRequestsAreAllowed() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL")),
            action = CommandAction.GET,
            arguments = emptyMap(),
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome)
    }

    @Test
    fun authorizationRefIsTheForeignKeyToThisDecision() {
        // VehicleCommand.authorizationRef must point back at THIS decision (spec §6/§7).
        val first = evaluate(engine(capability("HVAC_TEMPERATURE_CONTROL")))
        val second = evaluate(engine(capability("HVAC_TEMPERATURE_CONTROL")))
        assertNotEquals(first.decisionId, second.decisionId)
        assertEquals(first.decisionId, first.authorizationRef)
        assertEquals(second.decisionId, second.authorizationRef)
    }

    // ---- check 1: SAFETY_CRITICAL is a defect, not a policy branch ----

    @Test
    fun safetyCriticalClassificationIsRejectedOutright() {
        // ADR-008: no tool may ever carry SAFETY_CRITICAL; presence at runtime is a defect.
        assertFailsWith<IllegalStateException> {
            evaluate(
                engine(capability("HVAC_TEMPERATURE_CONTROL")),
                classification = SafetyClassification.SAFETY_CRITICAL,
            )
        }
    }

    // ---- check 2: unknown / unsupported capability ----

    @Test
    fun unknownCapabilityIsDeniedAsCapabilityError() {
        val decision = evaluate(engine(capability("HVAC_TEMPERATURE_CONTROL")), capabilityId = "SUSPENSION_MODE")
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
        assertNull(decision.authorizationRef)
    }

    @Test
    fun unsupportedCapabilityIsDeniedEvenWhenKnown() {
        val decision = evaluate(
            engine(capability("SUSPENSION_MODE", supported = false)),
            capabilityId = "SUSPENSION_MODE",
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
    }

    // ---- check 3: action vs capability access mode ----

    @Test
    fun getRequiresReadable() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL", readable = false)),
            action = CommandAction.GET,
            arguments = emptyMap(),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
    }

    @Test
    fun setRequiresWritable() {
        val decision = evaluate(
            engine(capability("READ_ONLY_SENSOR", writable = false)),
            capabilityId = "READ_ONLY_SENSOR",
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
    }

    @Test
    fun executeRequiresWritable() {
        val decision = evaluate(
            engine(capability("READ_ONLY_SENSOR", writable = false)),
            capabilityId = "READ_ONLY_SENSOR",
            action = CommandAction.EXECUTE,
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
    }

    // ---- check 4: permission fail-closed (Phase 0.5 §4) ----

    @Test
    fun dangerousCapabilityWithUnknownPermissionIsDenied() {
        // Unknown must resolve to NOT grantable — never to a default grant.
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL", protectionLevel = ProtectionLevel.DANGEROUS)),
            permissionState = permissions(granted = null),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, decision.denyReason)
    }

    @Test
    fun dangerousCapabilityWithDeniedPermissionIsDenied() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL", protectionLevel = ProtectionLevel.DANGEROUS)),
            permissionState = permissions(granted = false),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, decision.denyReason)
    }

    @Test
    fun dangerousCapabilityWithGrantedPermissionProceeds() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL", protectionLevel = ProtectionLevel.DANGEROUS)),
            permissionState = permissions(granted = true),
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome)
    }

    @Test
    fun privilegedCapabilityWithoutAllowlistEntryIsDenied() {
        val decision = evaluate(
            engine(
                capability(
                    "HVAC_TEMPERATURE_CONTROL",
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                )
            ),
            permissionState = permissions(signed = null),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.PERMISSION_ERROR, decision.denyReason)
    }

    @Test
    fun privilegedCapabilityWithAllowlistEntryProceeds() {
        val decision = evaluate(
            engine(
                capability(
                    "HVAC_TEMPERATURE_CONTROL",
                    protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
                )
            ),
            permissionState = permissions(signed = true),
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome)
    }

    // ---- check 4, continued: the denial's reason survives to the log seam (ADR-066) ----

    /**
     * The taxonomy's producer path: a permission denial must reach the structured-logging seam
     * carrying WHICH denial it was, while the wire object keeps the frozen §7 reason.
     *
     * Three states a §7-only engine renders as one identical sentence — a driver's refusal, an
     * install that is not privileged for the capability, and a state that could not be determined —
     * must be three distinguishable details here. This is the engine-level half of the taxonomy
     * proof; [DenyReasonTest] pins the classifier's own behavior.
     */
    @Test
    fun permissionDenialsAreDistinguishableAtTheLogSeamWhileTheWireStaysFrozen() {
        val dangerous = capability("HVAC_TEMPERATURE_CONTROL", protectionLevel = ProtectionLevel.DANGEROUS)
        val privileged =
            capability("HVAC_TEMPERATURE_CONTROL", protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED)

        fun detailFor(state: PermissionState, target: VehicleCapability): String {
            val engine = engine(target)
            val captured = mutableListOf<String>()
            engine.internalDetailSink = { _, _, detail -> captured.add(detail) }

            val decision = evaluate(engine, permissionState = state)

            assertEquals(PolicyOutcome.DENY, decision.outcome)
            // Spec §7 is NOT widened: whatever the taxonomy says, the wire carries PERMISSION_ERROR.
            assertEquals(ErrorType.PERMISSION_ERROR, decision.denyReason)
            assertEquals(1, captured.size)
            return captured.single()
        }

        val refusedByDriver = detailFor(permissions(granted = false), dangerous)
        val needsPrivilegedInstall = detailFor(permissions(signed = false), privileged)
        val undetermined = detailFor(permissions(granted = null), dangerous)

        assertEquals(
            3,
            setOf(refusedByDriver, needsPrivilegedInstall, undetermined).size,
            "the three denial kinds reached the log seam as the same detail — the taxonomy bought " +
                "nothing: $refusedByDriver",
        )
        // Distinct is not enough — each detail must NAME its own member, so an operator reading the
        // log learns the fix (only the first is the driver's to make).
        assertTrue(refusedByDriver.contains(DenyReason.PERMISSION_NOT_GRANTED.toString()))
        assertTrue(
            needsPrivilegedInstall.contains(DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL.toString()),
        )
        assertTrue(undetermined.contains(DenyReason.PERMISSION_STATE_UNKNOWN.toString()))
    }

    // ---- check 5: argument type-conformance ----

    @Test
    fun stringArgumentOnFloatCapabilityIsDeniedAsValidationError() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL")),
            arguments = mapOf("temperature" to Value.StringValue("22")),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.VALIDATION_ERROR, decision.denyReason)
    }

    @Test
    fun explicitNullArgumentIsDeniedAsValidationError() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL")),
            arguments = mapOf("temperature" to Value.NullValue),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.VALIDATION_ERROR, decision.denyReason)
    }

    @Test
    fun booleanArgumentOnEnumCapabilityIsDeniedAsValidationError() {
        val decision = evaluate(
            engine(capability("HVAC_POWER_CONTROL", dataType = CapabilityDataType.ENUM)),
            capabilityId = "HVAC_POWER_CONTROL",
            arguments = mapOf("mode" to Value.BooleanValue(true)),
        )
        assertEquals(PolicyOutcome.DENY, decision.outcome)
        assertEquals(ErrorType.VALIDATION_ERROR, decision.denyReason)
    }

    // ---- check 6: confirmation policy ----

    @Test
    fun safetyRestrictedAlwaysNeedsConfirmation() {
        val decision = evaluate(
            engine(capability("HVAC_TEMPERATURE_CONTROL")),
            classification = SafetyClassification.SAFETY_RESTRICTED,
        )
        assertEquals(PolicyOutcome.NEEDS_CONFIRMATION, decision.outcome)
        assertTrue(decision.confirmationCorrelationId != null)
        assertNull(decision.denyReason)
        assertNull(decision.authorizationRef)
    }

    @Test
    fun confirmationCorrelationIdsAreFreshAndNeverReused() {
        val engine = engine(capability("HVAC_TEMPERATURE_CONTROL"))
        val first = evaluate(engine, classification = SafetyClassification.SAFETY_RESTRICTED)
        val second = evaluate(engine, classification = SafetyClassification.SAFETY_RESTRICTED)

        assertNotEquals(first.confirmationCorrelationId, second.confirmationCorrelationId)
        assertNotEquals(first.decisionId, second.decisionId)
    }

    @Test
    fun confirmationIdIsGeneratedAfterTheDecisionId() {
        // Pins the generator order: decisionId first, then the fresh confirmation token.
        val ordered = mutableListOf<UUID>()
        val engine = PolicyEngine(
            capabilityRegistry = registry(capability("HVAC_TEMPERATURE_CONTROL")),
            idGenerator = { UUID.nameUUIDFromBytes("seq-${ordered.size}".toByteArray()).also { ordered.add(it) } },
            clock = { t0 },
        )
        val decision = evaluate(engine, classification = SafetyClassification.SAFETY_RESTRICTED)
        assertEquals(listOf(decision.decisionId, decision.confirmationCorrelationId), ordered)
    }

    @Test
    fun userConfigurationCanRequireConfirmationForComfort() {
        val decision = evaluate(
            engine(
                capability("HVAC_TEMPERATURE_CONTROL"),
                configuration = PolicyConfiguration(
                    confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
                ),
            ),
        )
        assertEquals(PolicyOutcome.NEEDS_CONFIRMATION, decision.outcome)
    }

    @Test
    fun unoverriddenConvenienceClassificationStillAllows() {
        val decision = evaluate(
            engine(
                capability("HVAC_TEMPERATURE_CONTROL"),
                configuration = PolicyConfiguration(
                    confirmationRequiredOverrides = setOf(SafetyClassification.COMFORT),
                ),
            ),
            classification = SafetyClassification.CONVENIENCE,
        )
        assertEquals(PolicyOutcome.ALLOW, decision.outcome)
    }

    @Test
    fun structuralConfirmationRequirementsCannotBeOverridden() {
        assertFailsWith<IllegalArgumentException> {
            PolicyConfiguration(confirmationRequiredOverrides = setOf(SafetyClassification.READ_ONLY))
        }
        assertFailsWith<IllegalArgumentException> {
            PolicyConfiguration(confirmationRequiredOverrides = setOf(SafetyClassification.SAFETY_RESTRICTED))
        }
        assertFailsWith<IllegalArgumentException> {
            PolicyConfiguration(confirmationRequiredOverrides = setOf(SafetyClassification.SAFETY_CRITICAL))
        }
    }

    // ---- deny details are logged only, never on the wire object ----

    @Test
    fun denyInternalDetailGoesToTheSinkNotTheDecision() {
        val engine = engine(capability("HVAC_TEMPERATURE_CONTROL"))
        val captured = mutableListOf<Triple<PolicyDecision, ErrorType, String>>()
        engine.internalDetailSink = { decision, reason, detail -> captured.add(Triple(decision, reason, detail)) }

        val decision = evaluate(engine, capabilityId = "SUSPENSION_MODE")

        assertEquals(1, captured.size)
        assertEquals(decision.decisionId, captured[0].first.decisionId)
        assertEquals(ErrorType.CAPABILITY_ERROR, captured[0].second)
        assertTrue(captured[0].third.contains("SUSPENSION_MODE"))
        // The wire object carries only the typed reason; the free-form detail string reached
        // the sink, not the decision.
        assertEquals(ErrorType.CAPABILITY_ERROR, decision.denyReason)
        assertEquals(PolicyOutcome.DENY, decision.outcome)
    }
}
