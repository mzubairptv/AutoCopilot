package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Capability-filter edge cases for [RagOrchestrator] that the main retrieval tests do not
 * explicitly cover.
 */
class RagOrchestratorCapabilityFilterTest {

    private val orchestrator = RagOrchestrator(RagFixtures.corpus(), HashingEmbeddingProvider())

    @Test
    fun emptySupportedFeaturesRejectsAllVehicleScopedClaims() {
        val filter = CapabilityFilter(
            vehicleScope = "VIN-X",
            supportedFeatures = emptySet(),
            allKnownFeatures = setOf("ECO", "HVAC", "SEAT_VENTILATION"),
        )
        val result = orchestrator.retrieve(
            RagQuery(text = "how does seat ventilation work", capabilityFilter = filter),
        )
        // Vehicle-scoped evidence for any feature should be rejected when supportedFeatures is empty.
        assertTrue(result.evidence.none { it.vehicleScope == "VIN-X" })
    }

    @Test
    fun noCategoryMatchPassesUnfiltered() {
        // Evidence with category=null (generic docs) should not be filtered regardless of features.
        val filter = CapabilityFilter(
            vehicleScope = "VIN-X",
            supportedFeatures = setOf("HVAC"),
            allKnownFeatures = setOf("HVAC"),
        )
        val result = orchestrator.retrieve(
            RagQuery(text = "what does eco mode do", capabilityFilter = filter),
        )
        // Generic ECO docs without vehicle scope survive even if ECO is not in supportedFeatures
        // (they are generic, not vehicle-scoped claims).
        assertEquals(RagStatus.EVIDENCE, result.status)
    }

    @Test
    fun nullCapabilityFilterPassesAll() {
        val result = orchestrator.retrieve(
            RagQuery(text = "how does seat ventilation work", capabilityFilter = null),
        )
        assertEquals(RagStatus.EVIDENCE, result.status)
        // No capability caveat should be present when no filter is applied.
        assertTrue(result.evidence.all { it.capabilityCaveat == null })
    }

    @Test
    fun lowRelevanceThresholdRejectsAll() {
        // With an impossibly high minRelevanceScore, even matching evidence is treated as
        // LOW_RELEVANCE — scores are cosine similarity (max 1.0), so 2.0 is unreachable.
        val strictOrchestrator = RagOrchestrator(
            RagFixtures.corpus(),
            HashingEmbeddingProvider(),
            RagOrchestrator.Config(minRelevanceScore = 2.0),
        )
        val result = strictOrchestrator.retrieve(
            RagQuery(text = "what does eco mode do"),
        )
        assertEquals(RagStatus.LOW_RELEVANCE, result.status)
        assertTrue(result.evidence.isEmpty())
    }

    @Test
    fun minRelevanceScoreAtExactBoundary() {
        // With a minRelevanceScore of 0.0, everything passes (even low-scoring evidence).
        val permissiveOrchestrator = RagOrchestrator(
            RagFixtures.corpus(),
            HashingEmbeddingProvider(),
            RagOrchestrator.Config(minRelevanceScore = 0.0),
        )
        val result = permissiveOrchestrator.retrieve(
            RagQuery(text = "what does eco mode do"),
        )
        assertEquals(RagStatus.EVIDENCE, result.status)
        assertTrue(result.evidence.isNotEmpty())
    }
}
