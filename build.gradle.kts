// Top-level build file
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    kotlin("jvm") version "2.2.10" apply false
    alias(libs.plugins.kotlin.compose) apply false
    id("org.jetbrains.compose") version "1.9.3" apply false
    alias(libs.plugins.ksp) apply false
}
