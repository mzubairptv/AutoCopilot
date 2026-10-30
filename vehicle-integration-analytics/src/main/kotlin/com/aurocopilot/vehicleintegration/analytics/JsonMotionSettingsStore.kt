package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.MotionSettingsLoad
import com.aurocopilot.domain.analytics.MotionSettingsStore
import java.nio.file.Path
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * ACR-D3 (ADR-120): the driver's motion choices — `{ formatVersion, gpsForSpeed, speedLimitKph }`. An
 * unreadable file, or a limit outside the closed set, is a stated problem and the DEFAULTS are used:
 * GPS off and no speeding measure (fail closed: never a guessed limit, never GPS turned on by a file).
 */
class JsonMotionSettingsStore(file: Path) : MotionSettingsStore {

    private val json = VersionedJsonFile(file, FORMAT_VERSION, "motion settings")

    override fun load(): MotionSettingsLoad = when (val read = json.read()) {
        VersionedJsonFile.Read.Missing -> MotionSettingsLoad(MotionSettings())
        is VersionedJsonFile.Read.Failed -> MotionSettingsLoad(MotionSettings(), read.problem)
        is VersionedJsonFile.Read.Root -> try {
            val gps = read.root["gpsForSpeed"]?.jsonPrimitive?.booleanOrNull ?: false
            val limit = read.root["speedLimitKph"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull
            MotionSettingsLoad(MotionSettings(gpsForSpeed = gps, speedLimitKph = limit))
        } catch (e: Exception) {
            MotionSettingsLoad(MotionSettings(), "motion settings could not be read: ${e.javaClass.simpleName}")
        }
    }

    override fun save(settings: MotionSettings) {
        json.write(
            JsonObject(
                mapOf(
                    "gpsForSpeed" to JsonPrimitive(settings.gpsForSpeed),
                    "speedLimitKph" to (settings.speedLimitKph?.let(::JsonPrimitive) ?: JsonNull),
                ),
            ),
        )
    }

    private companion object {
        const val FORMAT_VERSION = 1
    }
}
