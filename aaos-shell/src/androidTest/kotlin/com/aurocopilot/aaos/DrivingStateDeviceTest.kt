package com.aurocopilot.aaos

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aurocopilot.domain.UxMode
import com.aurocopilot.domain.VehicleAdapter
import com.aurocopilot.vehicleintegration.MockPermissionState
import com.aurocopilot.vehicleintegration.aaos.aaosVehicleAdapterFromContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR-062's on-device proof — and the run that earned its keep on first execution.
 *
 * Everything ADR-062 pinned was pinned on the JVM against build-time-only stubs and fakes. The
 * first run of this file came back UNKNOWN for every observation, and the investigation found
 * a REAL defect no JVM test could have found: the stub constant
 * `Car.CAR_UX_RESTRICTION_SERVICE` carried the value `"car_ux_restriction_service"` — an
 * AOSP-recollection error whose own provenance comment claimed it was verified. Kotlin inlines
 * `static final` Strings, so the wrong value resolves to a null manager at the call site, and
 * every path maps that to UNKNOWN — the correct fail-closed answer, hiding a wrong constant.
 * The string table of the image's own `/system/framework/android.car.jar` answers the question
 * (`uxrestriction` present, `car_ux_restriction_service` absent); the constant now matches
 * (see `Car.java`'s KDoc).
 *
 * What THIS file proves, in two layers:
 *
 *  1. **The on-image read** — `VehicleAdapter.drivingState()` answered by the REAL CarService
 *     on a stationary emulator: the service name resolves, the manager hands back the real
 *     restrictions object, and the conversion lands on PARKED (not UNKNOWN — which is what a
 *     broken binding answers, so asserting UNKNOWN here would be vacuous).
 *  2. **The drive transition, stimulus permitting** — aaos-monitor's emulator shortcut
 *     (`inject-vhal-event GEAR_SELECTION 0 8` alone, since `PERF_VEHICLE_SPEED` is
 *     unavailable by default). This host's AVD is a **user build** (`ro.build.type=user`,
 *     measured 2026-09-27): `CarShellCommand` answers EVERY state-changing command with
 *     `SecurityException: requires non-user build`. The test therefore PROBES the stimulus and
 *     skips with the recorded reason when the build gates it — on a userdebug AVD or a real
 *     vehicle image it runs the full DRIVE → PARKED assertions. A skip is the honest form of
 *     "this image cannot say"; it is recorded in the report, never asserted green.
 *
 *     The skip is a STATED LOG LINE + early return, not a JUnit `Assume`: this suite's own
 *     convention since ADR-046 D4 (see `RealSlmAttemptDeviceTest`'s gate and
 *     `PlatformAudioDeviceTest`'s TTS probe) is that AGP reports an
 *     `AssumptionViolatedException` as a FAILURE, so an `Assume`-gated test leaves the
 *     default connected suite permanently red on exactly the image it was written to be
 *     honest about. The log line carries the same reason an `Assume` message would have.
 *
 * The shell command's raw output is captured for the assertion message only (the P1
 * discipline: assert the DECISION, keep the stimulus output as diagnostics). The suite parks
 * on the way out (in `finally`): state this test wrote into the emulator must not leak.
 *
 * No `android.car` type is named here — the read goes through the `:domain` port via the
 * production factory (ADR-029 D3; `ModuleBoundaryTest` scans `src/main`, and this androidTest
 * source set names nothing the shell itself could not).
 */
@RunWith(AndroidJUnit4::class)
class DrivingStateDeviceTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    /**
     * The production factory: the shell's own path onto the port (no android.car here).
     *
     * The permission state is deliberately the shared mock: `drivingState()` never consults it
     * (grantability is discovery-time only — spec §4), so a mock keeps this proof about the
     * CarService read rather than about permissions it does not use.
     */
    private fun adapter(): VehicleAdapter =
        aaosVehicleAdapterFromContext(context, MockPermissionState())

    /**
     * VehicleGear ints (4 park, 8 drive) through the emulator's CarShellCommand. On a user
     * build the command fails with `SecurityException: requires non-user build`; AOSP prints
     * that to STDERR, so both streams are read through `executeShellCommandRwe`.
     *
     * NOT through a `2>&1` suffix, which an earlier draft used: `executeShellCommand` runs no
     * shell, so the redirect arrived as a literal fifth argument. `inject-vhal-event` decides
     * zoned-vs-global from its argument COUNT, so the extra argument made it read the zone (`0`)
     * as the value: every "park" injected gear 0 (UNKNOWN), which the platform treats as moving.
     * The user build masked this (it refuses before parsing); the userdebug API-35 cloud image
     * exposed it (run 39939729012: `value=0` echoed back, the image stuck in DRIVING, and AAOS's
     * ActivityBlockingActivity covering the shell for the classes that ran after).
     */
    private fun injectGear(value: Int): String {
        val command = "cmd car_service inject-vhal-event GEAR_SELECTION 0 $value"
        // executeShellCommandRwe (stderr included) is API 34+; this APK is also built for the
        // Android 12+ head unit, where the class is never run but must still not reference an
        // unguarded newer API. Below 34, stdout only - the user-build probe below covers that.
        if (android.os.Build.VERSION.SDK_INT < 34) {
            val pfd = instrumentation.uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }.trim()
        }
        val (stdout, stdin, stderr) = instrumentation.uiAutomation.executeShellCommandRwe(command)
        stdin.close()
        val out = ParcelFileDescriptor.AutoCloseInputStream(stdout).use { String(it.readBytes()) }
        val err = ParcelFileDescriptor.AutoCloseInputStream(stderr).use { String(it.readBytes()) }
        return (out + err).trim()
    }

    /**
     * Whether this image cannot stimulate the platform: AOSP's `CarShellCommand` throws
     * SecurityException for every state-changing command on a user build, and a probe that
     * printed NOTHING on a user build is the same fact (the exception went to stderr on hosts
     * that drop the redirect). Measured on this host 2026-09-27 (`ro.build.type=user`). On a
     * userdebug AVD or a real image neither condition holds and the test runs in full.
     *
     * The CALLER skips (log line + early return) rather than this helper throwing a JUnit
     * assumption — see the class KDoc for why an `AssumptionViolatedException` must not be
     * raised on this suite (AGP reports it as a FAILURE, ADR-046 D4).
     */
    private fun stimulusGated(probe: String): Boolean =
        probe.contains("SecurityException") ||
            (probe.isBlank() && android.os.Build.TYPE == "user")

    /** The stated skip: the reason an `Assume` would have carried, as a reportable log line. */
    private fun logStimulusSkip(stimulus: String, probe: String) {
        android.util.Log.w(
            "DEVICE_PROOF",
            "DEVICE_PROOF|driving-state|SKIPPED|stimulus=$stimulus|reason=unavailable on this " +
                "image (ro.build.type=${android.os.Build.TYPE}; probe: ${probe.take(160)})",
        )
    }

    /** Poll [VehicleAdapter.drivingState] until it equals [expected]; collect what was seen. */
    private fun awaitState(adapter: VehicleAdapter, expected: UxMode, stimulus: String): UxMode {
        val deadline = System.currentTimeMillis() + 30_000
        val seen = linkedSetOf<UxMode>()
        var last: UxMode = adapter.drivingState()
        while (System.currentTimeMillis() < deadline) {
            // drivingState() is contractually never-throwing (ADR-062 D2): a throw here is a
            // contract violation, so it is deliberately NOT caught — let the test fail with it.
            last = adapter.drivingState()
            seen += last
            if (last == expected) return last
            Thread.sleep(250)
        }
        throw AssertionError(
            "driving state never reached $expected within 30s — observed $seen (last=$last). " +
                "Stimulus: $stimulus",
        )
    }

    @Test(timeout = 120_000)
    fun `the_real_CarService_answers_a_stationary_image_with_PARKED`() {
        val adapter = adapter()
        val initial = adapter.drivingState()

        assertTrue(
            "drivingState must answer a member of the closed set, got $initial",
            initial in UxMode.entries,
        )
        // The load-bearing assertion: NOT UNKNOWN. UNKNOWN is what the pre-fix constant
        // produced (null manager -> fail-closed UNKNOWN), so only a real manager handing back
        // the real restrictions object with isRequiresDistractionOptimization == false lands
        // on PARKED. On this stationary emulator the platform's answer must be exactly that.
        android.util.Log.i(
            "DEVICE_PROOF",
            "DEVICE_PROOF|driving-state on-image read: $initial " +
                "(service=uxrestriction, image verified by string table of android.car.jar)",
        )
        assertEquals(
            "expected the real restrictions service to answer PARKED on a stationary image; " +
                "UNKNOWN here means the manager did not resolve (check the service name " +
                "against this image's android.car.jar)",
            UxMode.PARKED,
            initial,
        )
    }

    @Test(timeout = 180_000)
    fun `gear_injection_drives_the_real_UX_restrictions_through_drive_then_park`() {
        val adapter = adapter()

        // Probe first: this host's AVD is a user build where every state-changing
        // car_service command is SecurityException-gated. Skip WITH THE REASON rather than
        // assert what this image cannot deliver; on a non-user image the probe injects drive
        // and becomes the first leg of the proof below.
        val driveProbe = injectGear(GEAR_DRIVE)
        if (stimulusGated(driveProbe)) {
            logStimulusSkip("drive", driveProbe)
            return
        }

        var whileDriving: UxMode = UxMode.UNKNOWN
        var whileParked: UxMode = UxMode.UNKNOWN
        try {
            whileDriving = awaitState(adapter, UxMode.DRIVING, "drive")

            val parkOutput = injectGear(GEAR_PARK)
            whileParked = awaitState(adapter, UxMode.PARKED, "park ($parkOutput)")
        } finally {
            // The emulator must not be left in DRIVE by this test's own stimulus — state we
            // wrote is state we revert, pass or fail.
            injectGear(GEAR_PARK)
        }

        android.util.Log.i(
            "DEVICE_PROOF",
            "DEVICE_PROOF|driving-state drive cycle: drive=$whileDriving park=$whileParked",
        )
        assertEquals(UxMode.DRIVING, whileDriving)
        assertEquals(UxMode.PARKED, whileParked)
    }

    @Test(timeout = 180_000)
    fun `a_park_drive_park_cycle_settles_on_PARKED_rather_than_a_stale_DRIVING`() {
        // The transition half of the proof: the binding is a per-call read (ADR-062 D3), so
        // each observation after a stimulus must eventually reflect the new truth — a binding
        // that cached or that observed a stale manager would strand DRIVING here.
        val adapter = adapter()
        val parkProbe = injectGear(GEAR_PARK)
        if (stimulusGated(parkProbe)) {
            logStimulusSkip("pre-cycle park", parkProbe)
            return
        }
        try {
            awaitState(adapter, UxMode.PARKED, "pre-cycle park")
            val driveOutput = injectGear(GEAR_DRIVE)
            awaitState(adapter, UxMode.DRIVING, "cycle drive ($driveOutput)")
            val parkOutput = injectGear(GEAR_PARK)
            val settled = awaitState(adapter, UxMode.PARKED, "cycle park ($parkOutput)")
            assertEquals(UxMode.PARKED, settled)
        } finally {
            injectGear(GEAR_PARK)
        }
    }

    private companion object {
        const val GEAR_PARK = 4
        const val GEAR_DRIVE = 8
    }
}
