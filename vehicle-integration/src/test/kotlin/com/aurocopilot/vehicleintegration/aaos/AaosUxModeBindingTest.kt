package com.aurocopilot.vehicleintegration.aaos

import android.car.drivingstate.CarUxRestrictions
import android.car.drivingstate.CarUxRestrictionsManager
import com.aurocopilot.domain.UxMode
import com.aurocopilot.vehicleintegration.MockPermissionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

/**
 * Domain Tests layer (Phase 0.2 Part 26), ADR-062: the driving-state conversion is
 * three-valued and fail-closed.
 *
 * The guard test here is the one that would have caught the source app's defect:
 * aaos-monitor's `uxm?.let {}` treats a null manager as "stay in the model's default" —
 * their `MonitorData.mode` defaults to `PARKING`, so an absent source silently reads as a
 * parked car. Every failure path in this binding must answer [UxMode.UNKNOWN], which is the
 * RESTRICTIVE member (a consumer gating behaviour treats it like DRIVING); PARKED is
 * reachable only through an explicit `isRequiresDistractionOptimization == false`.
 */
class AaosUxModeBindingTest {

    /**
     * A fully usable fake manager: reads answer, listener registration succeeds as no-op
     * (the stub's default throws — a fake that cannot register would, correctly, drive
     * the stream to UNKNOWN and mask what a test is trying to prove).
     */
    private class FakeUxRestrictionsManager(
        private val answer: () -> CarUxRestrictions?,
    ) : CarUxRestrictionsManager() {
        override fun getCurrentCarUxRestrictions(): CarUxRestrictions? = answer()
        override fun registerListener(
            listener: CarUxRestrictionsManager.OnUxRestrictionsChangedListener,
        ) = Unit
        override fun unregisterListener(
            listener: CarUxRestrictionsManager.OnUxRestrictionsChangedListener,
        ) = Unit
    }

    private fun binding(manager: () -> CarUxRestrictionsManager?) = AaosUxModeBinding(manager)

    @Test
    fun `requiresDistractionOptimization true maps to DRIVING`() {
        assertEquals(
            UxMode.DRIVING,
            binding { FakeUxRestrictionsManager { CarUxRestrictions(true) } }.current(),
        )
    }

    @Test
    fun `an explicit false is the ONLY path to PARKED`() {
        assertEquals(
            UxMode.PARKED,
            binding { FakeUxRestrictionsManager { CarUxRestrictions(false) } }.current(),
        )
    }

    @Test
    fun `no manager at all yields UNKNOWN - absence is not a parked car`() {
        assertEquals(UxMode.UNKNOWN, binding { null }.current())
    }

    @Test
    fun `a manager provider that throws yields UNKNOWN`() {
        assertEquals(
            UxMode.UNKNOWN,
            binding { throw IllegalStateException("no CarService connection") }.current(),
        )
    }

    @Test
    fun `a null current restriction (service has not answered) yields UNKNOWN`() {
        assertEquals(UxMode.UNKNOWN, binding { FakeUxRestrictionsManager { null } }.current())
    }

    @Test
    fun `a read that throws yields UNKNOWN`() {
        val throwing = FakeUxRestrictionsManager { throw IllegalStateException("service died") }
        assertEquals(UxMode.UNKNOWN, binding { throwing }.current())
    }

    @Test
    fun `the UNKNOWN guard - every failure path is restrictive, never PARKED`() {
        val failureModes: List<() -> CarUxRestrictionsManager?> = listOf(
            { null },
            { throw IllegalStateException("no CarService connection") },
            { FakeUxRestrictionsManager { null } },
            { FakeUxRestrictionsManager { throw IllegalStateException("service died") } },
        )
        for (mode in failureModes.map { binding(it).current() }) {
            assertEquals(UxMode.UNKNOWN, mode)
            assertNotEquals(UxMode.PARKED, mode, "a failed read must never read as a parked car")
        }
    }

    @Test
    fun `the adapter defaults to UNKNOWN without a UX manager and reads a supplied one per call`() {
        // The default-body posture at the ADAPTER level (ADR-062 D2): an adapter built
        // without a restrictions source answers UNKNOWN — never PARKED — and the supplied
        // provider is consulted through the same per-operation pattern as property reads.
        val defaulted = AaosVehicleAdapter(
            managerProvider = { throw UnsupportedOperationException("no property reads here") },
            permissionState = MockPermissionState(),
        )
        assertEquals(UxMode.UNKNOWN, defaulted.drivingState())

        val supplied = AaosVehicleAdapter(
            managerProvider = { throw UnsupportedOperationException("no property reads here") },
            permissionState = MockPermissionState(),
            uxManagerProvider = { FakeUxRestrictionsManager { CarUxRestrictions(true) } },
        )
        assertEquals(UxMode.DRIVING, supplied.drivingState())
    }

    // ---- ADR-063 (accepted ACR): the transition stream ----

    /** A test double for [UxModeLifecycleSource] that keeps the handlers for manual firing. */
    private class ScriptedLifecycleSource : UxModeLifecycleSource {
        var attachCount = 0
        private var ready: ((CarUxRestrictionsManager) -> Unit)? = null
        private var lost: (() -> Unit)? = null

        override fun attach(
            onReady: (CarUxRestrictionsManager) -> Unit,
            onLost: () -> Unit,
        ) {
            attachCount++
            ready = onReady
            lost = onLost
        }

        fun fireReady(manager: CarUxRestrictionsManager) = ready!!.invoke(manager)
        fun fireLost() = lost!!.invoke()
    }

    /** A fake manager that records the ORDER of reads/registrations and keeps the listener. */
    private class RecordingUxManager(
        private val answer: () -> CarUxRestrictions?,
        private val events: MutableList<String>,
    ) : CarUxRestrictionsManager() {
        var listener: CarUxRestrictionsManager.OnUxRestrictionsChangedListener? = null
            private set

        override fun getCurrentCarUxRestrictions(): CarUxRestrictions? {
            events += "read"
            return answer()
        }

        override fun registerListener(
            listener: CarUxRestrictionsManager.OnUxRestrictionsChangedListener,
        ) {
            events += "register"
            this.listener = listener
        }
    }

    @Test
    fun `the stream starts UNKNOWN and read-then-register puts the read BEFORE the register`() {
        val events = mutableListOf<String>()
        val source = ScriptedLifecycleSource()
        val binding = AaosUxModeBinding({ null }, source)

        val flow = binding.start()
        assertEquals(UxMode.UNKNOWN, flow.value, "an unstarted source has not answered")

        source.fireReady(RecordingUxManager({ CarUxRestrictions(true) }, events))

        assertEquals(
            listOf("read", "register"),
            events,
            "read-then-register: a car already driving must be answered by the read, not " +
                "wait for a transition that may never come",
        )
        assertEquals(UxMode.DRIVING, flow.value)
    }

    @Test
    fun `a listener callback drives the stream through transitions`() {
        val source = ScriptedLifecycleSource()
        val binding = AaosUxModeBinding({ null }, source)
        val flow = binding.start()
        val manager = RecordingUxManager({ CarUxRestrictions(false) }, mutableListOf())
        source.fireReady(manager)
        assertEquals(UxMode.PARKED, flow.value)

        manager.listener!!.onUxRestrictionsChanged(CarUxRestrictions(true))
        assertEquals(UxMode.DRIVING, flow.value)
        manager.listener!!.onUxRestrictionsChanged(CarUxRestrictions(false))
        assertEquals(UxMode.PARKED, flow.value)
    }

    @Test
    fun `a lost connection drops the stream to UNKNOWN - never a frozen stale mode`() {
        val source = ScriptedLifecycleSource()
        val binding = AaosUxModeBinding({ null }, source)
        val flow = binding.start()
        val manager = RecordingUxManager({ CarUxRestrictions(true) }, mutableListOf())
        source.fireReady(manager)
        assertEquals(UxMode.DRIVING, flow.value)

        source.fireLost()
        assertEquals(UxMode.UNKNOWN, flow.value, "a dead source is restrictive, not stale")
        assertNotEquals(UxMode.PARKED, flow.value)
    }

    @Test
    fun `a refused registration overrides a successful read with UNKNOWN`() {
        val events = mutableListOf<String>()
        val refusing = object : CarUxRestrictionsManager() {
            override fun getCurrentCarUxRestrictions(): CarUxRestrictions? {
                events += "read"
                return CarUxRestrictions(false)
            }
            override fun registerListener(
                listener: CarUxRestrictionsManager.OnUxRestrictionsChangedListener,
            ) {
                events += "register-throws"
                throw IllegalStateException("listener refused")
            }
        }
        val source = ScriptedLifecycleSource()
        val binding = AaosUxModeBinding({ null }, source)
        val flow = binding.start()
        source.fireReady(refusing)

        assertEquals(listOf("read", "register-throws"), events)
        assertEquals(
            UxMode.UNKNOWN,
            flow.value,
            "a source that cannot register its listener cannot answer transitions — " +
                "UNKNOWN, not the PARKED the read just produced",
        )
    }

    @Test
    fun `attach happens exactly once while a re-ready re-does read-then-register`() {
        val events = mutableListOf<String>()
        val source = ScriptedLifecycleSource()
        val binding = AaosUxModeBinding({ null }, source)
        val flow = binding.start()
        binding.start()
        binding.start()
        assertEquals(1, source.attachCount, "attach is one-time; re-ready rides it")

        source.fireReady(RecordingUxManager({ CarUxRestrictions(true) }, events))
        source.fireLost()
        source.fireReady(RecordingUxManager({ CarUxRestrictions(false) }, events))

        assertEquals(
            listOf("read", "register", "read", "register"),
            events,
            "each ready re-does read-then-register — the earlier registration died with " +
                "the service it lived in",
        )
        assertEquals(UxMode.PARKED, flow.value, "the restored source's fresh answer wins")
    }

    @Test
    fun `the exposed stream is a read-only view, not the mutable backing field`() {
        val binding = AaosUxModeBinding({ null }, ScriptedLifecycleSource())
        assertEquals(
            false,
            binding.start() is MutableStateFlow<*>,
            "mutation is not a seam: the port member must not hand out something a caller " +
                "can cast back and write (the first draft did exactly that)",
        )
    }

    @Test
    fun `an attach that throws leaves the stream UNKNOWN`() {
        val hostile = UxModeLifecycleSource { _, _ -> throw IllegalStateException("no bind") }
        val binding = AaosUxModeBinding({ null }, hostile)
        assertEquals(UxMode.UNKNOWN, binding.start().value)
    }

    @Test
    fun `without a lifecycle source the stream simply tracks the per-call reads`() {
        val manager = FakeUxRestrictionsManager { CarUxRestrictions(false) }
        val binding = AaosUxModeBinding({ manager })  // no source: the port's default shape
        val flow = binding.start()
        assertEquals(UxMode.UNKNOWN, flow.value, "nothing observed yet")

        assertEquals(UxMode.PARKED, binding.current())
        assertEquals(UxMode.PARKED, flow.value, "a fresh read refreshes the stream too")
    }

    @Test
    fun `an adapter without a lifecycle source starts lazily and binds a supplied one once`() {
        val source = ScriptedLifecycleSource()
        val adapter = AaosVehicleAdapter(
            managerProvider = { throw UnsupportedOperationException("no property reads here") },
            permissionState = MockPermissionState(),
            uxManagerProvider = { FakeUxRestrictionsManager { CarUxRestrictions(true) } },
            uxLifecycleSource = source,
        )
        assertEquals(0, source.attachCount, "construction must not start the connection")

        val flow = adapter.drivingStateUpdates
        assertEquals(1, source.attachCount, "first access starts it")
        assertEquals(UxMode.UNKNOWN, flow.value, "the scripted ready has not fired yet")
        source.fireReady(
            FakeUxRestrictionsManager { CarUxRestrictions(true) },
        )
        assertEquals(UxMode.DRIVING, flow.value)
        assertSame(flow, adapter.drivingStateUpdates, "same stream across accesses")

        // The per-call read keeps feeding the same stream (belt and braces).
        assertEquals(UxMode.DRIVING, adapter.drivingState())
        assertEquals(UxMode.DRIVING, adapter.drivingStateUpdates.value)
    }
}
