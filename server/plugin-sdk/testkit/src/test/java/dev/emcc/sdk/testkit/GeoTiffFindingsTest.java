package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.GeoTiffResult.Reason;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.awt.image.DataBuffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SDK 1.10.0: PCA-terrain's four findings of 2026-11-24 in the GeoTIFF reader and the test kit. */
class GeoTiffFindingsTest {

  record Got(GeoTiffResult result) implements Message {}

  private static final Duration T = Duration.ofSeconds(30);

  @TempDir Path temp;

  private final List<GeoTiffResult> got = new ArrayList<>();
  private FakePluginContext ctx;
  private WorkerRef<Got> worker;
  private Path dir;

  @BeforeEach
  void setUp() throws IOException {
    dir = Files.createDirectories(temp.resolve("heights"));
    GeoTiffTestFiles.writeAll(dir);
    ctx = FakePluginContext.builder("terrain").folder("heights", dir).build();
    worker = ctx.workers().spawn(WorkerSpec.of("w", Got.class, () -> (m, c) -> got.add(m.result())));
  }

  private GeoTiffResult info(String path) {
    got.clear();
    ctx.folders().folder("heights").geoTiffInfo(path, T, worker, Got::new);
    ctx.runUntilIdle();
    return got.getFirst();
  }

  private GeoTiffResult.Raster read(String path, GeoTiffRegion region) {
    got.clear();
    ctx.folders().folder("heights").readGeoTiff(path, region, T, worker, Got::new);
    ctx.runUntilIdle();
    assertThat(got.getFirst()).isInstanceOf(GeoTiffResult.Raster.class);
    return (GeoTiffResult.Raster) got.getFirst();
  }

  // --- 1: float samples keep their fractions when read with a step ---

  @Test
  void aFloatWindowReadEveryThirdPixelKeepsTheFractions() {
    // HEIGHTS_4326_FLOAT32: tiled 16 × 16, height = column + row / 10
    GeoTiffResult.Raster r = read(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, new GeoTiffRegion(1, 2, 27, 17, 3));
    assertThat(r.width()).isEqualTo(9);
    assertThat(r.height()).isEqualTo(6);
    for (int row = 0; row < r.height(); row++) {
      for (int col = 0; col < r.width(); col++) {
        int c = 1 + 3 * col;
        int rr = 2 + 3 * row;
        assertThat(r.sample(col, row, 0)).as("(%d, %d)", c, rr).isCloseTo(c + rr / 10.0, within(1e-5));
      }
    }
  }

  @Test
  void floatSamplesInStripsAndDoublesKeepTheirFractionsToo() {
    GeoTiffTestFiles.write(dir.resolve("strips.tif"), GeoTiffTestFiles.grey(DataBuffer.TYPE_FLOAT, 30, 20, (c, r) -> c + r / 10.0), 0, 4, "Deflate",
        GeoTiffTestFiles.keys(2, 1, 4326, null), GeoTiffTestFiles.tiepoint(0, 0, 17.2, 62.45), GeoTiffTestFiles.scale(0.01, 0.005), null, null);
    GeoTiffTestFiles.write(dir.resolve("doubles.tif"), GeoTiffTestFiles.grey(DataBuffer.TYPE_DOUBLE, 30, 20, (c, r) -> c + r / 10.0), 16, -1, null,
        GeoTiffTestFiles.keys(2, 1, 4326, null), GeoTiffTestFiles.tiepoint(0, 0, 17.2, 62.45), GeoTiffTestFiles.scale(0.01, 0.005), null, null);

    GeoTiffResult.Raster strips = read("strips.tif", new GeoTiffRegion(0, 0, 30, 20, 3));
    assertThat(strips.sample(1, 1, 0)).isCloseTo(3.3, within(1e-5));
    assertThat(strips.sample(9, 6, 0)).isCloseTo(27 + 1.8, within(1e-5));
    GeoTiffResult.Raster doubles = read("doubles.tif", new GeoTiffRegion(0, 0, 30, 20, 2));
    assertThat(doubles.sampleType()).isEqualTo(GeoTiffResult.SampleType.FLOAT64);
    assertThat(doubles.sample(1, 1, 0)).isEqualTo(2.2);
  }

  @Test
  void aLargeFloatFileIsReadInChunksAndKeepsEverySample() {
    // 4 096 × 1 100 float samples in strips of one row: about 18 MB, so two chunks of 1 024 rows,
    // the boundary not a multiple of the step; every value exact in float (multiples of 0.25)
    GeoTiffTestFiles.write(dir.resolve("large.tif"), GeoTiffTestFiles.grey(DataBuffer.TYPE_FLOAT, 4096, 1100, (c, r) -> c * 0.25 + r * 0.5), 0, 1, null,
        GeoTiffTestFiles.keys(1, 1, 3006, null), GeoTiffTestFiles.tiepoint(0, 0, 615_000, 6_923_000), GeoTiffTestFiles.scale(1, 1), null, null);
    GeoTiffResult.Raster r = read("large.tif", new GeoTiffRegion(0, 0, 4096, 1100, 3));

    assertThat(r.height()).isEqualTo(367);
    for (int row : new int[] {0, 340, 341, 342, 366}) {
      for (int col : new int[] {0, 1, 1364, 1365}) {
        assertThat(r.sample(col, row, 0)).as("output (%d, %d)", col, row).isEqualTo(3 * col * 0.25 + 3 * row * 0.5);
      }
    }
  }

  @Test
  void aLargeTiledFloatFileFromARowOffItsTilesIsReadInChunks() {
    // 4 096 × 1 300 float samples in 256 × 256 tiles: a row of tiles is 4 MiB, so chunks of 1 024
    // rows; the region starts at row 101, off a tile's edge, and 1 024 − 101 is no multiple of 3
    GeoTiffTestFiles.write(dir.resolve("tiled.tif"), GeoTiffTestFiles.grey(DataBuffer.TYPE_FLOAT, 4096, 1300, (c, r) -> c * 0.25 + r * 0.5), 256, -1,
        "Deflate", GeoTiffTestFiles.keys(1, 1, 3006, null), GeoTiffTestFiles.tiepoint(0, 0, 615_000, 6_923_000), GeoTiffTestFiles.scale(1, 1), null, null);
    GeoTiffResult.Raster r = read("tiled.tif", new GeoTiffRegion(7, 101, 4000, 1150, 3));

    assertThat(r.width()).isEqualTo(1334);
    assertThat(r.height()).isEqualTo(384);
    for (int row : new int[] {0, 307, 308, 383}) {
      for (int col : new int[] {0, 83, 1333}) {
        assertThat(r.sample(col, row, 0)).as("output (%d, %d)", col, row).isEqualTo((7 + 3 * col) * 0.25 + (101 + 3 * row) * 0.5);
      }
    }
  }

  @Test
  void doublesOfTwoBandsKeepTheirFractionsWithAStep() throws IOException {
    int w = 20;
    int h = 12;
    var model = new java.awt.image.PixelInterleavedSampleModel(DataBuffer.TYPE_DOUBLE, w, h, 2, 2 * w, new int[] {0, 1});
    var raster = java.awt.image.Raster.createWritableRaster(model, null);
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        raster.setSample(x, y, 0, x + y / 10.0);
        raster.setSample(x, y, 1, -x - y / 100.0);
      }
    }
    var colours = new java.awt.image.ComponentColorModel(java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_GRAY), true, false,
        java.awt.Transparency.TRANSLUCENT, DataBuffer.TYPE_DOUBLE);
    GeoTiffTestFiles.write(dir.resolve("two.tif"), new java.awt.image.BufferedImage(colours, raster, false, null), 0, 4, null,
        GeoTiffTestFiles.keys(2, 1, 4326, null), GeoTiffTestFiles.tiepoint(0, 0, 17.2, 62.45), GeoTiffTestFiles.scale(0.01, 0.005), null, null);

    GeoTiffResult.Raster r = read("two.tif", new GeoTiffRegion(1, 1, 19, 11, 2));

    assertThat(r.bands()).isEqualTo(2);
    assertThat(r.sampleType()).isEqualTo(GeoTiffResult.SampleType.FLOAT64);
    assertThat(r.sample(3, 2, 0)).isEqualTo(7 + 5 / 10.0);
    assertThat(r.sample(3, 2, 1)).isEqualTo(-7 - 5 / 100.0);
  }

  @Test
  void integerAndByteSamplesReadWithAStepAsBefore() {
    // HEIGHTS_3006_INT16: height = 10 × column − row; ORTHO_4326_RGB: red = column, green = row
    GeoTiffResult.Raster heights = read(GeoTiffTestFiles.HEIGHTS_3006_INT16, new GeoTiffRegion(0, 0, 50, 40, 3));
    assertThat(heights.sample(2, 3, 0)).isEqualTo(10 * 6 - 9);
    GeoTiffResult.Raster ortho = read(GeoTiffTestFiles.ORTHO_4326_RGB, new GeoTiffRegion(0, 0, 64, 48, 4));
    assertThat(ortho.sample(3, 2, 0)).isEqualTo(12);
    assertThat(ortho.sample(3, 2, 1)).isEqualTo(8);
  }

  // --- 2: a predictor the JDK does not decode is refused plainly, from the info on ---

  private static RawTiff deflated(int bits, int predictor, int format) {
    return new RawTiff().longs(256, 6).longs(257, 4).shorts(258, bits).shorts(259, 8).shorts(262, 1).shorts(277, 1).longs(278, 4)
        .shorts(317, predictor).shorts(339, format)
        .doubles(33550, 0.001, 0.001, 0).doubles(33922, 0, 0, 0, 17.0, 62.5, 0)
        .shorts(34735, 1, 1, 0, 3, 1024, 0, 1, 2, 1025, 0, 1, 1, 2048, 0, 1, 4326);
  }

  @Test
  void sixteenBitSamplesWithAPredictorAreRefusedByTheInfoWithWhatToDo() throws IOException {
    int[] heights = new int[24];
    for (int i = 0; i < heights.length; i++) {
      heights[i] = 1000 + 7 * i;
    }
    Files.write(dir.resolve("predictor.tif"), deflated(16, 2, 2).strip(RawTiff.deflatedDifferences(6, 4, heights)).bytes());

    GeoTiffResult r = info("predictor.tif");

    assertThat(r).isInstanceOfSatisfying(GeoTiffResult.Failed.class, f -> {
      assertThat(f.reason()).isEqualTo(Reason.UNSUPPORTED);
      assertThat(f.message()).contains("predictor", "16-bit", "8-bit samples only", "PREDICTOR=1");
    });
  }

  @Test
  void theFloatingPointPredictorIsRefusedAndEightBitDifferencingStillReads() throws IOException {
    Files.write(dir.resolve("float-predictor.tif"), deflated(32, 3, 3).strip(RawTiff.deflatedDifferences(12, 4, new int[48])).bytes());
    int[] grey = new int[24];
    for (int i = 0; i < grey.length; i++) {
      grey[i] = (10 + 9 * i) & 0xFF;
    }
    Files.write(dir.resolve("eight.tif"), deflated(8, 2, 1).strip(RawTiff.deflatedDifferences(6, 4, grey, 1)).bytes());

    assertThat(info("float-predictor.tif")).isInstanceOfSatisfying(GeoTiffResult.Failed.class, f -> {
      assertThat(f.reason()).isEqualTo(Reason.UNSUPPORTED);
      assertThat(f.message()).contains("floating-point predictor");
    });
    GeoTiffResult.Raster eight = read("eight.tif", new GeoTiffRegion(0, 0, 6, 4, 1));
    assertThat(eight.sample(2, 1, 0)).isEqualTo(grey[6 + 2]);
  }

  @Test
  void thirtyTwoBitDifferencingIsRefusedAndAPredictorWithoutCompressionIgnored() throws IOException {
    Files.write(dir.resolve("int32.tif"), deflated(32, 2, 2).strip(RawTiff.deflatedDifferences(12, 4, new int[48])).bytes());
    var raw = java.nio.ByteBuffer.allocate(48).order(java.nio.ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < 24; i++) {
      raw.putShort((short) (1000 + 7 * i));
    }
    // a predictor tag on an uncompressed file: the JDK ignores it, and so does the reader
    Files.write(dir.resolve("plain-tag.tif"), deflated(16, 2, 1).shorts(259, 1).strip(raw.array()).bytes());

    assertThat(info("int32.tif")).isInstanceOfSatisfying(GeoTiffResult.Failed.class, f -> {
      assertThat(f.reason()).isEqualTo(Reason.UNSUPPORTED);
      assertThat(f.message()).contains("32-bit");
    });
    assertThat(read("plain-tag.tif", new GeoTiffRegion(0, 0, 6, 4, 1)).sample(1, 0, 0)).isEqualTo(1007);
  }

  // --- 4: the fake's calls name the region ---

  @Test
  void theCallsNameTheRegionOfEachRead() {
    var region = new GeoTiffRegion(4, 2, 10, 8, 2);
    info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    read(GeoTiffTestFiles.HEIGHTS_3006_INT16, region);

    assertThat(ctx.folders().calls()).containsExactly(
        new FakeFolders.Call("heights", "geoTiffInfo", GeoTiffTestFiles.HEIGHTS_3006_INT16),
        new FakeFolders.Call("heights", "readGeoTiff", GeoTiffTestFiles.HEIGHTS_3006_INT16, region));
    assertThat(ctx.folders().calls().getFirst().region()).isNull();
  }
}
