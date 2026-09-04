pluginManagement {
    repositories {
        // Needed by later sprints (vehicle-integration / AAOS); unused until AGP is applied.
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AuroCopilot"

include(":domain")
include(":testing")
// Phase 0.2 Part 27: :vehicle-integration (L8) holds the VehicleAdapter implementations
// (Mock/AAOS/OEM). Created in Sprint 1 with the pure-Kotlin MockVehicleAdapter only;
// the android.car-dependent AAOSVehicleAdapter is Sprint 3 scope (roadmap §21).
include(":vehicle-integration")
