# The View workspace below 760 px

The UXA's decision, asked for by the MCA on 2026-11-25 (the CDA's finding at 375 px). It uses the same breakpoint as the top bar (`narrow-top-bar.md`) and Settings: 760 px.

## What is wrong now

The left and right panes dock beside the map at their own widths (248 and 288 px compact). At 375 px they take the whole width, and the map is left with nothing (measured: 0 px). Each pane is cramped, and the map, which is the point of View, is gone.

## What it does

**The map always has the whole width.** Below 760 px the side panes stop docking: they lie over the map as sheets.

| Part | Above 760 px | Below 760 px |
|---|---|---|
| Map | Between the panes | The whole width, under the top bar, above the bottom pane |
| Left and right pane, collapsed | A strip at the edge | The same strip at the edge, over the map, only as tall as the map: it stops above the bottom pane |
| Left and right pane, expanded | Docked, resizable | Over the map from its own edge: `min(320px, 100% - 56px)` wide, full height of the workspace, no resize handle |
| Both side panes expanded | Side by side | Never: expanding one collapses the other |
| Bottom pane | Under the map, resizable | Under the map, the whole width, at most 40 % of the workspace's height; resizable within that |

- **On entering the narrow width,** both side panes show collapsed. This is the narrow view's own state: it is not saved into the layout, so the user's wide sizes and expanded panes are what they find again above 760 px (the layout's `collapsed` is the wide one).
- **An expanded pane over the map** stays open until the user collapses it with its button (or with Escape while the focus is in it, the focus then going back to the strip's button). A press on the map does not close it: a panel's tool may need the map, such as placing a graphic. Then the user collapses the pane, presses on the map, and expands it again.
- The 56 px left beside an open pane show the map and the other pane's strip, so the user sees that the map is under it.
- The panels inside keep what they do now: stacking, collapsing each, moving between panes.
- The bottom pane's tabs scroll sideways in their strip when they do not fit, as the view tabs do.

## The strips and what is under them

The UXA's choice (the CDA's question of 2026-11-25), (a) with part of (b):

- **The collapsed strips stop above the bottom pane.** The bottom pane keeps the whole width, so nothing in it (the Objects panel's layer select) is under a strip.
- **The map's own controls are inset by the strip's width** where a strip is on their side, so no map control is under a strip. The map itself still runs under the strips: only its controls move.
- **An open pane (`.pane.over`) keeps the full height,** over the bottom pane too: it is a sheet above everything in the workspace while it is open, and it closes with its button.

## The look (the UXA's, after the CDA's build)

In `shell-look.css`: the open pane on the pane colour, as docked, with its Edge line on the map's side and the look's menu shadow (Chart Room) or none (Night Watch, Signal: their Edge only), as a menu is. There is no dimming of the map: it stays usable beside the pane. No new tokens.

## What the CDA changes in the shell's code

- `web/shell/src/ui/Workspace.tsx` and `layout.ts`: below 760 px (the top bar's `NARROW_QUERY`), the side panes lie over the map instead of docking (`fittedSizes` gives the map the whole width); one side pane expanded at a time; the narrow state kept apart from the saved layout; Escape in an open pane collapses it.
- `web/shell/src/shell.css`: the panes' positions over the map, their width, the bottom pane's cap, the bottom tabs' sideways scroll, a class on the workspace for the look (for example `.workspace.narrow`, `.pane.over`).
- The tests: a 375 px check that the map keeps the window's width with a pane open, and that the page does not scroll sideways.

Tell the UXA the final class names; it then gives the open pane its look.
