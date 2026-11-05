package com.aurocopilot.aaos

import com.aurocopilot.domain.ProtectionLevel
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

    /**
     * ADR-131: an enforcing image will not boot if a priv-app declares a privileged permission its
     * allowlist does not name, so the dev-image allowlist and the manifest must agree exactly.
     */
    @Test
    fun `the dev-image allowlist names exactly the manifest's privileged permissions for this package`() {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        val root = dir ?: fail("no repository root above the working directory")
        val allowlist = Files.readString(root.resolve("aaos-shell/provisioning/privapp-permissions-aurocopilot.xml"))
        assertTrue("""<privapp-permissions package="com.aurocopilot.aaos">""" in allowlist)
        val allowed = Regex("""<permission\s+name="([^"]+)"""").findAll(allowlist).map { it.groupValues[1] }.toSet()
        val privileged = declared.filter { AaosPermissions.TIER[it] == ProtectionLevel.SIGNATURE_PRIVILEGED }.toSet()
        assertEquals(privileged, allowed)
    }

    @Test
    fun `the shell derives each grant from the capability's platform permission`() {
        val held = setOf(AaosPermissions.CAR_INFO, AaosPermissions.CAR_EXTERIOR_ENVIRONMENT)
        val state = PlatformShellPermissionState(holds = { it in held })
        assertEquals(true, state.granted("ENV_OUTSIDE_TEMPERATURE"))
        assertEquals(true, state.granted("INFO_FUEL_CAPACITY"))
        assertEquals(false, state.granted("VEHICLE_SPEED"), "CAR_SPEED not held")
        // The old defect: an id with no permission answered "granted". It is unknown now.
        assertNull(state.granted("AUDIO_VOLUME_CONTROL"))
        assertNull(state.granted("NOT_A_CAPABILITY"))
    }

    /** ADR-132 (ACR-G1): the signature tier answers from the platform's grant, in all three states. */
    @Test
    fun `the privileged answer is the platform's grant of the capability's permission`() {
        val provisioned = PlatformShellPermissionState(holds = { it == AaosPermissions.CONTROL_CAR_CLIMATE })
        assertEquals(true, provisioned.systemSignedOrOemAllowlisted("HVAC_TEMPERATURE_CONTROL"))
        assertEquals(false, provisioned.systemSignedOrOemAllowlisted("ENGINE_RPM"), "CAR_ENGINE_DETAILED not held")

        val stock = PlatformShellPermissionState(holds = { false })
        assertEquals(false, stock.systemSignedOrOemAllowlisted("HVAC_POWER_CONTROL"), "a stock install holds nothing")

        // No bound permission means nothing to ask the platform, even for a process that holds everything.
        val everything = PlatformShellPermissionState(holds = { true })
        assertNull(everything.systemSignedOrOemAllowlisted("AUDIO_VOLUME_CONTROL"))
        assertNull(everything.systemSignedOrOemAllowlisted("NOT_A_CAPABILITY"))
    }

    /** ADR-132: the gate's answer drives the classifier, so a stock install is refused for the right reason. */
    @Test
    fun `a listed privileged capability the install does not hold denies as needing a privileged install`() {
        val capability = com.aurocopilot.domain.VehicleCapability(
            schemaVersion = com.aurocopilot.domain.CURRENT_SCHEMA_VERSION,
            id = "HVAC_POWER_CONTROL",
            category = "HVAC",
            readable = true,
            writable = true,
            supported = true,
            protectionLevel = ProtectionLevel.SIGNATURE_PRIVILEGED,
            safetyLevel = com.aurocopilot.domain.SafetyLevel.NON_CRITICAL,
            grantableToThisApp = false,
            dataType = com.aurocopilot.domain.CapabilityDataType.BOOLEAN,
            unit = null,
            source = com.aurocopilot.domain.CapabilitySource.SYSTEM,
        )
        assertEquals(
            com.aurocopilot.domain.DenyReason.PERMISSION_REQUIRES_PRIVILEGED_INSTALL,
            com.aurocopilot.domain.classifyPermissionDenial(capability, PlatformShellPermissionState(holds = { false })),
        )
        assertNull(
            com.aurocopilot.domain.classifyPermissionDenial(
                capability,
                PlatformShellPermissionState(holds = { it == AaosPermissions.CONTROL_CAR_CLIMATE }),
            ),
            "held means no denial, and CarService still enforces each call",
        )
    }
}
