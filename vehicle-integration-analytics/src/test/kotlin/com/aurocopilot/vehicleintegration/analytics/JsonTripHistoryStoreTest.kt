package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.analytics.DrivingScore
import com.aurocopilot.domain.analytics.DrivingScoreComponent
import com.aurocopilot.domain.analytics.TripSummary
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Persistence-rung tests (post-Sprint-27 extension): [JsonTripHistoryStore] — the versioned,
 * single-file trip store. Fail-closed reads are the point of this file: a missing file is a
 * clean first run, an unknown format version and unreadable content are REPORTED (with the
 * file left untouched), and a malformed entry is skipped with the skip disclosed while the
 * readable entries still load. Nothing is silently invented, and nothing silently vanishes.
 */
class JsonTripHistoryStoreTest {

    private fun tempFile(): Path =
        Files.createTempDirectory("aaos-trip-store-test").resolve("trips.json")

    private fun trip(
        seed: String,
        startEpochSeconds: Long,
        withScore: Boolean = false,
    ): TripSummary = TripSummary(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        tripId = UUID.nameUUIDFromBytes(seed.toByteArray()),
        vehicleScope = "test_vehicle",
        startTime = Instant.ofEpochSecond(startEpochSeconds),
        endTime = Instant.ofEpochSecond(startEpochSeconds + 600),
        distanceKm = 1.25,
        durationSeconds = 600L,
        avgSpeedKph = 30.0,
        maxSpeedKph = 45.5,
        idleSeconds = 12L,
        hardAccelerationEvents = 1,
        hardBrakingEvents = 2,
        speedConsistency = 88.0,
        fuelConsumptionLPer100Km = 7.5,
        energyConsumptionWhPerKm = null,
        drivingScore = if (withScore) {
            DrivingScore(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                overall = 84.5,
                components = listOf(
                    DrivingScoreComponent(
                        id = "smooth_acceleration",
                        label = "Smooth acceleration",
                        weight = 0.25,
                        score = 90.0,
                        available = true,
                        unavailableReason = null,
                        formula = "100 - 25 x hard acceleration events/hour, clamped to [0, 100]",
                        detail = "1 hard acceleration event (6.0/h)",
                    ),
                ),
                coverage = 0.25,
                unavailableReason = null,
            )
        } else {
            null
        },
    )

    @Test
    fun `save then load round-trips every field including the score breakdown`() {
        val file = tempFile()
        val store = JsonTripHistoryStore(file)
        val expected = trip("trip-1", startEpochSeconds = 1_700_000_000, withScore = true)

        store.save(listOf(expected))
        val result = store.load()

        assertNull(result.problem)
        assertEquals(listOf(expected), result.trips)
    }

    @Test
    fun `a missing file is a clean first run, not a problem`() {
        val result = JsonTripHistoryStore(tempFile()).load()
        assertTrue(result.trips.isEmpty())
        assertNull(result.problem)
    }

    @Test
    fun `an unknown format version is reported and the file is left untouched`() {
        val file = tempFile()
        val content = """{"formatVersion":99,"trips":[]}"""
        Files.writeString(file, content)

        val result = JsonTripHistoryStore(file).load()

        assertTrue(result.trips.isEmpty())
        assertNotNull(result.problem)
        assertTrue(result.problem!!.contains("99"))
        assertEquals(content, Files.readString(file))
    }

    /**
     * ADR-101 D2: the read is strict UTF-8, as `Files.readString` was. A lenient decoder would turn
     * the invalid byte into U+FFFD, ignore the unknown key and load the trip with no problem — a
     * corrupt file presenting as a healthy one. The byte sits where nothing else would fail, so this
     * fails only if the read itself stops refusing malformed input.
     */
    @Test
    fun `invalid UTF-8 is reported as a problem rather than loaded with replacement characters`() {
        val file = tempFile()
        JsonTripHistoryStore(file).save(listOf(trip("trip-1", startEpochSeconds = 1_700_000_000, withScore = false)))
        val saved = Files.readAllBytes(file)
        val close = saved.lastIndexOf('}'.code.toByte())
        val corrupted = saved.copyOfRange(0, close) +
            ",\"note\":\"".toByteArray() + byteArrayOf(0xFF.toByte()) + "\"}".toByteArray() +
            saved.copyOfRange(close + 1, saved.size)
        Files.write(file, corrupted)

        val result = JsonTripHistoryStore(file).load()

        assertTrue(result.trips.isEmpty(), "a file that is not valid UTF-8 must not load trips")
        assertNotNull(result.problem)
    }

    @Test
    fun `unreadable content is reported as a problem with no invented trips`() {
        val file = tempFile()
        Files.writeString(file, "this is not json")

        val result = JsonTripHistoryStore(file).load()

        assertTrue(result.trips.isEmpty())
        assertNotNull(result.problem)
        assertTrue(result.problem!!.contains("could not be read"))
    }

    @Test
    fun `a malformed entry is skipped and disclosed while the good entries load`() {
        val file = tempFile()
        val store = JsonTripHistoryStore(file)
        val good = trip("trip-good", startEpochSeconds = 1_700_000_100)
        store.save(listOf(trip("trip-other", startEpochSeconds = 1_700_000_000), good))

        // Corrupt exactly one entry by removing its required tripId key, keeping the rest.
        val text = Files.readString(file)
        val corrupted = text.replaceFirst("\"tripId\":\"${good.tripId}\",", "")
        Files.writeString(file, corrupted)

        val result = JsonTripHistoryStore(file).load()

        assertEquals(1, result.trips.size)
        assertEquals(trip("trip-other", 1_700_000_000).tripId, result.trips.single().tripId)
        assertNotNull(result.problem)
        assertTrue(result.problem!!.contains("skipped"))
    }

    @Test
    fun `save is atomic via a temp sibling and leaves no temp file behind`() {
        val file = tempFile()
        JsonTripHistoryStore(file).save(listOf(trip("trip-1", startEpochSeconds = 1_700_000_000)))

        val parent = file.toAbsolutePath().parent
        val leftovers = Files.list(parent).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".tmp") }.toList()
        }
        assertTrue(leftovers.isEmpty(), "temp files left behind: $leftovers")
        assertTrue(Files.readString(file).contains("\"formatVersion\":1"))
    }

    @Test
    fun `maxTrips caps the persisted list to the newest entries`() {
        val file = tempFile()
        val store = JsonTripHistoryStore(file, maxTrips = 2)
        store.save(
            listOf(
                trip("trip-old", startEpochSeconds = 1_700_000_000),
                trip("trip-mid", startEpochSeconds = 1_700_000_100),
                trip("trip-new", startEpochSeconds = 1_700_000_200),
            ),
        )

        val loaded = store.load()
        assertNull(loaded.problem)
        assertEquals(
            listOf(trip("trip-mid", 1_700_000_100).tripId, trip("trip-new", 1_700_000_200).tripId),
            loaded.trips.map { it.tripId },
        )
    }

    @Test
    fun `load sorts trips ascending by start time`() {
        val file = tempFile()
        val store = JsonTripHistoryStore(file)
        store.save(
            listOf(
                trip("trip-new", startEpochSeconds = 1_700_000_200),
                trip("trip-old", startEpochSeconds = 1_700_000_000),
            ),
        )

        val loaded = store.load()
        assertEquals(
            listOf(
                trip("trip-old", 1_700_000_000).tripId,
                trip("trip-new", 1_700_000_200).tripId,
            ),
            loaded.trips.map { it.tripId },
        )
    }

    @Test
    fun `a second save replaces the previous file`() {
        val file = tempFile()
        val store = JsonTripHistoryStore(file)
        store.save(listOf(trip("trip-1", startEpochSeconds = 1_700_000_000)))
        val replacement = trip("trip-2", startEpochSeconds = 1_700_000_500)
        store.save(listOf(replacement))

        assertEquals(listOf(replacement), store.load().trips)
    }

    @Test
    fun `problems carry a closed kind, and a read failure names no message`() {
        val file = tempFile()
        Files.writeString(file, """{"formatVersion": 7, "trips": []}""")
        assertEquals(com.aurocopilot.domain.analytics.TripHistoryProblem.UNSUPPORTED_VERSION, JsonTripHistoryStore(file).load().kind)
        Files.writeString(file, "not json at all")
        val broken = JsonTripHistoryStore(file).load()
        assertEquals(com.aurocopilot.domain.analytics.TripHistoryProblem.UNREADABLE, broken.kind)
        assertTrue(broken.problem!!.endsWith(")"), "class name only: ${broken.problem}")
    }

    @Test
    fun `the first save after a lossy load keeps the original trips as a backup`() {
        val file = tempFile()
        Files.writeString(file, """{"formatVersion": 7, "trips": [{"tripId":"kept"}]}""")
        val store = JsonTripHistoryStore(file)
        assertNotNull(store.load().problem)
        store.save(listOf(trip("new", 1_000)))
        assertEquals("""{"formatVersion": 7, "trips": [{"tripId":"kept"}]}""", Files.readString(store.backupFile))
        store.save(listOf(trip("new", 1_000), trip("newer", 2_000)))
        assertEquals("""{"formatVersion": 7, "trips": [{"tripId":"kept"}]}""", Files.readString(store.backupFile), "the backup is never overwritten")
    }
}
