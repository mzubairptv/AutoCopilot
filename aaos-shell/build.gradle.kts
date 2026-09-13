plugins {
    // AGP 9 provides BUILT-IN Kotlin support on Android modules (it registers the `kotlin`
    // extension itself) — org.jetbrains.kotlin.android/jvm must NOT be applied alongside it
    // (ADR-029 D2). Only the Compose compiler plugin is added on top.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose.compiler)
}

android {
    namespace = "com.aurocopilot.aaos"
    // compileSdk 37: Compose BOM 2026.09 artifacts (runtime 1.12.x) require APIs 37+ at
    // compile time. Independent of minSdk/targetSdk 35 (the Automotive API-35 image).
    compileSdk = 37

    defaultConfig {
        applicationId = "com.aurocopilot.aaos"
        minSdk = 35            // the Automotive API-35 image is the dev rung (ADR-029)
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-sprint16"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    packaging {
        resources.excludes += "META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    // The portable composition root (ADR-029 D1): the shell CONSTRUCTS AuroCopilotGraph
    // with the real AAOS rung; every frozen layer comes through :app's transitive deps.
    implementation(project(":app"))
    implementation(project(":vehicle-integration"))
    implementation(project(":ui"))

    // Compose via the BOM; the shell is a deliberately thin L1 surface (ADR-029 D4).
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)

    // NO android.car on this module's classpath — deliberately. The shell binds the real
    // CarService rung through `:vehicle-integration`'s `aaosVehicleAdapterFromContext`,
    // which returns `:domain`'s VehicleAdapter port and consumes android.car entirely
    // inside that module (Phase 0.2 Part 27 / ADR-010: :vehicle-integration is the ONLY
    // module allowed to depend on android.car; freeze principle 8). The android.car jar
    // pulled from the runtime image (ADR-029 D3) therefore has no consumer here — see the
    // ADR-029 amendment note on why the compileOnly dependency was dropped.
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
