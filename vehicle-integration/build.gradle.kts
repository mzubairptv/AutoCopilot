import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Phase 0.2 Part 27: :vehicle-integration (L8) is the module that holds VehicleAdapter
// implementations (Mock/AAOS/OEM) and is the ONLY module that may ever import android.car.
// In Sprint 1 it contained only the pure-Kotlin MockVehicleAdapter; Sprint 3 (roadmap §21)
// adds the android.car-dependent AAOSVehicleAdapter, the Fake VHAL (FakeVehicleHardware,
// feasibility §5), and the CarPropertyManager integration path.
//
// android.car is NOT in the public SDK (feasibility §13-14). For local Gradle builds the
// module compiles against a BUILD-TIME-ONLY stub source set (`carStubs`, see below) that we
// own; the stub classes are never packaged into the module jar, and on an AAOS emulator
// image the real android.car classes (provided by the system image) satisfy the same
// symbols at runtime. The stub source set must never leak into any other module.
//
// `api` for :domain so that consumers of the mock/AAOS adapters see the :domain types used
// in their signatures.
val carStubs = sourceSets.create("carStubs") {
    // Kotlin stubs live in src/carStubs/kotlin; the android.car.Car stub is JAVA SOURCE
    // (src/carStubs/java) because binary parity is load-bearing: a Kotlin companion-object
    // static compiles Kotlin call sites to Companion dispatch, which the real Java class
    // does not serve — a Java stub makes call sites emit true invoke-static (see Car.java).
    java.srcDirs("src/carStubs/java")
    // BUILD-TIME-ONLY: compileOnly for main, test-classpath-only for tests.
}

sourceSets {
    named("main") {
        // Resolve the android.car imports at compile time WITHOUT packaging the stubs:
        // compileClasspath only — the jar task packages main's output, which excludes
        // carStubs entirely.
        compileClasspath += carStubs.output
    }
}

dependencies {
    api(project(":domain"))
    // ACR-P1 (ADR-116): the ELM327 command policy and reply cleaner — ONE copy, in :domain-analytics
    // (pure Kotlin, itself :domain-only, so no cycle). ModuleBoundaryTest pins both the edge and the
    // import scope: only com.aurocopilot.domain.analytics.Obd* may be used from here.
    implementation(project(":domain-analytics"))
    // Test-only: Sprint 3's JVM tests drive the CarPropertyManager path through a test
    // double that SUBCLASSES the stub CarPropertyManager, so the stub classes must be on
    // the test compile AND runtime classpath. Still build-time-only — nothing outside
    // :vehicle-integration sees them.
    testImplementation(carStubs.output)
    testImplementation(libs.kotlin.test)
    // TEST-ONLY (mirrors :tooling's own testImplementation(project(":vehicle-integration"))):
    // the roadmap §21 architectural proof must run the SAME deterministic L5 pipeline as
    // Sprint 2 (ToolRegistry / IntentValidator / mock SLM / CommandLifecycleTracker) against
    // the AAOS adapter. :tooling stays OUT of the production classpath of this module —
    // the Part 27 dependency direction is untouched.
    testImplementation(project(":tooling"))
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
