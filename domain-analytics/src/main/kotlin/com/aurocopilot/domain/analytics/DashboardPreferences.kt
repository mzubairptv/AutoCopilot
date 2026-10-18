package com.aurocopilot.domain.analytics

/**
 * Dashboard-favourites rung: the driver's pinned signals — the customizable-dashboard pattern of
 * consumer car apps, kept deliberately small. A pin is a PRESENTATION preference: it reorders the
 * parked Live view and never adds a signal, changes a reading, or alters what is shown while driving
 * (the driving glance stays the fixed safety set).
 */
data class DashboardPreferences(val pinnedMetricIds: List<String> = emptyList()) {
    init {
        require(pinnedMetricIds.size <= MAX_PINS) { "at most $MAX_PINS pinned signals, was ${pinnedMetricIds.size}" }
        require(pinnedMetricIds.toSet().size == pinnedMetricIds.size) { "a signal is pinned at most once" }
        require(pinnedMetricIds.all { it.isNotBlank() }) { "a pinned id must not be blank" }
    }

    /** Pins [metricId] (appended) or unpins it; null when pinning would exceed [MAX_PINS]. */
    fun toggled(metricId: String): DashboardPreferences? = when {
        metricId in pinnedMetricIds -> copy(pinnedMetricIds = pinnedMetricIds - metricId)
        pinnedMetricIds.size >= MAX_PINS -> null
        else -> copy(pinnedMetricIds = pinnedMetricIds + metricId)
    }

    companion object {
        const val MAX_PINS: Int = 6
    }
}

/** A load of the pinned-signals preferences, plus a stated problem when the file could not be fully read. */
data class DashboardPreferencesLoadResult(
    val preferences: DashboardPreferences,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for [DashboardPreferences]. */
interface DashboardPreferencesStore {
    fun load(): DashboardPreferencesLoadResult
    fun save(preferences: DashboardPreferences)
}
