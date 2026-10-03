plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    // Sprint 16 (ADR-029): Android toolchain declared at the root (apply false) so the
    // version resolves once; applied for real only in :aaos-shell.
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose.compiler) apply false
}
