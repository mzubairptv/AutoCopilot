import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Keep the Java compile tasks aligned with the Kotlin jvmTarget (17); see :domain note.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // Testing sits above :domain in the dependency direction (roadmap §16).
    implementation(project(":domain"))
    implementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test)
}
