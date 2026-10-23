package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLoadResult
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.MaintenanceStore
import com.aurocopilot.domain.analytics.ServiceRecord
import com.aurocopilot.domain.analytics.StoreProblem
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The driver's maintenance schedule as a single versioned JSON file — the same convention as
 * [JsonTripHistoryStore]: `{ "formatVersion": 1, "items": [...], "history": [...] }`, written
 * temp-file-then-rename, and fail-closed on read (an unknown version or a malformed entry is
 * disclosed through [MaintenanceLoadResult.problem]; recovered entries are kept, nothing invented).
 */
class JsonMaintenanceStore(private val file: Path) : MaintenanceStore {

    /**
     * Guardian F3: true when the last load could not read the whole file. The first save after such a
     * load first copies the original aside ([backupFile]), so entries the app could not read are
     * never destroyed by the driver's next edit.
     */
    private var lastLoadLostData = false

    /** Where an unreadable or partly unreadable file is preserved before it is replaced. */
    val backupFile: Path get() = file.resolveSibling("${file.fileName}.unreadable-backup")

    override fun load(): MaintenanceLoadResult = loadInner().also { lastLoadLostData = it.problem != null && Files.exists(file) }

    private fun loadInner(): MaintenanceLoadResult {
        if (!Files.exists(file)) return MaintenanceLoadResult(MaintenanceLog(), problem = null)
        return try {
            val root = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
            val version = root["formatVersion"]?.jsonPrimitive?.intOrNull
                ?: return failed("maintenance file is missing its formatVersion marker")
            if (version != FORMAT_VERSION) {
                return failed("maintenance format version $version is not supported (expected $FORMAT_VERSION) — the file was left untouched", StoreProblem.UNSUPPORTED_VERSION)
            }
            var skipped = 0
            val items = root["items"]?.jsonArray.orEmpty().mapNotNull { e ->
                runCatching { decodeItem(e.jsonObject) }.getOrNull().also { if (it == null) skipped++ }
            }
            val history = root["history"]?.jsonArray.orEmpty().mapNotNull { e ->
                runCatching { decodeRecord(e.jsonObject) }.getOrNull().also { if (it == null) skipped++ }
            }
            MaintenanceLoadResult(
                MaintenanceLog(items, history),
                problem = if (skipped > 0) "$skipped unreadable maintenance entr${if (skipped == 1) "y was" else "ies were"} skipped" else null,
                kind = if (skipped > 0) StoreProblem.ENTRIES_SKIPPED else null,
            )
        } catch (e: Exception) {
            failed("maintenance file could not be read: ${e.javaClass.simpleName}")
        }
    }

    override fun save(log: MaintenanceLog) {
        if (lastLoadLostData && Files.exists(file) && !Files.exists(backupFile)) {
            Files.copy(file, backupFile)
        }
        lastLoadLostData = false
        val root = buildJsonObject {
            put("formatVersion", JsonPrimitive(FORMAT_VERSION))
            put("items", buildJsonArray { log.items.forEach { add(encodeItem(it)) } })
            put("history", buildJsonArray { log.history.forEach { add(encodeRecord(it)) } })
        }
        file.parent?.let { Files.createDirectories(it) }
        val temp = file.resolveSibling("${file.fileName}.tmp")
        temp.writeText(root.toString(), Charsets.UTF_8)
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun failed(problem: String, kind: StoreProblem = StoreProblem.UNREADABLE) = MaintenanceLoadResult(MaintenanceLog(), problem, kind)

    private fun encodeItem(i: MaintenanceItem): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(i.id.toString()))
        put("name", JsonPrimitive(i.name))
        put("intervalKm", i.intervalKm?.let(::JsonPrimitive) ?: JsonNull)
        put("intervalMonths", i.intervalMonths?.let(::JsonPrimitive) ?: JsonNull)
        put("lastServiceKm", i.lastServiceKm?.let(::JsonPrimitive) ?: JsonNull)
        put("lastServiceDate", JsonPrimitive(i.lastServiceDate.toString()))
    }

    /**
     * Guardian F9: strict — a JSON null is "not given", but a value of the wrong type fails the WHOLE
     * entry (skipped and disclosed) instead of silently dropping one interval half.
     */
    private fun optionalDouble(o: JsonObject, key: String): Double? {
        val e = o[key] ?: return null
        if (e is JsonNull) return null
        return e.jsonPrimitive.doubleOrNull ?: error("$key is not a number")
    }

    private fun optionalInt(o: JsonObject, key: String): Int? {
        val e = o[key] ?: return null
        if (e is JsonNull) return null
        return e.jsonPrimitive.intOrNull ?: error("$key is not a whole number")
    }

    private fun requiredString(o: JsonObject, key: String): String =
        o.getValue(key).also { require(it !is JsonNull) { "$key is null" } }.jsonPrimitive.contentOrNull ?: error("$key is missing")

    private fun decodeItem(o: JsonObject) = MaintenanceItem(
        id = UUID.fromString(requiredString(o, "id")),
        name = requiredString(o, "name"),
        intervalKm = optionalDouble(o, "intervalKm"),
        intervalMonths = optionalInt(o, "intervalMonths"),
        lastServiceKm = optionalDouble(o, "lastServiceKm"),
        lastServiceDate = LocalDate.parse(requiredString(o, "lastServiceDate")),
    )

    private fun encodeRecord(r: ServiceRecord): JsonObject = buildJsonObject {
        put("itemId", JsonPrimitive(r.itemId.toString()))
        put("itemName", JsonPrimitive(r.itemName))
        put("date", JsonPrimitive(r.date.toString()))
        put("odometerKm", r.odometerKm?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun decodeRecord(o: JsonObject) = ServiceRecord(
        itemId = UUID.fromString(requiredString(o, "itemId")),
        itemName = requiredString(o, "itemName"),
        date = LocalDate.parse(requiredString(o, "date")),
        odometerKm = optionalDouble(o, "odometerKm"),
    )

    private companion object {
        const val FORMAT_VERSION = 1
    }
}
