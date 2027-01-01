package com.aurocopilot.ui.analytics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.analytics.BookIssue
import com.aurocopilot.domain.analytics.CatalogModel
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.TripSummary
import com.aurocopilot.domain.analytics.VehicleCatalog
import com.aurocopilot.domain.analytics.VehicleDataOrigin
import com.aurocopilot.domain.analytics.VehicleProfile
import com.aurocopilot.domain.analytics.VehicleProfileBook
import com.aurocopilot.domain.analytics.VehicleProfileDraft
import com.aurocopilot.domain.analytics.VehicleProfileRefusal
import com.aurocopilot.domain.analytics.fuelLitresLeft
import com.aurocopilot.domain.analytics.lastTripWithMeasuredConsumption
import com.aurocopilot.ui.analytics.theme.AuroShape
import com.aurocopilot.ui.analytics.theme.AuroSpacing
import com.aurocopilot.ui.drivingSurfaceLockFor
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val YOUR_CAR_TEST_TAG: String = "your-car"

fun vehicleProfileRefusalRes(reason: VehicleProfileRefusal): Int = when (reason) {
    VehicleProfileRefusal.NO_CAR_CHOSEN -> R.string.analytics_car_refused_no_car
    VehicleProfileRefusal.NAME_TOO_LONG -> R.string.analytics_car_refused_name
    VehicleProfileRefusal.YEAR_INVALID -> R.string.analytics_car_refused_year
    VehicleProfileRefusal.ENGINE_INVALID -> R.string.analytics_car_refused_engine
    VehicleProfileRefusal.TANK_INVALID -> R.string.analytics_car_refused_tank
    VehicleProfileRefusal.CONSUMPTION_INVALID -> R.string.analytics_car_refused_consumption
}

/**
 * A driver's figure exactly as entered: "45", not "45.0", and "47.25", not "47.3". The form is filled from this,
 * so a rounded figure would be saved back over what the driver typed.
 */
fun figureText(value: Double): String = value.toBigDecimal().stripTrailingZeros().toPlainString()

/** A figure the app measured: one decimal is what it can support. */
fun measuredText(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

/** What the card can say about the fuel left. Closed: each case is its own sentence. */
sealed interface FuelLeft {
    /**
     * The car knows its own fuel, in millilitres against its own capacity, so the driver's tank size must not
     * restate it: a mistyped tank would overstate the fuel just when it is low (ACR-D4 scopes litres to OBD).
     */
    data object CarGauge : FuelLeft

    /** No tank size entered. */
    data object NoTank : FuelLeft

    /** The gauge is missing, unavailable or out of date: no figure, and a stale one is not a current fact. */
    data object NoCurrentReading : FuelLeft

    data class Litres(val litres: Int, val status: DataStatus) : FuelLeft
}

/** A pure rule, so the card only draws it. Only a fresh reading gives a figure. */
fun fuelLeftFor(profile: VehicleProfile?, reading: MetricValue?, status: DataStatus, origin: VehicleDataOrigin?): FuelLeft {
    if (origin != VehicleDataOrigin.OBD_ADAPTER && origin != VehicleDataOrigin.SIMULATED) return FuelLeft.CarGauge
    if (profile?.fuelTankLitres == null) return FuelLeft.NoTank
    val fresh = status.hasValue() && status != DataStatus.STALE
    val percent = ((reading as? MetricValue.Success)?.value as? Value.NumberValue)?.v
    val litres = if (fresh && percent != null) profile.fuelLitresLeft(percent) else null
    return if (litres != null) FuelLeft.Litres(litres, status) else FuelLeft.NoCurrentReading
}

/**
 * ACR-D4 (ADR-128): the driver's car, on the Drivers surface. Reads ports only. Editing is parked-only by its
 * own lock, and an absent driving mode locks like driving. Every figure is labelled as the driver's.
 */
@Composable
fun YourCarCard(
    book: VehicleProfileBook,
    uiState: AnalyticsUiState?,
    drivingMode: UxMode?,
    modifier: Modifier = Modifier,
    /** Ticks, so a gauge that stops sending goes stale on an open screen (guardian F2's ruling). */
    now: Instant = rememberTickingNow(),
) {
    val metric = uiState?.availableMetrics?.any { it.id == MetricIds.FUEL_LEVEL } == true
    val readings = uiState?.latestReadings?.collectAsState()
    val trips = uiState?.recentTrips?.collectAsState()
    val reading = readings?.value?.get(MetricIds.FUEL_LEVEL)
    YourCarContent(
        book = book,
        fuelReading = reading,
        fuelStatus = dataStatusOf(metric, reading, uiState?.dataOrigin, now),
        fuelOrigin = uiState?.dataOrigin,
        trips = trips?.value.orEmpty(),
        drivingMode = drivingMode,
        modifier = modifier,
    )
}

@Composable
internal fun YourCarContent(
    book: VehicleProfileBook,
    fuelReading: MetricValue?,
    fuelStatus: DataStatus,
    fuelOrigin: VehicleDataOrigin?,
    trips: List<TripSummary>,
    drivingMode: UxMode?,
    modifier: Modifier = Modifier,
) {
    val profile by book.profile.collectAsState()
    val issue by book.issue.collectAsState()
    val formAllowed = drivingSurfaceLockFor(drivingMode ?: UxMode.UNKNOWN).textInput
    val scope = rememberCoroutineScope()
    val io = LocalStoreDispatcher.current

    FeatureCard(modifier.testTag(YOUR_CAR_TEST_TAG)) {
        Line(stringResource(R.string.analytics_car_title), strong = true)
        issue?.let {
            ProblemLine(bookIssueText(it, R.string.analytics_car_problem, R.string.analytics_car_save_failed, R.string.analytics_car_delete_failed), "your-car-problem")
        }
        // Moving, or with the mode unknown: the car and the fuel left, not a page of figures to read.
        if (formAllowed) Line(stringResource(R.string.analytics_car_intro), muted = true)
        CarDetails(profile, fuelLeftFor(profile, fuelReading, fuelStatus, fuelOrigin), lastTripWithMeasuredConsumption(trips), full = formAllowed)
        if (formAllowed) {
            CarForm(profile) { draft -> withContext(io) { book.save(draft) } }
            // An unreadable file holds no car to show, and the driver can still have it removed.
            if (profile != null || issue is BookIssue.Load) {
                AskFirstButton(
                    action = stringResource(R.string.analytics_car_delete),
                    title = stringResource(R.string.analytics_car_delete_title),
                    text = stringResource(R.string.analytics_car_delete_text),
                    tag = "your-car-delete",
                ) { scope.launchConfirmed { withContext(io) { book.delete() } } }
            }
        } else {
            Line(stringResource(R.string.analytics_car_form_locked), Modifier.testTag("your-car-locked"), muted = true)
        }
    }
}

@Composable
private fun CarDetails(profile: VehicleProfile?, fuel: FuelLeft, lastMeasured: TripSummary?, full: Boolean) {
    if (profile == null) {
        Line(stringResource(R.string.analytics_car_none), Modifier.testTag("your-car-none"))
        return
    }
    Line("${profile.make} ${profile.model}", Modifier.testTag("your-car-name"), strong = true)
    val reference = profile.referenceConsumptionLPer100Km
    if (full) {
        profile.modelYear?.let { Line(stringResource(R.string.analytics_car_year, it)) }
        profile.engineCc?.let { Line(stringResource(R.string.analytics_car_engine, it)) }
        Line(
            profile.fuelTankLitres?.let { stringResource(R.string.analytics_car_tank, figureText(it)) }
                ?: stringResource(R.string.analytics_car_tank_not_set),
            Modifier.testTag("your-car-tank"),
        )
        Line(
            reference?.let { stringResource(R.string.analytics_car_consumption, figureText(it)) }
                ?: stringResource(R.string.analytics_car_consumption_not_set),
            Modifier.testTag("your-car-consumption"),
        )
    }
    // "Enter your tank size" is an action a moving driver cannot take, so it waits until parked.
    if (full || fuel !is FuelLeft.NoTank) {
        Line(
            when (fuel) {
                FuelLeft.CarGauge -> stringResource(R.string.analytics_car_litres_car_gauge)
                FuelLeft.NoTank -> stringResource(R.string.analytics_car_litres_no_tank)
                FuelLeft.NoCurrentReading -> stringResource(R.string.analytics_car_litres_no_reading)
                is FuelLeft.Litres -> stringResource(R.string.analytics_car_litres_left, fuel.litres, stringResource(dataStatusLabelRes(fuel.status)))
            },
            Modifier.testTag("your-car-litres"),
        )
    }
    if (full && reference != null) {
        val measured = lastMeasured?.fuelConsumptionLPer100Km
        Line(
            if (measured != null) {
                stringResource(R.string.analytics_car_compare, measuredText(measured), figureText(reference))
            } else {
                stringResource(R.string.analytics_car_compare_no_trip)
            },
            Modifier.testTag("your-car-compare"),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CarForm(profile: VehicleProfile?, onSave: suspend (VehicleProfileDraft) -> VehicleProfileRefusal?) {
    val scope = rememberCoroutineScope()
    val saved = remember(profile) { profile?.let { p -> VehicleCatalog.MODELS.firstOrNull { it.make == p.make && it.model == p.model } } }
    var chosenIndex by rememberSaveable(profile) { mutableIntStateOf(saved?.let(VehicleCatalog.MODELS::indexOf) ?: -1) }
    var otherChosen by rememberSaveable(profile) { mutableStateOf(profile != null && saved == null) }
    var otherMake by rememberSaveable(profile) { mutableStateOf(if (saved == null) profile?.make.orEmpty() else "") }
    var otherModel by rememberSaveable(profile) { mutableStateOf(if (saved == null) profile?.model.orEmpty() else "") }
    var year by rememberSaveable(profile) { mutableStateOf(profile?.modelYear?.toString().orEmpty()) }
    var engine by rememberSaveable(profile) { mutableStateOf(profile?.engineCc?.toString().orEmpty()) }
    var tank by rememberSaveable(profile) { mutableStateOf(profile?.fuelTankLitres?.let(::figureText).orEmpty()) }
    var consumption by rememberSaveable(profile) { mutableStateOf(profile?.referenceConsumptionLPer100Km?.let(::figureText).orEmpty()) }
    var refusal by rememberSaveable(profile) { mutableStateOf<VehicleProfileRefusal?>(null) }
    val chosen: CatalogModel? = VehicleCatalog.MODELS.getOrNull(chosenIndex)

    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(AuroSpacing.S), verticalArrangement = Arrangement.spacedBy(AuroSpacing.S)) {
        VehicleCatalog.MODELS.forEachIndexed { index, option ->
            ChoiceChip(
                selected = chosenIndex == index,
                onClick = { chosenIndex = index; otherChosen = false },
                label = { Text("${option.make} ${option.model}") },
                modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("your-car-model-$index"),
            )
        }
        ChoiceChip(
            selected = otherChosen,
            onClick = { chosenIndex = -1; otherChosen = true },
            label = { Text(stringResource(R.string.analytics_car_other)) },
            modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("your-car-model-other"),
        )
    }
    if (otherChosen) {
        CarField(otherMake, R.string.analytics_car_field_make, "your-car-field-make") { otherMake = it }
        CarField(otherModel, R.string.analytics_car_field_model, "your-car-field-model") { otherModel = it }
    }
    CarField(year, R.string.analytics_car_field_year, "your-car-field-year", KeyboardType.Number) { year = it }
    CarField(engine, R.string.analytics_car_field_engine, "your-car-field-engine", KeyboardType.Number) { engine = it }
    CarField(tank, R.string.analytics_car_field_tank, "your-car-field-tank", KeyboardType.Decimal) { tank = it }
    CarField(consumption, R.string.analytics_car_field_consumption, "your-car-field-consumption", KeyboardType.Decimal) { consumption = it }
    refusal?.let { ProblemLine(stringResource(vehicleProfileRefusalRes(it)), "your-car-form-error") }
    Button(
        onClick = {
            scope.launch {
                refusal = onSave(VehicleProfileDraft(chosen, otherMake, otherModel, year, engine, tank, consumption))
            }
        },
        modifier = Modifier.heightIn(min = AuroShape.MinTouchTarget).testTag("your-car-save"),
    ) { Text(stringResource(R.string.analytics_car_save)) }
}

@Composable
private fun CarField(
    value: String,
    labelRes: Int,
    tag: String,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(labelRes)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}
