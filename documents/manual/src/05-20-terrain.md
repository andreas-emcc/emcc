# Terrain

These settings belong to the [Terrain](03-13-terrain.md) panel. The most important one is the folder with the height data: without data in it, viewsheds and height maps are not available. Range and bearing work without it.

![Terrain in Settings](images/settings-terrain.png "The Terrain category.")

| Setting | What it does | Default |
|---|---|---|
| Height data folder (group Height data) | The folder with the height data, DTED and GeoTIFF, on the computer that runs the server. It is either a **full path**, for example `D:\shared\height`, or a path that **starts with `%emcc%/`**, which means "below the emcc folder" (the folder with `start.bat`). Empty means not set. The path is read by the server only, but it reaches every logged-in browser | `%emcc%/settings/terrain` |
| Refraction coefficient (group Viewshed and height map) | How much the air bends the line of sight, a number from 0 to 1. A height at a distance is lowered by the curve of the earth times one minus this number | 0.13 |
| Longest range | The longest range a viewshed may have, in metres, from 1 000 to 200 000. It is also the largest radius of a height map | 50 000 |
| Most height cells per request | The most height cells one viewshed may need within its range, from 100 000 to 100 000 000. When a finer level needs more, a coarser one is used. When none fits, the request is refused | 10 000 000 |
| Request timeout | How long a viewshed may take, from 5 to 55. A slower one is refused | 30 |
| Height cell cache (group Height data) | How much memory the loaded height cells may use together, from 32 to 2 048. The ones used least go first | 256 |
| WMS heights (group WMS heights, folded away) | A WMS server as a **third source of heights**, beside DTED and GeoTIFF: fetch on or off, the server's address, the layer, the coordinate systems, the byte order and no-data value of its answers, the finest spacing, and the size of the cache that keeps what was fetched. **Off** by default: with it off emcc contacts no server for heights. All the settings are in the Administrators Manual's [Terrain heights from a WMS](../admin/02-10-terrain-wms.md) | Off |

## The height data

The data is in **DTED** format or in **GeoTIFF** files. A folder may hold both. From M12 it can also come from a WMS server: see the last row of the table above.

**DTED** is levels 0, 1 and 2, one file for each cell, in folders named by longitude: `e<lon>/n<lat>.dt0`, `.dt1` or `.dt2` (`w` and `s` for west and south). Height data is not part of the emcc zip: you provide it: your own DTED files, from a source that you may use. The release has an empty folder `settings\terrain` with a short readme for it. The server reads the folder when it starts and when you save a new folder. A cell you add later is found when you save the setting again, or when the server restarts. The [Monitor](06-00-monitor.md) shows how many cells it found.

**GeoTIFF** came with M10. Every file with the extension `.tif` or `.tiff` in the height folder, and in the folders directly below it, is a source. A file is used when it:

- has **one band** of 16 or 32 bit whole numbers, or of 32 or 64 bit floating point numbers, whose values are heights in **metres above mean sea level**, taken as they are stored;
- is in the coordinate system **EPSG:4326** (longitude and latitude) or **EPSG:3006** (SWEREF 99 TM), is not rotated, and has its georeference in the file.

The file's own *no data* value, a value that is not a number, and DTED's -32767 mean that there is no height. A file that does not fit is **skipped**: the log says why and the Monitor counts it. That is what happens to an orthophoto (8 bits, or several bands), to a file in another coordinate system and to a damaged file. A file that is compressed with Deflate or LZW and a horizontal predictor of 16 bits (as GDAL writes with `PREDICTOR=2`) is not read yet: write it again without the predictor, for example `gdal_translate -co COMPRESS=DEFLATE -co PREDICTOR=1`.

A viewshed uses the finest source that has data at the observer's point: a GeoTIFF file is as fine as its pixels are large on the ground, and the DTED levels 2, 1 and 0 are about 31, 93 and 926 metres. Where several sources cover the ground, a point takes its height from the finest source that has a height there, so a fine GeoTIFF over part of a DTED cell gives its heights where it has them, and the DTED the rest. The panel says which source it used (a DTED level or a GeoTIFF file, with its spacing) and says *partly from coarser data* when some ground took its height from a coarser source. When a request needs more height cells than **Most height cells per request** allows, a coarser source is used, and for a GeoTIFF file every second, fourth or eighth pixel and so on; the answer says so. If no source fits, the request is refused.

### The folder: `%emcc%/` and full paths

- **`%emcc%/settings/terrain`**, the default, is the folder `settings\terrain` below the emcc folder. `%emcc%` is emcc's own marker. It is not an environment variable, and it is written with a forward slash on every system. Write `%emcc%/height` for another folder below the emcc folder.
- **A full path** works as before. Use one when the data is on storage that other programs share, for example `D:\shared\height`.
- **Anything else is refused**: a relative path without the marker, or a full path with `%emcc%` inside it. A path that starts with `%emcc%/` but ends up outside the emcc folder (for example `%emcc%/../elsewhere`, or through a link) is not used either: the Terrain panel then says that the height folder cannot be read, with the reason "outside the emcc folder".

The [Monitor](06-00-monitor.md) shows how many cells it found.

## Putting in your own height data

emcc comes with no height data. You supply it: DTED files with the extension `.dt0`, `.dt1` or `.dt2`, from a source that you have the right to use. Outside the cells that you supply there is no height data.

To put it in:

1. Put the files into the terrain folder, in the folders that are named above, for example `settings\terrain\e011\n59.dt2`. The folder `settings\terrain` is below the emcc folder, next to `start.bat`.
2. That is all: the terrain tools read `settings\terrain` by themselves. Nothing has to be set. The tools read the folder when the server starts and when the setting **Height data folder** changes, so a file that you add to a running server is not seen until you restart the server (or change the setting to another folder and back). Saving the settings with the same folder does not make it read the folder again.
3. In View, click **Pick the observer** in the Terrain panel and click a point inside an area that your cells cover. The panel says the height at the point.

A viewshed that crosses the edge of a cell uses both cells.
