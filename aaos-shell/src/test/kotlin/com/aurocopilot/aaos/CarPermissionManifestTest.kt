package com.aurocopilot.aaos

import com.aurocopilot.vehicleintegration.aaos.AaosCapabilityCatalog
import com.aurocopilot.vehicleintegration.aaos.AaosPermissions
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * ADR-095 (replaces CarPermissionProtectionTest). The manifest and the catalog agree: every
 * permission a binding is read under is declared (an undeclared one could never be held — the
 * outside temperature and the charge port were exactly that), and every declared car permission
 * has an AOSP tier. The shell derives grants from the catalog's permission, never from a
 * capability id looked up in a permission table.
 */
class CarPermissionManifestTest {

    private val manifest: String by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        val root = dir ?: fail("no repository root above the working directory")
        Files.readString(root.resolve("aaos-shell/src/main/AndroidManifest.xml"))
    }

    private val declared: Set<String> by lazy {
        Regex("""<uses-permission\s+android:name="(android\.car\.permission\.[A-Z_]+)"""")
            .findAll(manifest).map { it.groupValues[1] }.toSet()
    }

    @Test
    fun `every permission a binding is read under is declared in the manifest`() {
        val catalog = AaosCapabilityCatalog.DEFAULT
        val missing = (catalog.bindings + catalog.vendorContextBindings).map { it.readPermission }.toSet() - declared
        assertEquals(emptySet(), missing, "bindings read under undeclared permissions")
    }

    @Test
    fun `every declared car permission has an AOSP tier`() {
        assertTrue(declared.isNotEmpty())
        assertEquals(emptySet(), declared - AaosPermissions.TIER.keys, "declared car permissions with no tier")
    }

    @Test
    fun `the shell derives each grant from the capability's platform permission`() {
        val held = setOf(AaosPermissions.CAR_INFO, AaosPermissions.CAR_EXTERIOR_ENVIRONMENT)
        val state = PlatformShellPermissionState(holds = { it in held })
        assertEquals(true, state.granted("ENV_OUTSIDE_TEMPERATURE"))
        assertEquals(true, state.granted("INFO_FUEL_CAPACITY"))
        assertEquals(false, state.granted("VEHICLE_SPEED"), "CAR_SPEED not held")
        assertNull(state.systemSignedOrOemAllowlisted("ENGINE_RPM"), "signature tier stays UNKNOWN (ADR-052 D4)")
        // The old defect: an id with no permission answered "granted". It is unknown now.
        assertNull(state.granted("AUDIO_VOLUME_CONTROL"))
        assertNull(state.granted("NOT_A_CAPABILITY"))
    }
}
