package com.aurocopilot.ui.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.DiagnosticsReading
import com.aurocopilot.domain.analytics.DiagnosticsUnavailableReason
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.MaintenanceDue
import com.aurocopilot.domain.analytics.MaintenanceItem
import com.aurocopilot.domain.analytics.MaintenanceLoadResult
import com.aurocopilot.domain.analytics.MaintenanceLog
import com.aurocopilot.domain.analytics.MaintenanceStore
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.TroubleCode
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.analytics.maintenanceStatus
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Dashboard-features rung: the health report, trip totals, odometer read, maintenance form and controller. */
class DashboardReportsTest {

    private val now: Instant = Instant.parse("2026-10-11T12:00:00Z")
    private val today: LocalDate = LocalDate.of(2026, 10, 11)

    private fun metric(id: String, type: MetricDataType = MetricDataType.FLOAT) = MetricDescriptor(
        id = id, label = id, category = MetricCategory.POWERTRAIN, dataType = type, unit = null, propertyId = id,
        source = MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
    )
    private fun ok(v: Value, at: Instant = now.minusSeconds(2)) = MetricValue.Success(v, at)

    private val speed = metric(MetricIds.VEHICLE_SPEED)
    private val low = metric(MetricIds.FUEL_LEVEL_LOW, MetricDataType.BOOLEAN)
    private val notAvailable = DiagnosticsReading.NotAvailable(DiagnosticsUnavailableReason.NO_APP_LEVEL_API)

    // ------------------------------------------------------------------ health report

    @Test
    fun `the calmest headline is 'nothing reported', and unavailable codes are never counted as zero`() {
        val r = healthReport(listOf(speed), mapOf(speed.id to ok(Value.NumberValue(10.0))), VehicleDataOrigin.PLATFORM, now, notAvailable, emptyList())
        assertEquals(HealthHeadline.NOTHING_REPORTED, r.headline)
        assertNull(r.storedCodes, "a platform that cannot read codes must not report 0 codes")
        assertEquals(0, r.warningSignals)
        assertFalse(HealthHeadline.entries.any { it.name.contains("GOOD") || it.name.contains("CLEAR") || it.name.contains("HEALTHY") })
    }

    @Test
    fun `a vehicle-raised warning or a stored code demands attention, an overdue reminder is its own headline`() {
        val warn = healthReport(listOf(low), mapOf(low.id to ok(Value.BooleanValue(true))), VehicleDataOrigin.PLATFORM, now, notAvailable, emptyList())
        assertEquals(HealthHeadline.ATTENTION, warn.headline)
        assertEquals(1, warn.activeWarnings)

        val codes = DiagnosticsReading.Codes(listOf(TroubleCode("P1001")), VehicleDataOrigin.SIMULATED, now)
        assertEquals(HealthHeadline.ATTENTION, healthReport(emptyList(), emptyMap(), VehicleDataOrigin.SIMULATED, now, codes, emptyList()).headline)

        val overdue = maintenanceStatus(MaintenanceItem(UUID.randomUUID(), "Oil", null, 6, null, today.minusMonths(7)), null, today)
        assertEquals(MaintenanceDue.OVERDUE, overdue.due)
        // A driver's own overdue reminder is named as such, never as a vehicle warning.
        assertEquals(HealthHeadline.SERVICE_DUE, healthReport(emptyList(), emptyMap(), null, now, notAvailable, listOf(overdue)).headline)
        assertEquals(HealthHeadline.ATTENTION, healthReport(listOf(low), mapOf(low.id to ok(Value.BooleanValue(true))), VehicleDataOrigin.PLATFORM, now, notAvailable, listOf(overdue)).headline)
    }

    @Test
    fun `stale, missing or due-soon items ask for a look - and the app infers no warning from a value`() {
        val stale = healthReport(listOf(speed), mapOf(speed.id to ok(Value.NumberValue(1.0), now.minus(STALE_AFTER).minusSeconds(1))), VehicleDataOrigin.PLATFORM, now, notAvailable, emptyList())
        assertEquals(HealthHeadline.REVIEW, stale.headline)
        assertEquals(1, stale.staleSignals)

        val waiting = healthReport(listOf(speed), emptyMap(), VehicleDataOrigin.PLATFORM, now, notAvailable, emptyList())
        assertEquals(HealthHeadline.REVIEW, waiting.headline)

        // A very low fuel LEVEL with no vehicle warning raised is not a warning.
        val fuel = metric(MetricIds.FUEL_LEVEL)
        val lowLevel = healthReport(listOf(fuel), mapOf(fuel.id to ok(Value.NumberValue(2.0))), VehicleDataOrigin.PLATFORM, now, notAvailable, emptyList())
        assertEquals(0, lowLevel.activeWarnings)
        assertEquals(HealthHeadline.NOTHING_REPORTED, lowLevel.headline)
    }

    /** ADR-167: the page prints the figures and the names side by side, so the two must be the same signals. */
    @Test
    fun `an unreadable trip file is not reported as nothing`() {
        assertEquals(HealthHeadline.REVIEW, healthReport(emptyList(), emptyMap(), null, now, notAvailable, emptyList(), tripFileProblem = true).headline)
    }

    @Test
    fun `the named gaps are exactly the signals behind the stale and no-value figures`() {
        val fuel = metric(MetricIds.FUEL_LEVEL)
        val coolant = metric(MetricIds.COOLANT_TEMP)
        val old = now.minus(STALE_AFTER).minusSeconds(1)
        val descriptors = listOf(speed, fuel, coolant, low)
        val readings = mapOf(speed.id to ok(Value.NumberValue(1.0)), fuel.id to ok(Value.NumberValue(40.0), old), low.id to ok(Value.BooleanValue(true), old))
        val report = healthReport(descriptors, readings, VehicleDataOrigin.PLATFORM, now, notAvailable, emptyList())
        val gaps = signalGaps(descriptors, readings, VehicleDataOrigin.PLATFORM, now)
        assertEquals(listOf(fuel), gaps.stale)
        assertEquals(listOf(coolant, low), gaps.missing) // a warning signal with no current value has no value to state
        assertEquals(report.staleSignals, gaps.stale.size)
        assertEquals(report.missingSignals, gaps.missing.size)
    }

    // ------------------------------------------------------------------ trip computer

    @Test
    fun `totals cover completed trips only and state how many trips each figure covers`() {
        fun trip(km: Double?, secs: Long?, score: Double?, open: Boolean = false) = TripSummary(
            tripId = UUID.randomUUID(), vehicleScope = "v", startTime = now.minusSeconds(3_600),
            endTime = if (open) null else now, distanceKm = km, durationSeconds = secs,
            drivingScore = score?.let { DrivingScore(overall = it, components = emptyList(), coverage = 1.0, unavailableReason = null) },
        )
        val t = tripTotals(listOf(trip(10.0, 600, 80.0), trip(5.5, 300, null), trip(null, null, 60.0), trip(99.0, 999, 10.0, open = true)))
        assertEquals(3, t.trips)
        assertEquals(15.5, t.totalKm)
        assertEquals(2, t.tripsWithDistance)
        assertEquals(900L, t.totalSeconds)
        assertEquals(70.0, t.averageScore)
        assertEquals(2, t.scoredTrips)
        val none = tripTotals(emptyList())
        assertNull(none.totalKm)
        assertNull(none.averageScore)
    }

    // ------------------------------------------------------------------ odometer

    @Test
    fun `only a current odometer reading counts`() {
        assertEquals(12_345.0, currentOdometerKm(mapOf(MetricIds.ODOMETER to ok(Value.NumberValue(12_345.0))), now))
        assertNull(currentOdometerKm(mapOf(MetricIds.ODOMETER to ok(Value.NumberValue(12_345.0), now.minus(STALE_AFTER))), now))
        assertNull(currentOdometerKm(emptyMap(), now))
        assertNull(currentOdometerKm(mapOf(MetricIds.ODOMETER to MetricValue.Unavailable("x", now)), now))
    }

    // ------------------------------------------------------------------ maintenance form

    @Test
    fun `the form accepts either interval, thousands separators, and rejects instead of clamping`() {
        assertEquals(MaintenanceInput.Valid("Oil change", 10_000.0, 12, 52_300.0), parseMaintenanceInput(" Oil change ", "10,000", "12", "52 300"))
        assertEquals(MaintenanceInput.Valid("Wipers", null, 6, null), parseMaintenanceInput("Wipers", "", "6", ""))
        mapOf(
            parseMaintenanceInput("", "1000", "", "") to MaintenanceInputError.NAME_MISSING,
            parseMaintenanceInput("x".repeat(61), "1000", "", "") to MaintenanceInputError.NAME_TOO_LONG,
            parseMaintenanceInput("Oil", "", "", "") to MaintenanceInputError.NO_INTERVAL,
            parseMaintenanceInput("Oil", "-5", "", "") to MaintenanceInputError.BAD_DISTANCE,
            parseMaintenanceInput("Oil", "0", "", "") to MaintenanceInputError.BAD_DISTANCE,
            parseMaintenanceInput("Oil", "", "2.5", "") to MaintenanceInputError.BAD_MONTHS,
            parseMaintenanceInput("Oil", "", "121", "") to MaintenanceInputError.BAD_MONTHS,
            parseMaintenanceInput("Oil", "1000", "", "abc") to MaintenanceInputError.BAD_ODOMETER,
        ).forEach { (got, want) -> assertEquals(MaintenanceInput.Invalid(want), got) }
        assertEquals(MaintenanceInputError.entries.size, MaintenanceInputError.entries.map(::inputErrorRes).toSet().size)
    }

    // ------------------------------------------------------------------ controller

    private class MemoryStore(
        var saved: MaintenanceLog = MaintenanceLog(),
        var failNext: Boolean = false,
        val loadProblem: String? = null,
        val kind: com.aurocopilot.domain.analytics.StoreProblem? = loadProblem?.let { com.aurocopilot.domain.analytics.StoreProblem.UNREADABLE },
    ) : MaintenanceStore {
        override fun load() = MaintenanceLoadResult(saved, loadProblem, kind)
        override fun save(log: MaintenanceLog) {
            if (failNext) { failNext = false; throw java.io.IOException("disk full at /data/x") }
            saved = log
        }
    }

    @Test
    fun `the controller persists before it shows, and a failed save changes nothing on screen`() {
        val store = MemoryStore()
        val c = MaintenanceController(store, today = { today }, idGenerator = { UUID.nameUUIDFromBytes("a".toByteArray()) })
        assertTrue(c.add(assertIs<MaintenanceInput.Valid>(parseMaintenanceInput("Oil", "10000", "", "50000"))))
        assertEquals(store.saved, c.log.value)
        val id = c.log.value.items.single().id

        assertTrue(c.markServiced(id, 60_100.0))
        assertEquals(60_100.0, store.saved.items.single().lastServiceKm)
        assertEquals(1, store.saved.history.size)

        store.failNext = true
        val before = c.log.value
        assertFalse(c.delete(id))
        assertEquals(before, c.log.value, "the screen must not show a change the file does not hold")
        // Only the exception CLASS reaches the screen — never its message (which holds a path here).
        assertEquals(StoreIssue.SaveFailed("IOException"), c.problem.value)

        assertTrue(c.delete(id))
        assertTrue(c.log.value.items.isEmpty())
        assertNull(c.problem.value)
    }

    @Test
    fun `a load problem is stated as its closed kind and stays stated after the next save`() {
        val c = MaintenanceController(MemoryStore(loadProblem = "1 unreadable maintenance entry was skipped", kind = com.aurocopilot.domain.analytics.StoreProblem.ENTRIES_SKIPPED))
        assertEquals(StoreIssue.Load(com.aurocopilot.domain.analytics.StoreProblem.ENTRIES_SKIPPED), c.problem.value)
        assertTrue(c.add(MaintenanceInput.Valid("Oil", 1_000.0, null, null)))
        assertEquals(StoreIssue.Load(com.aurocopilot.domain.analytics.StoreProblem.ENTRIES_SKIPPED), c.problem.value)
    }
}
