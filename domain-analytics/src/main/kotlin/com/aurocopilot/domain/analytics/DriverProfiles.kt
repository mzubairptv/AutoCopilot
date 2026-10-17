package com.aurocopilot.domain.analytics

import java.time.Instant
import java.util.UUID

/**
 * Driver profiles (profiles-activity-retention rung, ADR-089): the people who use this car, as the
 * car knows them — kept ONLY on this device, never synced, never sent anywhere.
 *
 * A profile is deliberately small: a name the driver chose and the language they speak to the car
 * in (it drives both the interface language and the speech recognizer's language). Units are not
 * per driver: the dashboards are metric and the spoken-answer unit is a car-wide preference read
 * when the app starts, so a per-driver unit setting would be a control that only half works. It is
 * not an identity (no account, no password, no contact
 * details), and it is not an authorization: every vehicle command is decided by the same
 * fail-closed policy whoever is selected. Switching driver changes presentation and attribution,
 * never what the car is allowed to do.
 */
data class DriverProfile(
    val id: UUID,
    val name: String,
    val language: ProfileLanguage,
    val createdAt: Instant,
) {
    init {
        require(name.isNotBlank()) { "a driver profile needs a name" }
        require(name.length <= MAX_NAME_LENGTH) { "a driver name is at most $MAX_NAME_LENGTH characters" }
    }

    companion object {
        const val MAX_NAME_LENGTH: Int = 30
    }
}

/** The language a driver speaks and reads — closed; a stored unknown value fails the entry (spec §0). */
enum class ProfileLanguage { EN, UR }

/**
 * Every profile on the device and which one is driving. [activeId] is null only when there are no
 * profiles at all; [DriverRoster.normalized] repairs a dangling active id to the first profile
 * rather than leaving the car with a selection that points at nobody.
 */
data class DriverRoster(
    val profiles: List<DriverProfile> = emptyList(),
    val activeId: UUID? = null,
) {
    val active: DriverProfile? get() = profiles.firstOrNull { it.id == activeId }

    /** The roster with [activeId] pointing at a real profile (the first) or null when empty. */
    fun normalized(): DriverRoster =
        if (active != null || (profiles.isEmpty() && activeId == null)) this
        else copy(activeId = profiles.firstOrNull()?.id)

    companion object {
        /** Bound on the roster: a car is shared by a household, not a fleet. */
        const val MAX_PROFILES: Int = 8
    }
}

/** Why a roster edit was refused — closed, so the surface can state it in either language. */
enum class RosterRefusal { NAME_BLANK, NAME_TOO_LONG, NAME_TAKEN, ROSTER_FULL, UNKNOWN_PROFILE }

/** The outcome of a pure roster edit: the new roster, or the stated reason nothing changed. */
sealed interface RosterEdit {
    data class Applied(val roster: DriverRoster) : RosterEdit
    data class Refused(val reason: RosterRefusal) : RosterEdit
}

/** Adds a profile and makes it active when it is the first one. Names are unique ignoring case and outer spaces. */
fun DriverRoster.add(
    name: String,
    language: ProfileLanguage,
    id: UUID,
    now: Instant,
): RosterEdit {
    val trimmed = name.trim()
    nameRefusal(trimmed, exceptId = null)?.let { return RosterEdit.Refused(it) }
    if (profiles.size >= DriverRoster.MAX_PROFILES) return RosterEdit.Refused(RosterRefusal.ROSTER_FULL)
    val profile = DriverProfile(id, trimmed, language, now)
    return RosterEdit.Applied(copy(profiles = profiles + profile, activeId = activeId ?: id).normalized())
}

/** Renames / re-languages one profile. */
fun DriverRoster.update(id: UUID, name: String, language: ProfileLanguage): RosterEdit {
    val existing = profiles.firstOrNull { it.id == id } ?: return RosterEdit.Refused(RosterRefusal.UNKNOWN_PROFILE)
    val trimmed = name.trim()
    nameRefusal(trimmed, exceptId = id)?.let { return RosterEdit.Refused(it) }
    val updated = existing.copy(name = trimmed, language = language)
    return RosterEdit.Applied(copy(profiles = profiles.map { if (it.id == id) updated else it }))
}

/** Selects the driver. Selecting an unknown id is refused, never silently ignored. */
fun DriverRoster.select(id: UUID): RosterEdit =
    if (profiles.none { it.id == id }) RosterEdit.Refused(RosterRefusal.UNKNOWN_PROFILE)
    else RosterEdit.Applied(copy(activeId = id))

/** Removes a profile; if it was driving, the first remaining profile takes over (or none). */
fun DriverRoster.remove(id: UUID): RosterEdit =
    if (profiles.none { it.id == id }) RosterEdit.Refused(RosterRefusal.UNKNOWN_PROFILE)
    else RosterEdit.Applied(copy(profiles = profiles.filterNot { it.id == id }, activeId = activeId.takeIf { it != id }).normalized())

private fun DriverRoster.nameRefusal(trimmed: String, exceptId: UUID?): RosterRefusal? = when {
    trimmed.isEmpty() -> RosterRefusal.NAME_BLANK
    trimmed.length > DriverProfile.MAX_NAME_LENGTH -> RosterRefusal.NAME_TOO_LONG
    profiles.any { it.id != exceptId && it.name.equals(trimmed, ignoreCase = true) } -> RosterRefusal.NAME_TAKEN
    else -> null
}

/** A roster load that may have recovered only part of the file — the store convention. */
data class RosterLoadResult(
    val roster: DriverRoster,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for the roster (one local file; see `JsonDriverRosterStore`). */
interface DriverRosterStore {
    fun load(): RosterLoadResult
    fun save(roster: DriverRoster)
}
