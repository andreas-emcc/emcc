# The top bar below 760 px

The UXA's decision (owner, in the CDA's session, 2026-11-24: the UXA decides), asked for by the CDA on 2026-11-24. At 375 px the top bar's end (look, setups, clock, time control, login, Help and the plugins' items, about 360 px in the dev profile) pushed the page to about 670 px. The breakpoint is Settings' own (`cda/settings-narrow`, 760 px).

## What it does

**One row, at the top bar's height from `looks.md`.** No second row: the bar keeps one height everywhere (MCA, 2026-11-12), and the views below it keep theirs.

Below 760 px, from left to right:

1. **The product button** (the logo), as now.
2. **The view tabs** take the room that is left (`min-width: 0`). When they do not fit, their strip scrolls sideways inside itself, never the page; the chosen tab is scrolled into view when it is chosen, by the keys too. No scroll bar is drawn: the cut edge tells that there is more.
3. **The "No login" mark** (ADR-0022), shortened to its bold "No login" in its warning frame. The whole sentence stays as now for screen readers and as the tooltip. It stays in the bar because it must never be missed.
4. **A "More" button** at the bar's end: an icon button (the SDK's IconButton, Lucide `menu`), named "More", with `aria-expanded`. It opens a popover (the SDK's Popover), anchored below the button at the bar's right edge.

**In the More popover**, in one column and in the bar's order: the plugins' items, the look control, the setups control, the clock and the time control, who is logged in with Log out (or "Not logged in", "Login ended"), and Help. They are **the same components moved, not copies**, so their state (the clock's mode, an open setups list) stays one. A control that opens its own popover (Look, Setups, Help, a plugin's item) opens it from inside the More popover, above it.

Above 760 px nothing changes.

## Rules for the build

- Hiding with CSS alone cannot move the controls into the popover: the shell decides at the breakpoint (`matchMedia('(max-width: 760px)')`) where the end's controls are placed.
- The More popover closes with Escape and an outside click, as the SDK's Popover does. Focus goes back to More. It does not close when a control inside it opens its own popover.
- A plugin's item keeps its 12 rem cap inside the popover. Its ErrorBoundary and its workspaces filter stay as they are.
- The page never scrolls sideways at 375 px, in any view or workspace, with the plugins' items of the dev profile.

## Which control, where

| Control | Above 760 px | Below 760 px |
|---|---|---|
| Product button (logo) | Bar | Bar |
| View tabs | Bar | Bar, scrolling inside their strip |
| "No login" mark | Bar, the whole sentence | Bar, "No login" only |
| Plugins' top-bar items | Bar | More |
| Look, Setups | Bar | More |
| Clock, time control | Bar | More |
| Logged in as …, Log out | Bar | More |
| Help | Bar | More |
| More | Not drawn | Bar, last |

## What the CDA changes in the shell's code

- `web/shell/src/ui/TopBar.tsx`: below 760 px, it places the end's controls in the More popover and draws More. It wraps the sentence after "No login" in its own element.
- `web/shell/src/shell.css`: the tab strip's `min-width: 0` and sideways scroll below 760 px, the popover's column, the short "No login".
- The tests: `TopBar.test.tsx` for both widths, and a 375 px check that the page is no wider than the window.

The UXA's part is in `shell-look.css` only, after the CDA's build: no new tokens.

## Class names, for the look

The layout belongs to the CDA's `shell.css`, the look to the UXA's `shell-look.css`. The CDA picks the final names and tells the UXA:

- `.top-bar-more`: the More button;
- `.top-bar-more-popover`: the popover's body, a column;
- `.no-login-full`: the sentence after "No login", visually hidden below 760 px (the shell's `.visually-hidden` rules, in `shell.css`: it is layout).

The UXA then gives the popover its look: rows at the row height between Border lines, out to the popover's edges as in the help menu, the controls at full width, and the login line in muted text.
