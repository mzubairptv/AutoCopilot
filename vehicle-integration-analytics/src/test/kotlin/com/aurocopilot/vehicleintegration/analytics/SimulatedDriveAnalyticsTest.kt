package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.vehicleintegration.DriveScenario
import com.aurocopilot.vehicleintegration.ScriptedDriveVehicleAdapter
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Plan Phase 5: the simulated vehicle through the REAL analytics data plane — capability-driven
 * provider → bounded repository → deterministic engine — on a virtual clock. Proves the simulator
 * is a usable data source (every metric discovered, one trip per loop, hard events present) and
 * that the result is reproducible.
 */
class SimulatedDriveAnalyticsTest {

    private val epoch: Instant = Instant.parse("2026-10-09T08:00:00Z")

    /** Runs [seconds] of simulation at 1 Hz and returns the repository's finished trips. */
    private fun drive(seconds: Int): Pair<List<TripSummary>, InMemoryVehicleRepository> {
        var now = epoch
        val clock = { now }
        val adapter = ScriptedDriveVehicleAdapter(clock = clock)
        val provider = AdapterVehicleDataProvider(adapter, clock = clock)
        val repository = InMemoryVehicleRepository(clock = clock, analyticsEngine = DeterministicAnalyticsEngine())
        val metricIds = provider.getAvailableMetrics().map { it.id }.toSet()
        repeat(seconds) {
            now = epoch.plusSeconds(it.toLong())
            adapter.advance(now)
            val successes = provider.readMetrics(metricIds).mapNotNull { (id, value) ->
                (value as? MetricValue.Success)?.let { id to it }
            }.toMap()
            repository.recordSnapshot(TelemetrySnapshot(vehicleScope = "default_vehicle", timestamp = now, metrics = successes))
        }
        return repository.getTrips(epoch, now.plusSeconds(1)).filter { !it.isInProgress } to repository
    }

    @Test
    fun `every simulated signal is discovered by the analytics provider`() {
        val adapter = ScriptedDriveVehicleAdapter(clock = { epoch })
        val discovered = AdapterVehicleDataProvider(adapter, clock = { epoch }).getAvailableMetrics().map { it.id }.toSet()
        for (id in listOf(
            MetricIds.VEHICLE_SPEED, MetricIds.ENGINE_RPM, MetricIds.FUEL_LEVEL, MetricIds.ODOMETER,
            MetricIds.GEAR_SELECTION, MetricIds.IGNITION_STATE, MetricIds.COOLANT_TEMP, MetricIds.AMBIENT_TEMP,
        )) {
            assertTrue(id in discovered, "simulated '$id' must reach the dashboard; discovered=$discovered")
        }
    }

    @Test
    fun `one loop of the standard profile is one finished trip with the scripted events`() {
        val (trips, _) = drive(seconds = 660)
        val trip = trips.singleOrNull() ?: error("expected exactly one finished trip, got ${trips.size}")
        // Analytic integral of the profile's moving part: 5.636 km (wobble integrates to zero over
        // whole periods); the engine's trapezoid over 1 Hz samples must land on it.
        assertTrue(abs(assertNotNull(trip.distanceKm) - 5.636) < 0.05, "distance ${trip.distanceKm}")
        assertTrue(assertNotNull(trip.hardAccelerationEvents) >= 1, "the hard pull-away must register")
        assertTrue(assertNotNull(trip.hardBrakingEvents) >= 1, "the hard stop must register")
        assertTrue(assertNotNull(trip.maxSpeedKph) in 60.0..64.0, "max ${trip.maxSpeedKph}")
        assertNotNull(trip.drivingScore?.overall, "a full loop has enough data to score")
    }

    @Test
    fun `the same clock gives the same trip - analytics over the simulator are reproducible`() {
        val first = drive(660).first.single()
        val second = drive(660).first.single()
        assertEquals(first.copy(tripId = second.tripId), second)
    }

    @Test
    fun `fuel falls and the odometer rises consistently with distance`() {
        var now = epoch
        val adapter = ScriptedDriveVehicleAdapter(clock = { now })
        val fuelStart = (adapter.getProperty(ScriptedDriveVehicleAdapter.FUEL) as Value.NumberValue).v
        val odoStart = (adapter.getProperty(ScriptedDriveVehicleAdapter.ODOMETER) as Value.NumberValue).v
        for (s in 1..600) {
            now = epoch.plus(Duration.ofSeconds(s.toLong()))
            adapter.advance(now)
        }
        val travelled = (adapter.getProperty(ScriptedDriveVehicleAdapter.ODOMETER) as Value.NumberValue).v - odoStart
        val burned = fuelStart - (adapter.getProperty(ScriptedDriveVehicleAdapter.FUEL) as Value.NumberValue).v
        assertTrue(abs(travelled - 5.636) < 0.05, "travelled $travelled")
        assertEquals(travelled * ScriptedDriveVehicleAdapter.FUEL_PERCENT_PER_KM, burned, 1e-9)
    }

    @Test
    fun `the simulated range, fuel rate and oil level come from the same fuel model`() {
        var now = epoch
        val adapter = ScriptedDriveVehicleAdapter(clock = { now })
        for (s in 1..300) {
            now = epoch.plusSeconds(s.toLong())
            adapter.advance(now)
        }
        val fuel = (adapter.getProperty(ScriptedDriveVehicleAdapter.FUEL) as Value.NumberValue).v
        val rangeM = (adapter.getProperty(ScriptedDriveVehicleAdapter.RANGE) as Value.NumberValue).v
        assertEquals(fuel / ScriptedDriveVehicleAdapter.FUEL_PERCENT_PER_KM * 1000.0, rangeM, 1e-6)
        assertEquals(2.0, (adapter.getProperty(ScriptedDriveVehicleAdapter.OIL) as Value.NumberValue).v, "STANDARD reports NORMAL oil")
        val low = ScriptedDriveVehicleAdapter(clock = { epoch }, scenario = DriveScenario.LOW_OIL)
        low.advance(epoch)
        assertEquals(1.0, (low.getProperty(ScriptedDriveVehicleAdapter.OIL) as Value.NumberValue).v, "LOW_OIL reports LOW")
    }

    @Test
    fun `a simulated loop now fills the trip's fuel consumption, consistent with the 7 L per 100 km model`() {
        val (trips, _) = drive(seconds = 660)
        val consumption = trips.first().fuelConsumptionLPer100Km
        assertTrue(consumption != null, "the trip figure was never filled before this rung")
        assertEquals(ScriptedDriveVehicleAdapter.LITRES_PER_KM * 100.0, consumption, 0.5)
    }
}
