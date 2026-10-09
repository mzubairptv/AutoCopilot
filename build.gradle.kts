plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    // Sprint 16 (ADR-029): Android toolchain declared at the root (apply false) so the
    // version resolves once; applied for real only in :aaos-shell.
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose.compiler) apply false
    // Review pass 2026-10-04 (REVIEW_AND_FEATURE_PLAN D3): detekt, REPORT-ONLY. Applied to
    // the ROOT project alone, scanning every module's sources through one aggregate task —
    // it deliberately attaches to NO module's `check`, so `./gradlew test` and the CI gate
    // are byte-identical to before this line existed (announced per ADR-065 D8: a new
    // library is recorded because no guard polices it). Run it with `./gradlew detekt`;
    // findings are review input, never a build failure (ignoreFailures below).
    alias(libs.plugins.detekt)
}

detekt {
    // Report-only posture: a finding never fails the task, and no lifecycle task depends on
    // this one — both halves are what "report-only" means here, and dropping either turns a
    // review instrument into an unannounced gate.
    ignoreFailures = true
    buildUponDefaultConfig = true
    // Every module's sources, main + test, from the one root task (the plugin's default
    // source set is the root project's own src/, which this repo does not have).
    source.setFrom(
        files(
            fileTree("domain/src") { include("**/*.kt") },
            fileTree("domain-analytics/src") { include("**/*.kt") },
            fileTree("tooling/src") { include("**/*.kt") },
            fileTree("agent/src") { include("**/*.kt") },
            fileTree("agent-analytics/src") { include("**/*.kt") },
            fileTree("memory/src") { include("**/*.kt") },
            fileTree("rag/src") { include("**/*.kt") },
            fileTree("voice/src") { include("**/*.kt") },
            fileTree("vehicle-integration/src") { include("**/*.kt") },
            fileTree("vehicle-integration-analytics/src") { include("**/*.kt") },
            fileTree("safety/src") { include("**/*.kt") },
            fileTree("ui/src") { include("**/*.kt") },
            fileTree("ui-analytics/src") { include("**/*.kt") },
            fileTree("app/src") { include("**/*.kt") },
            fileTree("aaos-shell/src") { include("**/*.kt") },
        )
    )
}
