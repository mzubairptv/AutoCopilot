package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.ActivityEntry
import com.aurocopilot.domain.analytics.ActivityKind
import com.aurocopilot.domain.analytics.ActivityOutcome
import com.aurocopilot.domain.analytics.DriverProfile
import com.aurocopilot.domain.analytics.DriverRoster
import com.aurocopilot.domain.analytics.ProfileLanguage
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.StoreCipher
import com.aurocopilot.domain.analytics.StoreProblem
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ADR-089: the roster, activity and retention stores — the store convention (versioned JSON,
 * temp-then-rename, strict decode, backup before the first overwrite after a lossy load, closed
 * problem kinds, class names only), pinned per store.
 */
class JsonProfileStoresTest {

    private val dir: Path = Files.createTempDirectory("profile-stores")
    private val t0 = Instant.parse("2026-10-17T08:00:00Z")
    private fun uuid(n: Int) = UUID.nameUUIDFromBytes("u$n".toByteArray())

    private val sam = DriverProfile(uuid(1), "Sam", ProfileLanguage.EN, t0)
    private val ayesha = DriverProfile(uuid(2), "Ayesha", ProfileLanguage.UR, t0)

    @Test
    fun `a roster round-trips, including the active driver`() {
        val store = JsonDriverRosterStore(dir.resolve("drivers.json"))
        store.save(DriverRoster(listOf(sam, ayesha), activeId = ayesha.id))
        val loaded = store.load()
        assertNull(loaded.problem)
        assertEquals(DriverRoster(listOf(sam, ayesha), ayesha.id), loaded.roster)
    }

    @Test
    fun `a missing file is an empty roster, not a problem`() {
        val loaded = JsonDriverRosterStore(dir.resolve("none.json")).load()
        assertTrue(loaded.roster.profiles.isEmpty())
        assertNull(loaded.kind)
    }

    @Test
    fun `an unknown language fails that entry only, is disclosed, and the original is backed up before the next save`() {
        val file = dir.resolve("drivers.json")
        Files.writeString(
            file,
            """{"formatVersion":1,"activeId":"${sam.id}","profiles":[""" +
                """{"id":"${sam.id}","name":"Sam","language":"EN","createdAt":"$t0"},""" +
                """{"id":"${ayesha.id}","name":"Ayesha","language":"FR","createdAt":"$t0"}]}""",
        )
        val store = JsonDriverRosterStore(file)
        val loaded = store.load()
        assertEquals(listOf("Sam"), loaded.roster.profiles.map { it.name }, "FR is not coerced to a known language")
        assertEquals(StoreProblem.ENTRIES_SKIPPED, loaded.kind)

        val original = Files.readString(file)
        store.save(loaded.roster)
        assertEquals(original, Files.readString(store.backupFile), "the unreadable entry survives in the backup")
    }

    @Test
    fun `a malformed active id is disclosed and repaired to the first profile`() {
        val file = dir.resolve("drivers.json")
        Files.writeString(
            file,
            """{"formatVersion":1,"activeId":"not-a-uuid","profiles":[""" +
                """{"id":"${sam.id}","name":"Sam","language":"EN","createdAt":"$t0"}]}""",
        )
        val loaded = JsonDriverRosterStore(file).load()
        assertEquals(sam.id, loaded.roster.activeId)
        assertEquals(StoreProblem.ENTRIES_SKIPPED, loaded.kind)
    }

    @Test
    fun `an unsupported version is refused and the file left untouched`() {
        val file = dir.resolve("drivers.json")
        Files.writeString(file, """{"formatVersion":9,"profiles":[]}""")
        val loaded = JsonDriverRosterStore(file).load()
        assertEquals(StoreProblem.UNSUPPORTED_VERSION, loaded.kind)
        assertEquals("""{"formatVersion":9,"profiles":[]}""", Files.readString(file))
    }

    @Test
    fun `a wrong-typed name fails the entry rather than becoming text`() {
        val file = dir.resolve("drivers.json")
        Files.writeString(
            file,
            """{"formatVersion":1,"profiles":[{"id":"${sam.id}","name":42,"language":"EN","createdAt":"$t0"}]}""",
        )
        val loaded = JsonDriverRosterStore(file).load()
        assertTrue(loaded.roster.profiles.isEmpty())
        assertEquals(StoreProblem.ENTRIES_SKIPPED, loaded.kind)
    }

    @Test
    fun `activity round-trips newest first, and an entry with free text as its subject is skipped`() {
        val file = dir.resolve("activity.json")
        val store = JsonActivityLogStore(file)
        val older = ActivityEntry(uuid(10), t0, sam.id, ActivityKind.VOICE_REQUEST, ActivityOutcome.VERIFIED, "set_fan_speed")
        val newer = ActivityEntry(uuid(11), t0.plusSeconds(5), null, ActivityKind.DATA_PRUNED, null, null)
        store.save(listOf(older, newer))
        assertEquals(listOf(newer, older), store.load().entries)

        val text = Files.readString(file).replace("\"set_fan_speed\"", "\"turn the fan up please\"")
        Files.writeString(file, text)
        val loaded = JsonActivityLogStore(file).load()
        assertEquals(listOf(newer), loaded.entries)
        assertEquals(StoreProblem.ENTRIES_SKIPPED, loaded.kind)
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

    private val entry = ActivityEntry(uuid(20), t0, sam.id, ActivityKind.VOICE_REQUEST, ActivityOutcome.VERIFIED, "set_fan_speed")

    @Test
    fun `ADR-092 - a sealed activity log round-trips and nothing on disk is readable as JSON`() {
        val file = dir.resolve("activity.json")
        val store = JsonActivityLogStore(file, ToyCipher(0x5A))
        store.save(listOf(entry))
        assertEquals(listOf(entry), store.load().entries)

        val onDisk = String(Files.readAllBytes(file), Charsets.ISO_8859_1)
        listOf("formatVersion", "VOICE_REQUEST", "set_fan_speed", sam.id.toString()).forEach {
            assertFalse(onDisk.contains(it), "'$it' is sealed, never on disk in the clear")
        }
        assertFalse(Files.exists(dir.resolve("activity.json.tmp")), "no plaintext temp file is left behind")
    }

    @Test
    fun `ADR-092 - a plaintext or foreign-key file is unreadable, untouched, and kept aside before the next save`() {
        val file = dir.resolve("activity.json")
        JsonActivityLogStore(file).save(listOf(entry)) // a plaintext file the sealed store did not write
        val plaintext = Files.readAllBytes(file)

        val sealed = JsonActivityLogStore(file, ToyCipher(0x5A))
        val loaded = sealed.load()
        assertTrue(loaded.entries.isEmpty(), "plaintext is never read as if it were sealed")
        assertEquals(StoreProblem.UNREADABLE, loaded.kind)
        assertTrue(plaintext.contentEquals(Files.readAllBytes(file)), "a failed open writes nothing")

        sealed.save(emptyList())
        assertTrue(plaintext.contentEquals(Files.readAllBytes(sealed.backupFile)), "the unreadable original survives")

        val otherKey = JsonActivityLogStore(file, ToyCipher(0x11)).load()
        assertEquals(StoreProblem.UNREADABLE, otherKey.kind, "another key's file is unreadable, not empty")
    }

    @Test
    fun `a retention policy round-trips, and an unknown period is a stated problem, never a guess`() {
        val file = dir.resolve("retention.json")
        val store = JsonRetentionPolicyStore(file)
        val chosen = RetentionPolicy(RetentionPeriod.DAYS_365, RetentionPeriod.DAYS_7, RetentionPeriod.DAYS_30)
        store.save(chosen)
        assertEquals(chosen, store.load().policy)

        Files.writeString(file, """{"formatVersion":1,"trips":"DAYS_9999","activity":"DAYS_7","conversation":"DAYS_30"}""")
        assertEquals(StoreProblem.UNREADABLE, JsonRetentionPolicyStore(file).load().kind)
    }

    /** ACR-D5 (ADR-141 D3): no file is "no record"; a bad file must never be. */
    @Test
    fun `the last cleanup time round-trips, and a bad file is a stated problem, never no record`() {
        val file = dir.resolve("retention-clock.json")
        val store = JsonSweepClockStore(file)
        assertEquals(com.aurocopilot.domain.analytics.SweepClockLoadResult(null, null), store.load())
        val at = java.time.Instant.parse("2026-11-09T09:00:00Z")
        store.save(at)
        assertEquals(at, JsonSweepClockStore(file).load().lastSweepAt)
        for (bad in listOf("""{"formatVersion":1,"lastSweepAt":"yesterday"}""", """{"formatVersion":1}""", "not json")) {
            Files.writeString(file, bad)
            val loaded = JsonSweepClockStore(file).load()
            assertEquals(null, loaded.lastSweepAt, bad)
            assertEquals(true, loaded.kind != null, bad)
        }
    }

    /** ACR-D5 (ADR-141): the new fields are optional for an older file and strict once present. */
    @Test
    fun `a period remembered after off and signal limits round-trip, and an unknown one is a stated problem`() {
        val file = dir.resolve("retention-signals.json")
        val store = JsonRetentionPolicyStore(file)
        val chosen = RetentionPolicy(
            drivingDataAfterOff = RetentionPeriod.DAYS_30,
            drivingSignalLimits = mapOf(
                com.aurocopilot.domain.analytics.DrivingSignalGroup.MOVEMENT to com.aurocopilot.domain.analytics.DrivingSignalLimit.DAY_1,
                com.aurocopilot.domain.analytics.DrivingSignalGroup.OTHER to com.aurocopilot.domain.analytics.DrivingSignalLimit.DAYS_30,
            ),
        )
        store.save(chosen)
        assertEquals(chosen, store.load().policy)

        val base = """"formatVersion":1,"trips":"DAYS_90","activity":"DAYS_30","conversation":"DAYS_30""""
        Files.writeString(file, "{$base}")
        assertEquals(RetentionPolicy(), JsonRetentionPolicyStore(file).load().policy, "a file from before ADR-141")
        for (bad in listOf("""{"MOVEMENT":"DAYS_9999"}""", """{"NO_SUCH_GROUP":"DAY_1"}""", """{"MOVEMENT":1}""", "[]")) {
            Files.writeString(file, "{$base,\"drivingSignalLimits\":$bad}")
            assertEquals(StoreProblem.UNREADABLE, JsonRetentionPolicyStore(file).load().kind, bad)
        }
    }
}
