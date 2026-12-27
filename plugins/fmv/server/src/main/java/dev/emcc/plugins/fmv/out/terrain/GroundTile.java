package dev.emcc.plugins.fmv.out.terrain;

import dev.emcc.sdk.Bytes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * One tile's heights, as {@code terrain.heights} answers them (brief section 14, function 51): {@link
 * GroundGrid#POSTS} × {@link GroundGrid#POSTS} 32-bit floats, little endian, row 0 north and each row
 * west to east, metres, taken as above the ellipsoid (ADR-0070 point 9); NaN is a post without data.
 * The compute task parses the bytes into its own array: immutable once made, never shared.
 */
public final class GroundTile {

  /** A tile's answer in bytes: 128 × 128 posts of 4 bytes. */
  public static final int BYTES = GroundGrid.POSTS * GroundGrid.POSTS * 4;

  /** How far past an edge, in posts, a point still takes the edge's heights (about a millimetre). */
  static final double EDGE = 1e-4;

  private final TileKey key;
  private final double west;
  private final double north;
  private final double step;
  private final float[] posts; // [row * POSTS + column], row 0 north

  private GroundTile(TileKey key, float[] posts) {
    this.key = key;
    this.west = key.west();
    this.north = key.north();
    this.step = key.grid().step();
    this.posts = posts;
  }

  /**
   * Parses an answer's bytes.
   *
   * @throws IllegalArgumentException if they are not {@link #BYTES} long
   */
  public static GroundTile parse(TileKey key, Bytes bytes) {
    if (bytes.size() != BYTES) {
      throw new IllegalArgumentException(bytes.size() + " bytes, not " + BYTES);
    }
    ByteBuffer in = ByteBuffer.wrap(bytes.toArray()).order(ByteOrder.LITTLE_ENDIAN);
    float[] posts = new float[GroundGrid.POSTS * GroundGrid.POSTS];
    for (int i = 0; i < posts.length; i++) {
      posts[i] = in.getFloat();
    }
    return new GroundTile(key, posts);
  }

  /** A tile of these posts (copied), row 0 north: for a surface made in code, e.g. a test's. */
  public static GroundTile of(TileKey key, float[] posts) {
    if (posts.length != GroundGrid.POSTS * GroundGrid.POSTS) {
      throw new IllegalArgumentException(posts.length + " posts, not " + GroundGrid.POSTS * GroundGrid.POSTS);
    }
    return new GroundTile(key, posts.clone());
  }

  public TileKey key() {
    return key;
  }

  /**
   * The height at a point, metres, bilinear between the four posts round it; {@code NaN} outside the
   * tile, or where one of the four is NaN, as a DTED void was (O5).
   */
  public double height(double lonDeg, double latDeg) {
    double x = (lonDeg - west) / step;
    double y = (north - latDeg) / step;
    int last = GroundGrid.POSTS - 1;
    if (!(x >= -EDGE && x <= last + EDGE && y >= -EDGE && y <= last + EDGE)) {
      return Double.NaN;
    }
    x = Math.max(0, Math.min(last, x)); // a point on the edge, give or take the rounding of its degrees: no seam between tiles
    y = Math.max(0, Math.min(last, y));
    int i = Math.min((int) x, last - 1);
    int j = Math.min((int) y, last - 1);
    double fx = x - i;
    double fy = y - j;
    int k = j * GroundGrid.POSTS + i;
    double a = posts[k];
    double b = posts[k + 1];
    double c = posts[k + GroundGrid.POSTS];
    double d = posts[k + GroundGrid.POSTS + 1];
    double top = a + (b - a) * fx;
    double bottom = c + (d - c) * fx;
    return top + (bottom - top) * fy; // NaN if any of the four is
  }
}
