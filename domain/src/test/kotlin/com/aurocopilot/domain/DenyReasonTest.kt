package com.aurocopilot.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit Tests layer (Phase 0.2 Part 26): the internal denial-reason taxonomy.
 *
 * Two properties carry this file, and both exist to stop a future edit from silently undoing the
 * point of the taxonomy:
 *
 *  1. **Every member maps onto a frozen spec §7 reason**, supplied by the member itself — so a new
 *     reason cannot arrive unclassified, and a member that lost its mapping fails here rather than
 *     collapsing two different denial kinds into one driver-facing sentence.
 *  2. **The classifier agrees with [computeGrantability] everywhere.** The taxonomy PRESERVES
 *     information; it must never change a decision. A matrix over every protection level and every
 *     permission state asserts `classifyPermissionDenial(...) == null` exactly when
 *     `computeGrantability(...)` is `true`.
 */
class DenyReasonTest {

    private fun capability(
        id: String = "HVAC_TEMPERATURE_CONTROL",
        protectionLevel: ProtectionLevel = ProtectionLevel.NORMAL,
    ) = VehicleCapability(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        id = id,
        category = "HVAC",
        readable = true,
        writable = true,
        supported = true,
        protectionLevel = protectionLevel,
        safetyLevel = SafetyLevel.NON_CRITICAL,
        grantableToThisApp = true,
        dataType = CapabilityDataType.FLOAT,
        unit = null,
        source = CapabilitySource.SYSTEM,
    )

    private fun permissionState(
        granted: Boolean? = true,
        privileged: Boolean? = true,
    ) = object : PermissionState {
        override fun granted(capabilityId: String): Boolean? = granted
        override fun systemSignedOrOemAllowlisted(capabilityId: String): Boolean? = privileged
    }

    /** spec §7's frozen `denyReason` set — the ONLY values a wire decision may carry. */
    private val specSevenDenyReasons = setOf(
        ErrorType.POLICY_ERROR,
        ErrorType.PERMISSION_ERROR,
        ErrorType.CAPABILITY_ERROR,
        ErrorType.VALIDATION_ERROR,
    )

    // ---------------------------------------------------------------- mapping

    @Test
    fun `every deny reason maps onto a frozen spec 7 deny reason`() {
        val unmapped = DenyReason.entries.filterNot { it.errorType in specSevenDenyReasons }

        assertTrue(
            unmapped.isEmpty(),
            "a DenyReason outside spec §7's frozen set would be a contract change (it is not — " +
                "this taxonomy is internal): $unmapped",
        )
    }

    @Test
    fun `every permission-STATE reason maps to PERMISSION_ERROR`() {
        // The taxonomy's whole claim is that it is MORE granular than the wire, never wider —
        // for the reasons classifyPermissionDenial actually produces. The adapter-side members
        // (ADR-066 D2) are NOT permission states and map onto their honest §7 counterpart.
        val permissionStateReasons = setOf(
            DenyReason.PERMISSION_NOT_GRANTED,
            DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL,
            DenyReason.PERMISSION_STATE_UNKNOWN,
        )
        val adapterSideReasons = setOf(
            DenyReason.PERMISSION_NOT_DECLARED,
            DenyReason.CAPABILITY_ABSENT_ON_IMAGE,
            DenyReason.VALUE_OUT_OF_RANGE,
        )
        assertEquals(
            DenyReason.entries.toSet(),
            permissionStateReasons + adapterSideReasons,
            "a new member must join the family that produces it",
        )
        permissionStateReasons.forEach { reason ->
            assertEquals(
                ErrorType.PERMISSION_ERROR,
                reason.errorType,
                "$reason describes a permission state, so it must not claim a different §7 reason",
            )
        }
    }

    @Test
    fun `the adapter-side members carry their honest 7-counterpart errorType`() {
        // A misclassified adapter-side fact would send the driver to Settings for something
        // no grant can fix (ADR-066 D2). Pinned per member, not with a when.
        assertEquals(ErrorType.PERMISSION_ERROR, DenyReason.PERMISSION_NOT_DECLARED.errorType)
        assertEquals(ErrorType.CAPABILITY_ERROR, DenyReason.CAPABILITY_ABSENT_ON_IMAGE.errorType)
        assertEquals(ErrorType.VALIDATION_ERROR, DenyReason.VALUE_OUT_OF_RANGE.errorType)
    }

    @Test
    fun `classifyPermissionDenial never produces an adapter-side reason`() {
        // The two producers must not drift into each other's vocabularies: the permission-state
        // classifier's answer set is the three PERMISSION_* members, deterministically, on every
        // protection level × state combination.
        val adapterSide = setOf(
            DenyReason.PERMISSION_NOT_DECLARED,
            DenyReason.CAPABILITY_ABSENT_ON_IMAGE,
            DenyReason.VALUE_OUT_OF_RANGE,
        )
        val states = listOf(
            permissionState(granted = true, privileged = true),
            permissionState(granted = false, privileged = false),
            permissionState(granted = null, privileged = null),
            permissionState(granted = false, privileged = true),
            permissionState(granted = true, privileged = null),
        )
        ProtectionLevel.entries.forEach { level ->
            states.forEach { state ->
                val answer = classifyPermissionDenial(capability(protectionLevel = level), state)
                // ADR-095's one exception: at NORMAL, "not held" is provably "not declared".
                val allowed = if (level == ProtectionLevel.NORMAL) adapterSide - DenyReason.PERMISSION_NOT_DECLARED else adapterSide
                assertTrue(
                    answer == null || answer !in allowed,
                    "at $level the permission classifier must never name an adapter-side fact " +
                        "— it produced $answer",
                )
            }
        }
    }

    @Test
    fun `the taxonomy is closed and every member is classified`() {
        // Pins the set: adding a member is a decision that shows up here, and the enum's own
        // constructor is what forces it to arrive with a §7 mapping.
        assertEquals(
            setOf(
                "PERMISSION_NOT_GRANTED",
                "PERMISSION_REQUIRES_PRIVILEGED_INSTALL",
                "PERMISSION_STATE_UNKNOWN",
                // Adapter-side, ADR-066 D2 / FEATURE_PLAN 2026-10-14 R4(b):
                "PERMISSION_NOT_DECLARED",
                "CAPABILITY_ABSENT_ON_IMAGE",
                "VALUE_OUT_OF_RANGE",
            ),
            DenyReason.entries.map { it.name }.toSet(),
        )
    }

    // ------------------------------------------------- classifier vs the rule

    @Test
    fun `the classifier agrees with the fail-closed grantability rule everywhere`() {
        val states = listOf(
            "granted/privileged" to permissionState(granted = true, privileged = true),
            "denied/privileged" to permissionState(granted = false, privileged = true),
            "granted/notPrivileged" to permissionState(granted = true, privileged = false),
            "denied/notPrivileged" to permissionState(granted = false, privileged = false),
            "unknown/unknown" to permissionState(granted = null, privileged = null),
            "denied/unknown" to permissionState(granted = false, privileged = null),
            "unknown/notPrivileged" to permissionState(granted = null, privileged = false),
        )

        ProtectionLevel.entries.forEach { level ->
            states.forEach { (label, state) ->
                val target = capability(protectionLevel = level)
                assertEquals(
                    computeGrantability(target, state),
                    classifyPermissionDenial(target, state) == null,
                    "at $level with $label the classifier and the frozen grantability rule disagree — " +
                        "preserving a reason must never change a decision",
                )
            }
        }
    }

    // ---------------------------------------------------------- the reasons

    @Test
    fun `a normal capability is denied only when the install does not hold it (ADR-095)`() {
        val normal = capability(protectionLevel = ProtectionLevel.NORMAL)
        assertEquals(null, classifyPermissionDenial(normal, permissionState(granted = true, privileged = false)))
        // Not "grant it in Settings": an install-time permission cannot be granted there.
        assertEquals(DenyReason.PERMISSION_NOT_DECLARED, classifyPermissionDenial(normal, permissionState(granted = false, privileged = false)))
        assertEquals(DenyReason.PERMISSION_STATE_UNKNOWN, classifyPermissionDenial(normal, permissionState(granted = null, privileged = false)))
    }

    @Test
    fun `a refused dangerous grant is reported as not granted`() {
        assertEquals(
            DenyReason.PERMISSION_NOT_GRANTED,
            classifyPermissionDenial(
                capability(protectionLevel = ProtectionLevel.DANGEROUS),
                permissionState(granted = false),
            ),
        )
    }

    @Test
    fun `a privileged refusal is reported as needing a privileged install`() {
        assertEquals(
            DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL,
            classifyPermissionDenial(
                capability(protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED),
                permissionState(privileged = false),
            ),
        )
    }

    /**
     * The three ways a denial can arise must stay DISTINGUISHABLE — that is the entire deliverable.
     * A regression that collapsed them would still satisfy a "was it denied?" assertion, so this
     * test asserts distinctness rather than the presence of a reason.
     */
    @Test
    fun `the three permission denial kinds are distinguishable`() {
        val dangerous = capability(protectionLevel = ProtectionLevel.DANGEROUS)
        val privileged = capability(protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED)

        val reasons = listOf(
            classifyPermissionDenial(dangerous, permissionState(granted = false)),
            classifyPermissionDenial(dangerous, permissionState(granted = null)),
            classifyPermissionDenial(privileged, permissionState(privileged = false)),
        )

        assertTrue(reasons.all { it != null }, "each of the three situations must carry a reason")
        assertEquals(3, reasons.toSet().size, "the three denial kinds collapsed into $reasons")
    }

    /** Absence is the case a fail-closed core must never read as a grant — or as a driver's fault. */
    @Test
    fun `an unknown permission state is denied and named as unknown`() {
        assertEquals(
            DenyReason.PERMISSION_STATE_UNKNOWN,
            classifyPermissionDenial(
                capability(protectionLevel = ProtectionLevel.DANGEROUS),
                permissionState(granted = null),
            ),
        )
        assertEquals(
            DenyReason.PERMISSION_STATE_UNKNOWN,
            classifyPermissionDenial(
                capability(protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED),
                permissionState(privileged = null),
            ),
        )
    }
}
