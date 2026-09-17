package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import java.util.zip.CRC32

/**
 * Raised when a stored payload is not a snapshot this build can interpret.
 *
 * Extends [IllegalArgumentException] so the module keeps the fail-closed convention the wire
 * types already use (see `parseClosedEnum`, `requireSchemaVersion`).
 *
 * **This type is a complete answer to "is this payload readable?"** — the codec normalises
 * the record-level rejections it triggers indirectly (a record constructor's own `require`,
 * or a closed-enum parse such as `ConversationSpeaker.fromWire`) into this type, so a caller
 * can catch one exception to mean "this store is unreadable" rather than having to also
 * anticipate the `IllegalArgumentException` those throw. Without that normalisation the
 * claim would leak: the rejections would be fail-closed but not uniformly catchable.
 */
class MemorySnapshotFormatException(message: String) : IllegalArgumentException(message)

/**
 * Encodes and decodes the four L4 store snapshots (Sprint 20, ADR-035).
 *
 * ## Why hand-written rather than a serialization library
 *
 * `:memory` is an L4 core module whose dependency set is pinned to `:domain` alone, and
 * whose production sources must stay free of Android and of any AI-framework runtime
 * (ModuleBoundaryTest, Part 27). The four record types plus [Value] and the sealed
 * [VehicleMemoryRecord] are a small, CLOSED set — nine shapes in total. A purpose-built
 * codec keeps that dependency set intact and, more importantly, makes the fail-closed
 * behaviour auditable in one file: every rejection path below is a line a reviewer can
 * read, rather than a library setting they have to trust.
 *
 * ## The format
 *
 * UTF-8 text. The first line is a header; every following line is one record. Fields are
 * separated by TAB and records by LF. Because TAB and LF are both escaped inside field
 * content, a raw TAB or LF can only ever be a delimiter — so splitting is unambiguous and
 * no field can smuggle a boundary.
 *
 * ```text
 * AUROCOPILOT-MEMORY <formatVersion> <schemaVersion> <logicalStoreName> <recordCount>
 * <record 1 fields...>
 * <record 2 fields...>
 * ```
 *
 * There is deliberately **no trailing newline**: decoding splits on LF, so a trailing
 * newline would manufacture an empty record line that the reader would then have to
 * special-case. Not writing one keeps "record count" and "line count" identical.
 *
 * ## Escaping
 *
 * Exactly five escapes, because exactly five characters are special: `\\` for a backslash,
 * `\t` for TAB, `\n` for LF, `\r` for CR and `\c` for the collection separator. Any other
 * escape sequence is REJECTED rather than passed through (spec §0: unknown input is rejected,
 * never coerced) — a payload containing `\q` is not a payload this codec wrote, so reading it
 * as the literal `q` would be manufacturing data the writer never asserted.
 *
 * Note the asymmetry that is easy to get wrong: TAB, LF and CR are escaped as `\` plus a
 * LETTER, so the escaped form contains no TAB, LF or CR and splitting on those characters is
 * safe. The collection separator must follow the same rule — `\;` would contain the very
 * separator it escapes, so it is spelled `\c`.
 *
 * ## Integrity
 *
 * The header carries a CRC32 of the body. Structural checks alone cannot catch corruption
 * that leaves the shape intact: truncating four bytes off the end of a snapshot clips the
 * last digit-group of a timestamp, and the result still parses as a well-formed record with
 * the right field count and the right record count — a silently WRONG timestamp. The
 * checksum turns that into a rejection. It is a corruption detector, not a security control:
 * it is unkeyed, so it defends against damage, not against an adversary.
 *
 * ## Collections
 *
 * Maps and sets are FLATTENED into a SINGLE field: a count, then that many
 * [COLLECTION_SEPARATOR]-joined elements. Flattening keeps a collection at fixed arity — a
 * collection allowed to span several top-level fields would make a record's field count
 * depend on its contents, and the positional decoding below would then read the wrong column
 * whenever a map was non-empty.
 *
 * ## Versioning
 *
 * Two independent versions travel in the header, per §18's "updates should be versioned and
 * atomic":
 *  - [STORAGE_FORMAT_VERSION] versions THIS byte layout (a codec concern);
 *  - `CURRENT_SCHEMA_VERSION` versions the record contracts themselves (ADR-015, a wire
 *    concern).
 * A snapshot whose format version this build does not implement is rejected outright rather
 * than best-effort parsed: a future layout may reuse today's field positions for different
 * meanings, and guessing would silently reinterpret stored user data.
 */
object MemorySnapshotCodec {

    /**
     * Version of the byte layout below. Bump on any change to field order, field meaning,
     * escaping, or the header — including changes that only ADD a trailing field, since a
     * reader that stops early would accept the shorter form.
     */
    const val STORAGE_FORMAT_VERSION: Int = 1

    private const val MAGIC = "AUROCOPILOT-MEMORY"
    private const val FIELD_SEPARATOR = '\t'
    private const val RECORD_SEPARATOR = '\n'

    /** magic, formatVersion, schemaVersion, logicalStoreName, recordCount, bodyChecksum. */
    private const val HEADER_FIELD_COUNT = 6

    /**
     * Separator used INSIDE a flattened collection field (a map's entries, a capability
     * set's ids, a `Value`'s tag+payload). It MUST differ from [FIELD_SEPARATOR]: a
     * collection joined with the field separator would expand into several top-level fields
     * the moment the record line is split, shifting every field after it and making the
     * positional decoding below silently read the wrong columns.
     */
    private const val COLLECTION_SEPARATOR = ';'

    // ---- Conversation memory (Phase 0.4 §12) ----

    fun encodeConversation(records: List<ConversationRecord>): ByteArray =
        encodeEnvelope(MemoryStoreId.CONVERSATION, records) { record ->
            listOf(
                record.schemaVersion.toString(),
                record.turnId.toString(),
                record.sessionId.toString(),
                record.speaker.name,
                escape(record.text),
                presence(record.intentSummary),
                escape(record.intentSummary.orEmpty()),
                escapeMap(record.entities),
                escape(record.language),
                record.timestamp.toEpochMilli().toString(),
            ).joinToString(FIELD_SEPARATOR.toString())
        }

    fun decodeConversation(payload: ByteArray): List<ConversationRecord> =
        decodeEnvelope(MemoryStoreId.CONVERSATION, payload) { fields, line ->
            expectFields(fields, 10, line)
            ConversationRecord(
                schemaVersion = intField(fields, 0, line),
                turnId = uuidField(fields, 1, line),
                sessionId = uuidField(fields, 2, line),
                speaker = ConversationSpeaker.fromWire(fields[3]),
                text = unescape(fields[4]),
                intentSummary = nullable(fields[5], unescape(fields[6]), line),
                entities = unescapeMap(fields[7], line),
                language = unescape(fields[8]),
                timestamp = instantField(fields, 9, line),
            )
        }

    // ---- Preference memory (Phase 0.4 §13) ----

    fun encodePreferences(entries: List<PreferenceEntry>): ByteArray =
        encodeEnvelope(MemoryStoreId.PREFERENCE, entries) { entry ->
            listOf(
                entry.schemaVersion.toString(),
                escape(entry.key),
                encodeValue(entry.value),
                entry.confidence.toString(),
                entry.provenance.wire,
                entry.updatedAt.toEpochMilli().toString(),
            ).joinToString(FIELD_SEPARATOR.toString())
        }

    fun decodePreferences(payload: ByteArray): List<PreferenceEntry> =
        decodeEnvelope(MemoryStoreId.PREFERENCE, payload) { fields, line ->
            expectFields(fields, 6, line)
            PreferenceEntry(
                schemaVersion = intField(fields, 0, line),
                key = unescape(fields[1]),
                value = decodeValue(fields[2], line),
                confidence = floatField(fields, 3, line),
                provenance = PreferenceProvenance.fromWire(fields[4]),
                updatedAt = instantField(fields, 5, line),
            )
        }

    // ---- Vehicle memory (Phase 0.4 §14) ----

    fun encodeVehicleEntries(entries: List<VehicleMemoryEntry>): ByteArray =
        encodeEnvelope(MemoryStoreId.VEHICLE_MEMORY, entries) { entry ->
            listOf(
                entry.schemaVersion.toString(),
                escape(entry.vehicleId),
                encodeVehicleRecord(entry.record),
                entry.cachedAt.toEpochMilli().toString(),
            ).joinToString(FIELD_SEPARATOR.toString())
        }

    fun decodeVehicleEntries(payload: ByteArray): List<VehicleMemoryEntry> =
        decodeEnvelope(MemoryStoreId.VEHICLE_MEMORY, payload) { fields, line ->
            expectFields(fields, 4, line)
            VehicleMemoryEntry(
                schemaVersion = intField(fields, 0, line),
                vehicleId = unescape(fields[1]),
                record = decodeVehicleRecord(fields[2], line),
                cachedAt = instantField(fields, 3, line),
            )
        }

    // ---- Agentic checkpoint memory (Phase 0.4 §15) ----

    fun encodeCheckpoints(checkpoints: List<AgenticCheckpoint>): ByteArray =
        encodeEnvelope(MemoryStoreId.AGENTIC_CHECKPOINT, checkpoints) { checkpoint ->
            listOf(
                checkpoint.schemaVersion.toString(),
                escape(checkpoint.threadId),
                checkpoint.stepIndex.toString(),
                escapeMap(checkpoint.state),
                checkpoint.savedAt.toEpochMilli().toString(),
            ).joinToString(FIELD_SEPARATOR.toString())
        }

    fun decodeCheckpoints(payload: ByteArray): List<AgenticCheckpoint> =
        decodeEnvelope(MemoryStoreId.AGENTIC_CHECKPOINT, payload) { fields, line ->
            expectFields(fields, 5, line)
            AgenticCheckpoint(
                schemaVersion = intField(fields, 0, line),
                threadId = unescape(fields[1]),
                stepIndex = intField(fields, 2, line),
                state = unescapeMap(fields[3], line),
                savedAt = instantField(fields, 4, line),
            )
        }

    // ---- envelope ----

    private fun <T> encodeEnvelope(
        store: MemoryStoreId,
        records: List<T>,
        encodeRecord: (T) -> String,
    ): ByteArray {
        val body = records.joinToString(RECORD_SEPARATOR.toString()) { encodeRecord(it) }
        val header = listOf(
            MAGIC,
            STORAGE_FORMAT_VERSION.toString(),
            CURRENT_SCHEMA_VERSION.toString(),
            store.logicalName,
            records.size.toString(),
            crc32(body).toString(),
        ).joinToString(FIELD_SEPARATOR.toString())
        val text = if (records.isEmpty()) header else "$header$RECORD_SEPARATOR$body"
        return text.toByteArray(StandardCharsets.UTF_8)
    }

    private fun crc32(text: String): Long =
        CRC32().apply { update(text.toByteArray(StandardCharsets.UTF_8)) }.value

    private fun <T> decodeEnvelope(
        store: MemoryStoreId,
        payload: ByteArray,
        decodeRecord: (List<String>, String) -> T,
    ): List<T> {
        val text = String(payload, StandardCharsets.UTF_8)
        if (text.isEmpty()) {
            throw MemorySnapshotFormatException("Snapshot for ${store.logicalName} is empty")
        }
        val lines = text.split(RECORD_SEPARATOR)
        val header = lines.first().split(FIELD_SEPARATOR)
        if (header.size != HEADER_FIELD_COUNT) {
            throw MemorySnapshotFormatException(
                "Snapshot header for ${store.logicalName} must have $HEADER_FIELD_COUNT fields, had ${header.size}"
            )
        }
        if (header[0] != MAGIC) {
            throw MemorySnapshotFormatException(
                "Not an AuroCopilot memory snapshot (magic was '${header[0]}')"
            )
        }
        val formatVersion = header[1].toIntOrNull()
            ?: throw MemorySnapshotFormatException("Unparseable format version '${header[1]}'")
        if (formatVersion != STORAGE_FORMAT_VERSION) {
            throw MemorySnapshotFormatException(
                "Snapshot format version $formatVersion is not the implemented version " +
                    "$STORAGE_FORMAT_VERSION — refusing to reinterpret stored data"
            )
        }
        val schemaVersion = header[2].toIntOrNull()
            ?: throw MemorySnapshotFormatException("Unparseable schema version '${header[2]}'")
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw MemorySnapshotFormatException(
                "Snapshot schema version $schemaVersion is not the pinned " +
                    "CURRENT_SCHEMA_VERSION ($CURRENT_SCHEMA_VERSION) — refusing to reinterpret stored data"
            )
        }
        if (header[3] != store.logicalName) {
            throw MemorySnapshotFormatException(
                "Snapshot belongs to logical store '${header[3]}', not '${store.logicalName}'"
            )
        }
        // Integrity BEFORE interpretation: a corrupt body that happens to keep its shape
        // would otherwise be read as data, and a clipped timestamp reads as a valid one.
        val storedCrc = header[5].toLongOrNull()
            ?: throw MemorySnapshotFormatException("Unparseable integrity checksum '${header[5]}'")
        val recordLines = lines.drop(1)
        val body = recordLines.joinToString(RECORD_SEPARATOR.toString())
        val computedCrc = crc32(body)
        if (storedCrc != computedCrc) {
            throw MemorySnapshotFormatException(
                "Snapshot for ${store.logicalName} failed its integrity check " +
                    "(stored $storedCrc, computed $computedCrc) — the payload is corrupt or truncated"
            )
        }
        val declaredCount = header[4].toIntOrNull()
            ?: throw MemorySnapshotFormatException("Unparseable record count '${header[4]}'")
        if (recordLines.size != declaredCount) {
            throw MemorySnapshotFormatException(
                "Snapshot for ${store.logicalName} declares $declaredCount records but carries " +
                    "${recordLines.size} — the payload is truncated or over-long"
            )
        }
        return recordLines.map { line ->
            try {
                decodeRecord(line.split(FIELD_SEPARATOR), line)
            } catch (alreadyTyped: MemorySnapshotFormatException) {
                throw alreadyTyped
            } catch (rejectedByRecord: IllegalArgumentException) {
                // A record constructor's own `require`, or a closed-enum parse such as
                // ConversationSpeaker.fromWire, rejecting its input. To a reader this is the
                // same condition as a structural defect — the payload is not a snapshot this
                // build can interpret — so it is normalised to this codec's type, keeping
                // MemorySnapshotFormatException a complete answer to "is this payload
                // readable?" and attaching the offending line for diagnosis.
                throw MemorySnapshotFormatException(
                    "Record '$line' is not a valid snapshot record: ${rejectedByRecord.message}"
                )
            }
        }
    }

    // ---- field helpers ----

    private fun expectFields(fields: List<String>, expected: Int, line: String) {
        if (fields.size != expected) {
            throw MemorySnapshotFormatException(
                "Record '$line' must have $expected fields, had ${fields.size}"
            )
        }
    }

    private fun intField(fields: List<String>, index: Int, line: String): Int =
        fields[index].toIntOrNull()
            ?: throw MemorySnapshotFormatException("Field $index of '$line' is not an Int: '${fields[index]}'")

    private fun floatField(fields: List<String>, index: Int, line: String): Float =
        fields[index].toFloatOrNull()
            ?: throw MemorySnapshotFormatException("Field $index of '$line' is not a Float: '${fields[index]}'")

    private fun uuidField(fields: List<String>, index: Int, line: String): UUID =
        runCatching { UUID.fromString(fields[index]) }.getOrElse {
            throw MemorySnapshotFormatException("Field $index of '$line' is not a UUID: '${fields[index]}'")
        }

    private fun instantField(fields: List<String>, index: Int, line: String): Instant =
        Instant.ofEpochMilli(
            fields[index].toLongOrNull()
                ?: throw MemorySnapshotFormatException("Field $index of '$line' is not an epoch-milli: '${fields[index]}'")
        )

    /**
     * Nullable fields carry an explicit 0/1 presence flag rather than a sentinel string,
     * because a sentinel would collide with a legitimate value — the empty string is a real
     * `intentSummary` and a real `oemName`, so "empty means absent" would silently drop data.
     */
    private fun presence(value: String?): String = if (value == null) "0" else "1"

    private fun nullable(flag: String, value: String, line: String): String? = when (flag) {
        "0" -> null
        "1" -> value
        else -> throw MemorySnapshotFormatException(
            "Presence flag of '$line' must be 0 or 1, was '$flag'"
        )
    }

    // ---- :domain Value ----

    private fun encodeValue(value: Value): String = when (value) {
        is Value.StringValue -> listOf("STRING", escape(value.v)).joinToString(COLLECTION_SEPARATOR.toString())
        is Value.NumberValue -> listOf("NUMBER", value.v.toString()).joinToString(COLLECTION_SEPARATOR.toString())
        is Value.BooleanValue -> listOf("BOOLEAN", value.v.toString()).joinToString(COLLECTION_SEPARATOR.toString())
        Value.NullValue -> "NULL"
    }

    private fun decodeValue(field: String, line: String): Value {
        val parts = field.split(COLLECTION_SEPARATOR)
        return when (parts[0]) {
            "NULL" -> {
                if (parts.size != 1) {
                    throw MemorySnapshotFormatException("NULL value in '$line' must carry no payload")
                }
                Value.NullValue
            }
            "STRING" -> {
                if (parts.size != 2) {
                    throw MemorySnapshotFormatException("STRING value in '$line' must carry exactly one payload field")
                }
                Value.StringValue(unescape(parts[1]))
            }
            "NUMBER" -> {
                if (parts.size != 2) {
                    throw MemorySnapshotFormatException("NUMBER value in '$line' must carry exactly one payload field")
                }
                Value.NumberValue(
                    parts[1].toDoubleOrNull()
                        ?: throw MemorySnapshotFormatException("NUMBER payload '${parts[1]}' in '$line' is not a Double")
                )
            }
            "BOOLEAN" -> {
                if (parts.size != 2) {
                    throw MemorySnapshotFormatException("BOOLEAN value in '$line' must carry exactly one payload field")
                }
                when (parts[1]) {
                    "true" -> Value.BooleanValue(true)
                    "false" -> Value.BooleanValue(false)
                    else -> throw MemorySnapshotFormatException(
                        "BOOLEAN payload '${parts[1]}' in '$line' is neither true nor false"
                    )
                }
            }
            else -> throw MemorySnapshotFormatException(
                "Unknown Value tag '${parts[0]}' in '$line' — closed set per spec §1, refusing to coerce"
            )
        }
    }

    // ---- sealed VehicleMemoryRecord ----

    private fun encodeVehicleRecord(record: VehicleMemoryRecord): String = when (record) {
        is VehicleMemoryRecord.CapabilityFact ->
            listOf("CAPABILITY_FACT", escape(record.featureId), record.present.toString())
                .joinToString(COLLECTION_SEPARATOR.toString())
        is VehicleMemoryRecord.CapabilitySetSnapshot ->
            (listOf("CAPABILITY_SET", record.capabilityIds.size.toString()) + record.capabilityIds.map { escape(it) })
                .joinToString(COLLECTION_SEPARATOR.toString())
        is VehicleMemoryRecord.OemIdentifier ->
            listOf(
                "OEM_IDENTIFIER",
                record.known.toString(),
                presence(record.oemName),
                escape(record.oemName.orEmpty()),
            ).joinToString(COLLECTION_SEPARATOR.toString())
    }

    private fun decodeVehicleRecord(field: String, line: String): VehicleMemoryRecord {
        val parts = field.split(COLLECTION_SEPARATOR)
        return when (parts[0]) {
            "CAPABILITY_FACT" -> {
                if (parts.size != 3) {
                    throw MemorySnapshotFormatException("CAPABILITY_FACT in '$line' must have 3 fields, had ${parts.size}")
                }
                VehicleMemoryRecord.CapabilityFact(
                    featureId = unescape(parts[1]),
                    present = booleanField(parts[2], line),
                )
            }
            "CAPABILITY_SET" -> {
                if (parts.size < 2) {
                    throw MemorySnapshotFormatException("CAPABILITY_SET in '$line' must declare a count")
                }
                val count = parts[1].toIntOrNull()
                    ?: throw MemorySnapshotFormatException("CAPABILITY_SET count '${parts[1]}' in '$line' is not an Int")
                val ids = parts.drop(2)
                if (ids.size != count) {
                    throw MemorySnapshotFormatException(
                        "CAPABILITY_SET in '$line' declares $count ids but carries ${ids.size}"
                    )
                }
                VehicleMemoryRecord.CapabilitySetSnapshot(ids.map { unescape(it) }.toSet())
            }
            "OEM_IDENTIFIER" -> {
                if (parts.size != 4) {
                    throw MemorySnapshotFormatException("OEM_IDENTIFIER in '$line' must have 4 fields, had ${parts.size}")
                }
                VehicleMemoryRecord.OemIdentifier(
                    known = booleanField(parts[1], line),
                    oemName = nullable(parts[2], unescape(parts[3]), line),
                )
            }
            else -> throw MemorySnapshotFormatException(
                "Unknown VehicleMemoryRecord tag '${parts[0]}' in '$line' — closed set, refusing to coerce"
            )
        }
    }

    private fun booleanField(raw: String, line: String): Boolean = when (raw) {
        "true" -> true
        "false" -> false
        else -> throw MemorySnapshotFormatException("Field '$raw' in '$line' is neither true nor false")
    }

    // ---- maps and sets ----

    private fun escapeMap(map: Map<String, String>): String {
        val parts = ArrayList<String>(1 + map.size * 2)
        parts.add(map.size.toString())
        for ((key, value) in map) {
            parts.add(escape(key))
            parts.add(escape(value))
        }
        return parts.joinToString(COLLECTION_SEPARATOR.toString())
    }

    private fun unescapeMap(field: String, line: String): Map<String, String> {
        val parts = field.split(COLLECTION_SEPARATOR)
        val count = parts[0].toIntOrNull()
            ?: throw MemorySnapshotFormatException("Map count '${parts[0]}' in '$line' is not an Int")
        val payload = parts.drop(1)
        if (payload.size != count * 2) {
            throw MemorySnapshotFormatException(
                "Map in '$line' declares $count entries but carries ${payload.size} fields"
            )
        }
        val result = LinkedHashMap<String, String>(count)
        for (index in 0 until count) {
            result[unescape(payload[index * 2])] = unescape(payload[index * 2 + 1])
        }
        return result
    }

    // ---- escaping ----

    private fun escape(raw: String): String {
        val builder = StringBuilder(raw.length + 8)
        for (character in raw) {
            when (character) {
                '\\' -> builder.append("\\\\")
                '\t' -> builder.append("\\t")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                // NOTE: the escape for the collection separator must NOT contain that
                // separator, or splitting on it would still split escaped content. `\;`
                // would be the natural spelling and is wrong for exactly this reason; `\c`
                // contains no ';', so a split on ';' sees only real separators.
                COLLECTION_SEPARATOR -> builder.append("\\c")
                else -> builder.append(character)
            }
        }
        return builder.toString()
    }

    private fun unescape(raw: String): String {
        val builder = StringBuilder(raw.length)
        var index = 0
        while (index < raw.length) {
            val character = raw[index]
            if (character != '\\') {
                builder.append(character)
                index += 1
                continue
            }
            if (index + 1 >= raw.length) {
                throw MemorySnapshotFormatException("Payload ends with a dangling escape backslash")
            }
            when (val escaped = raw[index + 1]) {
                '\\' -> builder.append('\\')
                't' -> builder.append('\t')
                'n' -> builder.append('\n')
                'r' -> builder.append('\r')
                ';' -> throw MemorySnapshotFormatException(
                    "Unknown escape '\\;' — the collection separator is escaped as \\c, refusing to coerce"
                )
                'c' -> builder.append(COLLECTION_SEPARATOR)
                else -> throw MemorySnapshotFormatException(
                    "Unknown escape '\\$escaped' — this codec only writes \\\\ \\t \\n \\r \\c, refusing to coerce"
                )
            }
            index += 2
        }
        return builder.toString()
    }
}
