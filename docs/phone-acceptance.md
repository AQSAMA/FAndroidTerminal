# Physical-phone acceptance

Use the exact signed **Preview** under review, or a separate Debug install. Record
**Settings → About this app** version, version code and source commit; phone model, Android
version and ABI; locale, font size, keyboard and Android System WebView version.
Include a short result and exact error for each journey. Test on disposable
sessions/environments. Don't clear app data, uninstall, or force-stop a real
workspace just to test a recovery path.

Host checks, Compose captures, and Chromium guest tests are useful but do not
verify this APK on the phone. This is a checklist, not a record of completed tests.

## Runbook, real tasks and recovery

- On a fresh install verify no automatic PTY. Inspect and cancel a text task;
  run it, compare its result against a known answer, edit the input, rotate and
  check that the original result never passes as the edited result.
- Start a scratch task with non-secret test input. Select a different folder via
  **Use folder in Runbook**. Verify there is no automatic shell and neither command
  nor input crosses projects. Return to the original project, rotate and check that
  both values are intact. Try an oversized paste; Run/Save must stay blocked until
  the rejected field is corrected.
- Open an installed Linux project, run Git status, save the command, review
  changes and open Files. Switch to another guest with the same name. Verify
  target, directory, Tools scope and deletion confirmation all distinguish them.
  Try a missing program, a moved folder, a full session list and an interrupted job.
- On a completed task, review and cancel closing the console. Confirm again,
  then check that the retained preview survives rotation without a terminal.
  A running job or archived session must remain open. Reopen a conflicting
  edit from Runbook, compare all three versions and keep both at distinct paths.
  Replacing the target between review and reload must invalidate consent.
- Stop during an edit with recovery off, then with recovery enabled for a
  disposable file. Resume only the last completed write. Check revocation and
  encrypted-copy failure paths without writing the guest file. Verify package
  selections survive scope changes but never skip a fresh review.

## 1. Terminal, navigation and accessibility

- Start a normal Android shell. Check `id` and the displayed execution context.
  Create a second session, switch via the return arrow, and search **Sessions**
  to find both. Check that a shell in a different guest is
  not offered by the return arrow. Archive
  and restore one while it runs; cancel a named Close before deliberately closing
  the disposable session.
- Open and dismiss the keyboard twice, including via Android Back. Print numbered
  lines to the bottom after dismissal, scroll in both directions and verify the
  grid with `stty size`. Repeat while switching sessions, after rotation, and
  when returning from another app. Force-stop ends processes; verify only saved
  preferences and installed files on reopen.
- Test Esc, Tab, arrows, Ctrl+C, Ctrl+D, physical Ctrl/Alt and symbol keys in a
  disposable shell. Open the second key row, reorder both rows, save and reopen.
  Verify pinching changes terminal size without sending input. Check selection,
  copy, multiline paste review, and draft Review/Cancel; Confirm sends only to
  the displayed session.
- Open **Sessions** from the terminal title and switch to **Tools**. Terminal
  scroll, pinch and horizontal gestures must not open the manager. Confirm Back
  and scrim dismiss it without hidden input leaking into the terminal. Test
  collapse and restore by button and a vertical drag on the session strip;
  reopen the activity to check the manual header choice survives.
- Open **Files** below a live PRoot terminal. Switch to landscape, confirm the
  same session remains beside the folder, and try **New shell here** followed by
  **Edit in terminal** on a disposable text file. Confirm the command is not
  typed into the original process. Cancel once, then verify Editor, path and
  guest before opening. While previewing, change to another guest and check that
  no path, review or pending launch transfers.
- At 320–360dp, check the stock Esc/Tab/Ctrl and four arrow hit areas with
  the keyboard open and in manually collapsed mode. Enter and direction keys in the guest stay in LTR
  order. In the Files preview, try a disposable filename with spaces and an
  apostrophe. Confirm Copy path never sends anything and Return to terminal
  does not start a new shell or revive an archived one. In the split view, try
  inserting that path from a row. Cancel first; confirm once in the named
  disposable session and check quotation and that no Enter is sent. Then edit
  a draft and Save Android copy. Verify cancellation, a stale picker result,
  file contents and that changing the draft invalidates the saved-copy message.
- Repeat the core journeys at narrow width, in landscape, with larger text,
  TalkBack, dark/light appearance and Arabic. Confirm navigation and labels
  mirror while ANSI cells, code and paths stay readable.

## 2. Native Linux, Files and backup (ARM64)

- Install a disposable native distro. Check named progress, cancellation and
  retry after a lost connection. Ready must follow the verification stage. Open
  two sessions, write a harmless marker in one and read it in the other. A second
  instance must not see the marker. Add a shell or utility via the scoped Packages
  manager; record actual installed and candidate versions.
- Keep an archived session open. Confirm Files previews small text in a regular PRoot
  workspace, refuses special files and links, and never exposes edits or sharing.
  Packages should still allow inspection, not mutation. Fall back to a clear lock
  when safe previews are unavailable. Close only the sessions named in the prompt.
  Cancel a Close confirmation; confirm only the disposable sessions and return.
  Exercise file/folder navigation, create/edit, copy/move/rename, link handling
  and import/export through Android's document picker. Review selection/direction
  with Arabic filenames. A link operation must not accidentally mutate its target.
- In Working mode enable shared storage for one context only, test with **Start
  in shared folder** off/on, then revoke permission. New sessions should either
  see the permitted location or show a recoverable error. Existing launch settings,
  unrelated workspaces and shared files must not be rewritten.
- Export changed settings and one test environment, optionally encrypted. Attempt
  a wrong password or an interrupted export using a disposable copy. Restore as
  a new environment. Check hidden login/config files, modes, links, a marker,
  and remapped launcher/startup references; existing environments must survive.
- Launch a saved command with distinct literal arguments. For OpenCode, record
  the actual version on a supported ARM64/glibc guest and test real TUI navigation.
  A version string alone does not verify provider integration. Use separate
  authorized test credentials if a provider is involved; never record secrets.

## 3. Alpine inside Linux VM

1. From **Environments** or **Sessions → Tools**, select **Linux VM**. Test installing
   the pinned runtime, cancel/retry, then boot with package downloads off.
   Report unsupported WebView cleanly if JSPI is unavailable; do not call a
   failed boot a successful install/use.
2. Verify **Linux running** and **Network off** are distinct. Use the terminal
   with Android IME and physical keys; write a marker in the VM's home directory.
   Verify the VM cannot see the native PRoot marker or Android shared files.
3. Save and stop, then enable package downloads for a new run. Use **Packages**
   to refresh, install `tree`, verify `tree --version` and expand command output.
   Check an invalid package and cancel the upgrade confirmation before trying
   any upgrades on the disposable VM.
4. Stop and reboot offline. Check both the original marker and installed tool
   remain. Check Back first closes Packages and then offers save/stop. On a
   disposable VM only, exercise the recovery choices if save cannot be confirmed.
   **Stop without saving** requires a distinct confirmation; cancel must keep
   the session. Do not induce storage exhaustion on a primary phone.
5. Rotate and background while active; note Android/WebView recreation separately
   from process death. A compatible runtime update needs a newer signed app build.
   Workspace backup does not include the VM disk.

## 4. Device controls and optional privileges

- Read battery status, unplug/replug power and explicitly copy its JSON to a
  safe local editor. Missing battery fields should not become invented readings.
- Test vibration once; hardware absence is a valid unavailable state. Open the
  native internet and volume panels and return without changing unrelated settings.
- Deny the torch permission; confirm a recoverable prompt and no photography.
  On a phone with flash, separately grant permission and test while foregrounded.
  Leaving or backgrounding Device tools should release the app-owned torch.
  An externally enabled/busy torch must not be silently taken over.
- Test Shizuku or root-chroot only on a target already prepared and authorized for
  that mode. Record the granted UID and compare with the launch label. Test deny,
  disconnect and clean session close. On an authorized rooted fixture, keep
  SELinux enforcing and verify cleanup before returning to PRoot/Files. These
  modes are not prerequisites for ordinary acceptance.

## Earlier records

PR #1's user reported that everything they tried in the signed Preview worked;
individual results and phone details were not supplied. That run used the
[original Debian ARM64 input](https://github.com/scarif-labs/horus/releases/tag/rootfs-debian-13.7-20261005).
The optional [OpenCode 1.19.5 download](https://github.com/anomalyco/opencode/releases/tag/v1.19.5)
was pinned for reproducibility, not verified by that report. Later supplied
captures, including build 1031 / de4a10b71519, show earlier interfaces; they
cannot verify a replacement build. See [daily terminal verification](daily-terminal-verification.md),
[historical physical-phone results](terminal-phone-verification.md) and the
[redesign review](redesign-review.md).
