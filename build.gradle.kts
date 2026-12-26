// Hearth for Android -- the root build. Every module declares its own plugins from the version catalog
// (gradle/libs.versions.toml); nothing is configured here so a fork can read each module on its own.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}
