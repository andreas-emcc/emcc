# M12: the FMV video wall, thinning out old history (moved to M13), layer export and import, and a coordinates field in plugin settings

- **Status:** **decided by the owner's answers** (ACA, 2026-12-10, through the MCA's request of the same day). The questions, asked as VQ1 to VQ4, HQ1 to HQ3, LQ1 to LQ5, PQ1 and PQ2, were answered by the owner in the ACA's session (Part F); the MCA numbered them ASF to ASS. Part D, the coordinates field, was added by the MCA's addendum of the same day (owner ASE C).
- **The decisions:**
  - ADR-0072 (pop-out windows of a plugin's views, and the video wall);
  - ADR-0073 (thinning out old history);
  - ADR-0074 (layer files);
  - ADR-0075 (a position field in plugin settings).

  All four are accepted (owner AST A, 2026-12-10); ADR-0073 is for M13, since the owner moved thinning out of M12 (ASV B).
- **The plan:** the tasks, estimates and lanes are in [`m12-plan.md`](m12-plan.md), points 7 to 11.
- **Base:** `main` `626ffaf4`. The PostgreSQL store and the CDA's M11 design note (`server/docs/picture-in-postgresql.md`) are on `integration/sdk-v1.13` until M11 is merged into `main`.

## Part A. The FMV video wall

### A1. What is asked (owner, 2026-12-02)
A window of its own that shows the incoming videos in a grid:
- **Choosing:** a popover lists every incoming video, each on or off the wall.
- **Pop out:** each video on the wall can pop out into a window of its own, e.g. for another screen.
- **Two modes:**
  - **Grid:** every video the same size;
  - **Teams:** miniatures at the side, and the selected one large.

### A2. What exists
- **The transport:** `fmv` plays each stream as an endless HTTP `GET` of the MPEG-2 transport stream. ECore serves it (`StreamHub`, ADR-0057), and mpegts.js remuxes it for the browser's Media Source Extensions.
  - H.264 and H.265 pass through unchanged. MPEG-2 is converted to H.264 by ECore's ffmpeg, one process per stream however many watch it.
- **The server's limits:**
  - `emc2.streams.viewers-per-stream` is 8 and `emc2.streams.viewers` is 32 in all. Past them the server answers 503 with `Retry-After`;
  - `emc2.conversions.max` is 2.
- **The list:** `GET /api/plugins/fmv/streams` gives one row per input link with a program: the link's id, its title, format, size, state and classification. The web part polls it every 2 s while it is in use.
- **The right:** `plugin.fmv.view` is checked by ECore on every stream request. Labels are stored per stream, but no clearance is checked yet (ADR-0057 point 4).
- **Today's pop-out (M10):** `PopOut.tsx` opens an `about:blank` window and draws into it from the main window. The video is a `captureStream()` copy of a hidden player in the main window. Its limits are in `fmv`'s README:
  - a minimised main window freezes the copy;
  - a reload of the main window closes the pop-out;
  - Firefox cannot pop out, since it has no `captureStream`.
- **The shell and the SDK:** there is one entry page and no window API. Gap **G21** ("no page of a plugin's own without the map") is open (`plugin-gap-analysis.md`; M10 plan Q10 deferred it).
- **The login** is the session cookie (HttpOnly, SameSite=Lax), so a second window of the same origin is logged in too.
- **Per-user data:** the user documents (ADR-0027) are 256 KiB a document, kept on the server.

### A3. Where the wall lives (ASF: **A**)
| | A: a shell feature for a plugin's windows (chosen) | B: `fmv` alone, as today's pop-out |
|---|---|---|
| **How** | The shell serves a second page that loads one plugin's web part and shows one view it registers, without the map or the panes. The web SDK 1.14.0 gains a small window API | `about:blank` windows drawn from the main window, the videos copied with `captureStream` |
| **Main window minimised or reloaded** | The wall plays on, since it plays its own streams | Freezes, or closes |
| **Firefox** | Works | No pop-out |
| **Streams** | One viewer per video per window | One viewer per video, whatever the copies |
| **Cost** | PDA, CDA and PCA-fmv; about 3 days more than B | PCA-fmv only |
| **Later use** | Any plugin's window: part of G21 | None |

`fmv`'s single-video pop-out moves to the same feature, so there is one way to pop out.

### A4. The design (ADR-0072)
- **The shell's window page:**
  - a page of the shell that names a plugin and a view of it;
  - it loads only that plugin's web part, and the web parts it `requires`;
  - it has its own live connection, like a second tab, so it knows the user and the time, and closes when the user logs out;
  - it has the look and the display settings, but no map, panes or workspace;
  - it is logged in by the same cookie, with no new login path.
- **The web SDK 1.14.0** (the PDA's CR names it):
  - a plugin registers a window view with an id, a title and a render function;
  - it opens a window of one of its own views, with small JSON parameters and a key. The same key brings the open window to the front instead of opening another;
  - its windows exchange JSON messages over a channel of the plugin's own, within the user's browser;
  - a window's size and position are kept per browser, by its key;
  - a blocked pop-up is a result, not an error.
- **The wall (`fmv`):**
  - **Opening:** a "Video wall" button in `fmv`'s panel opens the view `wall` under one key, so a browser has one wall window.
  - **Choosing:** the wall's popover lists every stream from `/streams`, each on or off. It refuses more than the limit.
  - **Grid:** every video the same size. **The layout is the user's choice (the owner's ASI note):** "Auto", which picks columns and rows from the count, or columns × rows, e.g. 3 × 2 or 2 × 3, as long as the cells are within the limit. The limit caps the count, not the axes.
  - **Teams:** the miniatures in a strip at the side and the focus video large; a click on a miniature makes it the focus.
  - **Each tile** shows the title, the state (live, stale, waiting, not playable, stopped) and the classification, and has "Pop out".
  - **Pop out:** opens the view `video` for that link, keyed by the link, in a window of its own.
  - **A stream that stops** keeps its place and shows its state; a 503 shows "server busy" and is tried again after the `Retry-After`.
- **What is kept (ASG: A):**
  - **per user, in `fmv`'s user documents:** the videos on the wall (by link id, with the name as the fallback, as `store.ts` follows a link today), the mode, the grid's layout and the focus video. So the wall is the same on any browser;
  - **per browser:** the windows' sizes and positions, since screens differ.
- **The right (ASH: A):** `plugin.fmv.view` only. ECore checks it on every stream, as now. Without it the button is hidden and the window says so.
- **The limit (ASI: A, with the owner's note on the layout):**
  - an `fmv` setting, `wallMaxVideos`, 9 by default, from 1 to 16;
  - popped-out windows count apart;
  - the grid's layout chooses the axes within it.

### A5. How many streams a browser decodes at once
- **The browser's own cap:** since Chrome 92, Chromium blocks new media players past about 75 per frame (a page or a window), to save memory ([the intervention](https://webrtchacks.com/srcobject-intervention/); [the Chromium review](https://groups.google.com/a/chromium.org/g/feature-media-reviews/c/ej_x3Ovqltw)). No current official figure was found. A wall of 16 is far below it.
- **The real limit is the decoding:** the CPU or the GPU's video decoder, and memory: each player holds its own buffers. MSE decodes every stream at its full size, so Teams' miniatures cost as much as full tiles.
- **Measured in M12 (task F4):** PCA-fmv plays 4, 9 and 16 streams of 720p H.264 at 25 frames a second, about 4 Mbit/s each, on the reference PC in Chrome, Edge and Firefox. It records the CPU, the GPU decoder's load and the dropped frames, and writes the result in `fmv`'s README. If 16 does not hold, the setting's top is lowered, and the Administrators Manual says so.
- **The server's limits matter first:** with the defaults, 8 viewers per stream and 32 in all, two walls of 9 and some pop-outs reach the total. Each video in a wall is a viewer. The Administrators Manual says how to size `emc2.streams.viewers` for walls. An MPEG-2 source still costs one ffmpeg, however many watch it.

## Part B. Thinning out old history

**Moved to M13** (owner ASV B, 2026-12-10). ADR-0073 is accepted for M13, and the design below stands for it. **Back in M12** since AUR C (2026-12-12). Where B4 and ADR-0073 differ, the ADR rules: it is amended in place since (points 3, 7, 8 and 9; AUR C, AUW, AUY), e.g. a day whose copy has begun is always finished, and `max-duration` only stops new days from starting.

### B1. What is asked (owner ANE, 2026-12-06)
PostgreSQL's event table is kept with no limit since M11. M12 thins old data by removing some measurements between others, so old history becomes less detailed and smaller.

### B2. What exists (ADR-0068; the CDA's design note)
- **The table:** `events`, partitioned by the event's time, **one partition per UTC day**. A row holds:
  - the sequence number, the time, the kind (create, update, delete), the entity and its id;
  - `meta`, with `by` (`plugin`, and `user` when a user made the change);
  - the **whole state after the change**;
  - **`move_only`:** nothing changed but `geometry`, `time`, `direction` and `speed` (ADR-0041's test).
- **The index:** `(id, at)`.
- **The S8 figures:**
  - about 1 160 bytes an event, about 100 GB a day at 1 000 saved changes a second;
  - deleting every second move of an hour took 673 s and freed nothing until a `VACUUM FULL`;
  - **copying the hour's kept rows to a new table took 206 s and needs no vacuum.** The note's advice for M12: copy and swap, not delete.
- **No reader:** no audit view, playback or query reads the table (ADR-0068 point 5; ADR-0045 is not playback). So "what replay and the history views show afterwards" is a rule for the views to come (B4 point 9), not a change to anything built.
- **The file store keeps no history:** its journal is emptied at each compaction (every 10 000 events), and ADR-0068 point 7 says so. **So there is nothing to thin there**, and thinning exists only with PostgreSQL.
- **ECore's periodic work:** its own workers and timers (`Owner.every` and `once`; ADR-0004), with a budget of at most 60 s per turn. `ExpiryWorker` is the model: small slices per tick. The persistence worker writes with one connection.

### B3. The answers
- **ASJ: age bands, all configurable** (the owner's note): each band has an age and an interval, and the number of bands is the admin's. E.g. "1 year or older: one move an hour" suits really old AIS data.
- **ASK:** on by default, nightly.
- **ASL:** every move made by a user is kept.

### B4. The design (ADR-0073)
1. **What is removed:** only rows with `move_only` whose `by` names no user (ASL).
   - **Always kept:** creates, deletes and every other change; a user's moves; and each object's first and last move in the partition.
2. **The rule:** in a band, at most one move per object per interval is kept: the first in each interval, counted from midnight UTC. The other moves of that object in that interval go.
3. **The bands** (ASJ): a list of age and interval pairs, ages and intervals both rising.
   - **Defaults:** 1 day: 10 s; 7 days: 1 min; 30 days: 10 min.
   - **The owner's example** (1 year: 1 h) is shown in the Administrators Manual.
   - **Limits:** at most 8 bands; an age from 1 day; an interval from 1 s to 1 day. A list that breaks these stops the start, as ECore's other settings do.
4. **Per partition, as it ages:** a day's partition is thinned when its newest hour is older than a band's age. It is thinned again with each coarser band it enters. Today's partition and the pre-made one for tomorrow are never touched.
5. **Copy and swap:**
   - the kept rows are copied into a new table, in slices, each small enough to end well within a worker's budget;
   - then, in one short transaction, the old partition is detached, the new one attached for the same day, and the old one dropped;
   - a stop or a crash before the swap leaves the old partition in place, and the half-made table is dropped at the next run;
   - the swap runs with a short lock timeout and is tried again if it cannot get its locks. The new table has the day's range as a check before it is attached, so the writes are not stalled;
   - the copy needs free space for the kept rows, which the Administrators Manual says.
6. **The record:** a small table, `history_thinning`, holds one row per partition and band applied: the day, the interval, when, the rows and bytes before and after.
7. **When and how:**
   - ECore's own history worker (ADR-0004), with a timer, starts at `emc2.history.thinning.at` (02:00 server time by default) and works for at most `max-duration` (2 h by default). What is left goes on the next night;
   - **it uses a second database connection,** for old partitions (and, since ARK-7, the days ahead: ADR-0073 point 7, amended), so the persistence worker's writes go on meanwhile. ADR-0068 point 8 ("one worker writes") is amended for it;
   - a database that goes away (ADR-0068 point 9) stops the run, and the next night resumes it.
8. **Settings (ECore's, in `settings/emcc.properties`):**
   - `emc2.history.thinning.enabled` (true; ASK);
   - `emc2.history.thinning.bands`;
   - `.at` and `.max-duration`.

   Without PostgreSQL they are ignored, and the Monitor says "no history kept".
9. **What views show afterwards** (for the playback and audit views to come):
   - every kept row is still the whole state, so any point in time still has a state;
   - between two kept moves a track is drawn straight;
   - a view reads `history_thinning` and says "thinned to one move a minute" for that stretch;
   - the sequence numbers stay, so a thinned stretch shows as gaps, as unsaved moves already do.
10. **The Monitor:** a "History" line in the picture's tile: off, idle, running or failed; the last run; the partitions thinned; rows removed and bytes freed; the oldest day not yet thinned to its band; and the next run.

No SDK or data model change: it is ECore's alone.

## Part C. Layer export and import

### C1. What is asked (owner, 2026-12-08)
In the View workspace, a whole layer is exported to a file that another emcc imports:
- **The file:** the layer's own data and all its objects, each with everything the server holds: the general data, each plugin's data under its namespace, and a reserved part for **user annotations**.
- **AQR A:** JSON, checked by a schema in the data model.
- **AQS A:** an import into an emcc with other plugins warns about the differences, and the data of plugins it lacks is kept untouched (blind forwarding).
- **AQT C:** the import asks each time: a copy with new ids, or the ids kept so that importing again updates the layer. Links inside the file are kept either way.
- **AQU A:** the current state only.

### C2. What exists
- **The data model** is 1.11.0 on `main`, 1.13.0 on `integration/sdk-v1.13`. Layer and object contents have:
  - `extensions` keyed by plugin id, opaque;
  - `relations`, at most 1 024 per object, never checked for existence;
  - `fieldSets`;
  - `meta.externalRef`, which must be unique (rule 16).

  **No file or export schema exists.**
- **Ids:** the requester chooses the id, and a create of an existing id is refused (`ENTITY_EXISTS`).
- **Namespaces:**
  - a create accepts every namespace;
  - an update applies only the requester's own and keeps the others (`ObjectStore.mergeExtensions`);
  - an undeclared data type, relation kind or field set is refused (rules 14, 17 and 18), except when stored data is loaded.
- **Labels are cosmetic today:** ADR-0020's clearance is not built (overview: "not yet used for filtering").
- **The rights:** `objects.edit` and `layers.edit`, or a declared workspace's own rights (ADR-0039). There is no per-layer right.
- **Exports that exist:**
  - **settings** (ADR-0065): `emcc-settings/1`, `settings.admin`, 1 MiB, layers explicitly left out;
  - **the simulator's scenario** (its own format): several layers and the simulator's part, built in the browser, always new ids, relations to objects outside the file dropped;
  - **NVG** (ADR-0055): for other systems and lossy, with an import job polled for its result;
  - **`uav-simulation`'s cameras.**
- **The layer commands:** the `layer-panel` plugin (create, rename, order, lock, delete, show) and the shell's Settings › Layers.

### C3. The answers
- **ASM:** export needs the right to see the layer.
- **ASN:** an import with the ids kept removes the layer's objects that the file lacks.
- **ASO:** objects of undeclared types, relation kinds or field sets are imported with a warning.
- **ASP:** the commands are in the layer panel, with the shell's dialogs.
- **ASQ:** labels are kept as in the file.

### C4. The design (ADR-0074)
1. **The file:** `emcc-layer`, format version 1, checked by `layer-file.schema.json` in the data model (1.14.0). It holds:
   - the format, the data model it was written with, and the export's time;
   - **the plugins:** each namespace present, with the exporter's plugin version, for the import's warnings;
   - **the highest classification** per labelling policy, over the layer and its objects;
   - **the layer:** its id, and its content with its extensions;
   - **the objects:** each with its id, its `meta` (`created`, `modified`, `externalRef`) and its whole content: geometry, symbol, label, fields, field sets, relations, and every namespace's extensions;
   - **`annotations`,** reserved per object. Format 1 writes an empty list. An import counts any it finds, warns about them and keeps none, since nothing stores them yet; a later version of the format defines them.

   The schema refers to the layer and object schemas, so a `label` and an object's mandatory fields are required.

   Versions are not carried, since the importing store counts its own. A newer format version is refused whole, as ADR-0065 does.
2. **Export:**
   - **The right** (ASM): the right to see the layer, its workspace's view right, as NVG's and the scenario's exports need. A layer the user cannot see is "not found".
   - **The state:** the store's current state at one moment, unsaved moves included, since they are the current state.
   - **The file** is streamed to the browser as `<layer name>.emcc-layer.json`.
   - **The log:** each export is logged with the user, the layer, the count and the highest classification.
3. **Import, in two steps:**
   - **Check:** the file is uploaded and checked whole against the schema; nothing is applied yet. The answer is a preview:
     - the counts and the highest classification;
     - the warnings (AQS A, ASO): namespaces of plugins not installed, plugin versions that differ, undeclared data types, relation kinds and field sets, and annotations;
     - for "keep ids", what would be new, changed and removed (ASN), and any refusal.

     A file with an invalid object is refused whole, with the first 100 problems listed.
   - **Apply:** the user chooses the mode (AQT C), and ECore applies it as a job that the dialog polls, as NVG's import is.
4. **The modes:**
   - **A copy:**
     - new ids for the layer and every object, with relations inside the file remapped;
     - relations to objects outside the file kept as they are, since a relation is never checked for existence;
     - `externalRef` dropped and counted, since it must be unique.
   - **Ids kept:**
     - a layer that is not there is created with its id;
     - a layer that is there must be in the target workspace, unlocked, and editable by the user, or the import is refused whole;
     - objects not there are created with their ids;
     - objects in the layer are set to the file's content;
     - **objects in the layer that the file lacks are deleted** (ASN);
     - an id that is an object of another layer refuses the import whole. The list names such ids only where the user may see their layers, and otherwise gives their count alone.
5. **Through the object store:** every change is an ordinary change event through the single writer (ADR-0005), with the importing user in `by`, in batches, so that live traffic goes on. Two things set an import apart:
   - **every namespace is written,** also on an update, since the file is the whole object (AQS A);
   - **undeclared data types, relation kinds and field sets are accepted** with the warning (ASO), as when stored data is loaded.

   **Only ECore's import path may do these two;** no plugin or browser request can. A layer marked locked in the file is locked after its objects, as the scenario import does.
6. **The workspace:** an import goes into the workspace it is started from (View in M12), whatever the file's `workspace` says. Creating needs that workspace's rights to edit layers and objects.
7. **Labels** (ASQ):
   - kept as in the file;
   - both dialogs show the highest classification before going on;
   - **when ADR-0020's clearance is built,** the import refuses objects the user is not cleared for, and the export leaves them out.
8. **The limits (settings, the CDA names them):**
   - a file of at most 64 MiB and 100 000 objects;
   - one import at a time per user, two on the server;
   - the JSON's depth checked;
   - the upload refused past its size before it is read;
   - the request's origin checked, as the settings import does.
9. **The commands** (ASP):
   - "Export layer…" in the layer panel's menu for a layer, and "Import layer…" in its toolbar;
   - the dialogs are the shell's, opened through two web SDK 1.14.0 calls;
   - PCA-layer-panel adds the two commands.
10. **The others stay apart:**
    - the settings export (ADR-0065) still leaves layers out;
    - the simulator's scenario keeps its own format in M12. It could carry layer files later; not planned;
    - NVG stays the format for other systems.

## Part D. A coordinates field in plugin settings

### D1. What is asked (owner ASE C, 2026-12-10)
Every position in a plugin's settings can be typed or pasted in any format the `coordinates` plugin reads (DD, DMS, UTM, MGRS), and picked from the map: its centre, the selected object's position, or a click. It is a general solution in the SDK and the shell, not one per plugin.

The MCA's addendum asks for:
- the schema mark;
- the field;
- how a field in Settings reaches the map and the coordinates service;
- the height;
- which plugins change, `mavlink` first.

### D2. What exists
- **The settings form:**
  - the shell draws it from the plugin's JSON Schema, with hints in `x-emc2`;
  - `x-emc2.kind` is closed: `layer` (on an object of `{id?, name}`), `colour` and `tls-credential`;
  - the web SDK's `settings-form.ts` checks the annotations;
  - a plugin may draw a field itself (`x-emc2.field`) or its whole panel (gap G9).
- **Positions in settings today:**
  - **`mavlink`:** a vehicle's `home`, an object of `longitude`, `latitude` and `height` (HAE, default 0);
  - **`map-view-2d`:** `initialCenter`, an array `[longitude, latitude]`.

  The other positions in manifests (`fmv`'s and `uav-simulation`'s) are declared fields and channel kinds, not settings.
- **The coordinates service `emc2.coordinates`:** `parse(text)` and `format(position, format)`, with the user's chosen format shared by the whole UI. No loaded provider means no service.
- **The map service `emc2.map-view`:**
  - the viewport, with its centre;
  - the shared `selection`;
  - `pickPoint()`, which lets the user click one point and resolves with it, or with null on Escape.
- **The Settings view has no map.** Settings and the Monitor are fixed views beside the workspaces, and each workspace has its own map (ADR-0039).
- **Heights in the browser:** none. `terrain` offers no web service and no height at a point. Its endpoints (`/range`, `/viewshed`, `/heightmap`, `/status`) need `plugin.terrain.use`. `terrain.heights` (ADR-0070) is a server service, for plugins' server parts.
- **The shell knows no plugin by name,** so it can use only the SDK's own service keys (`emc2.*`), never a plugin's own key.

### D3. The answers
- **ASR A:** "Pick on map" goes to the map and back.
- **ASS A:** the terrain's height as given, taken as HAE, as `fmv`'s camera does.

### D4. The design (ADR-0075)
1. **The mark:** `x-emc2.kind: "position"`, on either of the two shapes already in use, so no stored value changes:
   - an object with the number properties `longitude`, `latitude` and, optionally, `height`;
   - an array of two or three numbers: `[longitude, latitude]` or `[longitude, latitude, height]`.

   The ranges come from the schema; where it gives none, as for `initialCenter`, the field keeps longitude within −180 to 180 and latitude within −90 to 90. The annotation check refuses any other shape.
2. **The field** in the shell's settings form, also in a link's settings:
   - **a text box** showing the position in the user's chosen format, with the stored longitude and latitude in decimal degrees under it. **Typed or pasted text is parsed by `emc2.coordinates`** (DD, DMS, UTM, MGRS); an error is shown under the field. **Without a provider,** the box takes decimal degrees, longitude then latitude, and says that other formats need the `coordinates` plugin;
   - **three buttons:**
     - "Map centre": the centre of the last map workspace's map;
     - "Selected object": the position of the object selected there, its point or its geometry's centre. With none or several selected, the button says so;
     - "Pick on map" (ASR A): see point 3;
   - **the height,** where the shape has one: a number field in metres, and a check box "Height from the terrain" (point 4).

   The values are stored as numbers, longitude first (ADR-0007). ECore validates them by the schema as now, so the server changes nothing.
3. **Pick on map** (ASR A):
   - the shell switches to the workspace the user last had open, with a bar "Click the position for ‹field›. Esc cancels";
   - it calls that map's `pickPoint()`;
   - it returns to Settings with the unsaved form as it was, and the field filled.

   No map is open when no workspace has been opened since the start; the button then says so. Without `emc2.map-view` the three buttons are hidden.
4. **The height** (ASS A):
   - **the service:** a new SDK service key, **`emc2.heights`**, in the web SDK, with `heightAt(positions)`. It answers metres, or none where there is no data. `terrain`'s web part provides it, through a new endpoint;
   - **the endpoint:** it answers from all its sources in the order of ADR-0070 point 7, and takes at most 64 points a request. **It needs a login only,** not `plugin.terrain.use`: heights carry no labels, a lookup is cheap, and an admin filling settings may lack that permission. The owner decided it (ASU A, 2026-12-10), as the ACA proposed in ADR-0075;
   - **"Height from the terrain":** on by default where the service answers. While it is on, a new position fills the height. A height the user types turns it off;
   - **without data or a provider,** the height is typed, and the field says why;
   - **the datum (ASS A):** the terrain's height is taken as given, as HAE, as `fmv`'s camera takes it (ADR-0070 point 9). So a vehicle placed at the terrain's height stands on the ground the camera draws. The field's hint says "terrain height". Converting with a geoid is a later CR if the owner wants it.
5. **Plugins' own fields and panels** keep drawing what they draw. A `PositionField` component in the web SDK for them is not in M12.
6. **The plugins that change:**
   - **`mavlink`:** `home` marked `position`; its default height 0 stays for a typed height;
   - **`map-view-2d`:** `initialCenter` marked `position`;
   - **`terrain`:** provides `emc2.heights`.

   No other plugin has a position in its settings today. New ones use the mark.

## Part E. The contracts and SDK 1.14.0

| Item | SDK | Data model | Through |
|---|---|---|---|
| Video wall | Web SDK: the window API (window views, opening a window by key, the windows' channel, kept sizes and positions) | – | **A second CR of the PDA's for 1.14.0** (task D4), beside D1's for server services (ADR-0071) |
| Thinning | – | – | ECore's settings only (CDA) |
| Coordinates field | Web SDK: `x-emc2.kind` `position` and its check; the service key `emc2.heights` | – | The same second CR (D4) |
| Layer files | Web SDK: the two calls that open the shell's layer dialogs | `layer-file.schema.json`, its examples and tests: **1.14.0** | The same second CR (D4) |

**One version, two CRs:**
- 1.14.0 is opened by CR-0065 part 2, which already moves the data model to 1.14.0;
- D1's CR (server services) stays on its own, since the WMS heights wait for it;
- D4's CR carries the windows API, the layer file's schema, the dialog calls, the `position` kind and `emc2.heights`. It can be approved later without holding D1 up;
- no third version is needed.

## Part F. The owner's answers (2026-12-10, in the ACA's session)

| Id | Question | Answer |
|---|---|---|
| ASF (asked as VQ1) | Where the wall's window comes from | **A**: a shell feature for a plugin's windows, with an SDK window API; `fmv`'s pop-out moves to it |
| ASG (asked as VQ2) | Where the wall's choices are kept | **A**: per user on the server; window positions per browser |
| ASH (asked as VQ3) | The wall's right | **A**: `plugin.fmv.view` only |
| ASI (asked as VQ4) | How many videos | **A**: 9 by default, up to 16, measured in M12. **The owner's note:** the grid's layout is configurable, e.g. 3 × 2 or 2 × 3; the limit caps the count, not the axes |
| ASJ (asked as HQ1) | The thinning rule | **A**: age bands. **The owner's note:** each band's interval is configurable, and so is the number of bands, e.g. "1 year or older: one move an hour" for old AIS data |
| ASK (asked as HQ2) | On by default | **A**: on, nightly |
| ASL (asked as HQ3) | Users' moves | **A**: every user's move is kept |
| ASM (asked as LQ1) | The export's right | **A**: the right to see the layer, logged |
| ASN (asked as LQ2) | Objects the file lacks, ids kept | **A**: removed, with the counts shown first |
| ASO (asked as LQ3) | Undeclared types, kinds and field sets | **A**: imported with a warning |
| ASP (asked as LQ4) | Where the commands are | **A**: the layer panel, with the shell's dialogs through the web SDK |
| ASQ (asked as LQ5) | Labels | **A**: kept as in the file, with the highest shown |
| ASR (asked as PQ1) | How "Pick on map" reaches a map from Settings | **A**: to the last workspace's map and back, with the unsaved form kept |
| ASS (asked as PQ2) | The height's datum | **A**: the terrain's height as given, taken as HAE, as `fmv`'s camera does |
