# ADR-0070: Heights from a WMS as BIL32, a third source of `terrain`, served to the camera through the server service `terrain.heights`; models placed and turned on that ground

- Status: **Accepted** (owner, ASB A, 2026-12-10, together with ADR-0071, on which it builds; proposed by the ACA 2026-12-09 and reworked 2026-12-10 to the owner's answers ARQ A, ARR B, ARS A, ARU A, ARV, ARW A and the ESA's ARX A to ARZ A), for M12. The options and the answers are in `docs/architecture/wms-heights.md`. **Point 9 amended in place by the owner** (AUO A, GQ1 B, 2026-12-12, through the MCA; the PDA's question in the `fmv` brief, section 14): a coarse ring of tiles out to 10 km round the camera, beside the 2 km of fine tiles. **Points 7 and 9 amended in place by the owner** (AUP A, G11, 2026-12-12, through the MCA; the PDA's assumption in the `terrain` brief, function 15): a `terrain.heights` call uses and fetches no WMS level finer than its posts need.
- Date: 2026-12-09; reworked 2026-12-10
- Deciders: Owner (advised by the ACA). The owner's ARO A and ARP A (2026-12-09, in the MCA's session); PCA-fmv for the 3D objects (owner, 2026-12-09); ARQ to ARZ (2026-12-10).
- Extends: ADR-0071 (server services between plugins; its first use), ADR-0049 (terrain analysis), ADR-0067 (models in the camera), ADR-0030 (hosts), ADR-0004 (workers and timeouts). **Amends ADR-0059 point 8:** it supersedes its terrain folder and `fmv`'s own DTED reader (point 9 below). ADR-0059 point 8 is amended in place (2026-12-10), as ADR-0069 did.

## Context

The owner wants the simulated camera's draped 3D picture to take its ground from a WMS, as it can already take its orthophoto from one. The heights come in BIL32: 32-bit float heights through WMS `GetMap`.

- **ARO A:** the WMS is a third height source of `terrain`, for all of its uses: viewsheds, height maps and the camera. So the camera takes its heights from `terrain`. Today `fmv` reads DTED itself (ADR-0059 point 8).
- **ARP A:** the ESA adds BIL output and a Sundsvall height layer to its GeoServer.
- **The 3D objects:** in that picture, each ground track's model stands on the ground the picture shows and is turned to its slope (owner, 2026-12-09; PCA-fmv).

**Constraints:**
- On the server, plugins exchange only what the SDK defines (gap analysis G3). Channels carry one-way JSON items of at most 64 KiB, and the service keys are the web's. ADR-0071 (ARR B) adds server services between plugins, and this ADR is their first use.
- There is no OGC standard for raw heights over WMS. BIL is GeoServer's community module `gs-dds`, after NASA World Wind:
  - no header, with the byte order and the no-data value set per layer on the server;
  - at most 512 × 512 per request;
  - pixel-is-area boxes (06-042 §7.3.3.6), and EPSG's axis order in 1.3.0.

  The paper's section 3 has the sources.

## Decision

1. **The WMS is `terrain`'s third height source** (ARO A), beside DTED and GeoTIFF.
   - **`terrain` fetches it itself** through the SDK's outbound HTTP (ARQ A), with no dependency on `basemap-wms`.
   - **The host comes only from `terrain`'s settings** (ADR-0030). The manifest declares `internet` with no hosts (CR-0022) and its reason.
   - **An access token** is named in the settings and kept in the credentials, as for `fmv`'s WMS (ADR-0060). It is never a setting.
2. **The settings:** an object `wms`, off by default, with:
   - **The server:**
     - `url`, `version` (`1.3.0` or `1.1.1`) and `layer`;
     - `crsCodes` (ARV): EPSG codes in order of preference, by default `EPSG:4326` and `EPSG:3006`. `terrain` asks in the first that the layer offers and that it can convert; in M12 it converts these two (EPSG:3006 through the SDK's `SwerefTm`). Another listed code is named in the status and skipped;
     - `token`, `source` and `licence`.
   - **The data:**
     - `byteOrder`, `big` (default) or `little`;
     - `noData`, default −9999;
     - `metresPerPost`, 1 to 1 000, default 10: the finest level, best equal to the layer's own resolution.
   - **Fetching:**
     - `requestsAtOnce`, 1 to 8, default 4;
     - `wms.timeoutSeconds`, 1 to 20, default 8, for one call to the server (not `terrain`'s own `timeoutSeconds` of a viewshed);
     - `cacheMegabytes`, default 512, at least 10.
   - **The format** is `application/bil32`.
3. **The capabilities:**
   - read at start, after a settings change, every hour, and when the settings panel asks;
   - **what they must give:** the layer, the chosen CRS among its CRSs (inherited ones included), and `application/bil32` among `GetMap`'s formats; else the status names what is missing;
   - **the layer's bounds** are where the WMS covers;
   - **parsed with DTDs and external entities off,** as `basemap-wms` does.
4. **The tiles:**
   - square, **256 × 256 posts**, on a fixed grid in the CRS;
   - **levels:** the finest at `metresPerPost`, and each coarser level doubles it, as far as 1 000 m. In EPSG:4326 a spacing is that many metres of latitude and the same angle of longitude;
   - **the request:**
     - the tile's posts, with the box widened by half a post on every side, so that the pixel centres fall on the posts;
     - `WIDTH` = `HEIGHT` = 256 and `STYLES` empty;
     - the `BBOX` in the CRS's axis order: latitude first for EPSG:4326 in 1.3.0, longitude first in 1.1.1, northing first for EPSG:3006 in 1.3.0;
     - only tiles inside the layer's bounds.
5. **Decoding:**
   - an answer must be exactly 256 × 256 × 4 bytes, row 0 north, in the set byte order;
   - an XML answer is a service exception, a failure with its text;
   - **no data:** the setting's value, NaN, the module's 32768, and heights outside −500 to 9 000 m (these are counted). A tile mostly outside that range makes the status say "check the byte order";
   - heights are taken as metres above mean sea level, as stored, as `terrain` takes GeoTIFF's (its brief, function 13).
6. **The cache and offline:**
   - **Where:** the tiles are kept in `terrain`'s plugin cache (SDK 1.13.0, CR-0062), with the limit `wms.cacheMegabytes`. The parsed tiles join the memory cap of cells.
   - **The key:** the CRS, the spacing and the tile. Each entry also holds its server's host and its layer, and **a tile of another server or layer is not used**, unlike `fmv`'s imagery: it is fetched again.
   - **Offline:** kept tiles serve with the server away and with fetching off.
   - **Fetching:** at most `requestsAtOnce` under way and 10 started a second. A failing server is tried again after 1 minute, then less often, at most every 15 minutes.
7. **The order of the sources** (ARS A; extends `terrain`'s function 13):
   - **Which height a point takes:** the finest source with data wins. The WMS is a source of its level's spacing, and on a tie a local file comes before it.
   - **Which spacing a request uses:** the WMS covers the points inside its layer's bounds, and the finest spacing that fits `maxCells` is used, as now.
   - **amended (owner AUP A, G11, 2026-12-12): a `terrain.heights` call** (point 8) uses and fetches **no WMS level finer than its posts need**: the coarsest level whose spacing is at most the posts' spacing, rounded to whole metres as the levels are, else the finest level. Kept tiles of a finer level are still used where they are held. Viewsheds and height maps keep the rule above. The `terrain` brief (function 15, criterion 39) has the details.
   - **Waiting:**
     - a viewshed or height map waits for the tiles it lacks until 2 s before its timeout. Points without them take the next source's heights, and the answer says "partly without WMS heights";
     - the camera never waits (point 8).
8. **`terrain` provides the service `terrain.heights`** (ARR B), through ADR-0071's server services between plugins, from SDK 1.14.0 (opened by CR-0065 part 2; ADR-0071's own CR). The `terrain` brief fixes its schemas.
   - **Its declaration:** in `terrain`'s `serverServices.provides`, version 1.0.0, with an answer of at most 4 MiB.
   - **The request:**
     - an area: a box in WGS84, `west`, `south`, `east` and `north`, in longitude and latitude order;
     - its `columns` and `rows` of posts, the box's corners being posts;
     - at most 1 024 × 1 024.
   - **The answer:**
     - **the JSON:**
       - `columns` and `rows`;
       - `spacingMetres`, the finest source used;
       - `incomplete`, while parts are still being fetched;
       - `partlyWithoutData`;
     - **the bytes:** the heights as 32-bit floats, little endian, row 0 north, in metres above mean sea level as the sources give them, NaN for no data.
   - **A failure** is ADR-0071's: no provider, a timeout, busy, invalid, or refused with `terrain`'s reason, e.g. an area too large.
   - **`terrain` answers at once** from what it holds (kept tiles, coarser levels, local files), marks the grid `incomplete`, and fetches the rest. It computes on its compute workers, as now.
   - **No permission:** the service serves plugins, not users (ADR-0071).
     - **The heights are not permission-bound data.** DTED, GeoTIFF and the WMS carry no labels, and the picture already showed `fmv`'s own DTED to anyone who sees the video.
     - **`plugin.terrain.use` guards a user's computing** at `terrain`'s endpoints: viewsheds and height maps, which keep it.
     - So the service grants nothing that permission protects (ADR-0071 point 8).
9. **`fmv`'s ground comes from `terrain.heights`** (ARO A, ARU A; supersedes ADR-0059 point 8's terrain folder and DTED reader):
   - **The tiles:** `fmv`'s worker asks for tiles of 128 × 128 posts on a fixed grid of its own within 2 km of where a camera looks, those ahead first, and posts them to the compute task as immutable messages.
   - **amended (owner AUO A, GQ1 B, 2026-12-12): a coarse ring out to 10 km.** The worker also asks for tiles of 128 × 128 posts **80 m apart** out to 10 km round the camera, after the fine ones, and the ground uses them where no fine tile is held. So an oblique view's far ground and horizon are not flat, as with M11's DTED read for 10 km round the camera. It is every 80 m tile meeting the 10 km circle, 10 to 16 at 62.4° N, by where the camera sits in its tile (the tiles narrow east to west with latitude; owner AWB, 2026-12-19, the count PCA-fmv's from the grid, 2026-12-20), planned again when the camera has moved 5 km; the `fmv` brief (function 51 and criterion 88) has the details. **Amended (owner AUP A, G11):** by point 7's rule for a service call, the ring's 80 m posts make `terrain` fetch only the level that matches 80 m (the 80 m level at the default `metresPerPost`), not the fine tiles, and the 2 km grid's posts take the level that matches them.
   - **An incomplete tile** is used at once and asked for again after 1 s, at most 4 requests outstanding per link.
   - **No provider, or a failure:** the ground is flat at 0 m (O5), and the status says so. `fmv` watches the service (ADR-0071) and asks again when `terrain` is up.
   - **The old setting:** `fmv`'s `terrainFolder` setting and its DTED reader go. The `fmv` brief says how a stored value is dropped.
   - **The vertical reference is unchanged:** `fmv` takes the heights as above the ellipsoid, as it takes DTED's today (`Terrain.height`). The service's "above mean sea level" does not change `fmv`.
10. **Models on that ground** (PCA-fmv; extends ADR-0067):
    - **The ground:** a ground track's model stands on the same surface the picture is draped over.
    - **The attitude:**
      - heights at 3 × 3 points over the model's box, along and across its heading, are fitted with a plane by least squares;
      - the model's centre stands on the plane;
      - pitch and roll are the plane's slopes along and across the heading, and the heading is kept.
    - **Where any of the nine points has no data,** the model stands level at its centre's height.
    - **The shadow** falls on the fitted plane (ARW A).
    - **Unchanged:** air tracks; the terrain still does not hide a model (ADR-0067 point 9); the pose; the SDK.
    - **The test:** on a synthetic 20° slope and on a ridge, the model's lowest corners lie within 2 px of the drawn ground at 1280 × 720.

## Alternatives considered

- **`terrain` fetches through `basemap-wms`** (the owner's sideband; not chosen, ARQ A):
  - one place for a server's address;
  - but a general server service between plugins, and a second, server-only `GetMap` path in a background plugin;
  - no tokens (ADR-0035 point 6);
  - and a dependency whose faults show in another plugin.
- **A typed height service the SDK defines, `emc2.heights`** (the ACA's recommendation; not chosen, ARR B): a smaller contract, but for heights only. The general service (ADR-0071) serves this and any later service between plugins.
- **Channels both ways:** 64 KiB items, no reply, and only the newest item per key.
- **ECore reads the heights**, as it reads models (ADR-0067): against ARO A, which makes the WMS `terrain`'s source.
- **`fmv` keeps its own folder as a fallback** (not chosen, ARU A): two grounds, and two readers to keep alike.
- **Local files first, the WMS only where they have none** (not chosen, ARS A): fewer fetches, but a fine national model never replaces coarse DTED. **The WMS first**: it ignores the local files' fineness.
- **WCS `GetCoverage` (GeoTIFF):** the standard way to get coverages, but not what the owner asked; a later source.
- **`uav-simulation` sends the models' attitude:** its own copy of the heights would be another ground than the picture's.

## Consequences

- **PDA:**
  - the CR for SDK 1.14.0's server services (ADR-0071);
  - the `terrain` and `fmv` briefs:
    - the `terrain` brief:
      - `terrain.heights`' schemas (point 8);
      - `crsCodes`;
      - its "Internet access: Not allowed" becomes the WMS as an optional server-side source, with the offline way (the local DTED and GeoTIFF, and the kept tiles) and the `internet` declaration;
    - the `fmv` brief: its use of `terrain.heights`, and dropping a stored `terrainFolder`.
- **CDA:** ECore's part of ADR-0071.
- **PCA-terrain:** the WMS source (points 1 to 7) and the service (point 8).
- **PCA-fmv:**
  - the ground from `terrain.heights` (point 9);
  - the models placed and turned (point 10), which can come first, on `fmv`'s current DTED surface.
- **PCA-basemap-wms, PCA-uav-simulation:** nothing.
- **ESA** (ARP A; ARX A to ARZ A): `emc2:terrain-sundsvall` in EPSG:4326, BIL32 little endian, from GeoServer's DDS/BIL community module, tried in a scratch copy first.
- **ITA:**
  - BIL decoding at a point where latitude ≠ longitude, in both WMS versions, on the ESA's layer;
  - the order of the sources;
  - offline from the kept tiles;
  - `fmv`'s ground from `terrain`, flat without it, and back when `terrain` starts again;
  - the models on a slope.
- **SRA:**
  - `terrain`'s outbound HTTP and its capabilities parsing;
  - the BIL decoder's limits;
  - `terrain.heights`' schemas and sizes, and ADR-0071's checks.
- **UDA:** the Administrators Manual: `terrain`'s WMS settings with `crsCodes`, a GeoServer layer's BIL settings (byte order, no data), and `fmv`'s ground from `terrain`.
- **MCA:** SDK 1.14.0, and the version step.
