package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.ActivityBook
import com.aurocopilot.domain.analytics.RetentionBook
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.RetentionSweeper
import com.aurocopilot.domain.analytics.RetentionTarget
import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.TripHistoryProblem
import com.aurocopilot.domain.analytics.TripSummary
import java.nio.file.Files
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-D1 (ADR-118): the trip history sealed at rest, the one-time verified migration from a plaintext
 * file, and the driving-data retention choice (opt-in: absent = off) through store and sweep.
 */
class TripFileSealingTest {

    private class GcmCipher(private val key: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) : StoreCipher {
        override fun seal(plaintext: ByteArray): ByteArray {
            val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)) }
            return nonce + c.doFinal(plaintext)
        }
        override fun open(sealed: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
            }
            return c.doFinal(sealed.copyOfRange(12, sealed.size))
        }
    }

    private fun trip(i: Int) = TripSummary(
        tripId = UUID.nameUUIDFromBytes(byteArrayOf(i.toByte())),
        vehicleScope = "default_vehicle",
        startTime = Instant.parse("2026-10-30T08:00:00Z").plusSeconds(i * 3_600L),
        endTime = Instant.parse("2026-10-30T08:30:00Z").plusSeconds(i * 3_600L),
        distanceKm = 12.5 + i,
    )

    @Test
    fun `a plaintext trip file is migrated once, verified, then deleted`() {
        val dir = Files.createTempDirectory("trips")
        val file = dir.resolve("analytics_trips.json")
        JsonTripHistoryStore(file).save(listOf(trip(1), trip(2)))
        assertTrue(Files.exists(file))

        val cipher = GcmCipher()
        val sealed = JsonTripHistoryStore(file, cipher = cipher)
        val loaded = sealed.load()
        assertNull(loaded.problem)
        assertEquals(listOf(trip(1), trip(2)), loaded.trips)
        assertFalse(Files.exists(file), "the plaintext is deleted only after the sealed copy read back equal")
        assertTrue(Files.exists(sealed.activeFile))
        assertFalse("default_vehicle" in String(Files.readAllBytes(sealed.activeFile), Charsets.ISO_8859_1), "sealed, not plaintext")
        assertEquals(listOf(trip(1), trip(2)), JsonTripHistoryStore(file, cipher = cipher).load().trips, "reads back after restart")
    }

    @Test
    fun `a plaintext file that cannot be read whole is never migrated or deleted`() {
        val dir = Files.createTempDirectory("trips")
        val file = dir.resolve("analytics_trips.json")
        Files.writeString(file, """{"formatVersion": 1, "trips": [ {"tripId": "not-a-uuid"} ]}""")
        val result = JsonTripHistoryStore(file, cipher = GcmCipher()).load()
        assertNotNull(result.problem)
        assertTrue(Files.exists(file), "left where it is")
        assertFalse(Files.exists(dir.resolve("analytics_trips.json.sealed")))
    }

    @Test
    fun `a tampered sealed file is disclosed as unreadable and the store keeps the original aside`() {
        val dir = Files.createTempDirectory("trips")
        val file = dir.resolve("analytics_trips.json")
        val cipher = GcmCipher()
        val store = JsonTripHistoryStore(file, cipher = cipher)
        store.save(listOf(trip(1)))
        val bytes = Files.readAllBytes(store.activeFile).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        Files.write(store.activeFile, bytes)

        val again = JsonTripHistoryStore(file, cipher = cipher)
        val result = again.load()
        assertEquals(TripHistoryProblem.UNREADABLE, result.kind)
        assertTrue(result.trips.isEmpty(), "nothing is invented")
        again.save(listOf(trip(2)))
        assertTrue(Files.readAllBytes(again.backupFile).contentEquals(bytes), "the unreadable original is kept aside")
    }

    @Test
    fun `maxTrips still bounds a sealed file`() {
        val dir = Files.createTempDirectory("trips")
        val cipher = GcmCipher()
        JsonTripHistoryStore(dir.resolve("t.json"), maxTrips = 2, cipher = cipher).save((1..5).map(::trip))
        assertEquals(listOf(trip(4), trip(5)), JsonTripHistoryStore(dir.resolve("t.json"), cipher = cipher).load().trips)
    }

    @Test
    fun `driving data is off unless chosen, survives the store, and still ages out after off`() {
        val dir = Files.createTempDirectory("retention")
        val file = dir.resolve("retention.json")
        // A file written before ADR-118 has no drivingData field: off.
        Files.writeString(file, """{"formatVersion": 1, "trips": "DAYS_90", "activity": "DAYS_30", "conversation": "DAYS_30"}""")
        assertNull(JsonRetentionPolicyStore(file).load().policy.drivingData)

        JsonRetentionPolicyStore(file).save(RetentionPolicy(drivingData = RetentionPeriod.DAYS_7))
        assertEquals(RetentionPeriod.DAYS_7, JsonRetentionPolicyStore(file).load().policy.drivingData)

        var cutoffs = mutableListOf<Instant>()
        val target = RetentionTarget { cutoffs += it; 3 }
        val now = Instant.parse("2026-10-30T12:00:00Z")
        val book = RetentionBook(JsonRetentionPolicyStore(file))
        val report = RetentionSweeper(book, trips = null, activity = null as ActivityBook?, conversation = null, clock = { now }, drivingData = target).sweep()
        assertEquals(3, assertNotNull(report).drivingDataChunksRemoved)
        assertEquals(listOf(now.minusSeconds(7 * 86_400)), cutoffs)

        book.set(RetentionPolicy(drivingData = null))
        cutoffs = mutableListOf()
        RetentionSweeper(book, trips = null, activity = null, conversation = null, clock = { now }, drivingData = target).sweep()
        // ACR-D5 (ADR-141) reversed ADR-118 D3: what was kept ages out at the period last chosen.
        assertEquals(listOf(now.minusSeconds(7 * 86_400)), cutoffs, "off is not forever")
    }

    // ---- guardian follow-ups (ADR-118) ----

    @Test
    fun `G2 - a seal failure during migration never escapes load and the plaintext is kept and disclosed`() {
        val dir = Files.createTempDirectory("trips")
        val file = dir.resolve("analytics_trips.json")
        JsonTripHistoryStore(file).save(listOf(trip(1)))
        val broken = object : StoreCipher {
            override fun seal(plaintext: ByteArray): ByteArray = throw IllegalStateException("disk full")
            override fun open(sealed: ByteArray): ByteArray = throw IllegalStateException("never sealed")
        }
        val result = JsonTripHistoryStore(file, cipher = broken).load() // must not throw
        assertNotNull(result.problem)
        assertEquals(listOf(trip(1)), result.trips, "the trips are still shown")
        assertTrue(Files.exists(file), "the plaintext is kept")
        assertFalse(Files.exists(dir.resolve("analytics_trips.json.sealed")))
    }

    @Test
    fun `G2 - an un-migrated plaintext beside a sealed file stays disclosed`() {
        val dir = Files.createTempDirectory("trips")
        val file = dir.resolve("analytics_trips.json")
        Files.writeString(file, """{"formatVersion": 1, "trips": [ {"tripId": "not-a-uuid"} ]}""")
        val cipher = GcmCipher()
        val store = JsonTripHistoryStore(file, cipher = cipher)
        assertNotNull(store.load().problem) // partly unreadable: not migrated
        store.save(listOf(trip(2))) // a new trip is sealed
        val later = JsonTripHistoryStore(file, cipher = cipher).load()
        assertEquals(listOf(trip(2)), later.trips)
        assertNotNull(later.problem, "the older plaintext file is still disclosed")
        assertTrue(Files.exists(file))
    }
}
