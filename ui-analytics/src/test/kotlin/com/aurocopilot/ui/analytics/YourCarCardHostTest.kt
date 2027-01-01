package com.aurocopilot.ui.analytics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.analytics.VehicleProfile
import com.aurocopilot.domain.analytics.VehicleProfileBook
import com.aurocopilot.domain.analytics.VehicleProfileLoadResult
import com.aurocopilot.domain.analytics.VehicleProfileStore
import com.aurocopilot.ui.analytics.theme.AuroColors
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ACR-D4 (ADR-128) host validation, NO emulator: the Your car card composed under Robolectric, asserted on
 * the semantics tree, captured by Roborazzi. Not an AAOS display (approximate theme, no rail).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1240dp-h1400dp-land-mdpi")
class YourCarCardHostTest {

    @get:Rule
    val compose = createComposeRule()

    private fun str(id: Int, vararg args: Any): String = RuntimeEnvironment.getApplication().getString(id, *args)

    private val t0 = Instant.parse("2026-11-02T08:00:00Z")
    private val id = UUID.nameUUIDFromBytes("car".toByteArray())
    private val civic = VehicleProfile(profileId = id, make = "Honda", model = "Civic", modelYear = 2019, fuelTankLitres = 47.0, referenceConsumptionLPer100Km = 8.0)

    private class Store(var saved: VehicleProfile? = null, val problem: com.aurocopilot.domain.analytics.StoreProblem? = null) : VehicleProfileStore {
        var failDelete = false
        override fun load() = VehicleProfileLoadResult(saved, problem?.name, problem)
        override fun save(profile: VehicleProfile) { saved = profile }
        override fun delete() {
            if (failDelete) throw java.io.IOException("/private/path")
            saved = null
        }
    }

    private fun fuel(percent: Double) = MetricValue.Success(Value.NumberValue(percent), t0)

    private fun render(
        store: Store,
        mode: UxMode? = UxMode.PARKED,
        reading: MetricValue? = fuel(50.0),
        status: DataStatus = DataStatus.LIVE,
        origin: VehicleDataOrigin? = VehicleDataOrigin.OBD_ADAPTER,
        trips: List<TripSummary> = emptyList(),
    ) {
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    Box(Modifier.fillMaxSize().background(AuroColors.Background).padding(24.dp).verticalScroll(rememberScrollState())) {
                        YourCarContent(VehicleProfileBook(store) { id }, reading, status, origin, trips, mode)
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun gone(tag: String) = assertEquals(0, compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size, tag)

    @Test
    fun `parked with no car - nothing is filled in, and a car can be chosen and saved`() {
        val store = Store()
        render(store)
        compose.onNodeWithTag("your-car-none").assertExists()
        gone("your-car-tank")
        gone("your-car-litres")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/your_car_empty.png")

        compose.onNodeWithTag("your-car-model-5").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-field-tank").performScrollTo().performTextInput("35")
        compose.onNodeWithTag("your-car-save").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("Cultus", store.saved?.model)
        assertEquals(35.0, store.saved?.fuelTankLitres)
        assertEquals(null, store.saved?.referenceConsumptionLPer100Km, "left empty stays not set")
        compose.onNodeWithTag("your-car-name").assertTextContains("Suzuki Cultus")
        compose.onNodeWithTag("your-car-tank").assertTextContains(str(R.string.analytics_car_tank, "35"))
        compose.onNodeWithTag("your-car-consumption").assertTextContains(str(R.string.analytics_car_consumption_not_set))
    }

    @Test
    fun `saving with no car chosen is refused with the stated reason and nothing is saved`() {
        val store = Store()
        render(store)
        compose.onNodeWithTag("your-car-save").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-form-error").assertTextContains(str(R.string.analytics_car_refused_no_car))
        assertEquals(null, store.saved)
    }

    @Test
    fun `a car outside the list is typed in`() {
        val store = Store()
        render(store)
        gone("your-car-field-make")
        compose.onNodeWithTag("your-car-model-other").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-field-make").performScrollTo().performTextInput("Kia")
        compose.onNodeWithTag("your-car-field-model").performScrollTo().performTextInput("Sportage")
        compose.onNodeWithTag("your-car-save").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Sportage", store.saved?.model)
    }

    @Test
    fun `the litres and the comparison name the figures as the driver's`() {
        val trip = TripSummary(tripId = id, vehicleScope = "v", startTime = t0, endTime = t0, fuelConsumptionLPer100Km = 7.2)
        render(Store(civic), trips = listOf(trip))
        compose.onNodeWithTag("your-car-litres").assertTextContains(
            str(R.string.analytics_car_litres_left, 24, str(dataStatusLabelRes(DataStatus.LIVE))),
        )
        compose.onNodeWithTag("your-car-compare").assertTextContains(str(R.string.analytics_car_compare, "7.2", "8"))
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/your_car_parked.png")
    }

    @Test
    fun `with no trip that measured fuel, the comparison says so and invents no figure`() {
        render(Store(civic), trips = listOf(TripSummary(tripId = id, vehicleScope = "v", startTime = t0, endTime = t0)))
        compose.onNodeWithTag("your-car-compare").assertTextContains(str(R.string.analytics_car_compare_no_trip))
    }

    @Test
    fun `no reference entered means no comparison at all`() {
        val trip = TripSummary(tripId = id, vehicleScope = "v", startTime = t0, endTime = t0, fuelConsumptionLPer100Km = 7.2)
        render(Store(civic.copy(referenceConsumptionLPer100Km = null)), trips = listOf(trip))
        gone("your-car-compare")
    }

    /** ACR-D4 scopes litres to OBD: a car that knows its own fuel is not restated from a typed tank size. */
    @Test
    fun `on the car's own data the fuel left points at its gauge, whatever tank size was typed`() {
        render(Store(civic), origin = VehicleDataOrigin.PLATFORM)
        compose.onNodeWithTag("your-car-litres").assertTextContains(str(R.string.analytics_car_litres_car_gauge))
    }

    /** Guardian: with no new value nothing recomposes, so only the clock can age the reading on an open screen. */
    @Test
    fun `a gauge that stops sending stops giving litres on an open screen`() {
        val metric = com.aurocopilot.domain.analytics.MetricDescriptor(
            id = com.aurocopilot.domain.analytics.MetricIds.FUEL_LEVEL, label = "Fuel", category = com.aurocopilot.domain.analytics.MetricCategory.ENERGY,
            dataType = com.aurocopilot.domain.analytics.MetricDataType.FLOAT, unit = "%", propertyId = "FUEL_LEVEL",
            source = com.aurocopilot.domain.analytics.MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
        )
        val state = FakeAnalyticsUiState(listOf(metric), mapOf(metric.id to fuel(50.0)), VehicleDataOrigin.OBD_ADAPTER)
        var now by androidx.compose.runtime.mutableStateOf(t0)
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    YourCarCard(VehicleProfileBook(Store(civic)) { id }, state, UxMode.PARKED, now = now)
                }
            }
        }
        compose.onNodeWithTag("your-car-litres").assertTextContains(
            str(R.string.analytics_car_litres_left, 24, str(dataStatusLabelRes(DataStatus.LIVE))),
        )
        now = t0.plusSeconds(6 * 60)
        compose.waitForIdle()
        compose.onNodeWithTag("your-car-litres").assertTextContains(str(R.string.analytics_car_litres_no_reading))
    }

    @Test
    fun `saving an unchanged form keeps the driver's figure exactly`() {
        val store = Store(civic.copy(fuelTankLitres = 47.25, referenceConsumptionLPer100Km = 5.96))
        render(store)
        compose.onNodeWithTag("your-car-tank").assertTextContains(str(R.string.analytics_car_tank, "47.25"))
        compose.onNodeWithTag("your-car-consumption").assertTextContains(str(R.string.analytics_car_consumption, "5.96"))
        compose.onNodeWithTag("your-car-save").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(47.25, store.saved?.fuelTankLitres)
        assertEquals(5.96, store.saved?.referenceConsumptionLPer100Km)
    }

    @Test
    fun `an unreadable file can still be deleted, and the problem then goes`() {
        val store = Store(problem = com.aurocopilot.domain.analytics.StoreProblem.UNREADABLE)
        render(store)
        compose.onNodeWithTag("your-car-problem").assertExists()
        compose.onNodeWithTag("your-car-delete").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-delete-confirm").performClick()
        compose.waitForIdle()
        gone("your-car-problem")
        gone("your-car-delete")
    }

    @Test
    fun `a failed delete says the details are still there, not that a save failed`() {
        val store = Store(civic).apply { failDelete = true }
        render(store)
        compose.onNodeWithTag("your-car-delete").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-delete-confirm").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("your-car-problem").assertTextContains(str(R.string.analytics_car_delete_failed, "IOException"))
        compose.onNodeWithTag("your-car-name").assertExists()
    }

    @Test
    fun `a refusal does not outlive the car it was about`() {
        render(Store(civic))
        compose.onNodeWithTag("your-car-field-tank").performScrollTo().performTextInput("9")
        compose.onNodeWithTag("your-car-save").performScrollTo().performClick()
        compose.waitForIdle()
        // A digit added to "47" is outside the bound whichever end it lands on: refused, and stated.
        compose.onNodeWithTag("your-car-form-error").assertExists()
        compose.onNodeWithTag("your-car-delete").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-delete-confirm").performClick()
        compose.waitForIdle()
        gone("your-car-form-error")
    }

    /** ADR-168: erasing asks first, and a car that starts to move takes the question away with the form. */
    @Test
    fun `an open question about deleting is gone once the car moves, and nothing was deleted`() {
        val store = Store(civic)
        val book = VehicleProfileBook(store) { id }
        var mode by androidx.compose.runtime.mutableStateOf<UxMode?>(UxMode.PARKED)
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                        YourCarContent(book, fuel(50.0), DataStatus.LIVE, VehicleDataOrigin.OBD_ADAPTER, emptyList(), mode)
                    }
                }
            }
        }
        compose.onNodeWithTag("your-car-delete").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-delete-confirm").assertExists()
        mode = UxMode.DRIVING
        compose.waitForIdle()
        gone("your-car-delete-confirm")
        mode = UxMode.PARKED
        compose.waitForIdle()
        gone("your-car-delete-confirm")
        assertEquals(civic, store.saved)
    }

    @Test
    fun `starting to move closes the form and keeps the saved car`() {
        var mode by androidx.compose.runtime.mutableStateOf<UxMode?>(UxMode.PARKED)
        val store = Store(civic)
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    YourCarContent(VehicleProfileBook(store) { id }, fuel(50.0), DataStatus.LIVE, VehicleDataOrigin.OBD_ADAPTER, emptyList(), mode)
                }
            }
        }
        compose.onNodeWithTag("your-car-save").assertExists()
        mode = UxMode.DRIVING
        compose.waitForIdle()
        gone("your-car-save")
        gone("your-car-delete")
        compose.onNodeWithTag("your-car-name").assertExists()
    }

    @Test
    fun `while driving with no tank it does not ask for one`() {
        render(Store(civic.copy(fuelTankLitres = null)), mode = UxMode.DRIVING)
        gone("your-car-litres")
    }

    /** The slot the shell uses: under the roster, inside the surface's own scroll, so Save stays reachable. */
    @Test
    fun `in its place on the Drivers surface the form can be scrolled to`() {
        val roster = com.aurocopilot.domain.analytics.DriverRosterBook(
            object : com.aurocopilot.domain.analytics.DriverRosterStore {
                override fun load() = com.aurocopilot.domain.analytics.RosterLoadResult(com.aurocopilot.domain.analytics.DriverRoster(), null)
                override fun save(roster: com.aurocopilot.domain.analytics.DriverRoster) = Unit
            },
        )
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    DriversSurface(roster, null, UxMode.PARKED, Modifier.fillMaxSize()) {
                        YourCarCard(VehicleProfileBook(Store(civic)) { id }, null, UxMode.PARKED, now = t0)
                    }
                }
            }
        }
        compose.onNodeWithTag(YOUR_CAR_TEST_TAG).assertExists()
        compose.onNodeWithTag("your-car-delete").performScrollTo().assertExists()
    }

    @Test
    fun `a stale gauge gives no litres, because it is not a current fact`() {
        render(Store(civic), status = DataStatus.STALE)
        compose.onNodeWithTag("your-car-litres").assertTextContains(str(R.string.analytics_car_litres_no_reading))
    }

    @Test
    fun `no tank size gives no litres, whatever the gauge says`() {
        render(Store(civic.copy(fuelTankLitres = null)))
        compose.onNodeWithTag("your-car-litres").assertTextContains(str(R.string.analytics_car_litres_no_tank))
    }

    @Test
    fun `while driving it is the car and the fuel left, with no form, no delete and no page of figures`() {
        render(Store(civic), mode = UxMode.DRIVING)
        compose.onNodeWithTag("your-car-name").assertExists()
        compose.onNodeWithTag("your-car-litres").assertExists()
        compose.onNodeWithTag("your-car-locked").assertExists()
        gone("your-car-tank")
        gone("your-car-consumption")
        gone("your-car-compare")
        gone("your-car-save")
        gone("your-car-delete")
        gone("your-car-field-tank")
        compose.onRoot().captureRoboImage("build/outputs/roborazzi/your_car_driving.png")
    }

    @Test
    fun `an absent driving mode locks like driving`() {
        render(Store(civic), mode = null)
        compose.onNodeWithTag("your-car-locked").assertExists()
        gone("your-car-save")
    }

    @Test
    fun `deleting removes the car from the store and the screen`() {
        val store = Store(civic)
        render(store)
        compose.onNodeWithTag("your-car-delete").performScrollTo().performClick()
        compose.onNodeWithTag("your-car-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(null, store.saved)
        compose.onNodeWithTag("your-car-none").assertExists()
    }

    /** The public card, through a real state: the gauge's own status decides, and "now" decides what is stale. */
    @Test
    fun `the card reads the fuel gauge and its origin from the analytics state`() {
        val metric = com.aurocopilot.domain.analytics.MetricDescriptor(
            id = com.aurocopilot.domain.analytics.MetricIds.FUEL_LEVEL, label = "Fuel", category = com.aurocopilot.domain.analytics.MetricCategory.ENERGY,
            dataType = com.aurocopilot.domain.analytics.MetricDataType.FLOAT, unit = "%", propertyId = "FUEL_LEVEL",
            source = com.aurocopilot.domain.analytics.MetricSource.VEHICLE, minSampleIntervalMs = 1_000, supportsSubscription = true,
        )
        val state = FakeAnalyticsUiState(
            listOf(metric),
            mapOf(metric.id to fuel(50.0)),
            com.aurocopilot.domain.analytics.VehicleDataOrigin.SIMULATED,
        )
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    YourCarCard(VehicleProfileBook(Store(civic)) { id }, state, UxMode.PARKED, now = t0)
                }
            }
        }
        compose.onNodeWithTag("your-car-litres").assertTextContains(
            str(R.string.analytics_car_litres_left, 24, str(dataStatusLabelRes(DataStatus.SIMULATED))),
        )
    }

    @Test
    fun `with no analytics bound there is no fuel figure, and the car still shows`() {
        compose.setContent {
            MaterialTheme(colorScheme = com.aurocopilot.ui.analytics.theme.auroColorScheme()) {
                androidx.compose.runtime.CompositionLocalProvider(LocalStoreDispatcher provides kotlinx.coroutines.Dispatchers.Unconfined) {
                    YourCarCard(VehicleProfileBook(Store(civic)) { id }, null, UxMode.PARKED, now = t0)
                }
            }
        }
        compose.onNodeWithTag("your-car-name").assertExists()
        compose.onNodeWithTag("your-car-litres").assertTextContains(str(R.string.analytics_car_litres_car_gauge))
    }

    @Test
    fun `the fuel rule, directly`() {
        val obd = VehicleDataOrigin.OBD_ADAPTER
        assertIs<FuelLeft.NoTank>(fuelLeftFor(null, fuel(50.0), DataStatus.LIVE, obd))
        assertIs<FuelLeft.NoTank>(fuelLeftFor(civic.copy(fuelTankLitres = null), fuel(50.0), DataStatus.LIVE, obd))
        assertEquals(FuelLeft.Litres(24, DataStatus.LIVE), fuelLeftFor(civic, fuel(50.0), DataStatus.LIVE, obd))
        assertEquals(FuelLeft.Litres(24, DataStatus.SIMULATED), fuelLeftFor(civic, fuel(50.0), DataStatus.SIMULATED, VehicleDataOrigin.SIMULATED))
        assertIs<FuelLeft.CarGauge>(fuelLeftFor(civic, fuel(50.0), DataStatus.LIVE, VehicleDataOrigin.PLATFORM))
        assertIs<FuelLeft.CarGauge>(fuelLeftFor(civic, fuel(50.0), DataStatus.CURRENT, null))
        for (status in listOf(DataStatus.STALE, DataStatus.WAITING, DataStatus.UNAVAILABLE, DataStatus.UNSUPPORTED)) {
            assertIs<FuelLeft.NoCurrentReading>(fuelLeftFor(civic, fuel(50.0), status, obd), status.name)
        }
        assertIs<FuelLeft.NoCurrentReading>(fuelLeftFor(civic, null, DataStatus.LIVE, obd))
        assertIs<FuelLeft.NoCurrentReading>(fuelLeftFor(civic, MetricValue.Unavailable("x", t0), DataStatus.LIVE, obd))
        assertIs<FuelLeft.NoCurrentReading>(fuelLeftFor(civic, fuel(140.0), DataStatus.LIVE, obd), "not a percentage")
    }

    @Test
    fun `a driver's figure reads as it was entered`() {
        assertEquals("47", figureText(47.0))
        assertEquals("8.5", figureText(8.5))
        assertEquals("47.25", figureText(47.25))
        assertEquals("5.96", figureText(5.96))
        assertEquals("100", figureText(100.0))
        assertEquals("7.2", measuredText(7.2))
        assertEquals("7.9", measuredText(7.85001))
    }
}
