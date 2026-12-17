plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.aqsama.fandroidterminal.terminal"
    buildFeatures { compose = true }
}

dependencies {
    api(project(":termlib"))
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    implementation(libs.compose.foundation)
    testImplementation(libs.junit)
}
