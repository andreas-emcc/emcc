# ADR-0072: Windows of a plugin's own views, served by the shell, and the FMV video wall

- Status: **Accepted** (owner, AST A, 2026-12-10; proposed by the ACA the same day), for M12. After the owner's answers ASF A, ASG A, ASH A and ASI A with a note (2026-12-10, in the ACA's session). The options are in `docs/architecture/m12-wall-history-layers.md`, Part A. **Point 7 amended in place by the owner** (AUI B, 2026-12-12, through the MCA, after PCA-fmv's measurement F4; the default 4 and the top 5 by the owner's answer the same day, in the ACA's session): `wallMaxVideos` is 4 by default, from 1 to 5, because a browser keeps at most six connections to emcc. **The top lowered to 4** (owner AWS B, 2026-12-20, through the MCA): from 1 to 4, so that a full wall and a pop-out leave the main window one connection.
- Date: 2026-12-10
- Deciders: Owner (advised by the ACA)
- Extends: ADR-0057 (FMV in, the stream channel), ADR-0027 (each user's own data), ADR-0031 (the shell's workspace). Closes part of the plugin gap analysis' G21 (a page of a plugin's own without the map).

## Context
The owner wants an FMV video wall (2026-12-02):
- a window of its own showing the incoming videos;
- a popover to choose which are on it;
- each video can pop out into a window of its own;
- two modes, Grid and Teams.

Today `fmv`'s single-video pop-out (M10) is an `about:blank` window drawn from the main window, with the video copied by `captureStream()`. It freezes when the main window is minimised, closes when it reloads, and cannot pop out in Firefox. A wall built the same way would inherit all three on the screen where it matters most.

The shell has one entry page and no window API. Gap G21, "no page of a plugin's own without the map", was deferred in M10 (Q10). The login is the session cookie, so a second window of the same origin is already logged in.

## Decision
1. **The shell serves windows of a plugin's own views** (ASF A):
   - a page of the shell that names a plugin and one view it registered;
   - it loads only that plugin's web part, and the web parts it `requires`;
   - it shows the view alone: no map, panes or workspace, but the look and the user's display settings;
   - **it has its own live connection, like a second tab,** so it knows the user and the time, and it says "logged out" and stops when the user logs out;
   - it is logged in by the same session cookie. There is no new login path, and no token in the address.
2. **The web SDK 1.14.0 gains a window API** (the PDA's second CR for 1.14.0 names it):
   - **a window view:** an id, a title, and a render function, registered when the plugin starts;
   - **opening a window** of one of the plugin's own views, with small JSON parameters (at most 4 KiB) and a key. The same key brings an open window to the front instead of opening another. A plugin opens only its own views;
   - **a channel** of JSON messages between the plugin's windows in the user's browser, of the same origin only;
   - **a window's size and position** are kept per browser, by its key;
   - **a blocked pop-up** is a result the plugin shows, not an error.

   The parameters and the channel's messages are untrusted input to the view. A host, a path or a user is never taken from them (ADR-0030).
3. **`fmv`'s video windows move to it:**
   - the view `video` shows one stream, keyed by its link; it replaces the `captureStream` pop-out;
   - each window plays its own stream, so it is one viewer of ECore's stream hub.
4. **The wall is `fmv`'s view `wall`,** opened from `fmv`'s panel under one key, so a browser has one wall:
   - **its popover** lists the streams of `fmv`'s list, each on or off, up to the limit;
   - **Grid:** every video the same size. The layout is the user's choice: "Auto", from the count, or columns × rows, e.g. 3 × 2 or 2 × 3, within the limit (the owner's note on ASI);
   - **Teams:** the miniatures in a strip at the side, and the focus video large; a click on a miniature makes it the focus;
   - **each tile** shows the title, the state and the classification, and has "Pop out", which opens the view `video`;
   - **a stream that stops** keeps its place and shows its state; "server busy" (503) is tried again after its `Retry-After`.
5. **What is kept** (ASG A):
   - **per user,** in `fmv`'s user documents (ADR-0027): the videos on the wall (by link id, with the name as the fallback), the mode, the grid's layout and the focus video;
   - **per browser:** the windows' sizes and positions.
6. **The right** (ASH A): `plugin.fmv.view`, checked by ECore on every stream, as now. Without it the wall's button is hidden and the window says why. No new permission.
7. **The limit** (ASI A; **amended in place**, owner AUI B, 2026-12-12, and the owner's answer the same day in the ACA's session; the top lowered to 4 by AWS B, 2026-12-20):
   - `fmv`'s setting `wallMaxVideos`, **4 by default, from 1 to 4** (was 9, from 1 to 16; from 1 to 5 until AWS B). It caps the count, and the layout chooses the axes;
   - **why:** emcc serves HTTP/1.1, and a browser keeps at most six connections to one host and port, shared by all its windows and tabs. Each playing video holds one for as long as it plays. A wall of at most 4 and a pop-out leave the main window one, for its requests. A wall of 5 and a pop-out would take all six, so the top is 4 (AWS B);
   - popped-out windows count apart from the limit, but share the same six connections: a video that finds none free waits until one is, and the Administrators Manual says so;
   - **measured in M12** (F4, `fmv`'s README): 4, 9 and 16 streams of 720p H.264 at 25 frames a second, about 4 Mbit/s, on the reference PC in Chrome, Edge and Firefox. 4 and 9 played in all three; 16 dropped about 11 % of the frames in Chrome and Edge. The reference PC has no GPU, so a hardware decoder's load was not measured;
   - **lifting the limit** needs more than six streams per browser: `docs/architecture/wall-connections.md` proposes how, for M13.
8. **The server's viewer limits stand** (`emc2.streams.viewers-per-stream` 8, `emc2.streams.viewers` 32): each wall video is a viewer, and the Administrators Manual says how to size them for walls. An MPEG-2 source still costs one ffmpeg, however many watch it.

## Alternatives considered
- **`fmv` alone, as today's pop-out** (ASF B): no SDK or shell change. But the wall would freeze or close with the main window, and Firefox could not pop out.
- **The wall as a workspace or a panel of the main window:** it could not go to another screen on its own, which is the point of the wall.
- **A second full shell in the window** (every plugin, the map): heavy, and each window would start every plugin's web part.
- **The choices per window, or per browser** (ASG B, C): lost on close, or different on each PC.
- **A permission of the wall's own** (ASH B): the wall shows nothing the user could not watch already.
- **A fixed 16, or no limit** (ASI B, C): no room for weaker PCs, or no guard before the browser stalls.

## Consequences
- **PDA:**
  - the second CR for 1.14.0: the window views, opening a window, the channel, and the kept size and position;
  - the web SDK's types and their reference page;
  - the `fmv` brief: the wall, the video window and `wallMaxVideos`.
- **CDA:** the window page and the shell's side of the window API:
  - loading one plugin;
  - its live connection and the log-out;
  - the channel and the kept positions;
  - the blocked pop-up.
- **PCA-fmv:** the wall, the video window in place of `PopOut.tsx`, the setting, and the decoding measurement.
- **SRA:** the window page's parameters and channel as untrusted input, and same-origin only.
- **ITA:** a wall in Grid with a chosen layout and in Teams, a pop-out from the wall, the wall running with the main window minimised and reloaded, and a user without `plugin.fmv.view`.
- **UDA:** the User Manual's wall; the Administrators Manual's viewer limits and `wallMaxVideos`.
- **ACA:** the gap analysis' G21 row, when this is accepted.
