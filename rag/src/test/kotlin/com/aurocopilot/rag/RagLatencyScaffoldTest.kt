package com.aurocopilot.rag

import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sprint 8 deterministic-leg latency scaffold (roadmap §26 "performance profiling"; ADR-021
 * D5). Measures the RAG hybrid-retrieval leg on the deterministic fixtures so a real corpus
 * and the Phase 0.6 models (Sprint 9) can be compared against a running harness.
 *
 * What this scaffold IS: a wiring check that the retrieve leg executes N times and reports
 * mean/p50/p95 of the pure-JVM path (tokenize -> lexical + vector fusion -> rerank).
 * What it is NOT: no latency thresholds are asserted (a real corpus is an on-device Phase 0.6
 * measurement); nothing is optimized; no model is compared.
 */
class RagLatencyScaffoldTest {

    private fun percentile(sorted: List<Long>, p: Double): Long =
        sorted[((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)]

    private fun chunk(text: String) = Chunk(
        documentId = RagFixtures.ids.next(),
        chunkId = RagFixtures.ids.next(),
        text = text,
        metadata = RagFixtures.metadata(),
    )

    @Test
    fun `hybrid retrieval leg runs N times and reports latencies - wiring check only`() {
        val provider = HashingEmbeddingProvider()
        val chunks = buildList {
            repeat(40) { index ->
                add(chunk("HVAC fan speed and recirculation setting documentation entry $index."))
            }
            add(chunk("ECO mode saves fuel by reducing compressor load."))
            add(chunk("Recirculation blocks outside air and eco related context."))
        }
        val retriever = HybridRetriever(
            lexicalIndex = LexicalIndex.build(chunks),
            vectorIndex = VectorIndex.build(chunks, provider),
            embeddingProvider = provider,
        )

        val n = 200
        val samples = ArrayList<Long>(n)
        repeat(n) {
            val t0 = System.nanoTime()
            val result = retriever.retrieve("ECO mode", 3)
            val elapsed = System.nanoTime() - t0
            // Wiring check only — the harness must actually retrieve every iteration.
            assertEquals(HybridRetriever.HybridRetrievalMode.HYBRID, result.mode)
            assertTrue(result.ranked.isNotEmpty())
            samples.add(elapsed)
        }

        val sorted = samples.sorted()
        val meanMicros = samples.average() / 1_000.0
        println(
            "RAG hybrid retrieve (pure-JVM fixtures, n=$n): mean=${meanMicros.roundToLong()}us " +
                "p50=${percentile(sorted, 0.5) / 1_000}us p95=${percentile(sorted, 0.95) / 1_000}us",
        )
        assertTrue(percentile(sorted, 0.95) > 0, "wiring check: p95 latency must be measurable")
    }
}
