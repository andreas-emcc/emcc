package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.model.Position;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The WMS tiles' fixed grid (the brief's function 14, ADR-0070 point 4). A level has a spacing in
 * whole metres and a lattice of posts: in EPSG:4326 a spacing is that many metres of latitude
 * ({@value #METRES_PER_DEGREE} per degree) and the same angle of longitude, counted from 180° W and
 * 90° S; in EPSG:3006 the metres themselves, counted from easting and northing 0. A tile holds
 * {@value #POSTS} × {@value #POSTS} posts, tile (column, row) the posts column · 256 to column · 256 +
 * 255 along each axis, so every column and row is 0 or more and a key has no sign in it. The request
 * for a tile widens its box by half a post on every side, so that each pixel's centre falls on a post
 * (pixel-is-area, OGC 06-042 §7.3.3.6).
 *
 * <p>Coordinates are WGS84 longitude and latitude, or easting and northing, x before y. EPSG:3006
 * is converted through the SDK's {@link GeoReference} (the SDK's own series; the {@code SwerefTm} it
 * uses is not public): a reference of one pixel of one metre at the origin turns a position into
 * {@code (easting, -northing)}.
 */
final class WmsGrid {

  /** Posts along a tile's side. */
  static final int POSTS = 256;

  /** Metres of latitude per degree, for EPSG:4326's levels (the brief). */
  static final double METRES_PER_DEGREE = 111_320;

  /** The tile's answer: one 32-bit float per post. */
  static final int TILE_BYTES = POSTS * POSTS * 4;

  /** The key's prefix in the plugin cache. */
  static final String PREFIX = "wms-heights.";

  /** The coordinate systems {@code terrain} converts in M12. */
  enum Crs {
    EPSG_4326("EPSG:4326", 4326, -180, -90, GeoReference.Crs.EPSG_4326),
    EPSG_3006("EPSG:3006", 3006, 0, 0, GeoReference.Crs.EPSG_3006);

    final String code;
    final int number;
    final double originX;
    final double originY;
    final GeoReference.Crs sdk;

    Crs(String code, int number, double originX, double originY, GeoReference.Crs sdk) {
      this.code = code;
      this.number = number;
      this.originX = originX;
      this.originY = originY;
      this.sdk = sdk;
    }

    /** The coordinate system of an EPSG code {@code terrain} converts, or {@code null}. */
    static @Nullable Crs of(String code) {
      for (Crs c : values()) {
        if (c.code.equalsIgnoreCase(code)) {
          return c;
        }
      }
      return null;
    }

    private static final GeoReference UNIT_3006 = new GeoReference(GeoReference.Crs.EPSG_3006, 1, 1, 0, 0, 1, 1, null);

    /** The CRS's {@code {x, y}} of a longitude and latitude. */
    double[] project(double lon, double lat) {
      if (this == EPSG_4326) {
        return new double[] {lon, lat};
      }
      GeoReference.Pixel p = UNIT_3006.toPixel(Position.of(lon, lat));
      return new double[] {p.column(), -p.row()};
    }

    /** The longitude and latitude {@code {lon, lat}} of CRS coordinates. */
    double[] unproject(double x, double y) {
      if (this == EPSG_4326) {
        return new double[] {x, y};
      }
      Position p = UNIT_3006.toWgs84(x, -y);
      return new double[] {p.longitude(), p.latitude()};
    }

    /** Whether the BBOX of WMS {@code version} lists this CRS's y before its x: EPSG:4326's latitude and EPSG:3006's northing in 1.3.0. */
    boolean yFirst(String version) {
      return version.equals(WmsSettings.V130);
    }
  }

  private WmsGrid() {}

  /**
   * One tile: a CRS, a level's spacing in whole metres, the column and row.
   *
   * @param metres the level's spacing in metres (EPSG:4326: of latitude)
   */
  record Tile(Crs crs, int metres, int column, int row) {

    Tile {
      if (column < 0 || row < 0) {
        throw new IllegalArgumentException("outside the grid: " + column + ", " + row);
      }
    }

    /** The spacing in the CRS's units: degrees in EPSG:4326, metres in EPSG:3006. */
    double spacing() {
      return crs == Crs.EPSG_4326 ? metres / METRES_PER_DEGREE : metres;
    }

    /** {@code wms-heights.<crs number>-<metres>-<column>-<row>}, e.g. {@code wms-heights.4326-10-1234-5678}. */
    String key() {
      return PREFIX + crs.number + "-" + metres + "-" + column + "-" + row;
    }

    /** The x of the tile's first post (its west column). */
    double firstX() {
      return crs.originX + (double) column * POSTS * spacing();
    }

    /** The y of the tile's first post (its south row). */
    double firstY() {
      return crs.originY + (double) row * POSTS * spacing();
    }

    /** The box the request asks for in the CRS, {@code {minX, minY, maxX, maxY}}: the posts' box widened by half a post. */
    double[] box() {
      double s = spacing();
      double minX = firstX() - s / 2;
      double minY = firstY() - s / 2;
      return new double[] {minX, minY, minX + POSTS * s, minY + POSTS * s};
    }

    /** The {@code BBOX} parameter in the CRS's axis order of the WMS version. */
    String bbox(String version) {
      double[] b = box();
      return crs.yFirst(version) ? number(b[1]) + "," + number(b[0]) + "," + number(b[3]) + "," + number(b[2]) : number(b[0]) + "," + number(b[1]) + "," + number(b[2]) + "," + number(b[3]);
    }

    /**
     * The tile as a georeference of its answer: 256 × 256 pixels, pixel (0, 0) the northwest, each
     * pixel's centre on a post.
     */
    GeoReference georeference() {
      double[] b = box();
      return new GeoReference(crs.sdk, POSTS, POSTS, b[0], b[3], spacing(), spacing(), null);
    }

    /** The region of {@code GeoTiffResult.Raster} an answer of this tile has. */
    GeoTiffRegion region() {
      return new GeoTiffRegion(0, 0, POSTS, POSTS, 1);
    }

    /** The tile's box in longitude and latitude, {@code {west, south, east, north}}: its corners and the edges' middles, for EPSG:3006 where the edges curve. */
    double[] lonLatBox() {
      double[] b = box();
      return lonLatBoxOf(crs, b[0], b[1], b[2], b[3]);
    }
  }

  /** The longitude and latitude box round a CRS box: its corners and the middles of its edges. */
  static double[] lonLatBoxOf(Crs crs, double minX, double minY, double maxX, double maxY) {
    double west = Double.POSITIVE_INFINITY;
    double south = Double.POSITIVE_INFINITY;
    double east = Double.NEGATIVE_INFINITY;
    double north = Double.NEGATIVE_INFINITY;
    int n = 4;
    for (int i = 0; i <= n; i++) {
      for (int j = 0; j <= n; j++) {
        if (i != 0 && i != n && j != 0 && j != n) {
          continue;
        }
        double[] p = crs.unproject(minX + (maxX - minX) * i / n, minY + (maxY - minY) * j / n);
        west = Math.min(west, p[0]);
        east = Math.max(east, p[0]);
        south = Math.min(south, p[1]);
        north = Math.max(north, p[1]);
      }
    }
    return new double[] {west, south, east, north};
  }

  /** The CRS box ({@code {minX, minY, maxX, maxY}}) round a longitude and latitude box: points along its edges. */
  static double[] crsBoxOf(Crs crs, double west, double south, double east, double north) {
    double minX = Double.POSITIVE_INFINITY;
    double minY = Double.POSITIVE_INFINITY;
    double maxX = Double.NEGATIVE_INFINITY;
    double maxY = Double.NEGATIVE_INFINITY;
    int n = 8;
    for (int i = 0; i <= n; i++) {
      for (int j = 0; j <= n; j++) {
        if (i != 0 && i != n && j != 0 && j != n) {
          continue;
        }
        double[] p = crs.project(west + (east - west) * i / n, south + (north - south) * j / n);
        minX = Math.min(minX, p[0]);
        maxX = Math.max(maxX, p[0]);
        minY = Math.min(minY, p[1]);
        maxY = Math.max(maxY, p[1]);
      }
    }
    return new double[] {minX, minY, maxX, maxY};
  }

  /**
   * The tiles a longitude and latitude box needs at a level for bilinear heights: those holding the
   * posts from the one before the box's first to the one after its last along each axis, that overlap
   * {@code bounds} (the layer's box in the CRS, {@code {minX, minY, maxX, maxY}}), at most {@code limit}
   * of them (more: {@code null}).
   */
  static List<Tile> tilesFor(Crs crs, int metres, double west, double south, double east, double north, double[] bounds, int limit) {
    return tilesFor(crs, metres, west, south, east, north, bounds, limit, 1, 2);
  }

  /**
   * As above, with {@code before} posts before the box's first and {@code after} after its last: for one position a bilinear height needs the
   * post at or before it and the next, so {@code 0} and {@code 1} (a position lies in the tile of its first post, and in the next tile only when
   * that post is the last of its tile's row or column).
   */
  static List<Tile> tilesFor(Crs crs, int metres, double west, double south, double east, double north, double[] bounds, int limit, int before, int after) {
    double s = metres / (crs == Crs.EPSG_4326 ? METRES_PER_DEGREE : 1.0);
    double[] box = crsBoxOf(crs, west, south, east, north);
    long i0 = (long) Math.floor((box[0] - crs.originX) / s) - before;
    long i1 = (long) Math.floor((box[2] - crs.originX) / s) + after;
    long j0 = (long) Math.floor((box[1] - crs.originY) / s) - before;
    long j1 = (long) Math.floor((box[3] - crs.originY) / s) + after;
    long c0 = Math.max(0, Math.floorDiv(i0, POSTS));
    long c1 = Math.floorDiv(i1, POSTS);
    long r0 = Math.max(0, Math.floorDiv(j0, POSTS));
    long r1 = Math.floorDiv(j1, POSTS);
    // only the rows and columns of tiles that can overlap the layer's bounds are looked at (SEC-060): a box of the whole world over a small layer
    // and a fine level has millions of rows and columns, and the limit counts only the tiles that overlap
    double tileSpan = POSTS * s;
    c0 = Math.max(c0, (long) Math.floor((bounds[0] - crs.originX + s / 2) / tileSpan) - 1);
    c1 = Math.min(c1, (long) Math.floor((bounds[2] - crs.originX + s / 2) / tileSpan) + 1);
    r0 = Math.max(r0, (long) Math.floor((bounds[1] - crs.originY + s / 2) / tileSpan) - 1);
    r1 = Math.min(r1, (long) Math.floor((bounds[3] - crs.originY + s / 2) / tileSpan) + 1);
    List<Tile> tiles = new ArrayList<>();
    for (long r = r0; r <= r1; r++) {
      for (long c = c0; c <= c1; c++) {
        if (c > Integer.MAX_VALUE || r > Integer.MAX_VALUE) {
          continue;
        }
        Tile t = new Tile(crs, metres, (int) c, (int) r);
        double[] b = t.box();
        if (b[2] < bounds[0] || b[0] > bounds[2] || b[3] < bounds[1] || b[1] > bounds[3]) {
          continue; // only tiles that overlap the layer's bounds are asked for
        }
        if (tiles.size() >= limit) {
          return null;
        }
        tiles.add(t);
      }
    }
    return tiles;
  }

  /** A number for a BBOX: as short as it can be, never in exponent form, without locale. */
  static String number(double v) {
    String s = String.format(Locale.ROOT, "%.9f", v);
    int end = s.length();
    while (end > 0 && s.charAt(end - 1) == '0') {
      end--;
    }
    if (end > 0 && s.charAt(end - 1) == '.') {
      end--;
    }
    return s.substring(0, end);
  }
}
