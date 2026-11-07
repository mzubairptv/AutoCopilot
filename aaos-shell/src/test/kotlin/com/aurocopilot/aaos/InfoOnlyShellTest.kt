package com.aurocopilot.aaos

import com.aurocopilot.domain.analytics.VehicleDataOrigin
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-135 (ACR-H3): the shell half of the INFO_ONLY build — which vehicle binding each build constructs,
 * and source guards for the two Android 10 (API 29) defects this rung fixed. The guards read source text
 * because both defects are invisible on the JVM and on every API 31+ device: they only bite on API 29/30.
 */
class InfoOnlyShellTest {

    @Test
    fun `only an INFO_ONLY build constructs the vehicle-less adapter`() {
        assertNotNull(infoOnlyAdapterFor(VehicleDataOrigin.INFO_ONLY))
        for (origin in listOf(VehicleDataOrigin.PLATFORM, VehicleDataOrigin.SIMULATED, VehicleDataOrigin.OBD_ADAPTER)) {
            assertNull(infoOnlyAdapterFor(origin), "$origin must not bind 'no vehicle'")
        }
    }

    @Test
    fun `an INFO_ONLY build never constructs the simulator, whatever scenario it names`() {
        for (scenario in listOf("STANDARD", "LOW_FUEL", "LOW_OIL")) {
            assertNull(simulatorFor(VehicleDataOrigin.INFO_ONLY, scenario), scenario)
        }
    }

    @Test
    fun `the INFO_ONLY chip has its own resources and tag - never the simulated chip's`() {
        assertTrue(R.string.shell_data_info_only != R.string.shell_data_simulated)
        assertTrue(R.string.shell_a11y_data_info_only != R.string.shell_a11y_data_simulated)
        assertTrue(INFO_ONLY_CHIP_TEST_TAG != SIMULATED_DATA_CHIP_TEST_TAG)
    }

    /**
     * API 29: `createOnDeviceSpeechRecognizer` / `isOnDeviceRecognitionAvailable` are API 31. They may appear
     * only after an Android 13 guard, so an Android 10 unit states "voice needs Android 13" and never
     * reaches a NoSuchMethodError.
     */
    @Test
    fun `the API 31 speech-recognizer calls are reachable only behind an Android 13 guard`() {
        val source = read("aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AndroidSpeechRecognitionEngine.kt")
        val start = source.indexOf("SpeechRecognizer.createOnDeviceSpeechRecognizer(")
        assertTrue(start > 0, "the recognizer call moved — update this guard")
        val enclosing = source.substring(0, start).substringAfterLast("fun ")
        assertTrue(enclosing.startsWith("startRecognizer("), "createOnDeviceSpeechRecognizer must live in startRecognizer")
        val annotation = source.substring(0, start).substringAfterLast("@androidx.annotation.RequiresApi(", missingDelimiterValue = "")
        assertTrue(annotation.startsWith("android.os.Build.VERSION_CODES.TIRAMISU)"), "startRecognizer must be @RequiresApi(TIRAMISU)")
        val recognize = source.substringAfter("override fun recognize(").substringBefore("@androidx.annotation.RequiresApi")
        assertTrue("SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU" in recognize, "recognize must return early below Android 13")
        assertTrue("SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU" in recognize, "the posted block must re-check the level")
        val available = source.substringAfter("override fun unavailableReason()").substringBefore("override fun recognize(")
        assertTrue(
            available.indexOf("VERSION_CODES.TIRAMISU") in 0 until available.indexOf("isOnDeviceRecognitionAvailable"),
            "unavailableReason must answer below Android 13 before asking the API 31 recognizer",
        )
    }

    /**
     * API 29: below API 30 the platform's LocationListener declares onStatusChanged / onProviderEnabled /
     * onProviderDisabled ABSTRACT. A SAM lambda implements only onLocationChanged and throws
     * AbstractMethodError when the driver turns GPS off with GPS speed on. An object must override all four.
     */
    @Test
    fun `the GPS listener overrides every callback Android 10 calls`() {
        val source = read("aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AndroidMotionSensorSource.kt")
        // The SAM form is `= LocationListener { fix -> ... }`; the object form is `= object : LocationListener {`.
        assertFalse(Regex("=\\s*LocationListener\\s*\\{").containsMatchIn(source), "no SAM-lambda LocationListener")
        val listener = source.substringAfter("object : LocationListener {", missingDelimiterValue = "")
        assertTrue(listener.isNotEmpty(), "the GPS listener must be an object : LocationListener")
        for (callback in listOf("onLocationChanged(", "onStatusChanged(", "onProviderEnabled(", "onProviderDisabled(")) {
            assertTrue("override fun $callback" in listener, "missing $callback")
        }
    }

    // ---- ADR-135 D4.3: no permission prompt and no recording when voice cannot work ----------------

    @Test
    fun `voice is unavailable for the head-unit builds on the platform recognizer below Android 13`() {
        // ACR-H5 (ADR-137): the OBD build reaches Android 10 too, so it shares INFO_ONLY's rule.
        for (origin in listOf(VehicleDataOrigin.INFO_ONLY, VehicleDataOrigin.OBD_ADAPTER)) {
            for (sdk in listOf(29, 30, 31, 32)) {
                assertTrue(voiceInputUnavailable(origin, com.aurocopilot.app.engine.AsrBinding.PLATFORM_ON_DEVICE, sdk), "$origin API $sdk")
            }
            for (sdk in listOf(33, 34, 35, 36)) {
                assertFalse(voiceInputUnavailable(origin, com.aurocopilot.app.engine.AsrBinding.PLATFORM_ON_DEVICE, sdk), "$origin API $sdk")
            }
        }
        // The vehicle builds start at Android 15 and keep their behaviour at every level.
        for (origin in listOf(VehicleDataOrigin.PLATFORM, VehicleDataOrigin.SIMULATED)) {
            for (sdk in 29..36) {
                assertFalse(voiceInputUnavailable(origin, com.aurocopilot.app.engine.AsrBinding.PLATFORM_ON_DEVICE, sdk), "$origin API $sdk")
            }
        }
        // A non-platform recognizer is not the platform's Android 13 limit.
        for (binding in com.aurocopilot.app.engine.AsrBinding.entries.filter { it != com.aurocopilot.app.engine.AsrBinding.PLATFORM_ON_DEVICE }) {
            assertFalse(voiceInputUnavailable(VehicleDataOrigin.INFO_ONLY, binding, 29), "$binding")
        }
    }

    @Test
    fun `the mic press checks voice availability before any permission request or capture`() {
        val activity = read("aaos-shell/src/main/kotlin/com/aurocopilot/aaos/AuroCopilotActivity.kt")
        val press = activity.substringAfter("internal fun onMicPressed() {").substringBefore("\n    }")
        assertTrue(press.indexOf("voiceInputBlocked()") in 0 until press.indexOf("micPressAction("), "onMicPressed must check first")
        val start = activity.substringAfter("private fun startMicInteraction() {").substringBefore("\n    }")
        assertTrue(start.indexOf("voiceInputBlocked()") in 0 until start.indexOf("beginPushToTalk()"), "startMicInteraction must check first")
        val blocked = activity.substringAfter("private fun voiceInputBlocked(): Boolean {").substringBefore("\n    }")
        assertTrue("shell_mic_voice_unavailable" in blocked, "the press must state why")
        assertFalse("requestMicPermission" in blocked || "beginPushToTalk" in blocked, "the blocked path asks and records nothing")
    }

    // Line endings normalised: a Windows checkout must not turn a guard into a false failure.
    private fun read(relative: String): String =
        String(Files.readAllBytes(repoRoot.resolve(relative)), Charsets.UTF_8).replace("\r\n", "\n")

    private val repoRoot: Path by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        dir ?: fail("no repository root above the working directory")
    }
}
