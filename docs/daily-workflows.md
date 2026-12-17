# Everyday terminal and Linux workflows

## Make a repeatable project check

On an unconfigured install, Runbook starts without a shell. **Open Android shell** is available without a download. To run a task instead, choose **Preview** next to **Check storage**
to inspect the exact command and target. Cancel does nothing.
Confirm to run under the app UID. A result is tied to that particular run;
the input and command editor fold away. **Edit task** reveals them again.
**Run again…** never repeats a command without your confirmation.
Editing a task does not update an old result.

For a Linux project on ARM64:

1. On first launch choose **Set up Linux**. Add a native environment. Use
   **Packages** to install Git if needed and open or create a repository in that
   guest. **Open in Runbook** selects its home directory, not a running shell.
2. In **Files**, browse to the repository (for example `/root/app`) and choose
   **Use folder in Runbook**. You can also tap the workspace name on Runbook and
   enter an absolute folder. No task runs when you select a folder.
   **In this folder** puts your running jobs and saved tasks above generic
   checks. **View job** and recent result buttons reopen an existing run;
   **Load** opens a script in the editor. Neither starts a new command.
   Text utilities are collapsed in Linux. Use **Task library** to browse all
   saved commands and snippets.
3. Choose **Preview** next to **Repository status**. Check the guest identity,
   folder and command before **Run once**. **Edit before running** moves the
   command to the composer instead; you can customize and save it there.
4. From the result, choose **Show patch…** directly or **File summary…** for per-file counts.
   Built-in Git checks disable paging so large results never wait for a hidden
   keyboard prompt. Diff commands also disable external diff and text conversion.
   **Show line changes…** shows a patch in the task console; no command is
   built from filenames that appeared in prior output. When that complete,
   successful patch is the only owner of this guest and memory has room, use
   **Open file at line** to review the exact file and the loss of the completed
   console history. Confirm to keep the preview in memory and open a matching
   source position. **Show in Files** takes you to the folder instead. Missing
   or ambiguous locations fall back to browsing. The shortcut requires an
   observed direct child of the selected canonical folder, a simple name, a
   regular file, no links, an exclusive read lease and a matching source line.
   It never retries automatically, runs a command or writes to the file.
   Other completed Git results for this project reopen without new commands.
   When a package preview is blocked by sessions, return to Packages to
   read the local list and review the preserved selection. A fresh simulation
   is not approval to install. Changes to the guest or selection invalidate
   the request.
   This summary covers tracked files, not staged or untracked content. Tap
   **Open project files** to inspect a file. A command requiring input can be
   continued in **Task console**. **New shell here** opens a separate ordinary
   shell in the selected folder rather than attaching to a task.
5. Return to another project using **Open a project** or the workspace heading.
   An unfinished command and its input stay behind in the original project in
   Activity memory; tapping that project restores them. They are not durable
   storage. If all twelve background slots are full, finish a draft or explicitly
   replace it with a new task instead of silently losing data.

Runbook uses a fresh shell for each job; it does not inherit your interactive
shell's current directory or variables. The optional text value is one positional
argument. In a custom command reference it as `"$1"`. Shell code can still read
and modify files with the app's permissions. Never enter secrets in this UI.
Only explicitly saved task names, commands, workspace IDs and folders go into
the local, unencrypted task library. Inputs and outputs are not saved there.
**Task library** distinguishes saved tasks with fixed locations from existing
terminal snippets. Loading an eligible snippet makes a new editable copy for
this workspace; it never sends input to the active interactive shell. CLI launchers
use a literal argument vector, not a shell script.

**Run history** is temporary. For built-in Linux checks, the review offers to
keep the result in memory and release the console only once the process exits.
Uncheck it to keep the interactive console. Truncated output, active processes,
a full shelf or manually opening the task console prevents automatic release.
Typed, edited and saved scripts never opt in automatically, even if their
command is identical to a built-in check. Choose **Close finished consoles** to review
finished tasks in that project. Confirmation discards the selected full consoles
and retains their bounded previews only in memory. Up to twelve previews can be
kept. Other sessions, running processes and archived consoles stay open. Exclusive
file or package actions still wait for all owners to release the environment. A text preview is not a transcript: terminal formatting and
trailing newlines are removed and only a bounded tail is shown. Truncated output
cannot be chained. Reusing eligible text as input does not execute it.

## Start and switch a session

Choose **Open Android shell** on the welcome page or **Terminal** in the Android workspace. For a notification shortcut back to
it, choose **Device → Session notifications**. Tap its name or press Ctrl+Shift+K
for **Sessions**, a searchable list ordered by recency. A wide screen can keep that
index beside the terminal. The return-arrow shortcut switches directly to the
last running peer in the same ordinary context; it never jumps to a privileged
session. Ctrl+Tab and Ctrl+Shift+Tab cycle only through running peers here. **+** repeats the environment with ordinary app permissions. Hold **+**
or use **New** in the list to select a different mode.

Tap the terminal or keyboard button to replace the lower dock with quick keys.
Use **Focus mode** in the session menu to keep quick keys when the keyboard
closes; the workspace button brings the dock back. Drag the session band up
to focus or down to browse a PRoot guest or open the index. With a lower pane
open, drag its boundary up to expand it and down to shrink or dismiss it. Only
the band handles this gesture: output remains scrollable, selectable and zoomable.

Open **Sessions** to switch or manage shells. The **Tools** tab searches
commands, launchers and app destinations. Expand the archive to restore a shell.
Archive hides a session without stopping its process; restore brings it back.
Close names the process and discards its terminal history. A process can survive
Activity and screen changes, not force-stop or Android process death. Choose a
startup destination in **Settings → Terminal & tools**.

**Text** actions cover paste, selection and the command draft. Reviewing a draft
never runs it; explicit confirmation sends it to the named session. Multiline
paste shows a preview. **Settings → Quick keys** edits two rows; the Termux
layout is optional and never replaces a saved layout automatically. Pinch changes
the native text size; Appearance provides an alternative. With the stock layout on
a narrow phone, Esc, Tab, Ctrl and four arrows stay in place when typing. Expand
the dock for the keyboard toggle and additional keys. Hold the keyboard button or choose
**Write command** in the session menu to draft without sending. **Tools** also finds **Saved commands** for this
terminal and **CLI launchers** for new ones.
A change of active session cannot silently retarget a command you’re reviewing.

## Work in a native Linux environment

1. Open **Environments** and choose a pinned Debian, Ubuntu or Alpine image on
   ARM64. Read the required space and confirm the instance name. An installation
   is Ready only after the guest verification. Cancel or retry from the same card;
   other environments are not removed.
2. In regular PRoot, **Files** opens a browser below the terminal on a phone or
   next to it on a wide screen. Expand to use the full browser. Its path is the
   last folder browsed, not a path parsed from shell output. Live sessions allow
   read-only directory and small text previews when safe. From a text preview
   you can edit a private draft before stopping any jobs. This draft stays in memory by default. Opt into encrypted local recovery
   for that edit to keep the last completed write in app-private storage.
   A rapid process kill can still lose recent keystrokes. Reopen **Files** to resume
   or delete the local copy. Recovery does not write to the guest or sync between devices.
   Use **Save Android copy** to keep the edited text in a document
   you choose without interrupting any job. This does not change the guest file.
   Saving directly from the app requires closing this guest’s sessions. If another process changed the file, compare the original,
   your draft and the latest version. Review a merge when available, keep both at separate
   paths or confirm a reload before discarding edits. A fresh check guards against a second change.
   **Review later** pins that exact unsaved editor inside the app. Runbook
   shows your pinned drafts. The terminal offers a shortcut if it is free; opening the pin still requires
   you to check and save the draft. No notification is sent outside the app.
   No writes are queued for later. **New shell here**
   opens an ordinary PRoot shell at the selected folder. **Edit in terminal**
   checks for installed guest editors, shows the file and program for confirmation
   and passes the path as one argument to a fresh PRoot session. It does not
   install anything, send input to an existing job, or edit through the app.
   **Copy path** puts one shell-quoted path on the clipboard. **⋮ → Insert path**
   on a split-view row offers to paste a path directly into the named terminal
   after review. Check the foreground program yourself: the app does not assume
   it is a shell, change directories or send Enter. **Return to terminal**
   goes back without pasting or executing anything. For app writes, package
   changes and ownership operations use **Review sessions**. Archiving alone
   does not release a lock. **Keep working and return later** pins a shortcut,
   not a queued operation. Confirm every change yourself.
3. **Packages** searches and filters the selected environment’s catalog.
   The most recent snapshot is searchable while sessions run. When idle,
   **Read local list** uses the environment’s own metadata. **Download indexes**
   refreshes it from its repositories. Neither installs packages. Select
   packages and review the proposed installation, update or removal before
   applying it. Switching scopes retains in-memory selections, not consent to install.
   Changing the catalog or releasing a lock can require another review.
   A preview is advisory; the repository can change. Bulk selections
   for several environments execute separately, not as one transaction. If a
   cancel or failure leaves partial package changes, use the scoped repair action;
   the app does not delete package-manager locks.
4. **CLI launchers** start a fresh session in a named environment using executable
   and literal arguments, without interpreting them as shell source. The app's
   optional OpenCode installer reviews prerequisites and supports ARM64/glibc
   guests, not Alpine/musl. Check the actual CLI version and interaction before
   treating a build as compatible. Removing a launcher does not uninstall a tool.
5. **Guest defaults** apply to future launches. Set package profiles, the preferred
   shell or start directory, or configure an existing instance to inherit/override
   defaults. An optional provisioning failure can leave the base ready; review
   diagnostics, edit and retry, or skip extras.

### Continue with a server running

For small text files in a live PRoot environment, **Check against Linux**
reads the original through the restricted live reader. It tells you whether
the file matched your draft or the baseline, changed again or could not
be checked. A match is a point-in-time observation, not a write or a reason
to discard your app copy. The private draft remains pending.

**Open original in terminal…** checks the original again and offers a
supported guest editor. For a short replacement, review both the old and
new lines. Nano and Vim can open at the first affected line; BusyBox vi
opens the file without positioning. You can
copy a short, contiguous replacement explicitly from the review. It uses
the Android clipboard, so do not copy a secret. Check the intended editor
and cursor before you paste. Opening the editor never copies, pastes,
presses Enter, ends existing jobs or sends draft text in process arguments.
The guest editor opens the **original**, not the app draft. Save there yourself.
If other sessions change the file, the guest editor's own behavior applies.
Your private app draft stays separate. Its direct Linux save still requires
exclusive access and rechecks the original. In a conflict, eligible small
matching-line files support a line-by-line choice and full merged preview.
Using a merge revises only the app draft; saving is a separate action.

## Use the separate Linux VM

Open **Linux VM** from Environments or **Sessions → Tools**. First launch downloads
17.4 MB from the pinned unkernel release and verifies the kernel and Alpine image.
A transfer failure can be retried without downloading files that passed verification.
An integrity failure rejects the file before activation, leaving the VM disk alone.
For a storage error, check free space and retry. Update Android System WebView if
the JSPI support check fails. Alpine VM package
downloads are off by default: enable them for a session only when you need tools.
If you are already offline, **Packages → Review restart for packages** lets you
review a one-session restart. Save open files first: the restart ends your Linux
processes and requires a successful disk save. Cancel to stay offline. A failed
save or a forced stop does not carry download permission forward.
Inside the guest, **Packages** installs a tool, refreshes the index or upgrades
packages; expand **Command output** for details. It cannot install Android APKs.

Use **Save disk and stop** before leaving. If saving fails, keep Linux open and
retry; the separately confirmed stop without saving can discard recent changes.
The private VM disk is neither a native environment nor part of workspace backups.
New application versions carry runtime update pins; guest package upgrades do
not change the kernel.

## Copy, back up and restore

- Use **Files** to browse and edit one environment or exchange selected files
  through the Android document picker. Use **Working mode → Shared workspace** for
  opt-in shared storage. Enable the grant only for contexts that need it; **Start
  in shared folder** changes the initial directory of new sessions only.
- **Backup & restore** can select changed settings and complete native environments,
  including hidden guest configuration, permissions and links. Password protection
  is optional. Before exporting, close the selected guests' sessions and leave
  enough temporary internal space. Discard a canceled or incomplete export.
- Restore checks the archive before promotion and copies selected environments
  into new instances. It does not overwrite existing environments or restore
  individual files in place. Selected settings can update current preferences.
  A settings-save failure after environment restore does not erase the new copies.
  Missing shortcut references stay editable. Passwords cannot be recovered.
  Live processes and Android Keystore entries are not included; copied guest
  credentials may still require signing in again.

## Device actions

Open **Device tools** for battery information (with explicit JSON copy), vibration,
a permission-gated torch, and Android connectivity/volume panels. Camera permission
is requested only when the torch needs it. The optional brightness control
affects this window, not Android settings. Reset it to follow the system. The
temporary screen-on timer lasts ten minutes or until the app leaves the foreground.
It is separate from the terminal's persistent keep-awake preference. Turning on the torch in this screen
does not authorize the VM to use it. See the [phone checklist](phone-acceptance.md)
for missing-hardware, denied-permission and lifecycle checks.
