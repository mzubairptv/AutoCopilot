package com.aurocopilot.memory

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * The four logical stores this module owns (Phase 0.4 §19). The enum is CLOSED — the set of
 * stores is a compile-time fact rather than a string convention — and each constant carries
 * the §19 logical store name verbatim, which doubles as the on-disk file name. A file found
 * on disk therefore names its own logical store, and [MemorySnapshotCodec] rejects a
 * snapshot whose header names a different store than the one being read.
 *
 * §19 lists seven logical stores; the other three (`knowledge_documents`,
 * `knowledge_chunks`, `knowledge_index_metadata`) belong to the RAG half of L4 and are not
 * this module's to persist (memory is NOT RAG, Phase 0 Refinement §17).
 */
enum class MemoryStoreId(val logicalName: String) {
    CONVERSATION("conversation_store"),
    PREFERENCE("preference_store"),
    VEHICLE_MEMORY("vehicle_memory_store"),
    AGENTIC_CHECKPOINT("agent_checkpoint_store"),
}

/**
 * The durable-storage seam for L4 memory (Phase 0.4 §19: "the exact database technology
 * remains an implementation choice").
 *
 * The seam is deliberately BYTE-oriented and knows nothing about records: encoding is
 * [MemorySnapshotCodec]'s job, and choosing a physical engine is this interface's. That
 * split is what lets the same four stores sit on a directory of files today and on a
 * single embedded database engine later without touching store logic — §19's "separate
 * logical storage even if the physical implementation later uses one database engine".
 *
 * ## Atomicity is the engine's obligation, not the caller's
 *
 * Phase 0.4 §18 requires that updates be "versioned and atomic". [write] must therefore be
 * all-or-nothing: after a failed or interrupted [write], a subsequent [read] must return
 * either the previous complete payload or the new complete payload — never a prefix, a
 * suffix, or a mixture. A caller that finds a torn snapshot has no correct recovery, so the
 * engine must make torn snapshots unobservable rather than asking callers to detect them.
 *
 * ## Fail-closed
 *
 * Implementations MUST NOT swallow failures. A [write] that cannot be completed atomically
 * throws; it does not report success, and it does not degrade to a non-atomic write. Losing
 * a memory write silently is worse than failing loudly, because the caller's in-memory state
 * would then disagree with disk and the disagreement would surface only after a restart.
 */
interface MemoryStorage {

    /** The stored payload for [store], or null when nothing has been stored yet. */
    fun read(store: MemoryStoreId): ByteArray?

    /**
     * Atomically replaces the payload for [store]. Throws on failure; never partially
     * applies (see the interface KDoc).
     */
    fun write(store: MemoryStoreId, payload: ByteArray)

    /** Removes [store]'s payload. Idempotent: removing an absent store is not an error. */
    fun delete(store: MemoryStoreId)

    /** The stores currently holding a payload. */
    fun stores(): Set<MemoryStoreId>
}

/**
 * File-backed [MemoryStorage] (Phase 0.4 §19): one file per logical store under [root].
 *
 * Pure Kotlin/JVM via `java.nio` — no Android, no database engine, no network. This keeps
 * `:memory` buildable and testable on a plain JVM (the ModuleBoundaryTest pins that), which
 * matters because the four stores are the part of L4 that must work identically on the host
 * research rung and on the device.
 *
 * ## Why write-to-temp-then-move
 *
 * §18's "atomic" cannot be satisfied by opening the target file and writing into it: a
 * process death or a full disk mid-write leaves a truncated file that is still readable, and
 * the store would then load a partial history as if it were complete — silently. Instead
 * every [write] goes to a fresh temp file in the SAME directory (same filesystem, so the
 * move is a real rename and not a copy), is flushed to the platter with [FileChannel.force],
 * and only then is moved onto the target with [StandardCopyOption.ATOMIC_MOVE]. A reader
 * therefore observes the old payload or the new one, never an intermediate.
 *
 * The `force(true)` before the move is deliberate: without it the rename can be durable
 * while the temp file's CONTENTS are still in the page cache, which would produce exactly
 * the empty-or-truncated snapshot this design exists to prevent.
 *
 * @param root directory holding one file per [MemoryStoreId]. Created if absent.
 */
class FileMemoryStorage(private val root: Path) : MemoryStorage {

    init {
        Files.createDirectories(root)
    }

    private fun pathFor(store: MemoryStoreId): Path = root.resolve(store.logicalName)

    override fun read(store: MemoryStoreId): ByteArray? {
        val path = pathFor(store)
        return if (Files.exists(path)) Files.readAllBytes(path) else null
    }

    override fun write(store: MemoryStoreId, payload: ByteArray) {
        val target = pathFor(store)
        // Same directory => same filesystem => ATOMIC_MOVE is a rename, not a copy.
        val temp = Files.createTempFile(root, "${store.logicalName}.", ".tmp")
        try {
            FileChannel.open(temp, StandardOpenOption.WRITE).use { channel ->
                val buffer = ByteBuffer.wrap(payload)
                while (buffer.hasRemaining()) {
                    channel.write(buffer)
                }
                // Durability barrier: the bytes must be on the platter BEFORE the rename
                // that publishes them, or the rename can outrun the data.
                channel.force(true)
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (t: Throwable) {
            // Leave the PREVIOUS payload in place and drop the partial temp file. The
            // caller sees the failure; nothing half-written is published.
            runCatching { Files.deleteIfExists(temp) }
            throw t
        }
    }

    override fun delete(store: MemoryStoreId) {
        Files.deleteIfExists(pathFor(store))
    }

    override fun stores(): Set<MemoryStoreId> =
        MemoryStoreId.entries.filter { Files.exists(pathFor(it)) }.toSet()
}
