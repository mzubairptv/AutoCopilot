package com.aurocopilot.rag

import java.util.UUID

/**
 * Deterministic chunker (Phase 0.4 §18 "Chunk" lifecycle step): fixed-size character
 * windows with paragraph/sentence-preferred cut points and overlap between consecutive
 * chunks. Fully deterministic — same input, same chunks, same ids given the same id
 * source.
 *
 * Chunking quality is a Phase 0.4 §25 data-quality variable; the STRUCTURE here
 * (bounded chunks, overlap, deterministic) is the load-bearing part, the tuning is
 * open (Phase 0.6 evaluation hooks: retrieval recall/precision).
 */
class Chunker(
    private val maxChunkChars: Int = DEFAULT_MAX_CHARS,
    private val overlapChars: Int = DEFAULT_OVERLAP_CHARS,
) {
    init {
        require(maxChunkChars > 0) { "maxChunkChars must be > 0" }
        require(overlapChars >= 0 && overlapChars < maxChunkChars) {
            "overlapChars must be in [0, maxChunkChars)"
        }
    }

    /**
     * Splits [text] into chunks carrying [metadata], all referencing [documentId].
     * Cut points prefer the last paragraph break, then sentence end, inside the window;
     * hard cut only when no boundary exists.
     */
    fun chunk(text: String, documentId: UUID, metadata: DocumentMetadata, ids: () -> UUID = { UUID.randomUUID() }): List<Chunk> {
        val normalized = text.trim()
        require(normalized.isNotEmpty()) { "chunk: text must not be blank" }
        if (normalized.length <= maxChunkChars) {
            return listOf(Chunk(chunkId = ids(), documentId = documentId, text = normalized, metadata = metadata))
        }

        val chunks = ArrayList<Chunk>()
        var start = 0
        while (start < normalized.length) {
            val windowEnd = minOf(start + maxChunkChars, normalized.length)
            val end = if (windowEnd == normalized.length) {
                windowEnd
            } else {
                cutPoint(normalized, start, windowEnd)
            }
            val piece = normalized.substring(start, end).trim()
            if (piece.isNotEmpty()) {
                chunks.add(Chunk(chunkId = ids(), documentId = documentId, text = piece, metadata = metadata))
            }
            if (end >= normalized.length) break
            start = maxOf(end - overlapChars, start + 1)
        }
        return chunks
    }

    /** Prefers the last '\n\n' inside the window, then the last '. ' — else the window end. */
    private fun cutPoint(text: String, start: Int, windowEnd: Int): Int {
        val window = text.substring(start, windowEnd)
        val paragraph = window.lastIndexOf("\n\n")
        if (paragraph > MIN_USEFUL_CUT) return start + paragraph + 1
        val sentence = window.lastIndexOf(". ")
        if (sentence > MIN_USEFUL_CUT) return start + sentence + 1
        return windowEnd
    }

    companion object {
        const val DEFAULT_MAX_CHARS = 800
        const val DEFAULT_OVERLAP_CHARS = 100
        private const val MIN_USEFUL_CUT = 40
    }
}
