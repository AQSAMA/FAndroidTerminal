import com.android.build.api.dsl.LibraryExtension

plugins { alias(libs.plugins.android.library) }

val nativeNdk = libs.versions.ndk.get()
val nativeApi = libs.versions.minSdk.get().toInt()
val prootPrograms = listOf("libproot.so", "libproot_loader.so")
val prootJniLibs = layout.buildDirectory.dir("generated/prootJniLibs")

extensions.configure<LibraryExtension> {
    namespace = "io.github.aqsama.fandroidterminal.runtime"
    ndkVersion = nativeNdk
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
    sourceSets.getByName("main").jniLibs.srcDir(prootJniLibs.get().asFile)
    packaging.jniLibs {
        // Android installs these two executables in the native library directory.
        useLegacyPackaging = true
        keepDebugSymbols += prootPrograms.map { "**/$it" }
    }
}

dependencies {
    implementation(libs.coroutines.android)
    implementation(libs.compression.xz)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.runner)
}

// Use the same NDK as CMake, including when local.properties selects another SDK.
val ndkDirectory = androidComponents.sdkComponents.ndkDirectory
val buildProot = tasks.register<Exec>("buildProot") {
    val repo = rootProject.layout.projectDirectory
    val script = repo.file("scripts/build-proot-runtime.sh")
    val binaries = layout.buildDirectory.dir("generated/proot/arm64-v8a")
    inputs.files(
        script,
        repo.file("scripts/fetch_build_dependency.py"),
        repo.file("dependencies.lock.json"),
        repo.file("patches/proot-android.patch"),
    ).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(repo.dir("third_party/talloc")).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.property("androidNdk", nativeNdk)
    inputs.property("androidApi", nativeApi)
    // The script validates HEAD and archives the pinned commits, not mutable worktree files.
    for (component in listOf("proot", "libandroid-shmem")) {
        val checkout = repo.dir("third_party/$component")
        val revision = providers.exec {
            commandLine("git", "-C", checkout.asFile, "rev-parse", "--verify", "HEAD")
        }.standardOutput.asText
        inputs.property("${component}Revision", revision)
    }
    outputs.files(prootPrograms.map { name -> binaries.map { it.file(name) } })
    commandLine("bash", script.asFile, ndkDirectory.get().asFile, nativeApi.toString(), binaries.get().asFile)
}

// Never scan the build script's work directory for .so files left by interrupted builds.
val stageProot = tasks.register<Sync>("stageProot") {
    from(buildProot) { into("arm64-v8a") }
    into(prootJniLibs)
}
tasks.named("preBuild") { dependsOn(stageProot) }

// Keep service-owned installer recovery checks in the existing CI verification command.
tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    finalizedBy(":core:sessions:testDebugUnitTest", ":core:terminal:testDebugUnitTest")
}
