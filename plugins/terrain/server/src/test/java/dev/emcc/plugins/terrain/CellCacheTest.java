package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.geo.GeoReference;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Criterion 10, the cache's part: it never holds more than {@code cacheMegabytes}, and the least recently used go first.
 * From M10 (function 13) the GeoTIFF windows are held with the cells, under the same limit.
 */
class CellCacheTest {

  private static final IntBinaryOperator FLAT = (c, r) -> 3;

  private static DtedCell cell(int lon, int lat) {
    return DtedFiles.parsed(0, lon, lat, FLAT);
  }

  @Test
  void itNeverHoldsMoreThanItsLimitAndTheLeastRecentlyUsedGoFirst() {
    long size = cell(10, 50).data().size();
    CellCache cache = new CellCache(size * 2 + size / 2); // room for two cells and a half
    DtedCell a = cell(10, 50);
    DtedCell b = cell(11, 50);
    DtedCell c = cell(12, 50);
    cache.put(a);
    cache.put(b);
    assertThat(cache.get(a.id().key())).as("a becomes the most recently used").isSameAs(a);
    cache.put(c);
    assertThat(cache.bytes()).isLessThanOrEqualTo(size * 2 + size / 2);
    assertThat(cache.get(b.id().key())).as("b was the least recently used").isNull();
    assertThat(cache.get(a.id().key())).isSameAs(a);
    assertThat(cache.get(c.id().key())).isSameAs(c);
    assertThat(cache.size()).isEqualTo(2);
  }

  @Test
  void aLowerLimitEvictsAtOnceAndACellLargerThanTheLimitIsNotKept() {
    CellCache cache = new CellCache(10_000_000);
    for (int lon = 0; lon < 5; lon++) {
      cache.put(cell(lon, 40));
    }
    long size = cell(0, 40).data().size();
    assertThat(cache.size()).isEqualTo(5);
    cache.setLimit(size * 2);
    assertThat(cache.size()).isEqualTo(2);
    assertThat(cache.bytes()).isLessThanOrEqualTo(size * 2);
    cache.setLimit(size / 2);
    cache.put(cell(9, 40));
    assertThat(cache.size()).isZero();
    assertThat(cache.bytes()).isZero();
    cache.clear();
    assertThat(cache.size()).isZero();
  }

  @Test
  void aCellPutTwiceIsHeldOnce() {
    CellCache cache = new CellCache(10_000_000);
    cache.put(cell(10, 50));
    long once = cache.bytes();
    cache.put(cell(10, 50));
    assertThat(cache.bytes()).isEqualTo(once);
    assertThat(cache.size()).isEqualTo(1);
  }

  // ---------------------------------------------------------------- the GeoTIFF windows (function 13)

  private static GeoTiffResult.Raster window(String path, GeoTiffRegion region) {
    int w = region.outputWidth();
    int h = region.outputHeight();
    GeoReference g = new GeoReference(GeoReference.Crs.EPSG_4326, w, h, 17, 62, 0.001 * region.step(), 0.001 * region.step(), null);
    return new GeoTiffResult.Raster(path, region, w, h, 1, GeoTiffResult.SampleType.INT16, null, g, Bytes.of(new byte[w * h * 2]));
  }

  @Test
  void aWindowIsFoundByAHeldWindowOfTheSameFileAndStepThatHasItsSamples() {
    CellCache cache = new CellCache(10_000_000);
    GeoTiffRegion held = new GeoTiffRegion(100, 200, 300, 300, 4);
    cache.put(new CellCache.WindowKey("a.tif", held), window("a.tif", held));
    assertThat(cache.window("a.tif", held)).isNotNull();
    assertThat(cache.window("a.tif", new GeoTiffRegion(120, 220, 100, 100, 4))).as("inside, on the same grid of samples").isNotNull();
    assertThat(cache.window("a.tif", new GeoTiffRegion(122, 220, 100, 100, 4))).as("2 pixels off the grid").isNull();
    assertThat(cache.window("a.tif", new GeoTiffRegion(120, 220, 100, 100, 2))).as("another step").isNull();
    assertThat(cache.window("a.tif", new GeoTiffRegion(100, 200, 300, 304, 4))).as("not inside").isNull();
    assertThat(cache.window("b.tif", held)).as("another file").isNull();
  }

  @Test
  void windowsAndCellsShareOneLimitAndTheLeastRecentlyUsedOfThemGoFirst() {
    long cellSize = cell(10, 50).data().size();
    GeoTiffRegion region = new GeoTiffRegion(0, 0, 100, 100, 1); // 20 000 bytes
    CellCache cache = new CellCache(cellSize + 30_000);
    DtedCell a = cell(10, 50);
    cache.put(a);
    cache.put(new CellCache.WindowKey("a.tif", region), window("a.tif", region));
    assertThat(cache.size()).isEqualTo(2);
    assertThat(cache.bytes()).isEqualTo(cellSize + 20_000);
    GeoTiffRegion other = new GeoTiffRegion(500, 500, 100, 100, 1);
    cache.put(new CellCache.WindowKey("a.tif", other), window("a.tif", other));
    assertThat(cache.bytes()).isLessThanOrEqualTo(cellSize + 30_000);
    assertThat(cache.get(a.id().key())).as("the cell was the least recently used").isNull();
    assertThat(cache.window("a.tif", region)).isNotNull();
    assertThat(cache.window("a.tif", other)).isNotNull();
  }
}
