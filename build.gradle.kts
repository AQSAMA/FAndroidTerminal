// Android modules inherit the same plugin toolchain; this root produces no artifacts.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // Also pinned in libs.versions.toml. AGP's built-in Kotlin support loads it here.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}
