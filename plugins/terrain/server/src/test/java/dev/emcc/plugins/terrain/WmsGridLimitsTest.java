package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SEC-060: the tiles of a box are found by looking at the rows and columns that can meet the layer, not at every one of the box. */
class WmsGridLimitsTest {

  @Test
  void aBoxOfTheWholeWorldOverASmallLayerIsQuickAtEveryLevelAndFindsOnlyTheLayersTiles() {
    double[] bounds = WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326);
    for (int level : new int[] {1, 2, 10, 80}) {
      long start = System.nanoTime();
      List<WmsGrid.Tile> tiles = WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, level, -180, -90, 180, 90, bounds, 2_000);
      assertThat(Duration.ofNanos(System.nanoTime() - start)).as("level " + level).isLessThan(Duration.ofSeconds(1));
      if (level >= 10) {
        assertThat(tiles).as("level " + level).isNotNull().isNotEmpty();
        assertThat(tiles).isEqualTo(WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, level, WmsFixtures.WEST, WmsFixtures.SOUTH, WmsFixtures.EAST, WmsFixtures.NORTH, bounds, 2_000));
      } else {
        assertThat(tiles).as("level " + level + " needs more than 2 000 tiles for the layer").isNull();
      }
    }
  }

  @Test
  void aBoxOutsideTheLayerHasNoTilesAndIsQuick() {
    long start = System.nanoTime();
    List<WmsGrid.Tile> tiles = WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 1, 100, -40, 101, -39, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 2_000);
    assertThat(tiles).isEmpty();
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
  }

  @Test
  void theTilesOfAnEdgeBoxAreTheSameAsBefore() {
    double[] bounds = WmsFixtures.bounds(WmsGrid.Crs.EPSG_3006);
    List<WmsGrid.Tile> all = WmsFixtures.allTiles(WmsGrid.Crs.EPSG_3006, 30);
    List<WmsGrid.Tile> world = WmsGrid.tilesFor(WmsGrid.Crs.EPSG_3006, 30, 10, 55, 25, 70, bounds, 2_000);
    assertThat(world).containsExactlyInAnyOrderElementsOf(all);
  }
}
