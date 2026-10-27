package com.aurocopilot.agent.graph

import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.memory.PreferenceEntry
import com.aurocopilot.memory.VehicleMemoryEntry
import com.aurocopilot.memory.VehicleMemoryRecord
import com.aurocopilot.rag.RetrievedEvidence

/**
 * Context authority rules, Phase 0.4 §17 — enforced IN CODE where assembly happens, not
 * left as prompt guidance ("the deterministic system also enforces authority").
 *
 * The precedence ladder (§17's examples, ordered):
 *
 * ```
 * LIVE_VEHICLE_STATE   >  everything about what the vehicle IS/DOES now
 * CAPABILITY_REGISTRY  >  RAG claims and cached vehicle memory about capabilities
 * EXPLICIT_PREFERENCE  >  inferred preference, and knowledge claims about the same key
 * VEHICLE_MEMORY       >  RAG (cached vehicle fact outranks a document's claim)
 * KNOWLEDGE_RAG        >  model invention (reference evidence, lowest usable trust)
 * MODEL                >  nothing — lowest trust (Phase 0.2 Part 2 §2 ownership table)
 * ```
 *
 * The "model is not allowed to merge these into one undifferentiated context" rule is
 * structural here: the reconciler DROPS losing claims and returns disclosures for every
 * drop — the surviving context sections are already authority-clean before the SLM
 * ever sees them.
 */
object ContextAuthority {

    /** §17 sources, highest first. Closed set — an unknown source is unrepresentable. */
    enum class AuthoritySource { LIVE_VEHICLE_STATE, CAPABILITY_REGISTRY, EXPLICIT_PREFERENCE, VEHICLE_MEMORY, KNOWLEDGE_RAG, MODEL }

    fun outranks(a: AuthoritySource, b: AuthoritySource): Boolean = a.ordinal < b.ordinal

    /**
     * Registry > vehicle memory (§17 "Capability registry > RAG claim" applied to §14's
     * cache): a cached capability fact CONTRADICTED by the current capability registry
     * is dropped — "current capability discovery wins" (§14). A fact the registry does
     * not know about survives as contextual (it informs, it does not authorize).
     */
    fun reconcileVehicleMemory(
        entries: List<VehicleMemoryEntry>,
        capabilities: List<VehicleCapability>,
    ): ReconciledVehicleMemory {
        val disclosures = ArrayList<String>()
        val registryById = capabilities.associateBy { it.id }
        val survivors = ArrayList<VehicleMemoryEntry>()
        for (entry in entries) {
            val record = entry.record
            if (record is VehicleMemoryRecord.CapabilityFact) {
                val capability = registryById[record.featureId]
                if (capability != null && capability.supported != record.present) {
                    disclosures.add(
                        "vehicle memory fact '${record.featureId}=${record.present}' contradicted by current " +
                            "capability registry (supported=${capability.supported}) — dropped; discovery wins (Phase 0.4 §14/§17)"
                    )
                    continue
                }
            }
            survivors.add(entry)
        }
        return ReconciledVehicleMemory(survivors, disclosures)
    }

    data class ReconciledVehicleMemory(
        val survivors: List<VehicleMemoryEntry>,
        val disclosures: List<String>,
    )

    /**
     * Explicit preference > inferred preference (§17): when both exist for one key, the
     * inferred entry is dropped and the conflict disclosed.
     */
    fun reconcilePreferences(entries: Map<String, PreferenceEntry>): ReconciledPreferences {
        val byKey = entries.values.groupBy { it.key }
        val survivors = LinkedHashMap<String, PreferenceEntry>()
        val disclosures = ArrayList<String>()
        for ((key, group) in byKey) {
            val explicit = group.firstOrNull { it.provenance == com.aurocopilot.memory.PreferenceProvenance.EXPLICIT_USER_STATEMENT }
            if (explicit != null) {
                if (group.size > 1) {
                    disclosures.add(
                        "preference '$key': explicit user statement outranks ${group.size - 1} inferred entr(y/ies) — dropped (Phase 0.4 §17)"
                    )
                }
                survivors[key] = explicit
            } else {
                survivors[key] = group.maxBy { it.confidence }
            }
        }
        return ReconciledPreferences(survivors, disclosures)
    }

    data class ReconciledPreferences(
        val survivors: Map<String, PreferenceEntry>,
        val disclosures: List<String>,
    )

    /**
     * Knowledge evidence vs. the deterministic truth sources (§17):
     *  - capability registry > RAG claim: evidence asserting a feature this vehicle
     *    lacks (vehicle-scoped, no caveat) is DROPPED;
     *  - explicit preference / vehicle memory > RAG claim for the same key: evidence
     *    whose category is governed by an explicit preference or a surviving vehicle-
     *    memory fact is dropped in favor of the structured source.
     * Surviving evidence becomes spec §9 [RetrievedChunk] wire shapes.
     */
    fun reconcileKnowledge(
        evidence: List<RetrievedEvidence>,
        capabilities: List<VehicleCapability>,
        authoritativeKeys: Set<String>,
    ): ReconciledKnowledge {
        val disclosures = ArrayList<String>()
        val supportedIds = capabilities.filter { it.supported }.map { it.id }.toSet() +
            capabilities.filter { it.supported }.map { it.category }.toSet()
        val knownIds = (capabilities.map { it.id } + capabilities.map { it.category }).toSet()
        val chunks = ArrayList<RetrievedChunk>()
        for (item in evidence) {
            // ADR-104: evidence the retrieval layer flagged as a suspected prompt injection never
            // enters graph state — a model downstream (the grounded chat leg) must not see it.
            if (item.suspectedPromptInjection) {
                disclosures.add("evidence flagged as suspected prompt injection dropped (Phase 0.5 §22)")
                continue
            }
            val category = item.category
            if (category != null && category in knownIds && category !in supportedIds &&
                item.capabilityCaveat == null && com.aurocopilot.rag.isVehicleSpecificScope(item.vehicleScope)
            ) {
                disclosures.add(
                    "knowledge claim for absent feature '$category' rejected (registry > RAG, Phase 0.4 §17)"
                )
                continue
            }
            if (category != null && category in authoritativeKeys) {
                disclosures.add(
                    "knowledge claim for '$category' demoted — explicit preference/memory outranks RAG (Phase 0.4 §17)"
                )
                continue
            }
            chunks.add(
                RetrievedChunk(
                    chunkId = item.chunkId,
                    text = item.capabilityCaveat?.let { "$it ${item.text}" } ?: item.text,
                    sourceDocId = item.documentId.toString(),
                    score = item.score,
                )
            )
        }
        return ReconciledKnowledge(chunks, disclosures)
    }

    data class ReconciledKnowledge(
        val chunks: List<RetrievedChunk>,
        val disclosures: List<String>,
    )
}
