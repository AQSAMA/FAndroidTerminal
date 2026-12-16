plugins { alias(libs.plugins.android.library) }
android {
    namespace = "io.github.aqsama.fandroidterminal.sessions"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    api(libs.shizuku.api)
    api(project(":core:terminal"))
    // Public session signatures include ExecutionMode, SessionTransport and ShellSpec.
    api(project(":core:runtime"))
    implementation(libs.androidx.core)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
