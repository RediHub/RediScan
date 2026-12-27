plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// AGP 9's built-in Kotlin support (default since 9.0, replaces the classic
// org.jetbrains.kotlin.android plugin) ships with a bundled Kotlin Gradle
// Plugin (2.2.10 as of AGP 9.2). This override bumps it to the version we
// actually want (matches gradle/libs.versions.toml's `kotlin` entry, which
// also pins the compose-compiler and ksp plugin versions below).
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}
