plugins { alias(libs.plugins.android.library) }

android {
    namespace = "io.github.aqsama.fandroidterminal.sessions"
    buildFeatures { aidl = true }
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
