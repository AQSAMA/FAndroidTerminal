plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val buildCode = providers.environmentVariable("VERSION_CODE")
    .orElse(providers.environmentVariable("GITHUB_RUN_NUMBER").map { (1000 + it.toInt()).toString() })
    .orElse("1").get().toInt().also { require(it in 1..2_100_000_000) }
val commit = providers.environmentVariable("BUILD_COMMIT").orElse("local").get()
    .also { require(it.matches(Regex("[a-zA-Z0-9-]{1,40}"))) }
val releaseVersion = providers.environmentVariable("VERSION_NAME").orElse("0.1.0").get()
    .also { require(it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")) && it.length <= 100) }
val pullRequest = providers.environmentVariable("BUILD_PR").orElse("").get()
    .also { require(it.matches(Regex("[0-9]{0,10}"))) }

// Keep the generator output accessible to the browser integration test, but don't
// package its entire directory: a previous SDK may have left unrelated files there.
val unkernelAssets = layout.buildDirectory.dir("generated/unkernelAssets")
val packagedWebAssets = layout.buildDirectory.dir("generated/packagedWebAssets")
val prepareUnkernel = tasks.register<Exec>("prepareUnkernel") {
    val script = rootProject.file("scripts/prepare_unkernel.py")
    inputs.file(script)
    outputs.dir(unkernelAssets)
    commandLine("python3", script, unkernelAssets.get().asFile)
}
val stageUnkernel = tasks.register<Sync>("stageUnkernel") {
    val required = listOf(
        "web.mjs", "core.mjs", "xterm.mjs", "xterm.css", "addon-fit.mjs",
        "unkernel-license.txt", "unkernel-notices.txt", "xterm-license.txt", "fit-license.txt",
    ).map { "unkernel/$it" }
    // An include pattern alone would silently tolerate a missing license.
    required.forEach { path -> inputs.file(unkernelAssets.map { it.file(path) }) }
    from(prepareUnkernel) { include(required) }
    includeEmptyDirs = false
    into(packagedWebAssets)
}

android {
    namespace = "io.github.aqsama.fandroidterminal"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        applicationId = "io.github.aqsama.fandroidterminal"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = 36
        versionCode = buildCode
        versionName = releaseVersion
        buildConfigField("String", "BUILD_COMMIT", "\"$commit\"")
        buildConfigField("String", "BUILD_PR", "\"$pullRequest\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = null
            matchingFallbacks += "release"
        }
    }
    sourceSets.getByName("main").assets.srcDir(packagedWebAssets.get().asFile)
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    testOptions {
        animationsDisabled = true
        // JVM screenshots (Robolectric + Roborazzi): ./gradlew :app:testDebugUnitTest --tests '*Screenshots*' -Proborazzi.record
        unitTests.isIncludeAndroidResources = true
        unitTests.all { test ->
            test.systemProperty("roborazzi.test.record", providers.gradleProperty("roborazzi.record").isPresent.toString())
            test.systemProperty("roborazzi.output.dir", rootProject.layout.buildDirectory.dir("screenshots").get().asFile.path)
        }
    }
}
tasks.named("preBuild") { dependsOn(stageUnkernel) }

dependencies {
    implementation(libs.shizuku.provider)
    implementation(project(":core:designsystem"))
    implementation(project(":core:terminal"))
    implementation(project(":core:sessions"))
    implementation(project(":core:runtime"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.core)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.coroutines.android)
    debugImplementation(libs.compose.tooling)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.test)
    testImplementation(libs.androidx.test.ext)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    debugImplementation(libs.compose.test.manifest)
}
