package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.plugins.fmv.out.geo.WebMercator;
import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * The WMS tiles' fixed grid (brief section 10.5 point 17): square tiles of {@code tilePixels} at
 * {@code metresPerPixel}, in the WMS's CRS. In EPSG:3006 a tile is {@code tilePixels × metresPerPixel}
 * metres, counted from easting and northing 0. In EPSG:4326 it is that many metres of latitude
 * turned into degrees ({@link #METRES_PER_DEGREE}), the same angle in longitude, counted from 180° W
 * and 90° S. So every column and row is 0 or more, and a tile's document key ({@link #key}) has no
 * sign in it. Coordinates are WGS84 longitude and latitude, or easting and northing, x before y.
 *
 * <p><b>EPSG:3857</b> (M11, the brief's function 47) follows the Web Mercator zoom levels, so its
 * tiles line up with the servers' own tile caches: a pixel at {@code level} is {@link
 * WebMercator#pixelMetres} of the projection, for both tile sizes; columns and rows count from the
 * projection's top left corner (x = −πR, y = +πR), rows downwards, the usual XYZ numbers. The
 * settings' grid has no level ({@link #NO_LEVEL}); {@link #at} gives a planned round's, the level
 * whose ground size per pixel at its latitude is nearest {@code metresPerPixel}.
 *
 * @param level the Web Mercator zoom level in EPSG:3857, else {@link #NO_LEVEL}
 */
public record WmsGrid(ImagerySet.Crs crs, int tilePixels, double metresPerPixel, int level) {

  /** No zoom level: EPSG:4326 and EPSG:3006, and EPSG:3857 before a round chooses one. */
  public static final int NO_LEVEL = -1;

  /** A grid of EPSG:4326 or EPSG:3006, or EPSG:3857's before a round chooses its level. */
  public WmsGrid(ImagerySet.Crs crs, int tilePixels, double metresPerPixel) {
    this(crs, tilePixels, metresPerPixel, NO_LEVEL);
  }

  /** Whether it is EPSG:3857's. */
  public boolean webMercator() {
    return crs == ImagerySet.Crs.EPSG_3857;
  }

  /**
   * The grid of a round planned at a latitude (function 47): in EPSG:3857 at the level nearest
   * {@code metresPerPixel} there, chosen once a round so that a round never mixes levels; else this grid.
   */
  public WmsGrid at(double latDeg) {
    return webMercator() ? new WmsGrid(crs, tilePixels, metresPerPixel, WebMercator.level(metresPerPixel, latDeg)) : this;
  }

  /** The columns, and the rows, there are: EPSG:3857's 2^level × 256 / tile pixels; the others unbounded. */
  public int count() {
    return webMercator() ? (int) Math.max(1, (1L << level) * 256 / tilePixels) : Integer.MAX_VALUE;
  }

  /** The prefix of every tile's document key: the owner's folder {@code wms_tile_cache} (2026-11-17), with the keys' {@code -}. */
  public static final String PREFIX = "wms-tile-cache.";

  /** Metres of latitude per degree, for EPSG:4326's tile size. */
  public static final double METRES_PER_DEGREE = 111_320;

  /** One tile of the grid: its column, row, key, extent (its {@code file} is the key) and the grid it is of. */
  public record Tile(int column, int row, String key, ImagerySet.TileSpec spec, WmsGrid grid) {}

  /** A tile's side in the CRS's units: metres in EPSG:3006 and EPSG:3857, degrees in EPSG:4326. */
  public double size() {
    if (webMercator()) {
      return tilePixels * WebMercator.pixelMetres(requireLevel());
    }
    double metres = tilePixels * metresPerPixel;
    return crs == ImagerySet.Crs.EPSG_3006 ? metres : metres / METRES_PER_DEGREE;
  }

  private int requireLevel() {
    if (level == NO_LEVEL) {
      throw new IllegalStateException("EPSG:3857's grid has no level before a round chooses one");
    }
    return level;
  }

  private double originX() {
    return switch (crs) {
      case EPSG_3006 -> 0;
      case EPSG_4326 -> -180;
      case EPSG_3857 -> -Math.PI * WebMercator.R;
    };
  }

  private double originY() {
    return switch (crs) {
      case EPSG_3006 -> 0;
      case EPSG_4326 -> -90;
      case EPSG_3857 -> Math.PI * WebMercator.R; // the top: rows count downwards
    };
  }

  /** The CRS coordinates {@code {x, y}} of a longitude and latitude. */
  public void project(double lonDeg, double latDeg, double[] out) {
    crs.project(lonDeg, latDeg, out);
  }

  /** The longitude and latitude {@code {lon, lat}} of CRS coordinates. */
  public void unproject(double x, double y, double[] out) {
    crs.unproject(x, y, out);
  }

  /** The column of a CRS x. */
  public int column(double x) {
    return (int) Math.floor((x - originX()) / size());
  }

  /** The row of a CRS y: in EPSG:3857 counted downwards from the top. */
  public int row(double y) {
    return (int) Math.floor((webMercator() ? originY() - y : y - originY()) / size());
  }

  /** The tile at a column and row; both must be 0 or more (and in EPSG:3857 below {@link #count}). */
  public Tile tile(int column, int row) {
    if (column < 0 || row < 0 || column >= count() || row >= count()) {
      throw new IllegalArgumentException("outside the grid: " + column + ", " + row);
    }
    double s = size();
    String key = key(column, row);
    double minX = originX() + column * s;
    double minY = webMercator() ? originY() - (row + 1) * s : originY() + row * s;
    ImagerySet.TileSpec spec = new ImagerySet.TileSpec(key, minX, minY, minX + s, minY + s, tilePixels, tilePixels);
    return new Tile(column, row, key, spec, this);
  }

  /**
   * A tile's key: {@code wms-tile-cache.<crs number>-<metres per pixel>-<column>-<row>}, e.g. {@code
   * wms-tile-cache.3006-1.0-1234-5678} (section 10.5 point 17); in EPSG:3857 the level in place of the
   * metres per pixel, {@code wms-tile-cache.3857-z16-35917-18124}.
   */
  public String key(int column, int row) {
    return PREFIX + crs.code() + "-" + scale() + "-" + column + "-" + row;
  }

  /** The key's scale: the metres per pixel, or EPSG:3857's {@code z<level>}. */
  private String scale() {
    return webMercator() ? "z" + requireLevel() : String.valueOf(metresPerPixel);
  }

  /** The grid tiles a block document holds along each axis (brief section 11 function 32). */
  public static final int BLOCK = 4;

  /**
   * The document key of the block that holds a tile: {@code wms-tile-cache.<crs number>-<metres per
   * pixel>-<tile pixels>-b<block x>-<block y>}, e.g. {@code wms-tile-cache.3006-1.0-256-b308-1419}
   * (owner, 2026-11-24): the brief's key with the tile size, and a {@code b} so that no block shares a
   * key with a one-tile document of 1.9.0. Columns and rows are 0 or more, so the division rounds down.
   */
  public String blockKey(int column, int row) {
    return blockKey(crs.code(), scale(), tilePixels, column, row);
  }

  /**
   * {@link #blockKey(int, int)} from a block document's own header: {@code scale} is the metres per
   * pixel ({@code 1.0}), or in EPSG:3857 the level ({@code z16}; function 47's
   * {@code wms-tile-cache.3857-z16-256-b8979-4531}).
   */
  public static String blockKey(int crsCode, String scale, int tilePixels, int column, int row) {
    return PREFIX + crsCode + "-" + scale + "-" + tilePixels + "-b" + column / BLOCK + "-" + row / BLOCK;
  }

  /** Whether a key is a block's: a one-tile document of 1.9.0 has no {@code -b}. */
  public static boolean isBlockKey(String key) {
    return key.startsWith(PREFIX) && key.contains("-b");
  }

  /**
   * The WMS 1.3.0 GetMap request of a tile, in the CRS's axis order of 1.3.0: EPSG:4326 latitude,
   * longitude and EPSG:3006 northing, easting (y first), EPSG:3857 easting, northing (x first;
   * function 47).
   *
   * @param url the server's address without parameters (the admin's; never from a pose or a request)
   */
  public URI getMap(String url, String layer, String format, Tile tile) {
    ImagerySet.TileSpec s = tile.spec();
    String bbox = webMercator() ? text(s.minX()) + "," + text(s.minY()) + "," + text(s.maxX()) + "," + text(s.maxY())
        : text(s.minY()) + "," + text(s.minX()) + "," + text(s.maxY()) + "," + text(s.maxX());
    return URI.create(url + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=" + encode(layer) + "&STYLES=&CRS=" + crs.text() + "&BBOX=" + bbox
        + "&WIDTH=" + tilePixels + "&HEIGHT=" + tilePixels + "&FORMAT=" + encode(format));
  }

  private static String text(double v) {
    return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
  }

  private static String encode(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
