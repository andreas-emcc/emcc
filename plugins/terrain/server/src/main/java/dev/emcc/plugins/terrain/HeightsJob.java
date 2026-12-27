package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffResult;
import java.util.List;

/**
 * What a compute worker needs for one {@code terrain.heights} call (function 15): the box and its posts, the sources it reads
 * (immutable, as a viewshed's: DTED cells hold their bytes as {@link dev.emcc.sdk.Bytes}, windows and tiles are the SDK's raster answers,
 * shared with the cache without a copy) and how long it may run.
 *
 * @param box the box and its posts
 * @param cells the DTED cells that cover the box, as many as were read
 * @param windows the GeoTIFF windows, as many as were read
 * @param tiles the WMS tiles, as many as were held or fetched
 * @param spacingMetres the spacing the posts were planned at: a source coarser than it is "coarser data"
 * @param budgetNanos the most time the computing may take
 */
record HeightsJob(Planner.BoxRequest box, List<DtedCell> cells, List<GeoTiffResult.Raster> windows, List<GeoTiffResult.Raster> tiles, double spacingMetres, long budgetNanos) {

  HeightsJob {
    cells = List.copyOf(cells);
    windows = List.copyOf(windows);
    tiles = List.copyOf(tiles);
  }

  /** The heights of the job: the finest source with a height at a post gives it (functions 13 and 16). Built on the compute worker's thread. */
  HeightField field() {
    return ViewshedJob.fieldOf(cells, windows, tiles, spacingMetres);
  }
}
