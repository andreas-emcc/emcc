package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The posts of a box (function 15): the pure core of the {@code terrain.heights} computing, usable in tests without workers. Post
 * {@code (i, j)}, {@code i} from 0 at the west and {@code j} from 0 at the north, lies at longitude {@code west + i · (east − west) /
 * (columns − 1)} and latitude {@code north − j · (north − south) / (rows − 1)}; the last post of a row and of a column lies exactly on the
 * box's edge. Each height is the field's (bilinear, the finest source with data there), written as a 32-bit float, little endian, row 0
 * north and each row west to east, NaN for no data.
 */
final class BoxHeights {

  private BoxHeights() {}

  /** The longitude of column {@code i}. */
  static double longitude(Planner.BoxRequest box, int i) {
    return i == box.columns() - 1 ? box.east() : box.west() + i * (box.east() - box.west()) / (box.columns() - 1);
  }

  /** The latitude of row {@code j}. */
  static double latitude(Planner.BoxRequest box, int j) {
    return j == box.rows() - 1 ? box.south() : box.north() - j * (box.north() - box.south()) / (box.rows() - 1);
  }

  /**
   * Computes the posts of {@code box} over {@code field}.
   *
   * @param budgetNanos the most time it may take, checked after each row; after it the outcome is {@code TIMED_OUT}
   */
  static HeightsComputed run(long requestId, HeightField field, Planner.BoxRequest box, long budgetNanos) {
    long deadline = System.nanoTime() + budgetNanos;
    ByteBuffer out = ByteBuffer.allocate(Math.multiplyExact(Math.multiplyExact(box.columns(), box.rows()), 4)).order(ByteOrder.LITTLE_ENDIAN);
    boolean missing = false;
    for (int j = 0; j < box.rows(); j++) {
      if (System.nanoTime() > deadline) {
        return new HeightsComputed(requestId, HeightsComputed.Outcome.TIMED_OUT, Bytes.empty(), Double.NaN, false);
      }
      double lat = latitude(box, j);
      for (int i = 0; i < box.columns(); i++) {
        double h = field.height(longitude(box, i), lat);
        if (Double.isNaN(h)) {
          missing = true;
          out.putFloat(Float.NaN);
        } else {
          out.putFloat((float) h);
        }
      }
    }
    return new HeightsComputed(requestId, HeightsComputed.Outcome.DONE, Bytes.of(out.array()), field.finestUsedMetres(), missing);
  }

  /** The answer of a box no source meets, or whose sources gave nothing: every post without data. */
  static HeightsComputed none(long requestId, Planner.BoxRequest box) {
    ByteBuffer out = ByteBuffer.allocate(Math.multiplyExact(Math.multiplyExact(box.columns(), box.rows()), 4)).order(ByteOrder.LITTLE_ENDIAN);
    for (int n = 0; n < box.columns() * box.rows(); n++) {
      out.putFloat(Float.NaN);
    }
    return new HeightsComputed(requestId, HeightsComputed.Outcome.DONE, Bytes.of(out.array()), Double.NaN, true);
  }
}
