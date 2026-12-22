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

// Bootstrap supplies source, not a build. Never fall back to the fetched Gradle scripts.
val terminalSources = rootDir.canonicalFile.resolve("third_party/termlib/lib")
val terminalAdapter = rootDir.canonicalFile.resolve("third_party/termlib.gradle.kts")
check(terminalSources.canonicalFile == terminalSources &&
    terminalSources.resolve("src/main/cpp/CMakeLists.txt").isFile) {
    "Missing or unsafe termlib checkout. Run scripts/bootstrap.sh before Gradle."
}
check(terminalAdapter.canonicalFile == terminalAdapter && terminalAdapter.isFile) {
    "Expected the repository's third_party/termlib.gradle.kts adapter."
}
project(":termlib").apply {
    projectDir = terminalSources
    buildFileName = terminalAdapter.relativeTo(terminalSources).invariantSeparatorsPath
}
