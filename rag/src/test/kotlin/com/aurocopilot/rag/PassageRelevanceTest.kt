package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ADR-161: the relevance check and the single second search it triggers. */
class PassageRelevanceTest {

    private val amber = "An amber warning. Note the symbol and check the owner's manual."
    private val help = "When to get help. If a warning light is on, see warning lights."
    private val settings = "Changing settings. Cabin temperature, 16 to 30. Allowed ranges are fixed."
    private val texts = listOf(amber, help, settings, "Warning light colours.", "A warning light on the dashboard.")
    private val relevance = CorpusRelevance(texts)

    @Test
    fun `plurals meet and other words stay apart`() {
        for ((a, b) in listOf("range" to "ranges", "battery" to "batteries", "switch" to "switches", "gauge" to "gauges")) {
            assertEquals(CorpusRelevance.wordForm(a), CorpusRelevance.wordForm(b))
        }
        for (kept in listOf("gas", "press", "status", "analysis", "setting", "رفتار")) assertEquals(kept, CorpusRelevance.wordForm(kept))
    }

    @Test
    fun `the word that tells passages apart decides the order`() {
        val question = "what does an amber warning light mean"
        assertTrue(relevance.coverage(question, amber) == relevance.coverage(question, help), "equal without weights")
        assertTrue(relevance.grade(question, amber) > relevance.grade(question, help))
    }

    @Test
    fun `a word the documents never use lowers coverage by its share only`() {
        assertEquals(0.5, relevance.coverage("is the temperature zaroori", settings))
        assertEquals(0.0, relevance.coverage("who won the cricket match", settings))
        assertEquals(0.0, relevance.coverage("why is it not", settings), "function words alone cover nothing")
    }

    @Test
    fun `a diagnostic code is not counted as a missing word`() {
        assertEquals(1.0, relevance.coverage("P0420 warning", amber))
    }

    @Test
    fun `the rewriter adds the forms the corpus writes`() {
        assertEquals("temperature range ranges", WordFormQueryRewriter(texts).rewrite("what temperature range"))
    }

    private fun orchestrator(relevance: PassageRelevance?, texts: List<String>) = RagOrchestrator(
        corpus = RagFixtures.corpus(embeddingProvider = null, documents = texts.mapIndexed { i, t -> RagFixtures.raw("doc$i", t) }),
        embeddingProvider = null,
        queryRewriter = WordFormQueryRewriter(texts),
        relevance = relevance,
    )

    @Test
    fun `a weak first pass finds the passage written in another form`() {
        val result = orchestrator(relevance, texts).retrieve(RagQuery("allowed temperature range"))
        assertEquals(RagStatus.EVIDENCE, result.status)
        assertTrue("Changing settings" in result.evidence.first().text)
    }

    @Test
    fun `a question no passage covers is low relevance and says so`() {
        val result = orchestrator(relevance, texts).retrieve(RagQuery("cheapest hotel light tonight"))
        assertEquals(RagStatus.LOW_RELEVANCE, result.status)
        assertTrue(result.evidence.isEmpty())
        assertTrue(result.disclosures.any { it.startsWith("relevance check") })
    }

    @Test
    fun `a good first pass and an unbound check leave retrieval exactly as it was`() {
        val plain = orchestrator(null, texts).retrieve(RagQuery("amber warning"))
        assertFalse(plain.disclosures.any { it.startsWith("relevance check") })
        assertEquals(plain.evidence.map { it.text to it.score }, orchestrator(relevance, texts).retrieve(RagQuery("amber warning")).evidence.map { it.text to it.score })
    }
}
