# Historical terminal phone verification

**Observed device:** Xiaomi M2012K11AG, Android 16, Gboard, 2026-11-16, PR #12.
The updated APK was installed into the separate Debug application; the user's
Preview app, Shell 1 and Alpine environment were preserved. These observations
do not verify the current build.

## What was observed

| Flow | Historical result |
| --- | --- |
| Drawer | A horizontal terminal swipe from 20% to 60% width opened it twice. Scrim and close button dismissed it. Final vertical/steep diagonal swipes and swipes on key rows, header, Settings and Gboard did not open it. The Settings menu still worked. |
| Scrollback | A 200-line scroll exercise passed on the preceding build. Final gesture-boundary testing didn't have a scrollback buffer, so it didn't establish the same result on the final build. |
| Keyboard | Back → Show keyboard and explicit Hide → Show each passed 3/3 after the native editor change. Terminal-tap reopen and a session change with the IME visible passed. Transient flicker was not checked frame by frame. |
| Quick keys | Move, cross-row move, remove, add, Termux preset, save and reopen responded; saved order was retained. Modifier behavior and migrated layouts were not exercised on the final build. |
| Management | Text popup, draft sheet, Appearance, Terminal & tools, Backup, Environments, Packages and CLI launchers were opened. Opening a screen is not verification of package install or backup/restore. |

An older baseline showed diagonal swipes opening the sidebar and an editor row
clipped horizontally. An intermediate Back-then-keyboard-button failure was
corrected on the tested build. A later user report found that output could still
be confined to the old keyboard-height region after IME dismissal. PR #13 removed
the adapter's resize suspension and added a grid/viewport regression; that change
was not verified by the earlier PR #12 run.

## Automated limits and later follow-up

The earlier Debug and Android test APKs compiled; lint and repository hygiene
passed on that final gesture build. The 14-test physical Compose suite did not
reach test bodies: Android 16 raised a ServiceLoader exception matching
[kotlinx.coroutines #4782](https://github.com/Kotlin/kotlinx.coroutines/issues/4782).
None of the 14 tests counts as passed. Native host PTY tests were not rerun for
that gesture-only change. No emulator or Production release was used.

After the phone disconnected, Linux headers gained scoped package access and
search relevance was improved. Four focused JVM package tests passed. The
follow-up runtime/session report contained 65 passes and 2 skips (67 tests);
Debug build and lint passed. Those reports do not establish phone behavior.
Local recordings from the older device session were temporary work artifacts,
not tracked files for reproduction.

## Recheck on the current build

Use [daily terminal verification](daily-terminal-verification.md) and the
[full phone checklist](phone-acceptance.md). Prioritize the IME hide/show
round trip, output to the full grid, scrolling while the IME is visible, Arabic
and hardware keyboards. The history above did not establish TalkBack, larger text,
rotation, sustained performance, current Device tools, or Android WebView VM
acceptance.
