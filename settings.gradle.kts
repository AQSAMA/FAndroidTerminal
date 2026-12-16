pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // Do not allow a module or fetched source tree to extend this repository list.
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "FAndroidTerminal"
include(
    ":app",
    ":core:designsystem",
    ":core:terminal",
    ":core:runtime",
    ":core:sessions",
    ":termlib",
)

// Use the app-owned adapter; never execute the fetched project's Gradle scripts.
project(":termlib").apply {
    projectDir = file("third_party/termlib/lib")
    buildFileName = "../../termlib.gradle.kts"
}
