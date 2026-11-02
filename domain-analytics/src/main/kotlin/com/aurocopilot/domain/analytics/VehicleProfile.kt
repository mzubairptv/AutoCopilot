package com.aurocopilot.domain.analytics

import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.requireSchemaVersion
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * ACR-D4 (ADR-128): the driver's own car, as the driver described it.
 *
 * Honesty rules this file encodes:
 *  - every figure is the driver's entry. The project has no verified source for any car's figures,
 *    which differ by generation, engine and market, so [VehicleCatalog] holds names and nothing else;
 *  - a figure not entered stays null. It is never defaulted, and nothing is derived from it;
 *  - the bounds only catch a typing slip. They do not say a figure is right for the car.
 *
 * It is driver data and not an authorization: nothing here reaches the policy engine or the tool catalog.
 */
data class VehicleProfile(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val profileId: UUID,
    val make: String,
    val model: String,
    val modelYear: Int? = null,
    val engineCc: Int? = null,
    val fuelTankLitres: Double? = null,
    val referenceConsumptionLPer100Km: Double? = null,
) {
    init {
        requireSchemaVersion(schemaVersion)
        require(make.isNotBlank() && make.length <= MAX_NAME_LENGTH) { "make must be 1..$MAX_NAME_LENGTH characters" }
        require(model.isNotBlank() && model.length <= MAX_NAME_LENGTH) { "model must be 1..$MAX_NAME_LENGTH characters" }
        require(modelYear == null || modelYear in YEAR_RANGE) { "modelYear out of range: $modelYear" }
        require(engineCc == null || engineCc in ENGINE_CC_RANGE) { "engineCc out of range: $engineCc" }
        require(fuelTankLitres == null || fuelTankLitres in TANK_LITRES_RANGE) { "fuelTankLitres out of range: $fuelTankLitres" }
        require(referenceConsumptionLPer100Km == null || referenceConsumptionLPer100Km in CONSUMPTION_RANGE) {
            "referenceConsumptionLPer100Km out of range: $referenceConsumptionLPer100Km"
        }
    }

    companion object {
        const val MAX_NAME_LENGTH: Int = 40
        val YEAR_RANGE: IntRange = 1950..2100
        val ENGINE_CC_RANGE: IntRange = 50..10_000
        val TANK_LITRES_RANGE: ClosedFloatingPointRange<Double> = 5.0..250.0
        val CONSUMPTION_RANGE: ClosedFloatingPointRange<Double> = 1.0..60.0
    }
}

/** A name on the shipped list. It deliberately has no figure fields: a figure here would need a cited source. */
data class CatalogModel(val make: String, val model: String)

/** The cars the form lists first (the owner's list, ACR-D4). Anything else is typed in under "Other". */
object VehicleCatalog {
    val MODELS: List<CatalogModel> = listOf(
        CatalogModel("Honda", "Civic"),
        CatalogModel("Honda", "City"),
        CatalogModel("Toyota", "Corolla"),
        CatalogModel("Toyota", "Yaris"),
        CatalogModel("Suzuki", "Alto"),
        CatalogModel("Suzuki", "Cultus"),
        CatalogModel("Suzuki", "Swift"),
    )
}

/** Why a form was refused — closed, so the surface can state it in either language. */
enum class VehicleProfileRefusal { NO_CAR_CHOSEN, NAME_TOO_LONG, YEAR_INVALID, ENGINE_INVALID, TANK_INVALID, CONSUMPTION_INVALID }

/** What the form holds: the catalog choice (null = "Other") and the text of each field as typed. */
data class VehicleProfileDraft(
    val catalogModel: CatalogModel? = null,
    val otherMake: String = "",
    val otherModel: String = "",
    val year: String = "",
    val engineCc: String = "",
    val tankLitres: String = "",
    val consumption: String = "",
)

sealed interface VehicleProfileEdit {
    data class Applied(val profile: VehicleProfile) : VehicleProfileEdit
    data class Refused(val reason: VehicleProfileRefusal) : VehicleProfileEdit
}

/** The draft as a profile, or the first thing wrong with it. A blank field is "not set", never a default. */
fun VehicleProfileDraft.toProfile(id: UUID): VehicleProfileEdit {
    fun refused(reason: VehicleProfileRefusal) = VehicleProfileEdit.Refused(reason)
    val make = catalogModel?.make ?: otherMake.trim()
    val model = catalogModel?.model ?: otherModel.trim()
    if (make.isEmpty() || model.isEmpty()) return refused(VehicleProfileRefusal.NO_CAR_CHOSEN)
    if (make.length > VehicleProfile.MAX_NAME_LENGTH || model.length > VehicleProfile.MAX_NAME_LENGTH) {
        return refused(VehicleProfileRefusal.NAME_TOO_LONG)
    }
    val yearValue = when (val r = parseWhole(year, VehicleProfile.YEAR_RANGE)) {
        Parsed.Invalid -> return refused(VehicleProfileRefusal.YEAR_INVALID)
        is Parsed.Value -> r.value?.toInt()
    }
    val engineValue = when (val r = parseWhole(engineCc, VehicleProfile.ENGINE_CC_RANGE)) {
        Parsed.Invalid -> return refused(VehicleProfileRefusal.ENGINE_INVALID)
        is Parsed.Value -> r.value?.toInt()
    }
    val tankValue = when (val r = parseFigure(tankLitres, VehicleProfile.TANK_LITRES_RANGE)) {
        Parsed.Invalid -> return refused(VehicleProfileRefusal.TANK_INVALID)
        is Parsed.Value -> r.value
    }
    val consumptionValue = when (val r = parseFigure(consumption, VehicleProfile.CONSUMPTION_RANGE)) {
        Parsed.Invalid -> return refused(VehicleProfileRefusal.CONSUMPTION_INVALID)
        is Parsed.Value -> r.value
    }
    return VehicleProfileEdit.Applied(
        VehicleProfile(
            profileId = id,
            make = make,
            model = model,
            modelYear = yearValue,
            engineCc = engineValue,
            fuelTankLitres = tankValue,
            referenceConsumptionLPer100Km = consumptionValue,
        ),
    )
}

private sealed interface Parsed {
    data object Invalid : Parsed
    data class Value(val value: Double?) : Parsed
}

private fun parseWhole(text: String, range: IntRange): Parsed {
    val figure = parseFigure(text, range.first.toDouble()..range.last.toDouble())
    return if (figure is Parsed.Value && figure.value != null && figure.value != Math.floor(figure.value)) Parsed.Invalid else figure
}

/** Blank is "not set". Digits of any script read by value (an Urdu keyboard types ۴۵), and one decimal point. */
private fun parseFigure(text: String, range: ClosedFloatingPointRange<Double>): Parsed {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return Parsed.Value(null)
    val ascii = StringBuilder()
    for (c in trimmed) {
        when {
            c == '.' || c == '٫' -> ascii.append('.')
            Character.digit(c, 10) >= 0 -> ascii.append(Character.digit(c, 10))
            else -> return Parsed.Invalid
        }
    }
    val value = ascii.toString().toDoubleOrNull() ?: return Parsed.Invalid
    return if (value in range) Parsed.Value(value) else Parsed.Invalid
}

/**
 * Litres in the tank, from the gauge and the tank size the driver entered. Null when no tank is set or the
 * percentage is not one. Whole litres only: the gauge cannot support more, and the tank size is the driver's.
 */
fun VehicleProfile?.fuelLitresLeft(fuelPercent: Double): Int? {
    val tank = this?.fuelTankLitres ?: return null
    if (fuelPercent !in 0.0..100.0) return null
    return (tank * fuelPercent / 100.0).roundToInt()
}

/** The newest completed trip that measured its fuel use. Null when none did; never an estimate. */
fun lastTripWithMeasuredConsumption(trips: List<TripSummary>): TripSummary? =
    trips.firstOrNull { it.endTime != null && it.fuelConsumptionLPer100Km != null }

/** A load that may have lost the file; the store convention. */
data class VehicleProfileLoadResult(
    val profile: VehicleProfile?,
    val problem: String?,
    val kind: StoreProblem? = problem?.let { StoreProblem.UNREADABLE },
)

/** Persistence port for the profile (one sealed local file; see `JsonVehicleProfileStore`). */
interface VehicleProfileStore {
    fun load(): VehicleProfileLoadResult
    fun save(profile: VehicleProfile)

    /** Removes the profile and every copy from the device. The live file goes last. */
    fun delete()
}

/** The profile's single writer: saved before published, failures by exception class name only (ADR-089). */
class VehicleProfileBook(
    private val store: VehicleProfileStore,
    private val idGenerator: () -> UUID = { UUID.randomUUID() },
) {
    private val lock = Any()
    private var loadIssue: BookIssue?
    private val _profile: MutableStateFlow<VehicleProfile?>
    private val _issue: MutableStateFlow<BookIssue?>

    init {
        val loaded = store.load()
        loadIssue = loaded.kind?.let { BookIssue.Load(it) }
        _profile = MutableStateFlow(loaded.profile)
        _issue = MutableStateFlow(loadIssue)
    }

    val profile: StateFlow<VehicleProfile?> get() = _profile
    val issue: StateFlow<BookIssue?> get() = _issue

    /** Null when applied (or when the save failed — see [issue]); otherwise the stated refusal. */
    fun save(draft: VehicleProfileDraft): VehicleProfileRefusal? = synchronized(lock) {
        when (val edit = draft.toProfile(_profile.value?.profileId ?: idGenerator())) {
            is VehicleProfileEdit.Refused -> edit.reason
            is VehicleProfileEdit.Applied -> {
                try {
                    store.save(edit.profile)
                    _profile.value = edit.profile
                    _issue.value = loadIssue
                } catch (e: Exception) {
                    _issue.value = BookIssue.SaveFailed(e.javaClass.simpleName)
                }
                null
            }
        }
    }

    /**
     * Deletes the file too, so a read problem about it stops being stated. A failed delete keeps what is shown:
     * the store removes the live file last, so what is shown is still what the file holds.
     */
    fun delete(): Unit = synchronized(lock) {
        try {
            store.delete()
            _profile.value = null
            loadIssue = null
            _issue.value = null
        } catch (e: Exception) {
            _issue.value = BookIssue.DeleteFailed(e.javaClass.simpleName)
        }
    }
}
