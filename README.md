# FAndroidTerminal

Run a one-off Android check, repeat a project command, or drop into a full
terminal. **Runbook** opens by default without launching a process. Choose a
workspace and folder, load a command, then review its target and input before
you run it. Results stay beside the command; return to a previous run, copy
a text preview or open its actual console. Save a task explicitly to reuse
it across launches. Saved startup preferences still apply.

On an ARM64 phone, **Set up Linux** opens the native installer. In a ready
workspace choose **Files → Use folder in Runbook** to work in a project.
Switching projects keeps each unfinished command and input separate in memory.
A reviewed Git status check can lead straight to a patch, a summary or
the project folder. For an eligible patch, review the named file and jump
to the matching line. Earlier project results reopen without running commands.
If Git is missing, the package manager can return to the original task after
a successful Git install. Running the task again still requires confirmation.

**Open Android shell** starts an ordinary shell with app permissions and no download. Tap it or the keyboard button for full-height input;
choose **Focus mode** from session actions to keep that layout when the keyboard closes. Tap the session
name to open the searchable **Sessions** list. **+** opens another ordinary shell in the same
environment. Hold it, or use **New** in **Sessions**,
to pick a different one. In PRoot, open **Files** below or beside your running
terminal to read a file, open a shell in a folder or review a guest editor launch.
The folder is a browsing location, not a guess at the shell's working directory.

| Open | What it runs |
| --- | --- |
| **Android shell** | A real PTY under the app's Android user ID by default. It is not ADB shell or root. |
| **Environments** | Debian, Ubuntu or Alpine ARM64 under PRoot, with separate files, package management and backup. PRoot's guest root is not Android root. |
| **Linux VM** | Alpine on [unkernel](https://github.com/pithings/unkernel), with its own kernel and private disk. Android System WebView must support WebAssembly JSPI. Optional Alpine package downloads are separate from Android app installs. |
| **Device tools** | Battery status and explicit copy, vibration, a permission-gated torch, temporary app brightness and screen-on timer, Android network and volume panels. These app controls are not exposed as shell commands or guest APIs. |

Android 10 or later is required. The APKs target ARM64 and x86_64; the native PRoot
workspaces require ARM64. A VM disk is not included in workspace backups. See
[everyday workflows](docs/daily-workflows.md) for storage, recovery and runtime details.

## Try a build

On a pull request, prefer the signed Preview link if available. Otherwise open the
**Android CI** run and download the `android-build` artifact. It contains
`bootstrap-debug.apk`, an unsigned Preview APK, and source/checksum metadata. The
temporary Debug key may not match a previous Dev build; uninstalling Dev removes
its data. Preview, Debug and Production are separate apps with separate data.

A build or screenshot is not physical-phone acceptance. Record the installed
version and commit from **Settings → About this app**, then use the
[phone checklist](docs/phone-acceptance.md). Release and signing details are in
[Preview and Production](docs/releases.md).

## Build from source

```sh
scripts/bootstrap.sh
./gradlew :app:assembleDebug
```

See [development](docs/development.md) for the pinned JDK/Android toolchain, local
checks and verification layers. See [architecture](docs/architecture.md),
[design](docs/design.md), [roadmap](docs/roadmap.md) and the
[source provenance map](docs/reuse-map.md) for implementation context.

The application is GPL-3.0-only. Upstream components retain their licenses; see
[third-party notices](THIRD_PARTY_NOTICES.md) and the in-app license list. Keep
matching source, dependency revisions and notices available when redistributing.
