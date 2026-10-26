package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TelemetrySnapshot
import com.aurocopilot.domain.analytics.VehicleRepositoryConfig
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ADR-102: the repository under the load the shell actually puts on it. TelemetryCollector runs one
 * coroutine PER METRIC on a multi-threaded scope while the dashboard and the agent read; the cloud
 * demo run 40347962814 crashed in `trim` with a ConcurrentModificationException from exactly that
 * (two writers on one history list, with derived metrics recorded inside every snapshot).
 */
class RepositoryConcurrencyTest {

    @Test
    fun `parallel writers and readers never corrupt history`() {
        // A tiny point cap forces a trim on nearly every write - the operation that crashed.
        val repo = InMemoryVehicleRepository(
            config = VehicleRepositoryConfig(maxDataPointsPerMetric = 8),
            analyticsEngine = DeterministicAnalyticsEngine(),
        )
        val metrics = listOf(MetricIds.VEHICLE_SPEED, MetricIds.ENGINE_RPM, MetricIds.COOLANT_TEMP, MetricIds.FUEL_LEVEL)
        val failures = Collections.synchronizedList(ArrayList<Throwable>())
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val base = Instant.now()

        metrics.forEachIndexed { w, id ->
            pool.execute {
                start.await()
                try {
                    repeat(ROUNDS) { i ->
                        val at = base.plusMillis(i * 10L + w)
                        repo.recordSnapshot(
                            TelemetrySnapshot(
                                vehicleScope = "v",
                                timestamp = at,
                                metrics = mapOf(id to MetricValue.Success(Value.NumberValue(10.0 + (i % 30)), at)),
                            ),
                        )
                    }
                } catch (t: Throwable) {
                    failures += t
                }
            }
        }
        repeat(4) {
            pool.execute {
                start.await()
                try {
                    repeat(ROUNDS) {
                        metrics.forEach { id ->
                            repo.getHistory(id, base.minusSeconds(60), base.plusSeconds(3_600), 100)
                            repo.getAggregates(id, base.minusSeconds(60), base.plusSeconds(3_600))
                            repo.getLatest(id)
                        }
                        repo.getTrips(base.minusSeconds(60), base.plusSeconds(3_600))
                    }
                } catch (t: Throwable) {
                    failures += t
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "workers did not finish")
        assertEquals(emptyList(), failures.map { "${it::class.simpleName}: ${it.message}" })
        metrics.forEach { id ->
            val kept = repo.getHistory(id, base.minusSeconds(60), base.plusSeconds(3_600), 100)
            assertTrue(kept.size in 1..8, "$id kept ${kept.size} points (cap 8)")
        }
    }

    private companion object {
        const val ROUNDS = 2_000
    }
}
