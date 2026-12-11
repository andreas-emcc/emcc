# M12 plan: terrain heights from a WMS, server services between plugins, 3D objects on the terrain, the FMV video wall, layer files, and a coordinates field in plugin settings, and upgrading from M11 (thinning out old history moved to M13)

- **Status:**
  - **The first part** (points 1 to 6): approved and merged (owner ASB A, 2026-12-10). ADR-0070 and ADR-0071 are accepted.
  - **The second part** (points 7 to 11): approved and merged (owner AST A, 2026-12-10). ADR-0072 to ADR-0075 are accepted.
  - **Thinning moved to M13** (owner ASV B, 2026-12-10): point 8 and its tasks are kept below as M13's, and the lanes are recomputed without them (ACA, 2026-12-10).
  - **The upgrade** (point 12): asked by the owner on 2026-12-11 and decided by the answers UQ1 to UQ6 and A1 to A11 the same day, in the ACA's session. ADR-0076 is proposed. The lanes are recomputed with it (ACA, 2026-12-11).
- **The board's items** (`docs/status.md`, "Milestone M12 – planned"):
  - **The first part:**
    - "Terrain heights from a WMS as BIL32" (owner, 2026-12-09; ARO A, ARP A);
    - "3D objects placed and turned on the terrain" (owner, 2026-12-09; PCA-fmv).
  - **The second part:**
    - "FMV video wall" (owner, 2026-12-02);
    - "Thinning out old history" (owner ANE, 2026-12-06), **moved to M13** (ASV B);
    - "Layer export and import" (owner, 2026-12-08; AQR A, AQS A, AQT C, AQU A);
    - "A coordinates field in plugin settings" (owner ASE C, 2026-12-10).
  - **The third part,** for the MCA to put on the board: "Upgrading an installed release from M11" (owner, 2026-12-11; UQ1 to UQ6, A1 to A11).
- **The owner's answers:**
  - **2026-12-10, first part:** ARQ A, ARR B, ARS A, ARU A, ARV and ARW A, and the ESA's test layer ARX A to ARZ A. Two differ from the recommendation:
    - **ARR B:** a general server service between plugins, ADR-0071, not a typed height service;
    - **ARV:** the CRSs are a list of EPSG codes in `terrain`'s settings.
  - **2026-12-10, second part, in the ACA's session:** ASF to ASI, ASJ to ASL, ASM to ASQ, ASR and ASS, all A, numbered by the MCA (asked as VQ1 to VQ4, HQ1 to HQ3, LQ1 to LQ5, PQ1 and PQ2). Then ASU A: `terrain`'s height endpoint needs a login only, as the ACA proposed; and ASV B: thinning moves to M13. Two A answers carry the owner's notes:
    - **ASI:** the wall's grid layout is the user's choice, e.g. 3 × 2 or 2 × 3, and the limit caps only the count;
    - **ASJ:** the number of bands and each band's interval are configurable, e.g. "1 year or older: one move an hour".
- **The papers and the ADRs:**
  - the first part: `wms-heights.md`, with ADR-0070 and ADR-0071 (both accepted);
  - the second part: `m12-wall-history-layers.md`, with ADR-0072 (the plugin windows and the wall), ADR-0073 (thinning), ADR-0074 (layer files) and ADR-0075 (the position field), all accepted (owner AST A, 2026-12-10). ADR-0073 is for M13;
  - the third part: `upgrade.md`, with ADR-0076 (upgrading an installed release), proposed.
- **Not planned:** search in the manuals (AOM A, an idea). It would change the website's rule of no scripts, and it waits until the owner asks for it.
- **The contracts:** **SDK and data model 1.14.0** (opened by CR-0065 part 2, the schema's defaults for absent settings). **Three CRs of the PDA's go into it:**
  - **D1's:** server services between plugins (point 3, ADR-0071). The manifest schema gains `serverServices`;
  - **D4's, a second CR:**
    - the web SDK's window API (point 7, ADR-0072);
    - the data model's `layer-file.schema.json` (point 9, ADR-0074);
    - the web SDK's two calls that open the shell's layer dialogs;
    - the settings form's `position` kind and the service key `emc2.heights` (point 11, ADR-0075);
  - **D9's, a third CR:** the server SDK's settings hook, with the plugin's version kept beside its settings and the test kit's support (point 12, ADR-0076).

  They are separate so that the WMS heights do not wait for the second, and the second, which the PDA may already be writing, does not wait for the third. No object or layer schema change, and no third version. Thinning (point 8) changes no contract.

## 1. Points

1. **The WMS as `terrain`'s third height source** (ADR-0070 points 1 to 7; ARQ A, ARS A, ARV):
   - `terrain`'s own WMS client, through the SDK's outbound HTTP, with no dependency on `basemap-wms`;
   - the `wms` settings, off by default, with `crsCodes`: EPSG codes in order of preference, default 4326 and 3006. The first that the layer offers and `terrain` converts is used; in M12 that is these two;
   - capabilities: the layer, its CRS, `application/bil32`, and its bounds;
   - square 256-post tiles on a fixed grid, in levels from `metresPerPost`, with the box widened by half a post;
   - the BIL32 decoder: exact length, byte order, no data, range;
   - the tiles in the plugin cache;
   - the order: the finest first, a local file on a tie;
   - viewsheds and height maps wait until 2 s before their timeout;
   - the Monitor's `WMS heights` line.
2. **`terrain` provides `terrain.heights`** (ADR-0070 point 8):
   - declared in its `serverServices.provides`, version 1.0.0, with its request and answer schemas;
   - it answers from its worker, from what it holds;
   - `incomplete` while it fetches;
   - all three sources in the same order as point 1.
3. **Server services between plugins** (ADR-0071; ARR B), in SDK 1.14.0:
   - **The manifests:** the key `serverServices`, with `provides` (id, version, schemas, byte limits) and `uses` (id, version range, reason). Uses are soft, and the shell ignores the key.
   - **The calls:** `serve`, `ask` with its required timeout of up to 60 s, and `watch`.
   - **Typed messages:** JSON checked by ECore against the provider's schemas, plus immutable bytes within the declared sizes.
   - **The failures:** `NO_PROVIDER` and `STOPPED` at once; `TIMEOUT` at the deadline; `BUSY` past 64 outstanding asks or a full mailbox; `INVALID_REQUEST`, `INVALID_ANSWER`, `NOT_DECLARED`, `VERSION` and `REFUSED`.
   - **ECore:** the start order and the cycle check, no lock across a call, and the Monitor's lines per service.
   - **The test kit:** a fake registry and a contract check against a manifest's schemas.
4. **`fmv`'s ground from `terrain`** (ADR-0070 point 9; ARU A):
   - `terrain.heights` in `fmv`'s `serverServices.uses`;
   - 128-post tiles within 2 km of the look, asked for again while incomplete;
   - flat at 0 m without a provider, and asked again when `watch` says it is up;
   - the `Ground:` status;
   - `terrainFolder` and the DTED reader removed, with ADR-0059 point 8 amended.
5. **3D objects placed and turned on the terrain** (ADR-0070 point 10; ARW A; PCA-fmv, owner 2026-12-09):
   - a ground track's model on the surface the picture is draped over;
   - a plane fitted to 3 × 3 heights over its box, with the pitch and roll from it and the heading kept;
   - level where a point has no data;
   - the shadow on the plane;
   - within 2 px of the drawn ground on a 20° slope and a ridge.

   It needs neither point 3 nor point 4, and works with DTED, GeoTIFF and the WMS alike once point 4 is in.
6. **The test server** (ARP A; ARX A, ARY A, ARZ A):
   - **The layer:** `emc2:terrain-sundsvall`, in EPSG:4326, from Int16 heights with no data −32768, served as BIL32 little endian.
   - **The server:** GeoServer's DDS/BIL community module, tried in a scratch copy first.
   - **The tests:** they compare the WMS heights with DTED at the same points. Big endian is covered by PCA-terrain's unit tests.
7. **The FMV video wall** (ADR-0072; ASF A to ASI A):
   - **The shell's windows:** a page of the shell that shows one view of one plugin, without the map. It has its own live connection and is logged in by the session cookie. The web SDK's window API covers views, opening a window by key, a channel between a plugin's windows, kept sizes and positions, and blocked pop-ups.
   - **The wall:** `fmv`'s view `wall`, opened from its panel, with:
     - the popover that chooses the videos;
     - Grid, with "Auto" or a chosen columns × rows layout;
     - Teams, with the miniatures at the side;
     - each tile's state and classification, and "Pop out" into `fmv`'s view `video`, which replaces today's `captureStream` pop-out.
   - **What is kept:** the choices per user in `fmv`'s user documents; the window positions per browser.
   - **The right:** `plugin.fmv.view` only.
   - **The limit:** `wallMaxVideos`, 9 by default, from 1 to 16, confirmed by a measurement of 4, 9 and 16 streams on the reference PC. The Administrators Manual sizes the server's viewer limits for walls.
8. **Moved to M13** (owner ASV B, 2026-12-10), kept here for M13's plan. **Thinning out old history** (ADR-0073; ASJ A to ASL A), with PostgreSQL only, since the file store keeps no history:
   - **What is removed:** moves only, made by no user. Creates, deletes, other changes, users' moves, and each object's first and last move of a day are kept.
   - **The rule:** one move per object per interval, in configurable age bands. The defaults are 1 day: 10 s; 7 days: 1 min; 30 days: 10 min. There are at most 8 bands.
   - **How:** per day partition as it ages, copied and swapped in slices. Today's partition is never touched.
   - **When:** by ECore's history worker with a second connection (ADR-0068 point 8 amended), nightly at 02:00 for at most 2 h, on by default.
   - **The record:** the table `history_thinning`.
   - **The Monitor:** a "History" line.
9. **Layer files** (ADR-0074; AQR A, AQS A, AQT C, AQU A; ASM A to ASQ A):
   - **The file:** `emcc-layer` format 1, checked by the data model's `layer-file.schema.json`. It holds every namespace, the exporter's plugins, the highest classification, and reserved `annotations`.
   - **Export:** needs the right to see the layer, and is logged.
   - **Import:** a whole-file check with a preview first. Then, as the user chooses each time:
     - a copy, with new ids and the relations inside the file remapped;
     - or the ids kept, where the layer's objects that the file lacks are deleted.
   - **Through ECore's import path:** it alone writes every namespace and accepts undeclared types, kinds and field sets, with warnings. This amends ADR-0007 for that path only; plugins still write only their own namespace.
   - **Labels:** kept as in the file.
   - **The limits:** 64 MiB, 100 000 objects, and one import at a time per user.
   - **The commands:** in the layer panel, with the shell's dialogs.
10. **Not planned: search in the manuals** (AOM A). It is an idea only, and it would change the website's no-scripts rule. It waits until the owner asks.
11. **A coordinates field in plugin settings** (ADR-0075; ASE C, ASR A, ASS A):
    - **The mark:** `x-emc2.kind: "position"`, on an object of `longitude`, `latitude` and an optional `height`, or on an array of two or three numbers. Both shapes are in use, so no stored value changes.
    - **The field** in the shell's settings form:
      - text in any format `emc2.coordinates` reads, shown in the user's chosen format with the stored decimal degrees under it;
      - "Map centre" and "Selected object" from the last workspace's map;
      - "Pick on map", which goes to that map and back with the unsaved form kept (ASR A).
    - **The height:** from the new SDK web service key `emc2.heights`, which `terrain` provides through a new endpoint (login only, at most 64 points). A check box "Height from the terrain" is on by default, and a typed height turns it off. The terrain's height is taken as given, as HAE, as `fmv`'s camera does (ASS A).
    - **The plugins:** `mavlink`'s `home` first, and `map-view-2d`'s `initialCenter`. No other plugin has a position in its settings.
12. **Upgrading an installed release from M11** (ADR-0076; `upgrade.md`; UQ1 to UQ6, A1 to A11, owner 2026-12-11):
    - **Beside, not over:** M12 is unpacked next to M11, and its upgrade tool (`upgrade.bat` or `upgrade.sh <M11 folder>`) carries the state across. The M11 folder is never changed, so it stays the way back.
    - **The tool:**
      - from M11 and M11.x only;
      - checks first: M11 stopped, a fresh M12 folder;
      - a dry run (also `upgrade --check`) that stops on any refusal or any plugin whose settings would fall back to defaults;
      - copies `data/` without caches, the credentials with their permissions, and added plugins; hard-links the declared folders on the same drive;
      - keeps the admin's `emcc.properties` and adds M12's new keys as comments;
      - run as administrator, moves the service through the two folders' own scripts;
      - writes a report.
    - **ECore:** the marker `data/release.json`; a lock file in `data/` while running; the database's numbered steps by `store_state.schema_version`, one transaction each, with the admin's `pg_dump` confirmed first (none in M12; M13's thinning is the first); the shell's layout reader tolerant of a missing or unknown pane.
    - **Plugin settings:** the rule (keep the previous release's settings valid), a template test, and a settings hook in the server SDK 1.14.0 (UQ4 B), called by ECore before the manifest check when the plugin's version changed.
    - **The plugins changing settings in M12** (`terrain`, `fmv`, `mavlink`, `map-view-2d`) keep their M11 values valid within their own tasks; T6 checks all bundled plugins.

## 2. Tasks

| Id | Who | What | After | Days |
|---|---|---|---|---|
| A1 | ACA | The paper, ADR-0070, ADR-0071 and this plan reworked to the answers; both ADRs to Accepted, ADR-0059 point 8 amended in place, and the gap analysis' G7 row (**done**, 2026-12-10) | the answers | 0.5 |
| A2 | ACA | Points 7 to 11 (**done**, merged 2026-12-10, AST A; the after-approval steps on `aca/m12-accepted`): the paper `m12-wall-history-layers.md`, ADR-0072 to ADR-0075 and this plan; after their acceptance (done there): ADR-0068 point 8 amended in place from M13, ADR-0007 (ECore's import path, ADR-0074) amended in place, and the gap analysis' G21 and G9 rows | the answers | 0.5 |
| A3 | ACA | Point 12 (**done** on `aca/m12-upgrade`): the paper `upgrade.md`, ADR-0076 and this plan | the answers | 0.5 |
| D1 | PDA | The CR for SDK 1.14.0's server services (point 3, ADR-0071): the manifest key and its rules, the API, the failures, the test kit's fake and contract check | A1 | 1.5 |
| D2 | PDA | SDK 1.14.0 (opened by CR-0065 part 2): D1's manifest schema, the Java API and its Javadoc, the test kit, the manifest reference and a page in `docs/plugins/` | D1 approved | 1.5 |
| D3 | PDA | The briefs: `terrain` (points 1 and 2: `terrain.heights`' schemas, `crsCodes`, and its "Internet access: Not allowed" becoming the WMS as an optional server-side source, with the offline way and the `internet` declaration) and `fmv` (points 4 and 5, the dropped `terrainFolder`) | A1 | 1 |
| C1 | CDA | ECore's server services: the load checks, the start order and cycles, the schema and size checks, the deadlines, the immediate failures, `STOPPED` and `watch`, no lock across a call, and the Monitor's lines; the shell ignores `serverServices` | D1's CR approved (ECore's half from the CR; it meets D2 on the integration branch) | 2.5 |
| E1 | ESA | Point 6 in its GeoServer, through its sheet (ARX A to ARZ A) | – | 1 |
| R1 | PCA-terrain | The WMS source (point 1): client, `crsCodes`, tiles, decoder, cache, order, waiting, status, the settings panel's "Get layers" | D3, E1 | 4 |
| R2 | PCA-terrain | The service `terrain.heights` (point 2) | R1, C1 | 1 |
| F1 | PCA-fmv | 3D objects placed and turned (point 5), on its current DTED surface | D3 | 1.5 |
| F2 | PCA-fmv | The ground from `terrain.heights` (point 4); `terrainFolder` and the DTED reader removed | R2, F1 | 2 |
| T1 | ITA | Specs: BIL32 at points where latitude ≠ longitude in 1.1.1 and 1.3.0 on the ESA's layer; the order of the sources; offline from kept tiles; a viewshed "partly without WMS heights"; `fmv`'s ground from `terrain`, flat when `terrain` is stopped, and back when it starts; the models on the slope | E1; R1, F1, F2 | 2 |
| S1 | SRA | `terrain`'s outbound HTTP and capabilities parsing, the decoder's limits; ADR-0071's checks (flooding and `BUSY`, answers checked before delivery, no host, path or user from a request) | R2, C1 | 1 |
| U1 | UDA | Administrators Manual: `terrain`'s WMS settings with `crsCodes`, a GeoServer layer's BIL settings, `fmv`'s ground from `terrain`, and the Monitor's server-service lines; User Manual: "partly without WMS heights" | R2, F2 | 1 |
| D4 | PDA | The second CR for 1.14.0: the web SDK's window API (point 7), `layer-file.schema.json` (point 9), the two layer dialog calls, the `position` kind and `emc2.heights` (point 11) | A2 | 1.25 |
| D5 | PDA | 1.14.0's second part, first: the window API's types and its reference page | D4 approved | 0.5 |
| D7 | PDA | 1.14.0's second part, then: `layer-file.schema.json` with its examples and tests, and the dialog calls | D5 | 1.5 |
| D8 | PDA | 1.14.0's second part, last: the `position` kind and its check, the `emc2.heights` key; the briefs of `mavlink`, `map-view-2d` and `terrain` (point 11) | D7 | 1 |
| D9 | PDA | The third CR for 1.14.0 (point 12, ADR-0076): the server SDK's settings hook, its failures, the plugin's version kept beside its settings, the test kit's support | A3 | 0.5 |
| D10 | PDA | 1.14.0's third part: the hook in the Java API and its Javadoc, the test kit; the rule and the previous-release test in the design pattern and `plugins/_template/` | D9 approved, D8 | 1 |
| D6 | PDA | The briefs: `fmv` (the wall, the video window, `wallMaxVideos`) and `layer-panel` (the two commands) | A2 | 0.5 |
| C3 | CDA | The shell's window page and its side of the window API (point 7): one plugin loaded, its live connection and the log-out, the channel, kept positions, a blocked pop-up | D4 approved | 2.5 |
| C4 | CDA | Layer files (point 9): the export, the two-step import and its job, ECore's import path, the shell's two dialogs, the limits, logs and settings | D7 | 3.5 |
| C5 | CDA | The position field in the shell's settings form (point 11): parsing and formatting, the two map buttons, "Pick on map" to the last workspace and back with the form kept, the height and its check box; unit tests of parse and format round trips at a point where latitude ≠ longitude | D4's CR approved (the shell's half from the CR; it meets D8) | 2 |
| C6 | CDA | ECore's half of point 12, with no contract change: `data/release.json`, the lock file, the numbered database steps (with a test step) and the shell's tolerant layout reader | A3 | 1.5 |
| C7 | CDA | The upgrade tool (point 12): the checks, the dry run and `--check`, the copies and links, `emcc.properties`' added keys, the credentials' permissions, the service's move, the report; ECore's call of the settings hook | C6; D9's CR approved, for the hook's call only (from the CR; it meets D10) | 3.75 |
| F3 | PCA-fmv | The wall and the video window (point 7), in place of `PopOut.tsx` | C3, D5, D6 | 3 |
| F4 | PCA-fmv | The decoding measurement: 4, 9 and 16 streams of 720p H.264 in Chrome, Edge and Firefox on the reference PC, in `fmv`'s README | A2 | 0.5 |
| L1 | PCA-layer-panel | "Export layer…" and "Import layer…" (point 9) | D7, D6 | 0.5 |
| R3 | PCA-terrain | `emc2.heights` from its web part, and its endpoint (point 11) | D8, R2 | 0.5 |
| M1 | PCA-mavlink | `home` marked `position` (point 11) | D8; M11 merged into `main` (`mavlink` is M11's) | 0.25 |
| P1 | PCA-map-view-2d | `initialCenter` marked `position` (point 11) | D8 | 0.25 |
| T3 | ITA | The wall: Grid with a chosen layout and Teams, a pop-out from the wall, the wall with the main window minimised and reloaded, a user without `plugin.fmv.view` | F3 | 1 |
| T4 | ITA | Layer files: two plugins' namespaces through a copy and an ids-kept import into an emcc without one of them, and out again unchanged; re-import removing an object; a point where latitude ≠ longitude | C4, L1 | 1 |
| T5 | ITA | The position field: MGRS, DMS and UTM typed into `mavlink`'s home at a point where latitude ≠ longitude; the map's centre, the selected object and a pick; the height from the Sundsvall DTED, and typed without `terrain` | C5, R3, M1 | 0.75 |
| T6 | ITA | The upgrade from the M11 release: file store and PostgreSQL, with settings, credentials, login and HTTPS; picture, users' and plugins' documents and every plugin's settings compared, none fallen back; the dry run's stop on a broken setting; the way back. The owner checks the service's move by hand (administrator) | C7, B2 | 2 |
| S3 | SRA | The upgrade tool: run as administrator, the credentials' copy and permissions, the paths it takes from its arguments, the links | C7 | 0.5 |
| S2 | SRA | The window page's parameters and channel; the layer import as untrusted input (size, depth, schema, the import path's two exceptions, jobs per user); `terrain`'s height endpoint | C3, C4, R3 | 1 |
| U2 | UDA | User Manual: the wall, layer export and import. Administrators Manual: the viewer limits and `wallMaxVideos`, the layer files' limits, the position field | F3, C4, C5 | 1.25 |
| U4 | UDA | Administrators Manual: the upgrade chapter (open since YY C): before (the backup, `pg_dump`), `--check`, the upgrade, the service, the way back | C7 | 1 |
| B1 | MCA | SDK 1.14.0 opened with CR-0065 part 2, and the version step | D2, D8, D10 | – |
| B2 | MCA | `upgrade.bat` and `upgrade.sh` in the release; the M11 release's zip kept for T6 | C7 | 0.5 |

**Moved to M13** (owner ASV B, 2026-12-10), with their estimates, for M13's plan:

| Id | Who | What | After | Days |
|---|---|---|---|---|
| C2 | CDA | ECore's history worker (point 8): the bands and their checks, the slices, the copy and swap, the recovery, `history_thinning`, the second connection, the settings, the Monitor's line; tests on the ESA's PostgreSQL with days made old | M11 in `main` | 3 |
| T2 | ITA | Thinning: a day made old is thinned to its band; creates, other changes, users' moves, first and last moves kept; the picture and writes go on; a run stopped halfway leaves the day whole | C2 | 1 |
| U3 | UDA | Administrators Manual: the bands with the yearly example, the free space a copy needs, the History line | C2 | 0.25 |

## 3. Order and lanes

**The effort of the second and third parts** (without thinning):
- PDA: 6.25 days (D4 to D10);
- CDA: 13.25 days (C3 to C7);
- PCA-fmv: 3.5;
- PCA-terrain: 0.5;
- PCA-layer-panel: 0.5;
- PCA-mavlink: 0.25;
- PCA-map-view-2d: 0.25;
- ITA: 4.75;
- SRA: 1.5;
- UDA: 2.25;
- MCA: 0.5.

**The CDA is the critical lane,** with 15.75 days of work: C1 and C3 to C7.
- **C6 needs no CR,** so it fills the CDA's first 1.5 days while the PDA writes D1's CR. Thinning's C2 filled them before it moved to M13.
- **The CDA builds ECore's and the shell's halves from the approved CRs** and meets the PDA's SDK parts on the integration branch, as earlier milestones did:
  - C1 starts once D1's CR is approved;
  - C3 and C5 start once D4's CR is approved;
  - C7's call of the hook waits for D9's CR;
  - C4 waits for D7's schema.
- **C7 comes before C4,** so that the upgrade, which a release cannot ship without, is tested first.

**The lanes,** in days from the start, if the owner approves each CR when it is written:

| Lane | Tasks | Days |
|---|---|---|
| PDA | D1 (0 to 1.5); D4 (1.5 to 2.75); D3 (2.75 to 3.75); D2 (3.75 to 5.25); D6 (5.25 to 5.75); D5 (5.75 to 6.25), the window API first; D7 (6.25 to 7.75); D8 (7.75 to 8.75); D9 (8.75 to 9.25); D10 (9.25 to 10.25) | 10.25 |
| CDA | C6 (0 to 1.5); C1 (1.5 to 4), from D1's CR; C3 (4 to 6.5), from D4's; C5 (6.5 to 8.75: 2 days of work, finished against D8 at 8.75), from D4's; C7 (8.75 to 12.5), the hook's call last, after D9's CR (8.75 to 9.25); C4 (12.5 to 16), after D7 | 16, 15.75 of work |
| PCA-terrain | R1 (3.75 to 7.75), after D3 and E1; R2 (7.75 to 8.75), after C1; R3 (8.75 to 9.25), after D8 | 5.5 |
| PCA-fmv | F1 (3.75 to 5.25); F4 (5.25 to 5.75); F3 (6.5 to 9.5), after C3 and D5; F2 (9.5 to 11.5), after R2 | 7 |
| PCA-layer-panel | L1 (7.75 to 8.25), after D7; checked against C4 when it is in | 0.5 |
| PCA-mavlink, PCA-map-view-2d | M1 and P1 (8.75 to 9), after D8 (M1 also after M11 is in `main`); checked against C5 | 0.25 each |
| MCA | B2 (12.5 to 13), after C7 | 0.5 |

- **The end:**
  - **the build lanes** end at about 16 days, plus the waits for the three CRs' approvals (about 12.25 without the upgrade). The owner accepted the longer M12 (UQ6 A);
  - **the upgrade tool** (C7) ends at about 12.5, **the WMS heights** (F2) at about 11.5.
- **After them:**

  | Lane | Tasks |
  |---|---|
  | ITA | T3 (9.5 to 10.5); T5 (10.5 to 11.25); T1 (11.5 to 13.5); T6 (13.5 to 15.5); T4 (16 to 17) |
  | SRA | S1 (8.75 to 9.75); S3 (12.5 to 13); S2 (16 to 17) |
  | UDA | U1 (11.5 to 12.5); U4 (12.5 to 13.5); U2 (16 to 17.25) |

  So M12's tests end at about 17.25 days, against about 14.5 without the upgrade. That is less than the 4.5 days the owner was told when asked (UQ6), because C6 fills the CDA's idle start and the ITA, the SRA and the UDA take the upgrade while the CDA builds C4.
- **To keep it short:**
  - the owner approves D1's, D4's and D9's CRs as soon as they are written. Each day's wait for D1 moves the CDA's lane and the end by a day;
  - PCA-terrain may build R2 against the test kit's fake registry before C1 is in, and check it against ECore after.
- **To shorten it further:** the position field (C5, with D8, R3, M1, P1 and T5) could still move out, about 2 days off the CDA's lane. The owner kept it (UQ6 A).
- **Not moved:** `basemap-wms` and `uav-simulation` (ARQ A); the simulator's scenario format (ADR-0074 point 11).

## 4. Questions

None open. The first part's answers are in `wms-heights.md` section 9, the second part's in `m12-wall-history-layers.md` Part F, and the third part's in `upgrade.md` Part D.
