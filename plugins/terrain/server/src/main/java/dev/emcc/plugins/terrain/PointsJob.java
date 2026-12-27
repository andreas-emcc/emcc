package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffResult;
import java.util.List;

/**
 * What a compute worker needs for one {@code GET /heights} (function 18): the positions and, for each, the sources it reads
 * (immutable, as a viewshed's). Each position has its own sources, so that positions far apart do not make one field over the
 * ground between them.
 *
 * @param points the positions, in the order of the request
 * @param budgetNanos the most time the computing may take
 */
record PointsJob(List<Point> points, long budgetNanos) {

  PointsJob {
    points = List.copyOf(points);
  }

  /** One position and the sources that give it its height: those that were held or came. */
  record Point(double lon, double lat, List<DtedCell> cells, List<GeoTiffResult.Raster> windows, List<GeoTiffResult.Raster> tiles) {

    Point {
      cells = List.copyOf(cells);
      windows = List.copyOf(windows);
      tiles = List.copyOf(tiles);
    }

    boolean hasSources() {
      return !cells.isEmpty() || !windows.isEmpty() || !tiles.isEmpty();
    }

    /** The position's height: the finest source with a height there gives it (functions 13 and 16). */
    double height() {
      return hasSources() ? ViewshedJob.fieldOf(cells, windows, tiles, 1).height(lon, lat) : Double.NaN;
    }
  }
}
