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
// Phase 0.2 Part 27: :tooling (L5 — Tool/Action) holds the deterministic tool protocol
// (Sprint 2, roadmap §20): frozen MVP Tool Catalog (spec §3.1), Tool Registry, Intent
// Validator, Command Lifecycle (spec §13.1), and mock SLM output. Depends on :domain only.
include(":tooling")
// Phase 0.2 Part 27: :vehicle-integration (L8) holds the VehicleAdapter implementations
// (Mock/AAOS/OEM). Created in Sprint 1 with the pure-Kotlin MockVehicleAdapter only;
// the android.car-dependent AAOSVehicleAdapter is Sprint 3 scope (roadmap §21).
include(":vehicle-integration")
// Phase 0.2 Part 27: :agent (L3 — Agent/Conversation) holds the conversation manager,
// context assembler, model runtime (LocalModelProvider port per spec §12), and the
// structured-generation path. Sprint 4 scope (roadmap §22). Depends on :tooling and
// :domain only (:memory/:rag are Sprint 5 and not part of the classpath yet); it must
// never depend on :vehicle-integration.
include(":agent")
