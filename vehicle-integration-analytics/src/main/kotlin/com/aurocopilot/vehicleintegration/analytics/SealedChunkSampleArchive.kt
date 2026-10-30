package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.ArchiveExportResult
import com.aurocopilot.domain.analytics.ArchiveReadResult
import com.aurocopilot.domain.analytics.ArchiveStatus
import com.aurocopilot.domain.analytics.ArchivedSample
import com.aurocopilot.domain.analytics.SampleArchive
import com.aurocopilot.domain.analytics.StoreCipher
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.Writer
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * ACR-D1 (ADR-118): the driving-data archive — one sealed chunk per minute of driving.
 *
 * Layout under [root]: `samples/YYYY/MM/DD/HHMM.chunk` (UTC). The key's custody lives beside it
 * (`custody/`, the composition root's concern), so [erase] — which deletes [root] — removes the key
 * with the data, and nothing kept before can be read again.
 *
 * Every chunk is sealed through [cipher] (AES-256-GCM under the Keystore-wrapped key on a device,
 * ADR-040/092). The chunk's own relative path is written INSIDE the authenticated plaintext and
 * checked on read: a chunk moved to another minute is refused (the provider has no AAD parameter,
 * so the path rides in the sealed payload, which GCM authenticates just the same).
 *
 * Plaintext (before sealing), formatVersion 1:
 * ```
 * formatVersion u8 | path (u16 len + UTF-8) | vehicleScope (u8 len + UTF-8) | chunkStartEpochMs i64 | seriesCount u8
 * per series: metricId (u8 len + UTF-8) | unit (u8 len + UTF-8, 0xFF = none) | source (u8 len + UTF-8)
 *             | sampleCount u16 | sampleCount × ( deltaMs varint from the previous sample | value float32 )
 * ```
 * Downsampled at write ([DrivingDataDownsampling]): 1 Hz fast signals, 0.1 Hz slow ones, gear and
 * ignition on change. A [maxBytes] cap evicts the oldest chunks first and counts them.
 *
 * Opt-in is the OWNER's job: the composition root only calls [append] while the driver keeps
 * driving data on (`RetentionPolicy.drivingData != null`).
 */
class SealedChunkSampleArchive(
    private val root: Path,
    private val vehicleScope: String,
    /** Opened lazily on first use, and again after [erase] (a fresh key: the old one was deleted). */
    private val cipherFactory: () -> StoreCipher,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val downsampling: DrivingDataDownsampling = DrivingDataDownsampling(),
) : SampleArchive {

    private val lock = Any()
    private var cipher: StoreCipher? = null
    private val samplesDir: Path get() = root.resolve("samples")

    /** The minute being collected, and its samples by series key. */
    private var bufferMinute: Long? = null
    private val buffer = LinkedHashMap<SeriesKey, MutableList<ArchivedSample>>()
    private val lastChangeOnly = HashMap<String, Double>()
    private var evictedForCap = 0
    private var lastWriteFailure: String? = null
    private var setAside = 0

    private data class SeriesKey(val metricId: String, val unit: String?, val source: String)

    private fun cipher(): StoreCipher = cipher ?: cipherFactory().also { cipher = it }

    override fun append(samples: List<ArchivedSample>) = synchronized(lock) {
        for (sample in samples.sortedBy { it.timestamp }) {
            val minute = minuteOf(sample.timestamp)
            if (bufferMinute != null && minute != bufferMinute) flushLocked()
            bufferMinute = minute
            accept(sample)
        }
    }

    private fun accept(sample: ArchivedSample) {
        val rule = downsampling.ruleFor(sample.metricId)
        val series = buffer.getOrPut(SeriesKey(sample.metricId, sample.unit, sample.source)) { mutableListOf() }
        when (rule) {
            is DrivingDataDownsampling.Rule.OnChange -> {
                if (lastChangeOnly[sample.metricId] == sample.value) return
                lastChangeOnly[sample.metricId] = sample.value
                series += sample
            }
            is DrivingDataDownsampling.Rule.Bucket -> {
                val bucket = sample.timestamp.toEpochMilli() / rule.millis
                val last = series.lastOrNull()
                // The LAST value in each bucket is kept: a newer observation replaces the bucket's.
                if (last != null && last.timestamp.toEpochMilli() / rule.millis == bucket) {
                    series[series.lastIndex] = sample
                } else {
                    series += sample
                }
            }
        }
    }

    override fun flush() = synchronized(lock) { flushLocked() }

    override fun discardPending(): Unit = synchronized(lock) {
        buffer.clear()
        bufferMinute = null
        lastChangeOnly.clear()
    }

    private fun flushLocked() {
        val minute = bufferMinute ?: return
        if (buffer.values.all { it.isEmpty() }) {
            buffer.clear()
            bufferMinute = null
            return
        }
        try {
            writeMinute(minute)
            lastWriteFailure = null
        } catch (e: Exception) {
            // Fail closed and stated: the minute is dropped (never half-written), the cause is shown.
            lastWriteFailure = e.javaClass.simpleName
            throw e
        } finally {
            buffer.clear()
            bufferMinute = null
        }
        enforceCap()
    }

    private fun writeMinute(minute: Long) {
        val path = chunkPath(minute)
        // A chunk for this minute may already exist (the app restarted inside the minute, or the
        // clock went back): merge, never overwrite what was kept.
        // Guardian G1: open the key FIRST. A key failure (a Keystore refusal) then fails the write as a
        // whole and is stated — it is never mistaken for a bad chunk and never sets a good chunk aside.
        cipher()
        val existing = if (Files.exists(path)) {
            decodeChunk(path).getOrElse {
                // Fail closed: an existing chunk that cannot be opened is set aside under a name of its
                // own (never overwritten, even by a second failure), counted, swept and erased.
                var n = 1
                var aside = path.resolveSibling("${path.fileName}$UNREADABLE_SUFFIX")
                while (Files.exists(aside)) aside = path.resolveSibling("${path.fileName}$UNREADABLE_SUFFIX.${n++}")
                Files.move(path, aside)
                setAside++
                emptyList()
            }
        } else {
            emptyList()
        }
        val all = (existing + buffer.values.flatten()).sortedBy { it.timestamp }
        writeChunk(path, minute, all)
    }

    private fun writeChunk(path: Path, minute: Long, samples: List<ArchivedSample>) {
        val relative = root.relativize(path).toString().replace('\\', '/')
        val plain = encode(relative, minute, samples)
        Files.createDirectories(path.parent)
        val temp = path.resolveSibling(path.fileName.toString() + ".tmp")
        Files.write(temp, cipher().seal(plain))
        try {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun enforceCap() {
        var size = chunkFiles().sumOf { Files.size(it) }
        if (size <= maxBytes) return
        for (oldest in chunkFiles()) {
            if (size <= maxBytes) break
            val bytes = Files.size(oldest)
            Files.deleteIfExists(oldest)
            size -= bytes
            evictedForCap++
        }
        pruneEmptyDirectories()
    }

    override fun read(from: Instant, to: Instant, metricIds: Set<String>?): ArchiveReadResult = synchronized(lock) {
        flushLocked()
        val problems = mutableListOf<String>()
        val samples = mutableListOf<ArchivedSample>()
        for (file in chunkFilesBetween(from, to)) {
            decodeChunk(file).fold(
                onSuccess = { chunk ->
                    samples += chunk.filter { s ->
                        !s.timestamp.isBefore(from) && s.timestamp.isBefore(to) && (metricIds == null || s.metricId in metricIds)
                    }
                },
                onFailure = { problems += "${root.relativize(file)}: ${it.javaClass.simpleName}" },
            )
        }
        ArchiveReadResult(samples.sortedBy { it.timestamp }, problems)
    }

    override fun exportCsv(from: Instant, to: Instant, out: Writer): ArchiveExportResult {
        // Guardian G6: the file list is taken under the lock; each chunk is then decrypted under the
        // lock but WRITTEN to the (possibly slow) document outside it, so recording never waits on it.
        val files = synchronized(lock) {
            flushLocked()
            chunkFilesBetween(from, to)
        }
        out.write("timestamp_utc,metric_id,value,unit,source\n")
        var rows = 0
        val problems = mutableListOf<String>()
        for (file in files) {
            // One chunk decrypted at a time, straight into the writer: no plaintext file is staged.
            synchronized(lock) { decodeChunk(file) }.fold(
                onSuccess = { chunk ->
                    for (s in chunk) {
                        if (s.timestamp.isBefore(from) || !s.timestamp.isBefore(to)) continue
                        out.write(csv(s.timestamp.toString()))
                        out.write(",")
                        out.write(csv(s.metricId))
                        out.write(",")
                        out.write(s.value.toString())
                        out.write(",")
                        out.write(csv(s.unit.orEmpty()))
                        out.write(",")
                        out.write(csv(s.source))
                        out.write("\n")
                        rows++
                    }
                },
                onFailure = { problems += "${root.relativize(file)}: ${it.javaClass.simpleName}" },
            )
        }
        out.flush()
        return ArchiveExportResult(rows, problems)
    }

    override fun removeBefore(cutoff: Instant): Int = synchronized(lock) {
        flushLocked()
        var removed = 0
        for (file in chunkFiles() + setAsideFiles()) {
            val minute = minuteOfPath(file) ?: continue
            // A whole chunk goes only when its LAST instant is before the cutoff (set-aside ones too:
            // retention is bounded for everything kept).
            if (Instant.ofEpochMilli((minute + 1) * MINUTE_MS).isAfter(cutoff)) continue
            Files.deleteIfExists(file)
            removed++
        }
        pruneEmptyDirectories()
        removed
    }

    override fun erase(): Int = synchronized(lock) {
        buffer.clear()
        bufferMinute = null
        lastChangeOnly.clear()
        val chunks = chunkFiles().size
        if (Files.exists(root)) {
            Files.walk(root).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) } }
        }
        // The key went with the directory: the next write mints a fresh one.
        cipher = null
        chunks
    }

    override fun status(): ArchiveStatus = synchronized(lock) {
        val files = chunkFiles()
        val aside = setAsideFiles()
        ArchiveStatus(
            sizeBytes = (files + aside).sumOf { Files.size(it) },
            chunks = files.size,
            oldest = files.firstOrNull()?.let(::minuteOfPath)?.let { Instant.ofEpochMilli(it * MINUTE_MS) },
            evictedForCap = evictedForCap,
            lastWriteFailure = lastWriteFailure,
            setAside = aside.size,
        )
    }

    // ------------------------------------------------------------------ files

    /** Every chunk, oldest first (the path IS the time order). */
    private fun chunkFiles(): List<Path> {
        if (!Files.isDirectory(samplesDir)) return emptyList()
        return Files.walk(samplesDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(CHUNK_SUFFIX) }.collect(java.util.stream.Collectors.toList())
        }.sortedBy { root.relativize(it).toString().replace('\\', '/') }
    }

    /** Guardian G1: chunks set aside because they could not be opened (kept, never overwritten). */
    private fun setAsideFiles(): List<Path> {
        if (!Files.isDirectory(samplesDir)) return emptyList()
        return Files.walk(samplesDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && UNREADABLE_SUFFIX in it.fileName.toString() }.collect(java.util.stream.Collectors.toList())
        }.sortedBy { root.relativize(it).toString().replace('\\', '/') }
    }

    private fun chunkFilesBetween(from: Instant, to: Instant): List<Path> {
        val first = minuteOf(from)
        val last = minuteOf(to)
        return chunkFiles().filter { f -> minuteOfPath(f)?.let { it in first..last } == true }
    }

    private fun chunkPath(minute: Long): Path {
        val name = PATH_FORMAT.format(Instant.ofEpochMilli(minute * MINUTE_MS))
        return samplesDir.resolve(name + CHUNK_SUFFIX)
    }

    private fun minuteOfPath(file: Path): Long? = runCatching {
        val relative = samplesDir.relativize(file).toString().replace('\\', '/').substringBefore(CHUNK_SUFFIX)
        val (y, m, d, hm) = relative.split('/')
        java.time.LocalDateTime.of(y.toInt(), m.toInt(), d.toInt(), hm.take(2).toInt(), hm.drop(2).toInt())
            .toInstant(ZoneOffset.UTC).toEpochMilli() / MINUTE_MS
    }.getOrNull()

    private fun pruneEmptyDirectories() {
        if (!Files.isDirectory(samplesDir)) return
        Files.walk(samplesDir).use { stream -> stream.sorted(Comparator.reverseOrder()).collect(java.util.stream.Collectors.toList()) }
            .filter { it != samplesDir && Files.isDirectory(it) }
            .forEach { dir -> Files.list(dir).use { if (!it.findAny().isPresent) Files.deleteIfExists(dir) } }
    }

    // ------------------------------------------------------------------ codec

    private fun encode(relativePath: String, minute: Long, samples: List<ArchivedSample>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(FORMAT_VERSION)
            writeString16(out, relativePath)
            writeString8(out, vehicleScope)
            out.writeLong(minute * MINUTE_MS)
            val series = samples.groupBy { SeriesKey(it.metricId, it.unit, it.source) }
            require(series.size <= 255) { "a chunk holds at most 255 series" }
            out.writeByte(series.size)
            for ((key, list) in series) {
                writeString8(out, key.metricId)
                if (key.unit == null) out.writeByte(NO_UNIT) else writeString8(out, key.unit)
                writeString8(out, key.source)
                require(list.size <= 0xFFFF) { "a series holds at most 65535 samples per minute" }
                out.writeShort(list.size)
                var previous = minute * MINUTE_MS
                for (s in list) {
                    val at = s.timestamp.toEpochMilli()
                    writeVarint(out, at - previous)
                    out.writeFloat(s.value.toFloat())
                    previous = at
                }
            }
        }
        return bytes.toByteArray()
    }

    private fun decodeChunk(file: Path): Result<List<ArchivedSample>> = runCatching {
        val plain = cipher().open(Files.readAllBytes(file))
        val input = DataInputStream(ByteArrayInputStream(plain))
        val version = input.readUnsignedByte()
        if (version != FORMAT_VERSION) throw ArchiveFormatException("chunk format version $version is not supported")
        val path = readString16(input)
        val expected = root.relativize(file).toString().replace('\\', '/')
        if (path != expected) throw ArchiveFormatException("chunk was sealed for another minute")
        readString8(input) // vehicle scope (kept for export/forensics; one archive per scope)
        val start = input.readLong()
        val seriesCount = input.readUnsignedByte()
        val out = mutableListOf<ArchivedSample>()
        repeat(seriesCount) {
            val metricId = readString8(input)
            val unit = readOptionalString8(input)
            val source = readString8(input)
            val count = input.readUnsignedShort()
            var at = start
            repeat(count) {
                at += readVarint(input)
                val value = input.readFloat().toString().toDouble()
                out += ArchivedSample(metricId, value, unit, Instant.ofEpochMilli(at), source)
            }
        }
        if (input.available() != 0) throw ArchiveFormatException("chunk has trailing bytes")
        out
    }

    private fun writeString8(out: DataOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        require(b.size < NO_UNIT) { "string too long for a chunk field" }
        out.writeByte(b.size)
        out.write(b)
    }

    private fun writeString16(out: DataOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        out.writeShort(b.size)
        out.write(b)
    }

    private fun readString8(input: DataInputStream): String {
        val n = input.readUnsignedByte()
        return String(ByteArray(n).also(input::readFully), Charsets.UTF_8)
    }

    private fun readOptionalString8(input: DataInputStream): String? {
        val n = input.readUnsignedByte()
        if (n == NO_UNIT) return null
        return String(ByteArray(n).also(input::readFully), Charsets.UTF_8)
    }

    private fun readString16(input: DataInputStream): String {
        val n = input.readUnsignedShort()
        return String(ByteArray(n).also(input::readFully), Charsets.UTF_8)
    }

    private fun writeVarint(out: DataOutputStream, value: Long) {
        require(value >= 0) { "samples are written in time order" }
        var v = value
        while (v >= 0x80) {
            out.writeByte(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.writeByte(v.toInt())
    }

    private fun readVarint(input: DataInputStream): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = input.readUnsignedByte()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw ArchiveFormatException("varint too long")
        }
    }

    private fun csv(field: String): String =
        if (field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + field.replace("\"", "\"\"") + "\"" else field

    private fun minuteOf(t: Instant): Long = Math.floorDiv(t.toEpochMilli(), MINUTE_MS)

    companion object {
        /** ACR-D1: the hard cap (≈ 650 hours of driving at ≈ 100 KB/h, ADR-118). */
        const val DEFAULT_MAX_BYTES: Long = 64L * 1024 * 1024
        const val FORMAT_VERSION: Int = 1
        const val CHUNK_SUFFIX: String = ".chunk"
        const val UNREADABLE_SUFFIX: String = ".unreadable"
        private const val MINUTE_MS = 60_000L
        private const val NO_UNIT = 0xFF
        private val PATH_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd/HHmm").withZone(ZoneOffset.UTC)
    }
}

/** A chunk that decrypted but is not a well-formed archive chunk of this version and place. */
class ArchiveFormatException(message: String) : IllegalStateException(message)

/**
 * ACR-D1: the downsampling applied at write. The fast signals keep the LAST value in each second, the
 * slow ones the last in each 10 s, and gear / ignition only their changes. A metric not listed is slow.
 */
class DrivingDataDownsampling(
    private val fast: Set<String> = setOf("VEHICLE_SPEED", "ENGINE_RPM", "THROTTLE_POSITION", "ENGINE_LOAD"),
    private val onChange: Set<String> = setOf("GEAR_SELECTION", "IGNITION_STATE"),
) {
    sealed interface Rule {
        data class Bucket(val millis: Long) : Rule
        data object OnChange : Rule
    }

    fun ruleFor(metricId: String): Rule = when (metricId) {
        in onChange -> Rule.OnChange
        in fast -> Rule.Bucket(1_000)
        else -> Rule.Bucket(10_000)
    }
}
