package com.aurocopilot.rag

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rung 23 (`ADR-039`) — the coverage reranker, tested directly.
 *
 * Two things need pinning here, and the benchmark can pin neither:
 *
 * 1. **It is not broken.** The retrieval matrix reported `hybrid+reranker` identical to
 *    `hybrid` on BOTH datasets. That is a legitimate outcome on out-of-vocabulary queries
 *    (tested below) — but "identical to no reranker" is also exactly what a reranker that
 *    silently does nothing looks like. These tests show it reordering in cases where it must.
 * 2. **Its inertness is a property, not an accident.** When no query term appears in any
 *    candidate, coverage and proximity are both zero and the prior preserves the incoming
 *    order. That is asserted, so the next reader does not have to re-derive why the matrix
 *    rows matched.
 */
class QueryCoverageRerankerTest {

    private fun chunk(id: String, text: String) = Chunk(
        documentId = UUID.nameUUIDFromBytes("doc-$id".toByteArray()),
        chunkId = UUID.nameUUIDFromBytes("chunk-$id".toByteArray()),
        text = text,
        metadata = DocumentMetadata(
            vehicleScope = null,
            category = null,
            language = "en",
            documentVersion = "1.0",
            sourceType = "test",
            trustLevel = TrustLevel.PROJECT_AUTHORED,
            publicationDate = null,
        ),
    )

    /**
     * The reordering proof: the candidate the RETRIEVER preferred has half the query's terms,
     * while a lower-ranked candidate covers all of them. Coverage weight must flip the order —
     * if this ever stops happening the reranker has become a pass-through.
     */
    @Test
    fun `full coverage outranks a higher-scoring partial match`() {
        val partial = ScoredChunk(chunk("partial", "cabin noise levels"), score = 1.0f)
        val complete = ScoredChunk(chunk("complete", "cabin temperature control thermostat setting"), score = 0.5f)

        val reranked = QueryCoverageReranker()
            .rerank("cabin temperature control thermostat", listOf(partial, complete))

        assertEquals(
            complete.chunk.chunkId,
            reranked.first().chunk.chunkId,
            "the higher-coverage candidate must be promoted over the retriever's favourite",
        )
    }

    /** Adjacent matches must beat the same matches scattered — the positional signal. */
    @Test
    fun `proximity promotes adjacent matches over scattered ones`() {
        val scattered = ScoredChunk(chunk("scattered", "seat height adjustment and separately ventilation grille"), score = 1.0f)
        val adjacent = ScoredChunk(chunk("adjacent", "seat ventilation"), score = 1.0f)

        val reranked = QueryCoverageReranker().rerank("seat ventilation", listOf(scattered, adjacent))

        assertEquals(
            adjacent.chunk.chunkId,
            reranked.first().chunk.chunkId,
            "‘seat ventilation’ adjacent must outrank the same two terms far apart (window 2 vs window 6)",
        )
    }

    /**
     * The documented reason the matrix's reranker rows matched the unreranked rows: on a
     * paraphrased query no candidate contains any query term, so both lexical signals are zero
     * and only the prior remains — which is the incoming order. A LEXICAL reranker cannot help
     * a query whose words are absent; only a model can.
     */
    @Test
    fun `when no candidate contains a query term the incoming order is preserved`() {
        val first = ScoredChunk(chunk("first", "lowering the cabin air temperature"), score = 0.9f)
        val second = ScoredChunk(chunk("second", "media loudness dial"), score = 0.4f)

        val reranked = QueryCoverageReranker().rerank("make it colder in here", listOf(first, second))

        assertEquals(
            listOf(first.chunk.chunkId, second.chunk.chunkId),
            reranked.map { it.chunk.chunkId },
            "with zero coverage and zero proximity the prior must preserve the incoming order",
        )
    }

    @Test
    fun `ordering is total and deterministic for equal scores`() {
        val a = ScoredChunk(chunk("aaa", "seat"), score = 1.0f)
        val b = ScoredChunk(chunk("bbb", "seat"), score = 1.0f)

        val once = QueryCoverageReranker().rerank("seat", listOf(a, b)).map { it.chunk.chunkId }
        val twice = QueryCoverageReranker().rerank("seat", listOf(a, b)).map { it.chunk.chunkId }

        assertEquals(once, twice, "identical input must produce identical output")
        assertEquals(
            once.sorted(),
            once,
            "chunks with identical evidence tie on score and must therefore be ordered by chunkId, not by input order",
        )
    }

    @Test
    fun `degenerate inputs are returned unchanged rather than guessed at`() {
        val reranker = QueryCoverageReranker()
        val candidates = listOf(ScoredChunk(chunk("x", "anything at all"), score = 1.0f))

        assertEquals(emptyList(), reranker.rerank("seat", emptyList()))
        assertEquals(candidates, reranker.rerank("", candidates), "an empty query carries no evidence to rerank on")
        // A query of pure function words tokenizes to terms that simply are not present.
        val punctuationOnly = reranker.rerank("?!", candidates)
        assertEquals(candidates.map { it.chunk.chunkId }, punctuationOnly.map { it.chunk.chunkId })
        assertTrue(punctuationOnly.first().score > 0f, "the prior still scores")
    }

    @Test
    fun `weights are validated at construction`() {
        runCatching { QueryCoverageReranker(coverageWeight = -1.0) }
            .onSuccess { throw AssertionError("a negative weight must be refused at construction") }
        runCatching { QueryCoverageReranker(coverageWeight = 0.0, proximityWeight = 0.0, priorWeight = 0.0) }
            .onSuccess { throw AssertionError("an all-zero weighting must be refused — it would erase the ranking") }
    }

    /** ADR-149: a function word in the question does not change which chunk ranks first. */
    @Test
    fun `filler words do not change the ranking`() {
        val idle = chunk("idle", "Idle time. Seconds during the trip at or below 0.3 m/s are counted as idle time.")
        val overview = chunk("overview", "It can answer questions about the trip, the score and the car, and how the app is used.")
        val candidates = listOf(ScoredChunk(overview, 1.0f), ScoredChunk(idle, 0.9f))
        val reranker = QueryCoverageReranker()
        val plain = reranker.rerank("how is idle time calculated", candidates).first().chunk.chunkId
        val withThe = reranker.rerank("how is the idle time calculated", candidates).first().chunk.chunkId
        assertEquals(idle.chunkId, plain)
        assertEquals(plain, withThe)
    }
}
