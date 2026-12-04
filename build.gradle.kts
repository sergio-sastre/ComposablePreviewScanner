// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.jetbrains.kotlin.android) apply false
    alias(libs.plugins.jetbrains.kotlin.jvm) apply false
    alias(libs.plugins.jetbrains.kotlin.plugin.compose) apply false
    alias(libs.plugins.roborazzi) apply false
    alias(libs.plugins.paparazzi) apply false
    alias(libs.plugins.testify) apply false
    alias(libs.plugins.metalava) apply false
}

apply(from = "gradle/android-api-check.gradle.kts")