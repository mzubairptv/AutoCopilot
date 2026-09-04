import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :vehicle-integration (L8) is the module that holds VehicleAdapter
// implementations (Mock/AAOS/OEM) and is the ONLY module that may ever import android.car.
// In Sprint 1 it contains only the pure-Kotlin MockVehicleAdapter; the android.car-dependent
// AAOSVehicleAdapter arrives in Sprint 3 (roadmap §21). `api` so that consumers of the mock
// see the :domain types used in its signatures.
dependencies {
    api(project(":domain"))
    testImplementation(libs.kotlin.test)
}

// Keep the Java compile tasks aligned with the Kotlin jvmTarget (17); see :domain note.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
