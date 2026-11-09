package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.TripHistoryLoadResult
import com.aurocopilot.domain.analytics.TripHistoryProblem
import com.aurocopilot.domain.analytics.TripHistoryStore
import com.aurocopilot.domain.analytics.TripSummary
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.io.path.writeText

/**
 * A single-file, versioned JSON store for completed trips (post-Sprint-27 extension rung).
 * Deliberately not a database: the trip history is a bounded list of flat records, and a
 * file keeps the dependency footprint at zero while remaining inspectable.
 *
 * Format: `{ "formatVersion": 1, "trips": [ … ] }`, UTF-8, written temp-file-then-rename so
 * a crash mid-write cannot leave a half-recorded file in place.
 *
 * Fail-closed reads: an unreadable file, an unknown format version, or malformed entries are
 * reported through [TripHistoryLoadResult.problem] — recovered trips are returned, nothing
 * is silently invented, and the repository discloses the problem instead of presenting a
 * wiped history as a fresh install.
 */
class JsonTripHistoryStore(
    private val file: Path,
    private val maxTrips: Int = com.aurocopilot.domain.analytics.DEFAULT_MAX_STORED_TRIPS,
    /**
     * ACR-D1 (ADR-118): with a cipher the trips are sealed at rest in `<file>.sealed`. A plaintext
     * [file] left by an earlier version is migrated ONCE: read, sealed, the sealed file read back and
     * compared, and only then the plaintext deleted. A plaintext file that cannot be read whole is
     * never deleted (its problem is disclosed and it stays where it is).
     */
    private val cipher: StoreCipher? = null,
) : TripHistoryStore {

    /** The file the trips live in: the sealed sibling when a cipher is bound. */
    val activeFile: Path = if (cipher != null) file.resolveSibling("${file.fileName}.sealed") else file

    /** True when the last load could not read the whole file; the next save keeps the original aside. */
    private var lastLoadLostData = false

    /** Where an unreadable or partly unreadable trip file is preserved before it is replaced. */
    val backupFile: Path get() = activeFile.resolveSibling("${activeFile.fileName}.unreadable-backup")

    override fun load(): TripHistoryLoadResult = loadInner().also { lastLoadLostData = it.problem != null && Files.exists(activeFile) }

    private fun loadInner(): TripHistoryLoadResult {
        if (cipher != null && !Files.exists(activeFile) && Files.exists(file)) return migratePlaintext()
        if (!Files.exists(activeFile)) return TripHistoryLoadResult(trips = emptyList(), problem = null)
        val loaded = try {
            parse(readActive())
        } catch (e: Exception) {
            // Class name only: an exception message can carry a path (Phase 0.5 §22).
            val what = if (cipher != null) "could not be opened (sealed at rest)" else "could not be read"
            problem("trip history file $what (${e.javaClass.simpleName})", TripHistoryProblem.UNREADABLE)
        }
        // Guardian G2: an older plaintext file that could not be migrated is still on the device. It
        // stays disclosed on every load until it is resolved — never silently out of view.
        if (cipher != null && Files.exists(file) && loaded.problem == null) {
            return loaded.copy(
                problem = "an older trip history file could not be moved into encrypted storage and is kept unchanged",
                kind = TripHistoryProblem.ENTRIES_SKIPPED,
            )
        }
        return loaded
    }

    private fun readActive(): String =
        if (cipher == null) {
            readUtf8Strict(activeFile)
        } else {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(cipher.open(Files.readAllBytes(activeFile)))).toString()
        }

    /** ACR-D1: the one-time plaintext → sealed migration, verified before the plaintext goes. */
    private fun migratePlaintext(): TripHistoryLoadResult {
        val plain = try {
            parse(readUtf8Strict(file))
        } catch (e: Exception) {
            return problem("trip history file could not be read (${e.javaClass.simpleName})", TripHistoryProblem.UNREADABLE)
        }
        if (plain.problem != null) return plain // not read whole: left in place, disclosed, never deleted
        // Guardian G2: no failure here may escape load() — a seal or disk failure must not stop the
        // app from starting. The plaintext stays until a verified sealed copy exists.
        val verified = try {
            save(plain.trips)
            parse(readActive())
        } catch (e: Exception) {
            null
        }
        if (verified == null || verified.problem != null || verified.trips != plain.trips) {
            runCatching { Files.deleteIfExists(activeFile) }
            return plain.copy(
                problem = "trip history could not be moved into encrypted storage; the original file was kept",
                kind = TripHistoryProblem.ENTRIES_SKIPPED,
            )
        }
        return try {
            Files.delete(file)
            verified
        } catch (e: Exception) {
            verified.copy(problem = "an older trip history file could not be removed after encryption", kind = TripHistoryProblem.ENTRIES_SKIPPED)
        }
    }

    private fun parse(text: String): TripHistoryLoadResult {
        run {
            val root = Json.parseToJsonElement(text).jsonObject
            val formatVersion = root["formatVersion"]?.jsonPrimitive?.intOrNull
                ?: return problem("trip history file is missing its formatVersion marker", TripHistoryProblem.UNREADABLE)
            if (formatVersion != FORMAT_VERSION) {
                return problem(
                    "trip history format version $formatVersion is not supported " +
                        "(expected $FORMAT_VERSION) — the file was left untouched",
                    TripHistoryProblem.UNSUPPORTED_VERSION,
                )
            }
            val entries = root["trips"]?.jsonArray ?: emptyList<JsonElement>()
            val decoded = mutableListOf<TripSummary>()
            var skipped = 0
            for (entry in entries) {
                // A malformed entry is skipped (and disclosed) rather than aborting the
                // whole read: the contract allows partial recovery, never silent loss.
                val trip = runCatching { decodeTrip(entry.jsonObject) }.getOrNull()
                if (trip == null) skipped++ else decoded += trip
            }
            val problem = if (skipped > 0) {
                "$skipped unreadable trip entr${if (skipped == 1) "y was" else "ies were"} skipped"
            } else {
                null
            }
            return TripHistoryLoadResult(
                trips = decoded.sortedBy { it.startTime },
                problem = problem,
                kind = if (skipped > 0) TripHistoryProblem.ENTRIES_SKIPPED else null,
            )
        }
    }

    override fun save(trips: List<TripSummary>) {
        if (lastLoadLostData && Files.exists(activeFile) && !Files.exists(backupFile)) Files.copy(activeFile, backupFile)
        lastLoadLostData = false
        val root = buildJsonObject {
            put("formatVersion", JsonPrimitive(FORMAT_VERSION))
            put(
                "trips",
                buildJsonArray {
                    trips.takeLast(maxTrips).forEach { add(encodeTrip(it)) }
                },
            )
        }
        activeFile.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        val temp = activeFile.resolveSibling(activeFile.fileName.toString() + ".tmp")
        if (cipher == null) {
            temp.writeText(root.toString(), Charsets.UTF_8)
        } else {
            Files.write(temp, cipher.seal(root.toString().toByteArray(Charsets.UTF_8)))
        }
        try {
            Files.move(temp, activeFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(temp, activeFile, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun encodeTrip(trip: TripSummary): JsonObject = buildJsonObject {
        putString("tripId", trip.tripId.toString())
        putString("vehicleScope", trip.vehicleScope)
        putLong("startTimeEpochMs", trip.startTime.toEpochMilli())
        putLong("endTimeEpochMs", trip.endTime?.toEpochMilli())
        putDouble("distanceKm", trip.distanceKm)
        putLong("durationSeconds", trip.durationSeconds)
        putDouble("avgSpeedKph", trip.avgSpeedKph)
        putDouble("maxSpeedKph", trip.maxSpeedKph)
        putLong("idleSeconds", trip.idleSeconds)
        putInt("hardAccelerationEvents", trip.hardAccelerationEvents)
        putInt("hardBrakingEvents", trip.hardBrakingEvents)
        putDouble("speedConsistency", trip.speedConsistency)
        putLong("speedingSeconds", trip.speedingSeconds)
        putDouble("fuelConsumptionLPer100Km", trip.fuelConsumptionLPer100Km)
        putDouble("energyConsumptionWhPerKm", trip.energyConsumptionWhPerKm)
        trip.drivingScore?.let { put("drivingScore", encodeScore(it)) }
    }

    private fun encodeScore(score: DrivingScore): JsonObject = buildJsonObject {
        putDouble("overall", score.overall)
        putDouble("coverage", score.coverage)
        putString("unavailableReason", score.unavailableReason)
        put(
            "components",
            buildJsonArray {
                score.components.forEach { component ->
                    add(encodeComponent(component))
                }
            },
        )
    }

    private fun encodeComponent(component: DrivingScoreComponent): JsonObject = buildJsonObject {
        putString("id", component.id)
        putString("label", component.label)
        putDouble("weight", component.weight)
        putDouble("score", component.score)
        putBoolean("available", component.available)
        putString("unavailableReason", component.unavailableReason)
        putString("formula", component.formula)
        putString("detail", component.detail)
    }

    private fun decodeTrip(obj: JsonObject): TripSummary? {
        val tripId = obj.string("tripId")?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return null
        val vehicleScope = obj.string("vehicleScope") ?: return null
        val startTime = obj.long("startTimeEpochMs")?.let { Instant.ofEpochMilli(it) } ?: return null
        return TripSummary(
            tripId = tripId,
            vehicleScope = vehicleScope,
            startTime = startTime,
            endTime = obj.long("endTimeEpochMs")?.let { Instant.ofEpochMilli(it) },
            distanceKm = obj.double("distanceKm"),
            durationSeconds = obj.long("durationSeconds"),
            avgSpeedKph = obj.double("avgSpeedKph"),
            maxSpeedKph = obj.double("maxSpeedKph"),
            idleSeconds = obj.long("idleSeconds"),
            hardAccelerationEvents = obj.int("hardAccelerationEvents"),
            hardBrakingEvents = obj.int("hardBrakingEvents"),
            speedConsistency = obj.double("speedConsistency"),
            // ACR-D3: absent in every trip written before ADR-120 — "not measured".
            speedingSeconds = obj.long("speedingSeconds"),
            fuelConsumptionLPer100Km = obj.double("fuelConsumptionLPer100Km"),
            energyConsumptionWhPerKm = obj.double("energyConsumptionWhPerKm"),
            drivingScore = obj["drivingScore"]?.let { decodeScore(it.jsonObject) },
        )
    }

    private fun decodeScore(obj: JsonObject): DrivingScore = DrivingScore(
        overall = obj.double("overall"),
        coverage = obj.double("coverage") ?: 0.0,
        unavailableReason = obj.string("unavailableReason"),
        components = (obj["components"] as? JsonArray)?.mapNotNull { decodeComponent(it.jsonObject) }
            ?: emptyList(),
    )

    private fun decodeComponent(obj: JsonObject): DrivingScoreComponent? {
        val id = obj.string("id") ?: return null
        val label = obj.string("label") ?: return null
        val weight = obj.double("weight") ?: return null
        val available = obj["available"]?.jsonPrimitive?.booleanOrNull ?: false
        val score = obj.double("score")
        if (available != (score != null)) return null
        return DrivingScoreComponent(
            id = id,
            label = label,
            weight = weight,
            score = score,
            available = available,
            unavailableReason = obj.string("unavailableReason"),
            formula = obj.string("formula") ?: "",
            detail = obj.string("detail"),
        )
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull

    // Explicit JsonPrimitive wrapping: the builder's typed `put` conveniences are not in
    // scope in this kotlinx.serialization version, so nulls are written as JsonNull and
    // values as primitives — round-trip symmetry with the decoders above.
    private fun JsonObjectBuilder.putString(key: String, value: String?) {
        put(key, if (value == null) JsonNull else JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.putLong(key: String, value: Long?) {
        put(key, if (value == null) JsonNull else JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.putInt(key: String, value: Int?) {
        put(key, if (value == null) JsonNull else JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.putDouble(key: String, value: Double?) {
        put(key, if (value == null) JsonNull else JsonPrimitive(value))
    }

    private fun JsonObjectBuilder.putBoolean(key: String, value: Boolean) {
        put(key, JsonPrimitive(value))
    }

    private fun JsonObject.long(key: String): Long? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.longOrNull

    private fun JsonObject.int(key: String): Int? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull

    private fun JsonObject.double(key: String): Double? =
        this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.doubleOrNull

    private fun problem(message: String, kind: TripHistoryProblem): TripHistoryLoadResult =
        TripHistoryLoadResult(trips = emptyList(), problem = message, kind = kind)

    companion object {
        /** Bump only with a decode path for the previous version — never silently. */
        const val FORMAT_VERSION: Int = 1
    }
}
