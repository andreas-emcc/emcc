# Brief: terrain

- Status: **Reviewed by the ACA (2026-11-07, `docs/architecture/reviews/sdk-1-4-0-part-6.md`; T1, R2 and R4 taken). Approved by the owner (2026-11-07, KH).** With the owner's answers of 2026-11-07: Q19, **DTED only in M5; GeoTIFF moves to M6** (the ACA's note on ADR-0049 points 4 and 6, on `aca/sdk-1.4-part6-review`), and Q20, the assumptions A1 to A9, accepted (both confirmed as KC). · Milestone: M5 · Task: T-142 · Agent: PCA-terrain (new; worktree and browser-check port from the MCA)
- **Read first:** ADR-0049 (terrain analysis), ADR-0004 (workers), ADR-0019 (geodesy), ADR-0030 (offline, no paths from requests), ADR-0007 (coordinates), and the ESA's sheet `external/terrain/README.md` (the test data, and the DTED pitfalls it lists).
- **Updated 2026-11-08 for the owner's LE (PCA-terrain's decision 1, `pca-terrain/m5` `aeacd608`): Settings.** `timeoutSeconds` is 5 to 55, not 5 to 300: the SDK caps an endpoint and a compute worker at 60 s, so more had no effect. **Approved by the owner (2026-11-08, LI).**
- **Updated 2026-11-11 for M7 (T-166, T-167, T-157): functions 1 and 10 to 12, Settings, criteria 15 to 20, open questions Q53 and Q54, assumptions H1 to H3.** The height map in a circle, in 16 steps (no contract change), and the brief of the spike `terrain-live-drag`. The default `%emcc%/settings/terrain` (T-157; the M7 plan's Q2, the ACA's note on ADR-0049) waits for CR-0041 part H in ECore (lane H waits for lane C). **The height map and the spike can start first.** T-167 is the spike only in M7 (the plan's Q4). **Approved by the owner (2026-11-11, RJ A)**, with Q53 A (16 steps), Q54 A ("412 m") and H1 to H3. **Updated 2026-11-12 with the owner's RV C on H3:** the cross is a fixed size on screen, 16 px, not 1/20 of the radius (function 12, criterion 18). **Updated 2026-11-12 with the owner's SB A and SC A:** the release ships an empty `settings/terrain/` with a readme; a missing or unreadable folder stays **DEGRADED** with ECore's reason, an empty readable one is OK with "Height data: 0 cells" (functions 9 and 12, criterion 20; the owner's "error" meant a fault, not the ERROR level).
- **Updated 2026-11-24 for M10 (D3; M10's plan N1, owner AFJ A; Q3 A, the SDK's GeoTIFF reader, CR-0056 part 3, AFS A, with its build notes, AGF A): function 13, criteria 21 to 26.** GeoTIFF height data beside DTED, through `LocalFolder.geoTiffInfo` and `readGeoTiff`; from then the plugin declares `sdkVersion` `^1.10.0`. Functions 6 to 9 change only where function 13 says so.
- **Updated 2026-12-12 for M12 (D3; M12's plan points 1 and 2; ADR-0070 points 1 to 8, accepted by the owner, ASB A, with ARQ A, ARS A, ARU A and ARV; ADR-0071 and CR-0067, approved, AUG A): functions 14 to 17, the Server part, Interfaces, Settings, Internet access, criteria 27 to 38, assumptions G1 to G6.** A WMS as an optional third height source, fetched by `terrain` itself as BIL32, kept in the plugin cache and used offline; the server service `terrain.heights`, which `fmv`'s camera asks. The plugin declares `sdkVersion` `^1.14.0` from function 15's service declaration (R2); R1 (function 14) stays on `^1.13.0` (the MCA, 2026-12-12). Functions 1 to 13 change only where functions 14 to 17 say so. **Approved by the owner (2026-12-12, AUO A), with G1 to G6.** **Updated the same day for the owner's GQ1 B on `fmv`'s brief** (its coarse ring of 80 m posts out to 10 km): function 15's WMS level for a service call, criterion 39, assumption G11. **Updated 2026-12-19 after PCA-terrain's R3** (the owner's AVU A, through the MCA): function 18, the endpoints table, criterion 41 and G13 as built: at most four WMS tiles a position (256 a request), the lookup's own one-at-a-time slot, the WMS waited for even under a finer local file, a 413 when the DTED cells would not fit the cache, no DTED void filled from a coarser level, `null` for no data and for a tile too late. **Updated 2026-12-13 for M12's D8** (plan point 11; ADR-0075 point 4, ASS A, ASU A; CR-0068 part 5): function 18, `emc2.heights` from the web part and `GET /heights` (a login only), criteria 40 to 44, assumptions G12 and G13 for the owner; and **after PCA-terrain's R2** (the MCA): function 15's "held" tiles are those in memory, `incomplete` false in the WMS's back-off, criterion 34's sizes as built. **Updated 2026-12-12 after PCA-terrain's R1** (the MCA): function 14 and criteria 27 and 38 as built (a server that lists only `image/bil` or `application/bil` is used and asked for `application/bil32`, with a note; one with no BIL format is refused); `sdkVersion` `^1.13.0` for R1 and `^1.14.0` from R2.
- **Built against SDK 1.4.0** (`sdkVersion` `^1.4.0`): part 6's local folder and the overlay's `area` and `label` (`docs/plugins/sdk-v1.md`, "Part 6"). **From M10 `^1.10.0`** (function 13), **from M12 `^1.14.0`** with function 15's server service (R2; the server services of 1.14.0); R1's function 14 needs only the plugin cache of 1.13.0 and keeps `^1.13.0` (the MCA, 2026-12-12).

## Purpose

Two terrain tools for the operator (ADR-0049; T-142):
- **Range and bearing** between two points on the map: the geodesic distance and the bearings, on WGS84.
- **A viewshed** from a point: the ground that an observer at a height above the ground sees, for a target at a height above the ground, up to a range.

The heights come from **DTED** (levels 0, 1 and 2) in **one folder the admin sets**, from M10 also from GeoTIFF files there (function 13), and from M12 optionally from a **WMS** the admin names (function 14). Nothing is shipped. The results are the user's own overlay: shown in this browser only, never shared or saved (ADR-0049 point 8; the M5 plan's Q5).

## Kind and parts

- Kind: **utility** (it creates no objects). Properties: none.
- Parts: **server** (the height data, the computing, the endpoints) and **web** (the panel and the overlay).

## Functions

1. **Terrain panel** (default pane: right; in every workspace, A1): the two tools (three from M7: function 10), their fields and results, and **Clear**, which removes this plugin's overlay. Users without `plugin.terrain.use` do not see the panel.
2. **Range and bearing** (ADR-0049 point 2):
   - With the tool on, the user picks two points (`MapView.pickPoint`, twice); Escape ends the tool. Picking again starts a new pair and replaces the result.
   - The server computes it with the SDK's geodesy (`Geodesy.inverse`; the web SDK has no geodesy): the **distance**, the **initial bearing** at the first point and the **final bearing** at the second, from true north, and the **back bearing** (the final bearing + 180°, normalised).
   - **Shown:** a line between the points (geodesic, densified by the map view), a mark at each end, and a **label** at the middle with the distance and the initial bearing; the panel lists all four values and both positions. Distances in m below 1 000 m, else in km with two decimals; bearings in degrees with one decimal, three digits before it (`045.2°`).
   - It needs no height data, so it works while the folder is not set.
3. **Viewshed** (ADR-0049 point 3):
   - **Fields:** observer height above the ground (default 2 m, 0 to 1 000 m), target height above the ground (default 2 m, 0 to 1 000 m), maximum range (default 10 000 m, 100 m to the admin's maximum). Then the user picks the observer's point.
   - **The answer:** the visible ground as areas with holes, the data used (level, cells read), the time it took, and **"partly without data"** when some ground within range has no height data (A4).
   - **Shown:** the visible areas filled (green, 30 % opacity, a thin outline), the observer's point, and a thin circle of the maximum range: a closed `line` the plugin densifies itself (the overlay has no circle), counted against the overlay's caps with the areas (the ACA's R4). A new viewshed replaces the shown one; Clear removes both tools' results.
   - **While it runs** the panel shows "Computing…"; **at most one viewshed per user at a time** (ADR-0049 point 7): a second request is refused (HTTP 409, "a viewshed is already running for you").
4. **Line of sight** (ADR-0049 points 3 and 5):
   - A target cell is visible when the straight line from the observer's eye (the ground height at the observer plus the observer height) to the target's top (the cell's ground height plus the target height) passes above every height between them.
   - **Curvature and refraction:** a height at distance d is lowered by d² / (2 R) · (1 − k), with R = 6 371 000 m and k the admin's refraction coefficient (default 0.13).
   - **Heights** between the grid's samples are bilinear. The vertical reference cancels out, since one data set is used at a time (ADR-0049 point 5).
   - **The algorithm is PCA-terrain's** (for example R3, or a sweep), as long as criterion 8 holds against a brute-force check.
5. **The result's areas** (ADR-0049 point 8):
   - The visible cells are traced into polygons with holes along their cell edges, merged, and simplified to the data's cell size. Rings are closed, in longitude, latitude.
   - **Within the overlay's caps** (`OVERLAY_MAX_ITEMS`, `OVERLAY_MAX_POSITIONS`; `overlayProblem`): when the areas do not fit, the server simplifies with twice the tolerance, then four times, and so on, and the answer says it did. The map view never gets an overlay it refuses.
6. **Height data** (ADR-0049 point 4; owner, Q19):
   - **DTED levels 0, 1 and 2** (MIL-PRF-89020B), one file per cell, as `e<lon>/n<lat>.dt<level>` under the folder (the names in any case, `w`/`s` too). The plugin lists the folder and its `e…`/`w…` subfolders through `LocalFolder.list`, and reads each cell whole through `LocalFolder.read` (a level 2 cell is at most about 26 MB). **It queues its own calls** so that at most `LocalFolder.MAX_CONCURRENT_CALLS` are in progress, and a call answered `BUSY` waits for one of them to finish before it is made again, never retried in a loop (the ACA's R2). It checks each cell's header (origin, spacing, counts, checksums) against its name, and skips a cell that does not match, with a log line.
   - **Spacing differs by latitude zone** (the ACA's T1): the reader takes **both intervals from each cell's user header (UHL)** and checks them against the standard's zone table: the longitude interval is the latitude interval times 1 up to 50°, 2 from 50° to 70°, 3 to 75°, 4 to 80° and 6 to 90° (north or south). A cell whose intervals do not match its zone is skipped with a log line. Never assume square cells; the ESA's data, at 59° N, has twice the latitude interval.
   - **Voids** (−32767) count as no data.
   - **The index** of cells is made at start and again when the folder setting changes. A cell added later needs a change of the setting or a restart (A5).
   - **The plugin never opens a file itself:** every byte comes from `LocalFolder` (model rule 19), and the reader parses bytes only (the ACA's note on CR-0030).
7. **Which data a viewshed uses** (A3): the finest level with a cell at the observer's point, for the whole viewshed. **When that level needs more height cells within the range than the admin's cap**, the next coarser level that fits is used, and the answer says so. When none fits, the request is refused with its reason: the cells it needs and the cap (ADR-0049 point 7).
8. **Limits** (ADR-0049 point 7; the ACA's R5 on CR-0030): a timeout per request, a cap on the height cells per request, a cap on the memory of parsed cells (least recently used go first), all admin settings. A request over a limit is refused with its reason (HTTP 413 for the cap, 503 for the timeout).
9. **Status** (the Monitor): "Height data: n cells (level 2: a, level 1: b, level 0: c)", or "Height folder not set", or "Height folder not readable", from `LocalFolder`'s reasons; the folder itself is shown by ECore from the manifest's `folders`. **The levels** (owner, SB A and SC A, 2026-11-12): a folder that is missing or cannot be read (`MISSING`, "outside the emcc folder" included) **stays DEGRADED with ECore's reason**, as before M7 and as built (PCA-terrain `ff0741cc`, `Heights.updateStatus`; the owner's "error" meant a fault, not the ERROR level); **an empty, readable folder is OK**, "Height data: 0 cells".

## Functions (M7)

- **Built against SDK 1.5.0:** the height map needs no contract change: overlay `area`, `line` and `label` (SDK 1.4.0 part 6), `MapView.draw('circle')`, and a POST endpoint.
- **Category** (T-174): `geometoc`, in the manifest from SDK 1.6.0 (CR-0041 part F).
- **Can start first.**

10. **A height map in a circle** (T-166; owner, 2026-11-09, NF A). A third tool in the Terrain panel, **"Height map"**:
    - **The circle:** the user draws a circle (`MapView.draw('circle')`), with a radius from 100 m up to the admin's `maxRange` (the viewshed's limit). A larger circle is refused at the field's message, "At most <maxRange> km".
    - **The server** (`POST /heightmap` with the centre and the radius) reads the heights inside the circle:
      - **The level** is the finest that fits `maxCells`, as a viewshed (function 7), and the answer says which.
      - **The bands:** it takes the lowest and the highest ground inside the circle and divides that span into **16 equal bands** (owner, Q53 A: steps). Each band's cells are traced into areas with holes, as function 5 does, within the overlay's caps.
      - **A flat circle** (lowest = highest) gives one band.
      - **Ground without data** is left out, and the answer says "partly without data" (A4).
    - **The answer:** the bands (each with its index and its lowest and highest height), the highest point's position and height, the lowest height, the level, the cells read, the time it took, and whether it simplified.
    - **Shown:**
      - **The bands** filled, with no outline, at 50 % opacity (H1). Their colours run in 16 steps **from green (highest) through yellow to red (lowest)**: the band's place in the span, from 0 at the lowest to 1 at the highest, gives a hue from 0° (red) to 120° (green) at full saturation (H2).
      - **The highest point:** a **white cross of a fixed size on screen, 16 px** (owner, RV C, 2026-11-12; not 1/20 of the radius): two `line` items, each 16 px long, crossing at the point. The web part sizes them from the viewport's `resolution` (metres per pixel) and sets the overlay again when the view's resolution changes, so the cross keeps its size at every zoom (no contract change).
      - **The label** with its height in metres above mean sea level, rounded to the metre: **"412 m"** (owner, Q54 A), white with a dark halo, beside the cross.
      - **The circle's outline:** a thin `line` the plugin densifies itself, as the viewshed's range circle.
    - **The panel** shows the lowest and highest heights, a 16-step legend, the level and "partly without data" when it is.
    - **Heights are above mean sea level:** DTED's are (MIL-PRF-89020B, EGM96), so the label needs no conversion.
    - **One at a time:** a new height map replaces the shown one, and Clear removes it. **At most one viewshed or height map per user at a time** (409, as function 3).
    - **The limits:** the viewshed's timeout, `maxCells` and cache (function 8).

11. **Spike terrain-live-drag** (T-167; owner, NH B, NF A). PCA-terrain writes it in `spikes/terrain-live-drag/`, with a `README.md` of its results, before M7's terrain work is final. It changes no product code.
    - **The question:** can the viewshed and the height map follow a shape dragged live?
    - **What it measures:**
      - the server's time for a coarse viewshed and a coarse height map at typical radii (5, 10 and 25 km) and at DTED levels 0, 1 and 2, on the ESA's Stockholm and Sundsvall data, median and 95th percentile over at least 20 runs each;
      - the map's redraw rate for such an overlay (its areas at the same sizes) set again and again while a shape is dragged: frames per second, measured in the browser with `map-view-2d`, for at least 10 s per size.
    - **"Coarse"** is the spike's choice: for example the next coarser level, or every second sample. The README says what it used and how far the result differs from the full one.
    - **It passes** for a tool when a coarse result comes within about **500 ms** and the map redraws at least **5 times a second** (owner, NH B).
    - **If it passes,** the PDA writes a CR for a `MapView` interaction that drags a plugin's own overlay shape and reports each position, for a later milestone: PCA-map-view-2d builds it, and PCA-terrain the tools. If only the height map passes, live drag for it alone.
    - **The spike's README** has the numbers per tool, radius and level, the machine, the browser, and a pass or fail per tool.

12. **The height data folder's default** (T-157; the M7 plan's Q2, the ACA's note on ADR-0049; SDK 1.6.0, CR-0041 part H).
    - **The default:** `heightDataFolder` becomes **`%emcc%/settings/terrain`** instead of empty. So the Sundsvall demo zip (CR-0037), unpacked into the emcc folder, works without a setting.
    - **What the folder setting may be:**
      - **an absolute path, as before:** for example shared storage that other apps use too;
      - **a value that starts with `%emcc%/`:** ECore resolves it below the emcc folder (part H). A result outside it is unusable, with the reason "outside the emcc folder".
    - **The plugin does nothing new:** `LocalFolder` and its reasons stay as they are, and the status (function 9) shows them. The Monitor shows the setting as typed and the folder it resolves to (CDA).
    - **The release** ships an empty **`settings/terrain/`** with a short readme saying where the height cells go (MCA; owner, SB A and SC A, 2026-11-12). With no demo data the folder exists and is readable, so the status is **OK** with "Height data: 0 cells" (function 9); a folder that is missing or cannot be read stays DEGRADED with ECore's reason.

## Functions (M10)

13. **GeoTIFF height data** beside DTED (M10's plan N1; Q3 A; SDK 1.10.0 part 3):
    - **Which files:** every `.tif` and `.tiff` file in the height folder and its subfolders, to the same depth as the DTED cells (`LocalFolder.list`), in any case. The plugin asks `geoTiffInfo` once per file and keeps its `GeoReference`; **it never reads a file's bytes itself** (ADR-0049, model rule 19): ECore decodes on its folder threads with the SDK's reader.
    - **What is taken:** one band of `INT16`, `UINT16`, `INT32`, `FLOAT32` or `FLOAT64`, in **EPSG:4326 or EPSG:3006**, as metres above mean sea level as stored (`verticalCrs` is shown, not converted: RH2000 and EGM96 differ by under a metre in Sweden). Its `GDAL_NODATA` value, a NaN, and DTED's −32767 count as no data (function 6's voids). Anything else is **skipped**: 8-bit or several bands with the plugin's own message, another CRS, a rotated or a damaged file with the reader's `Reason` and message, and a window the reader answers `TOO_LARGE` for (over `MAX_DECODE_BYTES` decoded, a file of large strips) with that reason; each in a log line and the status's count of skipped files, as a DTED cell that does not match its name is.
    - **The sources by fineness:** each GeoTIFF file by its ground spacing (its pixel size, in metres at its centre for EPSG:4326), and DTED levels 2, 1 and 0 (about 30, 90 and 900 m). **A point's height comes from the finest source that covers it with data**; where two files of one spacing overlap, the one listed first by path.
    - **Which spacing a viewshed or height map uses** (extends A3): the finest source's at the observer's point, or the circle's centre. Where that source has no data within the range, each point takes the finest other source that covers it, and the answer says "partly from coarser data"; ground no source covers stays "partly without data" (A4). When the range at that spacing needs more samples than the admin's `maxCells`, the next coarser spacing that fits is used, resampling the same sources, and the answer says so (function 7); none fits: refused with its reason.
    - **Reading:** `readGeoTiff` for **windows**: the range's box through `GeoReference.window`, with a `step` that gives the spacing above, each answer at most `LocalFolder.MAX_RASTER_BYTES` (64 MiB) and a large window split into parts; the windows join the parsed cells under the memory cap (`cacheMegabytes`, least recently used first). A file larger than a read (`MAX_READ_BYTES`) is no longer a limit: only the window is decoded. The plugin's own queue keeps at most `MAX_CONCURRENT_CALLS` calls in progress (function 6, the ACA's R2), GeoTIFF calls counted with the DTED reads.
    - **Positions:** a raster's own georeference converts its samples (each sampled pixel's centre, CR-0056's build note, AGF A); **longitude before latitude** everywhere (ADR-0007).
    - **The index** is made at start and when the folder setting changes, as for DTED (A5).
    - **Status:** "Height data: n cells (level 2: a, level 1: b, level 0: c), m GeoTIFF files (finest d m), k skipped", the rest as function 9.
    - **Until ECore has the two calls** (the CDA's), they throw `UnsupportedOperationException`; the plugin then reports "GeoTIFF needs a newer emcc" once and uses DTED only. The test kit's `FakeFolders` with `GeoTiffTestFiles` serves tests now.

## Functions (M12)

- **Built against SDK 1.14.0:** the outbound HTTP (`http()`), the plugin cache (`cache()`, SDK 1.13.0, CR-0062), the SDK's EPSG:3006 conversion (through `GeoReference`; `SwerefTm` itself is package-private), and the server services (`services()`, CR-0067; `docs/plugins/reference/server-services.md`). **`sdkVersion`:** `^1.13.0` for R1 (function 14 uses nothing of 1.14.0), `^1.14.0` with R2's `serverServices` declaration (the MCA, 2026-12-12).
- **The order:** function 14 first (PCA-terrain's R1, after the ESA's test layer, E1), then function 15 (R2, once ECore's C1 is in; before that against the test kit's `FakeServices`). Function 16 is part of both.

14. **The WMS as the third height source** (ADR-0070 points 1 to 6; ARQ A, ARV):
    - **`terrain`'s own client** through the SDK's outbound HTTP, with no dependency on `basemap-wms` or `fmv`. **The host comes only from the setting `wms.url`** (ADR-0030), never from a request, a service call or the capabilities' own addresses: `GetMap` goes to `wms.url` with its own query, as `fmv`'s WMS does (its function 33).
    - **The access token:** `wms.token` names an HTTP credential, `emc2.http.credentials.<name>` (ADR-0060), never the token itself; it is never shown.
    - **The capabilities** (ADR-0070 point 3): `GetCapabilities` in `wms.version` (`1.3.0` or `1.1.1`), read at start, after a settings change, every hour, and when an admin presses **Get layers**; through the outbound HTTP with `maxResponseBytes` 16 MiB (`HttpCall.MAX_RESPONSE_BYTES`; a larger answer gives the reason "capabilities over 16 MiB"); **parsed with DTDs and external entities off**, as `basemap-wms` and `fmv` do. They must give:
      - the layer `wms.layer`;
      - **the CRS:** the first code in `wms.crsCodes` that the layer offers (its own CRSs or inherited ones; `CRS` in 1.3.0, `SRS` in 1.1.1) **and** that `terrain` converts. In M12 it converts `EPSG:4326` and `EPSG:3006` (through `SwerefTm`). Each listed code skipped is named in the status, e.g. "EPSG:3857 not converted", "EPSG:3006 not offered";
      - **a BIL format** among `GetMap`'s formats: `application/bil32`, or, as built in R1 (the MCA, 2026-12-12), `image/bil` or `application/bil` (any case). The ESA's GeoServer lists only `image/bil` and answers `application/bil32` all the same (its sheet, point 3), so `terrain` **always asks for `application/bil32`**, and when the server does not list it the status and the Monitor carry the note "the server lists <format>, not application/bil32; application/bil32 is asked for all the same". A server that lists no BIL format at all is refused ("application/bil32 not offered");
      - the layer's bounds in the chosen CRS (its `BoundingBox` for that CRS, else its geographic bounds converted).
      What is missing is named in the status ("layer not offered", "no usable CRS in crsCodes", "application/bil32 not offered"), and nothing is fetched.
    - **The tiles** (ADR-0070 point 4):
      - square, **256 × 256 posts**, on a fixed grid in the CRS from its origin (longitude −180, latitude −90 in EPSG:4326; easting 0, northing 0 in EPSG:3006);
      - **the levels:** the finest at `wms.metresPerPost`, each coarser one doubling it, the last at or below 1 000 m. In EPSG:4326 a spacing is that many metres of latitude (1° = 111 320 m) and the same angle of longitude;
      - **the request:** `GetMap` with `LAYERS` the layer, `STYLES` empty, `FORMAT=application/bil32`, `WIDTH=256`, `HEIGHT=256`, and `BBOX` the tile's posts widened by half a post on every side, so that each pixel's centre falls on a post (pixel-is-area); `CRS` in 1.3.0, `SRS` in 1.1.1;
      - **the axis order in `BBOX`:** latitude first for EPSG:4326 in 1.3.0, longitude first in 1.1.1; northing first for EPSG:3006 in 1.3.0, easting first in 1.1.1;
      - only tiles that overlap the layer's bounds are asked for.
    - **Decoding** (ADR-0070 point 5): an answer must be exactly 262 144 bytes (256 × 256 × 4), row 0 north, in `wms.byteOrder`. **An XML answer** is a service exception: a failure with its text (at most 200 characters). **Any other length or type** is a failure with its reason. **No data:** `wms.noData`, NaN, the module's 32768, and any height outside −500 to 9 000 m; these last are counted, and **a tile with more than half its posts outside that range** makes the status say "check the byte order". Heights are taken as metres above mean sea level, as stored, as GeoTIFF's are (function 13).
    - **The cache** (ADR-0070 point 6): each tile is one entry in `terrain`'s **plugin cache** (`cache()`), its 262 144 bytes as received or as 32-bit floats, PCA-terrain's choice, with a small header:
      - **the key:** `wms-heights.<crs number>-<spacing in metres>-<column>-<row>`, e.g. `wms-heights.4326-10-1234-5678`, within the cache's key rule;
      - **the header** holds the server's host and the layer. **A kept tile of another host or layer is not used** (heights of the wrong layer give wrong viewsheds): it is fetched again and overwritten. The cache is not emptied when the settings change;
      - **the size:** `limit(wms.cacheMegabytes × 1 048 576)` at start and at once after a change; ECore removes the least recently used entries. A put refused with `DRIVE_RESERVE` keeps nothing more until a put succeeds; the tile is still used, and the WMS line says "not keeping tiles (the drive is nearly full)";
      - **in memory:** a decoded tile joins the parsed cells under `cacheMegabytes` (function 8), least recently used first.
    - **Offline:** kept tiles serve with the server away and with `wms.enabled` off, as long as `wms.url` and `wms.layer` still name the same host and layer. A lost entry (`Missing`) is fetched again when the server answers.
    - **Fetching:** at most `wms.requestsAtOnce` requests under way and 10 started a second; each with `wms.timeoutSeconds`. A request that fails (a timeout, an HTTP error, a service exception, a bad length) marks the server failing: it is tried again after 1 minute, then after 2, 4 and 8, then every 15 minutes (G6), and a success ends it, as `basemap-wms` does. While it fails, waiting requests take the next source (function 16).
15. **The server service `terrain.heights`** (ADR-0070 point 8; ADR-0071; CR-0067):
    - **The declaration,** in the manifest's `serverServices.provides`:
      ```json
      { "name": "heights", "version": "1.0.0", "title": "Terrain heights",
        "description": "A grid of ground heights over a box in WGS84, from DTED, GeoTIFF and the WMS, finest first. 32-bit floats, little endian, row 0 north, metres above mean sea level as the sources give them, NaN for no data. At most 1024 x 1024 posts. Answers at once from what terrain holds; incomplete while WMS tiles are fetched. The heights carry no labels.",
        "request": { "type": "object", "additionalProperties": false,
          "required": ["west", "south", "east", "north", "columns", "rows"],
          "properties": {
            "west": { "type": "number", "minimum": -180, "maximum": 180 },
            "south": { "type": "number", "minimum": -90, "maximum": 90 },
            "east": { "type": "number", "minimum": -180, "maximum": 180 },
            "north": { "type": "number", "minimum": -90, "maximum": 90 },
            "columns": { "type": "integer", "minimum": 2, "maximum": 1024 },
            "rows": { "type": "integer", "minimum": 2, "maximum": 1024 } } },
        "answer": { "type": "object", "additionalProperties": false,
          "required": ["columns", "rows", "spacingMetres", "incomplete", "partlyWithoutData"],
          "properties": {
            "columns": { "type": "integer", "minimum": 2, "maximum": 1024 },
            "rows": { "type": "integer", "minimum": 2, "maximum": 1024 },
            "spacingMetres": { "type": ["number", "null"], "exclusiveMinimum": 0 },
            "incomplete": { "type": "boolean" },
            "partlyWithoutData": { "type": "boolean" } } },
        "answerBytes": 4194304 }
      ```
      No `requestBytes`: a request carries no bytes.
    - **The request:** a box in WGS84, `west`, `south`, `east` and `north`, in longitude and latitude order (ADR-0007), and its `columns` and `rows` of posts. **The box's corners are posts:** post (i, j), i from 0 at the west and j from 0 at the north, lies at longitude west + i · (east − west) / (columns − 1) and latitude north − j · (north − south) / (rows − 1).
    - **Beyond the schema, `terrain` refuses** (`REFUSED`, its reason in the failure's message): `west` not less than `east` ("west must be less than east"; a box across the antimeridian is two asks), `south` not less than `north`, and a box that needs more height cells than `maxCells` even at the coarsest spacing ("area too large: <n> height cells needed, at most <maxCells>"), as a viewshed is refused (function 7).
    - **The answer:**
      - **the JSON:** `columns` and `rows` as asked; `spacingMetres`, the spacing of the finest source used for any post, `null` when no post has data; `incomplete`, true while WMS tiles the box needs are still being fetched; `partlyWithoutData`, true when some post has no data;
      - **the bytes:** exactly `columns` × `rows` × 4, the heights as 32-bit floats (IEEE 754), **little endian**, row 0 north and each row west to east, metres above mean sea level as the sources give them, **NaN for no data**.
    - **The heights:** each post takes its height as a viewshed's point does (functions 13 and 16): the finest source with data there, bilinear. **The spacing** is the finest that fits `maxCells` over the box, as for a viewshed (function 7).
    - **The WMS level for a call** (GQ1 B; G11): a call uses and fetches **no WMS level finer than its posts need**: the coarsest level whose spacing is at most the posts' spacing (the box's height in metres divided by `rows` − 1, **rounded to whole metres**, as the levels are, G5), else the finest level. So `fmv`'s 10 m grid takes the 10 m level, and its 80 m ring the 80 m level (at the default `metresPerPost` 10: levels 10, 20, 40, 80 m…), and a 10 km ring never makes `terrain` fetch 10 m tiles. Kept tiles of a finer level are still used where they are held. Viewsheds and height maps are unchanged. The local files are read as they are.
    - **At once:** `terrain` answers from what it holds (the kept and fetched WMS tiles, coarser levels, the local files), marks the answer `incomplete` when WMS tiles at a finer spacing are missing, and asks for them (function 14). **"Held" is in memory** (as built in R2, the MCA, 2026-12-13): the plugin cache lists no keys, so a call reads the tiles held in memory and those of its own planned level, which it asks of the cache by key; tiles of another level kept only on disk are not read for it. **`incomplete` is false while the WMS is in its back-off** (G6), since nothing is coming; **`partlyWithoutData`** is true when any post has no height, whatever the cause (as built). It computes on its compute workers, as viewsheds are; the worker that serves keeps no state the compute workers touch (overview 4.2). **It never waits** for a fetch (ADR-0070 point 7). The asker's deadline is the asker's: an answer past it is dropped by ECore.
    - **No permission:** the service serves plugins, not users (ADR-0070 point 8, ADR-0071 point 8). The heights carry no labels, and `plugin.terrain.use` still guards the endpoints, except function 18's `GET /heights`.
    - **Not at a user's limit:** a call is not a user's viewshed, so the one-at-a-time rule (function 3) does not apply; ECore's `BUSY` limits the outstanding calls (CR-0067).
16. **The order of the sources and waiting** (ADR-0070 point 7; ARS A; extends functions 7 and 13):
    - **Which height a point takes:** the finest source with data there, the WMS being a source of the spacing of its tile's level. **On a tie, a local file comes before the WMS.**
    - **Which spacing a viewshed, a height map or a service call uses:** the WMS covers the points inside its layer's bounds, before any tile is fetched; the finest spacing that fits `maxCells` is used, as now.
    - **Waiting:** a viewshed or a height map asks for the WMS tiles it lacks and waits for them until 2 s before `timeoutSeconds`. Points whose tiles have not come by then take the next source's heights, and the answer says **"partly without WMS heights"** (the panel shows it beside "partly without data"). **A service call never waits** (function 15).
    - **With the WMS off, or failing,** the order is functions 7 and 13's, with the kept tiles as one more source.
17. **Status and the settings panel:**
    - **The Monitor's line** (ADR-0070 point 6), after the height data's line (functions 9 and 13): `WMS heights: fetching from <host>, <size> MB of <limit> kept (<n> tiles)`, `WMS heights: not fetching (off)`, or `WMS heights: not fetching from <host> (<reason>, since <time>)`, with the skipped CRS codes and "check the byte order" when they apply. **DEGRADED** while the WMS is on and its server fails or its capabilities lack what function 14 needs; the local sources still work.
    - **The service's lines** (its calls a minute, failures by reason, answer times) are ECore's (ADR-0071), not `terrain`'s.
    - **The settings panel:** the `wms` group, folded, off by default, with **Get layers** on `wms.layer`: a drawn field (SDK 1.10.0), as `fmv`'s `wms-layer` (its function 36), with the layers from the last capabilities (each layer's title and name; those that offer a code of `wms.crsCodes` that `terrain` converts first, the others marked "no usable CRS") and below it the kept size, "<size> MB of <limit> kept (<n> tiles)". Without `terrain`'s web part it falls back to a text field.
    - **The texts** say that the WMS is optional, that viewsheds work without it from the local files and the kept tiles, and that its host is contacted only by the server.

18. **`emc2.heights` for the settings form's position field** (ADR-0075 point 4; the owner's ASS A and ASU A; CR-0068 part 5; M12's plan point 11; PCA-terrain's R3, after D8 and R2):
    - **The web part provides `HEIGHTS`** (`emc2.heights`, web SDK 1.14.0): the manifest's `provides` gains `"emc2.heights"`, and `activate` calls `ctx.services.provide(HEIGHTS, …)` in the main page (not in a window page). **`heightAt(positions)`:** 1 to `HEIGHTS_MAX_POSITIONS` (64) positions, else it rejects with an `Error` and sends nothing; a position's third number is ignored; one `GET` to function 18's endpoint; it resolves with one entry per position, in order, metres or `null`; any answer but 200 rejects with an `Error` that carries the status and the reason.
    - **The endpoint `GET /heights?at=<lon>,<lat>;<lon>,<lat>…`** (a `GET`, since a `POST` endpoint needs a permission and this one needs **a login only**, ASU A; G12):
      - **`at`:** 1 to 64 pairs separated by `;`, each `longitude,latitude` in decimal degrees, **longitude first** (ADR-0007), longitude −180 to 180, latitude −90 to 90. Anything else answers 400 with the reason, for example "at: 65 positions, at most 64" or "at 2: latitude 95 outside -90 to 90" (the words are PCA-terrain's).
      - **The answer:** `{ "heights": [h | null, …] }`, one per position in order: each position takes its height as a viewshed's point does (functions 13 and 16): the finest source with data there, bilinear, **metres as the sources give them**, `null` where no source has data **and also where its WMS tile came too late** (as built in R3: the form cannot tell the two apart, which ASS A accepts). The settings form takes them as HAE (ASS A), as `fmv`'s camera does. **A DTED void is not filled from a coarser level:** where a finer level covers the position it is the only level read, as for a viewshed (as built).
      - **The WMS:** where the WMS is on and covers a position, the tile of the default level (`metresPerPost`) is asked for if it is not held, and the endpoint **waits for it until 2 s before its timeout** (10 s), as a height map does (function 16); a position whose tile has not come takes the next source's height. **The WMS is waited for even where a finer local file covers the position** (a 2 m GeoTIFF, or DTED level 2 at a `metresPerPost` of 40 or more), as written here; the finer local source then gives the height anyway (as built in R3; a cheaper rule that does not wait there is possible and not built). Its fetches go only to the host in `wms.url` (ADR-0030), never to one from the request, and **at most four tiles per position** (G13 as built): a bilinear height takes two samples on each axis, so a position whose first sample is the last of a tile's row or column needs the next tile too (two, or four at a corner; about 1 position in 128), so at most 256 tiles a request.
      - **One at a time per user, in a slot of its own** (as built in R3): a second lookup of the same user while one runs is refused (409, with a reason such as "a heights request is already running for you"), but a viewshed or a height map that runs does not refuse it, nor it them, so a long viewshed never blocks the settings form.
      - **What one lookup may read is bounded** (as built in R3, from its review): the DTED cells its positions need must fit `cacheMegabytes`, else **413** "the positions need <n> MB of height cells at once, at most <m> MB: ask for fewer places".
      - **Before the index is built** a lookup waits for it; with no folder set, or one not readable, it goes on with no local files (the kept WMS tiles may serve it, else `null`).
      - **No permission beyond a login** (ASU A): an admin filling settings may lack `plugin.terrain.use`; heights carry no labels and a lookup is cheap. The SRA checks what a logged-in user can make it fetch (ADR-0075 point 4).
    - **Not in a window page:** `terrain` has no window views; its web part provides the key in the main page only, where the settings form is.

## Server part

- **Workers** (ADR-0004; overview 4.2): one worker owns the index, the cache and who is computing; the line of sight runs on **compute workers** (`WorkerSpec.compute(true)`), never on threads of its own. Messages are immutable: a parsed cell travels as `Bytes` or an immutable form, never as a shared array (`PluginRules`).
- **Endpoints**, each needing `plugin.terrain.use` (overview 4.4):

  | Endpoint | Body | Answer |
  |---|---|---|
  | `POST /range` | `{ "from": [lon, lat], "to": [lon, lat] }` | `{ "distance": m, "initialBearing": °, "finalBearing": °, "backBearing": ° }` |
  | `POST /viewshed` | `{ "observer": [lon, lat], "observerHeight": m, "targetHeight": m, "maxRange": m }` | `{ "areas": [[ring, …], …], "level": 0–2, "cells": n, "simplified": n, "partlyWithoutData": bool, "millis": n }` |
  | `GET /status` | – | the index: levels, cells, the area they cover |
  | `POST /wms/capabilities` (M12; `settings.admin`, not `plugin.terrain.use`) | – | a `GetCapabilities` to the **saved** `wms.url` (never a host from the request), answering the layers (name, title, CRSs, whether `terrain` can use them) and the formats, kept for the drawn field |
  | `GET /wms/source` (M12; `settings.admin`) | – | the last capabilities' layers, the kept size and the WMS line's state |
  | `GET /heights?at=<lon>,<lat>;…` (M12, function 18; **a login only**, not `plugin.terrain.use`, ASU A) | – | `{ "heights": [h \| null, …] }`, one per position (1 to 64); 400, 409 (its own slot) or 413 (the cells would not fit the cache) |

  The server checks every value (positions, heights, range within the admin's maximum) and answers 400 with the reason. **No request names a path or a file** (ADR-0030): the folder comes from the settings only.
- **Manifest:** `folders: [{ "id": "heights", "setting": "/heightDataFolder", "reason": "DTED height data for viewsheds" }]`.
- **Manifest from M12:**
  - `internet: { "hosts": [], "reason": "Heights from a WMS an admin names in the WMS heights settings, off by default. No host is contacted by default; the host comes only from that setting, and the tiles are kept so that viewsheds and the camera work offline." }` (CR-0022: no default hosts);
  - `serverServices: { "provides": [ <function 15's declaration> ] }` (R2);
  - `provides: ["emc2.heights"]` (R3, function 18), besides `requires: ["emc2.map-view"]` and `uses: ["emc2.coordinates"]`;
  - `sdkVersion` `^1.13.0` in R1, `^1.14.0` from R2.

## Out of scope (M5)

**GeoTIFF** (owner, Q19: M6; **M10: function 13**), saving a viewshed (a MultiPolygon in the data model, a later CR; the M5 plan's Q5), height profiles, several observers at once, heights under the cursor, hill shading, shipping height data (a CR, as CR-0009), DTED in other layouts than one file per cell.

## Interfaces

| Direction | What |
|---|---|
| Provides | The panel "Terrain"; the endpoints above; **from M12 the server service `terrain.heights`** (function 15), which `fmv` asks, and **the web service `emc2.heights`** (function 18), which the shell's position field uses |
| Requires | `MapView`: `pickPoint`, `createOverlay` with `area` and `label` (SDK 1.4.0 part 6); `fetch` on `ctx.serverBase`; the server's `LocalFolder` (part 6), `Geodesy`, compute workers; **from M12** the outbound HTTP, the plugin cache, `SwerefTm` and `services().serve` |
| Objects | None: it reads, creates and changes no objects |

## Dependencies

None beyond the SDKs and React (shared). No library for DTED (ADR-0049 point 6).

## Settings

| Setting | Default | Limits |
|---|---|---|
| `heightDataFolder`: the folder's absolute path, or from M7 one under `%emcc%/` (function 12) | empty (not set); **from M7 `%emcc%/settings/terrain`** | an admin sets it; the Monitor shows it |
| `refractionCoefficient` | 0.13 | 0 to 1 |
| `maxRange` (m) | 50 000 | 1 000 to 200 000 |
| `maxCells` (height cells per request) | 10 000 000 | 100 000 to 100 000 000 |
| `timeoutSeconds` | 30 | 5 to 55 (owner, LE, 2026-11-08: the SDK caps an endpoint and a compute worker at 60 s) |
| `cacheMegabytes` (parsed cells) | 256 | 32 to 2 048 |
| **`wms`** (M12; function 14), an object, folded in the form: | | |
| `wms.enabled` | off | |
| `wms.url` | empty | an `http` or `https` URL; the only source of the host (ADR-0030) |
| `wms.version` | `1.3.0` | `1.3.0` or `1.1.1` |
| `wms.layer` | empty | the layer's name; drawn with Get layers (function 17) |
| `wms.crsCodes` | `["EPSG:4326", "EPSG:3006"]` | 1 to 8 codes `EPSG:<digits>` (the count the PDA's, G5), no duplicates, in order of preference (ARV) |
| `wms.token` | empty | the name of an HTTP credential (ADR-0060) |
| `wms.source`, `wms.licence` | empty | at most 256 characters each (G5); shown in the Monitor |
| `wms.byteOrder` | `big` | `big` or `little` (the ESA's layer: `little`) |
| `wms.noData` | −9999 | any number |
| `wms.metresPerPost` | 10 | whole metres (G5), 1 to 1 000; best the layer's own resolution, so the levels and the cache keys are whole metres |
| `wms.requestsAtOnce` | 4 | 1 to 8 |
| `wms.timeoutSeconds` | 8 | 1 to 20: one call to the server, not a viewshed's `timeoutSeconds` |
| `wms.cacheMegabytes` | 512 | at least 10, no maximum (as `fmv`'s; the admin keeps it small enough for the drive) |

Changes apply at once (ADR-0031); a changed folder rebuilds the index. **From M12** a change in `wms` reads the capabilities again; kept tiles stay (function 14). Every key is new and optional with its default, so M11's stored settings stay valid (ADR-0076 point 4; M12's plan point 12). The settings reach every logged-in browser, so the folder's path is visible to them (A8).

## Permissions

`plugin.terrain.use`, "Use the terrain tools": both tools and every endpoint (A2). Without it the panel is hidden and the endpoints answer 403.

## Internet access

**Until M12: not allowed. From M12: an optional server-side source** (function 14; ADR-0070 point 1, ADR-0030):
- **Only the server part** fetches, through the SDK's outbound HTTP, from the host in `wms.url` and nothing else; never a host from a request, a service call or the capabilities. The web part talks only to the emc2 server.
- **The manifest declares it:** `internet` with no default hosts and its reason (Server part).
- **The offline way:** the local DTED and GeoTIFF (functions 6 and 13) and the kept WMS tiles. With the WMS off (the default), or its server away, every tool and the service work from them; only ground the local files do not cover and no tile was kept for is without data.

## Acceptance criteria

Every position in a test has latitude ≠ longitude (ADR-0007). The unit tests use small DTED cells written for the test; the ESA's Stockholm data is for the live check.

1. **Range:** from [18.0686, 59.3293] to [17.6389, 59.8586] (Stockholm to Uppsala) gives the distance and bearings of `Geodesy.inverse` within 1 mm and 1e-6°; the back bearing is the final + 180° normalised; a pair across the antimeridian gives the short way.
2. **Range on the map:** the line, the end marks and the label at the middle; the panel's four values in the units of function 2; picking again replaces them.
3. **DTED reading:** cells of levels 0, 1 and 2 written for the test, at 59° N (longitude interval twice the latitude's), 72° N (three times), 85° S (six times) and south of 50° (equal), each from its header (T1), read with their heights at known points; a bad checksum, a header that does not match the name, intervals that do not match the zone and a void are handled as function 6 says.
4. **The folder's rules:** the cells are found through `LocalFolder.list` and read through `read` only (`PluginRules` passes; the fake's `calls()` shows them); with the setting empty, missing or changed, the status and the answers say so, and a change rebuilds the index.
5. **Index and levels:** with levels 0, 1 and 2 present, a viewshed uses level 2; with `maxCells` too small for level 2 but enough for level 1, level 1 and the answer says so; too small for all, refused with the cells needed and the cap.
6. **A flat plain:** an observer 2 m above a flat cell sees a disc out to the range, minus what curvature hides: with k 0.13, a 2 m target beyond the horizon distance of both heights is not visible.
7. **A ridge:** a cell grid with one ridge hides the ground behind it, from a known distance on, within one cell.
8. **Against brute force:** on a 200 × 100 test grid with random hills, the visible cells equal a brute-force line-of-sight check of every cell (heights sampled every half cell along the line, bilinear) for at least 99 % of the cells.
9. **The areas:** the result's rings are closed, in longitude, latitude, holes inside their exterior; they pass `overlayProblem`; a result too large is simplified until it fits, and the answer says so.
10. **Limits:** a second viewshed of the same user while one runs is refused (409); one over the timeout is refused (503); the cache never holds more than `cacheMegabytes`.
11. **Permissions:** without `plugin.terrain.use` the panel is hidden and every endpoint answers 403.
12. **Values:** a range over `maxRange`, a negative height or a position out of range is refused with its reason (400).
13. **Partly without data:** a viewshed at the edge of the data says so, and the ground without data is not shown as visible.
14. **Live check** (in the browser, with the ESA's Stockholm data, recorded in the handover): range and bearing across Stockholm; a viewshed from a hill near 59.33 N, 18.07 E with the folder at `…\terrain\dted`, which crosses 18.0 E and so joins the two cells; the same at level 1 by `maxCells`; the folder emptied in the settings and set again.
15. **(M7) Bands:** on a test grid rising evenly from 100 m in the south to 260 m in the north, a circle over all of it gives 16 bands of 10 m each, from south to north, each band's rings closed and passing `overlayProblem`. The colours run from red (lowest) to green (highest), and the highest point is on the north edge with the label "260 m".
16. **(M7) A flat circle** gives one band and the label of its height; a circle partly without data says "partly without data" and leaves that ground out.
17. **(M7) Limits:** a radius above `maxRange` is refused with its reason (400); a height map while the same user's viewshed runs is refused (409); one over `maxCells` at every level is refused with the cells needed.
18. **(M7) In the browser** (the ESA's Sundsvall data): a 10 km circle near 62.39 N, 17.31 E shows 16 coloured bands, the white cross on the highest ground and its label; the cross is 16 px wide before and after a zoom in (RV C); Clear removes it.
19. **(M7) The spike** (function 11): its README has the numbers and a pass or fail per tool, and no product code changed.
20. **(M7) The default** (function 12): a fresh install's `heightDataFolder` is `%emcc%/settings/terrain`; with the fake folder resolved there and the demo cells in it the index finds them; with the setting `%emcc%/../elsewhere` the status is DEGRADED with ECore's reason "outside the emcc folder"; an absolute path works as before. With the folder empty and readable the status is OK with "Height data: 0 cells"; with it missing, or not readable, the status is DEGRADED with ECore's reason (SB A, SC A).
21. **(M10) GeoTIFF read:** with `GeoTiffTestFiles.HEIGHTS_3006_INT16` and `HEIGHTS_4326_FLOAT32` in the fake folder, the index has both, and the heights at test points (latitude ≠ longitude) equal the files' formulas within the sampling; their no-data pixels count as no data; every byte came through `geoTiffInfo` and `readGeoTiff` (the fake's `calls()`; `PluginRules` passes).
22. **(M10) Skipped files:** `ORTHO_4326_RGB` (3 bands, the plugin's message), `ROTATED` and `PLAIN` (the reader's reasons) are skipped, each with its reason in a log line, and counted in the status; a fake answer of `TOO_LARGE` skips its file.
23. **(M10) The finest source:** a 2 m GeoTIFF over part of a level 2 DTED cell: a point inside it takes the GeoTIFF's height, one outside the DTED's; a viewshed from inside uses the 2 m spacing and says "partly from coarser data" when its range leaves the file.
24. **(M10) The cap:** a viewshed whose range at the GeoTIFF's spacing needs more than `maxCells` uses a coarser spacing and says so.
25. **(M10) Windows:** a viewshed reads only the windows its range needs (the fake's `calls()` name their regions), none larger than `MAX_RASTER_BYTES`.
26. **(M10) Without ECore's calls:** a `LocalFolder` whose GeoTIFF calls throw gives the status note once and DTED results as before.

27. **(M12) Capabilities:** with the outbound HTTP fake answering a 1.3.0 and a 1.1.1 capabilities document: the layer, `EPSG:4326` chosen with `crsCodes` `["EPSG:3857", "EPSG:4326"]` and "EPSG:3857 not converted" in the status; `EPSG:3006` chosen when listed first and offered, also when the layer only inherits it; a layer whose server lists no BIL format, or without any usable code, is named and nothing is fetched; one whose server lists only `image/bil` (or `application/bil`) is used, asked for `application/bil32`, with the note in the status. A document with a DTD that declares an external entity is read without resolving it.
28. **(M12) The request** (latitude ≠ longitude): at `metresPerPost` 10 in EPSG:4326 1.3.0, the tile holding 17.3 E, 62.4 N is asked with `BBOX` in latitude, longitude order, widened by half a post, `WIDTH=256&HEIGHT=256&FORMAT=application/bil32&STYLES=`; the same tile in 1.1.1 has longitude first and `SRS`; in EPSG:3006 1.3.0 northing first. The URL's host is `wms.url`'s. A tile outside the layer's bounds is not asked for.
29. **(M12) Decoding:** a 262 144-byte answer of known heights decodes in both byte orders; 262 140 bytes and an XML service exception are failures with their reasons; `noData`, NaN, 32768 and −600 are no data, the last counted; a tile in the wrong byte order makes the status say "check the byte order".
30. **(M12) The cache and offline** (with `FakeCache`): fetched tiles are kept under their keys with the host and the layer; with the fake server failing and `enabled` off, a viewshed over kept ground uses them; a kept tile of another layer is not used and is fetched again; `limit` follows `wms.cacheMegabytes` at once; `driveReserve(true)` gives the WMS line's "not keeping tiles"; `lose` makes a tile fetched again.
31. **(M12) Fetching:** with 40 tiles wanted and the fake holding its answers, at most `requestsAtOnce` are in flight and at most 10 start in a second; a failing server is tried again after 1 minute, then 2, 4, 8 and 15 (with `advance`).
32. **(M12) The order:** a 10 m WMS tile over part of a level 2 DTED cell (30 m) gives a point inside it the WMS's height and one outside the DTED's; a WMS level of 30 m over a 30 m GeoTIFF gives the GeoTIFF's height (a tie: the local file first).
33. **(M12) Waiting:** a viewshed whose WMS tiles the fake holds back past `timeoutSeconds` − 2 s answers in time with the next source's heights and "partly without WMS heights"; with the tiles answered in time, it uses them.
34. **(M12) The service's declaration:** `terrain`'s manifest validates (data model 1.14.0, rule 25); `ServiceContract.read(plugins/terrain/plugin.json, "heights")` passes a 1 024 × 1 024 request and fails 1 025 columns, a missing `rows` and an extra key; an answer of 3 × 2 posts with 24 bytes passes, and one of 1 025 rows, or with 4 MiB + 1 bytes, fails. **The exact size, `columns` × `rows` × 4 bytes,** is not a schema's to say (`ServiceContract` checks only `answerBytes`), so it is tested on `terrain`'s own answers: every answer in criteria 35 to 37 carries exactly that many bytes (as built in R2, the MCA, 2026-12-13).
35. **(M12) The service's grid** (with `FakeServices.ask`): a request of 3 × 2 posts over a test grid rising to the north, with west 17.0, east 17.2, south 62.3, north 62.4 (latitude ≠ longitude), answers 24 bytes little endian with row 0 the northern row, each height the grid's within 1e-3 m at its post; a box partly off the data gives NaN there and `partlyWithoutData`; `spacingMetres` is the source's.
36. **(M12) The service at once:** with the WMS on and its tiles not yet fetched, an ask is answered within one `runUntilIdle` from the DTED, with `incomplete` true, and the tiles are asked for; when they have come, the same ask answers with the WMS's heights and `incomplete` false. No call waits for a fetch.
37. **(M12) The service's refusals:** west 17.2 and east 17.0, and south above north, give `REFUSED` with their reasons; a box over `maxCells` at every spacing gives `REFUSED` "area too large: …"; a request with 1 025 columns gives `INVALID_REQUEST` (the fake's check) and never reaches the plugin.
38. **(M12) Live** (in the browser, with the ESA's `emc2:terrain-sundsvall`, recorded in the handover): Get layers lists the layer; the GeoServer lists only `image/bil`, so the Monitor line carries the note that `application/bil32` is asked for all the same; with `byteOrder` `little` it says "fetching from <host>" and a size kept; a height map near 62.39 N, 17.31 E matches the one from the Sundsvall DTED within the data's difference (the ITA's T1 measures it); with the GeoServer stopped, the same height map works from the kept tiles and the Monitor says "not fetching from <host> (…)".
39. **(M12) The WMS level for a call** (GQ1 B): with `metresPerPost` 10, an ask of 128 × 128 posts 80 m apart asks only 80 m tiles, and one 10 m apart only 10 m tiles; a held 10 m tile is used inside the 80 m ask. With `metresPerPost` 15 (levels 15, 30, 60, 120 m…), the 80 m ask takes the 60 m level. A box whose posts' spacing computes to 79.99 m counts as 80 m.
40. **(M12) `GET /heights`** (with the outbound HTTP fake and a test grid; latitude ≠ longitude): `at=17.31,62.39;17.32,62.40` answers two heights that equal a viewshed's point heights there, in that order, and `at=62.39,17.31` (swapped) answers the grid's height at that other place or `null`; a position outside every source is `null`.
41. **(M12) Its limits:** 65 pairs, an empty `at`, a pair with one number, `17.31,95` and `190,62.39` answer 400 with their reasons; a second request of the same user while one waits is refused (409), while a viewshed of that user does not refuse it; positions whose DTED cells exceed `cacheMegabytes` answer 413; a position at a tile's corner fetches four tiles, one inside a tile one; a user with no permission but a login gets the heights, and no request reaches a host but `wms.url`'s.
42. **(M12) Its WMS wait:** with the WMS on and the fake holding a tile back past the endpoint's timeout − 2 s, the answer comes in time with the next source's height for that position; with the tile answered at once, the WMS's height.
43. **(M12) `emc2.heights` in the web part** (the web test kit, with `fetch` faked): after activation the plugin provides `HEIGHTS`; `heightAt` of two positions makes one `GET` with `at` in longitude, latitude order and resolves the answer's list; 0 and 65 positions reject without a request; a 503 rejects with the status.
44. **(M12) Live** (with the CDA's position field, C5, and `mavlink`'s `home`): over Sundsvall's DTED, "Height from the terrain" fills the home's height with the DTED's there; a position off the data leaves it typed and says why.

## Open questions for the owner

**M12 (2026-12-12), the PDA's assumptions, approved by the owner (AUO A); G11 added for GQ1 B, for the owner's approval:**
- **G1:** the service's box is refused when it crosses the antimeridian (west ≥ east): an asker asks for two boxes. `fmv`'s grid never crosses it in practice.
- **G2:** the service's spacing follows `maxCells` as a viewshed's (function 7), and a box too large even at the coarsest spacing is `REFUSED` with the cells needed, so one call never reads more than an admin allows a viewshed.
- **G3:** `POST /wms/capabilities` and `GET /wms/source` need `settings.admin`, as `fmv`'s do, not `plugin.terrain.use`: they read the admin's server.
- **G4:** the WMS's status makes `terrain` DEGRADED only while the WMS is on and failing; the service's calls never change `terrain`'s level.
- **G5:** the `wms` limits ADR-0070 point 2 leaves open: `crsCodes` 1 to 8 codes, `source` and `licence` at most 256 characters each, and `metresPerPost` in whole metres (so the levels and the cache keys are whole metres).
- **G6:** the failing server's back-off: 1 minute, then 2, 4 and 8, then every 15 minutes (ADR-0070 point 6 gives only "1 minute, then less often, at most every 15 minutes").
- **G12 (D8, for the owner's approval):** `GET /heights` is a `GET` with the positions in its query, since the SDK refuses a `POST` endpoint without a permission (CR-0026) and ASU A asks for a login only; 64 pairs fit any address.
- **G13 (D8; as built in R3, the owner's AVU A):** the endpoint fetches the WMS tiles of the default level a position needs, **at most four** (two samples on each axis; a tile's edge or corner), waits as a height map does (until 2 s before its 10 s timeout), and is one at a time per user in a slot of its own, so a logged-in user can make `terrain` fetch at most 256 tiles of its own server per request, one request at a time, and read no more DTED cells than the cache holds (413).
- **G11 (with GQ1 B):** a service call's WMS level follows its posts' spacing (function 15), so `fmv`'s coarse ring costs `terrain` a few coarse tiles, not a hundred fine ones; G1 to G10 do not cover it. It narrows ADR-0070 point 7's "the finest spacing that fits `maxCells`" for service calls, so the ACA notes it with the ring, in points 7 and 9.


**M7 (2026-11-11), answered by the owner (RJ A):** Q53 A, Q54 **A**, and H1 to H3 accepted. The questions as asked:
- **Q53, steps or a smooth gradient** (function 10; T-166's row): A, **16 filled steps**, overlay areas, no contract change; B, a smooth gradient, which needs an image overlay in the map view and its own CR part. **Recommended: A.**
- **Q54, the label's form** (function 10): A, "412 m"; B, "412 m AMSL"; C, "Highest: 412 m". **Recommended: B**, since the owner asked for the height above mean sea level and outside users read it without the panel.
- **The assumptions H1 to H3** (with Q63): **H1** the bands at 50 % opacity without outlines; **H2** the hue from red (0°) to green (120°) over the span; **H3** the cross's arms 1/20 of the radius (**changed by the owner, RV C, 2026-11-12:** a fixed 16 px on screen).

**Answered by the owner (2026-11-07):**
- **Q19, GeoTIFF:** skipped in M5, for M6. The alternatives were the plugin's own reader for the common layouts, or a library approved first.
- **Q20, the assumptions A1 to A9:** accepted as written.

**The assumptions (accepted, Q20):**
- **A1:** the panel is in every workspace (View and Simulation), default pane right.
- **A2:** one permission, `plugin.terrain.use`, for both tools.
- **A3:** a viewshed uses the finest level at the observer's point for the whole result, and falls back to a coarser level when the finest exceeds `maxCells` (function 7).
- **A4:** ground within range without height data is not shown as visible, and the answer says "partly without data".
- **A5:** the index is made at start and when the folder setting changes; there is no rescan button.
- **A6:** the defaults: observer and target 2 m, range 10 km, admin maximum 50 km, refraction 0.13, 10 million cells, 30 s, 256 MB.
- **A7:** range and bearing go through the server, since the web SDK has no geodesy.
- **A8:** the folder's path is a normal setting, so every logged-in browser receives it (settings hold no secrets; a path is not one).
- **A9:** the viewshed's look: green fill at 30 %, a thin outline, the observer's point and the range circle.
