package com.aurocopilot.tooling

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.domain.CommandAction
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.SafetyClassification
import com.aurocopilot.domain.ToolCall
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID

/**
 * Group-read L5 binding (Sprint 11, ADR-023 D1; closes the "group-level read tools have no
 * L5 binding" seam ADR-022 recorded).
 *
 * The frozen MVP catalog's READ_ONLY tools carry GROUP capability specifiers —
 * `get_vehicle_capabilities` / `get_vehicle_state` use `"*"` (spec §3.1), `get_hvac_state`
 * uses `"HVAC"`, `get_audio_state` uses `"AUDIO"` — while L5's executor branch binds one
 * concrete capability id per ToolCall. This class is that binding: it expands the group
 * specifier against the [CapabilityRegistry] (deterministic discovery, freeze principle 2 —
 * never the SLM, RAG, or memory), mints one READ_ONLY [ToolCall] per concrete member, and
 * drives each through the [CommandExecutor] read branch — so every per-capability read
 * still traverses the full frozen gate set (policy first; no write lifecycle, freeze §8).
 *
 * Fail-closed posture:
 *  - an unknown group specifier (or one resolving to zero registry members) DENIES —
 *    the group is never fabricated from tool names or assumptions (invariant: unknown
 *    capability -> DENY);
 *  - a member that is not readable/supported is skipped from the read set (it is not a
 *    readable property; policy would deny it anyway);
 *  - per-member outcomes are reported HONESTLY — a denied or refused member appears as
 *    such in the result and never as a value; one member's failure does not sink the rest;
 *  - NO value is ever synthesized: every reported value came from an executor read branch.
 *
 * Auditing needs no extra rows here: a per-member policy DENY is already audited by the
 * [CommandExecutor] read branch at the caller (ADR-022 D2 / ADR-021 D2 rule) — this class
 * deliberately does NOT double-emit.
 *
 * The [GroupReadResult] vocabulary is INTERNAL to `:tooling` — it crosses no wire boundary
 * and adds no `:domain` type (ADR-023 D1; a spec addition would be required if a consumer
 * outside `:tooling` ever needs the shape).
 */
class GroupReadExecutor(
    private val commandExecutor: CommandExecutor,
    private val capabilityRegistry: CapabilityRegistry,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
    private val clock: () -> Instant = { Instant.now() },
) {

    /** ADR-109/113: a member's own unit as the registry discovered it (null when it names none). */
    fun unitOf(capabilityId: String): String? = capabilityRegistry.find(capabilityId)?.unit

    /**
     * Reads every readable, supported member of [groupSpecifier] (`"*"` = whole registry;
     * otherwise an exact `VehicleCapability.category`). The [toolName] is carried onto each
     * member ToolCall verbatim (the group read's frozen catalog name).
     */
    fun readGroup(toolName: String, groupSpecifier: String): GroupReadResult {
        val members = resolveGroup(groupSpecifier)
        if (members.isEmpty()) {
            // Fail-closed: an unknown/empty group denies as a capability error. Nothing is
            // read, nothing is fabricated, and the executor audits nothing because no
            // per-capability policy decision was ever reached — this IS the denial point.
            return GroupReadResult.GroupDenied(groupSpecifier, ErrorType.CAPABILITY_ERROR)
        }
        val entries = members.map { capability ->
            val toolCall = ToolCall(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                toolCallId = idGenerator(),
                intentId = idGenerator(),
                toolName = toolName,
                boundArguments = emptyMap(),
                requiredCapability = capability.id,
                safetyClassification = SafetyClassification.READ_ONLY,
                timestamp = clock(),
            )
            when (val outcome = commandExecutor.execute(toolCall, CommandAction.GET, targetValue = null)) {
                is CommandResult.ReadResult ->
                    GroupEntry.Read(capabilityId = capability.id, observed = outcome.observed)

                is CommandResult.Denied ->
                    GroupEntry.Denied(capabilityId = capability.id, reason = outcome.decision.denyReason)

                is CommandResult.Refused ->
                    GroupEntry.Refused(capabilityId = capability.id, reason = outcome.reason)

                // Unreachable by construction: the read branch returns only the three
                // outcomes above (no execution, no lifecycle, no verification record).
                else -> GroupEntry.Refused(capabilityId = capability.id, reason = RefusalReason.INVALID_LIFECYCLE)
            }
        }
        return GroupReadResult.GroupRead(groupSpecifier, entries)
    }

    /**
     * Group resolution against the registry: `"*"` selects the whole discovered set;
     * anything else selects the exact-category members. Readability/support filtering
     * happens here so policy never sees a non-readable member (its denial would be noise,
     * not a safety signal).
     */
    private fun resolveGroup(groupSpecifier: String) =
        capabilityRegistry.all
            .filter { capability ->
                (groupSpecifier == ALL_CAPABILITIES || capability.category == groupSpecifier) &&
                    capability.readable &&
                    capability.supported
            }

    companion object {
        /** The catalog's whole-vehicle group specifier (spec §3.1: `get_vehicle_*` tools). */
        const val ALL_CAPABILITIES: String = "*"
    }
}

/** Internal `:tooling` result of a group read (ADR-023 D1) — not a wire type. */
sealed interface GroupReadResult {

    /** The group resolved and every member was individually read/denied/refused honestly. */
    data class GroupRead(
        val group: String,
        val entries: List<GroupEntry>,
    ) : GroupReadResult

    /** The group specifier resolved to nothing — fail-closed denial, nothing was read. */
    data class GroupDenied(
        val group: String,
        val reason: ErrorType,
    ) : GroupReadResult
}

/** One member's honest outcome inside a [GroupReadResult.GroupRead]. */
sealed interface GroupEntry {
    /** The member was read through the executor's gated read branch. */
    data class Read(val capabilityId: String, val observed: Value) : GroupEntry

    /** Policy denied this member (reason from the decision — audited by the executor). */
    data class Denied(val capabilityId: String, val reason: ErrorType?) : GroupEntry

    /** The chain refused this member before a value could be observed. */
    data class Refused(val capabilityId: String, val reason: RefusalReason) : GroupEntry
}
