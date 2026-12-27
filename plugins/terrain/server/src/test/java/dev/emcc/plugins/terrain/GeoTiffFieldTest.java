package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.GeoTiffTestFiles;
import dev.emcc.sdk.worker.WorkerSpec;
import java.awt.image.DataBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.jspecify.annotations.Nullable;

/**
 * The heights of a GeoTIFF file (the brief's function 13, criterion 21): {@link WindowField} over
 * windows the SDK's reader decoded from the SDK's test files, at points where the latitude differs
 * from the longitude (ADR-0007), against the formulas of the files; the half pixel at the edge, no
 * data, a stepped window, a window in parts; and {@link LayeredField}.
 */
class GeoTiffFieldTest {

  @TempDir
  Path folder;

  @BeforeEach
  void files() {
    GeoTiffTestFiles.writeAll(folder);
  }

  /** What ECore answers for a file of the folder: the fake folders decode with the SDK's reader (a window for a region, else the info). */
  private GeoTiffResult read(String file, @Nullable GeoTiffRegion region) {
    var ctx = FakePluginContext.builder("terrain").serverServices(Manifest.serverServices()).folder("heights", folder).build();
    var got = new ArrayList<GeoTiffResult>();
    var worker = ctx.workers().spawn(WorkerSpec.of("reader", Got.class, () -> (m, c) -> got.add(m.result())));
    if (region == null) {
      ctx.folders().folder("heights").geoTiffInfo(file, Duration.ofSeconds(5), worker, Got::new);
    } else {
      ctx.folders().folder("heights").readGeoTiff(file, region, Duration.ofSeconds(5), worker, Got::new);
    }
    ctx.runUntilIdle();
    assertThat(got).hasSize(1);
    return got.get(0);
  }

  record Got(GeoTiffResult result) implements Message {}

  /** A one-band file of the given type at the top-left corner (x, y) in EPSG:3006 (metres) or EPSG:4326 (degrees): the SDK's public writer. */
  private void write(String name, int type, int width, int height, int epsg, double x, double y, double pixelWidth, double pixelHeight, @Nullable String noData, GeoTiffTestFiles.Values values) {
    GeoTiffTestFiles.write(folder.resolve(name), GeoTiffTestFiles.grey(type, width, height, values), 256, -1, null, GeoTiffTestFiles.keys(epsg == 4326 ? 2 : 1, 1, epsg, null),
        GeoTiffTestFiles.tiepoint(0, 0, x, y), GeoTiffTestFiles.scale(pixelWidth, pixelHeight), null, noData);
  }

  private GeoTiffResult.Raster window(String file, GeoTiffRegion region) {
    GeoTiffResult result = read(file, region);
    assertThat(result).as(file).isInstanceOf(GeoTiffResult.Raster.class);
    return (GeoTiffResult.Raster) result;
  }

  private GeoTiffResult.Info info(String file) {
    return (GeoTiffResult.Info) read(file, null);
  }

  /** The longitude and latitude of a point of the float file given in its own samples: column u and row v, where whole numbers are the pixels' centres. */
  private static Position floatFilePoint(double u, double v) {
    return Position.of(17.2 + (u + 0.5) * 0.01, 62.45 - (v + 0.5) * 0.005);
  }

  /** The position of a point of the integer file given in its own samples: column u and row v, where whole numbers are the pixels' centres. */
  private static Position intFilePoint(GeoReference g, double u, double v) {
    return g.toWgs84(u + 0.5, v + 0.5);
  }

  // ---------------------------------------------------------------- the float file: EPSG:4326, height = column + row / 10

  @Test
  void aPointBetweenPixelCentresHasTheFormulasHeight() {
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, GeoTiffRegion.whole(30, 20))));
    // the file's corner is 17.2 E, 62.45 N, its pixels 0.01 by 0.005 degrees: a longitude and a latitude that differ
    Position p = floatFilePoint(14.62, 9.26);
    assertThat(p.longitude()).isCloseTo(17.3512, within(1e-9));
    assertThat(p.latitude()).isCloseTo(62.4012, within(1e-9));
    assertThat(field.height(p.longitude(), p.latitude())).isCloseTo(14.62 + 9.26 / 10, within(1e-6));
    // at a pixel's centre: the pixel's own value
    Position centre = floatFilePoint(3, 7);
    assertThat(field.height(centre.longitude(), centre.latitude())).isCloseTo(3.7, within(1e-6));
  }

  @Test
  void theHalfPixelAtTheEdgeTakesTheNearestSampleAndFurtherOutThereIsNoData() {
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, GeoTiffRegion.whole(30, 20))));
    Position west = floatFilePoint(-0.4, 5);
    assertThat(field.height(west.longitude(), west.latitude())).as("inside the first pixel, west of its centre").isCloseTo(0.5, within(1e-6));
    Position tooFarWest = floatFilePoint(-0.6, 5);
    assertThat(field.height(tooFarWest.longitude(), tooFarWest.latitude())).isNaN();
    Position south = floatFilePoint(5, 19.4);
    assertThat(field.height(south.longitude(), south.latitude())).isCloseTo(5 + 1.9, within(1e-6));
    Position tooFarSouth = floatFilePoint(5, 19.6);
    assertThat(field.height(tooFarSouth.longitude(), tooFarSouth.latitude())).isNaN();
    assertThat(field.height(18.0, 62.4)).as("east of the file").isNaN();
  }

  @Test
  void theNoDataPixelAndEveryHeightThatNeedsItIsNoData() {
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, GeoTiffRegion.whole(30, 20))));
    Position atIt = floatFilePoint(29, 19); // the last pixel is -9999, the file's GDAL_NODATA
    assertThat(field.height(atIt.longitude(), atIt.latitude())).isNaN();
    Position near = floatFilePoint(28.5, 18.5);
    assertThat(field.height(near.longitude(), near.latitude())).as("one of the four samples is no data").isNaN();
    Position clear = floatFilePoint(27.5, 18.0);
    assertThat(field.height(clear.longitude(), clear.latitude())).isCloseTo(27.5 + 1.8, within(1e-6));
  }

  @Test
  void aWindowReadEveryThirdPixelHasTheSameHeightsWhereThePixelsAre() {
    // the reader's answer keeps each sampled pixel's centre where the file has it (CR-0056's build note), so the formula still holds
    GeoReference g = info(GeoTiffTestFiles.HEIGHTS_3006_INT16).georeference();
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_3006_INT16, new GeoTiffRegion(0, 0, 50, 40, 3))));
    Position sampled = intFilePoint(g, 6, 3);
    assertThat(field.height(sampled.longitude(), sampled.latitude())).isCloseTo(10 * 6 - 3, within(1e-3));
    Position between = intFilePoint(g, 7.5, 4.5);
    assertThat(field.height(between.longitude(), between.latitude())).isCloseTo(10 * 7.5 - 4.5, within(1e-3));
  }

  @Test
  void aWindowInTwoPartsIsOneRasterAlsoAtTheSeam() {
    GeoReference g = info(GeoTiffTestFiles.HEIGHTS_3006_INT16).georeference();
    GeoTiffResult.Raster upper = window(GeoTiffTestFiles.HEIGHTS_3006_INT16, new GeoTiffRegion(0, 0, 50, 12, 3)); // rows 0, 3, 6, 9
    GeoTiffResult.Raster lower = window(GeoTiffTestFiles.HEIGHTS_3006_INT16, new GeoTiffRegion(0, 12, 50, 28, 3)); // rows 12, 15, ... 39
    WindowField parts = new WindowField(List.of(lower, upper)); // in any order
    WindowField whole = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_3006_INT16, new GeoTiffRegion(0, 0, 50, 40, 3))));
    for (double v : new double[] {1.0, 2.9, 8.99, 9.0, 10.5, 11.9, 12.0, 20.4, 38.0}) {
      Position p = intFilePoint(g, 10.3, v);
      assertThat(parts.height(p.longitude(), p.latitude())).as("row " + v).isCloseTo(whole.height(p.longitude(), p.latitude()), within(1e-6));
      assertThat(parts.height(p.longitude(), p.latitude())).as("row " + v).isCloseTo(10 * 10.3 - v, within(1e-3));
    }
  }

  /**
   * A read of the FLOAT32 file with a step above 1 keeps the fractions. SDK 1.10.0's first reader cut the samples to
   * whole numbers (the JDK's TIFF reader does it when it subsamples; the finding of 2026-11-24); it now reads float
   * windows at full resolution and subsamples them itself.
   */
  @Test
  void aFloatWindowReadEveryThirdPixelKeepsTheFractions() {
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, new GeoTiffRegion(0, 0, 30, 20, 3))));
    Position sampled = floatFilePoint(6, 3);
    assertThat(field.height(sampled.longitude(), sampled.latitude())).isCloseTo(6.3, within(1e-6));
    Position between = floatFilePoint(7.5, 4.5);
    assertThat(field.height(between.longitude(), between.latitude())).isCloseTo(7.5 + 0.45, within(1e-6));
  }

  // ---------------------------------------------------------------- the integer file: EPSG:3006, height = 10 column - row, pixel (0, 0) no data

  @Test
  void aSweref99File25MetresApartGivesTheFormulasHeightAtAPositionFromItsGeoreference() {
    GeoTiffResult.Info info = info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    GeoReference g = info.georeference();
    assertThat(g.crs()).isEqualTo(GeoReference.Crs.EPSG_3006);
    assertThat(info.noData()).isEqualTo(-32768.0);
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_3006_INT16, GeoTiffRegion.whole(50, 40))));
    // a point in the file's own samples (12.25, 7.5): the pixel coordinates are the samples' + 0.5
    Position p = g.toWgs84(12.25 + 0.5, 7.5 + 0.5);
    assertThat(p.longitude()).as("near Sundsvall: a longitude that is not the latitude").isBetween(16.5, 18.0);
    assertThat(p.latitude()).isBetween(62.0, 63.0);
    assertThat(field.height(p.longitude(), p.latitude())).isCloseTo(10 * 12.25 - 7.5, within(1e-3));
    Position atNoData = g.toWgs84(0.5, 0.5);
    assertThat(field.height(atNoData.longitude(), atNoData.latitude())).as("pixel (0, 0) is -32768").isNaN();
    Position far = g.toWgs84(80, 10);
    assertThat(field.height(far.longitude(), far.latitude())).as("east of the file").isNaN();
  }

  @Test
  void theLatticeThatSpeedsUpEpsg3006GivesThePixelToWithinAFewMillimetres() {
    // a 2 m file of 1 200 pixels (2.4 km) and one of 5 000 pixels of 5 m (25 km): the lattice has a point every 200 m or so
    for (int[] shape : new int[][] {{1_200, 2}, {5_000, 5}}) {
      int pixels = shape[0];
      int metres = shape[1];
      String file = "lattice-" + pixels + ".tif";
      write(file, DataBuffer.TYPE_SHORT, pixels, 8, 3006, 615_000, 6_923_000, metres, metres, null, (c, r) -> 100); // a thin file: only its georeference matters
      GeoTiffResult.Raster raster = window(file, GeoTiffRegion.whole(pixels, 8));
      WindowField field = new WindowField(List.of(raster));
      GeoReference g = raster.georeference();
      double[] box = field.box();
      double worst = 0;
      java.util.Random random = new java.util.Random(17);
      for (int i = 0; i < 2_000; i++) {
        double lon = box[0] + (box[2] - box[0]) * random.nextDouble();
        double lat = box[1] + (box[3] - box[1]) * random.nextDouble();
        GeoReference.Pixel exact = g.toPixel(Position.of(lon, lat));
        GeoReference.Pixel fast = field.pixelOf(lon, lat);
        worst = Math.max(worst, Math.max(Math.abs(exact.column() - fast.column()), Math.abs(exact.row() - fast.row())) * metres);
      }
      assertThat(worst).as("the largest error in metres over a file of " + pixels + " pixels of " + metres + " m").isLessThan(0.005); // millimetres: a thousandth of a 5 m pixel
    }
  }

  @Test
  void aFloatNoDataValueWrittenAsDecimalTextIsNoDataAlsoWhenTheFloatWidenedToADoubleDiffersFromIt() {
    // GDAL_NODATA "-3.4028235e+38" is the double -3.4028235E38; the float of that value widened to a double is -3.4028234663852886E38
    write("float-nodata.tif", DataBuffer.TYPE_FLOAT, 20, 20, 4326, 17, 62, 0.01, 0.005, "-3.4028235e+38", (c, r) -> c == 10 && r == 10 ? -Float.MAX_VALUE : 5);
    GeoTiffResult.Raster raster = window("float-nodata.tif", GeoTiffRegion.whole(20, 20));
    assertThat(raster.noData()).isNotEqualTo((double) -Float.MAX_VALUE);
    WindowField field = new WindowField(List.of(raster));
    Position atIt = Position.of(17 + 10.5 * 0.01, 62 - 10.5 * 0.005);
    assertThat(field.height(atIt.longitude(), atIt.latitude())).isNaN();
    Position beside = Position.of(17 + 4.5 * 0.01, 62 - 4.5 * 0.005);
    assertThat(field.height(beside.longitude(), beside.latitude())).isEqualTo(5);
  }

  @Test
  void theBoxOfTheWindowsIsTheBoxOfTheFile() {
    GeoTiffResult.Info info = info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    GeoFile file = GeoFile.of(info);
    WindowField field = new WindowField(List.of(window(GeoTiffTestFiles.HEIGHTS_3006_INT16, GeoTiffRegion.whole(50, 40))));
    double[] box = field.box();
    assertThat(box[0]).isCloseTo(file.west(), within(1e-6));
    assertThat(box[1]).isCloseTo(file.south(), within(1e-6));
    assertThat(box[2]).isCloseTo(file.east(), within(1e-6));
    assertThat(box[3]).isCloseTo(file.north(), within(1e-6));
    assertThat(file.spacingMetres()).isEqualTo(25);
    assertThat(file.contains((box[0] + box[2]) / 2, (box[1] + box[3]) / 2)).isTrue();
    assertThat(file.contains(box[0] - 0.01, (box[1] + box[3]) / 2)).isFalse();
  }

  // ---------------------------------------------------------------- the sources layered

  @Test
  void theFinestSourceThatHasAHeightGivesItAndACoarserOneIsSaid() {
    HeightField fine = (lon, lat) -> lon < 17.5 ? 500 : Double.NaN;
    HeightField coarse = (lon, lat) -> 100;
    LayeredField field = new LayeredField(List.of(new LayeredField.Layer(coarse, 90, null), new LayeredField.Layer(fine, 2, new double[] {17.0, 62.0, 17.5, 63.0})), 2);
    assertThat(field.height(17.3, 62.4)).isEqualTo(500);
    assertThat(field.usedCoarser()).as("only the fine source so far").isFalse();
    assertThat(field.height(17.6, 62.4)).as("east of the fine source's box").isEqualTo(100);
    assertThat(field.usedCoarser()).isTrue();
  }

  @Test
  void aSourceAtTheRastersOwnSpacingIsNotCoarserData() {
    HeightField a = (lon, lat) -> Double.NaN;
    HeightField b = (lon, lat) -> 7;
    LayeredField field = new LayeredField(List.of(new LayeredField.Layer(a, 30, null), new LayeredField.Layer(b, 30.9, null)), 30.9);
    assertThat(field.height(17.3, 62.4)).isEqualTo(7);
    assertThat(field.usedCoarser()).isFalse();
  }

  @Test
  void spacingsAreWrittenInWholeMetresFromTenAndToOneDecimalBelow() {
    assertThat(GeoFile.spacing(2.0)).isEqualTo("2 m");
    assertThat(GeoFile.spacing(2.5)).isEqualTo("2.5 m");
    assertThat(GeoFile.spacing(30.9)).isEqualTo("31 m");
    assertThat(GeoFile.spacing(555.975)).isEqualTo("556 m");
  }
}
