package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.StoreProblem
import com.aurocopilot.domain.analytics.VehicleProfile
import com.aurocopilot.domain.analytics.VehicleProfileLoadResult
import com.aurocopilot.domain.analytics.VehicleProfileStore
import com.aurocopilot.vehicleintegration.analytics.VersionedJsonFile.Companion.requiredString
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ACR-D4 (ADR-128): the driver's car as one local file, `{ formatVersion, profile }`, sealed at rest under
 * the activity log's custody. Decoding is strict: a value of the wrong type fails the whole profile, which
 * is disclosed and kept aside, never repaired into something the driver did not enter.
 */
class JsonVehicleProfileStore(private val file: Path, cipher: StoreCipher? = null) : VehicleProfileStore {

    private val json = VersionedJsonFile(file, FORMAT_VERSION, "vehicle profile", cipher)

    val backupFile: Path get() = json.backupFile

    override fun load(): VehicleProfileLoadResult = when (val read = json.read()) {
        VersionedJsonFile.Read.Missing -> VehicleProfileLoadResult(null, problem = null)
        is VersionedJsonFile.Read.Failed -> VehicleProfileLoadResult(null, read.problem, read.kind)
        is VersionedJsonFile.Read.Root -> {
            val entry = read.root["profile"]
            if (entry == null || entry is JsonNull) {
                VehicleProfileLoadResult(null, problem = null)
            } else {
                val decoded = runCatching { decode(entry.jsonObject) }.getOrNull()
                if (decoded == null) json.markEntriesLost()
                VehicleProfileLoadResult(
                    decoded,
                    problem = if (decoded == null) "the saved vehicle profile was unreadable" else null,
                    kind = if (decoded == null) StoreProblem.ENTRIES_SKIPPED else null,
                )
            }
        }
    }

    override fun save(profile: VehicleProfile) {
        json.write(JsonObject(mapOf("profile" to encode(profile))))
    }

    override fun delete() {
        // A crash between write and move leaves the temp file. The live file goes last, so a failure part way
        // leaves the car shown and still held, and the driver can try again.
        Files.deleteIfExists(file.resolveSibling("${file.fileName}.tmp"))
        Files.deleteIfExists(json.backupFile)
        Files.deleteIfExists(file)
    }

    private fun encode(p: VehicleProfile): JsonObject = buildJsonObject {
        put("schemaVersion", JsonPrimitive(p.schemaVersion))
        put("profileId", JsonPrimitive(p.profileId.toString()))
        put("make", JsonPrimitive(p.make))
        put("model", JsonPrimitive(p.model))
        put("modelYear", p.modelYear?.let(::JsonPrimitive) ?: JsonNull)
        put("engineCc", p.engineCc?.let(::JsonPrimitive) ?: JsonNull)
        put("fuelTankLitres", p.fuelTankLitres?.let(::JsonPrimitive) ?: JsonNull)
        put("referenceConsumptionLPer100Km", p.referenceConsumptionLPer100Km?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun decode(o: JsonObject) = VehicleProfile(
        schemaVersion = optionalInt(o, "schemaVersion") ?: error("schemaVersion is required"),
        profileId = UUID.fromString(requiredString(o, "profileId")),
        make = requiredString(o, "make"),
        model = requiredString(o, "model"),
        modelYear = optionalInt(o, "modelYear"),
        engineCc = optionalInt(o, "engineCc"),
        fuelTankLitres = optionalDouble(o, "fuelTankLitres"),
        referenceConsumptionLPer100Km = optionalDouble(o, "referenceConsumptionLPer100Km"),
    )

    private fun optionalDouble(o: JsonObject, key: String): Double? {
        val e = o[key] ?: return null
        if (e is JsonNull) return null
        if (e.jsonPrimitive.isString) error("$key is a string, not a number")
        return e.jsonPrimitive.doubleOrNull ?: error("$key is not a number")
    }

    private fun optionalInt(o: JsonObject, key: String): Int? {
        val e = o[key] ?: return null
        if (e is JsonNull) return null
        if (e.jsonPrimitive.isString) error("$key is a string, not a number")
        return e.jsonPrimitive.intOrNull ?: error("$key is not a whole number")
    }

    private companion object {
        const val FORMAT_VERSION = 1
    }
}
