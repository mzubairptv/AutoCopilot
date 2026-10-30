package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.AnalyticsEngineConfig
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.MotionSettings
import com.aurocopilot.domain.analytics.ScoreComponentIds
import com.aurocopilot.domain.analytics.TripSummary
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ACR-D3 (ADR-120): the driving score gains a speeding component ONLY when the driver has set a limit.
 * Without one the score is exactly what it was — overall and coverage — and says nothing about speeding.
 * The speeding seconds survive the trip store, and the motion settings fail closed.
 */
class SpeedingScoreTest {

    private val t0 = Instant.parse("2026-10-30T08:00:00Z")

    /** 10 minutes: 0 → 25 m/s and holding; the first 30 s below 80 km/h, then 90 km/h. */
    private fun history(): Map<String, List<MetricValue.Success>> {
        val samples = (0..600).map { s ->
            val v = if (s < 30) s * (20.0 / 30) else 25.0
            MetricValue.Success(Value.NumberValue(v), t0.plusSeconds(s.toLong()))
        }
        return mapOf(MetricIds.VEHICLE_SPEED to samples)
    }

    private fun trip() = TripSummary(
        schemaVersion = CURRENT_SCHEMA_VERSION, tripId = UUID.randomUUID(), vehicleScope = "v",
        startTime = t0, endTime = t0.plusSeconds(600),
    )

    @Test
    fun `no limit - the score is exactly as before and has no speeding component`() {
        val before = DeterministicAnalyticsEngine().finalizeTrip(trip(), history())
        val noLimit = DeterministicAnalyticsEngine(config = AnalyticsEngineConfig(speedLimitMps = { null })).finalizeTrip(trip(), history())
        assertNull(noLimit.speedingSeconds)
        assertEquals(before.drivingScore, noLimit.drivingScore)
        assertTrue(noLimit.drivingScore!!.components.none { it.id == ScoreComponentIds.SPEEDING })
    }

    @Test
    fun `with a limit the trip measures speeding and the score includes it, coverage unchanged`() {
        val base = DeterministicAnalyticsEngine().finalizeTrip(trip(), history())
        val limited = DeterministicAnalyticsEngine(config = AnalyticsEngineConfig(speedLimitMps = { 80 / 3.6 })).finalizeTrip(trip(), history())
        assertEquals(570L, limited.speedingSeconds, "from second 30 to 600 above 22.2 m/s")
        val component = assertNotNull(limited.drivingScore!!.components.firstOrNull { it.id == ScoreComponentIds.SPEEDING })
        assertEquals(0.0, component.score!!, 1e-9, "95 % of moving time above the limit scores 0")
        assertEquals(base.drivingScore!!.coverage, limited.drivingScore!!.coverage, 1e-9, "the partition's coverage is not changed")
        assertTrue(limited.drivingScore!!.overall!! < base.drivingScore!!.overall!!, "speeding pulls the score down")
    }

    @Test
    fun `a limit the trip never exceeded scores 100`() {
        val limited = DeterministicAnalyticsEngine(config = AnalyticsEngineConfig(speedLimitMps = { 120 / 3.6 })).finalizeTrip(trip(), history())
        assertEquals(0L, limited.speedingSeconds)
        assertEquals(100.0, limited.drivingScore!!.components.first { it.id == ScoreComponentIds.SPEEDING }.score!!, 1e-9)
    }

    @Test
    fun `speeding seconds survive the trip store, and older trips read as not measured`() {
        val dir = Files.createTempDirectory("trips")
        val store = JsonTripHistoryStore(dir.resolve("t.json"))
        store.save(listOf(trip().copy(speedingSeconds = 42), trip()))
        val loaded = JsonTripHistoryStore(dir.resolve("t.json")).load().trips
        assertEquals(listOf(42L, null), loaded.map { it.speedingSeconds })
    }

    @Test
    fun `motion settings round-trip, and an unreadable or out-of-set limit falls back to off`() {
        val dir = Files.createTempDirectory("motion")
        val file = dir.resolve("motion_settings.json")
        assertEquals(MotionSettings(), JsonMotionSettingsStore(file).load().settings, "absent: GPS off, no limit")
        JsonMotionSettingsStore(file).save(MotionSettings(gpsForSpeed = true, speedLimitKph = 100))
        assertEquals(MotionSettings(gpsForSpeed = true, speedLimitKph = 100), JsonMotionSettingsStore(file).load().settings)
        Files.writeString(file, """{"formatVersion": 1, "gpsForSpeed": true, "speedLimitKph": 95}""")
        val bad = JsonMotionSettingsStore(file).load()
        assertEquals(MotionSettings(), bad.settings, "a limit outside the closed set is never used, and GPS is not turned on by a file")
        assertNotNull(bad.problem)
    }
}
