package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.StoreProblem
import com.aurocopilot.domain.analytics.VehicleProfile
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ACR-D4 (ADR-128): the car on disk, under the store convention. */
class JsonVehicleProfileStoreTest {

    private val dir: Path = Files.createTempDirectory("vehicle-profile")
    private val file: Path = dir.resolve("vehicle_profile.json")
    private val car = VehicleProfile(
        profileId = UUID.nameUUIDFromBytes("car".toByteArray()),
        make = "Suzuki",
        model = "Cultus",
        modelYear = 2019,
        fuelTankLitres = 35.0,
    )

    private fun plain(text: String) = Files.write(file, text.toByteArray())

    @Test
    fun `a missing file is no car and no problem`() {
        val loaded = JsonVehicleProfileStore(file).load()
        assertNull(loaded.profile)
        assertNull(loaded.kind)
    }

    @Test
    fun `it reads back exactly, and a figure not entered stays null`() {
        JsonVehicleProfileStore(file).save(car)
        val loaded = JsonVehicleProfileStore(file).load()
        assertEquals(car, loaded.profile)
        assertNull(loaded.profile?.engineCc)
        assertNull(loaded.profile?.referenceConsumptionLPer100Km)
    }

    @Test
    fun `sealed, nothing about the car is on disk in the clear, and another key cannot read or overwrite it`() {
        JsonVehicleProfileStore(file, ToyCipher(7)).save(car)
        val onDisk = String(Files.readAllBytes(file), Charsets.ISO_8859_1)
        listOf("formatVersion", "Suzuki", "Cultus", "fuelTankLitres").forEach { assertFalse(onDisk.contains(it), it) }
        assertEquals(car, JsonVehicleProfileStore(file, ToyCipher(7)).load().profile)

        val wrong = JsonVehicleProfileStore(file, ToyCipher(9))
        val loaded = wrong.load()
        assertNull(loaded.profile)
        assertEquals(StoreProblem.UNREADABLE, loaded.kind)
        wrong.save(car.copy(model = "Alto"))
        assertTrue(Files.exists(wrong.backupFile), "the unreadable original is kept aside before the first overwrite")
    }

    @Test
    fun `a figure of the wrong type fails the profile rather than becoming not set`() {
        plain("""{"formatVersion":1,"profile":{"schemaVersion":1,"profileId":"${car.profileId}","make":"Suzuki","model":"Cultus","fuelTankLitres":"thirty"}}""")
        val store = JsonVehicleProfileStore(file)
        val loaded = store.load()
        assertNull(loaded.profile)
        assertEquals(StoreProblem.ENTRIES_SKIPPED, loaded.kind)
        store.save(car)
        assertTrue(Files.exists(store.backupFile), "kept aside before the first overwrite")
    }

    @Test
    fun `a value outside the bounds, a missing schema version and an unknown format are stated`() {
        plain("""{"formatVersion":1,"profile":{"schemaVersion":1,"profileId":"${car.profileId}","make":"Suzuki","model":"Cultus","fuelTankLitres":9999}}""")
        assertEquals(StoreProblem.ENTRIES_SKIPPED, JsonVehicleProfileStore(file).load().kind)
        plain("""{"formatVersion":1,"profile":{"profileId":"${car.profileId}","make":"Suzuki","model":"Cultus"}}""")
        assertEquals(StoreProblem.ENTRIES_SKIPPED, JsonVehicleProfileStore(file).load().kind)
        plain("""{"formatVersion":99,"profile":null}""")
        assertEquals(StoreProblem.UNSUPPORTED_VERSION, JsonVehicleProfileStore(file).load().kind)
        plain("not json")
        assertEquals(StoreProblem.UNREADABLE, JsonVehicleProfileStore(file).load().kind)
    }

    @Test
    fun `deleting removes the file, the copy kept aside and a temp file a crash left behind`() {
        plain("not json")
        val store = JsonVehicleProfileStore(file)
        store.load()
        store.save(car)
        assertTrue(Files.exists(store.backupFile))
        val temp = dir.resolve("vehicle_profile.json.tmp")
        Files.write(temp, byteArrayOf(1))
        store.delete()
        assertFalse(Files.exists(file))
        assertFalse(Files.exists(store.backupFile))
        assertFalse(Files.exists(temp))
        store.delete()
    }

    @Test
    fun `a number written as a string fails the profile`() {
        plain("""{"formatVersion":1,"profile":{"schemaVersion":1,"profileId":"${car.profileId}","make":"Suzuki","model":"Cultus","fuelTankLitres":"45"}}""")
        assertEquals(StoreProblem.ENTRIES_SKIPPED, JsonVehicleProfileStore(file).load().kind)
        plain("""{"formatVersion":1,"profile":{"schemaVersion":"1","profileId":"${car.profileId}","make":"Suzuki","model":"Cultus"}}""")
        assertEquals(StoreProblem.ENTRIES_SKIPPED, JsonVehicleProfileStore(file).load().kind)
    }

    /** Stand-in for the real AES-GCM provider: framed, keyed, and refuses anything it did not seal. */
    private class ToyCipher(private val key: Byte) : StoreCipher {
        override fun seal(plaintext: ByteArray): ByteArray = MAGIC + plaintext.map { (it.toInt() xor key.toInt()).toByte() }
        override fun open(sealed: ByteArray): ByteArray {
            check(sealed.size >= MAGIC.size && sealed.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "not sealed" }
            val body = sealed.copyOfRange(MAGIC.size, sealed.size).map { (it.toInt() xor key.toInt()).toByte() }.toByteArray()
            check(body.firstOrNull() == '{'.code.toByte()) { "wrong key" }
            return body
        }
        companion object { val MAGIC = byteArrayOf(0x53, 0x45) }
    }
}
