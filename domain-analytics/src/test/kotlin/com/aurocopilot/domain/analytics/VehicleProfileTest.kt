package com.aurocopilot.domain.analytics

import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

/** ACR-D4 (ADR-128): every figure is the driver's; a figure not entered stays null. */
class VehicleProfileTest {

    private val id: UUID = UUID.nameUUIDFromBytes("car".toByteArray())
    private val civic = VehicleCatalog.MODELS.first()

    private fun applied(draft: VehicleProfileDraft) = assertIs<VehicleProfileEdit.Applied>(draft.toProfile(id)).profile
    private fun refusal(draft: VehicleProfileDraft) = assertIs<VehicleProfileEdit.Refused>(draft.toProfile(id)).reason

    @Test
    fun `the owner's seven cars are listed, and the catalog type cannot hold a figure`() {
        assertEquals(
            listOf("Honda Civic", "Honda City", "Toyota Corolla", "Toyota Yaris", "Suzuki Alto", "Suzuki Cultus", "Suzuki Swift"),
            VehicleCatalog.MODELS.map { "${it.make} ${it.model}" },
        )
        // A figure added here must be a deliberate change that carries its source (ACR-D4).
        assertEquals(
            setOf("make", "model"),
            CatalogModel::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet(),
        )
    }

    @Test
    fun `a blank field stays null and is never defaulted`() {
        val profile = applied(VehicleProfileDraft(civic))
        assertEquals("Honda", profile.make)
        assertEquals("Civic", profile.model)
        assertNull(profile.modelYear)
        assertNull(profile.engineCc)
        assertNull(profile.fuelTankLitres)
        assertNull(profile.referenceConsumptionLPer100Km)
    }

    @Test
    fun `figures are read as typed, in either script`() {
        val profile = applied(VehicleProfileDraft(civic, year = "2019", engineCc = "1800", tankLitres = "47", consumption = "8.5"))
        assertEquals(2019, profile.modelYear)
        assertEquals(1800, profile.engineCc)
        assertEquals(47.0, profile.fuelTankLitres)
        assertEquals(8.5, profile.referenceConsumptionLPer100Km)
        assertEquals(47.0, applied(VehicleProfileDraft(civic, tankLitres = "۴۷")).fuelTankLitres)
        assertEquals(8.5, applied(VehicleProfileDraft(civic, consumption = "٨٫٥")).referenceConsumptionLPer100Km)
    }

    @Test
    fun `a car outside the list is typed in, and no car is refused`() {
        val other = applied(VehicleProfileDraft(otherMake = " Kia ", otherModel = " Sportage "))
        assertEquals("Kia", other.make)
        assertEquals("Sportage", other.model)
        assertEquals(VehicleProfileRefusal.NO_CAR_CHOSEN, refusal(VehicleProfileDraft()))
        assertEquals(VehicleProfileRefusal.NO_CAR_CHOSEN, refusal(VehicleProfileDraft(otherMake = "Kia")))
        assertEquals(VehicleProfileRefusal.NAME_TOO_LONG, refusal(VehicleProfileDraft(otherMake = "K".repeat(41), otherModel = "S")))
    }

    @Test
    fun `a slip is refused rather than clamped or dropped`() {
        assertEquals(VehicleProfileRefusal.YEAR_INVALID, refusal(VehicleProfileDraft(civic, year = "19")))
        assertEquals(VehicleProfileRefusal.YEAR_INVALID, refusal(VehicleProfileDraft(civic, year = "2019.5")))
        assertEquals(VehicleProfileRefusal.ENGINE_INVALID, refusal(VehicleProfileDraft(civic, engineCc = "1.8")))
        assertEquals(VehicleProfileRefusal.TANK_INVALID, refusal(VehicleProfileDraft(civic, tankLitres = "0")))
        assertEquals(VehicleProfileRefusal.TANK_INVALID, refusal(VehicleProfileDraft(civic, tankLitres = "47 L")))
        assertEquals(VehicleProfileRefusal.TANK_INVALID, refusal(VehicleProfileDraft(civic, tankLitres = "-47")))
        assertEquals(VehicleProfileRefusal.TANK_INVALID, refusal(VehicleProfileDraft(civic, tankLitres = "1.2.3")))
        assertEquals(VehicleProfileRefusal.CONSUMPTION_INVALID, refusal(VehicleProfileDraft(civic, consumption = "85")))
    }

    @Test
    fun `the constructor holds the same bounds, and the schema version is checked`() {
        assertFailsWith<IllegalArgumentException> { VehicleProfile(profileId = id, make = " ", model = "Civic") }
        assertFailsWith<IllegalArgumentException> { VehicleProfile(profileId = id, make = "Honda", model = "Civic", fuelTankLitres = 1.0) }
        assertFailsWith<IllegalArgumentException> { VehicleProfile(schemaVersion = 99, profileId = id, make = "Honda", model = "Civic") }
    }

    @Test
    fun `litres left need a tank size, and are whole litres`() {
        val car = VehicleProfile(profileId = id, make = "Honda", model = "Civic", fuelTankLitres = 47.0)
        assertEquals(24, car.fuelLitresLeft(50.0))
        assertEquals(0, car.fuelLitresLeft(0.0))
        assertEquals(47, car.fuelLitresLeft(100.0))
        assertNull(car.fuelLitresLeft(101.0), "not a percentage")
        assertNull(car.fuelLitresLeft(-1.0), "not a percentage")
        assertNull(car.copy(fuelTankLitres = null).fuelLitresLeft(50.0), "never an estimate")
        assertNull((null as VehicleProfile?).fuelLitresLeft(50.0))
    }

    @Test
    fun `the comparison uses the newest completed trip that measured its fuel use`() {
        val t = Instant.parse("2026-11-02T08:00:00Z")
        fun trip(n: Int, end: Instant?, litres: Double?) = TripSummary(
            tripId = UUID.nameUUIDFromBytes("$n".toByteArray()), vehicleScope = "v", startTime = t, endTime = end, fuelConsumptionLPer100Km = litres,
        )
        val measured = trip(3, t, 7.2)
        assertEquals(measured, lastTripWithMeasuredConsumption(listOf(trip(1, null, 9.0), trip(2, t, null), measured, trip(4, t, 6.0))))
        assertNull(lastTripWithMeasuredConsumption(listOf(trip(1, null, 9.0), trip(2, t, null))))
    }

    private class FakeStore(var saved: VehicleProfile? = null, val problem: StoreProblem? = null) : VehicleProfileStore {
        var failing = false
        var deletes = 0
        override fun load() = VehicleProfileLoadResult(saved, problem?.name, problem)
        override fun save(profile: VehicleProfile) {
            if (failing) throw IOException("/private/path/vehicle_profile.json")
            saved = profile
        }
        override fun delete() {
            if (failing) throw IOException("/private/path/vehicle_profile.json")
            deletes++
            saved = null
        }
    }

    @Test
    fun `a save that fails leaves the shown car unchanged and states only the exception class`() {
        val store = FakeStore()
        val book = VehicleProfileBook(store) { id }
        assertNull(book.save(VehicleProfileDraft(civic)))
        assertEquals("Civic", book.profile.value?.model)
        store.failing = true
        assertNull(book.save(VehicleProfileDraft(VehicleCatalog.MODELS[1])))
        assertEquals("Civic", book.profile.value?.model)
        assertEquals(BookIssue.SaveFailed("IOException"), book.issue.value)
    }

    @Test
    fun `a refused edit saves nothing, and an edit keeps the profile id`() {
        val store = FakeStore()
        var next = 0
        val book = VehicleProfileBook(store) { UUID.nameUUIDFromBytes("${next++}".toByteArray()) }
        assertEquals(VehicleProfileRefusal.NO_CAR_CHOSEN, book.save(VehicleProfileDraft()))
        assertNull(store.saved)
        assertNull(book.save(VehicleProfileDraft(civic)))
        val first = book.profile.value?.profileId
        assertNull(book.save(VehicleProfileDraft(civic, tankLitres = "47")))
        assertEquals(first, book.profile.value?.profileId)
    }

    @Test
    fun `a load problem stays stated after a save, and deleting clears the car and the problem`() {
        val store = FakeStore(problem = StoreProblem.UNREADABLE)
        val book = VehicleProfileBook(store) { id }
        assertEquals(BookIssue.Load(StoreProblem.UNREADABLE), book.issue.value)
        assertNull(book.save(VehicleProfileDraft(civic)))
        assertEquals(BookIssue.Load(StoreProblem.UNREADABLE), book.issue.value)
        book.delete()
        assertEquals(1, store.deletes)
        assertNull(book.profile.value)
        assertNull(book.issue.value)
    }

    @Test
    fun `a delete that fails keeps showing the car, because the file still holds it`() {
        val store = FakeStore()
        val book = VehicleProfileBook(store) { id }
        book.save(VehicleProfileDraft(civic))
        store.failing = true
        book.delete()
        assertEquals("Civic", book.profile.value?.model)
        assertEquals(BookIssue.DeleteFailed("IOException"), book.issue.value, "not reported as a failed save")
    }
}
