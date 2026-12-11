package dev.emcc.plugins.fmv.out.wms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.sdk.document.Documents;
import java.net.URI;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * The WMS tiles' grid (brief section 10.5 point 17): the documents' keys, the tile sizes, and the
 * GetMap request's axis order in WMS 1.3.0 (owner, 2026-11-17), with a point whose latitude is not
 * its longitude (CLAUDE.md section 4).
 */
class WmsGridTest {

  private static final double LON = 17.3;
  private static final double LAT = 62.4;

  @Test
  void aTilesKeyIsTheBriefsAndPassesTheDocumentsRule() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1.0);
    assertThat(grid.key(1234, 5678)).isEqualTo("wms-tile-cache.3006-1.0-1234-5678");
    assertThat(Documents.checkKey(grid.key(1234, 5678))).startsWith(WmsGrid.PREFIX);
    WmsGrid degrees = new WmsGrid(ImagerySet.Crs.EPSG_4326, 512, 0.25);
    double[] xy = new double[2];
    degrees.project(LON, LAT, xy);
    String key = degrees.tile(degrees.column(xy[0]), degrees.row(xy[1])).key();
    assertThat(key).startsWith("wms-tile-cache.4326-0.25-").doesNotContain("--");
    assertThat(Documents.checkKey(key)).hasSizeLessThanOrEqualTo(128);
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10).key(0, 0)).isEqualTo("wms-tile-cache.3006-10.0-0-0");
  }

  @Test
  void aTileIsTilePixelsTimesMetresPerPixelAndHoldsItsPoint() {
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 2.5).size()).isEqualTo(640);
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_4326, 512, 1).size()).isCloseTo(512 / 111_320.0, within(1e-15));
    for (WmsGrid grid : new WmsGrid[] {new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1), new WmsGrid(ImagerySet.Crs.EPSG_4326, 256, 1)}) {
      double[] xy = new double[2];
      grid.project(LON, LAT, xy);
      ImagerySet.TileSpec s = grid.tile(grid.column(xy[0]), grid.row(xy[1])).spec();
      assertThat(xy[0]).isBetween(s.minX(), s.maxX());
      assertThat(xy[1]).isBetween(s.minY(), s.maxY());
      assertThat(s.width()).isEqualTo(256);
      assertThat(grid.column(xy[0])).isPositive();
      assertThat(grid.row(xy[1])).isPositive();
    }
  }

  @Test
  void sweref99TmGoesThereAndBack() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1);
    double[] xy = new double[2];
    double[] back = new double[2];
    grid.project(LON, LAT, xy);
    assertThat(xy[0]).isBetween(500_000.0, 700_000.0); // east of 15° E
    assertThat(xy[1]).isBetween(6_900_000.0, 7_000_000.0);
    grid.unproject(xy[0], xy[1], back);
    assertThat(back[0]).isCloseTo(LON, within(1e-8));
    assertThat(back[1]).isCloseTo(LAT, within(1e-8));
  }

  @Test
  void criterion33GetMapIsWms130WithYFirstInTheBboxForBothCrss() {
    WmsGrid degrees = new WmsGrid(ImagerySet.Crs.EPSG_4326, 256, 1);
    double[] xy = new double[2];
    degrees.project(LON, LAT, xy);
    URI uri = degrees.getMap("https://wms.example/ows", "ortho:2020 colour", "image/jpeg", degrees.tile(degrees.column(xy[0]), degrees.row(xy[1])));
    String q = uri.getRawQuery();
    assertThat(uri.getHost()).isEqualTo("wms.example");
    assertThat(q).contains("SERVICE=WMS", "VERSION=1.3.0", "REQUEST=GetMap", "LAYERS=ortho%3A2020%20colour", "STYLES=", "CRS=EPSG:4326",
        "WIDTH=256", "HEIGHT=256", "FORMAT=image%2Fjpeg");
    double[] b = bbox(q);
    // EPSG:4326 in 1.3.0: latitude first
    assertThat(b[0]).isCloseTo(LAT, within(0.01));
    assertThat(b[1]).isCloseTo(LON, within(0.01));
    assertThat(b[0]).isLessThan(b[2]);
    assertThat(b[1]).isLessThan(b[3]);
    assertThat(LAT).isBetween(b[0], b[2]);
    assertThat(LON).isBetween(b[1], b[3]);

    WmsGrid metres = new WmsGrid(ImagerySet.Crs.EPSG_3006, 512, 0.5);
    metres.project(LON, LAT, xy);
    double[] m = bbox(metres.getMap("http://localhost:8080/geoserver/wms", "ortho", "image/png", metres.tile(metres.column(xy[0]), metres.row(xy[1]))).getRawQuery());
    // EPSG:3006 in 1.3.0: northing first
    assertThat(m[0]).isBetween(6_900_000.0, 7_000_000.0);
    assertThat(m[1]).isBetween(500_000.0, 700_000.0);
    assertThat(m[2] - m[0]).isEqualTo(256.0);
    assertThat(m[3] - m[1]).isEqualTo(256.0);
    assertThat(xy[1]).isBetween(m[0], m[2]);
    assertThat(xy[0]).isBetween(m[1], m[3]);
  }

  @Test
  void criterion49ABlocksKeyIsTheOwnersFourByFourTilesAndNeverAOneTileKey() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1.0);
    assertThat(grid.blockKey(1234, 5678)).isEqualTo("wms-tile-cache.3006-1.0-256-b308-1419"); // owner, 2026-11-24
    assertThat(Documents.checkKey(grid.blockKey(1234, 5678))).isNotNull();
    // the 16 tiles of a block share its key, the next column and row do not
    assertThat(grid.blockKey(1232, 5676)).isEqualTo(grid.blockKey(1235, 5679));
    assertThat(grid.blockKey(1236, 5679)).isNotEqualTo(grid.blockKey(1235, 5679));
    assertThat(grid.blockKey(1235, 5680)).isNotEqualTo(grid.blockKey(1235, 5679));
    assertThat(grid.blockKey(0, 3)).isEqualTo("wms-tile-cache.3006-1.0-256-b0-0");
    // the tile size and the CRS are in it
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_3006, 512, 1.0).blockKey(1234, 5678)).isEqualTo("wms-tile-cache.3006-1.0-512-b308-1419");
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_4326, 256, 0.25).blockKey(1234, 5678)).isEqualTo("wms-tile-cache.4326-0.25-256-b308-1419");
    assertThat(WmsGrid.isBlockKey(grid.blockKey(1, 2))).isTrue();
    assertThat(WmsGrid.isBlockKey(grid.key(1234, 5678))).isFalse(); // 1.9.0's one-tile documents
  }

  private static double[] bbox(String query) {
    String b = Arrays.stream(query.split("&")).filter(p -> p.startsWith("BBOX=")).findFirst().orElseThrow().substring(5);
    assertThat(b).doesNotContain("E"); // plain numbers, no exponent
    return Arrays.stream(b.split(",")).mapToDouble(Double::parseDouble).toArray();
  }

  // ------------------------------------------------------------------- M11, EPSG:3857 (function 47)

  @Test
  void criterion70TheLevelTheTileItsBlockItsGetMapEastingFirstAndItsKey() {
    WmsGrid settings = new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 1);
    assertThat(settings.level()).isEqualTo(WmsGrid.NO_LEVEL);
    assertThat(settings.at(LAT).level()).isEqualTo(16);
    assertThat(settings.at(0).level()).isEqualTo(17);
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 10).at(LAT).level()).isEqualTo(13);
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 0.25).at(LAT).level()).isEqualTo(18);
    assertThat(new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1).at(LAT).level()).isEqualTo(WmsGrid.NO_LEVEL); // only EPSG:3857 has levels

    WmsGrid grid = settings.at(LAT);
    double[] xy = new double[2];
    grid.project(LON, LAT, xy);
    WmsGrid.Tile t = grid.tile(grid.column(xy[0]), grid.row(xy[1]));
    assertThat(t.column()).isEqualTo(35_917);
    assertThat(t.row()).isEqualTo(18_124);
    assertThat(grid.blockKey(t.column(), t.row())).isEqualTo("wms-tile-cache.3857-z16-256-b8979-4531");
    assertThat(Documents.checkKey(grid.blockKey(t.column(), t.row()))).isNotEmpty();
    assertThat(t.key()).isEqualTo("wms-tile-cache.3857-z16-35917-18124");
    assertThat(xy[0]).isBetween(t.spec().minX(), t.spec().maxX());
    assertThat(xy[1]).isBetween(t.spec().minY(), t.spec().maxY());

    URI uri = grid.getMap("https://wms.example/ows", "ortho", "image/jpeg", t);
    assertThat(uri.getRawQuery()).contains("&CRS=EPSG:3857&");
    String bbox = Arrays.stream(uri.getRawQuery().split("&")).filter(p -> p.startsWith("BBOX=")).findFirst().orElseThrow().substring(5);
    double[] b = Arrays.stream(bbox.split(",")).mapToDouble(Double::parseDouble).toArray();
    assertThat(b[0]).as("easting first").isCloseTo(1_925_601.617, within(0.001));
    assertThat(b[1]).isCloseTo(8_954_139.241, within(0.001));
    assertThat(b[2]).isCloseTo(1_926_213.113, within(0.001));
    assertThat(b[3]).isCloseTo(8_954_750.738, within(0.001));
  }

  @Test
  void epsg3857sRowsCountDownwardsFromTheTopLeftAndA512PixelTileCoversTwoByTwo() {
    WmsGrid z1 = new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 1, 1);
    assertThat(z1.count()).isEqualTo(2);
    assertThat(z1.tile(0, 0).spec().minX()).isCloseTo(-Math.PI * 6_378_137, within(1e-6));
    assertThat(z1.tile(0, 0).spec().maxY()).isCloseTo(Math.PI * 6_378_137, within(1e-6)); // row 0 is the top
    assertThat(z1.tile(1, 1).spec().maxY()).isCloseTo(0, within(1e-6));
    double[] xy = new double[2];
    z1.project(LON, LAT, xy); // north-east of 0, 0
    assertThat(z1.column(xy[0])).isEqualTo(1);
    assertThat(z1.row(xy[1])).isEqualTo(0);

    WmsGrid small = new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 1, 16);
    WmsGrid large = new WmsGrid(ImagerySet.Crs.EPSG_3857, 512, 1, 16);
    assertThat(large.size()).isCloseTo(2 * small.size(), within(1e-9));
    small.project(LON, LAT, xy);
    assertThat(large.column(xy[0])).isEqualTo(small.column(xy[0]) / 2);
    assertThat(large.row(xy[1])).isEqualTo(small.row(xy[1]) / 2);
    assertThat(large.blockKey(large.column(xy[0]), large.row(xy[1]))).startsWith("wms-tile-cache.3857-z16-512-b");
  }

  @Test
  void epsg3857sGridEndsAtItsLastColumnAndRow() {
    WmsGrid z2 = new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 1, 2);
    assertThat(z2.count()).isEqualTo(4);
    assertThat(z2.tile(3, 3).key()).isEqualTo("wms-tile-cache.3857-z2-3-3");
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> z2.tile(4, 0)).isInstanceOf(IllegalArgumentException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 1).size())
        .isInstanceOf(IllegalStateException.class); // no level before a round chooses one
  }
}
