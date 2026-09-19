package com.aurocopilot.app.engine

import com.aurocopilot.rag.EmbeddingProvider
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `ADR-039` (rung 23): the [EmbeddingProvider] adapter binding a locally-started llama.cpp
 * `llama-server` in **embeddings mode** over localhost HTTP (`/v1/embeddings`).
 *
 * ## Why this lives in `:app` and not in `:rag`
 *
 * `:rag` is pinned to pure Kotlin with no network imports (Phase 0.2 Part 27, mechanically
 * enforced by `ModuleBoundaryTest`'s offline guard). The port is `:rag`'s; the transport is
 * this module's — the same split as `LlamaServerInference` for the SLM port, and the reason
 * freeze principle 10 holds: nothing above the port knows which engine is bound.
 *
 * ## It is a MEASUREMENT CANDIDATE, never a selection
 *
 * The bound artifact is an **instruction-tuned generation model** (`gemma-2-2b-it` Q4_K_M),
 * not a retrieval embedding model. Using it here is deliberate and its purpose is the
 * opposite of a selection:
 *
 * - roadmap §30.7 / freeze rule 7 forbid selecting a production model without benchmarking,
 *   and the embedding cell in `MODEL_SELECTION_SCORECARD.md` is `OPEN — MODEL BENCHMARK`;
 * - a generation model is the *cheapest available* candidate to measure on this host (the
 *   artifact is already present and already bound for the SLM rung), and measuring the
 *   candidate in hand is what ADR-028 → ADR-031 did for the SLM;
 * - one measured candidate is EVIDENCE, not a selection — a refuted candidate is a first-class
 *   result in this repo (ADR-031 removed a whole fine-tuning track, ADR-034 refused a prompt
 *   change, on measurements of exactly this kind).
 *
 * Nothing here changes the scorecard's cell. Whatever the number turns out to be, it is
 * recorded as one row against one dataset version.
 *
 * ## Fail-closed contract
 *
 * Unreachable server, connection refused, non-2xx, unparseable body, missing or empty vector,
 * or a dimension that disagrees with an earlier call — all **throw**. There is no fallback, no
 * retry, no zero-vector substitution. `HybridRetriever` is what maps a throw onto
 * `LEXICAL_FALLBACK` (Phase 0.4 §21), and it does so with a recorded degradation rather than
 * silently — so the failure path stays visible even when it is tolerated.
 *
 * The dimension latch is the one non-obvious check: `VectorIndex.cosine` requires equal-length
 * vectors, so a server answering with the wrong model's shape would otherwise surface as a
 * confusing arithmetic error somewhere else. It is refused at the boundary instead, which also
 * catches the common operational mistake of pointing at a server started with a different GGUF.
 *
 * ## Runbook (the artifact and the server stay outside the repo, as with the SLM rung)
 *
 * ```bash
 * llama-server -m C:/Users/me/aaos-eval/gemma-2-2b-it-Q4_K_M.gguf --port 8082 --embeddings --pooling mean
 * ```
 *
 * `--embeddings` is required: without it the endpoint does not exist and every call 404s. Pass
 * `--base-url` explicitly rather than relying on the default — port 8080 is contested on this
 * project's hosts (the SLM eval README records that lesson).
 *
 * @param baseUrl llama-server base URL
 * @param model the model identifier the server was started with, sent verbatim
 * @param expectedDimensions the shape expected, when the caller knows it; a mismatch fails
 *   closed immediately rather than at the first cosine
 */
class LlamaServerEmbeddingProvider(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val model: String = LlamaServerInference.MODEL_ID,
    private val expectedDimensions: Int? = null,
) : EmbeddingProvider {

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * First dimension observed on the wire. Every later call must agree, so a server swap or a
     * mixed-dimension client is refused at the boundary rather than corrupting a vector index.
     */
    @Volatile
    private var observedDimensions: Int? = null

    override fun embed(text: String): FloatArray {
        require(text.isNotBlank()) { "LlamaServerEmbeddingProvider.embed: refusing to embed blank text" }

        val body = buildString {
            append("{\"model\":").append(LlamaServerInference.jsonString(model))
            append(",\"input\":").append(LlamaServerInference.jsonString(text))
            append("}")
        }

        val request = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl.trimEnd('/') + EMBEDDINGS_PATH))
            .timeout(Duration.ofSeconds(REQUEST_TIMEOUT_SECONDS))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()

        val response: HttpResponse<String> = try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (failure: Exception) {
            // Uniform failure shape: refused / timeout / reset all mean "engine unreachable".
            throw IllegalStateException(
                "llama-server (embeddings) unreachable at $baseUrl: " +
                    "${failure::class.simpleName}: ${failure.message}",
                failure,
            )
        }
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException(
                "llama-server (embeddings) responded HTTP ${response.statusCode()}: " +
                    "${response.body().take(200)}" +
                    if (response.statusCode() == 404) {
                        " — a 404 here usually means the server was started WITHOUT --embeddings"
                    } else {
                        ""
                    },
            )
        }

        val decoded = try {
            json.decodeFromString<EmbeddingsResponse>(response.body())
        } catch (failure: Exception) {
            throw IllegalStateException(
                "llama-server embeddings response was not parseable: " +
                    "${failure::class.simpleName}: ${failure.message?.take(200)}",
                failure,
            )
        }

        val vector = decoded.data?.firstOrNull()?.embedding
            ?.takeIf { it.isNotEmpty() }
            ?: throw IllegalStateException(
                "llama-server embeddings response carried no data[0].embedding"
            )

        if (vector.any { !it.isFinite() }) {
            throw IllegalStateException(
                "llama-server returned a non-finite embedding component — refusing to index it"
            )
        }

        val dims = vector.size
        expectedDimensions?.let { expected ->
            if (dims != expected) {
                throw IllegalStateException(
                    "embedding dimension mismatch: expected $expected, got $dims — the server is " +
                        "probably running a different model than the one this run declares",
                )
            }
        }
        val previous = observedDimensions
        if (previous == null) {
            observedDimensions = dims
        } else if (previous != dims) {
            throw IllegalStateException(
                "embedding dimension changed mid-run: $previous then $dims — refusing to mix " +
                    "shapes in one index",
            )
        }
        return vector.toFloatArray()
    }

    /** OpenAI-shaped embeddings subset this adapter consumes. */
    @Serializable
    data class EmbeddingsResponse(val data: List<Item>? = null)

    @Serializable
    data class Item(val embedding: List<Float>? = null)

    companion object {
        /**
         * Deliberately NOT 8080: that port is contested on this project's hosts, and the SLM
         * eval runbook already records a collision caused by leaving it implicit. The caller is
         * expected to pass its own `--base-url`.
         */
        const val DEFAULT_BASE_URL: String = "http://127.0.0.1:8082"
        const val EMBEDDINGS_PATH: String = "/v1/embeddings"

        const val CONNECT_TIMEOUT_SECONDS: Long = 5

        /** Generous: a cold server may still be loading weights when the first call arrives. */
        const val REQUEST_TIMEOUT_SECONDS: Long = 120
    }
}
