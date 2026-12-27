package dev.emcc.plugins.fmv.out.terrain;

import dev.emcc.sdk.Bytes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Builds ground tiles for tests from a surface given in code, as {@code terrain.heights} answers
 * them: post {@code (i, j)} of a tile lies at {@code west + i · step}, {@code north − j · step}, row
 * 0 north.
 */
public final class Grounds {

  /** A surface: the height at a longitude and latitude, metres; NaN for no data. */
  @FunctionalInterface
  public interface Heights {
    double at(double lon, double lat);
  }

  private Grounds() {}

  /** A tile's posts from a surface, row 0 north. */
  public static float[] posts(TileKey k, Heights h) {
    float[] posts = new float[GroundGrid.POSTS * GroundGrid.POSTS];
    double step = k.grid().step();
    for (int j = 0; j < GroundGrid.POSTS; j++) {
      double lat = j == GroundGrid.POSTS - 1 ? k.south() : k.north() - j * step;
      for (int i = 0; i < GroundGrid.POSTS; i++) {
        double lon = i == GroundGrid.POSTS - 1 ? k.east() : k.west() + i * step;
        posts[j * GroundGrid.POSTS + i] = (float) h.at(lon, lat);
      }
    }
    return posts;
  }

  /** A tile's answer bytes from a surface: 32-bit floats, little endian. */
  public static Bytes bytes(TileKey k, Heights h) {
    ByteBuffer b = ByteBuffer.allocate(GroundTile.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    for (float f : posts(k, h)) {
      b.putFloat(f);
    }
    return Bytes.of(b.array());
  }

  /** A tile from a surface. */
  public static GroundTile tile(TileKey k, Heights h) {
    return GroundTile.of(k, posts(k, h));
  }

  /** A terrain holding every tile of {@code grid} that meets the box, from a surface. */
  public static Terrain covering(GroundGrid grid, double west, double south, double east, double north, Heights h) {
    Terrain t = new Terrain();
    for (int r = grid.row(south); r <= grid.row(north - 1e-12); r++) {
      for (int c = grid.column(west); c <= grid.column(east - 1e-12); c++) {
        t.put(tile(new TileKey(grid, c, r), h));
      }
    }
    return t;
  }

  /**
   * Every tile of {@code grid} that meets the circle of {@code radius} metres round a camera, worked out
   * from the grid alone (the owner's AWB, 2026-12-19; criterion 88): each tile within 8 of the camera's
   * own both ways is put in local metres east and north of the camera (1° = 111 320 m, longitude by
   * the cosine of the camera's latitude), and kept if the point of its box nearest the camera lies
   * within the radius.
   */
  public static java.util.Set<TileKey> meetingTheCircle(GroundGrid grid, double lon, double lat, double radius) {
    java.util.Set<TileKey> out = new java.util.HashSet<>();
    TileKey own = TileKey.containing(grid, lon, lat);
    double mx = GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(lat));
    double my = GroundGrid.METRES_PER_DEGREE;
    for (int dr = -8; dr <= 8; dr++) {
      for (int dc = -8; dc <= 8; dc++) {
        TileKey k = new TileKey(grid, own.column() + dc, own.row() + dr);
        double x = Math.min(Math.max(0, (k.west() - lon) * mx), (k.east() - lon) * mx);
        double y = Math.min(Math.max(0, (k.south() - lat) * my), (k.north() - lat) * my);
        if (x * x + y * y <= radius * radius) {
          out.add(k);
        }
      }
    }
    return out;
  }

  /** The east edge of the tiles {@link #covering} holds up to {@code east}. */
  public static double eastEdge(GroundGrid grid, double east) {
    return new TileKey(grid, grid.column(east - 1e-12), 0).east();
  }

  /** The grid's post nearest a longitude (or a latitude, with {@code -90}'s origin: {@link #latPost}). */
  public static double lonPost(GroundGrid grid, double lon) {
    return -180 + Math.round((lon + 180) / grid.step()) * grid.step();
  }

  /** The grid's post nearest a latitude. */
  public static double latPost(GroundGrid grid, double lat) {
    return -90 + Math.round((lat + 90) / grid.step()) * grid.step();
  }
}
