package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.StoreProblem
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-089: the store convention [JsonMaintenanceStore] and [JsonTripHistoryStore] established,
 * factored once for the three stores this rung adds (roster, activity log, retention policy):
 *
 *  - `{ "formatVersion": N, ... }` — an unknown version is refused and the file left untouched;
 *  - written temp-file-then-rename, so a crash mid-write never leaves half a file;
 *  - a load that lost anything marks the file, and the FIRST save after it copies the original to
 *    `<file>.unreadable-backup` — entries the app could not read are never destroyed by an edit;
 *  - problems are reported as a closed [StoreProblem] plus a diagnostic that carries an exception
 *    CLASS NAME only (a message can carry a path).
 *
 * ADR-092: with a [cipher] the whole file — the version marker included — is sealed bytes. A file
 * the cipher cannot open (plaintext, another key, modified) is UNREADABLE, left untouched, and kept
 * aside before the next save like any other unreadable file; it is never read as plaintext.
 */
internal class VersionedJsonFile(
    private val file: Path,
    private val formatVersion: Int,
    private val what: String,
    private val cipher: StoreCipher? = null,
) {

    private var lastLoadLostData = false

    /** Where an unreadable or partly unreadable file is preserved before it is replaced. */
    val backupFile: Path get() = file.resolveSibling("${file.fileName}.unreadable-backup")

    /** The outcome of reading the file's root object. */
    sealed interface Read {
        /** No file yet — an empty store, not a problem. */
        data object Missing : Read
        data class Root(val root: JsonObject) : Read
        data class Failed(val problem: String, val kind: StoreProblem) : Read
    }

    fun read(): Read {
        lastLoadLostData = false
        if (!Files.exists(file)) return Read.Missing
        val text = try {
            val bytes = Files.readAllBytes(file)
            String(cipher?.open(bytes) ?: bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            val verb = if (cipher != null) "could not be opened (sealed at rest)" else "could not be read"
            return failed("$what file $verb: ${e.javaClass.simpleName}", StoreProblem.UNREADABLE)
        }
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            val version = root["formatVersion"]?.jsonPrimitive?.intOrNull
                ?: return failed("$what file is missing its formatVersion marker", StoreProblem.UNREADABLE)
            if (version != formatVersion) {
                failed("$what format version $version is not supported (expected $formatVersion) — the file was left untouched", StoreProblem.UNSUPPORTED_VERSION)
            } else {
                Read.Root(root)
            }
        } catch (e: Exception) {
            failed("$what file could not be read: ${e.javaClass.simpleName}", StoreProblem.UNREADABLE)
        }
    }

    /** Called by a store whose decode skipped entries, so the next save keeps the original aside. */
    fun markEntriesLost() {
        lastLoadLostData = true
    }

    fun write(body: JsonObject) {
        if (lastLoadLostData && Files.exists(file) && !Files.exists(backupFile)) {
            Files.copy(file, backupFile)
        }
        lastLoadLostData = false
        val root = JsonObject(mapOf("formatVersion" to JsonPrimitive(formatVersion)) + body)
        file.parent?.let { Files.createDirectories(it) }
        val temp = file.resolveSibling("${file.fileName}.tmp")
        val bytes = root.toString().toByteArray(Charsets.UTF_8)
        Files.write(temp, cipher?.seal(bytes) ?: bytes)
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun failed(problem: String, kind: StoreProblem): Read {
        lastLoadLostData = true
        return Read.Failed(problem, kind)
    }

    companion object {
        /** Strict string: present, non-null, and a JSON string — anything else fails the entry. */
        fun requiredString(o: JsonObject, key: String): String {
            val e = o[key] ?: error("$key is missing")
            require(e !is JsonNull) { "$key is null" }
            val primitive = e.jsonPrimitive
            require(primitive.isString) { "$key is not a string" }
            return primitive.contentOrNull ?: error("$key is missing")
        }

        /** Strict optional string: absent or JSON null is "not given"; a non-string fails the entry. */
        fun optionalString(o: JsonObject, key: String): String? {
            val e: JsonElement = o[key] ?: return null
            if (e is JsonNull) return null
            val primitive = e.jsonPrimitive
            require(primitive.isString) { "$key is not a string" }
            return primitive.content
        }

        /** Closed-enum decode: an unknown name fails the entry — never coerced to a member (spec §0). */
        inline fun <reified E : Enum<E>> requiredEnum(o: JsonObject, key: String): E {
            val name = requiredString(o, key)
            return enumValues<E>().firstOrNull { it.name == name } ?: error("$key '$name' is not a known value")
        }

        inline fun <reified E : Enum<E>> optionalEnum(o: JsonObject, key: String): E? {
            val name = optionalString(o, key) ?: return null
            return enumValues<E>().firstOrNull { it.name == name } ?: error("$key '$name' is not a known value")
        }
    }
}
