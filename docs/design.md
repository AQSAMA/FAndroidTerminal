# Terminal-first design

## Layout and hierarchy

- **Workspace:** identify the selected session and execution mode before offering
  actions. Keep terminal output the largest surface. The session title opens
  **Jump to…**, **+** opens another session, and the active tab's Close action
  names the process before stopping it. Use tabs for open sessions; use the
  navigator for search, archived sessions and tools.
- **Input:** preserve input ownership as the IME and key rows change. Default
  quick keys are Esc, Tab, Ctrl and the four arrows; the expandable row includes
  Alt and more navigation/symbol keys. The editor shows the two rows separately,
  with drag/reorder and accessible alternatives. Existing layouts aren't replaced.
- **Destinations:** group actions by their actual scope. Environments owns native
  workspaces, Files and native Packages show the target, and Linux VM has its own
  start/exit/package flows. Device Tools shows only controls usable from this app,
  with permission or unavailable hardware states instead of dead controls.
- **Accessibility:** label or give a content description to icon actions. Use status
  text with color, visible focus, proper selection semantics and readable contrast.
  Arabic navigation mirrors; command input, paths and terminal cells remain LTR.
  Check large text, 320–360 dp widths, landscape and an open keyboard before
  judging the layout. The wide navigator is not shown over an active VM.

## Visual language

Use the app's Material 3 Expressive colors, rhythms and connected groups for
Android UI. Keep a distinct graphite terminal canvas with a low-noise control
surface. Accent signals a primary action, selection or a running state, not a
collection of unrelated decorations. Appearance controls app color separately
from terminal ANSI schemes and bundled fonts.

The current VM uses its own high-contrast terminal canvas, with distinct **Linux
running** and network permission labels. Package results name the outcome and
keep raw output behind a disclosure. Do not treat a green running indicator as
proof the VM is online. Back or Close should return, review, or stop exactly the
thing named by the control.

## Evidence

Validate hierarchy first in compact, expanded, failure, locked and confirmation
states. JVM Compose captures check the real UI geometry, but show sample cells
in place of the native terminal. Chromium can render **and run** the actual
embedded VM page with the host interceptor substituted. Neither establishes
Android IME, touch/drag, TalkBack, compositor motion or device hardware behavior.

Earlier visual references: [redesign review](redesign-review.md),
[settings design review](settings-design-review.md),
[quick controls](reviews/quick-controls-design.md), and the historical
[phone record](terminal-phone-verification.md). Related app references informed
hierarchy and interaction; shipped source adaptations are recorded in
[provenance](reuse-map.md), not inferred from screenshots.
