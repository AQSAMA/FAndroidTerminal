# Development and verification

## Reproducible local setup

Use Linux or macOS for the shell/native build, with Git, Bash, Python 3.9 or newer,
GNU make/standard native build tools, and a **JDK 17**. The repository uses
Gradle 9.8.1 with a checked-in distribution digest, AGP 9.4.1, Kotlin/Compose
compiler 2.4.20 and Material 3 1.5.0-beta01. AGP handles Kotlin; do not add a
second Kotlin Android plugin. The app uses compile SDK 37, target SDK 36 and
min SDK 29.

```sh
sdkmanager 'platforms;android-37.0' 'build-tools;37.0.0' 'ndk;28.2.13676358' 'cmake;3.22.1' 'platform-tools'
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
scripts/bootstrap.sh
./gradlew :app:assembleDebug
```

Use `local.properties` for a machine-specific SDK path only when needed. Keep it
untracked. Bootstrap stages exact termlib, PRoot and libandroid-shmem commits into
ignored directories and doesn't overwrite local changes. The app compiles its own
termlib adapter. The PRoot build uses pinned archives rather than dirty worktrees.
Builds also generate WebView assets by fetching and checking the exact unkernel
SDK and xterm JavaScript archives; there is no npm installation or lifecycle
script. The VM kernel and Alpine data are verified downloads at first use, not
bundled in the APK. User study snapshots under `references/` are optional,
ignored and never required by CI.

## Verification layers

| Run or inspect | Confirms | Does not confirm |
| --- | --- | --- |
| Repository checker and Python suites | Lock/notice hygiene, offline artifact and shell fixtures, mocked release failure ordering | Real signing keys, external GitHub settings, or a published release |
| Native Linux host check | Real JNI PTY creation, byte transport, resize, signal/exit and native ownership helpers | Android policy, IME, OEM background limits or Android root-chroot |
| Debug/Preview assembly, lint, JVM tests | Android resource/compile checks, tested host logic and package build | Tap/drag behavior, hardware permissions, runtime on a phone |
| Robolectric/Roborazzi | Rendered Compose layouts with sample terminal cells and fixture data | Real PTY or WebView integration, focus, animation and accessibility |
| Chromium VM integration | Real guest boot, package operations, disk sync/retry and offline reopen in Chromium | Android WebView/IME, the native download interceptor or OEM storage/process behavior |
| Authorized instrumentation and phone acceptance | Flows actually exercised on the stated target and APK | Other devices, builds or untested paths |

```sh
python3 scripts/check_repository.py
python3 -m unittest discover -s tests -v
scripts/test-native-host.sh
./gradlew :core:runtime:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assemblePreview
./gradlew :app:testDebugUnitTest --tests '*Screenshots*' -Proborazzi.record
```

The host PTY check needs Linux, a C compiler and `JAVA_HOME` for a full JDK.
Captures land in `build/screenshots/`. Native output and sample data must be
identified when reporting screenshots. Verify transitive native libraries before
claiming 16 KiB page-size support for a full APK.

For the VM, use [the browser integration test](../tests/unkernel-browser.cjs)
with Playwright, a JSPI-capable Chromium and the exact Release assets specified
in `UnkernelImage.kt`. Generate its SDK files with
`python3 scripts/prepare_unkernel.py app/build/generated/unkernelAssets`.
The browser test verifies those pinned images and uses the official Alpine
mirror for real package operations. It is not an offline test or a phone run.

## Device checks and delivery

Use [the physical checklist](phone-acceptance.md) on an authorized phone with
a dedicated Debug or signed Preview build. Record its version/commit, Android
version, ABI, IME and WebView build. Do not uninstall an existing installation or
reset app data just to work around mismatched signing. On an authorized test
device the connected suites are
`./gradlew :core:runtime:connectedDebugAndroidTest :app:connectedDebugAndroidTest`.
No emulator is needed for local work. Device CI runs only when explicitly
requested by a maintainer; see [releases](releases.md).

`BUILD_COMMIT` identifies the built source and must agree with Git when packing
CI artifacts. `BUILD_PR` identifies the PR. Local version code defaults to 1;
CI uses 1000 plus the Android CI workflow run number. `VERSION_CODE` and
`VERSION_NAME` are explicit for Production. Keep credentials, APKs, caches and
local SDK paths out of Git. Record any adapted source and revision in
[reuse-map.md](reuse-map.md), `dependencies.lock.json` and the notices.

## Rebuild scope and benchmarks

See [the baseline inventory, verifier and host measurements](rebuild-evidence.md).
