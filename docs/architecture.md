# Architecture

## Runtime ownership

| Boundary | Owner and data |
| --- | --- |
| Native session | `core:sessions` foreground service owns the session, emulator and transport. Compose views borrow these while visible. `core:runtime` supplies native PTYs and launch contracts; `core:terminal` adapts the pinned ConnectBot termlib engine. |
| PRoot workspace | Kotlin installs and verifies a pinned ARM64 rootfs. Environment identity, files and preferences outlive sessions. PRoot uses the Android kernel and normally the app's UID. |
| Linux VM | `UnkernelOwner` retains a WebView across Activity recreation. A pinned unkernel WebAssembly runtime boots Alpine and presents an xterm.js PTY. Its sparse guest disk lives in IndexedDB, not the native environment tree. |
| Device controls | `DeviceToolsScreen` calls Android APIs from explicit foreground UI actions. It is not a Linux API, terminal command or background service. |

The app's Compose shell owns the typed back stack, destination state and confirmation
surfaces. `core:designsystem` provides small Material 3 Expressive components.
`Navigation` and `WorkspaceController` separate navigation and process-changing
actions. Runbook owns the root; Terminal is an explicit destination. The VM owns its exit/sync flow and
does not expose a permanent navigation rail that could bypass it.

## Runbook and recovery

A reviewed job opens a new ordinary PTY through the same admission check as
a shell. One argument vector holds the reviewed script and a separate input;
the working directory is never interpolated. There is no path to a privileged
provider or VM through this flow. The session reader publishes coalesced,
sanitized text snapshots (a 12,288 UTF-16 unit tail, not a second reader).
A completed job publishes its final preview before its exit status. The owner
and exact request, not a foreground tab or parsed prompt, identify a run.

Explicit saves use a bounded private task library outside Android backup.
Recent runs and unsaved input belong to the workspace ViewModel. Editor recovery
is separately opt-in: a per-guest encrypted file, authenticated with a key held
by Android Keystore. Never infer permission to write to the guest from recovery.

## Native terminal and environment data

`WorkspaceLink` keeps one ticket per Activity registration. A disconnect lets
Android restore that registration. Twelve visible seconds without a connection
returns a retry action instead of an indefinite loading screen. Activity stop
pauses this deadline without unbinding, so a document picker can safely return.
Binding death gets at most one automatic retry before a successful connection.
Destroying the Activity expires its ticket before unregistering. The VM has its
own lifetime; a terminal service outage must not dismiss its save/exit flow.

The foreground session service keeps PTYs when Activities recreate or the user
switches apps; Android can still kill the process. The service still posts its
foreground notification; Android controls visibility. On Android 13+, the
optional drawer shortcut can be [enabled from Device](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
instead of interrupting the first terminal with a permission dialog. A new process does not pretend to resume old PTYs. Bytes, resize,
exit and close are transport operations. Graphical tools use structured command
results rather than terminal screen text. No growing Compose transcript substitutes
for VT emulation. The terminal grid and command text remain LTR even in Arabic UI.

The workbench has one keyed editor per visible terminal. The directory and
the file pane share its screen, not its input authority. Selection and clipboard
callbacks must still own the same running service object. The back-to-peer
shortcut and Ctrl+Tab select running sessions in the same ordinary execution
context, never another guest or elevated provider. The IME can animate the
viewport while the grid waits for its endpoint, with a timeout for devices
that fail to settle their inset signals.

All registered sessions count toward an environment's ownership locks, including
archived and exited consoles. Runbook can close a reviewed set of completed,
non-archived project tasks. Consent is checked against the same target, IDs,
exit status and preview before closing. Only a bounded in-memory receipt remains;
the live registry remains authoritative until each underlying process is reaped.
File changes, package administration, settings that modify a guest, clone,
deletion and backup use these locks and show scoped recovery rather than closing
sessions automatically. The Storage Access Framework grants stream access to
selected files, not universal access to a filesystem path. Unrelated ready
environments can still have their own sessions. Live Files can request a short
read-only snapshot from a running integrated PRoot environment. The service
checks session and operation ownership; the native reader confines paths to
the private guest, rejects links, mounts and special files and caps text at
64 KiB. No write or external-provider capability is shared. A successful preview
can seed a single private, in-memory draft per guest without releasing the lock.
Idle save checks canonical path and baseline content again. On a changed file,
compare original, edited and current text, recheck before replacing the draft
or choose a separate create-only destination. Content equality is not inode
identity. Drafts survive Activity recreation; only the last completed, explicitly
enabled recovery write can outlive process death. A separately reviewed live
edit launches the chosen guest program with a literal path in a new ordinary
PRoot session after rechecking the preview. The guest editor runs with the
same file capabilities as other regular shells, not the app editor's exclusive
access. Changes made after launch are not serialized against other guest processes. If these checks
cannot run, the user can continue in the shell or review sessions instead.

### Execution authority

- **App UID:** Android `/system/bin/sh` starts with a clean Android environment.
- **Shizuku:** the service is separately authorized and reports its actual UID;
  ADB-started and root-started Shizuku are not equivalent.
- **Root:** explicit `su` must verify UID 0. No automatic escalation or SELinux change.
- **PRoot:** can simulate guest root without conferring Android root. A workspace
  is a separate file tree, not a security sandbox.
- **Root-chroot:** uses verified device root, private mount and PID namespaces and
  reference-counted ownership repair. Interruption can leave a recovery marker;
  Working mode offers repair. Root applications still have real device authority.

The session's mode does not change while it runs. Tap **+** to repeat the environment without elevated authority;
hold it or use the chooser for another authority. Working mode controls optional
shared storage for Android and individual environments. A PRoot grant can expose
`/shared`, optionally as a future session's start directory. This does not redefine
HOME or retrofit existing processes. The explicit Linux-to-Android command uses
the current process authority and a clean Android environment.

## VM storage and egress

The signed application embeds pinned MIT browser code and exact hashes for the
optional kernel and Alpine downloads. Images are staged in versioned app-private
directories. The guest overlay is separate from those images, from PRoot and from
workspace backups. A single guest holds the disk lock. A clean stop syncs the disk;
the recovery flow offers Retry or, with separate confirmation, Stop without saving.
Process death can still lose unsynced changes.

WebView accepts only packaged assets and the pinned local images on a private
origin; no JavaScript bridge, arbitrary forwarding, external navigation or Android
device permissions are available to the guest. With explicit per-session opt-in,
the host relays only Alpine aarch64 package/index requests for the configured
release via HTTPS. `apk` verifies the repository data. The VM is offline by
default and does not share Android files or network privileges. Updating the
runtime requires a signed app release carrying matching version and digest pins.

## Build and app identity

Production uses `io.github.aqsama.fandroidterminal`; Preview and Debug append
`.preview` and `.debug`. The OS keeps their UIDs and private data separate. The
bootstrap fetches only pinned build inputs. Gradle uses the app-owned termlib
adapter, not upstream build/publishing plugins. See the historical
[foundation decision](decisions/0001-foundation.md), the
[PRoot decision](decisions/0002-linux-environments.md), and [provenance](reuse-map.md).
