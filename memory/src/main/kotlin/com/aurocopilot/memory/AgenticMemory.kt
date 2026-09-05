package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.requireSchemaVersion
import java.time.Instant

/**
 * L4 Agentic Memory (Phase 0.4 §15): the agent's WORKFLOW/checkpoint state store.
 *
 * §15's separation, binding here:
 *  - graph/checkpoint state = SHORT-LIVED workflow execution state (this store);
 *  - structured memory (the other three stores) = persistent user/vehicle facts.
 * A checkpoint must never become the canonical business database, and L7 domain state
 * must never depend on graph checkpoints — the checkpoint payload is an opaque,
 * workflow-scoped string map for exactly that reason.
 *
 * This is the `agent_checkpoint_store` logical store of Phase 0.4 §19. Its lifecycle
 * (§18) is distinct from the other three stores: checkpoints are saved mid-workflow,
 * reloaded on resume, and CLEARED on completion/failure — they carry no retention
 * promise.
 */
data class AgenticCheckpoint(
    val schemaVersion: Int,
    val threadId: String,
    val stepIndex: Int,
    val state: Map<String, String>,
    val savedAt: Instant,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(threadId.isNotBlank()) { "AgenticCheckpoint.threadId must not be blank" }
        require(stepIndex >= 0) { "AgenticCheckpoint.stepIndex must be >= 0, was: $stepIndex" }
    }
}

/**
 * Port for the agentic checkpoint store. Deliberately minimal: save latest, load
 * latest, clear — graph workflows resume from the LAST checkpoint of a thread, not
 * from a checkpoint history.
 */
interface AgenticMemoryStore {
    /** Saves (insert or overwrite) the latest checkpoint for the checkpoint's thread. */
    fun saveCheckpoint(checkpoint: AgenticCheckpoint)

    /** The latest checkpoint for [threadId], or null when none exists. */
    fun loadCheckpoint(threadId: String): AgenticCheckpoint?

    /** Clears one thread's checkpoint. Returns true iff one existed. */
    fun clearCheckpoint(threadId: String): Boolean

    /** Clears every checkpoint (workflow cleanup / full-scope deletion). */
    fun clearAll()
}

/** In-memory checkpoint store (Phase 0.4 §19: physical engine is an implementation choice). */
class InMemoryAgenticMemoryStore : AgenticMemoryStore {
    private val checkpoints = LinkedHashMap<String, AgenticCheckpoint>()

    override fun saveCheckpoint(checkpoint: AgenticCheckpoint) {
        checkpoints[checkpoint.threadId] = checkpoint
    }

    override fun loadCheckpoint(threadId: String): AgenticCheckpoint? = checkpoints[threadId]

    override fun clearCheckpoint(threadId: String): Boolean = checkpoints.remove(threadId) != null

    override fun clearAll() = checkpoints.clear()
}
