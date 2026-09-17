package com.aurocopilot.memory

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sprint 20 (ADR-035): the snapshot codec is the one place stored user data is interpreted,
 * so it is tested for two separate properties — that it round-trips every shape faithfully,
 * and that it REJECTS anything it did not write.
 */
class MemorySnapshotCodecTest {

    private val schema = CURRENT_SCHEMA_VERSION
    private val t0 = Instant.ofEpochMilli(1_700_000_000_000L)

    private fun conversation(
        text: String = "turn on the ac",
        intentSummary: String? = "hvac on",
        entities: Map<String, String> = mapOf("zone" to "driver"),
        language: String = "EN",
        speaker: ConversationSpeaker = ConversationSpeaker.USER,
    ) = ConversationRecord(
        schemaVersion = schema,
        turnId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
        sessionId = UUID.fromString("22222222-2222-2222-2222-222222222222"),
        speaker = speaker,
        text = text,
        intentSummary = intentSummary,
        entities = entities,
        language = language,
        timestamp = t0,
    )

    // ---- round-trip ----

    @Test
    fun `conversation round-trips through the codec`() {
        val records = listOf(conversation(), conversation(text = "set it to 22", speaker = ConversationSpeaker.ASSISTANT))
        val decoded = MemorySnapshotCodec.decodeConversation(MemorySnapshotCodec.encodeConversation(records))
        assertEquals(records, decoded)
    }

    @Test
    fun `delimiters inside field content survive - they cannot forge a field or record boundary`() {
        // A tab, an LF, a CR, a backslash and a collection separator in one field. If
        // escaping were absent, the tab would split this into extra fields, the LF into an
        // extra record, and the semicolons into extra map entries.
        val hostile = "turn\ton the\nAC\\please\rnow;and;semicolons"
        val entities = mapOf("weird\tkey" to "weird\nvalue", "back\\slash" to "semi;colon", "plain" to "  padded  ")
        val record = conversation(text = hostile, entities = entities, language = "MIXED")
        val decoded = MemorySnapshotCodec.decodeConversation(MemorySnapshotCodec.encodeConversation(listOf(record)))
        assertEquals(1, decoded.size)
        assertEquals(hostile, decoded.single().text)
        assertEquals(entities, decoded.single().entities)
    }

    @Test
    fun `an empty intent summary is distinct from an absent one`() {
        // The presence flag exists precisely because "" is a legitimate summary; a sentinel
        // scheme ("empty means null") would silently drop it.
        val present = conversation(intentSummary = "")
        val absent = conversation(intentSummary = null)
        val decoded = MemorySnapshotCodec.decodeConversation(
            MemorySnapshotCodec.encodeConversation(listOf(present, absent))
        )
        assertEquals("", decoded[0].intentSummary)
        assertNull(decoded[1].intentSummary)
    }

    @Test
    fun `an empty store round-trips as an empty list`() {
        val decoded = MemorySnapshotCodec.decodeConversation(MemorySnapshotCodec.encodeConversation(emptyList()))
        assertTrue(decoded.isEmpty())
    }

    @Test
    fun `every Value variant round-trips`() {
        val values = listOf(
            Value.StringValue("22\tdegrees"),
            Value.NumberValue(22.5),
            Value.BooleanValue(true),
            Value.BooleanValue(false),
            Value.NullValue,
        )
        val entries = values.mapIndexed { index, value ->
            PreferenceEntry(schema, "k$index", value, 0.5f, PreferenceProvenance.EXPLICIT_USER_STATEMENT, t0)
        }
        val decoded = MemorySnapshotCodec.decodePreferences(MemorySnapshotCodec.encodePreferences(entries))
        assertEquals(values, decoded.map { it.value })
    }

    @Test
    fun `every vehicle memory record variant round-trips`() {
        val records = listOf(
            VehicleMemoryRecord.CapabilityFact("seat_ventilation", false),
            VehicleMemoryRecord.CapabilitySetSnapshot(setOf("hvac_power", "fan_speed", "read_tire_pressure")),
            VehicleMemoryRecord.CapabilitySetSnapshot(emptySet()),
            VehicleMemoryRecord.OemIdentifier(known = true, oemName = "Acme Motors"),
            VehicleMemoryRecord.OemIdentifier(known = false, oemName = null),
        )
        val entries = records.map { VehicleMemoryEntry(schema, "vehicle-1", it, t0) }
        val decoded = MemorySnapshotCodec.decodeVehicleEntries(MemorySnapshotCodec.encodeVehicleEntries(entries))
        assertEquals(records, decoded.map { it.record })
    }

    @Test
    fun `checkpoints round-trip including a multi-entry state map`() {
        val checkpoints = listOf(
            AgenticCheckpoint(schema, "thread-a", 3, mapOf("stage" to "confirm", "pending\tid" to "x\ny"), t0),
            AgenticCheckpoint(schema, "thread-b", 0, emptyMap(), t0),
        )
        val decoded = MemorySnapshotCodec.decodeCheckpoints(MemorySnapshotCodec.encodeCheckpoints(checkpoints))
        assertEquals(checkpoints, decoded)
    }

    // ---- fail-closed rejection ----

    /**
     * Builds a payload the way the codec does, so a negative test can vary exactly ONE
     * thing and know the rejection came from that thing rather than from a missing
     * checksum. Callers supply the 5-field header; the body checksum is appended here.
     */
    private fun payloadOf(vararg lines: String): ByteArray {
        val body = lines.drop(1).joinToString("\n")
        val crc = java.util.zip.CRC32().apply { update(body.toByteArray(Charsets.UTF_8)) }.value
        val header = lines.first() + "\t" + crc
        return (if (body.isEmpty()) header else "$header\n$body").toByteArray(Charsets.UTF_8)
    }

    private fun validConversationPayload(): ByteArray =
        MemorySnapshotCodec.encodeConversation(listOf(conversation()))

    @Test
    fun `an empty payload is rejected`() {
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(ByteArray(0)) }
    }

    @Test
    fun `a foreign magic string is rejected`() {
        val payload = payloadOf("SOMETHING-ELSE\t1\t1\tconversation_store\t0")
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `an unimplemented format version is rejected rather than best-effort parsed`() {
        val payload = payloadOf("AUROCOPILOT-MEMORY\t${MemorySnapshotCodec.STORAGE_FORMAT_VERSION + 1}\t1\tconversation_store\t0")
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `a schema version other than the pinned one is rejected`() {
        val payload = payloadOf("AUROCOPILOT-MEMORY\t1\t${CURRENT_SCHEMA_VERSION + 1}\tconversation_store\t0")
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `a snapshot from another logical store is rejected`() {
        // The right bytes, the wrong store: decoding these as conversation records would
        // reinterpret preference data.
        val preferenceBytes = MemorySnapshotCodec.encodePreferences(
            listOf(PreferenceEntry(schema, "k", Value.NumberValue(1.0), 0.5f, PreferenceProvenance.DEFAULT, t0))
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(preferenceBytes) }
    }

    @Test
    fun `a record count that disagrees with the payload is rejected`() {
        val payload = payloadOf("AUROCOPILOT-MEMORY\t1\t1\tconversation_store\t5")
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `a truncated payload is rejected because the count no longer matches`() {
        val full = validConversationPayload()
        val truncated = full.copyOf(full.size - 4)
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(truncated) }
    }

    @Test
    fun `corruption that leaves the shape intact is still rejected by the checksum`() {
        // Same field count, same record count, one altered digit inside the timestamp. No
        // structural check can see this; without the checksum it would decode as a valid
        // record carrying a WRONG time.
        val valid = String(validConversationPayload(), Charsets.UTF_8)
        val corrupted = valid.replace("1700000000000", "1700000000001").toByteArray(Charsets.UTF_8)
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(corrupted) }
    }

    @Test
    fun `a payload whose body checksum is missing is rejected`() {
        val payload = "AUROCOPILOT-MEMORY\t1\t1\tconversation_store\t0".toByteArray(Charsets.UTF_8)
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `an unknown escape sequence is rejected rather than passed through`() {
        // "\q" is not something this codec writes, so it must not be read as "q".
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tconversation_store\t1",
            "1\t11111111-1111-1111-1111-111111111111\t22222222-2222-2222-2222-222222222222\tUSER\tbad\\qescape\t0\t\t0\tEN\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `a dangling trailing escape is rejected`() {
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tconversation_store\t1",
            "1\t11111111-1111-1111-1111-111111111111\t22222222-2222-2222-2222-222222222222\tUSER\tdangling\\\t0\t\t0\tEN\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `a record with the wrong field count is rejected`() {
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tconversation_store\t1",
            "1\t11111111-1111-1111-1111-111111111111\ttoo\tfew\tfields",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `an unknown Value tag is rejected`() {
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tpreference_store\t1",
            "1\tkey\tCOMPLEX;whatever\t0.5\texplicit_user_statement\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodePreferences(payload) }
    }

    @Test
    fun `an unknown vehicle record tag is rejected`() {
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tvehicle_memory_store\t1",
            "1\tvehicle-1\tSOMETHING_NEW\t1\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeVehicleEntries(payload) }
    }

    @Test
    fun `a map whose declared entry count disagrees is rejected`() {
        // The map field declares 2 entries but carries one key/value pair.
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tconversation_store\t1",
            "1\t11111111-1111-1111-1111-111111111111\t22222222-2222-2222-2222-222222222222\tUSER\thello\t0\t\t2;k1;v1\tEN\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeConversation(payload) }
    }

    @Test
    fun `a capability set whose declared id count disagrees is rejected`() {
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tvehicle_memory_store\t1",
            "1\tvehicle-1\tCAPABILITY_SET;4;a;b\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodeVehicleEntries(payload) }
    }

    @Test
    fun `a record rejected by its own constructor is normalised to the codec's exception type`() {
        // The provenance parse rejects "probably" with a plain IllegalArgumentException. The
        // codec must normalise that, so that catching MemorySnapshotFormatException is a
        // COMPLETE test for "this payload is unreadable" rather than one that misses the
        // rejections raised indirectly by record construction.
        val payload = payloadOf(
            "AUROCOPILOT-MEMORY\t1\t1\tpreference_store\t1",
            "1\tkey\tNUMBER;1.0\t0.5\tprobably\t1700000000000",
        )
        assertFailsWith<MemorySnapshotFormatException> { MemorySnapshotCodec.decodePreferences(payload) }
    }

    @Test
    fun `the format version constant is the one recorded in the ADR`() {
        // Guards against a silent bump: changing the layout without changing this constant,
        // or vice versa, is how a reader ends up reinterpreting old data.
        assertEquals(1, MemorySnapshotCodec.STORAGE_FORMAT_VERSION)
    }
}
