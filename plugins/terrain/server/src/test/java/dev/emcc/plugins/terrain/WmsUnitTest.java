package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The WMS source's parts that need no server (the brief's function 14, criteria 27 to 29): the tile grid and its
 * request in both WMS versions and both CRSs, the BIL32 decoder and the capabilities, at points where latitude
 * differs from longitude (ADR-0007).
 */
class WmsUnitTest {

  // ---------------------------------------------------------------- the grid and the request (criterion 28)

  /** The tile holding 17.3 E, 62.4 N at the 10 m level of EPSG:4326. */
  private static WmsGrid.Tile tileAt(WmsGrid.Crs crs, double lon, double lat, int metres) {
    List<WmsGrid.Tile> tiles = WmsGrid.tilesFor(crs, metres, lon, lat, lon, lat, WmsFixtures.bounds(crs), 100);
    // the tiles that hold the posts round the point: the one holding the post at or before it is the one whose box holds the point
    for (WmsGrid.Tile t : tiles) {
      double[] b = t.box();
      double[] xy = crs.project(lon, lat);
      if (xy[0] >= b[0] && xy[0] < b[2] && xy[1] >= b[1] && xy[1] < b[3]) {
        return t;
      }
    }
    throw new AssertionError("no tile holds " + lon + ", " + lat);
  }

  @Test
  void aTilesKeyNamesTheCrsTheSpacingAndItsPlaceOnTheGrid() {
    WmsGrid.Tile t = tileAt(WmsGrid.Crs.EPSG_4326, 17.3, 62.4, 10);
    assertThat(t.key()).isEqualTo("wms-heights.4326-10-" + t.column() + "-" + t.row());
    // 256 posts of 10 m of latitude are 0.0229972... degrees: the column of 17.3 E counted from 180 W
    assertThat(t.column()).isEqualTo((int) Math.floor((17.3 + 180) / (256 * 10 / WmsGrid.METRES_PER_DEGREE)));
    assertThat(t.row()).isEqualTo((int) Math.floor((62.4 + 90) / (256 * 10 / WmsGrid.METRES_PER_DEGREE)));
    assertThat(t.key()).hasSizeLessThan(129).matches("[a-z0-9.-]+");
  }

  @Test
  void theBboxOfEpsg4326Version130ListsLatitudeFirstAndIsWidenedByHalfAPost() {
    WmsGrid.Tile t = tileAt(WmsGrid.Crs.EPSG_4326, 17.3, 62.4, 10);
    String[] v130 = t.bbox("1.3.0").split(",");
    String[] v111 = t.bbox("1.1.1").split(",");
    double s = 10 / WmsGrid.METRES_PER_DEGREE;
    // 1.3.0: minLat, minLon, maxLat, maxLon (latitude differs from longitude, so a swap would show)
    assertThat(Double.parseDouble(v130[0])).isBetween(62.3, 62.5);
    assertThat(Double.parseDouble(v130[1])).isBetween(17.2, 17.4);
    // 1.1.1: minLon, minLat, maxLon, maxLat
    assertThat(Double.parseDouble(v111[0])).isEqualTo(Double.parseDouble(v130[1]));
    assertThat(Double.parseDouble(v111[1])).isEqualTo(Double.parseDouble(v130[0]));
    assertThat(Double.parseDouble(v111[2])).isEqualTo(Double.parseDouble(v130[3]));
    assertThat(Double.parseDouble(v111[3])).isEqualTo(Double.parseDouble(v130[2]));
    // 256 pixels of s, the first pixel's centre on the tile's first post: the box starts half a post before it
    assertThat(Double.parseDouble(v111[2]) - Double.parseDouble(v111[0])).isCloseTo(256 * s, within(1e-8));
    double firstPostLon = -180 + (double) t.column() * 256 * s;
    assertThat(Double.parseDouble(v111[0])).isCloseTo(firstPostLon - s / 2, within(1e-8));
    double firstPostLat = -90 + (double) t.row() * 256 * s;
    assertThat(Double.parseDouble(v111[1])).isCloseTo(firstPostLat - s / 2, within(1e-8));
  }

  @Test
  void theBboxOfEpsg3006Version130ListsNorthingFirstAndVersion111EastingFirst() {
    WmsGrid.Tile t = tileAt(WmsGrid.Crs.EPSG_3006, 17.3, 62.4, 10);
    String[] v130 = t.bbox("1.3.0").split(",");
    String[] v111 = t.bbox("1.1.1").split(",");
    // Sundsvall: easting about 6.1e5 to 6.2e5, northing about 6.92e6
    assertThat(Double.parseDouble(v130[0])).isBetween(6_900_000.0, 6_950_000.0);
    assertThat(Double.parseDouble(v130[1])).isBetween(500_000.0, 700_000.0);
    assertThat(Double.parseDouble(v111[0])).isEqualTo(Double.parseDouble(v130[1]));
    assertThat(Double.parseDouble(v111[1])).isEqualTo(Double.parseDouble(v130[0]));
    assertThat(Double.parseDouble(v111[2]) - Double.parseDouble(v111[0])).isCloseTo(2560.0, within(1e-6));
    assertThat(Double.parseDouble(v111[3]) - Double.parseDouble(v111[1])).isCloseTo(2560.0, within(1e-6));
    // posts are on a lattice of 10 m counted from 0: the box starts 5 m before a post
    assertThat((Double.parseDouble(v111[0]) + 5) % 10).isCloseTo(0, within(1e-6));
  }

  @Test
  void aTilesGeoreferenceHasEachPixelsCentreOnAPostOfTheLattice() {
    for (WmsGrid.Crs crs : WmsGrid.Crs.values()) {
      WmsGrid.Tile t = tileAt(crs, 17.3, 62.4, 10);
      // pixel (0, 0)'s centre is the tile's north-west post, pixel (255, 255)'s the south-east one
      double s = t.spacing();
      double[] nw = crs.unproject(t.firstX(), t.firstY() + 255 * s);
      double[] se = crs.unproject(t.firstX() + 255 * s, t.firstY());
      var g = t.georeference();
      assertThat(g.toWgs84(0.5, 0.5).longitude()).as(crs.code).isCloseTo(nw[0], within(1e-9));
      assertThat(g.toWgs84(0.5, 0.5).latitude()).isCloseTo(nw[1], within(1e-9));
      assertThat(g.toWgs84(255.5, 255.5).longitude()).isCloseTo(se[0], within(1e-9));
      assertThat(g.toWgs84(255.5, 255.5).latitude()).isCloseTo(se[1], within(1e-9));
    }
  }

  @Test
  void theTilesOfABoxAreThoseHoldingTheBilinearPostsAndOverlappingTheLayer() {
    double[] bounds = WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326);
    List<WmsGrid.Tile> some = WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 10, 17.30, 62.40, 17.32, 62.41, bounds, 100);
    assertThat(some).isNotEmpty().hasSizeLessThan(10);
    // a box wholly outside the layer asks for none
    assertThat(WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 10, 20.0, 50.0, 20.1, 50.1, bounds, 100)).isEmpty();
    // more than the limit: null
    assertThat(WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 10, WmsFixtures.WEST, WmsFixtures.SOUTH, WmsFixtures.EAST, WmsFixtures.NORTH, bounds, 5)).isNull();
    // every tile of the box overlaps the layer's bounds
    for (WmsGrid.Tile t : some) {
      double[] b = t.box();
      assertThat(b[2]).isGreaterThanOrEqualTo(bounds[0]);
      assertThat(b[0]).isLessThanOrEqualTo(bounds[2]);
    }
  }

  @Test
  void theLevelsStartAtTheFinestSpacingAndDoubleUpToAThousandMetres() {
    WmsSettings s = WmsSettings.read(JsonObject.builder().put("wms", JsonObject.builder().put("metresPerPost", JsonNumber.of(10)).build()).build());
    assertThat(s.levels()).containsExactly(10, 20, 40, 80, 160, 320, 640);
    WmsSettings coarse = WmsSettings.read(JsonObject.builder().put("wms", JsonObject.builder().put("metresPerPost", JsonNumber.of(900)).build()).build());
    assertThat(coarse.levels()).containsExactly(900);
  }

  // ---------------------------------------------------------------- decoding (criterion 29)

  private static Bytes floats(boolean big, float... values) {
    ByteBuffer b = ByteBuffer.allocate(WmsGrid.TILE_BYTES).order(big ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < WmsGrid.POSTS * WmsGrid.POSTS; i++) {
      b.putFloat(i < values.length ? values[i] : 5f);
    }
    return Bytes.of(b.array());
  }

  private static float[] decoded(BilTile.Decoded d) {
    ByteBuffer b = ByteBuffer.wrap(d.heights().toArray()).order(ByteOrder.LITTLE_ENDIAN);
    float[] out = new float[WmsGrid.POSTS * WmsGrid.POSTS];
    for (int i = 0; i < out.length; i++) {
      out[i] = b.getFloat();
    }
    return out;
  }

  @Test
  void anAnswerOfKnownHeightsDecodesInBothByteOrders() {
    for (boolean big : new boolean[] {true, false}) {
      BilTile.Result r = BilTile.decode(floats(big, 136.5f, 0f, 8_000f, -499f), "image/bil", big, -9999);
      assertThat(r).isInstanceOf(BilTile.Decoded.class);
      float[] h = decoded((BilTile.Decoded) r);
      assertThat(h[0]).isEqualTo(136.5f);
      assertThat(h[1]).isZero();
      assertThat(h[2]).isEqualTo(8_000f);
      assertThat(h[3]).isEqualTo(-499f);
      assertThat(((BilTile.Decoded) r).outOfRange()).isZero();
    }
  }

  @Test
  void aTileOfAnotherLengthAndAServiceExceptionAreFailuresWithTheirReasons() {
    byte[] short262140 = new byte[WmsGrid.TILE_BYTES - 4];
    BilTile.Result shortOne = BilTile.decode(Bytes.of(short262140), "image/bil", true, -9999);
    assertThat(shortOne).isInstanceOf(BilTile.Failed.class);
    assertThat(((BilTile.Failed) shortOne).reason()).contains("262140 bytes", "262144");
    String xml = "<?xml version=\"1.0\"?><ServiceExceptionReport version=\"1.3.0\"><ServiceException code=\"InvalidParameterValue\">Width 513 and height 513 are over the 512 x 512 limit</ServiceException></ServiceExceptionReport>";
    BilTile.Result exception = BilTile.decode(Bytes.utf8(xml), "text/xml", true, -9999);
    assertThat(exception).isInstanceOf(BilTile.Failed.class);
    assertThat(((BilTile.Failed) exception).reason()).startsWith("service exception: ").contains("512 x 512 limit");
    // the exception text is at most 200 characters
    String longText = "<ServiceExceptionReport><ServiceException>" + "x".repeat(900) + "</ServiceException></ServiceExceptionReport>";
    assertThat(((BilTile.Failed) BilTile.decode(Bytes.utf8(longText), "application/vnd.ogc.se_xml", true, -9999)).reason()).hasSizeLessThan(230);
  }

  @Test
  void aBinaryTileWhoseFirstByteIsTheLessThanSignIsNotMistakenForXml() {
    byte[] bytes = new byte[WmsGrid.TILE_BYTES];
    ByteBuffer b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < WmsGrid.POSTS * WmsGrid.POSTS; i++) {
      b.putFloat(77f);
    }
    bytes[0] = '<'; // the low byte of the first post: 77.0 with the low mantissa bits changed, still a height
    BilTile.Result r = BilTile.decode(Bytes.of(bytes), "image/bil", false, -9999);
    assertThat(r).isInstanceOf(BilTile.Decoded.class);
  }

  @Test
  void noDataNanThe32768AndHeightsOutsideTheRangeAreNoDataAndTheLastAreCounted() {
    BilTile.Decoded d = (BilTile.Decoded) BilTile.decode(floats(false, -9999f, Float.NaN, 32_768f, -32_768f, 40_000f, -600f, 9_500f, 12f), "image/bil", false, -9999);
    float[] h = decoded(d);
    for (int i = 0; i < 7; i++) {
      assertThat(h[i]).as("post " + i).isNaN();
    }
    assertThat(h[7]).isEqualTo(12f);
    assertThat(d.outOfRange()).as("only -600 and 9500 are counted as outside -500 to 9000").isEqualTo(2);
    assertThat(d.checkByteOrder()).isFalse();
    assertThat(d.valid()).isEqualTo(WmsGrid.POSTS * WmsGrid.POSTS - 7);
  }

  @Test
  void aTileInTheWrongByteOrderSaysToCheckTheByteOrder() {
    Bytes bigEndian = WmsFixtures.bil(tileAt(WmsGrid.Crs.EPSG_4326, 17.3, 62.4, 10), true);
    BilTile.Decoded wrong = (BilTile.Decoded) BilTile.decode(bigEndian, "image/bil", false, -9999);
    assertThat(wrong.checkByteOrder()).as("more than half the posts are nonsense").isTrue();
    BilTile.Decoded right = (BilTile.Decoded) BilTile.decode(bigEndian, "image/bil", true, -9999);
    assertThat(right.checkByteOrder()).isFalse();
    assertThat(right.outOfRange()).isZero();
  }

  @Test
  void theTilesHeightsAreReadAtPointsBetweenPostsWithLatitudeNotEqualToLongitudeInBothCrs() {
    for (WmsGrid.Crs crs : WmsGrid.Crs.values()) {
      double lon = 17.3004;
      double lat = 62.4009;
      WmsGrid.Tile centre = tileAt(crs, lon, lat, 10);
      List<GeoTiffResult.Raster> rasters = new ArrayList<>();
      for (WmsGrid.Tile t : WmsGrid.tilesFor(crs, 10, lon - 0.001, lat - 0.001, lon + 0.001, lat + 0.001, WmsFixtures.bounds(crs), 50)) {
        rasters.add(((BilTile.Decoded) BilTile.decode(WmsFixtures.bil(t, false), "image/bil", false, -9999)).raster(t));
      }
      assertThat(rasters).isNotEmpty();
      assertThat(centre).isNotNull();
      WindowField field = new WindowField(rasters);
      for (double[] p : new double[][] {{lon, lat}, {17.2999, 62.4003}, {17.3012, 62.3998}}) {
        assertThat(field.height(p[0], p[1])).as(crs.code + " at " + p[0] + ", " + p[1]).isCloseTo(WmsFixtures.ground(p[0], p[1]), within(0.02));
      }
    }
  }

  // ---------------------------------------------------------------- the kept entry

  @Test
  void aKeptTileKnowsItsHostLayerByteOrderAndNoDataAndIsUsedOnlyUnderTheSame() {
    WmsSettings s = WmsSettings.read(JsonObject.builder().put("wms", JsonObject.builder()
        .put("enabled", JsonBoolean.TRUE).put("url", JsonString.of("http://Wms.Test:8080/ows")).put("layer", JsonString.of("a:b")).put("byteOrder", JsonString.of("little")).build()).build());
    assertThat(s.host()).isEqualTo("wms.test:8080");
    Bytes body = Bytes.of(new byte[WmsGrid.TILE_BYTES]);
    WmsKept.Entry e = WmsKept.decode(WmsKept.encode(s, body));
    assertThat(e).isNotNull();
    assertThat(e.matches(s)).isTrue();
    assertThat(e.body()).isEqualTo(body);
    WmsSettings otherLayer = WmsSettings.read(JsonObject.builder().put("wms", JsonObject.builder()
        .put("url", JsonString.of("http://wms.test:8080/ows")).put("layer", JsonString.of("c:d")).put("byteOrder", JsonString.of("little")).build()).build());
    assertThat(e.matches(otherLayer)).isFalse();
    WmsSettings otherOrder = WmsSettings.read(JsonObject.builder().put("wms", JsonObject.builder()
        .put("url", JsonString.of("http://wms.test:8080/ows")).put("layer", JsonString.of("a:b")).put("byteOrder", JsonString.of("big")).build()).build());
    assertThat(e.matches(otherOrder)).isFalse();
    assertThat(WmsKept.decode(Bytes.of(new byte[100]))).isNull();
  }

  @Test
  void theSettingsAreReadWithTheirLimitsAndDefaults() {
    WmsSettings d = WmsSettings.defaults();
    assertThat(d.enabled()).isFalse();
    assertThat(d.crsCodes()).containsExactly("EPSG:4326", "EPSG:3006");
    assertThat(d.version()).isEqualTo("1.3.0");
    assertThat(d.metresPerPost()).isEqualTo(10);
    assertThat(d.requestsAtOnce()).isEqualTo(4);
    assertThat(d.timeoutSeconds()).isEqualTo(8);
    assertThat(d.cacheMegabytes()).isEqualTo(512);
    assertThat(d.bigEndian()).isTrue();
    JsonObject wild = JsonObject.builder().put("wms", JsonObject.builder()
        .put("url", JsonString.of("ftp://x")).put("metresPerPost", JsonNumber.of(5000)).put("requestsAtOnce", JsonNumber.of(99)).put("cacheMegabytes", JsonNumber.of(1))
        .put("crsCodes", new JsonArray(List.of(JsonString.of("EPSG:3006"), JsonString.of("EPSG:3006"), JsonString.of("junk")))).build()).build();
    WmsSettings w = WmsSettings.read(wild);
    assertThat(w.url()).isEmpty();
    assertThat(w.metresPerPost()).isEqualTo(1000);
    assertThat(w.requestsAtOnce()).isEqualTo(8);
    assertThat(w.cacheMegabytes()).isEqualTo(10);
    assertThat(w.crsCodes()).containsExactly("EPSG:3006");
  }

  @Test
  void aWmsLevelOfTheSameSpacingAsALocalFileComesAfterIt() {
    HeightField local = (lon, lat) -> 111;
    HeightField remote = (lon, lat) -> 222;
    LayeredField both = new LayeredField(List.of(new LayeredField.Layer(remote, 30, null, true), new LayeredField.Layer(local, 30, null, false)), 30);
    assertThat(both.height(17.3, 62.4)).as("a tie: the local file first").isEqualTo(111);
    LayeredField finer = new LayeredField(List.of(new LayeredField.Layer(remote, 10, null, true), new LayeredField.Layer(local, 30, null, false)), 10);
    assertThat(finer.height(17.3, 62.4)).as("a finer WMS wins").isEqualTo(222);
  }
}
