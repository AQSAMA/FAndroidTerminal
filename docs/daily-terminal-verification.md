# Daily terminal verification

This is the short regression route for the current build. For native workspace,
device and embedded VM acceptance, also run the
[full phone checklist](phone-acceptance.md). Use the APK's exact source revision;
test the release candidate rather than replaying captures from an earlier build.

| Journey | Check on a phone | Complementary host evidence |
| --- | --- | --- |
| Work and switch | Open a second shell, run a short disposable command, switch using tabs and Jump to…, archive/restore, cancel then confirm Close. The process and selected context must be unambiguous. | Native host PTY tests, JVM navigation/selection tests and Compose render of workspace/drawer. |
| IME round trip | Open twice, dismiss with Back and explicit Hide, then reopen by button and terminal tap. Check output reaches the viewport bottom after dismissal. While the IME is visible, switch sessions and rotate. | Instrumented resize and input regressions, when executed on the recorded target. |
| Move and select | From the leading half of the terminal open the drawer. Reverse mid-drag, release and dismiss via scrim/Back. Try vertical scroll, diagonal scroll, pinch and touch selection without opening the drawer. | Static layouts and source tests cannot settle motion, selection handles or gesture ownership. |
| Keys and draft | Esc, Ctrl+C, Alt, Tab, arrows, symbols, hardware keys, second row, reordered saved keys and pinch sizing. Preview multiline paste/draft, cancel, then confirm to a named disposable session. | Quick layout and modifier JVM tests; native-host signal/dimension tests. |
| Context guards | Live snapshots in eligible PRoot sessions, Files and Packages writes blocked by live and archived guest sessions, scoped review, named confirmation and recovery without closing another workspace. | Structured runtime/ownership tests and applicable instrumented UI checks. |

Repeat in Arabic with mixed names, larger text, landscape, reduced animations and
TalkBack. Record any focus leak, accidental command, unexpected context change,
clipped action or fullscreen viewport that continues to report the keyboard size.
A still capture cannot verify a gesture; use short, redacted video when useful.

## Historical PR #8

The prior continuation was PR #8 at b35e3761 on main 7287c660 after PR #7.
The supplied source a31a5b1e5d23 captures were of an earlier Preview, not the
reviewed changes. That work introduced persistent real font resizing, a
drawer-gesture path, additional modifier-aware symbol keys and explicit choice
between reusing a visible session and creating a Linux session.

The record reports repository/Python checks and a native Linux host PTY pass.
An initial Android pass compiled Debug/Preview, ran runtime JVM tests and lint.
A later intermediate compile rejected a test-property typo and a contemplated
emulator proxy; that proxy was removed. No current-build phone capture or
instrumentation execution was recorded for that review. Later behavior is
tracked in the [redesign review](redesign-review.md) and
[historical phone record](terminal-phone-verification.md).
