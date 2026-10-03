import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    // Depends on :domain only — bottom of the analytics dependency graph. Time types are
    // java.time (Instant/Duration): the port shapes use them, so no kotlinx-datetime edge.
    implementation(project(":domain"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlin.test)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Keep the Kotlin target aligned with the Java compile tasks (17), same check the
// other JVM modules carry (see :domain note).
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}