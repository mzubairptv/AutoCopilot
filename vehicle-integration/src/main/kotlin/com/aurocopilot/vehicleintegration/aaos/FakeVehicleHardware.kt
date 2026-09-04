package com.aurocopilot.vehicleintegration.aaos

/** One configured fake-VHAL property: identity, type, and access mode. */
data class FakeVhalProperty(
    val propertyId: Int,
    val areaId: Int,
    val valueType: FakeVhalValueType,
    val access: FakeVhalAccess,
)

/**
 * The Fake VHAL (Sprint 3, roadmap §21; feasibility §5) — a pure-Kotlin model of the AIDL
 * VHAL's hardware layer, mirroring AOSP's two-layer reference design:
 *
 * ```
 *   DefaultVehicleHal   (generic logic — NOT modeled; on an emulator image this layer is real)
 *   IVehicleHardware    (swap point — modeled here as FakeVehicleHardware, in-memory map)
 * ```
 *
 * exactly as AOSP's own `FakeVehicleHardware` does for the AAOS emulator (feasibility §5:
 * "simulates the hardware layer by storing all properties in an in-memory map"). On an
 * emulator image the real DefaultVehicleHal + FakeVehicleHardware take that role; on the
 * JVM, [com.aurocopilot.vehicleintegration.aaos] test doubles bridge this fake to the
 * CarPropertyManager path so the same scenarios run hardware-free (Phase 0.2 Part 26
 * "Mock VHAL Tests" rung: capability present/absent, permission denied, unavailable state).
 *
 * Deliberately ZERO android.car imports: this models the layer BELOW CarService, and the
 * pure-Kotlin typing keeps it usable from any JVM test (Phase 0.2 Part 26: the fake must be
 * scriptable without an emulator).
 *
 * Scripting surface (mirrors the emulator's "Car data / Vhal properties" panel, feasibility
 * §13): [injectPropertyValue] pushes a value as the panel does (synchronously notifying
 * subscribers), [setFault] scripts the Part 26 failure scenarios. Unknown properties, wrong
 * types, read-only writes, and faulted properties all fail LOUDLY (fail-closed: the fake
 * never fabricates a default value and never reports silent success).
 *
 * @param configs the property configurations this VHAL "exposes" — a property absent here
 *   behaves exactly like a property absent from a vehicle's VHAL (unsupported capability)
 * @param initialValues seeded `(propertyId, areaId) -> value` pairs; a supported property
 *   without a seed reads as NOT_AVAILABLE until written or injected (models "vehicle has
 *   not yet reported this value")
 * @param clockNanos injectable nanosecond time source for deterministic tests
 */
class FakeVehicleHardware(
    val configs: List<FakeVhalProperty>,
    initialValues: Map<FakeVehicleHardware.AreaKey, Any> = emptyMap(),
    private val clockNanos: () -> Long = { System.nanoTime() },
) {

    /** Composite VHAL key: a property is identified by (propertyId, areaId). */
    data class AreaKey(val propertyId: Int, val areaId: Int)

    /** One read result with the VHAL's observation timestamp (nanoseconds since epoch). */
    data class FakeVhalReadResult(val value: Any, val timestampNanos: Long)

    private val lock = Any()

    private val store: LinkedHashMap<AreaKey, Any> = LinkedHashMap()

    /** Scripted per-property hardware faults (Part 26 "Mock VHAL Tests" scenarios). */
    private val faults: LinkedHashMap<Int, FakeVhalFault> = LinkedHashMap()

    /** Change listeners — the VHAL side of what CarPropertyEventCallback receives. */
    private val listeners: LinkedHashSet<(propertyId: Int, areaId: Int, value: Any, timestampNanos: Long) -> Unit> =
        LinkedHashSet()

    /** Observation timestamps per area key, so a read reports WHEN the value was observed. */
    private val timestamps: LinkedHashMap<AreaKey, Long> = LinkedHashMap()

    init {
        require(configs.isNotEmpty()) { "FakeVehicleHardware needs at least one property config" }
        val seen = HashSet<AreaKey>()
        for (config in configs) {
            require(seen.add(AreaKey(config.propertyId, config.areaId))) {
                "Duplicate fake VHAL config for ${config.propertyId}/${config.areaId}"
            }
        }
        for ((key, value) in initialValues) {
            val config = configs.firstOrNull { it.propertyId == key.propertyId && it.areaId == key.areaId }
                ?: throw IllegalArgumentException(
                    "Initial value for unknown fake VHAL property ${key.propertyId}/${key.areaId}"
                )
            requireTypeConformance(config, value, context = "initialValue")
            store[key] = value
            timestamps[key] = clockNanos()
        }
    }

    /** True iff this VHAL exposes [propertyId] at all (capability-present scripting). */
    fun isSupported(propertyId: Int): Boolean =
        synchronized(lock) { configs.any { it.propertyId == propertyId } }

    /** The config for [propertyId]/[areaId], or `null` when the vehicle does not expose it. */
    fun configFor(propertyId: Int, areaId: Int): FakeVhalProperty? =
        synchronized(lock) { configs.firstOrNull { it.propertyId == propertyId && it.areaId == areaId } }

    /**
     * Reads the current value. Fail-closed errors: NOT_SUPPORTED (unconfigured property),
     * NOT_AVAILABLE (scripted fault or no value ever reported), INTERNAL_ERROR (scripted).
     */
    fun read(propertyId: Int, areaId: Int): FakeVhalReadResult = synchronized(lock) {
        val config = requireConfig(propertyId, areaId, context = "read")
        raiseScriptedFault(config.propertyId)
        val key = AreaKey(propertyId, areaId)
        val value = store[key]
            ?: throw FakeVhalException(
                FakeVhalErrorCode.NOT_AVAILABLE,
                "fake VHAL: property $propertyId/$areaId has never reported a value",
            )
        checkTypeConformance(config, value, context = "read")
        return FakeVhalReadResult(value = value, timestampNanos = requireNotNull(timestamps[key]))
    }

    /**
     * Writes a value (VHAL access rule enforced: WRITE or READ_WRITE only). The store is
     * updated and subscribers are notified synchronously with a fresh timestamp.
     */
    fun write(propertyId: Int, areaId: Int, value: Any) {
        val key: AreaKey
        val timestamp: Long
        val notified: List<(Int, Int, Any, Long) -> Unit>
        synchronized(lock) {
            val config = requireConfig(propertyId, areaId, context = "write")
            if (config.access == FakeVhalAccess.READ) {
                throw FakeVhalException(
                    FakeVhalErrorCode.NOT_SUPPORTED,
                    "fake VHAL: property $propertyId/$areaId is read-only",
                )
            }
            requireTypeConformance(config, value, context = "write")
            raiseScriptedFault(config.propertyId)
            key = AreaKey(propertyId, areaId)
            timestamp = clockNanos()
            store[key] = value
            timestamps[key] = timestamp
            notified = listeners.toList()
        }
        for (listener in notified) listener(propertyId, areaId, value, timestamp)
    }

    /**
     * Emulator "Vhal properties" panel equivalent (feasibility §13): push a value from the
     * outside, bypassing VHAL access rules and scripted faults (a panel edit overrides a
     * stuck ECU state by design), but still validating existence and type — the panel
     * cannot invent a property the vehicle does not have. Subscribers are notified.
     */
    fun injectPropertyValue(propertyId: Int, areaId: Int, value: Any) {
        val timestamp: Long
        val notified: List<(Int, Int, Any, Long) -> Unit>
        synchronized(lock) {
            val config = requireConfig(propertyId, areaId, context = "injectPropertyValue")
            requireTypeConformance(config, value, context = "injectPropertyValue")
            timestamp = clockNanos()
            store[AreaKey(propertyId, areaId)] = value
            timestamps[AreaKey(propertyId, areaId)] = timestamp
            notified = listeners.toList()
        }
        for (listener in notified) listener(propertyId, areaId, value, timestamp)
    }

    /**
     * Scripts a hardware fault for [propertyId] (Part 26 scenario scripting): reads and
     * writes fail with NOT_AVAILABLE or INTERNAL_ERROR until cleared with `null`.
     */
    fun setFault(propertyId: Int, fault: FakeVhalFault?) = synchronized(lock) {
        require(configs.any { it.propertyId == propertyId }) {
            "Cannot script a fault for unknown fake VHAL property $propertyId"
        }
        if (fault == null) faults.remove(propertyId) else faults[propertyId] = fault
    }

    /** Registers a change listener (the VHAL-side subscription). Idempotent. */
    fun subscribe(listener: (propertyId: Int, areaId: Int, value: Any, timestampNanos: Long) -> Unit) {
        synchronized(lock) { listeners.add(listener) }
    }

    /** Removes a previously registered change listener. */
    fun unsubscribe(listener: (propertyId: Int, areaId: Int, value: Any, timestampNanos: Long) -> Unit) {
        synchronized(lock) { listeners.remove(listener) }
    }

    // ---- internals ----

    /** Precondition: caller holds [lock]. */
    private fun requireConfig(propertyId: Int, areaId: Int, context: String): FakeVhalProperty =
        configs.firstOrNull { it.propertyId == propertyId && it.areaId == areaId }
            ?: throw FakeVhalException(
                FakeVhalErrorCode.NOT_SUPPORTED,
                "fake VHAL: $context on unconfigured property $propertyId/$areaId",
            )

    /** Precondition: caller holds [lock]. */
    private fun raiseScriptedFault(propertyId: Int) {
        when (faults[propertyId]) {
            FakeVhalFault.NOT_AVAILABLE ->
                throw FakeVhalException(
                    FakeVhalErrorCode.NOT_AVAILABLE,
                    "fake VHAL: scripted NOT_AVAILABLE fault on property $propertyId",
                )
            FakeVhalFault.INTERNAL_ERROR ->
                throw FakeVhalException(
                    FakeVhalErrorCode.INTERNAL_ERROR,
                    "fake VHAL: scripted INTERNAL_ERROR fault on property $propertyId",
                )
            null -> Unit
        }
    }

    private fun requireTypeConformance(config: FakeVhalProperty, value: Any, context: String) {
        require(typeMatches(config, value)) {
            "fake VHAL: $context value $value (${value::class.simpleName}) does not match " +
                "configured ${config.valueType} for property ${config.propertyId}/${config.areaId}"
        }
    }

    private fun checkTypeConformance(config: FakeVhalProperty, value: Any, context: String) {
        check(typeMatches(config, value)) {
            "fake VHAL: internal consistency error — stored $context value $value does not " +
                "match configured ${config.valueType} for ${config.propertyId}/${config.areaId}"
        }
    }

    private fun typeMatches(config: FakeVhalProperty, value: Any): Boolean = when (config.valueType) {
        FakeVhalValueType.FLOAT -> value is Float
        FakeVhalValueType.INT -> value is Int
        FakeVhalValueType.BOOLEAN -> value is Boolean
        FakeVhalValueType.STRING -> value is String
    }
}

/** VHAL property value types (mirrors the AIDL VHAL's raw value unions, subset). */
enum class FakeVhalValueType { FLOAT, INT, BOOLEAN, STRING }

/** VHAL property access modes (mirrors VehiclePropertyAccess). */
enum class FakeVhalAccess { READ, WRITE, READ_WRITE }

/** Scriptable hardware faults (Phase 0.2 Part 26 "Mock VHAL Tests" scenarios). */
enum class FakeVhalFault { NOT_AVAILABLE, INTERNAL_ERROR }

/** Structured fake-VHAL error codes; the bridge maps these onto real android.car exceptions. */
enum class FakeVhalErrorCode { NOT_SUPPORTED, NOT_AVAILABLE, INTERNAL_ERROR, INVALID_ARGUMENT }

/** Fail-closed fake-VHAL failure — always thrown, never converted into a default value. */
class FakeVhalException(val code: FakeVhalErrorCode, message: String) : RuntimeException(message)
