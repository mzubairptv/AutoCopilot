package com.aurocopilot.domain.analytics

import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * Dashboard-features rung: the due rules of the driver's OWN schedule. Distance needs a current
 * odometer and a recorded last-service reading — otherwise it is unknown, never guessed; time uses
 * calendar months; the most urgent known half decides.
 */
class MaintenanceTest {

    private val start = LocalDate.of(2026, 1, 31)
    private fun item(km: Double? = 10_000.0, months: Int? = null, lastKm: Double? = 50_000.0) =
        MaintenanceItem(UUID.nameUUIDFromBytes("i".toByteArray()), "Oil change", km, months, lastKm, start)

    @Test
    fun `distance halves - ok, due soon in the last tenth, overdue past the interval`() {
        assertEquals(MaintenanceDue.OK, maintenanceStatus(item(), 55_000.0, start).due)
        assertEquals(MaintenanceDue.DUE_SOON, maintenanceStatus(item(), 59_000.0, start).due)
        assertEquals(MaintenanceDue.OVERDUE, maintenanceStatus(item(), 60_500.0, start).due)
        assertEquals(-500.0, maintenanceStatus(item(), 60_500.0, start).kmRemaining)
    }

    @Test
    fun `distance is unknown without a current odometer, without a last reading, or when the odometer went backwards`() {
        listOf(
            maintenanceStatus(item(), null, start),
            maintenanceStatus(item(lastKm = null), 55_000.0, start),
            maintenanceStatus(item(), 49_000.0, start),
        ).forEach {
            assertEquals(MaintenanceDistance.UNKNOWN, it.distance)
            assertNull(it.kmRemaining)
            assertNull(it.due, "a distance-only item that cannot be judged has no due state")
        }
    }

    @Test
    fun `time uses calendar months`() {
        val sixMonths = item(km = null, months = 6)
        // 31 Jan + 6 months = 31 Jul.
        assertEquals(0L, maintenanceStatus(sixMonths, null, LocalDate.of(2026, 7, 31)).daysRemaining)
        assertEquals(MaintenanceDue.OVERDUE, maintenanceStatus(sixMonths, null, LocalDate.of(2026, 8, 1)).due)
        assertEquals(MaintenanceDue.OK, maintenanceStatus(sixMonths, null, LocalDate.of(2026, 3, 1)).due)
        assertEquals(MaintenanceDistance.NOT_TRACKED, maintenanceStatus(sixMonths, null, start).distance)
    }

    @Test
    fun `the most urgent known half decides, and time still judges when distance cannot`() {
        val both = item(km = 10_000.0, months = 6)
        assertEquals(MaintenanceDue.OVERDUE, maintenanceStatus(both, 51_000.0, LocalDate.of(2026, 9, 1)).due)
        assertEquals(MaintenanceDue.OVERDUE, maintenanceStatus(both, 61_000.0, LocalDate.of(2026, 2, 1)).due)
        val unknownKm = maintenanceStatus(both, null, LocalDate.of(2026, 2, 1))
        assertEquals(MaintenanceDistance.UNKNOWN, unknownKm.distance)
        assertEquals(MaintenanceDue.OK, unknownKm.due)
    }

    @Test
    fun `logging a service resets the item and records history, keeping the last km when the car gives none`() {
        val log = MaintenanceLog(items = listOf(item()))
        val today = LocalDate.of(2026, 10, 11)
        val withKm = log.markServiced(item().id, today, 61_000.0)
        assertEquals(today, withKm.items.single().lastServiceDate)
        assertEquals(61_000.0, withKm.items.single().lastServiceKm)
        assertEquals(ServiceRecord(item().id, "Oil change", today, 61_000.0), withKm.history.single())

        val noKm = log.markServiced(item().id, today, null)
        assertEquals(50_000.0, noKm.items.single().lastServiceKm, "no reading must not erase the recorded one")
        assertNull(noKm.history.single().odometerKm)
        assertEquals(log, log.markServiced(UUID.randomUUID(), today, 1.0), "an unknown id changes nothing")
    }

    @Test
    fun `an item without a name or an interval is refused, never defaulted`() {
        assertFailsWith<IllegalArgumentException> { item().copy(name = " ") }
        assertFailsWith<IllegalArgumentException> { item(km = null, months = null) }
        assertFailsWith<IllegalArgumentException> { item(km = -1.0) }
        assertFailsWith<IllegalArgumentException> { item(km = null, months = 0) }
    }
}
