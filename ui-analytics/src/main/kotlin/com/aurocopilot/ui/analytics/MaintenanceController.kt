package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.MaintenanceStore
import com.aurocopilot.domain.analytics.markServiced
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Dashboard-features rung: the single writer of the driver's maintenance schedule. Holds the log as
 * a [StateFlow] for the Service surface, and persists every change through the [MaintenanceStore]
 * port before publishing it — a save that throws leaves the shown log unchanged and states the
 * failure in [problem], so the screen never shows an entry the file does not hold.
 *
 * A LOAD problem (an unreadable or partly unreadable file) stays stated after later saves: the store
 * keeps the original file as a backup before its first overwrite (guardian F3), and the driver should
 * still be told that some entries could not be read.
 */
class MaintenanceController(
    private val store: MaintenanceStore,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) {
    private val _log: MutableStateFlow<MaintenanceLog>
    private val _problem: MutableStateFlow<StoreIssue?>
    private val loadProblem: StoreIssue?

    init {
        val loaded = store.load()
        loadProblem = loaded.kind?.let { StoreIssue.Load(it) }
        _log = MutableStateFlow(loaded.log)
        _problem = MutableStateFlow(loadProblem)
    }

    val log: StateFlow<MaintenanceLog> get() = _log

    /** A load or save problem (closed, localised by the surface); null when the schedule is healthy. */
    val problem: StateFlow<StoreIssue?> get() = _problem

    /** Adds an item last serviced today (and at [MaintenanceInput.Valid.lastServiceKm] when given). */
    fun add(input: MaintenanceInput.Valid): Boolean = commit(
        _log.value.copy(
            items = _log.value.items + MaintenanceItem(
                id = idGenerator(),
                name = input.name,
                intervalKm = input.intervalKm,
                intervalMonths = input.intervalMonths,
                lastServiceKm = input.lastServiceKm,
                lastServiceDate = today(),
            ),
        ),
    )

    /** Logs a service today; [odometerKm] is the vehicle's CURRENT reading, or null when it has none. */
    fun markServiced(itemId: UUID, odometerKm: Double?): Boolean = commit(_log.value.markServiced(itemId, today(), odometerKm))

    fun delete(itemId: UUID): Boolean = commit(_log.value.copy(items = _log.value.items.filterNot { it.id == itemId }))

    private fun commit(next: MaintenanceLog): Boolean = try {
        store.save(next)
        _log.value = next
        _problem.value = loadProblem
        true
    } catch (e: Exception) {
        // Class name only — a message could carry a path (Phase 0.5 §22).
        _problem.value = StoreIssue.SaveFailed(e.javaClass.simpleName)
        false
    }
}

/** A persistence problem, as a closed set the surfaces localise; [SaveFailed.cause] is a class name only. */
sealed interface StoreIssue {
    data class Load(val kind: com.aurocopilot.domain.analytics.StoreProblem) : StoreIssue
    data class SaveFailed(val cause: String) : StoreIssue
}
