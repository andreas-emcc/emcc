package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.GeoTiffResult.Reason;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.awt.image.DataBuffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SDK 1.10.0 (CR-0056 part 3 points 5 to 7): the test kit's GeoTIFF calls decode its test files with
 * the SDK's reader, as ECore does, and answer every {@link Reason}.
 */
class GeoTiffFoldersTest {

  record Got(GeoTiffResult result) implements Message {}

  private static final Duration T = Duration.ofSeconds(5);

  @TempDir Path temp;

  private final List<GeoTiffResult> got = new ArrayList<>();
  private FakePluginContext ctx;
  private WorkerRef<Got> worker;
  private Path dir;

  @BeforeEach
  void setUp() throws IOException {
    dir = Files.createDirectories(temp.resolve("maps"));
    GeoTiffTestFiles.writeAll(dir);
    ctx = FakePluginContext.builder("terrain").folder("maps", dir).build();
    worker = ctx.workers().spawn(WorkerSpec.of("w", Got.class, () -> (m, c) -> got.add(m.result())));
  }

  private LocalFolder folder() {
    return ctx.folders().folder("maps");
  }

  private GeoTiffResult info(String path) {
    got.clear();
    folder().geoTiffInfo(path, T, worker, Got::new);
    ctx.runUntilIdle();
    assertThat(got).hasSize(1);
    return got.getFirst();
  }

  private GeoTiffResult read(String path, GeoTiffRegion region) {
    got.clear();
    folder().readGeoTiff(path, region, T, worker, Got::new);
    ctx.runUntilIdle();
    assertThat(got).hasSize(1);
    return got.getFirst();
  }

  private static Reason reason(GeoTiffResult r) {
    assertThat(r).isInstanceOf(GeoTiffResult.Failed.class);
    return ((GeoTiffResult.Failed) r).reason();
  }

  @Test
  void writesTheTestFilesTheCrNames() {
    assertThat(GeoTiffTestFiles.ALL).hasSize(7);
    for (String name : GeoTiffTestFiles.ALL) {
      assertThat(dir.resolve(name)).exists();
    }
  }

  @Test
  void infoGivesSizeBandsTypeNoDataAndTheGeoreference() {
    var ortho = (GeoTiffResult.Info) info(GeoTiffTestFiles.ORTHO_4326_RGB);
    assertThat(ortho.width()).isEqualTo(64);
    assertThat(ortho.height()).isEqualTo(48);
    assertThat(ortho.bands()).isEqualTo(3);
    assertThat(ortho.sampleType()).isEqualTo(GeoTiffResult.SampleType.UINT8);
    assertThat(ortho.noData()).isNull();
    GeoReference g = ortho.georeference();
    assertThat(g.crs()).isEqualTo(GeoReference.Crs.EPSG_4326);
    assertThat(g.originX()).isEqualTo(17.0);
    assertThat(g.originY()).isEqualTo(62.5);
    assertThat(g.pixelWidth()).isEqualTo(0.001);
    assertThat(g.pixelHeight()).isEqualTo(0.0005);
    assertThat(g.verticalCrs()).isNull();

    var heights = (GeoTiffResult.Info) info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    assertThat(heights.sampleType()).isEqualTo(GeoTiffResult.SampleType.INT16);
    assertThat(heights.noData()).isEqualTo(-32768.0);
    assertThat(heights.georeference().crs()).isEqualTo(GeoReference.Crs.EPSG_3006);
    assertThat(heights.georeference().verticalCrs()).isEqualTo(5613);
    assertThat(heights.georeference().pixelWidth()).isEqualTo(25.0);

    var floats = (GeoTiffResult.Info) info(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32);
    assertThat(floats.sampleType()).isEqualTo(GeoTiffResult.SampleType.FLOAT32);
    assertThat(floats.noData()).isEqualTo(-9999.0);

    var point = (GeoTiffResult.Info) info(GeoTiffTestFiles.POINT_4326_UINT16);
    assertThat(point.sampleType()).isEqualTo(GeoTiffResult.SampleType.UINT16);
    assertThat(point.georeference().originX()).as("PixelIsPoint: half a pixel west").isCloseTo(16.95, within(1e-12));
    assertThat(point.georeference().originY()).as("and half a pixel north").isCloseTo(62.05, within(1e-12));
    Position centre = point.georeference().toWgs84(0.5, 0.5);
    assertThat(centre.longitude()).isCloseTo(17.0, within(1e-12));
    assertThat(centre.latitude()).isCloseTo(62.0, within(1e-12));
    assertThat(ctx.folders().calls()).extracting(FakeFolders.Call::operation).containsOnly("geoTiffInfo");
  }

  @Test
  void readsAWholeTiledRgbImage() {
    var r = (GeoTiffResult.Raster) read(GeoTiffTestFiles.ORTHO_4326_RGB, GeoTiffRegion.whole(64, 48));
    assertThat(r.width()).isEqualTo(64);
    assertThat(r.samples().size()).isEqualTo(64 * 48 * 3);
    for (int[] p : new int[][] {{0, 0}, {63, 47}, {20, 33}, {16, 16}, {15, 31}}) {
      assertThat(r.sample(p[0], p[1], 0)).as("red at %s", Arrays.toString(p)).isEqualTo(p[0]);
      assertThat(r.sample(p[0], p[1], 1)).isEqualTo(p[1]);
      assertThat(r.sample(p[0], p[1], 2)).isEqualTo((3 * p[0] + p[1]) & 0xFF);
    }
    Position corner = r.georeference().toWgs84(0, 0);
    assertThat(corner.longitude()).isEqualTo(17.0);
    assertThat(corner.latitude()).isEqualTo(62.5);
  }

  @Test
  void readsARegionWithAStepAndItsOwnGeoreference() {
    var info = (GeoTiffResult.Info) info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    var region = new GeoTiffRegion(2, 3, 20, 10, 3);
    var r = (GeoTiffResult.Raster) read(GeoTiffTestFiles.HEIGHTS_3006_INT16, region);
    assertThat(r.region()).isEqualTo(region);
    assertThat(r.width()).isEqualTo(7);
    assertThat(r.height()).isEqualTo(4);
    for (int i = 0; i < 4; i++) {
      for (int j = 0; j < 7; j++) {
        int c = 2 + 3 * j;
        int row = 3 + 3 * i;
        assertThat(r.sample(j, i, 0)).as("(%d, %d)", j, i).isEqualTo(10 * c - row);
        Position here = r.georeference().toWgs84(j + 0.5, i + 0.5);
        Position there = info.georeference().toWgs84(c + 0.5, row + 0.5);
        assertThat(here.longitude()).isCloseTo(there.longitude(), within(1e-9));
        assertThat(here.latitude()).isCloseTo(there.latitude(), within(1e-9));
      }
    }
    var corner = (GeoTiffResult.Raster) read(GeoTiffTestFiles.HEIGHTS_3006_INT16, new GeoTiffRegion(0, 0, 2, 2, 1));
    assertThat(corner.sample(0, 0, 0)).as("the no-data pixel").isEqualTo(-32768);
    assertThat(corner.noData()).isEqualTo(-32768.0);
  }

  @Test
  void clampsARegionToTheImage() {
    var r = (GeoTiffResult.Raster) read(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, new GeoTiffRegion(25, 15, 100, 100, 1));
    assertThat(r.region()).isEqualTo(new GeoTiffRegion(25, 15, 5, 5, 1));
    assertThat(r.sample(4, 4, 0)).as("pixel (29, 19), the no-data value").isEqualTo(-9999);
    assertThat(r.sample(0, 2, 0)).isCloseTo(25 + 17 / 10.0, within(1e-5));
    assertThat(reason(read(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, new GeoTiffRegion(30, 0, 1, 1, 1)))).isEqualTo(Reason.OUTSIDE);
  }

  @Test
  void readsUnsignedSixteenBitAndAStripedLzwFileByAWindow() {
    var point = (GeoTiffResult.Raster) read(GeoTiffTestFiles.POINT_4326_UINT16, GeoTiffRegion.whole(10, 10));
    assertThat(point.sample(9, 8, 0)).as("above 32767: unsigned").isEqualTo(60_098);
    var info = (GeoTiffResult.Info) info(GeoTiffTestFiles.ORTHO_3006_RGB);
    GeoTiffRegion window = info.georeference().window(17.228, 62.418, 17.232, 62.420, 1);
    assertThat(window).isNotNull();
    var r = (GeoTiffResult.Raster) read(GeoTiffTestFiles.ORTHO_3006_RGB, window);
    for (int i = 0; i < r.height(); i++) {
      for (int j = 0; j < r.width(); j++) {
        assertThat(r.sample(j, i, 0)).isEqualTo(window.x() + j);
        assertThat(r.sample(j, i, 1)).isEqualTo(window.y() + i);
      }
    }
  }

  @Test
  void answersTheReadersReasons() throws IOException {
    assertThat(reason(info(GeoTiffTestFiles.PLAIN))).isEqualTo(Reason.NOT_GEOTIFF);
    assertThat(reason(info(GeoTiffTestFiles.ROTATED))).isEqualTo(Reason.ROTATED);
    Files.writeString(dir.resolve("readme.tif"), "not a TIFF at all");
    assertThat(reason(info("readme.tif"))).isEqualTo(Reason.NOT_TIFF);
    byte[] ortho = Files.readAllBytes(dir.resolve(GeoTiffTestFiles.ORTHO_4326_RGB));
    Files.write(dir.resolve("cut.tif"), Arrays.copyOf(ortho, 40));
    assertThat(reason(read("cut.tif", GeoTiffRegion.whole(1, 1)))).as("damaged").isEqualTo(Reason.NOT_TIFF);

    var image = GeoTiffTestFiles.grey(DataBuffer.TYPE_BYTE, 4, 4, (c, r) -> c);
    GeoTiffTestFiles.write(dir.resolve("nad83.tif"), image, 0, -1, null, GeoTiffTestFiles.keys(2, 1, 4269, null), GeoTiffTestFiles.tiepoint(0, 0, 17, 62), GeoTiffTestFiles.scale(1, 1), null, null);
    GeoTiffTestFiles.write(dir.resolve("mercator.tif"), image, 0, -1, null, GeoTiffTestFiles.keys(1, 1, 3857, null), GeoTiffTestFiles.tiepoint(0, 0, 17, 62), GeoTiffTestFiles.scale(1, 1), null, null);
    GeoTiffTestFiles.write(dir.resolve("own.tif"), image, 0, -1, null, GeoTiffTestFiles.keys(1, 1, 32767, null), GeoTiffTestFiles.tiepoint(0, 0, 17, 62), GeoTiffTestFiles.scale(1, 1), null, null);
    for (String name : List.of("nad83.tif", "mercator.tif", "own.tif")) {
      assertThat(reason(info(name))).as(name).isEqualTo(Reason.UNSUPPORTED_CRS);
    }
    assertThat(((GeoTiffResult.Failed) info("own.tif")).message()).contains("user-defined (32767)");

    raw("big.tif", new byte[] {'I', 'I', 43, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});
    raw("palette.tif", RawTiff.image(4, 4, 1).shorts(262, 3).bytes());
    raw("five.tif", RawTiff.image(4, 4, 5).bytes());
    raw("onebit.tif", RawTiff.image(4, 4, 1).shorts(258, 1).bytes());
    raw("signed8.tif", RawTiff.image(4, 4, 1).shorts(339, 2).bytes());
    for (String name : List.of("big.tif", "palette.tif", "five.tif", "onebit.tif", "signed8.tif")) {
      assertThat(reason(info(name))).as(name).isEqualTo(Reason.UNSUPPORTED);
    }
    raw("tiepoints-4326.tif", new RawTiff().longs(256, 4).longs(257, 4).shorts(258, 8).shorts(277, 1)
        .doubles(33922, 0, 0, 0, 17, 62.5, 0, 3, 3, 0, 17.3, 62.2, 0).shorts(34735, 1, 1, 0, 2, 1024, 0, 1, 2, 2048, 0, 1, 4326).bytes());
    assertThat(reason(info("tiepoints-4326.tif"))).isEqualTo(Reason.UNSUPPORTED);
    assertThat(((GeoTiffResult.Failed) info("tiepoints-4326.tif")).message()).contains("2 tiepoints");
  }

  @Test
  void refusesAnAnswerOrADecodeOverTheLimits() throws IOException {
    raw("huge.tif", RawTiff.image(20_000, 20_000, 1).bytes());
    var info = (GeoTiffResult.Info) info("huge.tif");
    assertThat(info.width()).isEqualTo(20_000);
    var whole = (GeoTiffResult.Failed) read("huge.tif", GeoTiffRegion.whole(20_000, 20_000));
    assertThat(whole.reason()).isEqualTo(Reason.TOO_LARGE);
    assertThat(whole.message()).contains("larger step");
    var onePixel = (GeoTiffResult.Failed) read("huge.tif", new GeoTiffRegion(5, 5, 1, 1, 1));
    assertThat(onePixel.reason()).as("one strip of 400 MB").isEqualTo(Reason.TOO_LARGE);
    assertThat(onePixel.message()).contains("strips or tiles");
  }

  @Test
  void answersTheFoldersReasonsAndLimits() throws IOException {
    assertThat(reason(info("nothing.tif"))).isEqualTo(Reason.NOT_FOUND);
    assertThat(reason(info("../outside.tif"))).isEqualTo(Reason.OUTSIDE);
    assertThat(reason(info("C:/maps/a.tif"))).isEqualTo(Reason.INVALID_PATH);
    Files.createDirectories(dir.resolve("sub"));
    assertThat(reason(read("sub", GeoTiffRegion.whole(1, 1)))).isEqualTo(Reason.WRONG_KIND);
    ctx.folders().setPath("maps", null);
    assertThat(reason(info(GeoTiffTestFiles.ORTHO_4326_RGB))).isEqualTo(Reason.NOT_SET);
    ctx.folders().setPath("maps", dir);

    got.clear();
    ctx.folders().hold();
    for (int i = 0; i <= LocalFolder.MAX_CONCURRENT_CALLS; i++) {
      folder().geoTiffInfo(GeoTiffTestFiles.PLAIN, T, worker, Got::new);
    }
    ctx.runUntilIdle();
    assertThat(got).hasSize(1);
    assertThat(reason(got.getFirst())).isEqualTo(Reason.BUSY);
    ctx.advance(T.plusSeconds(1));
    ctx.runUntilIdle();
    assertThat(got).hasSize(1 + LocalFolder.MAX_CONCURRENT_CALLS);
    assertThat(got.subList(1, got.size())).allSatisfy(r -> assertThat(reason(r)).isEqualTo(Reason.TIMEOUT));
    ctx.folders().release();
    ctx.runUntilIdle();
    assertThat(got).as("one result per call, the timeout's").hasSize(1 + LocalFolder.MAX_CONCURRENT_CALLS);
  }

  private void raw(String name, byte[] bytes) throws IOException {
    Files.write(dir.resolve(name), bytes);
  }
}
