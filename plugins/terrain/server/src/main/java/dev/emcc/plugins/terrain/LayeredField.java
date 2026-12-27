package dev.emcc.plugins.terrain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A {@link HeightField} over several sources (the brief's function 13): the finest source that has a
 * height at a position gives it, so a 2 m GeoTIFF over part of a DTED cell gives its heights where it
 * has them and the DTED's elsewhere, and where the finest source has no data (a void, a margin) the
 * next one fills in. Where a source coarser than the one the raster was planned at gave a height,
 * {@link #usedCoarser()} says so, for the answer's "partly from coarser data". Not for several
 * threads: the sources remember where they read last, and this the flag.
 */
final class LayeredField implements HeightField {

  /**
   * One source.
   *
   * @param field the source's heights, {@link Double#NaN} outside it
   * @param spacingMetres its ground spacing, which orders the sources
   * @param box the source's box in degrees {@code {west, south, east, north}}, or {@code null} for no quick test
   * @param remote whether the source is the WMS: on a tie of spacing (within 1 %) a local file comes first (function 16)
   */
  record Layer(HeightField field, double spacingMetres, double @Nullable [] box, boolean remote) {

    /** A local source: a DTED level or a GeoTIFF file. */
    Layer(HeightField field, double spacingMetres, double @Nullable [] box) {
      this(field, spacingMetres, box, false);
    }

    /** What orders the sources: the spacing, a WMS level counting as a hundredth coarser, so that on a tie the local file is first. */
    double order() {
      return remote ? spacingMetres * 1.01 : spacingMetres;
    }
  }

  /** A source is coarser than the raster when it is more than this much coarser than the spacing the raster was planned at. */
  private static final double COARSER = 1.05;

  private final Layer[] layers;
  private final boolean[] coarse;
  private boolean usedCoarser;
  private double finestUsed = Double.NaN;

  /**
   * @param layers the sources, in any order: they are ordered finest first
   * @param planned the ground spacing the raster was planned at
   */
  LayeredField(List<Layer> layers, double planned) {
    List<Layer> sorted = new ArrayList<>(layers);
    sorted.sort(Comparator.comparingDouble(Layer::order));
    this.layers = sorted.toArray(new Layer[0]);
    this.coarse = new boolean[this.layers.length];
    for (int i = 0; i < this.layers.length; i++) {
      coarse[i] = this.layers[i].spacingMetres() > planned * COARSER;
    }
  }

  @Override
  public double height(double lon, double lat) {
    for (int i = 0; i < layers.length; i++) {
      Layer layer = layers[i];
      double[] box = layer.box();
      if (box != null && (lat < box[1] || lat > box[3] || !inside(lon, box[0], box[2]))) {
        continue;
      }
      double h = layer.field().height(lon, lat);
      if (!Double.isNaN(h)) {
        if (coarse[i]) {
          usedCoarser = true;
        }
        if (Double.isNaN(finestUsed) || layer.spacingMetres() < finestUsed) {
          finestUsed = layer.spacingMetres();
        }
        return h;
      }
    }
    return Double.NaN;
  }

  @Override
  public boolean usedCoarser() {
    return usedCoarser;
  }

  @Override
  public double finestUsedMetres() {
    return finestUsed;
  }

  private static boolean inside(double lon, double west, double east) {
    double wrapped = lon;
    while (wrapped > 180) {
      wrapped -= 360;
    }
    while (wrapped < -180) {
      wrapped += 360;
    }
    return wrapped >= west && wrapped <= east;
  }
}
