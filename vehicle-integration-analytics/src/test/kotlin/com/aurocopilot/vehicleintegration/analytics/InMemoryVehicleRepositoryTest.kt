package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.TripHistoryLoadResult
import com.aurocopilot.domain.analytics.TripHistoryStore
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleRepositoryConfig
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Repository-rung tests (post-Sprint-27 extension): bounded history, aggregates, and the
 * movement-defined trip lifecycle in [InMemoryVehicleRepository] — this platform exposes no
 * ignition signal, so the trip BOUNDARIES are the interesting part: start above the
 * movement threshold, end after a sustained stop with the end time pinned to the last
 * movement, discard below the minimum duration, force-finalize past the maximum, and
 * disclose persistence problems instead of presenting a wiped history as a fresh install.
 *
 * Sequential, pure JVM, clock injected: every timestamp in these tests is exact.
 */
class InMemoryVehicleRepositoryTest {

    private val t0: Instant = Instant.parse("2026-01-01T00:00:00Z")
    private var now: Instant = t0

    // ------------------------------------------------------------------ fixtures

    private fun repository(
        config: VehicleRepositoryConfig = VehicleRepositoryConfig(),
        engine: DeterministicAnalyticsEngine? = null,
        store: TripHistoryStore? = null,
    ): InMemoryVehicleRepository {
        now = t0
        return InMemoryVehicleRepository(
            config = config,
            clock = { now },
            analyticsEngine = engine,
            tripHistoryStore = store,
        )
    }

    private fun recordSpeed(repo: InMemoryVehicleRepository, speed: Double, at: Instant) {
        now = at
        repo.recordSnapshot(
            TelemetrySnapshot(
                vehicleScope = "test_vehicle",
                timestamp = at,
                metrics = mapOf(
                    MetricIds.VEHICLE_SPEED to MetricValue.Success(Value.NumberValue(speed), at),
                ),
            ),
        )
    }

    private fun recordNumber(repo: InMemoryVehicleRepository, metricId: String, value: Double, at: Instant) {
        now = at
        repo.recordSnapshot(
            TelemetrySnapshot(
                vehicleScope = "test_vehicle",
                timestamp = at,
                metrics = mapOf(metricId to MetricValue.Success(Value.NumberValue(value), at)),
            ),
        )
    }

    /**
     * Records a snapshot that carries NO reading — the collector's clock tick. It is the
     * shape that makes a wall-clock trip rule observable while the vehicle is parked.
     */
    private fun recordClockTick(repo: InMemoryVehicleRepository, at: Instant) {
        now = at
        repo.recordSnapshot(
            TelemetrySnapshot(vehicleScope = "test_vehicle", timestamp = at),
        )
    }

    private fun vehicleError(type: ErrorType, at: Instant): VehicleError = VehicleError(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        errorId = UUID.nameUUIDFromBytes("error".toByteArray()),
        type = type,
        internalDetail = "test failure",
        userTemplateKey = "error.vehicle.${type.name.lowercase()}",
        correlationId = null,
        layer = ErrorLayer.L8,
        timestamp = at,
    )

    private class InMemoryTripHistoryStore(
        var loadResult: TripHistoryLoadResult = TripHistoryLoadResult(emptyList(), null),
        var failOnSave: Boolean = false,
    ) : TripHistoryStore {
        var saved: List<TripSummary>? = null
        override fun load(): TripHistoryLoadResult = loadResult
        override fun save(trips: List<TripSummary>) {
            if (failOnSave) throw IllegalStateException("disk full")
            saved = trips
        }
    }

    /**
     * Runs one complete, scorable trip: 40 s of movement, then a 70 s stationary hold.
     * Movement samples sit at the 10 s maxSampleGap cadence so the engine integrates
     * distance (four 10 s gaps × 50 m = 200 m) instead of rejecting the stream as too sparse.
     */
    private fun runCompleteTrip(repo: InMemoryVehicleRepository): TripSummary {
        recordSpeed(repo, 5.0, t0)
        recordSpeed(repo, 5.0, t0.plusSeconds(10))
        recordSpeed(repo, 5.0, t0.plusSeconds(20))
        recordSpeed(repo, 5.0, t0.plusSeconds(30))
        recordSpeed(repo, 5.0, t0.plusSeconds(40))
        recordSpeed(repo, 0.1, t0.plusSeconds(50))
        recordSpeed(repo, 0.1, t0.plusSeconds(110))
        return repo.getTrips(t0, t0.plusSeconds(1000)).first()
    }

    // ------------------------------------------------------------------ recording & queries

    @Test
    fun `recorded readings are queryable - latest, newest-first history, and windows`() {
        val repo = repository()
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 10.0, t0)
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 20.0, t0.plusSeconds(1))
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 30.0, t0.plusSeconds(2))

        assertEquals(30.0, (repo.getLatest("AUDIO_VOLUME_CONTROL")!!.value as Value.NumberValue).v)
        val windowed = repo.getHistory("AUDIO_VOLUME_CONTROL", t0.plusSeconds(1), t0.plusSeconds(2))
        assertEquals(listOf(30.0, 20.0), windowed.map { (it.value as Value.NumberValue).v })
        val limited = repo.getHistory("AUDIO_VOLUME_CONTROL", t0, t0.plusSeconds(2), limit = 1)
        assertEquals(listOf(30.0), limited.map { (it.value as Value.NumberValue).v })
    }

    @Test
    fun `aggregates cover the window and only numeric history`() {
        val repo = repository()
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 10.0, t0)
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 20.0, t0.plusSeconds(1))
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 30.0, t0.plusSeconds(2))

        val aggregates = repo.getAggregates("AUDIO_VOLUME_CONTROL", t0, t0.plusSeconds(2))!!
        assertEquals(3L, aggregates.count)
        assertEquals(10.0, aggregates.min)
        assertEquals(30.0, aggregates.max)
        assertEquals(20.0, aggregates.avg)

        assertNull(repo.getAggregates("AUDIO_VOLUME_CONTROL", t0.plusSeconds(10), t0.plusSeconds(20)))
    }

    @Test
    fun `an unknown metric reads back as no data - never fabricated`() {
        val repo = repository()
        assertNull(repo.getLatest("NO_SUCH_METRIC"))
        assertNull(repo.getLatestOrError("NO_SUCH_METRIC"))
        assertTrue(repo.getHistory("NO_SUCH_METRIC", t0, t0.plusSeconds(1)).isEmpty())
        assertNull(repo.getAggregates("NO_SUCH_METRIC", t0, t0.plusSeconds(1)))
        assertTrue(repo.getErrors("NO_SUCH_METRIC", t0, t0.plusSeconds(1)).isEmpty())
    }

    @Test
    fun `failed reads are recorded as errors and do not displace successful values`() {
        val repo = repository()
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 20.0, t0)
        val error = MetricValue.Error(vehicleError(ErrorType.VEHICLE_ERROR, t0.plusSeconds(1)), t0.plusSeconds(1))
        repo.recordSnapshot(
            TelemetrySnapshot(
                vehicleScope = "test_vehicle",
                timestamp = t0.plusSeconds(1),
                errors = mapOf("AUDIO_VOLUME_CONTROL" to error),
            ),
        )

        // The error is queryable on its own channel...
        assertEquals(listOf(error), repo.getErrors("AUDIO_VOLUME_CONTROL", t0, t0.plusSeconds(2)))
        // ...and the last successful value survives it on the success channel.
        assertEquals(20.0, (repo.getLatest("AUDIO_VOLUME_CONTROL")!!.value as Value.NumberValue).v)
        // The published latest reading is the error, so a consumer sees the failure state.
        assertEquals(error, repo.getLatestOrError("AUDIO_VOLUME_CONTROL"))
    }

    // ------------------------------------------------------------------ trip lifecycle

    /**
     * The device-pass defect this pins (AAOS emulator-5554, 2026-10-03): the end-of-trip
     * hold is a CLOCK rule, but transitions used to be evaluated only when a speed sample
     * arrived. A vehicle property is change-driven, so a parked car delivers nothing at all
     * and the hold could never elapse — the trip stayed open forever and the dashboard's
     * trip summary never resolved. The clock tick must be able to end the trip.
     */
    @Test
    fun `a stationary hold ends the trip even when no further speed samples arrive`() {
        // minTripDuration is zeroed so the trip is not discarded for being short: what this
        // pins is the HOLD, not the minimum-duration rule (which has its own test below).
        val repo = repository(
            config = VehicleRepositoryConfig(minTripDuration = Duration.ZERO),
        )
        recordSpeed(repo, 5.0, t0)
        recordSpeed(repo, 5.0, t0.plusSeconds(10))
        recordSpeed(repo, 5.0, t0.plusSeconds(20))
        // The vehicle stops: one last real reading below the threshold, then silence.
        recordSpeed(repo, 0.0, t0.plusSeconds(30))
        assertNotNull(repo.getCurrentTrip(), "the trip is still open before the hold elapses")

        // Only ticks — no readings at all.
        recordClockTick(repo, t0.plusSeconds(80))
        recordClockTick(repo, t0.plusSeconds(90))

        assertNull(repo.getCurrentTrip(), "the hold must resolve the trip from clock ticks alone")
        val completed = repo.getTrips(t0, t0.plusSeconds(1000)).first()
        // The end timestamp is the last MOVEMENT moment, so a parked car does not lengthen
        // the trip by however long it stayed parked.
        assertEquals(t0.plusSeconds(20), completed.endTime)
    }

    /**
     * The other half of the same fix: evaluating the transition must not MANUFACTURE a
     * sample. A tick records nothing, so it cannot enter history, aggregates or a chart.
     */
    @Test
    fun `a clock tick records no reading of its own`() {
        val repo = repository()
        recordSpeed(repo, 5.0, t0)
        recordClockTick(repo, t0.plusSeconds(1))
        recordClockTick(repo, t0.plusSeconds(2))

        assertEquals(
            listOf(5.0),
            repo.getHistory(MetricIds.VEHICLE_SPEED, t0, t0.plusSeconds(60))
                .map { (it.value as Value.NumberValue).v },
        )
        assertEquals(1L, repo.getAggregates(MetricIds.VEHICLE_SPEED, t0, t0.plusSeconds(60))!!.count)
    }

    /**
     * A tick must not manufacture a TRIP either: with no speed reading ever seen there is no
     * movement signal, so the clock alone cannot open a trip.
     */
    @Test
    fun `clock ticks alone never open a trip`() {
        val repo = repository()
        recordClockTick(repo, t0)
        recordClockTick(repo, t0.plusSeconds(600))

        assertNull(repo.getCurrentTrip())
        assertTrue(repo.getTrips(t0, t0.plusSeconds(1000)).isEmpty())
    }

    @Test
    fun `a trip starts only above the movement threshold`() {
        val repo = repository()
        recordSpeed(repo, 0.3, t0) // at the threshold, not above it
        assertNull(repo.getCurrentTrip())

        recordSpeed(repo, 0.31, t0.plusSeconds(1))
        val current = repo.getCurrentTrip()
        assertNotNull(current)
        assertTrue(current.isInProgress)
        assertEquals(t0.plusSeconds(1), current.startTime)
    }

    @Test
    fun `a trip ends after the stationary hold and the end time is the last movement`() {
        val repo = repository(engine = DeterministicAnalyticsEngine())
        val trip = runCompleteTrip(repo)

        // Ended by the 70 s hold measured from the last movement (t0+40), not from the
        // moment the hold elapsed (t0+110).
        assertEquals(t0.plusSeconds(40), trip.endTime)
        assertEquals(40L, trip.durationSeconds)
        assertNull(repo.getCurrentTrip())
        assertEquals(1, repo.getTrips(t0, t0.plusSeconds(1000)).size)

        // The engine finalized the trip over its MOVEMENT window [t0, t0+40] only: five
        // 5 m/s samples 10 s apart → four (5+5)/2 × 10 m gaps = 200 m = 0.2 km. The trailing
        // stationary samples are outside the window and cannot contribute travel.
        assertEquals(0.2, trip.distanceKm!!, 1e-9)
        assertEquals(18.0, trip.maxSpeedKph!!, 1e-9)
    }

    @Test
    fun `a trip shorter than the minimum duration is discarded, not saved`() {
        val repo = repository()
        recordSpeed(repo, 5.0, t0)
        val tripId = repo.getCurrentTrip()!!.tripId
        recordSpeed(repo, 0.1, t0.plusSeconds(10)) // stationary 10 s < 60 s hold
        recordSpeed(repo, 0.1, t0.plusSeconds(70)) // hold reached → completes at last movement t0

        assertTrue(repo.getTrips(t0, t0.plusSeconds(1000)).isEmpty())
        assertNull(repo.getTrip(tripId))
        assertNull(repo.getCurrentTrip())
    }

    @Test
    fun `a trip still open after the maximum duration is force-finalized at the current sample`() {
        val config = VehicleRepositoryConfig(
            maxTripDuration = Duration.ofSeconds(60),
            minTripDuration = Duration.ofSeconds(10),
        )
        val repo = repository(config = config)
        recordSpeed(repo, 5.0, t0)
        recordSpeed(repo, 6.0, t0.plusSeconds(30))
        recordSpeed(repo, 7.0, t0.plusSeconds(70)) // still moving, but 70 s open ≥ 60 s cap

        val trip = repo.getTrips(t0, t0.plusSeconds(1000)).single()
        assertEquals(t0.plusSeconds(70), trip.endTime)
        assertEquals(70L, trip.durationSeconds)
        assertNull(repo.getCurrentTrip())
    }

    @Test
    fun `the in-progress trip is visible with its start time and no measurements`() {
        val repo = repository()
        recordSpeed(repo, 5.0, t0)
        val current = repo.getCurrentTrip()!!
        assertTrue(current.isInProgress)
        assertNull(current.endTime)
        assertNull(current.distanceKm)
        assertEquals(listOf(current), repo.getTrips(t0, t0.plusSeconds(10)))
    }

    // ------------------------------------------------------------------ persistence

    @Test
    fun `completed trips persist through the store and reload in a new repository`() {
        val store = InMemoryTripHistoryStore()
        val repo = repository(engine = DeterministicAnalyticsEngine(), store = store)
        val trip = runCompleteTrip(repo)

        assertEquals(listOf(trip), store.saved)

        // A restart: a fresh repository over the same store sees the trip.
        val reloaded = repository(store = InMemoryTripHistoryStore(loadResult = TripHistoryLoadResult(store.saved!!, null)))
        val restored = reloaded.getTrips(t0, t0.plusSeconds(1000)).single()
        assertEquals(trip.tripId, restored.tripId)
        assertEquals(trip.endTime, restored.endTime)
    }

    @Test
    fun `a corrupt history is disclosed at startup and cleared by the next successful save`() {
        val store = InMemoryTripHistoryStore(
            loadResult = TripHistoryLoadResult(emptyList(), "trip history file could not be read"),
        )
        val repo = repository(store = store)
        assertEquals("trip history file could not be read", repo.getTripHistoryProblem())
        assertTrue(repo.getTrips(t0, t0.plusSeconds(1000)).isEmpty())

        runCompleteTrip(repo)
        assertNull(repo.getTripHistoryProblem())
        assertEquals(1, store.saved!!.size)
    }

    @Test
    fun `a failed save is disclosed - the trip happened, its persistence did not`() {
        val store = InMemoryTripHistoryStore(failOnSave = true)
        val repo = repository(engine = DeterministicAnalyticsEngine(), store = store)
        val trip = runCompleteTrip(repo)

        // The in-memory trip is real and queryable...
        assertEquals(trip.tripId, repo.getTrips(t0, t0.plusSeconds(1000)).single().tripId)
        // ...and the persistence failure is stated, not swallowed.
        assertNotNull(repo.getTripHistoryProblem())
        assertTrue(repo.getTripHistoryProblem()!!.contains("could not be saved"))
        // The closed kind the screen localises; the exception MESSAGE never travels (class name only).
        assertEquals(com.aurocopilot.domain.analytics.TripHistoryProblem.SAVE_FAILED, repo.getTripHistoryProblemKind())
        assertFalse(repo.getTripHistoryProblem()!!.contains("disk full"), repo.getTripHistoryProblem())
    }

    // ------------------------------------------------------------------ derived metrics

    @Test
    fun `derived metrics are recorded for the open trip and unavailable ones are published`() {
        val repo = repository(engine = DeterministicAnalyticsEngine())
        recordSpeed(repo, 5.0, t0)

        // Distance is real (0 m at the trip's first sample) and queryable.
        val distance = repo.getLatest(MetricIds.DERIVED_TRIP_DISTANCE)
        assertNotNull(distance)
        assertEquals(0.0, (distance.value as Value.NumberValue).v)

        // The trip just opened, so the score's inputs are too sparse to compute anything:
        // it must be published as UNAVAILABLE (reason included), not as a number.
        val score = repo.getLatestOrError(MetricIds.DERIVED_DRIVING_SCORE)
        assertTrue(score is MetricValue.Unavailable, "was: $score")
    }

    // ------------------------------------------------------------------ observation

    @Test
    fun `observeLatestMetrics carries the latest readings for the requested metrics`() = runBlocking {
        val repo = repository()
        recordNumber(repo, "AUDIO_VOLUME_CONTROL", 20.0, t0)
        recordNumber(repo, "HVAC_FAN_CONTROL", 2.0, t0.plusSeconds(1))

        val readings = repo.observeLatestMetrics(setOf("AUDIO_VOLUME_CONTROL", "HVAC_FAN_CONTROL")).first()
        assertEquals(setOf("AUDIO_VOLUME_CONTROL", "HVAC_FAN_CONTROL"), readings.keys)
        assertEquals(20.0, ((readings.getValue("AUDIO_VOLUME_CONTROL") as MetricValue.Success).value as Value.NumberValue).v)
    }

    @Test
    fun `observeTrips replays the started trip and then the completed one`() = runBlocking {
        val repo = repository()
        recordSpeed(repo, 5.0, t0)
        val started = repo.observeTrips().first()
        assertTrue(started.isInProgress)

        recordSpeed(repo, 5.0, t0.plusSeconds(40))
        recordSpeed(repo, 0.1, t0.plusSeconds(110))
        val completed = repo.observeTrips().first()
        assertEquals(started.tripId, completed.tripId)
        assertTrue(!completed.isInProgress)
    }

    @Test
    fun `close clears in-memory state`() {
        val repo = repository()
        recordSpeed(repo, 5.0, t0)
        repo.close()
        assertNull(repo.getCurrentTrip())
        assertNull(repo.getLatest("VEHICLE_SPEED"))
        assertTrue(repo.getTrips(t0, t0.plusSeconds(10)).isEmpty())
    }

    // ------------------------------------------------------------------ retention (ADR-089)

    private fun storedTrip(endedDaysAgo: Long): TripSummary {
        val end = t0.minus(Duration.ofDays(endedDaysAgo))
        return TripSummary(
            tripId = UUID.nameUUIDFromBytes("stored-$endedDaysAgo".toByteArray()),
            vehicleScope = "test_vehicle",
            startTime = end.minusSeconds(900),
            endTime = end,
            durationSeconds = 900,
        )
    }

    @Test
    fun `retention removes only trips that ended before the cutoff and persists the shorter history`() {
        val store = InMemoryTripHistoryStore(
            loadResult = TripHistoryLoadResult(listOf(storedTrip(100), storedTrip(40), storedTrip(2)), null),
        )
        val repo = repository(store = store)

        assertEquals(2, repo.removeTripsEndedBefore(t0.minus(Duration.ofDays(30))))
        assertEquals(listOf(storedTrip(2).tripId), repo.getTrips(Instant.EPOCH, t0).map { it.tripId })
        assertEquals(listOf(storedTrip(2).tripId), store.saved!!.map { it.tripId }, "the file follows")
    }

    @Test
    fun `retention never touches the trip in progress and saves nothing when nothing is due`() {
        val store = InMemoryTripHistoryStore(loadResult = TripHistoryLoadResult(listOf(storedTrip(2)), null))
        val repo = repository(store = store)
        recordSpeed(repo, 10.0, t0)
        assertNotNull(repo.getCurrentTrip())

        assertEquals(0, repo.removeTripsEndedBefore(t0.minus(Duration.ofDays(10))))
        assertNotNull(repo.getCurrentTrip(), "a trip still being driven is never pruned")
        assertNull(store.saved, "no change, no write")
    }

    @Test
    fun `erasing trip history removes every completed trip and persists the empty history`() {
        val store = InMemoryTripHistoryStore(loadResult = TripHistoryLoadResult(listOf(storedTrip(5), storedTrip(1)), null))
        val repo = repository(store = store)
        assertEquals(2, repo.removeAllTrips())
        assertTrue(repo.getTrips(Instant.EPOCH, t0).isEmpty())
        assertEquals(emptyList(), store.saved)
    }

    @Test
    fun `a removal whose save fails removes nothing, reports zero, and is disclosed`() {
        val store = InMemoryTripHistoryStore(loadResult = TripHistoryLoadResult(listOf(storedTrip(100)), null), failOnSave = true)
        val repo = repository(store = store)
        assertEquals(0, repo.removeTripsEndedBefore(t0), "a removal the file did not take did not happen")
        assertEquals(1, repo.getTrips(Instant.EPOCH, t0).size, "the screen keeps what the file still holds")
        assertNotNull(repo.getTripHistoryProblem())
        assertEquals(0, repo.removeAllTrips())
    }
}
