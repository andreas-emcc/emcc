package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.testkit.FakePluginContext;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What the tests of function 14 need of a WMS: a ground whose height is known at any longitude and latitude, the
 * BIL32 tiles of it (the posts' heights, in either byte order), capabilities documents in both WMS versions and a
 * scripted server. The ground is linear in longitude and latitude, which bilinear heights reproduce, so a
 * test can compare the plugin's heights with this formula at points where the latitude differs from the longitude
 * (ADR-0007).
 */
final class WmsFixtures {

  static final String URL = "http://wms.test/ows";
  static final String LAYER = "emc2:terrain";

  /** The layer covers 17.0 to 17.5 E and 62.2 to 62.6 N. */
  static final double WEST = 17.0;
  static final double SOUTH = 62.2;
  static final double EAST = 17.5;
  static final double NORTH = 62.6;

  private WmsFixtures() {}

  /** The ground's height in metres: 100 at the layer's south-west corner, rising 400 m per degree of longitude and 300 m per degree of latitude. */
  static double ground(double lon, double lat) {
    return 100 + 400 * (lon - WEST) + 300 * (lat - SOUTH);
  }

  /** The 262 144 bytes a server answers for a tile: each post's height from {@link #ground}, row 0 north. */
  static Bytes bil(WmsGrid.Tile tile, boolean big) {
    return bil(tile, big, WmsFixtures::ground);
  }

  interface Ground {
    double at(double lon, double lat);
  }

  static Bytes bil(WmsGrid.Tile tile, boolean big, Ground ground) {
    ByteBuffer out = ByteBuffer.allocate(WmsGrid.TILE_BYTES).order(big ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
    double s = tile.spacing();
    for (int r = 0; r < WmsGrid.POSTS; r++) {
      for (int c = 0; c < WmsGrid.POSTS; c++) {
        double x = tile.crs().originX + ((long) tile.column() * WmsGrid.POSTS + c) * s;
        double y = tile.crs().originY + ((long) tile.row() * WmsGrid.POSTS + (WmsGrid.POSTS - 1 - r)) * s;
        double[] lonLat = tile.crs().unproject(x, y);
        out.putFloat((float) ground.at(lonLat[0], lonLat[1]));
      }
    }
    return Bytes.of(out.array());
  }

  /** The layer's bounds as the planning has them, in the CRS. */
  static double[] bounds(WmsGrid.Crs crs) {
    return WmsGrid.crsBoxOf(crs, WEST, SOUTH, EAST, NORTH);
  }

  /** All the tiles of a level that overlap the layer. */
  static List<WmsGrid.Tile> allTiles(WmsGrid.Crs crs, int metres) {
    return WmsGrid.tilesFor(crs, metres, WEST, SOUTH, EAST, NORTH, bounds(crs), 100_000);
  }

  /** The capabilities answered at once. */
  static void script(FakePluginContext ctx, String version, String capabilities) {
    ctx.upstream().respond(URL + "?SERVICE=WMS&VERSION=" + version + "&REQUEST=GetCapabilities", 200, Headers.of("Content-Type", "text/xml"), Bytes.utf8(capabilities));
  }

  /**
   * The tiles of the given levels that hold the posts within {@code span} degrees of a point, answered with {@link #bil} after {@code delay}
   * (zero: at once).
   */
  static List<WmsGrid.Tile> serve(FakePluginContext ctx, WmsSettings settings, boolean big, WmsGrid.Crs crs, double lon, double lat, double span, java.time.Duration delay, int... levels) {
    List<WmsGrid.Tile> served = new ArrayList<>();
    for (int level : levels) {
      for (WmsGrid.Tile tile : WmsGrid.tilesFor(crs, level, lon - span, lat - span, lon + span, lat + span, bounds(crs), 10_000)) {
        ctx.upstream().respondAfter(delay, tileUrl(settings, tile), 200, Headers.of("Content-Type", "image/bil"), bil(tile, big));
        served.add(tile);
      }
    }
    return served;
  }

  /** The GetMap URL of a tile as the plugin asks for it (criterion 28 checks the text itself). */
  static String tileUrl(WmsSettings s, WmsGrid.Tile tile) {
    boolean v130 = s.version().equals("1.3.0");
    return s.url() + "?SERVICE=WMS&VERSION=" + s.version() + "&REQUEST=GetMap&LAYERS=" + s.layer() + "&STYLES=&FORMAT=application/bil32&WIDTH=256&HEIGHT=256&"
        + (v130 ? "CRS=" : "SRS=") + tile.crs().code + "&BBOX=" + tile.bbox(s.version());
  }

  /** A capabilities document: the layer under a parent that lists the CRSs (so that the layer inherits them), in the version's form. */
  static String capabilities(String version, List<String> crsCodes, List<String> formats, String layer) {
    return capabilities(version, crsCodes, formats, layer, true);
  }

  static String capabilities(String version, List<String> crsCodes, List<String> formats, String layer, boolean inherit) {
    boolean v130 = version.equals("1.3.0");
    StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    if (!v130) {
      x.append("<!DOCTYPE WMT_MS_Capabilities SYSTEM \"http://schemas.opengis.net/wms/1.1.1/WMS_MS_Capabilities.dtd\">\n");
    }
    x.append(v130 ? "<WMS_Capabilities version=\"1.3.0\" xmlns=\"http://www.opengis.net/wms\">\n" : "<WMT_MS_Capabilities version=\"1.1.1\">\n");
    x.append("<Service><Name>WMS</Name><Title>test</Title></Service>\n<Capability>\n<Request><GetMap>");
    for (String f : formats) {
      x.append("<Format>").append(f).append("</Format>");
    }
    x.append("</GetMap></Request>\n<Layer><Title>root</Title>\n");
    String own = crsList(v130, crsCodes);
    if (inherit) {
      x.append(own);
      x.append(geographic(v130));
      for (String code : crsCodes) {
        x.append(boundingBox(v130, code));
      }
    }
    x.append("<Layer queryable=\"1\"><Name>").append(layer).append("</Name><Title>Terrain</Title>\n");
    if (!inherit) {
      x.append(own);
      x.append(geographic(v130));
      for (String code : crsCodes) {
        x.append(boundingBox(v130, code));
      }
    }
    x.append("</Layer>\n</Layer>\n</Capability>\n").append(v130 ? "</WMS_Capabilities>\n" : "</WMT_MS_Capabilities>\n");
    return x.toString();
  }

  private static String crsList(boolean v130, List<String> codes) {
    StringBuilder x = new StringBuilder();
    for (String code : codes) {
      x.append(v130 ? "<CRS>" : "<SRS>").append(code).append(v130 ? "</CRS>" : "</SRS>").append('\n');
    }
    return x.toString();
  }

  private static String geographic(boolean v130) {
    return v130
        ? "<EX_GeographicBoundingBox><westBoundLongitude>" + WEST + "</westBoundLongitude><eastBoundLongitude>" + EAST + "</eastBoundLongitude><southBoundLatitude>" + SOUTH
            + "</southBoundLatitude><northBoundLatitude>" + NORTH + "</northBoundLatitude></EX_GeographicBoundingBox>\n"
        : "<LatLonBoundingBox minx=\"" + WEST + "\" miny=\"" + SOUTH + "\" maxx=\"" + EAST + "\" maxy=\"" + NORTH + "\"/>\n";
  }

  /** A BoundingBox in the CRS's own axis order of the version. */
  private static String boundingBox(boolean v130, String code) {
    WmsGrid.Crs crs = WmsGrid.Crs.of(code);
    if (crs == null) {
      return "";
    }
    double[] b = WmsGrid.crsBoxOf(crs, WEST, SOUTH, EAST, NORTH);
    String attribute = v130 ? "CRS" : "SRS";
    // 1.3.0 lists latitude and northing first for these two CRSs
    return String.format(Locale.ROOT, "<BoundingBox %s=\"%s\" minx=\"%s\" miny=\"%s\" maxx=\"%s\" maxy=\"%s\"/>\n", attribute, code,
        number(v130 ? b[1] : b[0]), number(v130 ? b[0] : b[1]), number(v130 ? b[3] : b[2]), number(v130 ? b[2] : b[3]));
  }

  private static String number(double v) {
    return WmsGrid.number(v);
  }

  /** Several tile answers' heights as a list, for tests that compare many posts. */
  static List<Double> heightsOf(Bytes tileBytes, boolean big) {
    ByteBuffer in = ByteBuffer.wrap(tileBytes.toArray()).order(big ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
    List<Double> out = new ArrayList<>();
    while (in.hasRemaining()) {
      out.add((double) in.getFloat());
    }
    return out;
  }
}
