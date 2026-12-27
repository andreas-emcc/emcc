package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The parsed DTED cells and the GeoTIFF windows (function 13) read so far, least recently used first
 * out, never holding more bytes than their limit together ({@code cacheMegabytes}, criterion 10).
 * One worker owns it. A cell or a window larger than the limit is not kept at all.
 */
final class CellCache {

  /** A window of a GeoTIFF file: its path and the region of the file it holds, with the step. */
  record WindowKey(String path, GeoTiffRegion region) {}

  /** A tile of the WMS (function 14), decoded: its place on the grid says which. */
  record WmsKey(WmsGrid.Tile tile) {}

  private record Held(Object value, long bytes) {}

  private final Map<Object, Held> entries = new LinkedHashMap<>(16, 0.75f, true);
  private long limit;
  private long bytes;

  CellCache(long limit) {
    this.limit = limit;
  }

  /** The DTED cell, which becomes the most recently used; {@code null} when it is not held. */
  @Nullable DtedCell get(long key) {
    Held held = entries.get(key);
    return held == null ? null : (DtedCell) held.value();
  }

  void put(DtedCell cell) {
    store(cell.id().key(), cell, cell.data().size());
  }

  /**
   * A held window of the file that has every sample the region asks for: the same step, the samples on
   * the same grid (the window starts a whole number of steps from the region's start) and the region
   * inside it. {@code null} when none is held.
   */
  GeoTiffResult.@Nullable Raster window(String path, GeoTiffRegion region) {
    WindowKey found = null;
    for (Object key : entries.keySet()) {
      if (key instanceof WindowKey k && k.path().equals(path) && holds(k.region(), region)) {
        found = k;
        break;
      }
    }
    if (found == null) {
      return null;
    }
    return (GeoTiffResult.Raster) entries.get(found).value(); // the access makes it the most recently used
  }

  void put(WindowKey key, GeoTiffResult.Raster window) {
    store(key, window, window.samples().size());
  }

  /** The decoded WMS tile, which becomes the most recently used; {@code null} when it is not held. */
  GeoTiffResult.@Nullable Raster tile(WmsGrid.Tile tile) {
    Held held = entries.get(new WmsKey(tile));
    return held == null ? null : (GeoTiffResult.Raster) held.value();
  }

  /** Drops the WMS tiles held: they belong to a host, layer and data setting that changed (function 14). */
  void dropTiles() {
    Iterator<Map.Entry<Object, Held>> it = entries.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<Object, Held> e = it.next();
      if (e.getKey() instanceof WmsKey) {
        bytes -= e.getValue().bytes();
        it.remove();
      }
    }
  }

  void put(WmsGrid.Tile tile, GeoTiffResult.Raster raster) {
    store(new WmsKey(tile), raster, raster.samples().size());
  }

  /** Whether {@code held} has every sample {@code wanted} asks for. */
  static boolean holds(GeoTiffRegion held, GeoTiffRegion wanted) {
    int step = held.step();
    if (step != wanted.step() || (wanted.x() - held.x()) % step != 0 || (wanted.y() - held.y()) % step != 0) {
      return false;
    }
    return wanted.x() >= held.x() && wanted.y() >= held.y()
        && wanted.x() + wanted.width() <= held.x() + held.width() && wanted.y() + wanted.height() <= held.y() + held.height();
  }

  private void store(Object key, Object value, long size) {
    Held old = entries.remove(key);
    if (old != null) {
      bytes -= old.bytes();
    }
    if (size > limit) {
      return;
    }
    entries.put(key, new Held(value, size));
    bytes += size;
    evict();
  }

  void setLimit(long value) {
    limit = value;
    evict();
  }

  void clear() {
    entries.clear();
    bytes = 0;
  }

  long bytes() {
    return bytes;
  }

  /** The entries held: cells and windows. */
  int size() {
    return entries.size();
  }

  private void evict() {
    Iterator<Held> oldest = entries.values().iterator();
    while (bytes > limit && oldest.hasNext()) {
      bytes -= oldest.next().bytes();
      oldest.remove();
    }
  }
}
