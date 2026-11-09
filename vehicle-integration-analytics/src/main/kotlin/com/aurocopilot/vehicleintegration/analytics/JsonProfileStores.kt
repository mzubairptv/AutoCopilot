package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.ActivityEntry
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityLoadResult
import com.aurocopilot.domain.analytics.ActivityLogStore
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.analytics.DriverProfile
import com.aurocopilot.domain.analytics.DriverRoster
import com.aurocopilot.domain.analytics.DriverRosterStore
import com.aurocopilot.domain.analytics.DrivingSignalGroup
import com.aurocopilot.domain.analytics.DrivingSignalLimit
import com.aurocopilot.domain.analytics.MAX_ACTIVITY_ENTRIES
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.domain.analytics.RetentionLoadResult
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.RetentionPolicyStore
import com.aurocopilot.domain.analytics.RosterLoadResult
import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.StoreProblem
import com.aurocopilot.domain.analytics.SweepClockLoadResult
import com.aurocopilot.domain.analytics.SweepClockStore
import com.aurocopilot.vehicleintegration.analytics.VersionedJsonFile.Companion.optionalEnum
import com.aurocopilot.vehicleintegration.analytics.VersionedJsonFile.Companion.optionalString
import com.aurocopilot.vehicleintegration.analytics.VersionedJsonFile.Companion.requiredEnum
import com.aurocopilot.vehicleintegration.analytics.VersionedJsonFile.Companion.requiredString
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * ADR-089: the driver roster as one local JSON file — `{ formatVersion, activeId, profiles[] }`.
 * A profile entry that fails strict decoding (wrong type, unknown language/unit, blank name) is
 * skipped and disclosed, never repaired into something the driver did not enter.
 */
class JsonDriverRosterStore(file: Path) : DriverRosterStore {

    private val json = VersionedJsonFile(file, FORMAT_VERSION, "driver roster")

    val backupFile: Path get() = json.backupFile

    override fun load(): RosterLoadResult = when (val read = json.read()) {
        VersionedJsonFile.Read.Missing -> RosterLoadResult(DriverRoster(), problem = null)
        is VersionedJsonFile.Read.Failed -> RosterLoadResult(DriverRoster(), read.problem, read.kind)
        is VersionedJsonFile.Read.Root -> {
            var skipped = 0
            val profiles = read.root["profiles"]?.jsonArray.orEmpty().mapNotNull { e ->
                runCatching { decodeProfile(e.jsonObject) }.getOrNull().also { if (it == null) skipped++ }
            }.distinctBy { it.id }
            val activeId = try {
                optionalString(read.root, "activeId")?.let(UUID::fromString)
            } catch (e: Exception) {
                skipped++ // a broken selection is disclosed, then repaired to the first profile
                null
            }
            // Beyond the bound is only reachable by a hand-edited file: disclosed and backed up, never dropped silently.
            if (profiles.size > DriverRoster.MAX_PROFILES) skipped += profiles.size - DriverRoster.MAX_PROFILES
            val roster = DriverRoster(profiles.take(DriverRoster.MAX_PROFILES), activeId).normalized()
            if (skipped > 0) json.markEntriesLost()
            RosterLoadResult(
                roster,
                problem = if (skipped > 0) "$skipped unreadable profile entr${if (skipped == 1) "y was" else "ies were"} skipped" else null,
                kind = if (skipped > 0) StoreProblem.ENTRIES_SKIPPED else null,
            )
        }
    }

    override fun save(roster: DriverRoster) {
        json.write(
            JsonObject(
                mapOf(
                    "activeId" to (roster.activeId?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
                    "profiles" to JsonArray(roster.profiles.map(::encodeProfile)),
                ),
            ),
        )
    }

    private fun encodeProfile(p: DriverProfile): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(p.id.toString()))
        put("name", JsonPrimitive(p.name))
        put("language", JsonPrimitive(p.language.name))
        put("createdAt", JsonPrimitive(p.createdAt.toString()))
    }

    private fun decodeProfile(o: JsonObject) = DriverProfile(
        id = UUID.fromString(requiredString(o, "id")),
        name = requiredString(o, "name"),
        language = requiredEnum<ProfileLanguage>(o, "language"),
        createdAt = Instant.parse(requiredString(o, "createdAt")),
    )

    private companion object {
        const val FORMAT_VERSION = 1
    }
}

/**
 * ADR-089: the activity log as one local JSON file — `{ formatVersion, entries[] }`, newest first.
 * Entries hold closed values only (see [ActivityEntry]); a subject that is not a closed id fails
 * the entry on read exactly as it fails construction.
 *
 * ADR-092: with a [cipher] the file is sealed at rest. The composition root ALWAYS passes one — the
 * activity log is never written in plaintext on a device; null exists for the store-convention tests.
 */
class JsonActivityLogStore(file: Path, cipher: StoreCipher? = null) : ActivityLogStore {

    private val json = VersionedJsonFile(file, FORMAT_VERSION, "activity log", cipher)

    val backupFile: Path get() = json.backupFile

    override fun load(): ActivityLoadResult = when (val read = json.read()) {
        VersionedJsonFile.Read.Missing -> ActivityLoadResult(emptyList(), problem = null)
        is VersionedJsonFile.Read.Failed -> ActivityLoadResult(emptyList(), read.problem, read.kind)
        is VersionedJsonFile.Read.Root -> {
            var skipped = 0
            val entries = read.root["entries"]?.jsonArray.orEmpty().mapNotNull { e ->
                runCatching { decodeEntry(e.jsonObject) }.getOrNull().also { if (it == null) skipped++ }
            }.sortedByDescending { it.at }.take(MAX_ACTIVITY_ENTRIES)
            if (skipped > 0) json.markEntriesLost()
            ActivityLoadResult(
                entries,
                problem = if (skipped > 0) "$skipped unreadable activity entr${if (skipped == 1) "y was" else "ies were"} skipped" else null,
                kind = if (skipped > 0) StoreProblem.ENTRIES_SKIPPED else null,
            )
        }
    }

    override fun save(entries: List<ActivityEntry>) {
        json.write(JsonObject(mapOf("entries" to JsonArray(entries.map(::encodeEntry)))))
    }

    private fun encodeEntry(e: ActivityEntry): JsonObject = buildJsonObject {
        put("id", JsonPrimitive(e.id.toString()))
        put("at", JsonPrimitive(e.at.toString()))
        put("profileId", e.profileId?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
        put("kind", JsonPrimitive(e.kind.name))
        put("outcome", e.outcome?.let { JsonPrimitive(it.name) } ?: JsonNull)
        put("subject", e.subject?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun decodeEntry(o: JsonObject) = ActivityEntry(
        id = UUID.fromString(requiredString(o, "id")),
        at = Instant.parse(requiredString(o, "at")),
        profileId = optionalString(o, "profileId")?.let(UUID::fromString),
        kind = requiredEnum<ActivityKind>(o, "kind"),
        outcome = optionalEnum<ActivityOutcome>(o, "outcome"),
        subject = optionalString(o, "subject"),
    )

    private companion object {
        const val FORMAT_VERSION = 1
    }
}

/** ACR-D5 (ADR-141 D3): when the last cleanup ran. An unreadable file holds cleanups back; it is never read as "no record". */
class JsonSweepClockStore(file: Path) : SweepClockStore {

    private val json = VersionedJsonFile(file, FORMAT_VERSION, "retention clock")

    override fun load(): SweepClockLoadResult = when (val read = json.read()) {
        VersionedJsonFile.Read.Missing -> SweepClockLoadResult(lastSweepAt = null)
        is VersionedJsonFile.Read.Failed -> SweepClockLoadResult(lastSweepAt = null, kind = read.kind)
        is VersionedJsonFile.Read.Root -> try {
            SweepClockLoadResult(Instant.parse(requiredString(read.root, "lastSweepAt")))
        } catch (e: Exception) {
            json.markEntriesLost()
            SweepClockLoadResult(lastSweepAt = null, kind = StoreProblem.UNREADABLE)
        }
    }

    override fun save(at: Instant) {
        json.write(JsonObject(mapOf("lastSweepAt" to JsonPrimitive(at.toString()))))
    }

    private companion object {
        const val FORMAT_VERSION = 1
    }
}

/**
 * ADR-089: the driver's retention choices — `{ formatVersion, trips, activity, conversation }`.
 * An unreadable file or an unknown period is a stated [StoreProblem] and the result carries the
 * default policy for DISPLAY only: the retention controller does not sweep on a policy it could
 * not read, because guessing periods could delete history the driver chose to keep (deletion is
 * the one outcome that cannot be undone). Pruning resumes once the driver saves a policy again.
 */
class JsonRetentionPolicyStore(file: Path) : RetentionPolicyStore {

    private val json = VersionedJsonFile(file, FORMAT_VERSION, "retention policy")

    override fun load(): RetentionLoadResult = when (val read = json.read()) {
        VersionedJsonFile.Read.Missing -> RetentionLoadResult(RetentionPolicy(), problem = null)
        is VersionedJsonFile.Read.Failed -> RetentionLoadResult(RetentionPolicy(), read.problem, read.kind)
        is VersionedJsonFile.Read.Root -> try {
            RetentionLoadResult(
                RetentionPolicy(
                    trips = requiredEnum<RetentionPeriod>(read.root, "trips"),
                    activity = requiredEnum<RetentionPeriod>(read.root, "activity"),
                    conversation = requiredEnum<RetentionPeriod>(read.root, "conversation"),
                    // ACR-D1: absent (every file written before ADR-118) or null = off.
                    drivingData = optionalEnum<RetentionPeriod>(read.root, "drivingData"),
                    // ACR-D5: absent in every file written before ADR-141.
                    drivingDataAfterOff = optionalEnum<RetentionPeriod>(read.root, "drivingDataAfterOff"),
                    drivingSignalLimits = signalLimits(read.root),
                ),
                problem = null,
            )
        } catch (e: Exception) {
            json.markEntriesLost()
            RetentionLoadResult(RetentionPolicy(), "retention policy could not be read: ${e.javaClass.simpleName}", StoreProblem.UNREADABLE)
        }
    }

    override fun save(policy: RetentionPolicy) {
        json.write(
            JsonObject(
                mapOf(
                    "trips" to JsonPrimitive(policy.trips.name),
                    "activity" to JsonPrimitive(policy.activity.name),
                    "conversation" to JsonPrimitive(policy.conversation.name),
                    "drivingData" to (policy.drivingData?.let { JsonPrimitive(it.name) } ?: JsonNull),
                    "drivingDataAfterOff" to (policy.drivingDataAfterOff?.let { JsonPrimitive(it.name) } ?: JsonNull),
                    "drivingSignalLimits" to JsonObject(policy.drivingSignalLimits.entries.associate { (g, l) -> g.name to JsonPrimitive(l.name) }),
                ),
            ),
        )
    }

    /** Strict: an unknown group or limit fails the whole load, and a policy that could not be read prunes nothing. */
    private fun signalLimits(root: JsonObject): Map<DrivingSignalGroup, DrivingSignalLimit> {
        val element = root["drivingSignalLimits"] ?: return emptyMap()
        if (element is JsonNull) return emptyMap()
        return element.jsonObject.entries.associate { (group, limit) ->
            val name = limit.jsonPrimitive
            require(name.isString) { "a signal limit is not a string" }
            enumValueOf<DrivingSignalGroup>(group) to enumValueOf<DrivingSignalLimit>(name.content)
        }
    }

    private companion object {
        const val FORMAT_VERSION = 1
    }
}
