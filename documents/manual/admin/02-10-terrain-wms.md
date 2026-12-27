# Terrain heights from a WMS

The [Terrain](../src/03-13-terrain.md) tools, the viewshed and the height map, need heights. They read them from files in the terrain folder: DTED cells and GeoTIFF files (see [Terrain](../src/05-20-terrain.md)). From M12 they can take heights from a **WMS server** as well: a map server that has a layer of heights, and that can send them as numbers instead of as a picture. This chapter is for the administrator who has such a server and wants emcc to use it.

**You need nothing of this to run emcc.** The setting is **off** by default, and with it off emcc contacts no server for heights: the viewshed and the height map use the files in the terrain folder, as before.

The chapter says what the server must give, which settings emcc has, how it keeps what it fetched so that it works without the server, what the Monitor says, and how a GeoServer layer is set up for it. What it says was tried against a test GeoServer, except where a line says *not tried*; the last section collects them.

## What emcc does

- **A third source, beside the files.** A point on the ground takes its height from the **finest** source that has a height there: a DTED level, a GeoTIFF file or the WMS layer. Where two sources are about equally fine (within 1 %), a local file goes first. A local source stays as the next choice where a WMS tile is missing.
- **Only the server fetches, and only from the address you set.** The browser never talks to the WMS server: it talks to emcc, as always. emcc takes the host from the setting **Server** and from nothing else: not from a request that a user makes, and not from an address that the server's own answer names. The Terrain plugin's declaration of internet use says so in the Monitor: *Reaches outside hosts: Heights from a WMS an admin names in the WMS heights settings, off by default…*
- **It fetches tiles and keeps them.** The server asks for squares of 256 by 256 heights, on a fixed grid, and keeps each one in the plugin's cache on disk. A viewshed over ground whose tiles are kept needs no server. This is how the tools work offline: see [Kept tiles and working without the server](#kept-tiles-and-working-without-the-server).
- **Heights as they are stored.** emcc takes the numbers as metres above mean sea level and does not convert the layer's vertical reference. A layer in another reference (the project's test layer is above the EGM96 geoid) differs from a DTED file by what the two references differ by, which in Sweden is under a metre.

## What the server must give

emcc has no standard to follow here: no OGC standard sends raw heights over WMS. What it asks for is what **GeoServer's DDS/BIL community module** gives, and a server that gives the same works.

| The server must | In detail |
|---|---|
| Have a **layer of heights** | The layer's name, as `GetCapabilities` lists it, goes into the setting **Layer** |
| Send **`application/bil32`** for `GetMap` | Raw 32-bit floating point numbers, 4 bytes each, **no header**, row after row from the north, columns from the west, **256 × 256 of them: exactly 262 144 bytes**. The byte order is the one you set (**Byte order**) |
| Answer in a CRS that emcc converts | **EPSG:4326** (longitude and latitude) or **EPSG:3006** (SWEREF 99 TM). Other codes in the setting are named in the Monitor and skipped |
| Give a no-data value | The value the layer writes where it has no height: the setting **No-data value**. emcc also treats NaN, 32 768 and -32 768, and any height outside -500 to 9 000 m, as *no height* |
| Answer 256 × 256 in one request | GeoServer's module refuses more than **512 × 512** in one request; emcc asks for 256 × 256 |

**GeoServer lists only `image/bil`, but answers `application/bil32`.** The module's formats are `application/bil`, `application/bil8`, `application/bil16` and `application/bil32`, but GeoServer 3.0.1 shows only `image/bil` in its capabilities. emcc therefore accepts a server that lists `image/bil`, asks for `application/bil32` all the same, and says so in the Monitor: *the server lists image/bil, not application/bil32; application/bil32 is asked for all the same*. A server that lists **no** BIL format at all is not used, and the Monitor says *application/bil32 not offered*.

**A refusal can come as an XML page with the status 200.** When the module cannot serve a request, it often answers with a service exception, an XML text, and HTTP status 200. emcc looks at the content, not only at the status: an answer that is XML, or that has any length but 262 144 bytes, is a failure, with the first 200 characters of its text as the reason.

### Trying the server by hand

Before you set anything in emcc you can ask the server for one tile yourself. This is a tile of the test layer, at 62.4 N 17.3 E, in WMS 1.3.0, where the box of an EPSG:4326 request is written **latitude first**:

```
curl -o tile.bil "http://wms.example.org/geoserver/ows?service=WMS&version=1.3.0&request=GetMap&layers=emc2:terrain-sundsvall&styles=&format=application/bil32&crs=EPSG:4326&bbox=62.399434,17.243128,62.468424,17.312118&width=256&height=256"
```

The file must be **262 144 bytes**, and the server's `Content-Type` is `image/bil`. Written as numbers, they are metres above the sea. A request for 513 × 513 on the same box is answered with the status 200 and a short XML text, which is how a refusal looks. The same box in WMS 1.1.1 has the longitude first: `srs=EPSG:4326&bbox=17.243128,62.399434,17.312118,62.468424`.

## The settings

**Settings › Terrain**, the group **WMS heights**. The group is folded away because it is off by default: click its heading to open it. A change applies at once, without a restart, when you save.

![The WMS heights group: the server, the version, the layer and the coordinate systems](images/admin-terrain-wms-server.png "The group opened, with the saved settings of the test server. The line under Layer is the cache, and the button Get layers asks the saved server for its layers.")

![The rest of the group: the token, the source and licence, and the numbers](images/admin-terrain-wms-data.png "The lower half of the group.")

| Setting | What it does | Default |
|---|---|---|
| **Fetch from a WMS** | On: tiles that the kept ones and the local files lack are fetched from the server. Off: no request is made, but **Get layers** still asks the saved server, and the tiles already kept are still used | Off |
| **Server** | The server's address, `http` or `https`, **without** the request's parameters, without a user name: `https://wms.example.org/geoserver/ows`. It is the only place that names the host. emcc adds the request's parameters itself | Empty |
| **WMS version** | `1.3.0` or `1.1.1`. The two write the box of a request differently, and emcc knows both: in 1.3.0 latitude (or northing) first for EPSG:4326 and EPSG:3006, in 1.1.1 longitude (or easting) first | 1.3.0 |
| **Layer** | The layer's name. See **Get layers** below | Empty |
| **Coordinate systems** | EPSG codes **in order of preference**, 1 to 8. The first that the layer offers and that emcc converts is asked for. emcc converts **EPSG:4326 and EPSG:3006** | EPSG:4326, EPSG:3006 |
| **Access token** | The **name** of an access token, not the token: see [The token](#the-token) | Empty: none |
| **Source**, **Licence** | What the data is and who made it, and under which licence, for the Monitor. They may be empty: the Monitor then says it is not given | Empty |
| **Byte order** | `big` or `little`: the byte order of the server's answers. It is set **on the server, for each layer**, and emcc cannot read it from the answer: a wrong one gives nonsense heights | big |
| **No-data value** | The number the layer writes where it has no height | -9999 |
| **Finest spacing** | The spacing, in whole metres, between heights at the finest level of the tiles, 1 to 1 000. Best equal to the layer's own resolution. In EPSG:4326 it is that many metres of latitude and the same angle of longitude | 10 |
| **Requests at once** | How many tile requests may be under way at once, 1 to 8. At most 10 are started in a second whatever you set | 4 |
| **Server timeout** | How long one call to the server may take, 1 to 20 seconds. This is not a viewshed's own time limit, which is *Request timeout* in the group above | 8 |
| **Tile cache** | The size of the cache that keeps the tiles, in MB, at least 10. The least recently used tiles go first. The new size applies at once | 512 |

**The values for the test server's layer** were: Byte order `little`, No-data value `-32768`, Finest spacing `30` (the layer has one height every arc second, 30.9 m). With **Finest spacing** 10, 20, 25, 30 and 40 the tools gave heights from the same layer. The finer the spacing, the more tiles a viewshed needs (at the same place, a viewshed of 3 km radius read 8 tiles at 20 m and 4 at 40 m), and the server resamples the layer to the spacing you ask for.

**Finest spacing and the coarser levels.** The tiles come in levels: the finest at **Finest spacing**, and each coarser one with double the spacing, the last at 1 000 m or less. A viewshed that covers a large area takes a coarser level, as the rule in [Terrain](../src/05-20-terrain.md) says for DTED: the panel then says which spacing it used, for example *WMS 40 m*. A request that would need more than 2 000 tiles is refused.

### Get layers

The field **Layer** is a list, with a button **Get layers**. The button asks the **saved** server for its capabilities and lists its layers, by their titles and names. **Save a new address first**: the button reads the saved setting, not what is typed. Below the field a line says how much of the cache is used and how many tiles were fetched since the start, and, when the server does not work, why.

The capabilities are read when the Terrain plugin starts, when the server's settings change and when you press the button, and, by the plugin's documentation, every hour (not tried). After a failure emcc asks again after 1 minute, then 2, 4, 8, and then every 15 minutes (only the first minute was tried). **A viewshed asked before the capabilities have come is planned without the WMS**: after a change of the server's settings, wait a few seconds.

A capabilities text that declares entities of its own is refused; a bare `DOCTYPE` line is accepted.

### The token

A server that needs a login for its heights takes an access token. The token is **never** a setting. Set it in the credentials file of the release, `settings/credentials/http-<name>.properties`, with the key `emc2.http.credentials.<name>.token`, and write only `<name>` in **Access token**. emcc sends it as `Authorization: Bearer <token>`. See [Settings files](03-00-settings-files.md). **Not tried:** the test server needs no token.

## What a viewshed says

The Terrain panel tells which source a viewshed or a height map was planned at, and how many tiles it read: *WMS 30 m, 21 tiles read*. Two lines can follow:

- **Partly without WMS heights.** Some tiles did not come in time, so the ground in them took its height from the next source. A viewshed that needs tiles that are not kept **waits for them** until 2 seconds before its time limit (*Request timeout*, 30 seconds by default). If the server is failing, it does not wait: it uses the next source at once. Where there is no next source, the panel also says *Partly without data*, and that ground is left out. See [Terrain](../src/03-13-terrain.md#partly-without-wms-heights).
- **No height data at the observer's point.** The panel's error when nothing has a height where the observer stands. With a **wrong byte order** this is what you get: the tiles came but were nonsense, so none was used.

**A fault that was found and mended.** On the first M12 build, a viewshed over fresh ground could wait for the whole time and say *Partly without WMS heights* although the server was up, and a change of **Finest spacing** could then fail until emcc was restarted. The cause (a wait of 1 to 2 milliseconds that ECore refuses as a timer) was found and mended. On a later development build of M12 the same check was repeated: the first viewshed after the settings were saved, three more over new ground, and changes of **Finest spacing** to 20, 10, 40 and 30 without a restart (a viewshed at 10 m read 72 tiles) all gave heights, none said *Partly without WMS heights*, and the log held no error.

## The heights for other plugins and for the settings form

The Terrain plugin gives its heights to two others, whether or not a WMS is set up. They use the same sources as a viewshed: the finest source that has a height at a point, a local file before the WMS on a tie.

- **The service `terrain.heights`** is offered to the **server parts of other plugins**, not to users. It answers a request for a grid of ground heights over a box: the box's corners and the number of columns and rows (2 to 1 024 each), and the answer is the heights as 32-bit numbers, row 0 in the north, *no data* as NaN, with the spacing of the finest source that gave any of them, and two flags, `incomplete` and `partlyWithoutData`. It is in the Monitor's table **Server services** as `terrain.heights`, provider *terrain*, *up* while the Terrain plugin runs: see [Server services](06-01-reading.md#server-services). It has no setting of its own.
- **It never waits for the WMS.** A call is answered at once from what Terrain holds: the local files, the WMS tiles in memory and the tiles kept in the cache. A tile that is not held is asked for, and the call goes on without it; **`incomplete`** is true while tiles of the box are on their way, so the asker asks again a little later and then gets the WMS's heights. It is false when nothing is coming: the WMS is off, the server is failing, or all tiles are held. A box that no source covers is not a refusal: every height is *no data*.
- **A call asks for no finer level than it needs.** The WMS level is the coarsest whose spacing is at most the spacing of the grid asked for, so a grid of 80 m posts takes the 80 m level, and a wide, coarse grid never makes Terrain fetch tiles at **Finest spacing**. Tiles that are held at another level over the box are used where they are.
- **A box too large is refused** with *area too large: n height cells needed, at most maxCells* (with the numbers) (the setting *Most height cells per request*), and a box with the west not less than the east, or the south not less than the north, with a reason. A box across the antimeridian is two requests.
- **The settings form's height** is the check box *Height from the terrain* of a position field. It is described in [Heights in the settings forms](#heights-in-the-settings-forms), below.

**What was tried** on a development build of M12, against the test GeoServer: `GET heights` for three positions, 17.3 E 62.4 N, 17.35 E 62.45 N and a place far outside the layer, answered `{"heights":[135.667,38.724,null]}` (the first is the height that the DTED data of the same place gives, 136 m); a latitude of 95 was refused with *at 1: latitude 95 outside -90 to 90 (the order is longitude, latitude)*, and a request without positions with a message that says they are missing. The service appeared in the Monitor's table as *terrain 1.0.0, up*. **Not tried then:** a call of the service itself (the camera below asks for it), the check box in a settings form (tried below), the 64-position limit, and the 409 for a second lookup.

### The ground of the simulated cameras

From M12 the FMV plugin's cameras take their ground from this service. **The setting *Terrain folder* of FMV is gone**, and so is FMV's own reader of DTED files: a camera no longer reads `settings/terrain` itself, it asks the Terrain plugin. A DTED file or a GeoTIFF file in the terrain folder, or a WMS set up here, therefore gives the camera its relief, and there is nothing to set in FMV. A value of *Terrain folder* that an M11 server stored is accepted and never read.

![The Server services table with the camera asking](images/admin-monitor-services.png "The table on a server where a camera runs: terrain.heights, asked for by fmv about a hundred times a minute, answered in about ten milliseconds in the median.")

- **What the camera asks for.** Tiles of 128 by 128 heights on two grids of its own: **fine** tiles with the posts 10 m apart, within 2 km of where the camera looks, and a **coarse ring** with the posts 80 m apart, out to 10 km round the camera. Terrain answers each with the spacing of its finest source, so over a WMS with *Finest spacing* 30 the camera's ground has a post every 30 m, however fine it asked. Each output link keeps at most 256 tiles (16 MB) for as long as its camera runs.
- **At first the ground is flat.** A tile that Terrain does not yet hold is asked for from the WMS. The camera draws without it and asks again after a second, so the relief fills in tile by tile and the camera never waits for it. How long that takes was not timed.
- **Where no source has a height, or Terrain is not there, the ground is flat at 0 m.** With the Terrain plugin taken out of the `plugins` folder, or stopped, the camera goes on drawing, flat. The FMV plugin's line in the Monitor then says *Ground: no height service; terrain.heights: not installed* (or *not running*), and the service's row has the tag *Check*.

![The Server services table without the Terrain plugin](images/admin-monitor-services-noterrain.png "The Terrain plugin is not installed. The service has no provider, and fmv's use of it is unmet.")

![The row of the FMV plugin without the Terrain plugin](images/admin-monitor-fmv-noterrain.png "The FMV plugin's row: the state is still OK, the camera still renders, and the line says Ground: no height service.")

- **The state of the ground** is the last part of the FMV plugin's line while an output link is enabled: *Ground: from terrain*, *Ground: waiting for heights* (asks are out and no tile has come yet), or *Ground: no height service* with the reason. A refusal from Terrain, such as a box that is too large, is named there too, first among the faults. It never turns the plugin's state from OK. In the Monitor's task for the camera, the detail *ground* has the finest spacing in use, the tiles held, the asks a minute and how many answers were not complete.
- **The 3D models** of a camera that shows them stand on this ground too: a model of a ground track lies on the plane fitted to nine heights under it, so a tank on a slope leans with the slope.

**What was tried** on a development build of M12, with the test GeoServer as the WMS: a camera on the track *Route 3-1*, over Sundsvall, looking 40° down from 1 500 m, with its output link to the same computer. The line said *Ground: from terrain*; the camera's task said *from terrain, finest 30 m, 45 tiles held, 101 asks/min*; and the service's row showed fmv asking about a hundred times a minute, no failures, a median answer of 10 ms and a 95th percentile of 85 ms. With the Terrain plugin's folder taken out of `plugins` and the server started again, the same camera went on rendering, and the line said *Ground: no height service; terrain.heights: not installed*. **Not tried:** Terrain installed but stopped (the ground is then flat until the service is up and the tiles are asked for again), a refusal from Terrain, the 3D models on a slope, and DTED files in place of the WMS as the source.

### Heights in the settings forms

A position field in the settings forms, for example the **Home** of a MAVLink vehicle, has a check box **Height from the terrain**. It is described for the person who fills in the form in [Fields for a position](../src/05-00-settings.md#fields-for-a-position). What it means for you who run the server:

- **It asks Terrain, one position at a time.** Each lookup is one request, `GET /api/plugins/terrain/heights?at=longitude,latitude`, from the browser to the server. The endpoint takes 1 to 64 positions, longitude first, but the form asks for one.
- **A login is all it needs.** The user needs no right, not `plugin.terrain.use`, because an administrator who fills in settings may not have it, and heights carry no security labels. With no login set up, everyone has it.
- **One lookup at a time for each user,** and a lookup whose positions need more DTED than the cache holds is refused (*the positions need n MB of height cells at once, at most m MB: ask for fewer places*). The form asks for one position, so it meets neither in use.
- **Terrain's sources are the ones that a viewshed uses:** the finest that has a height at the position, a local file before the WMS on a tie. Where the WMS is on, a position that it covers waits for its tile for a moment, up to two seconds before the request's time limit. A tile that has not come is kept for the next ask, so the first lookup on ground that only the WMS covers can say *no height* and the same lookup a moment later gives one.
- **The height is taken as the data gives it** and the field calls it the height above the ellipsoid. emcc does not convert between the height above sea level and the one above the ellipsoid, here or for the camera of the FMV plugin. If your data is above sea level, so is the height in the form.
- **Without the Terrain plugin,** or with it switched off, the check box is dimmed and the field says that the height is typed. A position outside every source gives *no height*, and the form keeps the height that it had.

**What was tried,** on a development build of M12 with the Sundsvall DTED in the height folder and no login: the position 62.39 N 17.31 E in the **Home** of a new vehicle gave 25 m, and the saved link has `"height":25`. A position outside the data, 45 N 10 E and 77 N, gave no height, and the old 25 m stayed with a line that says so. A typed height of 412 turned the check box off, and ticking it again gave 25 m. **Not tried:** the WMS as the only source in a form, a lookup with the Terrain plugin stopped or taken out, the cache refusal, the second lookup at once for one user, and a login that lacks `plugin.terrain.use`.

## Kept tiles and working without the server

Each tile is one entry in the Terrain plugin's cache, `data/cache/p-terrain/`, with a small header that names the **host, the layer, the byte order and the no-data value** it was fetched with. So:

- **A kept tile is used as long as the cache keeps it**, whether the server is there or not.
- **A kept tile of another host, layer, byte order or no-data value is not used.** It is fetched again and overwritten. After you change one of these settings, the old tiles do not mislead anyone.
- **The cache is size-limited** by **Tile cache**, and the least recently used tiles go first. As for every plugin's cache, emcc **refuses to add** while the drive of the `data` folder has less than **1 GiB free**; the tile is still used, but not kept, and the Monitor says *not keeping tiles (the drive is nearly full)*. See [More about a plugin](06-01-reading.md#more-about-a-plugin). You may empty `data/cache/` while emcc is **stopped**; the tiles are fetched again.
- **The layer's bounds are kept as well**, so that kept tiles serve with the server away: emcc does not need the capabilities to use them.

**What was tried.** The test server was stopped after some viewsheds had been made over 62.4 N 17.3 E. A viewshed of 10 km radius over the same ground then took 0.4 seconds, with *WMS 30 m, 28 tiles read*, and nothing wrong. A viewshed of 30 km radius, whose outer ground has no kept tiles, was answered after 7 to 9 seconds with *Partly without WMS heights* and *Partly without data*; the Monitor then showed the server as failing. A viewshed of 14 km radius, asked while it was failing, was answered after 0.9 seconds with both notices and no request to the server. When the test server was started again, the next viewshed after the minute of waiting fetched the missing tiles and the notices were gone.

## The Monitor

The Terrain row of the Plugins table shows a **WMS heights** line after the height data's line. The state is **OK** while the line says *fetching*, and **Degraded** only while the WMS is **on** and its server fails or its capabilities lack something that emcc needs. The local sources work in that state. A row opened with a click shows the cache's line too: *Cache: 104 entries, 25.8 MiB of 512 MiB (CR-0062)*.

![The Terrain row while the WMS works](images/admin-monitor-terrain-wms.png "The row while the test server answers: the line says where it fetches from and how much is kept.")

![The Terrain row while the server is away](images/admin-monitor-terrain-wms-down.png "The same row with the test server stopped: Degraded, with the reason and the time it began (UTC).")

The line, and what it means:

| The Monitor says | What it means |
|---|---|
| *WMS heights: fetching from `host`, 23.8 MB of 512 MB kept (95 tiles)* | It works. The host (and the port), the size of the cache and its limit, and the tiles kept |
| *WMS heights: not fetching (off)* | The setting is off |
| *not fetching (no server or layer set)* | **Fetch from a WMS** is on, but **Server** or **Layer** is empty |
| *not fetching from `host` (layer not offered, since …)* | The server's capabilities do not list the layer. Press **Get layers** and choose a layer from the list |
| *not fetching from `host` (no usable CRS in crsCodes, since …)* | No code in **Coordinate systems** is both offered by the layer and converted by emcc |
| *not fetching from `host` (java.net.ConnectException, since …)* | The server does not answer at that address and port: it is stopped, or the address is wrong. The text is the system's own |
| *not fetching from `host` (HTTP 404, since …)* | The server answered, but not with a map server's page: the address is wrong (for example a missing `/ows` or `/wms`). Another HTTP status is shown the same way |
| *EPSG:3006 not offered*, *EPSG:3857 not converted* | A code in **Coordinate systems** that was skipped, and why. Seen even when a code after it works: it names each code that was passed over |
| *the server lists image/bil, not application/bil32; application/bil32 is asked for all the same* | The GeoServer case described above. Nothing is wrong |
| *check the byte order* | A tile was read in which more than half of the numbers were outside -500 to 9 000 m, or a tiny number that is not zero. emcc took the byte order to be wrong, kept no such tile, and used nothing of it. Change **Byte order** |
| *source …, licence …* | The two settings, or *not given* |
| *not keeping tiles (the drive is nearly full)* | See above. **Not tried:** it needs a drive with less than 1 GiB free |
| *application/bil32 not offered* | The server lists no BIL format. **Not tried:** the test server lists one |
| A timeout or a service exception, as the reason | A request that failed in the ways above. **Not tried** as such: the test server answered every request that was within its limits |

The times in the line are in UTC. When a request fails, the server is **failing**: it is asked again after 1 minute, then 2, 4 and 8, and then every 15 minutes, and a success ends it. While it fails, the tiles that wait take the next source. Requests that fail at the same moment count as one failure.

## A GeoServer layer for heights

This is how a test GeoServer serves **`emc2:terrain-sundsvall`**, which is the example for the settings above. It is GeoServer 3.0.1 with the **DDS/BIL** community module (a nightly build of 3.0.3, which ran on 3.0.1) and a layer made from a GeoTIFF of the Sundsvall heights (62 to 63 N, 16 to 18 E; SRTM, public domain; water set to 0 m).

**emcc ships no WMS server.** GeoServer and its community modules are other software with their own licences, and the module is an experiment that its authors publish as nightly builds only. Read what you take on before you use them.

- **The module** adds the formats `application/bil`, `bil8`, `bil16` and `bil32`, and `image/bil`, to the WMS, and a block **BIL Format Settings** to a layer. It is installed by putting its three jars into GeoServer's `WEB-INF/lib` folder and starting GeoServer again.
- **The layer's BIL settings:** *default encoding* `application/bil32` (32-bit floats), *byte order* **little endian**, *NoData output value* **-32768**. The module's own default for the byte order is **big endian**: that is why a layer's byte order must be said, and why the emcc setting must match it. In the test server these settings are on the **coverage**, as metadata entries (`bil.defaultDataTypeAttribute`, `bil.byteOrderAttribute`, `bil.noDataOutputAttribute`); the module ignored the same entries when they were on the layer itself. **Not tried:** the same settings in GeoServer's own pages, which were not looked at.
- **In emcc:** Byte order **little**, No-data value **-32768**, Finest spacing **30**, Coordinate systems **EPSG:4326** first (the layer's own system), version 1.3.0 or 1.1.1.
- **What the layer gives where it has no data.** A request that is wholly outside the layer's data gets the module's own fill, 32 768 (not the layer's NoData value); one that is partly outside gets -32 768 in the part outside. emcc treats both as *no height*.
- **The pixels are the grid's points.** The layer's samples are grid nodes: the node at 16.0 E, 63.0 N is the centre of the first pixel. emcc widens each tile's box by half a spacing on every side, so that each pixel's centre falls on a post of the grid, and a height is not moved by half a pixel.

## What was tried, and what was not

Tried against GeoServer 3.0.1 with the DDS/BIL module (nightly of 2026-12-08) on development builds of M12 (12 December 2026 and later), started without login on the same computer:

- the settings and **Get layers** with the 43 layers of the test server, in WMS 1.3.0 and in 1.1.1 (a viewshed with 1.1.1 gave heights too);
- a viewshed from the server's heights, the second one from the kept tiles, and the same with the server stopped; the server stopped and started again;
- a wrong **Byte order**, a wrong **Layer**, a wrong **Server** (an address with nothing listening, and an address with the wrong path), **Coordinate systems** with only EPSG:3006 and with EPSG:3857 first;
- **Finest spacing** 10, 20, 25, 30 and 40;
- the Monitor's line and the Terrain row in each case above, and the tile by hand with `curl`;
- a simulated camera over Sundsvall with its ground from the WMS, from DTED files (the camera's task said *finest 31 m*, the spacing of level 2) and with the Terrain plugin taken out, as the section on the cameras says;
- the check box *Height from the terrain* of a position field, from DTED files, as the section on the settings forms says.

**Not tried:** a token (the test server needs none); EPSG:3006 as the coordinate system that is used (the test layer does not offer it); a server with another WMS server software; a server that lists no BIL format; a slow server; a drive that is nearly full; a request that needs more than 2 000 tiles; the layer on a server through HTTPS; GeoServer's own pages for the BIL settings; and the same on Linux.
