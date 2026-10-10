package com.aurocopilot.aaos

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Plan I-11: every car permission the manifest DECLARES has a protection tier in
 * [CarPermissionProtection]. An id missing from the table falls to "not platform-derivable", which
 * the shell answers as granted — so a manifest entry added without a tier (exactly what the
 * analytics device pass did with three of them) quietly widens the shell's own gate.
 */
class CarPermissionProtectionTest {

    private val manifest: String by lazy {
        var dir: Path? = Paths.get(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) dir = dir.parent
        val root = dir ?: fail("no repository root above the working directory")
        Files.readString(root.resolve("aaos-shell/src/main/AndroidManifest.xml"))
    }

    @Test
    fun `every declared car permission has a protection tier`() {
        val declared = Regex("""<uses-permission\s+android:name="(android\.car\.permission\.[A-Z_]+)"""")
            .findAll(manifest).map { it.groupValues[1] }.toList()
        assertTrue(declared.isNotEmpty(), "the manifest declares car permissions")
        val untiered = declared.filter { CarPermissionProtection.of(it) == null }
        assertTrue(untiered.isEmpty(), "car permissions with no tier: $untiered")
    }

    @Test
    fun `the tiers are the platform's`() {
        assertEquals(CarPermissionProtection.NORMAL, CarPermissionProtection.of("android.car.permission.CAR_INFO"))
        assertEquals(CarPermissionProtection.DANGEROUS, CarPermissionProtection.of("android.car.permission.CAR_SPEED"))
        assertEquals(CarPermissionProtection.DANGEROUS, CarPermissionProtection.of("android.car.permission.CAR_ENERGY"))
        assertEquals(CarPermissionProtection.SIGNATURE_PRIVILEGED, CarPermissionProtection.of("android.car.permission.CAR_POWERTRAIN"))
        assertEquals(CarPermissionProtection.SIGNATURE_PRIVILEGED, CarPermissionProtection.of("android.car.permission.CAR_ENGINE_DETAILED"))
        assertEquals(CarPermissionProtection.SIGNATURE_PRIVILEGED, CarPermissionProtection.of("android.car.permission.CONTROL_CAR_CLIMATE"))
        assertNull(CarPermissionProtection.of("android.car.permission.NOT_DECLARED"))
    }
}
