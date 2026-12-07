package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffRegion;
import java.time.Duration;
import org.jspecify.annotations.Nullable;

/**
 * One folder call waiting in the queue, or in progress. The plugin queues its own calls so that at
 * most {@code LocalFolder.MAX_CONCURRENT_CALLS} are in progress (the ACA's R2); the GeoTIFF calls of
 * function 13 are counted with the DTED reads.
 *
 * @param kind what the call is
 * @param path the path relative to the folder
 * @param cell the cell a header or a cell read is for; {@code null} for the others
 * @param size the file's size for a cell read, else 0
 * @param region the region of a GeoTIFF window read, else {@code null}
 * @param timeout the call's timeout
 */
record Work(Kind kind, String path, @Nullable CellId cell, long size, @Nullable GeoTiffRegion region, Duration timeout) {

  /** What a call does. */
  enum Kind {
    LIST,
    HEADER,
    CELL,
    /** {@code geoTiffInfo} of one file. */
    TIFF_INFO,
    /** {@code readGeoTiff} of one window of a file. */
    TIFF_WINDOW
  }

  static Work list(String path, Duration timeout) {
    return new Work(Kind.LIST, path, null, 0, null, timeout);
  }

  static Work header(String path, CellId cell, Duration timeout) {
    return new Work(Kind.HEADER, path, cell, 0, null, timeout);
  }

  static Work cell(String path, CellId cell, long size, Duration timeout) {
    return new Work(Kind.CELL, path, cell, size, null, timeout);
  }

  static Work tiffInfo(String path, Duration timeout) {
    return new Work(Kind.TIFF_INFO, path, null, 0, null, timeout);
  }

  static Work tiffWindow(String path, GeoTiffRegion region, Duration timeout) {
    return new Work(Kind.TIFF_WINDOW, path, null, 0, region, timeout);
  }

  /** Whether the call is one of the GeoTIFF calls, which an ECore without them cannot make. */
  boolean isTiff() {
    return kind == Kind.TIFF_INFO || kind == Kind.TIFF_WINDOW;
  }
}
