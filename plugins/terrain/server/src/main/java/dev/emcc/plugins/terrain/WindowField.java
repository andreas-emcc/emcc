package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.model.Position;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A {@link HeightField} over the windows read from one GeoTIFF file (the brief's function 13). The
 * windows share one grid (the same step, each window's origin a whole number of samples from the
 * others'), so together they are one raster, bilinear between the sampled pixels' centres; the
 * georeference of each window is ECore's own, so a position becomes a sample by the file's own
 * georeference and nothing is assumed about its projection. {@link Double#NaN} where no window has
 * the samples, and where one of the four samples is no data: {@code GDAL_NODATA}, a NaN or DTED's
 * -32767. Within half a sample of the outermost samples the nearest sample's height is used, as the
 * pixels cover that ground. Not for several threads: it remembers the last window.
 *
 * <p>For an EPSG:3006 file the conversion of a position to a pixel is the Gauss-Krüger series, too
 * dear to do for every sample of a sweep; the windows' box is covered by a lattice of points about
 * {@value #LATTICE_METRES} m apart whose pixels are worked out exactly, and a position's pixel is
 * interpolated between them (the projection is smooth: the error is a few millimetres at most, a
 * tiny part of a pixel, which the tests check).
 */
final class WindowField implements HeightField {

  private final GeoReference base;
  private final List<GeoTiffResult.Raster> windows;
  private final int[] offsetColumn;
  private final int[] offsetRow;
  private final int minColumn;
  private final int maxColumn;
  private final int minRow;
  private final int maxRow;
  private final @Nullable Double noData;
  private final boolean singlePrecision;
  private int last;

  /** How far apart the lattice's points are, metres, for an EPSG:3006 file. */
  static final double LATTICE_METRES = 200;

  private static final int MIN_LATTICE = 8;
  private static final int MAX_LATTICE = 160;

  private final int lattice;

  private final double @Nullable [] latticeColumn;
  private final double @Nullable [] latticeRow;
  private final double latticeWest;
  private final double latticeSouth;
  private final double latticeEast;
  private final double latticeNorth;

  /** @param windows at least one, of one file, read with one step and aligned */
  WindowField(List<GeoTiffResult.Raster> windows) {
    this.windows = List.copyOf(windows);
    GeoTiffResult.Raster first = this.windows.get(0);
    this.base = first.georeference();
    this.noData = first.noData();
    this.singlePrecision = first.sampleType() == GeoTiffResult.SampleType.FLOAT32;
    int n = this.windows.size();
    offsetColumn = new int[n];
    offsetRow = new int[n];
    int c0 = Integer.MAX_VALUE;
    int c1 = Integer.MIN_VALUE;
    int r0 = Integer.MAX_VALUE;
    int r1 = Integer.MIN_VALUE;
    for (int i = 0; i < n; i++) {
      GeoTiffResult.Raster w = this.windows.get(i);
      GeoReference g = w.georeference();
      offsetColumn[i] = (int) Math.rint((g.originX() - base.originX()) / base.pixelWidth());
      offsetRow[i] = (int) Math.rint((base.originY() - g.originY()) / base.pixelHeight());
      c0 = Math.min(c0, offsetColumn[i]);
      c1 = Math.max(c1, offsetColumn[i] + w.width() - 1);
      r0 = Math.min(r0, offsetRow[i]);
      r1 = Math.max(r1, offsetRow[i] + w.height() - 1);
    }
    minColumn = c0;
    maxColumn = c1;
    minRow = r0;
    maxRow = r1;
    if (base.crs() == GeoReference.Crs.EPSG_3006) {
      double[] box = box();
      latticeWest = box[0];
      latticeSouth = box[1];
      latticeEast = box[2];
      latticeNorth = box[3];
      double metres = Math.max((latticeEast - latticeWest) * GeoFile.METRES_PER_DEGREE * Math.cos(Math.toRadians((latticeSouth + latticeNorth) / 2)),
          (latticeNorth - latticeSouth) * GeoFile.METRES_PER_DEGREE);
      lattice = (int) Math.max(MIN_LATTICE, Math.min(MAX_LATTICE, Math.ceil(metres / LATTICE_METRES) + 1));
      latticeColumn = new double[lattice * lattice];
      latticeRow = new double[lattice * lattice];
      for (int j = 0; j < lattice; j++) {
        double lat = latticeSouth + (latticeNorth - latticeSouth) * j / (lattice - 1);
        for (int i = 0; i < lattice; i++) {
          double lon = latticeWest + (latticeEast - latticeWest) * i / (lattice - 1);
          GeoReference.Pixel px = base.toPixel(Position.of(lon, lat));
          latticeColumn[j * lattice + i] = px.column();
          latticeRow[j * lattice + i] = px.row();
        }
      }
    } else {
      lattice = 0;
      latticeColumn = null;
      latticeRow = null;
      latticeWest = 0;
      latticeSouth = 0;
      latticeEast = 0;
      latticeNorth = 0;
    }
  }

  /** The pixel of a position in the base window's grid: exactly for EPSG:4326, interpolated in the lattice for EPSG:3006 (exactly outside it). */
  GeoReference.Pixel pixelOf(double lon, double lat) {
    double[] columns = latticeColumn;
    double[] rows = latticeRow;
    if (columns != null && rows != null) {
      double fx = (lon - latticeWest) / (latticeEast - latticeWest) * (lattice - 1);
      double fy = (lat - latticeSouth) / (latticeNorth - latticeSouth) * (lattice - 1);
      if (fx >= 0 && fy >= 0 && fx <= lattice - 1 && fy <= lattice - 1) {
        int i = Math.min((int) fx, lattice - 2);
        int j = Math.min((int) fy, lattice - 2);
        double tx = fx - i;
        double ty = fy - j;
        int a = j * lattice + i;
        int b = a + 1;
        int c = a + lattice;
        int d = c + 1;
        double col = (columns[a] * (1 - tx) + columns[b] * tx) * (1 - ty) + (columns[c] * (1 - tx) + columns[d] * tx) * ty;
        double row = (rows[a] * (1 - tx) + rows[b] * tx) * (1 - ty) + (rows[c] * (1 - tx) + rows[d] * tx) * ty;
        return new GeoReference.Pixel(col, row);
      }
    }
    return base.toPixel(Position.of(lon, lat));
  }

  /** The box of the windows in degrees, {@code {west, south, east, north}}: a quick test for the layers that cannot have the position. */
  double[] box() {
    double west = 180;
    double south = 90;
    double east = -180;
    double north = -90;
    for (GeoTiffResult.Raster w : windows) {
      GeoReference g = w.georeference();
      double cols = w.width();
      double rows = w.height();
      double[][] at = {{0, 0}, {cols, 0}, {0, rows}, {cols, rows}, {cols / 2, 0}, {cols / 2, rows}, {0, rows / 2}, {cols, rows / 2}};
      for (double[] c : at) {
        Position p = g.toWgs84(c[0], c[1]);
        west = Math.min(west, p.longitude());
        east = Math.max(east, p.longitude());
        south = Math.min(south, p.latitude());
        north = Math.max(north, p.latitude());
      }
    }
    return new double[] {west, south, east, north};
  }

  @Override
  public double height(double lon, double lat) {
    double wrapped = lon;
    while (wrapped > 180) {
      wrapped -= 360;
    }
    while (wrapped < -180) {
      wrapped += 360;
    }
    GeoReference.Pixel at;
    try {
      at = pixelOf(wrapped, lat);
    } catch (IllegalArgumentException far) {
      return Double.NaN; // so far from an EPSG:3006 image that it has no pixel
    }
    // the sample grid: whole numbers are the pixels' centres
    double u = at.column() - 0.5;
    double v = at.row() - 0.5;
    if (u < minColumn - 0.5 || u > maxColumn + 0.5 || v < minRow - 0.5 || v > maxRow + 0.5) {
      return Double.NaN;
    }
    u = Math.max(minColumn, Math.min(maxColumn, u));
    v = Math.max(minRow, Math.min(maxRow, v));
    int c = (int) Math.floor(u);
    int r = (int) Math.floor(v);
    double tx = u - c;
    double ty = v - r;
    int c1 = Math.min(c + 1, maxColumn);
    int r1 = Math.min(r + 1, maxRow);
    double h00 = sample(c, r);
    double h10 = sample(c1, r);
    double h01 = sample(c, r1);
    double h11 = sample(c1, r1);
    if (Double.isNaN(h00) || Double.isNaN(h10) || Double.isNaN(h01) || Double.isNaN(h11)) {
      return Double.NaN;
    }
    double upper = h00 + (h10 - h00) * tx;
    double lower = h01 + (h11 - h01) * tx;
    return upper + (lower - upper) * ty;
  }

  /** The height of the sample at a column and row of the shared grid, or NaN where no window has it or it is no data. */
  private double sample(int column, int row) {
    int i = last;
    if (!holds(i, column, row)) {
      i = -1;
      for (int k = 0; k < windows.size(); k++) {
        if (holds(k, column, row)) {
          i = k;
          break;
        }
      }
      if (i < 0) {
        return Double.NaN;
      }
      last = i;
    }
    double value = windows.get(i).sample(column - offsetColumn[i], row - offsetRow[i], 0);
    // a FLOAT32 sample is a float: GDAL_NODATA text such as -3.4028235e+38 is a double that the float widened to a double is not equal to
    if (Double.isNaN(value) || value == GeoFile.VOID || (noData != null && (singlePrecision ? (float) value == (float) noData.doubleValue() : value == noData))) {
      return Double.NaN;
    }
    return value;
  }

  private boolean holds(int i, int column, int row) {
    GeoTiffResult.Raster w = windows.get(i);
    int c = column - offsetColumn[i];
    int r = row - offsetRow[i];
    return c >= 0 && c < w.width() && r >= 0 && r < w.height();
  }
}
