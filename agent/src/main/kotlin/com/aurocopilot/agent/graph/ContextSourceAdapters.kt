package com.aurocopilot.agent.graph

import com.aurocopilot.agent.context.KnowledgeContext
import com.aurocopilot.agent.context.KnowledgeSource
import com.aurocopilot.agent.context.UserContext
import com.aurocopilot.agent.context.UserPreferenceSource
import com.aurocopilot.agent.context.PreferenceRecord
import com.aurocopilot.agent.context.PreferenceSource
import com.aurocopilot.agent.context.RetrievedChunk
import com.aurocopilot.domain.CapabilityRegistry
import com.aurocopilot.memory.PreferenceMemoryStore
import com.aurocopilot.rag.RAGOrchestratorPort
import com.aurocopilot.rag.RagQuery
import com.aurocopilot.rag.RagResult
import com.aurocopilot.rag.RagStatus

/**
 * Fills the ContextAssembler's [ContextAssembler.KnowledgeSource] seam with RAG
 * (Sprint 5, roadmap §23) BEHIND the port: the adapter is the ONLY place that knows
 * both :agent's seam type and :rag's [RAGOrchestratorPort] — :rag itself never sees
 * :agent (Part 27 dependency direction preserved; all three subsystems stay
 * independently constructible).
 *
 * Explicit degradation (Phase 0.4 §21): a NO_RESULTS / LOW_RELEVANCE retrieval produces
 * `null` — the ContextPack carries NO knowledge section — and the full [RagResult]
 * (status + disclosures) stays available via [lastResult] for the response path to
 * state uncertainty. Nothing-as-truth never enters the pack silently.
 *
 * @param rag the RAG orchestrator port (only RAG dependency of this adapter)
 * @param capabilityFilterProvider builds the §9 capability filter from CURRENT
 *   capability discovery (never vehicle memory — §14/§17: discovery wins); null disables
 *   capability-aware filtering
 */
class RagKnowledgeSourceAdapter(
    private val rag: RAGOrchestratorPort,
    private val capabilityFilterProvider: () -> com.aurocopilot.rag.CapabilityFilter? = { null },
) : KnowledgeSource {

    /** The most recent raw retrieval outcome (status, mode, disclosures) — for the response path. */
    var lastResult: RagResult? = null
        private set

    override fun retrieve(utterance: String, coarseDomains: List<String>): KnowledgeContext? {
        val filter = capabilityFilterProvider()
        val result = rag.retrieve(
            RagQuery(
                text = utterance,
                vehicleScope = filter?.vehicleScope,
                capabilityFilter = filter,
            )
        )
        lastResult = result
        // Every non-EVIDENCE status degrades EXPLICITLY: no knowledge section in the
        // pack, disclosures preserved on [lastResult] (Phase 0.4 §21).
        if (result.status != RagStatus.EVIDENCE) return null
        return KnowledgeContext(
            chunks = result.evidence.map { evidence ->
                RetrievedChunk(
                    chunkId = evidence.chunkId,
                    // Authority reconciliation may already have happened upstream; the
                    // caveat, when present, rides the text (the spec §9 wire chunk has
                    // no caveat field).
                    text = evidence.capabilityCaveat?.let { "$it ${evidence.text}" } ?: evidence.text,
                    sourceDocId = evidence.documentId.toString(),
                    score = evidence.score,
                )
            }
        )
    }
}

/**
 * Builds a §9 [com.aurocopilot.rag.CapabilityFilter] from the CURRENT capability
 * registry — the §9 "capability-aware RAG" wiring. Feature ids AND categories are both
 * recognized (documents may be categorized either way).
 */
class RegistryCapabilityFilterProvider(
    private val registry: CapabilityRegistry,
    private val vehicleScope: String,
) {
    fun filter(): com.aurocopilot.rag.CapabilityFilter {
        val caps = registry.all
        return com.aurocopilot.rag.CapabilityFilter(
            vehicleScope = vehicleScope,
            supportedFeatures = (caps.filter { it.supported }.map { it.id } + caps.filter { it.supported }.map { it.category }).toSet(),
            allKnownFeatures = (caps.map { it.id } + caps.map { it.category }).toSet(),
        )
    }
}

/**
 * Fills the ContextAssembler's [ContextAssembler.UserPreferenceSource] seam with the
 * preference memory store (Sprint 5). Maps store entries to the spec §9 wire record;
 * §17 authority (explicit > inferred) is applied HERE — inside the adapter, before the
 * pack exists, so the pack can never contain a losing preference claim.
 *
 * An EMPTY store returns null ("no preferences this turn" — a valid §9 state), never an
 * empty UserContext masquerading as "checked, nothing there".
 */
class PreferenceUserSourceAdapter(
    private val store: PreferenceMemoryStore,
) : UserPreferenceSource {

    override fun preferences(): UserContext? {
        val entries = store.all()
        if (entries.isEmpty()) return null
        val reconciled = ContextAuthority.reconcilePreferences(entries)
        return UserContext(
            preferences = reconciled.survivors.mapValues { (_, entry) ->
                PreferenceRecord(
                    key = entry.key,
                    value = entry.value,
                    confidence = entry.confidence,
                    source = PreferenceSource.fromWire(entry.provenance.wireSource),
                )
            }
        )
    }
}
