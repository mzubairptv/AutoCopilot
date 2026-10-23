package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DashboardPreferences
import com.aurocopilot.domain.analytics.DashboardPreferencesLoadResult
import com.aurocopilot.domain.analytics.DashboardPreferencesStore
import com.aurocopilot.domain.analytics.StoreProblem
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * The driver's pinned signals as one versioned JSON file (`{ "formatVersion": 1, "pinned": [...] }`),
 * the same convention as [JsonMaintenanceStore]. Fail-closed: an unreadable file or an unknown version
 * loads as "no pins" with the problem stated; a pin list that breaks the model's rules (too many,
 * duplicates) is rejected as a whole rather than trimmed.
 */
class JsonDashboardPreferencesStore(private val file: Path) : DashboardPreferencesStore {

    /** True when the last load rejected the file: the first save then keeps the original aside. */
    private var lastLoadRejected = false

    /** Where a rejected file is preserved before it is replaced (same convention as [JsonMaintenanceStore]). */
    val backupFile: Path get() = file.resolveSibling("${file.fileName}.unreadable-backup")

    override fun load(): DashboardPreferencesLoadResult = loadInner().also { lastLoadRejected = it.problem != null && Files.exists(file) }

    private fun loadInner(): DashboardPreferencesLoadResult {
        if (!Files.exists(file)) return DashboardPreferencesLoadResult(DashboardPreferences(), null)
        return try {
            val root = Json.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
            val version = root["formatVersion"]?.jsonPrimitive?.intOrNull
                ?: return failed("pinned-signals file is missing its formatVersion marker")
            if (version != FORMAT_VERSION) return failed("pinned-signals format version $version is not supported (expected $FORMAT_VERSION)", StoreProblem.UNSUPPORTED_VERSION)
            // Strict: the key must exist, and every element must be a JSON string — `5` or `null` is
            // never turned into the id "5" or "null".
            val array = root["pinned"]?.jsonArray ?: return failed("pinned-signals file has no pinned list")
            val pinned = array.map { e ->
                val p = e as? JsonPrimitive
                if (p == null || !p.isString) return failed("pinned-signals file holds a non-text entry")
                p.content
            }
            DashboardPreferencesLoadResult(DashboardPreferences(pinned), null)
        } catch (e: Exception) {
            failed("pinned signals could not be read (${e.javaClass.simpleName})")
        }
    }

    override fun save(preferences: DashboardPreferences) {
        if (lastLoadRejected && Files.exists(file) && !Files.exists(backupFile)) Files.copy(file, backupFile)
        lastLoadRejected = false
        val root = buildJsonObject {
            put("formatVersion", JsonPrimitive(FORMAT_VERSION))
            put("pinned", buildJsonArray { preferences.pinnedMetricIds.forEach { add(JsonPrimitive(it)) } })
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

    private fun failed(problem: String, kind: StoreProblem = StoreProblem.UNREADABLE) = DashboardPreferencesLoadResult(DashboardPreferences(), problem, kind)

    private companion object {
        const val FORMAT_VERSION = 1
    }
}
