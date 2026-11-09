package com.aurocopilot.app

import com.aurocopilot.app.demo.DemoSlmScripts
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.RetentionPeriod
import com.aurocopilot.domain.analytics.RetentionPolicy
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * ACR-D1 (ADR-118), through the composition root: the driving-data archive is OFF until the driver
 * chooses a period — nothing touches the disk, not even a key — then sealed one-minute chunks are
 * kept with the vehicle's own units, exported as CSV, and erased with their key.
 */
class DrivingDataOptInTest {

    private var now = Instant.parse("2026-10-30T08:00:00Z")

    private fun graph(dir: Path) = AuroCopilotGraph(
        adapter = platformWiringStandIn(),
        permissions = platformWiringPermissions,
        modelScript = DemoSlmScripts.standard(),
        clock = { now },
        enableAnalytics = true,
        dataOrigin = VehicleDataOrigin.PLATFORM,
        retentionPolicyFile = dir.resolve("retention.json"),
        drivingDataDirectory = dir.resolve("driving-data"),
    )

    private fun drive(g: AuroCopilotGraph, seconds: Int) {
        val provider = assertNotNull(g.vehicleDataProvider)
        val ids = provider.getAvailableMetrics().map { it.id }.toSet()
        repeat(seconds) {
            now = now.plusSeconds(1)
            val metrics = provider.readMetrics(ids).mapNotNull { (id, v) -> (v as? MetricValue.Success)?.let { id to it } }.toMap()
            assertNotNull(g.vehicleRepository).recordSnapshot(TelemetrySnapshot(vehicleScope = "default_vehicle", timestamp = now, metrics = metrics))
        }
    }

    @Test
    fun `off by default - nothing is written, not even a key`() {
        val dir = Files.createTempDirectory("drivingdata")
        val g = graph(dir)
        assertEquals(null, assertNotNull(g.retentionPolicy).policy.value.drivingData)
        drive(g, 120)
        assertNotNull(g.drivingDataArchive).flush()
        assertFalse(Files.exists(dir.resolve("driving-data")), "the archive is opt-in")
    }

    @Test
    fun `opted in - sealed chunks with units, CSV export, erase removes chunks and key`() {
        val dir = Files.createTempDirectory("drivingdata")
        val g = graph(dir)
        assertTrue(assertNotNull(g.retentionPolicy).set(RetentionPolicy(drivingData = RetentionPeriod.DAYS_30)))
        drive(g, 130)
        val archive = assertNotNull(g.drivingDataArchive)
        archive.flush()

        val status = archive.status()
        assertTrue(status.chunks >= 2, "minutes of driving were kept: $status")
        assertTrue(Files.exists(dir.resolve("driving-data/custody/key")), "the archive's own key, inside the archive")
        val read = archive.read(Instant.EPOCH, now.plusSeconds(1))
        assertEquals(emptyList(), read.problems)
        val temperature = read.samples.filter { it.metricId == "HVAC_TEMPERATURE_CONTROL" }
        assertTrue(temperature.isNotEmpty())
        assertEquals("°C", temperature.first().unit, "the capability's own unit")
        assertEquals("PLATFORM", temperature.first().source)

        val csv = StringWriter()
        val exported = archive.exportCsv(Instant.EPOCH, now.plusSeconds(1), csv)
        assertEquals(read.samples.size, exported.rows)
        assertTrue(csv.toString().startsWith("timestamp_utc,metric_id,value,unit,source\n"))

        assertEquals(status.chunks, archive.erase())
        assertFalse(Files.exists(dir.resolve("driving-data")), "chunks and key are gone")

        // Turned off: driving on writes nothing again.
        assertNotNull(g.retentionPolicy).set(RetentionPolicy(drivingData = null))
        drive(g, 90)
        archive.flush()
        assertFalse(Files.exists(dir.resolve("driving-data")))
    }

    /** ACR-D5 (ADR-141), through the composition root and the real sealed archive. */
    @Test
    fun `a signal limit removes that signal, and turning off still ages out the rest`() {
        val dir = Files.createTempDirectory("drivingdata")
        val g = graph(dir)
        val book = assertNotNull(g.retentionPolicy)
        assertTrue(book.set(RetentionPolicy(drivingData = RetentionPeriod.DAYS_7)))
        drive(g, 130)
        val archive = assertNotNull(g.drivingDataArchive)
        archive.flush()
        val sweeper = assertNotNull(g.retentionSweeper)
        assertTrue(archive.read(Instant.EPOCH, now.plusSeconds(1)).samples.any { it.metricId == "HVAC_TEMPERATURE_CONTROL" })

        val limit = mapOf(com.aurocopilot.domain.analytics.DrivingSignalGroup.CABIN to com.aurocopilot.domain.analytics.DrivingSignalLimit.DAY_1)
        assertTrue(book.set(book.policy.value.copy(drivingSignalLimits = limit)))
        now = now.plus(java.time.Duration.ofDays(2))
        val limited = assertNotNull(sweeper.sweep())
        assertEquals(emptyList(), limited.failures)
        assertTrue(limited.drivingSignalChunksChanged > 0, "minutes lost the limited signal: $limited")
        val after = archive.read(Instant.EPOCH, now.plusSeconds(1))
        assertEquals(emptyList(), after.problems)
        assertTrue(after.samples.none { it.metricId == "HVAC_TEMPERATURE_CONTROL" })

        assertTrue(book.set(book.policy.value.copy(drivingData = null)))
        now = now.plus(java.time.Duration.ofDays(8))
        assertEquals(emptyList(), assertNotNull(sweeper.sweep()).failures)
        assertEquals(0, archive.status().chunks, "off is not forever")
    }

    /** ACR-D5 (ADR-141 D3), through the composition root: the reference survives in its own file. */
    @Test
    fun `a clock years ahead deletes nothing until the driver confirms the date`() {
        val dir = Files.createTempDirectory("drivingdata")
        val g = graph(dir)
        assertTrue(assertNotNull(g.retentionPolicy).set(RetentionPolicy(drivingData = RetentionPeriod.DAYS_7)))
        drive(g, 130)
        val archive = assertNotNull(g.drivingDataArchive)
        archive.flush()
        val sweeper = assertNotNull(g.retentionSweeper)
        assertNotNull(sweeper.sweep())
        assertTrue(Files.exists(dir.resolve("retention-clock.json")))
        val kept = archive.status().chunks
        assertTrue(kept >= 2)

        now = now.plus(java.time.Duration.ofDays(1500))
        assertEquals(null, sweeper.sweep())
        assertEquals(kept, archive.status().chunks, "a wrong date removed nothing")
        assertEquals(now, assertNotNull(sweeper.clockHold.value).clock)

        assertNotNull(sweeper.confirmClock(assertNotNull(sweeper.clockHold.value).clock))
        assertEquals(0, archive.status().chunks, "confirmed: the driver's period applies")
    }

    @Test
    fun `no readable retention policy means off`() {
        val dir = Files.createTempDirectory("drivingdata")
        Files.writeString(dir.resolve("retention.json"), "{ not json")
        val g = graph(dir)
        drive(g, 90)
        assertNotNull(g.drivingDataArchive).flush()
        assertFalse(Files.exists(dir.resolve("driving-data")), "a policy that could not be read never opts anyone in")
    }
}
