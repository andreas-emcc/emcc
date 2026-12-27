package dev.emcc.plugins.fmv.out.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Bytes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

/**
 * A tile's answer read as {@code terrain.heights} writes it (row 0 north, each row west to east, 32-bit
 * floats, little endian), and the surface a point takes: a held fine tile, else a held coarse tile,
 * else none (brief section 14, function 51; criteria 80 and 88). Latitude ≠ longitude throughout.
 */
class TerrainTest {

  static final double LON = 17.3;
  static final double LAT = 62.4;

  /** Criterion 80's surface: h = 100 + 0.002 · metres east + 0.004 · metres north of (LON, LAT). */
  static double surface(double lon, double lat) {
    double east = (lon - LON) * GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(LAT));
    double north = (lat - LAT) * GroundGrid.METRES_PER_DEGREE;
    return 100 + 0.002 * east + 0.004 * north;
  }

  @Test
  void criterion80ATilesBytesAreReadRow0NorthEachRowWestToEastLittleEndian() {
    TileKey k = TileKey.containing(GroundGrid.FINE, LON, LAT);
    GroundTile tile = GroundTile.parse(k, Grounds.bytes(k, TerrainTest::surface));
    for (double[] q : new double[][] {{LON, LAT}, {k.west() + 0.001, k.north() - 0.002}, {k.east() - 0.0003, k.south() + 0.0001}, {k.west(), k.south()}, {k.east(), k.north()}}) {
      assertThat(tile.height(q[0], q[1])).as("%s, %s", q[0], q[1]).isCloseTo(surface(q[0], q[1]), within(0.01));
    }
    assertThat(tile.height(k.east() + 1e-6, LAT)).as("outside").isNaN();
  }

  @Test
  void criterion80TheMirroredReadingWithTheAxesSwappedFailsSoLongitudeAndLatitudeAreNotSwapped() {
    TileKey k = TileKey.containing(GroundGrid.FINE, LON, LAT);
    float[] posts = Grounds.posts(k, TerrainTest::surface);
    ByteBuffer swapped = ByteBuffer.allocate(GroundTile.BYTES).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < 128; i++) {
      for (int j = 0; j < 128; j++) {
        swapped.putFloat(posts[j * 128 + i]); // column-major: the axes swapped
      }
    }
    GroundTile wrong = GroundTile.parse(k, Bytes.of(swapped.array()));
    double off = Math.abs(wrong.height(k.west() + 0.002, k.north() - 0.009) - surface(k.west() + 0.002, k.north() - 0.009));
    assertThat(off).isGreaterThan(0.5);
    ByteBuffer big = ByteBuffer.allocate(GroundTile.BYTES).order(ByteOrder.BIG_ENDIAN);
    for (float f : posts) {
      big.putFloat(f);
    }
    assertThat(GroundTile.parse(k, Bytes.of(big.array())).height(LON, LAT)).as("big endian is not the answer's").isNotCloseTo(surface(LON, LAT), within(0.5));
  }

  @Test
  void anAnswerOfTheWrongSizeIsRefusedAndANaNPostIsNoHeightAroundIt() {
    TileKey k = TileKey.containing(GroundGrid.FINE, LON, LAT);
    assertThatThrownBy(() -> GroundTile.parse(k, Bytes.of(new byte[GroundTile.BYTES - 4]))).isInstanceOf(IllegalArgumentException.class);
    double step = GroundGrid.FINE.step();
    double voidLon = k.west() + 10 * step;
    double voidLat = k.north() - 20 * step;
    GroundTile t = Grounds.tile(k, (lon, lat) -> Math.abs(lon - voidLon) < step / 4 && Math.abs(lat - voidLat) < step / 4 ? Double.NaN : 50);
    assertThat(t.height(voidLon + step / 2, voidLat - step / 2)).isNaN();
    assertThat(t.height(voidLon + 1.5 * step, voidLat - step / 2)).isEqualTo(50);
  }

  @Test
  void criterion88APointTakesAHeldFineTileElseAHeldCoarseTileElseNone() {
    Terrain t = new Terrain();
    TileKey fine = TileKey.containing(GroundGrid.FINE, LON, LAT);
    t.put(Grounds.tile(fine, (lon, lat) -> 200));
    double[] six = {LON + 6_000 / (GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(LAT))), LAT};
    for (int r = -2; r <= 2; r++) {
      for (int c = -3; c <= 3; c++) {
        TileKey k = TileKey.containing(GroundGrid.COARSE, LON, LAT);
        t.put(Grounds.tile(new TileKey(GroundGrid.COARSE, k.column() + c, k.row() + r), (lon, lat) -> 300));
      }
    }
    assertThat(t.height(LON, LAT)).as("within the fine tile: the fine grid's").isEqualTo(200);
    assertThat(t.height(six[0], six[1])).as("6 km away: the coarse grid's").isEqualTo(300);
    assertThat(t.height(LON + 2, LAT + 1)).as("beyond both").isNaN();
    t.remove(fine);
    assertThat(t.height(LON, LAT)).as("the fine tile dropped: the coarse ground there").isEqualTo(300);
    t.put(Grounds.tile(fine, (lon, lat) -> 210));
    assertThat(t.height(LON, LAT)).as("a later answer replaces the tile").isEqualTo(210);
    assertThat(t.size()).isEqualTo(36);
  }
}
