package com.aurocopilot.rag

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.UUID

/**
 * `:rag`'s tests bind `kotlin.test`, which resolves to the JUnit 4 binding on this module's test
 * classpath (kotlin-test-junit). Do not reach for `org.junit.jupiter` here — it is not on the
 * classpath, and the module's other suites use `kotlin.test` for the same reason.
 */
class OpenKnowledgeFormatTest {

    /** A valid bundle document; every test overrides only the field it is about. */
    private fun document(
        id: String? = "doc-hvac-guide-001",
        title: String? = "Cabin Climate Guide",
        source: String? = "oem-docs",
        version: String? = "1.0",
        vehicleScope: String? = null,
        language: String? = "EN",
        trustLevel: String? = "oem_docs",
        category: String? = null,
        publicationDate: String? = null,
        sourceType: String? = "guide",
        text: String? = "Recommended temperature is 22°C.",
    ) = OpenKnowledgeDocument(
        id = id,
        title = title,
        source = source,
        version = version,
        vehicleScope = vehicleScope,
        language = language,
        trustLevel = trustLevel,
        category = category,
        publicationDate = publicationDate,
        sourceType = sourceType,
        text = text,
    )

    private fun bundle(vararg documents: OpenKnowledgeDocument, formatVersion: Int = 1) =
        OpenKnowledgeFormat(formatVersion = formatVersion, documents = documents.toList())

    // ---------------------------------------------------------------- parsing

    @Test
    fun `parse valid OKF v1 document`() {
        val jsonString = """
            {
                "formatVersion": 1,
                "documents": [
                    {
                        "id": "doc-001",
                        "title": "Cabin Climate Guide",
                        "source": "oem-docs",
                        "version": "1.0",
                        "vehicleScope": "default_vehicle",
                        "language": "EN",
                        "trustLevel": "oem_docs",
                        "category": "HVAC",
                        "publicationDate": "2026-01-15",
                        "sourceType": "guide",
                        "text": "Recommended temperature is 22°C."
                    }
                ]
            }
        """.trimIndent()

        val okf = OpenKnowledgeFormat.parse(jsonString)

        assertEquals(1, okf.formatVersion)
        assertEquals(1, okf.documents.size)
        val doc = okf.documents[0]
        assertEquals("doc-001", doc.id)
        assertEquals("Cabin Climate Guide", doc.title)
        assertEquals("oem-docs", doc.source)
        assertEquals("1.0", doc.version)
        assertEquals("default_vehicle", doc.vehicleScope)
        assertEquals("EN", doc.language)
        assertEquals("oem_docs", doc.trustLevel)
        assertEquals("HVAC", doc.category)
        assertEquals("2026-01-15", doc.publicationDate)
        assertEquals("guide", doc.sourceType)
        assertEquals("Recommended temperature is 22°C.", doc.text)
    }

    @Test
    fun `parse OKF with missing optional fields`() {
        val okf = OpenKnowledgeFormat.parse(
            """{ "formatVersion": 1, "documents": [ { "title": "Minimal", "source": "project-authored", "version": "1.0", "language": "EN", "trustLevel": "project_authored", "sourceType": "faq", "text": "Minimal content" } ] }"""
        )

        val doc = okf.documents[0]
        assertNull(doc.id)
        assertNull(doc.vehicleScope)
        assertNull(doc.category)
        assertNull(doc.publicationDate)
    }

    /**
     * Unknown KEYS are ignored — including a producer's extra metadata. This is the format's only
     * forward-compatibility mechanism, and the test pins that the data is DROPPED rather than
     * carried: the §6 corpus model has no free-form metadata field, so a declared-but-unconsumed
     * `extraMetadata` map would have been a data-loss surface.
     */
    @Test
    fun `unknown keys are ignored at both levels`() {
        val jsonString = """
            {
                "formatVersion": 1,
                "unknownBundleField": "ignored",
                "documents": [
                    {
                        "title": "Test",
                        "source": "project-authored",
                        "version": "1.0",
                        "language": "EN",
                        "trustLevel": "project_authored",
                        "sourceType": "guide",
                        "text": "Content",
                        "extraMetadata": { "author": "test" },
                        "unknownDocField": "ignored"
                    }
                ]
            }
        """.trimIndent()

        val okf = OpenKnowledgeFormat.parse(jsonString)

        assertEquals(1, okf.documents.size)
        assertEquals("TEST", okf.documents[0].title!!.uppercase())
    }

    @Test
    fun `malformed JSON fails as an IllegalArgumentException`() {
        val failure = assertFailsWith<IllegalArgumentException> {
            OpenKnowledgeFormat.parse("""{ "formatVersion": 1, "documents": "not-a-list" }""")
        }
        assertTrue(failure.message!!.contains("Failed to parse Open Knowledge Format"))
    }

    // ------------------------------------------------------------- file I/O

    @Test
    fun `writeToFile and parseFromFile round-trip`() {
        val directory = java.nio.file.Files.createTempDirectory("okf-roundtrip").toFile()
        try {
            val path = java.io.File(directory, "bundle.okf.json").absolutePath
            val original = bundle(document(vehicleScope = "default_vehicle", category = "HVAC"))

            original.writeToFile(path)
            val parsed = OpenKnowledgeFormat.parseFromFile(path)

            assertEquals(original, parsed)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `parseFromFile reports an unreadable file as an IllegalArgumentException`() {
        val missing = java.io.File(java.nio.file.Files.createTempDirectory("okf-missing").toFile(), "nope.json")
        val failure = assertFailsWith<IllegalArgumentException> {
            OpenKnowledgeFormat.parseFromFile(missing.absolutePath)
        }
        assertTrue(failure.message!!.contains("Failed to read Open Knowledge Format file"))
    }

    /**
     * A parse failure names the FILE, not just a read failure: a caller may hold several bundles,
     * and "failed to parse" with no name leaves it guessing which one to fix.
     *
     * This assertion used to live in `:app`'s wiring test, when the composition root's seam took a
     * path. The delivery decision (ADR-065 D7 as amended) moved that seam to the bundle's CONTENT,
     * so the file-naming property is asserted here — where the file reader actually lives — rather
     * than dropped along with the seam.
     */
    @Test
    fun `parseFromFile names the file when the parse fails`() {
        val directory = java.nio.file.Files.createTempDirectory("okf-badjson").toFile()
        try {
            val file = java.io.File(directory, "broken.json")
            file.writeText("""{ "formatVersion": 1, "documents": "not-a-list" }""")

            val failure = assertFailsWith<IllegalArgumentException> {
                OpenKnowledgeFormat.parseFromFile(file.absolutePath)
            }

            assertTrue(failure.message!!.contains("Failed to parse Open Knowledge Format"))
            assertTrue(failure.message!!.contains(file.name), "the message must name the file")
        } finally {
            directory.deleteRecursively()
        }
    }

    // ------------------------------------------------------ document identity

    @Test
    fun `a UUID id is used verbatim as the corpus identity`() {
        val uuid = UUID.fromString("550e8400-e29b-41d4-a716-446655440000")

        val raw = document(id = uuid.toString()).toRawDocument()

        assertEquals(uuid, raw.documentId)
    }

    /**
     * An opaque id must map to a STABLE corpus identity: that stability is what makes a later
     * `ingestAndAppend` replace the document instead of duplicating it. The derivation is pinned
     * exactly (RFC 4122 v3 over the id's UTF-8 bytes) so a change to it is visible in the test
     * rather than merely changing every document's identity in silence.
     */
    @Test
    fun `an opaque id derives a stable corpus identity`() {
        val first = document(id = "doc-hvac-guide-001").resolveDocumentId()
        val second = document(id = "doc-hvac-guide-001").resolveDocumentId()
        val other = document(id = "doc-hvac-guide-002").resolveDocumentId()

        assertEquals(first, second)
        assertTrue(first != other)
        assertEquals(UUID.nameUUIDFromBytes("doc-hvac-guide-001".toByteArray(Charsets.UTF_8)), first)
    }

    @Test
    fun `a document with no id falls back to the id source`() {
        val supplied = UUID.fromString("11111111-2222-3333-4444-555555555555")

        val raw = document(id = null).toRawDocument(ids = { supplied })

        assertEquals(supplied, raw.documentId)
    }

    // ----------------------------------------------------------- validation

    @Test
    fun `validate accepts a document with every required field`() {
        assertTrue(document().validate().isEmpty())
    }

    @Test
    fun `validate reports missing and blank required fields`() {
        assertTrue(document(source = "").validate().contains("source"))
        assertTrue(document(title = "  ").validate().contains("title"))
        assertEquals(
            listOf("title", "text").sorted(),
            document(title = null, text = null).validate().sorted(),
        )
    }

    /** A `trustLevel` outside the closed wire set is invalid input, not something to coerce. */
    @Test
    fun `validate rejects an unknown trust-level wire value`() {
        val invalid = document(trustLevel = "vibes").validate()

        assertTrue(invalid.contains(OpenKnowledgeDocument.TRUST_LEVEL_UNKNOWN_FIELD))
    }

    /**
     * Pins the convention: the wire value is `oem_docs`, and the enum CONSTANT's name is not an
     * accepted spelling. Every shipped bundle (and the format's own example) uses the wire form.
     */
    @Test
    fun `validate rejects the enum-name spelling of a trust level`() {
        val invalid = document(trustLevel = "OEM_DOCS").validate()

        assertTrue(invalid.contains(OpenKnowledgeDocument.TRUST_LEVEL_UNKNOWN_FIELD))
        assertTrue(!invalid.contains("trustLevel"), "present-but-unknown must not read as missing")
    }

    @Test
    fun `validate distinguishes a missing trust level from an unknown one`() {
        assertEquals(listOf("trustLevel"), document(trustLevel = null).validate())
        assertEquals(
            listOf(OpenKnowledgeDocument.TRUST_LEVEL_UNKNOWN_FIELD),
            document(trustLevel = "oem docs").validate(),
        )
    }

    // ------------------------------------------------------------ conversion

    @Test
    fun `convert to RawDocument preserves every mapped field`() {
        val doc = document(
            id = "550e8400-e29b-41d4-a716-446655440000",
            title = "Test Doc",
            source = "oem-docs",
            version = "2.0",
            vehicleScope = "vehicle-123",
            language = "UR",
            trustLevel = "oem_docs",
            category = "AUDIO",
            publicationDate = "2026-06-01",
            sourceType = "manual",
            text = "Urdu content here",
        )

        val raw = doc.toRawDocument()

        assertEquals("Test Doc", raw.title)
        assertEquals("oem-docs", raw.source)
        assertEquals("2.0", raw.version)
        assertEquals("vehicle-123", raw.vehicleScope)
        assertEquals("UR", raw.language)
        assertEquals("oem_docs", raw.trustLevelWire)
        assertEquals("AUDIO", raw.category)
        assertEquals("2026-06-01", raw.publicationDate)
        assertEquals("manual", raw.sourceType)
        assertEquals("Urdu content here", raw.text)
    }

    @Test
    fun `convert to RawDocument trims and nulls blank optional fields`() {
        val raw = document(vehicleScope = "   ", category = "  ", publicationDate = "").toRawDocument()

        assertNull(raw.vehicleScope)
        assertNull(raw.category)
        assertNull(raw.publicationDate)
    }

    // ------------------------------------------------------------- versioning

    @Test
    fun `reject unsupported format version`() {
        val okf = bundle(document(), formatVersion = 2)

        assertFailsWith<IllegalArgumentException> { OpenKnowledgeFormat.validateFormatVersion(okf) }
    }

    @Test
    fun `the supported format version is the one the example and the parser agree on`() {
        assertEquals(OpenKnowledgeFormat.SUPPORTED_FORMAT_VERSION, bundle(document()).formatVersion)
    }

    // -------------------------------------------------------------- round-trip

    @Test
    fun `serialize and deserialize roundtrip`() {
        val original = bundle(
            document(id = "doc-001", title = "Roundtrip Test", text = "Roundtrip content"),
            document(id = "doc-002", title = "Second", text = "More content"),
        )

        val parsed = OpenKnowledgeFormat.parse(original.toJson())

        assertEquals(original, parsed)
        assertNotNull(parsed.documents[0].id)
    }
}
