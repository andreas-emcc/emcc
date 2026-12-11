# Heights from a WMS as BIL32, and 3D objects on the terrain (M12): options

- **Status:** **decided** (ACA, 2026-12-09; reworked 2026-12-10). The MCA's two requests of 2026-12-09: "Terrain heights from a WMS as BIL32" (the owner's request; ARO A, ARP A) and "3D objects placed and turned on the terrain" (PCA-fmv, owner, 2026-12-09).
  - **The owner's answers (2026-12-10):** ARQ A, ARR B, ARS A, ARU A, ARV and ARW A; the ESA's test layer, ARX A to ARZ A. Section 9 has them.
  - **Not the ACA's recommendation:**
    - **ARR B:** a general server service between plugins, ADR-0071, rather than a typed height service (section 5);
    - **ARV:** the CRSs are a list of EPSG codes in `terrain`'s settings.
  - **What follows from them:** ADR-0070 (the heights) and ADR-0071 (the general service), both Proposed for acceptance, and `m12-plan.md`.
- **Read with:**
  - ADR-0049, `terrain`: its folder, and function 13's order of the sources;
  - ADR-0059 point 8: `fmv`'s own folders and DTED reader;
  - ADR-0067: the models and ground tracks;
  - ADR-0030 (hosts) and ADR-0004 (workers, timeouts);
  - ADR-0064 (compute tasks), and ADR-0071 (server services between plugins, from this paper);
  - ADR-0035, `basemap-wms`;
  - CR-0062, the plugin cache (SDK 1.13.0);
  - the plugin gap analysis G3, G7 and G13;
  - the `terrain`, `fmv` and `basemap-wms` briefs.

## 1. What is asked

- **The WMS heights:**
  - **ARO A:** height data from a WMS in BIL32 becomes `terrain`'s third source, beside DTED and GeoTIFF. It serves all of `terrain`'s uses: viewsheds, height maps and the simulated camera.
  - **So the camera takes its ground from `terrain`.** Today it does not: `fmv`'s output links read DTED themselves, from `fmv`'s own `terrainFolder` with `fmv`'s own reader (ADR-0059 point 8).
- **The 3D objects:** in that draped picture, a ground track's model is:
  - **placed** on the ground the picture shows;
  - **turned** to the slope under it: pitch and roll from the ground, the heading kept.
- **The owner's idea, to weigh first:**
  - `terrain`'s settings name the server and the layer;
  - `basemap-wms` does the fetching, as a sideband;
  - so the server need not be a background map, and the dependency is declared in a manifest.

## 2. What exists

- **No server service between plugins.** On the server, plugins exchange only what the SDK defines (gap analysis G3; "Offering or using a service: no on the server"):
  - **`provides`, `requires` and `uses`** name *web* service keys. The shell resolves them; ECore only starts the providers first.
  - **`dependsOn`** is a hard start order. ECore leaves a plugin out when a dependency is missing.
  - **Channels** carry declared items one way, from a sender to an output link. Each item is JSON of at most 64 KiB, and the inbox keeps only the newest item per key (ADR-0037, ADR-0059 point 3). There is no reply, and they are no fit for height grids: a 256 × 256 grid of floats is 256 KiB.
  - **Topics** need the same payload class on both sides, and plugins share only the SDK's classes.
  - **Every request has a timeout** (ADR-0004): a `ReplyTo` is answered once, and an answer after the asker's timeout is ignored.
- **ADR-0067 chose ECore's model library over "a plugin that holds the models, over a channel"** because of large binary traffic between plugins. ARO A puts the heights in a plugin, so the binary has to cross between plugins. That needs an SDK change: SDK 1.14.0, which CR-0065 part 2 opens, with a new CR.
- **`fmv` already fetches from a WMS**, for imagery:
  - its own code, through the SDK's outbound HTTP, WMS 1.3.0 only;
  - an access token by its name in the credentials;
  - tiles on a fixed grid within 2 km of where the camera looks, those ahead first;
  - from M11, kept in its plugin cache.

  `basemap-wms` fetches for the browser only: its map endpoint checks each `GetMap` parameter and allows only PNG or JPEG and a background's own layers (ADR-0035's consequences; the `basemap-wms` brief, function 2), and its servers have no logins (ADR-0035 point 6).
- **The plugin cache** (CR-0062, SDK 1.13.0):
  - binary entries of at most 4 MiB;
  - the plugin's own limit, with the least recently used entries removed first;
  - ECore's 1 GiB drive reserve.

  Entries may be lost, so a plugin fetches again.
- **`terrain`'s order today** (brief function 13):
  - a point's height comes from the finest source that covers it with data, and files of equal spacing go by path;
  - a viewshed uses the spacing of the finest source at the observer's point, coarser where that source has none, as far as `maxCells` allows.
- **`fmv`'s ground** (brief 10.5 point 15):
  - rays through every 8th pixel meet a bilinear height surface, and the ground points are upsampled to every pixel;
  - ground tracks stand at `Renderer.ground`, the same surface, at their centre point, and stand level (`ModelRaster`).
  - Where no height data covers a point, the ground is flat at 0 m (O5).

## 3. BIL32 over WMS

There is **no OGC standard for raw heights over WMS**. BIL is a convention that NASA World Wind's clients use, and GeoServer serves it through a module. The facts, checked on 2026-12-09 against the sources named:

- **GeoServer's module:**
  - **What it is:** the "DDS/BIL (World Wind Data Formats)" module, `gs-dds`. It is a **community module**, not part of the official releases, built for 2.26.x to 3.0.x and on `main`. ARP A makes it the ESA's to install and record in its sheet.
  - **Licence:** GPL-2.0, like GeoServer. That is fine for an external test service, which is never shipped.
  - **Source:** [docs.geoserver.org](https://docs.geoserver.org/main/en/user/community/dds/), `src/community/dds`.
- **Formats:**
  - the module answers `image/bil`, `application/bil`, `application/bil8`, `application/bil16` and `application/bil32`;
  - the capabilities list them in `<Capability><Request><GetMap><Format>`, for the whole service and not per layer;
  - **`application/bil32` asks for 32-bit floats outright.** `image/bil` gives the layer's default encoding, which an admin sets per layer.
- **The layout:**
  - no header;
  - `WIDTH × HEIGHT` samples, row by row, the first row at the top (north), as the WMS picture's i and j axes (06-042 §6.7.2);
  - 4 bytes a sample for BIL32. An answer of any other length is not BIL32 of that size.
- **Byte order:**
  - a per-layer setting on the server, **big endian by default**;
  - World Wind's clients ask for little endian, so GeoServer's own advice for World Wind is little endian;
  - **no request parameter chooses it, and the answer does not say it.** So it is a setting of the client.
- **No data:**
  - by default the source's own no-data value passes through. A per-layer setting can recode it, World Wind's advice being −9999;
  - **an area with no coverage comes back as 32768**;
  - the answer does not say which value is no data.
- **Units and vertical datum:** not given anywhere. Metres above mean sea level is the assumption, as `terrain` already makes for GeoTIFF (its `verticalCrs` is shown, not converted).
- **The module's limits:**
  - **at most 512 × 512 per request** ("try WCS" above that);
  - one layer per request;
  - bilinear resampling to the asked grid, which cannot be switched off;
  - by our reading of its code, width and height may be swapped for requests that are not square. **Square tiles avoid that.**
- **Pixel is area** (06-042 §7.3.3.6): the `BBOX` goes around the outside of the edge pixels, so a pixel's value belongs to its centre.

  To get heights on posts, a grid of points as in DTED, the box is widened by half a post on every side. Then the pixel centres fall on the posts.
- **Axis order** (06-042 §6.7.3):

  | Version | Parameter | Value | `BBOX` order |
  |---|---|---|---|
  | 1.3.0 | `CRS` | `EPSG:4326` | latitude, then longitude |
  | 1.3.0 | `CRS` | `CRS:84` | longitude, then latitude |
  | 1.1.1 | `SRS` | `EPSG:4326` | longitude, then latitude |
  | 1.3.0 | `CRS` | `EPSG:3006` | northing, then easting (EPSG's order) |

  The tests use points where latitude ≠ longitude (CLAUDE.md section 4).
- **Other servers:**
  - **MapServer** gives raw `FLOAT32` through GDAL's EHdr driver, big endian, with no choice of byte order;
  - **QGIS Server** gives no raw output over WMS;
  - **GeoWebCache** can cache `application/bil32`;
  - **WCS** (GeoTIFF from `GetCoverage`) is the standard way to get coverages, and stays a later option.

## 4. How `terrain` fetches: its own client, or through `basemap-wms`

| | **F-A: `terrain`'s own WMS client** (recommended) | **F-B: the owner's sideband, through `basemap-wms`** |
|---|---|---|
| **What** | `terrain`'s server part sends `GetCapabilities` and `GetMap` through the SDK's outbound HTTP, as `fmv` does for imagery and `basemap-wms` for backgrounds | `terrain`'s settings name a `basemap-wms` server (by its id) and a layer; `terrain` asks `basemap-wms`, server to server, for each tile |
| **SDK change** | **None for the fetch.** Only the heights to `fmv` (section 5) | **A general server service between plugins** (section 5): `basemap-wms` provides a service of its own, and `terrain` uses it |
| **`basemap-wms`** | Unchanged | **A new path:** a server-only `GetMap` that accepts BIL formats and layers outside any background, with its own checks. Its `servers` gain no token, since its settings reach every browser |
| **The manifest** | `terrain` declares `internet` with no hosts (CR-0022), as `fmv` does | `terrain` lists `basemap-wms`'s key in **`uses`**: not `requires` and not `dependsOn`, which would leave `terrain` out without `basemap-wms`, although DTED and GeoTIFF need none |
| **`basemap-wms` missing or stopped** | Not involved | The WMS source is off. `terrain`'s status says "WMS heights: `basemap-wms` not running", and DTED and GeoTIFF go on |
| **A server that needs a token** | A token's name, as `fmv`'s WMS has | Not possible without changing ADR-0035 point 6 |
| **ADR-0030** | The host comes from `terrain`'s settings only | The host comes from `basemap-wms`'s settings only |
| **Work** | PCA-terrain: about 4 days | PCA-terrain about 3.5 days and PCA-basemap-wms about 1.5 |
| **Faults** | One plugin, one status | Two plugins, and a fault can be either's |

**Recommendation: F-A. Chosen: ARQ A.**
- The fetch is small:
  - one `GetCapabilities` read: the layer, its CRS, its bounds, and whether the format is offered;
  - one `GetMap` URL for each tile.
- `basemap-wms`'s checks exist to keep the *browser* from asking a WMS anything else. A sideband would add a second, server-only path to the plugin whose task is backgrounds.
- It would also add a dependency whose fault shows up in another plugin.
- The sideband's one real gain: a server is entered once. That is one address string, and a height layer is rarely a background too.

## 5. How the heights reach the camera: a general server service (ARR B)

ARO A: the camera's ground is `terrain`'s. That needs a way, on the server, for `fmv` to ask `terrain` for a grid of heights and get it back within a timeout.

**The owner chose ARR B (2026-12-10): a general server service between plugins, with heights as its first use.** The ACA had recommended a typed height service, `emc2.heights`. The general mechanism is **ADR-0071**, and SDK 1.14.0 brings it.

The three ways that were weighed:

| | **H-A: the SDK's height service, `emc2.heights`** | **H-B: a general server service** (chosen, ARR B) | **H-C: no SDK change** |
|---|---|---|---|
| **What** | A key and types **the SDK defines**, as it defines `emc2.symbols` on the web: an area (a box and its posts) asked, a grid of float heights answered | A plugin's own keys, `<plugin-id>.<name>`. The request and the answer are JSON, checked against schemas the provider declares, plus bytes. Gap G7's server half | Channels both ways, or `fmv` keeps reading the files itself |
| **Fits** | Heights only | Anything a plugin offers another, on the server: also outside plugins (G7) | Channels: 64 KiB items with no reply, and the newest per key only. Files: against ARO A, and no WMS for the camera |
| **Size** | PDA about 2 days, CDA about 1.5 days | PDA about 3 days, CDA about 2.5 days, and a larger review for the SRA | – |

**The mechanism in short** (ADR-0071 has the rules; the PDA's CR shapes the API):

- **Declared in the manifests:**
  - **The provider** declares each service in a new manifest key, `serverServices.provides`:
    - its id `<plugin-id>.<name>`, so there is only ever one provider;
    - a version;
    - the JSON Schemas of its request and its answer;
    - the most bytes a request and an answer may carry;
    - a description.
  - **The asker** lists each service it uses in `serverServices.uses`, with a version range and a reason.
  - **A use is always soft:** a plugin that cannot work without the provider says so with `dependsOn`.
  - **ECore at load:**
    - it starts the providers first;
    - it refuses a cycle, as it does through `dependsOn`, `requires` and `uses`;
    - it names a version mismatch in the asker's status.
- **Typed messages:**
  - **The two parts:** a request and an answer are each a JSON object plus an optional immutable `Bytes`.
  - **ECore checks the JSON:** each side against the provider's schemas, and the bytes against the declared sizes, as it checks a declared channel item (ADR-0059 point 3, PQ2 A).
  - **Each plugin maps the JSON to records of its own**, since plugins share no code. The test kit checks both sides against the provider's schemas.
- **The calls:**
  - **The asker:** `services().ask(service, request, timeout, target, toMessage)`. Exactly one result arrives in its worker: an answer, or a failure with its reason.
  - **The provider:** `services().serve(service, worker, toMessage)`. Its worker gets each call with the request, its deadline and a `ReplyTo`, and answers once.
  - **Watching:** `services().watch(service, target, toMessage)` tells the asker when the provider comes up or goes down. The asker then needs no polling.
- **Timeouts and failures** (ADR-0004: every request has a timeout):
  - **The timeout:** each ask has one, at most 60 s, like an endpoint's.
  - **The provider missing** (not installed, left out, not started, or stopped): `NO_PROVIDER`, at once.
  - **The provider stopping** with asks outstanding: `STOPPED`, at once.
  - **The provider slow:** `TIMEOUT` at the deadline. A later answer is dropped and counted.
  - **Too many asks outstanding** (64 per asker and service), or the provider's mailbox full: `BUSY`, at once.
  - **A request that breaks the schema or the sizes:** `INVALID_REQUEST`, at once, never delivered.
  - **An answer that breaks them:** `INVALID_ANSWER`.
  - **A use not declared**, or a version outside the range: `NOT_DECLARED`, or `VERSION`.
  - **A refusal:** the provider's own reason, as `REFUSED`.
- **Rules:**
  - no threads;
  - the messages are immutable;
  - ECore holds no lock across a call, and any lock of its routing is a leaf lock (ADR-0021, C4);
  - **like any message, a request never names a host, an address or a path** for the provider to use (ADR-0030, ADR-0049);
  - **no user's identity or permission crosses:** a service serves plugins, not users. A provider that hands out objects' data says how their labels apply.
  - The Monitor shows each service's provider, its users, asks a minute, failures by reason and answer times.

**Heights, the first use** (the `terrain` brief fixes the schemas):

- `terrain` provides **`terrain.heights`**, version 1.0.0.
- **The request:** a box in WGS84 (`west`, `south`, `east`, `north`, in longitude and latitude order), with its `columns` and `rows` of posts, the box's corners being posts; at most 1 024 × 1 024.
- **The answer:**
  - the JSON: `columns`, `rows`, `spacingMetres` (the finest source used), `incomplete` (parts still being fetched) and `partlyWithoutData`;
  - the bytes: the posts as 32-bit floats, little endian, row 0 north, in metres above mean sea level as the sources give them, NaN for no data;
  - the answer's limit is 4 MiB.
- **`terrain` answers at once** from what it holds: the kept tiles, coarser levels and the local files.
- **`fmv`** lists `terrain.heights` in `serverServices.uses`, not in `dependsOn`, since it works without it.

**`fmv` with the service** (ARO A, ARU A):
- **`fmv` stops reading DTED.** Its terrain folder and its DTED reader go (ADR-0059 point 8 amended).
- **Asking for the ground:** its worker asks for tiles of 128 × 128 posts, on a fixed grid of its own, within 2 km of where a camera looks, those ahead first. It posts the grids to the compute task as it now posts DTED cells.
- **An incomplete grid** is used at once and asked for again after 1 s, at most 4 asks outstanding per link.
- **No provider, or a failure:** the ground is flat at 0 m (O5), and the status says "Ground: no height service (`terrain` not running)". When `watch` says `terrain` is up, `fmv` asks again.
- **Unchanged:** the picture, the placing (section 8) and the corner tags use that one ground, as they use `fmv`'s DTED surface today.
- **A note:** `fmv` treats DTED heights as heights above the ellipsoid (`Terrain.height`). The picture and the models share them, so they stay in line. Only ST 0601's ground positions carry the geoid's offset, about 20 to 35 m in Sweden. This paper does not change that.

## 6. Caching, offline, the order and resolution

- **The tile grid** (`terrain`):
  - **Tiles:** **square tiles of 256 × 256 posts**, under the module's 512 cap.
  - **The CRS** (ARV): the setting `wms.crsCodes`, an ordered list of EPSG codes, by default `EPSG:4326` and `EPSG:3006`.
    - `terrain` asks in the first code that the layer offers in its capabilities and that `terrain` can convert.
    - In M12 it converts EPSG:4326 and EPSG:3006 (the SDK's `SwerefTm`).
    - A listed code that it cannot convert, or that the layer does not offer, is named in the status and skipped.
  - **Levels:** the setting `metresPerPost` (1 to 1 000 m, default 10) is the finest level, and each coarser level doubles it, as far as 1 000 m.
    - In EPSG:4326 a post spacing is that many metres of latitude, and the same angle of longitude, as `fmv`'s imagery does.
    - The finest level should be the layer's own resolution, since the module resamples.
  - **The request:**
    - each tile's box is widened by half a post (section 3);
    - `WIDTH` and `HEIGHT` are both 256;
    - `FORMAT=application/bil32`;
    - `STYLES` is empty;
    - only tiles inside the layer's bounds from the capabilities are asked for.
- **Decoding:**
  - **The length:** it must be exactly 256 × 256 × 4 bytes.
  - **A service exception** (an XML answer) is a failure with its text.
  - **Byte order:** from the setting, big endian by default.
  - **No data:**
    - the setting's value (default −9999), NaN and the module's 32768 count as no data;
    - so does any height outside −500 to 9 000 m, which is counted. When most of a tile is outside that range, the status says "check the byte order".
- **The cache:**
  - **Where:** the tiles go into `terrain`'s plugin cache (SDK 1.13.0), with the limit `wms.cacheMegabytes` (default 512 MB, about 2 000 tiles). The parsed tiles join the memory cache of cells (`cacheMegabytes`).
  - **The key:** the CRS, the spacing and the tile's column and row.
  - **What each entry also holds:** the server's host and the layer. **A tile of another server or layer is not used**, unlike `fmv`'s imagery: heights from the wrong layer give wrong viewsheds, which is worse than wrong imagery. It is fetched again, and the cache survives a settings change.
- **Offline:**
  - the kept tiles serve with the server away, or with fetching switched off;
  - a viewshed, a height map or the camera over a flown area works as before;
  - the cache is a cache (CR-0062), so a lost entry is fetched again when the server is back.
- **The order where sources overlap** (ARS A; extends function 13):
  - **O-A (chosen, ARS A):** the finest source with data at a point wins, as today, the WMS being one more source of its spacing. On a tie, a local file comes before the WMS, since it needs no fetch.
  - **O-B:** local files wherever they have data, and the WMS only where they have none, as `fmv` treats its imagery. Fewer fetches, but a fine national model never replaces coarse DTED where both exist.
  - **O-C:** the WMS first wherever it has data.
  - **Which spacing a request uses:** the WMS covers a point inside its layer's bounds, before any fetch. The finest spacing that fits `maxCells` is used, as today.
- **Waiting:**
  - **A viewshed or height map** asks for the tiles it lacks and waits for them, until 2 s before its timeout (`terrain`'s own `timeoutSeconds`, 5 to 55). A tile that has not come by then takes the next source's heights, and the answer says **"partly without WMS heights"**.
  - **The camera never waits** (section 5): `terrain` answers from what it holds, coarser levels and local files included, says "incomplete" and fetches the rest.
- **Fetching:**
  - at most `requestsAtOnce` tiles under way (1 to 8, default 4) and at most 10 a second;
  - each with `wms.timeoutSeconds` (1 to 20, default 8);
  - a failing server is tried again after 1 minute, then less often, up to every 15 minutes, as `basemap-wms` does;
  - the capabilities are read at start, after a settings change and every hour.
- **What is shown when the server is away:**
  - **The Monitor** (`terrain`'s status, DEGRADED while the WMS is on and failing): `WMS heights: fetching from <host>, <MB> of <limit> kept (<n> tiles)`, `not fetching (off)`, or `not fetching from <host> (<reason>, since <time>)`.
  - **Viewsheds and height maps:** the heights they found, from the kept tiles and the local files, with "partly without WMS heights" or "partly without data".
  - **The camera:** the kept tiles and the local files, and flat at 0 m where neither covers. `fmv`'s status line names what is missing: `Ground: from terrain`, `Ground: waiting for heights`, or `Ground: no height service`.

## 7. `terrain`'s settings (the WMS group)

**The `wms` object, off by default:**

| Setting | Default and range |
|---|---|
| `enabled` | off |
| `url` | none |
| `version` | `1.3.0` or `1.1.1` |
| `layer` | none |
| `crsCodes` | EPSG codes in order of preference, default `EPSG:4326`, `EPSG:3006` (ARV); in M12 `terrain` converts these two |
| `byteOrder` | `big` or `little`, default `big` |
| `noData` | −9999 |
| `metresPerPost` | 10, from 1 to 1 000 |
| `requestsAtOnce` | 4, from 1 to 8 |
| `timeoutSeconds` | 8, from 1 to 20: one call to the server, not the viewshed's `timeoutSeconds` |
| `token` | a name in the credentials, as `fmv`'s |
| `source` and `licence` | none |
| `cacheMegabytes` | 512, at least 10 |

- **The format** is `application/bil32` only, as the owner asked. `bil16` would be a later addition.
- **Only the setting names the host** (ADR-0030).
- **The settings panel's "Get layers"**, as `fmv`'s WMS has, reads the saved server's capabilities.
- **The `terrain` brief's "Internet access: Not allowed" changes:** the WMS becomes an optional server-side source, with the offline way (the local DTED and GeoTIFF, and the kept tiles) and the `internet` declaration (ADR-0030).

## 8. 3D objects placed and turned on the terrain (PCA-fmv)

- **The same ground:**
  - the model is placed on the very surface the picture is draped over: `fmv`'s `Terrain`, which `Renderer.ground` reads already;
  - from M12 it is filled from `terrain.heights` (section 5), so DTED, GeoTIFF and the WMS give the picture and the placing the same heights.
  - `uav-simulation` sends no heights and no attitude. Its own copy of the heights would be another ground at another time.
- **Placing and turning a ground track** (`ModelRaster`):
  1. Its footprint is its model's box: its length and width, from the full version's bounds.
  2. Heights at 3 × 3 points over that box, along and across its heading, from the same bilinear surface.
  3. A plane fitted to them by least squares.
  4. The model's centre stands on the plane. Pitch is the plane's slope along the heading, roll its slope across, and the heading is kept.
  5. **Where any of the nine points has no data**, the model stands level at its centre's height, as today, so a data edge or a void never tips it.
- **The shadow** (ARW A): today it falls on a horizontal plane through the track (brief function 41). It falls on the fitted plane instead, so the shadow and the model stay together on a slope. It costs nothing extra.
- **"As close to the projected view as possible":** the picture's ground comes from rays through every 8th pixel, upsampled. On a slope, the drawn ground may differ from the exact surface by that upsampling.
  - **The test:** on a synthetic 20° slope and on a ridge, the model's lowest corners lie within 2 px of the drawn ground at 1280 × 720.
  - **If that fails,** PCA-fmv refines the ray grid around the models, which is its choice.
- **Unchanged:**
  - air tracks keep their own height, level, with their heading;
  - the terrain still does not hide a model (ADR-0067 point 9);
  - no pose change, and no SDK change.
- **Order:** it does not need the WMS. It can be built first on `fmv`'s current DTED surface and works unchanged once the ground comes from `terrain`.

## 9. The owner's answers (2026-12-10)

| # | Question | Answer |
|---|---|---|
| Q1 | How does `terrain` fetch from the WMS? | **ARQ A:** its own WMS client through the SDK's outbound HTTP; no dependency on `basemap-wms` |
| Q2 | How do the heights reach `fmv`? | **ARR B:** a general server service between plugins (ADR-0071), with heights as its first use. The ACA had recommended A, a typed `emc2.heights` |
| Q3 | Where sources overlap, which height wins? | **ARS A:** the finest; a local file before the WMS on a tie |
| Q4 | `fmv`'s own terrain folder and DTED reader? | **ARU A:** they go; the camera's ground comes only from `terrain` (ADR-0059 point 8 amended) |
| Q5 | The CRS of the height tiles? | **ARV**, a form of its own: EPSG codes in `terrain`'s settings, by default 4326 and 3006 |
| Q6 | A ground track's shadow on a slope? | **ARW A:** on the fitted plane with the model |

**The ESA's test layer** (ARX A, ARY A, ARZ A):
- **The layer:** `emc2:terrain-sundsvall`, in EPSG:4326, from Int16 heights with no data −32768, served as BIL32 little endian.
- **The server:** GeoServer's DDS/BIL community module, tried in a scratch copy first.
- **What it means for `terrain`'s settings:**
  - such a layer needs `byteOrder` set to `little`;
  - its −32768 falls outside −500 to 9 000 m, so it counts as no data whatever `noData` is set to;
  - big endian is tested in PCA-terrain's unit tests.
