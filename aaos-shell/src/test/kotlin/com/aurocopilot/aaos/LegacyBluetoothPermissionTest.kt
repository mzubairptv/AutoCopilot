package com.aurocopilot.aaos

import java.nio.file.Files
import java.nio.file.Paths
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ACR-H5 (ADR-137): the OBD build on Android 10 and 11 uses the legacy BLUETOOTH permission, and only there. */
class LegacyBluetoothPermissionTest {

    private val shell = generateSequence(Paths.get(System.getProperty("user.dir")).toAbsolutePath()) { it.parent }
        .first { Files.exists(it.resolve("settings.gradle.kts")) }
        .resolve("aaos-shell")

    @Test
    fun `Android 12 and later ask for BLUETOOTH_CONNECT, Android 10 and 11 use BLUETOOTH`() {
        for (sdk in 31..36) assertEquals(android.Manifest.permission.BLUETOOTH_CONNECT, bluetoothPermissionFor(sdk), "API $sdk")
        for (sdk in 29..30) assertEquals(android.Manifest.permission.BLUETOOTH, bluetoothPermissionFor(sdk), "API $sdk")
    }

    @Test
    fun `below Android 12 there is nothing to ask for at run time`() {
        for (sdk in 29..30) assertFalse(bluetoothNeedsRuntimeRequest(sdk), "API $sdk")
        for (sdk in 31..36) assertTrue(bluetoothNeedsRuntimeRequest(sdk), "API $sdk")
    }

    @Test
    fun `the legacy permission stops at Android 11 and is declared nowhere but the OBD overlay`() {
        val overlay = shell.resolve("src/obdLegacyBluetooth/AndroidManifest.xml").readText()
        assertTrue(Regex("""android\.permission\.BLUETOOTH"\s+android:maxSdkVersion="30"""").containsMatchIn(overlay), overlay)
        // Only the declared permissions count; the file's own comment names what it does not ask for.
        val declared = Regex("""<uses-permission[^>]*android:name="([^"]+)"""").findAll(overlay).map { it.groupValues[1] }.toList()
        assertEquals(listOf("android.permission.BLUETOOTH"), declared, "the overlay declares exactly one permission")
        val main = shell.resolve("src/main/AndroidManifest.xml").readText()
        assertFalse(Regex("""android\.permission\.BLUETOOTH"""").containsMatchIn(main), "the main manifest must not declare legacy BLUETOOTH")
        val build = shell.resolve("build.gradle.kts").readText()
        assertTrue(Regex("""if \(resolvedVehicleSource == "OBD_ADAPTER"\) \{\s+androidComponents""").containsMatchIn(build), "overlay is OBD-only")
    }
}
