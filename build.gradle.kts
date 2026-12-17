import com.android.build.api.dsl.LibraryExtension

buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // Keep AGP's built-in Kotlin and the Compose compiler on the same catalog pin.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Only our core libraries share this contract. The termlib adapter has its own min SDK.
val coreCompileSdk = libs.versions.compileSdk.get().toInt()
val coreMinSdk = libs.versions.minSdk.get().toInt()
project(":core").subprojects {
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk = coreCompileSdk
            defaultConfig.minSdk = coreMinSdk
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
        }
    }
}
