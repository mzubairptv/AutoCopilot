package com.aurocopilot.vehicleintegration.analytics

import com.aurocopilot.domain.CapabilityDataType
import com.aurocopilot.domain.CURRENT_SCHEMA_VERSION
import com.aurocopilot.domain.ErrorLayer
import com.aurocopilot.domain.ErrorType
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.domain.VehicleAdapterException
import com.aurocopilot.domain.Value
import com.aurocopilot.domain.VehicleCapability
import com.aurocopilot.domain.VehicleError
import com.aurocopilot.domain.analytics.MetricCategory
import com.aurocopilot.domain.analytics.MetricDataType
import com.aurocopilot.domain.analytics.MetricDescriptor
import com.aurocopilot.domain.analytics.MetricIds
import com.aurocopilot.domain.analytics.MetricSource
import com.aurocopilot.domain.analytics.MetricValue
import com.aurocopilot.domain.analytics.VehicleDataProvider
import com.aurocopilot.domain.analytics.matches
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * One conceptual metric bound to the VehicleAdapter capability that serves it. The binding
 * table is DATA, not architecture: a vehicle (or a test fixture) that exposes a capability
 * under the bound id makes the metric appear through discovery; one that does not gets no
 * descriptor and no card. [unit] is the unit the source delivers (SI where the source is
 * SI: AAOS `PERF_VEHICLE_SPEED` is m/s) — display conversion is the presentation layer's
 * job and never mutates stored values.
 */
data class MetricBinding(
    val metricId: String,
    val capabilityId: String,
    val label: String,
    val category: MetricCategory,
    val unit: String?,
    /** Documentation-only conceptual OBD-II mapping — no OBD-II transport exists. */
    val conceptualObd2Pid: String? = null,
    val minSampleIntervalMs: Long = 1_000,
    /**
     * ADR-094: when the source delivers [percentWhenSourceUnit] (an amount, e.g. mL of fuel or
     * Wh of charge) and this binding states a percentage, the value is the vehicle's OWN reading
     * over the vehicle's OWN capacity [percentOfCapabilityId] × 100. Both are vehicle figures, so
     * nothing is estimated; without a usable capacity the reading is unavailable, never guessed.
     */
    val percentOfCapabilityId: String? = null,
    val percentWhenSourceUnit: String? = null,
)

/**
 * The default conceptual metric set, framed the way OBD-II frames these signals while the
 * SOURCE is the AAOS vehicle layer. Only metrics whose capability is discovered become
 * descriptors — the table states what the platform knows how to read, not what a given
 * vehicle has.
 */
object MetricBindings {

    val DEFAULT: List<MetricBinding> = listOf(
        MetricBinding(
            metricId = MetricIds.VEHICLE_SPEED,
            capabilityId = MetricIds.VEHICLE_SPEED,
            label = "Vehicle speed",
            category = MetricCategory.POWERTRAIN,
            unit = "m/s",
            conceptualObd2Pid = "010D",
            minSampleIntervalMs = 200,
        ),
        MetricBinding(
            metricId = MetricIds.ENGINE_RPM,
            capabilityId = MetricIds.ENGINE_RPM,
            label = "Engine speed",
            category = MetricCategory.POWERTRAIN,
            unit = "rpm",
            conceptualObd2Pid = "010C",
        ),
        MetricBinding(
            metricId = MetricIds.COOLANT_TEMP,
            capabilityId = MetricIds.COOLANT_TEMP,
            label = "Engine coolant temperature",
            category = MetricCategory.POWERTRAIN,
            unit = "°C",
            conceptualObd2Pid = "0105",
        ),
        MetricBinding(
            metricId = MetricIds.ENGINE_LOAD,
            capabilityId = MetricIds.ENGINE_LOAD,
            label = "Calculated engine load",
            category = MetricCategory.POWERTRAIN,
            unit = "%",
            conceptualObd2Pid = "0104",
        ),
        MetricBinding(
            metricId = MetricIds.THROTTLE_POSITION,
            capabilityId = MetricIds.THROTTLE_POSITION,
            label = "Throttle position",
            category = MetricCategory.POWERTRAIN,
            unit = "%",
            conceptualObd2Pid = "0111",
        ),
        MetricBinding(
            metricId = MetricIds.FUEL_LEVEL,
            capabilityId = MetricIds.FUEL_LEVEL,
            label = "Fuel level",
            category = MetricCategory.ENERGY,
            unit = "%",
            conceptualObd2Pid = "012F",
            // AAOS FUEL_LEVEL is millilitres; the simulator publishes a percentage directly.
            percentOfCapabilityId = "INFO_FUEL_CAPACITY",
            percentWhenSourceUnit = "mL",
        ),
        MetricBinding(
            metricId = MetricIds.FUEL_LEVEL_LOW,
            capabilityId = MetricIds.FUEL_LEVEL_LOW,
            label = "Low-fuel warning",
            category = MetricCategory.ENERGY,
            unit = null,
        ),
        // Fuel/range/oil rung: the vehicle's OWN range figure (metres) and oil-level classification
        // (a code), and an instantaneous fuel-use signal for sources that publish one.
        MetricBinding(
            metricId = MetricIds.RANGE_REMAINING,
            capabilityId = MetricIds.RANGE_REMAINING,
            label = "Range remaining",
            category = MetricCategory.ENERGY,
            unit = "m",
        ),
        MetricBinding(
            metricId = MetricIds.ENGINE_OIL_LEVEL,
            capabilityId = MetricIds.ENGINE_OIL_LEVEL,
            label = "Engine oil level",
            category = MetricCategory.POWERTRAIN,
            unit = "code",
        ),
        MetricBinding(
            metricId = MetricIds.ENGINE_FUEL_RATE,
            capabilityId = MetricIds.ENGINE_FUEL_RATE,
            label = "Fuel use rate",
            category = MetricCategory.ENERGY,
            unit = "L/h",
        ),
        // ACR-D2 (ADR-119): the OBD-II signals the live adapter decodes when the car reports them.
        MetricBinding(
            metricId = MetricIds.SHORT_FUEL_TRIM_B1,
            capabilityId = MetricIds.SHORT_FUEL_TRIM_B1,
            label = "Short-term fuel trim, bank 1",
            category = MetricCategory.POWERTRAIN,
            unit = "%",
            conceptualObd2Pid = "0106",
        ),
        MetricBinding(
            metricId = MetricIds.LONG_FUEL_TRIM_B1,
            capabilityId = MetricIds.LONG_FUEL_TRIM_B1,
            label = "Long-term fuel trim, bank 1",
            category = MetricCategory.POWERTRAIN,
            unit = "%",
            conceptualObd2Pid = "0107",
        ),
        MetricBinding(
            metricId = MetricIds.SHORT_FUEL_TRIM_B2,
            capabilityId = MetricIds.SHORT_FUEL_TRIM_B2,
            label = "Short-term fuel trim, bank 2",
            category = MetricCategory.POWERTRAIN,
            unit = "%",
            conceptualObd2Pid = "0108",
        ),
        MetricBinding(
            metricId = MetricIds.LONG_FUEL_TRIM_B2,
            capabilityId = MetricIds.LONG_FUEL_TRIM_B2,
            label = "Long-term fuel trim, bank 2",
            category = MetricCategory.POWERTRAIN,
            unit = "%",
            conceptualObd2Pid = "0109",
        ),
        MetricBinding(
            metricId = MetricIds.INTAKE_MANIFOLD_PRESSURE,
            capabilityId = MetricIds.INTAKE_MANIFOLD_PRESSURE,
            label = "Intake manifold pressure",
            category = MetricCategory.POWERTRAIN,
            unit = "kPa",
            conceptualObd2Pid = "010B",
        ),
        MetricBinding(
            metricId = MetricIds.TIMING_ADVANCE,
            capabilityId = MetricIds.TIMING_ADVANCE,
            label = "Timing advance",
            category = MetricCategory.POWERTRAIN,
            unit = "°",
            conceptualObd2Pid = "010E",
        ),
        MetricBinding(
            metricId = MetricIds.INTAKE_AIR_TEMP,
            capabilityId = MetricIds.INTAKE_AIR_TEMP,
            label = "Intake air temperature",
            category = MetricCategory.POWERTRAIN,
            unit = "°C",
            conceptualObd2Pid = "010F",
        ),
        MetricBinding(
            metricId = MetricIds.MAF_AIR_FLOW,
            capabilityId = MetricIds.MAF_AIR_FLOW,
            label = "Mass air flow",
            category = MetricCategory.POWERTRAIN,
            unit = "g/s",
            conceptualObd2Pid = "0110",
        ),
        MetricBinding(
            metricId = MetricIds.RUN_TIME_SINCE_START,
            capabilityId = MetricIds.RUN_TIME_SINCE_START,
            label = "Run time since engine start",
            category = MetricCategory.POWERTRAIN,
            unit = "s",
            conceptualObd2Pid = "011F",
        ),
        MetricBinding(
            metricId = MetricIds.DISTANCE_WITH_MIL_ON,
            capabilityId = MetricIds.DISTANCE_WITH_MIL_ON,
            label = "Distance with the check-engine light on",
            category = MetricCategory.POWERTRAIN,
            unit = "km",
            conceptualObd2Pid = "0121",
        ),
        MetricBinding(
            metricId = MetricIds.BAROMETRIC_PRESSURE,
            capabilityId = MetricIds.BAROMETRIC_PRESSURE,
            label = "Barometric pressure",
            category = MetricCategory.ENVIRONMENT,
            unit = "kPa",
            conceptualObd2Pid = "0133",
        ),
        MetricBinding(
            metricId = MetricIds.CONTROL_MODULE_VOLTAGE,
            capabilityId = MetricIds.CONTROL_MODULE_VOLTAGE,
            label = "Control module voltage",
            category = MetricCategory.ENERGY,
            unit = "V",
            conceptualObd2Pid = "0142",
        ),
        MetricBinding(
            metricId = MetricIds.ENGINE_OIL_TEMP,
            capabilityId = MetricIds.ENGINE_OIL_TEMP,
            label = "Engine oil temperature",
            category = MetricCategory.POWERTRAIN,
            unit = "°C",
            conceptualObd2Pid = "015C",
        ),
        MetricBinding(
            metricId = MetricIds.ADAPTER_SUPPLY_VOLTAGE,
            capabilityId = MetricIds.ADAPTER_SUPPLY_VOLTAGE,
            label = "Battery voltage at the OBD port (measured by the adapter)",
            category = MetricCategory.ENERGY,
            unit = "V",
        ),
        MetricBinding(
            metricId = MetricIds.ODOMETER,
            capabilityId = MetricIds.ODOMETER,
            label = "Odometer",
            category = MetricCategory.CHASSIS,
            unit = "km",
            conceptualObd2Pid = "01A6",
        ),
        // Gear and ignition are ENUM-CODED signals: the VHAL delivers an integer code and
        // this table deliberately says so (`unit = "code"`) instead of naming a gear here.
        // A code that the presentation layer does not recognise stays unrecognised — the
        // closed-enum rule (spec §0) is enforced where the name is chosen, not by coercion
        // at the boundary.
        MetricBinding(
            metricId = MetricIds.GEAR_SELECTION,
            capabilityId = MetricIds.GEAR_SELECTION,
            label = "Selected gear",
            category = MetricCategory.CHASSIS,
            unit = "code",
        ),
        MetricBinding(
            metricId = MetricIds.IGNITION_STATE,
            capabilityId = MetricIds.IGNITION_STATE,
            label = "Ignition state",
            category = MetricCategory.CHASSIS,
            unit = "code",
        ),
        MetricBinding(
            metricId = MetricIds.AMBIENT_TEMP,
            capabilityId = MetricIds.AMBIENT_TEMP,
            label = "Ambient temperature",
            category = MetricCategory.ENVIRONMENT,
            unit = "°C",
        ),
        MetricBinding(
            metricId = MetricIds.HVAC_TEMPERATURE,
            capabilityId = MetricIds.HVAC_TEMPERATURE,
            label = "Cabin temperature",
            category = MetricCategory.HVAC,
            unit = "°C",
        ),
        MetricBinding(
            metricId = MetricIds.HVAC_POWER,
            capabilityId = MetricIds.HVAC_POWER,
            label = "Climate power",
            category = MetricCategory.HVAC,
            unit = null,
        ),
        MetricBinding(
            metricId = MetricIds.HVAC_FAN_SPEED,
            capabilityId = MetricIds.HVAC_FAN_SPEED,
            label = "Fan speed",
            category = MetricCategory.HVAC,
            unit = "level",
        ),
        MetricBinding(
            metricId = MetricIds.AUDIO_VOLUME,
            capabilityId = MetricIds.AUDIO_VOLUME,
            label = "Audio volume",
            category = MetricCategory.AUDIO,
            unit = "%",
        ),
        // EV telemetry rung 3 (ADR-085): the four vehicle-backed EV signals. Like every
        // binding above, these state what the platform knows how to READ, not what a given
        // vehicle HAS — a binding whose capability is absent from discovery emits no
        // descriptor, so on the emulator/mock rung all four ship absent, not defaulted.
        // AOSP: EV_BATTERY_LEVEL (Wh) · EV_CHARGE_PORT_CONNECTED (bool) ·
        // INFO_EV_BATTERY_CAPACITY (Wh) · EV_BATTERY_INSTANTANEOUS_CHARGE_RATE (mW).
        // ADR-094: the level was stated as "%" while the vehicle delivers Wh, and two bindings
        // named capability ids the catalog does not have (they could never be discovered).
        // No conceptual OBD-II mapping exists for any of them.
        MetricBinding(
            metricId = MetricIds.EV_BATTERY_LEVEL,
            capabilityId = MetricIds.EV_BATTERY_LEVEL,
            label = "Battery level",
            category = MetricCategory.ENERGY,
            unit = "%",
            percentOfCapabilityId = "INFO_EV_BATTERY_CAPACITY",
            percentWhenSourceUnit = "Wh",
        ),
        MetricBinding(
            metricId = MetricIds.EV_CHARGE_PORT_CONNECTED,
            capabilityId = MetricIds.EV_CHARGE_PORT_CONNECTED,
            label = "Charge port",
            category = MetricCategory.ENERGY,
            unit = null,
        ),
        MetricBinding(
            metricId = MetricIds.EV_BATTERY_CAPACITY,
            capabilityId = "INFO_EV_BATTERY_CAPACITY",
            label = "Battery capacity",
            category = MetricCategory.ENERGY,
            unit = "Wh",
        ),
        MetricBinding(
            metricId = MetricIds.EV_INSTANTANEOUS_CHARGE_RATE,
            capabilityId = "EV_BATTERY_INSTANTANEOUS_CHARGE_RATE",
            label = "Charge rate",
            category = MetricCategory.ENERGY,
            unit = "mW",
        ),
    )
}

/**
 * [VehicleDataProvider] over whichever [VehicleAdapter] rung is active (mock on the JVM
 * rung, CarService-backed on the AAOS rung). Discovery is the intersection of the binding
 * table and the adapter's discovered capabilities — the adapter remains the single source
 * of capability truth (freeze principle 2), and this class adds no second table of what
 * "exists".
 *
 * Fail-closed mapping into the pinned §6 taxonomy: unknown/absent metric and unreadable
 * capability -> CAPABILITY_ERROR; failed reads carry the adapter's own [VehicleError]; a
 * value whose type contradicts the descriptor -> VALIDATION_ERROR. Nothing is coerced and
 * no default value is ever substituted.
 */
class AdapterVehicleDataProvider(
    private val adapter: VehicleAdapter,
    private val bindings: List<MetricBinding> = MetricBindings.DEFAULT,
    private val clock: () -> Instant = { Instant.now() },
) : VehicleDataProvider {

    override val providerId: String = "aaos-vehicle-adapter"

    private val bindingsByMetricId: Map<String, MetricBinding> = bindings.associateBy { it.metricId }

    /** Fresh discovery per call: the adapter stays the single source of capability truth. */
    private fun capabilitiesById(): Map<String, VehicleCapability> =
        adapter.getCapabilities().associateBy { it.id }

    override fun getAvailableMetrics(): List<MetricDescriptor> {
        val capabilities = capabilitiesById()
        return bindings.mapNotNull { binding ->
            val capability = capabilities[binding.capabilityId] ?: return@mapNotNull null
            if (!capability.supported || !capability.readable) return@mapNotNull null
            if (sourceForm(binding, capability, capabilities) == SourceForm.UNUSABLE) return@mapNotNull null
            descriptorFor(binding, capability)
        }
    }

    override fun readMetric(metricId: String): MetricValue {
        val binding = bindingsByMetricId[metricId]
            ?: return failure(
                ErrorType.CAPABILITY_ERROR,
                "readMetric: unknown metric '$metricId' — it is not in the analytics metric table",
            )
        val capability = capabilitiesById()[binding.capabilityId]
            ?: return failure(
                ErrorType.CAPABILITY_ERROR,
                "readMetric: '$metricId' is not exposed by this vehicle",
            )
        if (!capability.supported || !capability.readable) {
            return failure(
                ErrorType.CAPABILITY_ERROR,
                "readMetric: capability '${capability.id}' is not readable on this vehicle",
            )
        }
        val form = sourceForm(binding, capability, capabilitiesById())
        if (form == SourceForm.UNUSABLE) {
            return failure(
                ErrorType.CAPABILITY_ERROR,
                "readMetric: '$metricId' is delivered in '${capability.unit}', which this metric cannot state",
            )
        }
        val descriptor = descriptorFor(binding, capability)
        return try {
            val value = adapter.getProperty(capability.id)
            if (!value.matches(descriptor.dataType)) {
                failure(
                    ErrorType.VALIDATION_ERROR,
                    "readMetric: '$metricId' returned ${value::class.simpleName}, expected " +
                        "${descriptor.dataType} (capability '${capability.id}')",
                )
            } else if (form == SourceForm.PERCENT_OF_CAPACITY) {
                percentOfCapacity(metricId, binding, value)
            } else {
                MetricValue.Success(value = value, timestamp = clock())
            }
        } catch (e: VehicleAdapterException) {
            MetricValue.Error(error = e.error, timestamp = clock())
        }
    }

    override fun readMetrics(metricIds: Set<String>): Map<String, MetricValue> =
        metricIds.associateWith { readMetric(it) }

    override fun subscribeToMetric(metricId: String): Flow<MetricValue> {
        val binding = bindingsByMetricId[metricId]
            ?: return flowOf(
                failure(
                    ErrorType.CAPABILITY_ERROR,
                    "subscribeToMetric: unknown metric '$metricId' — not in the analytics table",
                ),
            )
        val capability = capabilitiesById()[binding.capabilityId]
            ?: return flowOf(
                failure(
                    ErrorType.CAPABILITY_ERROR,
                    "subscribeToMetric: '$metricId' is not exposed by this vehicle",
                ),
            )
        if (!capability.supported || !capability.readable) {
            return flowOf(
                failure(
                    ErrorType.CAPABILITY_ERROR,
                    "subscribeToMetric: capability '${capability.id}' is not readable on this vehicle",
                ),
            )
        }
        val form = sourceForm(binding, capability, capabilitiesById())
        if (form == SourceForm.UNUSABLE) {
            return flowOf(
                failure(
                    ErrorType.CAPABILITY_ERROR,
                    "subscribeToMetric: '$metricId' is delivered in '${capability.unit}', which this metric cannot state",
                ),
            )
        }
        val descriptor = descriptorFor(binding, capability)
        return adapter.subscribeToProperty(capability.id)
            .map { value ->
                if (value.matches(descriptor.dataType)) {
                    if (form == SourceForm.PERCENT_OF_CAPACITY) {
                        percentOfCapacity(metricId, binding, value)
                    } else {
                        MetricValue.Success(value = value, timestamp = clock())
                    }
                } else {
                    failure(
                        ErrorType.VALIDATION_ERROR,
                        "subscribeToMetric: '$metricId' emitted ${value::class.simpleName}, " +
                            "expected ${descriptor.dataType} (capability '${capability.id}')",
                    )
                }
            }
            .catch { e ->
                // A subscription failure is a VALUE on this flow, then the flow completes —
                // the ADR-019 D1 posture: never fabricate a value, never fail silently.
                emit(
                    failure(
                        ErrorType.VEHICLE_ERROR,
                        "subscribeToMetric: '$metricId' subscription failed: ${e.message}",
                    ),
                )
            }
    }

    private enum class SourceForm { AS_IS, PERCENT_OF_CAPACITY, UNUSABLE }

    /**
     * ADR-094: whether the source's unit is the binding's. A source that names no unit, or the
     * binding's own unit, is read as it is. A source in the binding's [MetricBinding.percentWhenSourceUnit]
     * becomes a percentage of the vehicle's own capacity — when that capacity is itself readable.
     * Any other unit is UNUSABLE: the metric is not offered rather than shown under the wrong unit
     * (millilitres of fuel were once headed for a "%" gauge).
     */
    private fun sourceForm(
        binding: MetricBinding,
        capability: VehicleCapability,
        capabilities: Map<String, VehicleCapability>,
    ): SourceForm {
        val sourceUnit = capability.unit
        if (sourceUnit == null || binding.unit == null || sourceUnit == binding.unit) return SourceForm.AS_IS
        if (sourceUnit == binding.percentWhenSourceUnit && binding.percentOfCapabilityId != null) {
            val capacity = capabilities[binding.percentOfCapabilityId]
            return if (capacity != null && capacity.supported && capacity.readable && capacity.unit == sourceUnit) {
                SourceForm.PERCENT_OF_CAPACITY
            } else {
                SourceForm.UNUSABLE
            }
        }
        return SourceForm.UNUSABLE
    }

    /** The vehicle's amount over the vehicle's capacity, × 100; unavailable when either is unusable. */
    private fun percentOfCapacity(metricId: String, binding: MetricBinding, amount: Value): MetricValue {
        val capacityId = requireNotNull(binding.percentOfCapabilityId)
        val capacity = try {
            adapter.getProperty(capacityId)
        } catch (e: VehicleAdapterException) {
            return MetricValue.Error(error = e.error, timestamp = clock())
        }
        val total = (capacity as? Value.NumberValue)?.v
        val have = (amount as? Value.NumberValue)?.v
        if (total == null || have == null || total.isNaN() || have.isNaN() || total <= 0.0 || have < 0.0) {
            return failure(
                ErrorType.VALIDATION_ERROR,
                "readMetric: '$metricId' cannot be stated as a percentage (capacity '$capacityId' unusable)",
            )
        }
        val percent = have / total * 100.0
        // A level above its own capacity is a data fault, not a full tank: refused, never clamped.
        if (percent > 100.5) {
            return failure(
                ErrorType.VALIDATION_ERROR,
                "readMetric: '$metricId' exceeds the vehicle's own capacity",
            )
        }
        return MetricValue.Success(value = Value.NumberValue(percent), timestamp = clock())
    }

    private fun descriptorFor(binding: MetricBinding, capability: VehicleCapability): MetricDescriptor =
        MetricDescriptor(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            id = binding.metricId,
            label = binding.label,
            category = binding.category,
            dataType = capability.dataType.toMetricDataType(),
            unit = binding.unit ?: capability.unit,
            propertyId = capability.id,
            source = MetricSource.VEHICLE,
            minSampleIntervalMs = binding.minSampleIntervalMs,
            supportsSubscription = capability.readable,
            conceptualObd2Pid = binding.conceptualObd2Pid,
        )

    private fun failure(type: ErrorType, detail: String): MetricValue.Error =
        MetricValue.Error(
            error = VehicleError(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                errorId = UUID.randomUUID(),
                type = type,
                internalDetail = detail,
                // A template key, not a message — the localized wording is a later layer's job.
                userTemplateKey = "error.vehicle." + type.name.lowercase(),
                correlationId = null,
                layer = ErrorLayer.L8,
                timestamp = clock(),
            ),
            timestamp = clock(),
        )
}

private fun CapabilityDataType.toMetricDataType(): MetricDataType = when (this) {
    CapabilityDataType.FLOAT -> MetricDataType.FLOAT
    CapabilityDataType.INT -> MetricDataType.INT
    CapabilityDataType.BOOLEAN -> MetricDataType.BOOLEAN
    CapabilityDataType.ENUM -> MetricDataType.ENUM
}
