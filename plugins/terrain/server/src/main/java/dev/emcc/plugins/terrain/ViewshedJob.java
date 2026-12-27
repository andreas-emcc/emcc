package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.geo.GeoReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a compute worker needs for one viewshed: the parameters, the sources it reads (immutable: each
 * DTED cell holds its bytes as a {@link dev.emcc.sdk.Bytes}, and each GeoTIFF window is a raster
 * answer of the SDK, shared with the cache without a copy) and how long it may run.
 *
 * @param params the sweep's parameters, with the raster's steps from the observer's cell
 * @param cells the DTED cells that cover the range, of every level that is needed, as many as were read
 * @param windows the GeoTIFF windows, of any number of files, as many as were read
 * @param spacingMetres the ground spacing the raster was planned at: a source coarser than it is "coarser data"
 * @param budgetNanos the most time the sweep may take
 */
record ViewshedJob(Viewshed.Params params, List<DtedCell> cells, List<GeoTiffResult.Raster> windows, List<GeoTiffResult.Raster> tiles, double spacingMetres, long budgetNanos) {

  ViewshedJob {
    cells = List.copyOf(cells);
    windows = List.copyOf(windows);
    tiles = List.copyOf(tiles);
  }

  /** A job without WMS tiles. */
  ViewshedJob(Viewshed.Params params, List<DtedCell> cells, List<GeoTiffResult.Raster> windows, double spacingMetres, long budgetNanos) {
    this(params, cells, windows, List.of(), spacingMetres, budgetNanos);
  }

  /**
   * The heights of the job: one layer for each DTED level and each GeoTIFF file, the finest source
   * having the say where it has a height (function 13). Built on the compute worker's thread.
   */
  HeightField field() {
    return fieldOf(cells, windows, tiles, spacingMetres);
  }

  /** The heights of some sources, as {@link #field()}; {@code spacingMetres} is the spacing the raster or the posts were planned at. */
  static HeightField fieldOf(List<DtedCell> cells, List<GeoTiffResult.Raster> windows, List<GeoTiffResult.Raster> tiles, double spacingMetres) {
    List<LayeredField.Layer> layers = new ArrayList<>();
    Map<Integer, List<DtedCell>> levels = new HashMap<>();
    for (DtedCell cell : cells) {
      levels.computeIfAbsent(cell.id().level(), k -> new ArrayList<>()).add(cell);
    }
    for (List<DtedCell> ofLevel : levels.values()) {
      layers.add(new LayeredField.Layer(new CellField(ofLevel), ofLevel.get(0).latIntervalTenths() / 36_000.0 * GeoFile.METRES_PER_DEGREE, null));
    }
    Map<String, List<GeoTiffResult.Raster>> files = new TreeMap<>(); // in path order: of two files of one spacing the first by path wins (function 13)
    for (GeoTiffResult.Raster window : windows) {
      files.computeIfAbsent(window.path(), k -> new ArrayList<>()).add(window);
    }
    for (List<GeoTiffResult.Raster> ofFile : files.values()) {
      GeoReference g = ofFile.get(0).georeference();
      double spacing = g.crs() == GeoReference.Crs.EPSG_3006 ? g.pixelHeight() : g.pixelHeight() * GeoFile.METRES_PER_DEGREE;
      WindowField field = new WindowField(ofFile);
      layers.add(new LayeredField.Layer(field, spacing, field.box()));
    }
    // the WMS: one layer for each level, whose tiles share a lattice (function 14); the level's spacing in metres is its pixel height
    Map<String, List<GeoTiffResult.Raster>> wmsLevels = new TreeMap<>();
    for (GeoTiffResult.Raster tile : tiles) {
      GeoReference g = tile.georeference();
      wmsLevels.computeIfAbsent(g.crs() + "-" + g.pixelHeight(), k -> new ArrayList<>()).add(tile);
    }
    for (List<GeoTiffResult.Raster> ofLevel : wmsLevels.values()) {
      GeoReference g = ofLevel.get(0).georeference();
      double spacing = g.crs() == GeoReference.Crs.EPSG_3006 ? g.pixelHeight() : g.pixelHeight() * WmsGrid.METRES_PER_DEGREE;
      WindowField field = new WindowField(ofLevel);
      layers.add(new LayeredField.Layer(field, spacing, field.box(), true));
    }
    return new LayeredField(layers, spacingMetres);
  }
}
