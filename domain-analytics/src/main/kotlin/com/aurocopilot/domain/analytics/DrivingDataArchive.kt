package com.aurocopilot.domain.analytics

import java.io.Writer
import java.time.Instant

/**
 * ACR-D1 (ADR-118): one archived observation — a metric's value as the vehicle reported it, at the
 * time it was observed. A value that was NOT observed is never an [ArchivedSample]: there are no
 * zero or NaN fillers, and errors are not archived.
 */
data class ArchivedSample(
    val metricId: String,
    val value: Double,
    /** The capability's own unit (ADR-109), or null when it names none. */
    val unit: String?,
    val timestamp: Instant,
    /** Where the reading came from: the graph's data origin (PLATFORM, OBD_ADAPTER, SIMULATED). */
    val source: String,
) {
    init {
        require(metricId.isNotBlank()) { "ArchivedSample.metricId must not be blank" }
        require(!value.isNaN() && !value.isInfinite()) { "ArchivedSample.value must be a finite observation" }
    }
}

/** What a read returned, and what it could not read — disclosed, never silently dropped. */
data class ArchiveReadResult(
    val samples: List<ArchivedSample>,
    /** One line per chunk that could not be opened or parsed (path and class name only). */
    val problems: List<String> = emptyList(),
)

/** The outcome of a CSV export: rows written, and chunks that could not be read. */
data class ArchiveExportResult(val rows: Int, val problems: List<String> = emptyList())

/** What the cockpit states about the archive. */
data class ArchiveStatus(
    val sizeBytes: Long,
    val chunks: Int,
    val oldest: Instant?,
    /** Chunks removed because the size cap was reached (oldest first), since the app started. */
    val evictedForCap: Int,
    /** The last write that failed (class name only), or null — stated, never silently lost. */
    val lastWriteFailure: String? = null,
    /** Chunks that could not be opened and were set aside (kept, swept by retention, erased with the rest). */
    val setAside: Int = 0,
) {
    /** Whether anything at all is on disk — the condition for offering Erase. */
    val anythingKept: Boolean get() = chunks > 0 || setAside > 0
}

/**
 * ACR-D1: the opt-in, encrypted, downsampled store of the vehicle's time series. Every member is
 * fail-closed:
 * - [append] while the driver has not opted in is a no-op (the implementation is told by its owner);
 * - an unreadable chunk is reported in [ArchiveReadResult.problems], never presented as "no data";
 * - [erase] removes the key and every file, so nothing kept before can be read again.
 *
 * It is also a [RetentionTarget]: the ADR-089 sweep calls [removeBefore] with the driver's period, and a
 * [SignalRetentionTarget]: ACR-D5 removes the signals the driver limited, up to each limit's cutoff.
 */
interface SampleArchive : RetentionTarget, SignalRetentionTarget {
    /** Adds observations (they are downsampled and sealed by the implementation). */
    fun append(samples: List<ArchivedSample>)

    /** Writes anything buffered to disk now (the app is going to the background). */
    fun flush()

    /** Guardian G3: drops what is buffered and not yet written (the driver turned driving data off). */
    fun discardPending()

    /** Samples with `from <= timestamp < to`, optionally only for [metricIds]. */
    fun read(from: Instant, to: Instant, metricIds: Set<String>? = null): ArchiveReadResult

    /** Deletes the key and every chunk. Returns the number of chunks deleted. */
    fun erase(): Int

    /**
     * Streams `timestamp_utc,metric_id,value,unit,source` rows for `from <= t < to` into [out],
     * decrypting one chunk at a time. Nothing is staged in plaintext on disk.
     */
    fun exportCsv(from: Instant, to: Instant, out: Writer): ArchiveExportResult

    fun status(): ArchiveStatus
}
