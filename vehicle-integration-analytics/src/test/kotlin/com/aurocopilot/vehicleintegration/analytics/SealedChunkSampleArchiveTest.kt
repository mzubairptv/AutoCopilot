package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.analytics.ArchivedSample
import com.aurocopilot.domain.analytics.DrivingSignalGroup
import com.aurocopilot.domain.analytics.SignalPruneResult
import com.aurocopilot.domain.analytics.StoreCipher
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ACR-D1 (ADR-118): the driving-data archive, against a REAL AES-GCM cipher (the production cipher is
 * the same algorithm behind `:safety`; this module may not depend on it, so the test builds its own).
 */
class SealedChunkSampleArchiveTest {

    /** AES-256-GCM, a fresh random nonce per seal — authenticates every byte of the chunk. */
    private class GcmCipher(private val key: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) : StoreCipher {
        var opened = 0
        override fun seal(plaintext: ByteArray): ByteArray {
            val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)) }
            return nonce + c.doFinal(plaintext)
        }
        override fun open(sealed: ByteArray): ByteArray {
            opened++
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
            }
            return c.doFinal(sealed.copyOfRange(12, sealed.size))
        }
    }

    /** Runs one action just before the next open, to put a write in the middle of a pass. */
    private class HookCipher(private val inner: StoreCipher, var beforeOpen: (() -> Unit)? = null) : StoreCipher {
        override fun seal(plaintext: ByteArray): ByteArray = inner.seal(plaintext)
        override fun open(sealed: ByteArray): ByteArray {
            val hook = beforeOpen
            beforeOpen = null
            hook?.invoke()
            return inner.open(sealed)
        }
    }

    private val t0 = Instant.parse("2026-10-30T08:00:00Z")
    private fun at(ms: Long) = t0.plusMillis(ms)
    private fun s(id: String, v: Double, ms: Long, unit: String? = "m/s") = ArchivedSample(id, v, unit, at(ms), "OBD_ADAPTER")

    private fun archive(root: Path = Files.createTempDirectory("archive"), cipher: StoreCipher = GcmCipher(), maxBytes: Long = SealedChunkSampleArchive.DEFAULT_MAX_BYTES) =
        SealedChunkSampleArchive(root, "default_vehicle", cipherFactory = { cipher }, maxBytes = maxBytes)

    private fun chunks(root: Path): List<Path> = Files.walk(root).use { s -> s.filter { it.toString().endsWith(".chunk") }.toList() }

    private val noSpeedBefore2Min = mapOf(DrivingSignalGroup.MOVEMENT to t0.plusSeconds(120))

    /** Two minutes of speed before the cutoff, one after; coolant in the first and last. */
    private fun SealedChunkSampleArchive.record() {
        append(listOf(s("VEHICLE_SPEED", 8.0, 0), s("COOLANT_TEMP", 90.0, 1_000, "°C"), s("VEHICLE_SPEED", 9.0, 61_000), s("VEHICLE_SPEED", 7.0, 121_000), s("COOLANT_TEMP", 91.0, 121_000, "°C")))
        flush()
    }

    @Test
    fun `a signal limit removes only that group, only from minutes past it, and leaves the rest sealed`() {
        val root = Files.createTempDirectory("archive")
        val a = archive(root)
        a.record()
        assertEquals(SignalPruneResult(chunksChanged = 2, unreadable = 0), a.removeSignalsBefore(noSpeedBefore2Min))
        val left = a.read(t0, t0.plusSeconds(180))
        assertEquals(listOf(), left.problems)
        assertEquals(setOf("COOLANT_TEMP" to 90.0, "COOLANT_TEMP" to 91.0, "VEHICLE_SPEED" to 7.0), left.samples.map { it.metricId to it.value }.toSet())
        assertEquals(2, chunks(root).size, "the minute that held only speed is gone")
        for (chunk in chunks(root)) assertFalse("COOLANT_TEMP" in String(Files.readAllBytes(chunk), Charsets.ISO_8859_1), "re-sealed, not plaintext")
    }

    @Test
    fun `minutes already cleaned are not opened again, even after a restart, and bad progress only costs work`() {
        val root = Files.createTempDirectory("archive")
        val cipher = GcmCipher()
        val a = archive(root, cipher)
        a.record()
        a.removeSignalsBefore(noSpeedBefore2Min)
        val opened = cipher.opened
        assertEquals(SignalPruneResult(0, 0), a.removeSignalsBefore(noSpeedBefore2Min))
        assertEquals(SignalPruneResult(0, 0), archive(root, cipher).removeSignalsBefore(noSpeedBefore2Min))
        assertEquals(opened, cipher.opened)

        Files.writeString(root.resolve(SealedChunkSampleArchive.SIGNAL_PROGRESS_FILE), "not progress")
        assertEquals(SignalPruneResult(0, 0), archive(root, cipher).removeSignalsBefore(noSpeedBefore2Min))
        assertTrue(cipher.opened > opened, "unreadable progress starts again from the oldest minute")
    }

    @Test
    fun `a minute that cannot be opened keeps its signals, is counted, and is tried again`() {
        val root = Files.createTempDirectory("archive")
        val cipher = GcmCipher()
        val a = archive(root, cipher)
        a.record()
        val first = chunks(root).sorted().first()
        Files.write(first, ByteArray(64))
        assertEquals(SignalPruneResult(chunksChanged = 1, unreadable = 1), a.removeSignalsBefore(noSpeedBefore2Min))
        val opened = cipher.opened
        assertEquals(SignalPruneResult(chunksChanged = 0, unreadable = 1), a.removeSignalsBefore(noSpeedBefore2Min))
        assertTrue(cipher.opened > opened, "no progress was recorded past a minute that was not cleaned")
    }

    @Test
    fun `a minute written behind the progress after the clock went back is cleaned`() {
        val a = archive()
        a.record()
        a.removeSignalsBefore(noSpeedBefore2Min)
        a.append(listOf(s("VEHICLE_SPEED", 5.0, 30_000)))
        a.flush()
        assertEquals(SignalPruneResult(chunksChanged = 1, unreadable = 0), a.removeSignalsBefore(noSpeedBefore2Min))
        assertEquals(listOf(), a.read(t0, t0.plusSeconds(60)).samples.filter { it.metricId == "VEHICLE_SPEED" })
    }

    /** Guardian F3. */
    @Test
    fun `a minute written behind the progress during a pass is not skipped by that pass`() {
        val cipher = HookCipher(GcmCipher())
        val a = archive(cipher = cipher)
        a.record()
        a.removeSignalsBefore(noSpeedBefore2Min)
        val later = mapOf(DrivingSignalGroup.MOVEMENT to t0.plusSeconds(180))
        cipher.beforeOpen = {
            a.append(listOf(s("VEHICLE_SPEED", 5.0, 30_000)))
            a.flush()
        }
        a.removeSignalsBefore(later)
        assertEquals(SignalPruneResult(chunksChanged = 1, unreadable = 0), a.removeSignalsBefore(later))
        assertEquals(listOf(), a.read(t0, t0.plusSeconds(60)).samples.filter { it.metricId == "VEHICLE_SPEED" })
    }

    @Test
    fun `with nothing kept a signal pass opens no key and makes no directory, and erase takes the progress too`() {
        val empty = Files.createTempDirectory("archive").resolve("none")
        val untouched = SealedChunkSampleArchive(empty, "default_vehicle", cipherFactory = { error("no key may be opened") })
        assertEquals(SignalPruneResult(0, 0), untouched.removeSignalsBefore(noSpeedBefore2Min))
        assertFalse(Files.exists(empty))

        val root = Files.createTempDirectory("archive")
        val a = archive(root)
        a.record()
        a.removeSignalsBefore(noSpeedBefore2Min)
        assertTrue(Files.exists(root.resolve(SealedChunkSampleArchive.SIGNAL_PROGRESS_FILE)))
        a.erase()
        assertFalse(Files.exists(root))
    }

    @Test
    fun `a round trip keeps observed values and never invents unobserved ones`() {
        val root = Files.createTempDirectory("archive")
        val a = archive(root)
        a.append(listOf(s("VEHICLE_SPEED", 8.5, 0), s("VEHICLE_SPEED", 9.0, 2_000), s("COOLANT_TEMP", 90.0, 1_000, "°C")))
        val read = a.read(t0, t0.plusSeconds(60))
        assertEquals(listOf(), read.problems)
        assertEquals(listOf(8.5, 90.0, 9.0), read.samples.map { it.value })
        assertEquals(listOf("m/s", "°C", "m/s"), read.samples.map { it.unit })
        assertEquals(at(2_000), read.samples.last().timestamp)
        // Nothing for a second that was not observed: three readings, three samples.
        assertEquals(3, read.samples.size)
        // Sealed: the plaintext metric id is nowhere in the file.
        val bytes = String(Files.readAllBytes(chunks(root).single()), Charsets.ISO_8859_1)
        assertFalse("VEHICLE_SPEED" in bytes, "the chunk is sealed, not plaintext")
    }

    @Test
    fun `downsampling keeps the last value per second, per ten seconds, and gear only on change`() {
        val a = archive()
        a.append((0 until 10).map { s("VEHICLE_SPEED", it.toDouble(), it * 100L) }) // 10 readings in one second
        a.append((0 until 20).map { s("COOLANT_TEMP", 80.0 + it, it * 1_000L, "°C") }) // 20 s of 1 Hz
        a.append(listOf(4.0, 4.0, 4.0, 5.0, 5.0, 4.0).mapIndexed { i, g -> s("GEAR_SELECTION", g, i * 1_000L, null) })
        val read = a.read(t0, t0.plusSeconds(60)).samples
        assertEquals(listOf(9.0), read.filter { it.metricId == "VEHICLE_SPEED" }.map { it.value }, "last value of the second")
        assertEquals(listOf(89.0, 99.0), read.filter { it.metricId == "COOLANT_TEMP" }.map { it.value }, "last value of each 10 s")
        assertEquals(listOf(4.0, 5.0, 4.0), read.filter { it.metricId == "GEAR_SELECTION" }.map { it.value }, "changes only")
    }

    @Test
    fun `one chunk per minute, and a restart inside a minute merges rather than overwrites`() {
        val root = Files.createTempDirectory("archive")
        val cipher = GcmCipher()
        archive(root, cipher).apply {
            append(listOf(s("VEHICLE_SPEED", 1.0, 0), s("VEHICLE_SPEED", 2.0, 61_000)))
            flush()
        }
        assertEquals(2, chunks(root).size, "minute 0 and minute 1")
        // A new process (same key) appends to minute 1 again.
        archive(root, cipher).apply {
            append(listOf(s("VEHICLE_SPEED", 3.0, 65_000)))
            flush()
        }
        assertEquals(listOf(1.0, 2.0, 3.0), archive(root, cipher).read(t0, t0.plusSeconds(180)).samples.map { it.value })
    }

    @Test
    fun `a chunk moved to another minute, a tampered chunk and a truncated chunk are disclosed, not dropped`() {
        val root = Files.createTempDirectory("archive")
        val cipher = GcmCipher()
        val a = archive(root, cipher)
        a.append(listOf(s("VEHICLE_SPEED", 1.0, 0), s("VEHICLE_SPEED", 2.0, 61_000), s("VEHICLE_SPEED", 3.0, 122_000)))
        a.flush()
        val (first, second, third) = chunks(root).sorted()
        // Relocate minute 0 over minute 1's name: authenticated, but sealed for another minute.
        Files.move(first, second, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        // Tamper one byte of minute 2.
        val bytes = Files.readAllBytes(third).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        Files.write(third, bytes)
        val read = archive(root, cipher).read(t0, t0.plusSeconds(180))
        assertTrue(read.samples.isEmpty(), "nothing unreadable is presented as data: ${read.samples}")
        assertEquals(2, read.problems.size, read.problems.toString())
        assertTrue(read.problems.any { "ArchiveFormatException" in it }, "the relocated chunk is refused")
        assertTrue(read.problems.any { "AEADBadTagException" in it }, "the tampered chunk is refused")
    }

    @Test
    fun `retention removes exactly the whole minutes before the cutoff`() {
        val root = Files.createTempDirectory("archive")
        val a = archive(root)
        a.append((0 until 5).map { s("VEHICLE_SPEED", it.toDouble(), it * 60_000L) })
        a.flush()
        assertEquals(5, chunks(root).size)
        // Cutoff inside minute 2: minutes 0 and 1 ended before it; minute 2 has not.
        assertEquals(2, a.removeBefore(t0.plusSeconds(150)))
        assertEquals(listOf(2.0, 3.0, 4.0), a.read(t0, t0.plusSeconds(600)).samples.map { it.value })
    }

    @Test
    fun `the size cap evicts the oldest minutes first and counts them`() {
        val root = Files.createTempDirectory("archive")
        val a = archive(root, maxBytes = 400)
        a.append((0 until 10).map { s("VEHICLE_SPEED", it.toDouble(), it * 60_000L) })
        a.flush()
        val status = a.status()
        assertTrue(status.sizeBytes <= 400, "${status.sizeBytes}")
        assertTrue(status.evictedForCap > 0)
        val kept = a.read(t0, t0.plusSeconds(600)).samples.map { it.value }
        assertEquals(9.0, kept.last(), "the newest minute survives")
        assertEquals((status.evictedForCap until 10).map { it.toDouble() }, kept, "only the oldest went")
    }

    @Test
    fun `erase deletes every file and the next write uses a fresh key`() {
        val root = Files.createTempDirectory("archive")
        Files.createDirectories(root.resolve("custody")).also { Files.write(it.resolve("key"), byteArrayOf(1)) }
        var keys = 0
        val a = SealedChunkSampleArchive(root, "v", cipherFactory = { keys++; GcmCipher() })
        a.append(listOf(s("VEHICLE_SPEED", 1.0, 0)))
        a.flush()
        assertEquals(1, a.erase())
        assertFalse(Files.exists(root), "chunks and the key's custody are gone")
        a.append(listOf(s("VEHICLE_SPEED", 2.0, 120_000)))
        a.flush()
        assertEquals(2, keys, "a new key after erase — the old one is never reused")
        assertEquals(listOf(2.0), a.read(t0, t0.plusSeconds(600)).samples.map { it.value })
    }

    @Test
    fun `an unreadable chunk for the same minute is set aside, never overwritten`() {
        val root = Files.createTempDirectory("archive")
        archive(root).apply { append(listOf(s("VEHICLE_SPEED", 1.0, 0))); flush() }
        val original = chunks(root).single()
        val keep = Files.readAllBytes(original)
        // A different key: the existing chunk cannot be opened.
        archive(root).apply { append(listOf(s("VEHICLE_SPEED", 2.0, 30_000))); flush() }
        val aside = original.resolveSibling(original.fileName.toString() + SealedChunkSampleArchive.UNREADABLE_SUFFIX)
        assertTrue(Files.exists(aside))
        assertTrue(Files.readAllBytes(aside).contentEquals(keep), "the original bytes are preserved")
    }

    @Test
    fun `the CSV export has the header, units and only observed rows, and stages nothing in plaintext`() {
        val root = Files.createTempDirectory("archive")
        val a = archive(root)
        a.append(listOf(s("VEHICLE_SPEED", 8.5, 0), s("COOLANT_TEMP", 90.0, 5_000, "°C"), s("FUEL_LEVEL_LOW", 1.0, 6_000, null)))
        val out = StringWriter()
        val result = a.exportCsv(t0, t0.plusSeconds(60), out)
        assertEquals(3, result.rows)
        assertEquals(
            listOf(
                "timestamp_utc,metric_id,value,unit,source",
                "2026-10-30T08:00:00Z,VEHICLE_SPEED,8.5,m/s,OBD_ADAPTER",
                "2026-10-30T08:00:05Z,COOLANT_TEMP,90.0,°C,OBD_ADAPTER",
                "2026-10-30T08:00:06Z,FUEL_LEVEL_LOW,1.0,,OBD_ADAPTER",
            ),
            out.toString().trimEnd().lines(),
        )
        val files = Files.walk(root).use { s -> s.filter { Files.isRegularFile(it) }.toList() }
        assertTrue(files.all { it.toString().endsWith(".chunk") }, "no temp or plaintext file: $files")
    }

    // ---- guardian follow-ups (ADR-118) ----

    @Test
    fun `G1 - set-aside chunks never overwrite each other, are counted, swept and erased`() {
        val root = Files.createTempDirectory("archive")
        archive(root).apply { append(listOf(s("VEHICLE_SPEED", 1.0, 0))); flush() }
        archive(root).apply { append(listOf(s("VEHICLE_SPEED", 2.0, 10_000))); flush() } // other key: set aside #1
        val third = archive(root)
        third.apply { append(listOf(s("VEHICLE_SPEED", 3.0, 20_000))); flush() } // other key again: set aside #2
        val status = third.status()
        assertEquals(2, status.setAside, "two distinct set-aside files: $status")
        assertTrue(status.anythingKept)
        assertEquals(3, third.removeBefore(t0.plusSeconds(3_600)), "the chunk and both set-aside minutes: retention reaches them too")
        assertFalse(third.status().anythingKept)
    }

    @Test
    fun `G1 - a key failure fails the write and never sets a good chunk aside`() {
        val root = Files.createTempDirectory("archive")
        val cipher = GcmCipher()
        archive(root, cipher).apply { append(listOf(s("VEHICLE_SPEED", 1.0, 0))); flush() }
        var refuse = true
        val flaky = SealedChunkSampleArchive(root, "v", cipherFactory = {
            if (refuse) throw IllegalStateException("Keystore refused") else cipher
        })
        flaky.append(listOf(s("VEHICLE_SPEED", 2.0, 10_000)))
        runCatching { flaky.flush() }
        assertEquals("IllegalStateException", flaky.status().lastWriteFailure)
        assertEquals(0, flaky.status().setAside, "the good chunk was not mistaken for a bad one")
        refuse = false
        assertEquals(listOf(1.0), archive(root, cipher).read(t0, t0.plusSeconds(60)).samples.map { it.value })
    }

    @Test
    fun `G3 - turning off drops the minute being collected and writes nothing`() {
        val root = Files.createTempDirectory("archive")
        var keys = 0
        val a = SealedChunkSampleArchive(root.resolve("dd"), "v", cipherFactory = { keys++; GcmCipher() })
        a.append(listOf(s("VEHICLE_SPEED", 1.0, 0)))
        a.discardPending()
        a.flush()
        assertFalse(Files.exists(root.resolve("dd")), "nothing written after opt-out")
        assertEquals(0, keys, "not even a key")
    }
}
