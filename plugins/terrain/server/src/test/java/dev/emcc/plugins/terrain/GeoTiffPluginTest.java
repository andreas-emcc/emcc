package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.User;
import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.FakeFolders;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.GeoTiffTestFiles;
import dev.emcc.sdk.testkit.LogEntry;
import dev.emcc.sdk.testkit.TestJson;
import dev.emcc.sdk.worker.WorkerRef;
import java.awt.image.DataBuffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * GeoTIFF height data beside DTED (the brief's function 13, M10's plan N1), through the endpoints
 * with the test kit's fake context and fake folders: criteria 21 (read), 22 (skipped files), 23 (the
 * finest source), 24 (the cap), 25 (windows) and 26 (without ECore's calls). The folder is wrapped to
 * record the calls and their regions, to make a GeoTIFF call throw or answer {@code TOO_LARGE}. Every
 * position has a latitude different from its longitude.
 */
class GeoTiffPluginTest {

  private static final User ALICE = new User("alice", "Alice", Set.of(TerrainPlugin.PERMISSION), false);

  /** 2 m files in EPSG:3006: the top-left corner at E 615 000 N 6 923 000, near Sundsvall (17.2 E, 62.5 N). */
  private static final GeoReference PLATEAU = new GeoReference(GeoReference.Crs.EPSG_3006, 400, 400, 615_000, 6_923_000, 2, 2, null);

  private static final GeoReference BIG = new GeoReference(GeoReference.Crs.EPSG_3006, 1_200, 1_200, 615_000, 6_923_000, 2, 2, null);

  @TempDir
  Path folder;

  private FakePluginContext ctx;
  private RecordingFolder recording;

  // ---------------------------------------------------------------- helpers

  /** The plugin's folder, as the test sees it: its GeoTIFF calls recorded, or made to fail. */
  private static final class RecordingFolder implements LocalFolder {
    private final LocalFolder inner;
    final List<String> windowPaths = new ArrayList<>();
    /** The ECore of before SDK 1.10.0 part 3: the calls throw. */
    boolean throwing;
    /** Files whose window reads are answered TOO_LARGE. */
    final Set<String> tooLarge = new HashSet<>();
    /** Files whose window reads are answered UNSUPPORTED, as the JDK's reader does for a 16-bit file with a predictor. */
    final Set<String> unsupported = new HashSet<>();

    RecordingFolder(LocalFolder inner) {
      this.inner = inner;
    }

    @Override
    public String id() {
      return inner.id();
    }

    @Override
    public <M extends Message> void list(String relativeDir, Duration timeout, WorkerRef<M> target, Function<FolderResult, ? extends M> toMessage) {
      inner.list(relativeDir, timeout, target, toMessage);
    }

    @Override
    public <M extends Message> void read(String relativePath, long offset, int length, Duration timeout, WorkerRef<M> target, Function<FolderResult, ? extends M> toMessage) {
      inner.read(relativePath, offset, length, timeout, target, toMessage);
    }

    @Override
    public <M extends Message> void geoTiffInfo(String relativePath, Duration timeout, WorkerRef<M> target, Function<GeoTiffResult, ? extends M> toMessage) {
      if (throwing) {
        throw new UnsupportedOperationException("no GeoTIFF calls in this ECore");
      }
      inner.geoTiffInfo(relativePath, timeout, target, toMessage);
    }

    @Override
    public <M extends Message> void readGeoTiff(
        String relativePath, GeoTiffRegion region, Duration timeout, WorkerRef<M> target, Function<GeoTiffResult, ? extends M> toMessage) {
      if (throwing) {
        throw new UnsupportedOperationException("no GeoTIFF calls in this ECore");
      }
      windowPaths.add(relativePath);
      if (tooLarge.contains(relativePath)) {
        target.send(toMessage.apply(new GeoTiffResult.Failed(relativePath, GeoTiffResult.Reason.TOO_LARGE, "the region needs more bytes of strips decoded than the limit")));
        return;
      }
      if (unsupported.contains(relativePath)) {
        target.send(toMessage.apply(new GeoTiffResult.Failed(relativePath, GeoTiffResult.Reason.UNSUPPORTED, "the JDK's TIFF reader cannot decode it")));
        return;
      }
      inner.readGeoTiff(relativePath, region, timeout, target, toMessage);
    }
  }

  private JsonObject settings(Object... overrides) {
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString()));
    for (int i = 0; i < overrides.length; i += 2) {
      settings = settings.with((String) overrides[i], JsonNumber.of(((Number) overrides[i + 1]).longValue()));
    }
    return settings;
  }

  private void start(Object... overrides) {
    startWith(Planner.PART_BYTES, false, overrides);
  }

  private void startWith(int partBytes, boolean throwing, Object... overrides) {
    ctx = FakePluginContext.builder(Manifest.id()).serverServices(Manifest.serverServices()).settings(settings(overrides)).folder("heights", folder).build();
    TerrainPlugin plugin = new TerrainPlugin(f -> {
      recording = new RecordingFolder(f);
      recording.throwing = throwing;
      return recording;
    }, partBytes);
    plugin.init(ctx);
    plugin.start();
    ctx.runUntilIdle();
  }

  private static JsonArray position(double lon, double lat) {
    return JsonArray.of(JsonNumber.of(lon), JsonNumber.of(lat));
  }

  private JsonObject answer(FakeHttpExchange exchange, int status) {
    ctx.runUntilIdle();
    assertThat(exchange.reply().status()).as(exchange.reply().body().toUtf8()).isEqualTo(status);
    return (JsonObject) TestJson.parse(exchange.reply().body().toUtf8());
  }

  private JsonObject status() {
    return answer(ctx.call("/status", ALICE), 200);
  }

  private FakeHttpExchange heightMap(Position centre, double radius) {
    return heightMap(centre.longitude(), centre.latitude(), radius);
  }

  private FakeHttpExchange heightMap(double lon, double lat, double radius) {
    return ctx.post("/heightmap", JsonObject.builder().put("center", position(lon, lat)).put("radius", JsonNumber.of(radius)).build(), ALICE);
  }

  private FakeHttpExchange viewshed(Position observer, double range) {
    return ctx.post("/viewshed", JsonObject.builder()
        .put("observer", position(observer.longitude(), observer.latitude())).put("observerHeight", JsonNumber.of(2)).put("targetHeight", JsonNumber.of(2))
        .put("maxRange", JsonNumber.of(range)).build(), ALICE);
  }

  private static double number(JsonObject body, String name) {
    return body.getNumber(name).doubleValue();
  }

  private static boolean flag(JsonObject body, String name) {
    return ((JsonBoolean) body.get(name)).value();
  }

  private static double[] positionOf(JsonValue value) {
    JsonArray a = (JsonArray) value;
    return new double[] {((JsonNumber) a.get(0)).doubleValue(), ((JsonNumber) a.get(1)).doubleValue()};
  }

  private List<String> warnings() {
    return ctx.logEntries().stream().filter(e -> e.level() == LogEntry.Level.WARN).map(LogEntry::message).toList();
  }

  /** The height of the float test file (EPSG:4326, corner 17.2 E 62.45 N, pixels 0.01 by 0.005 degrees) at a position: column + row / 10, in its own samples. */
  private static double floatFormula(double lon, double lat) {
    double u = (lon - 17.2) / 0.01 - 0.5;
    double v = (62.45 - lat) / 0.005 - 0.5;
    return u + v / 10;
  }

  /** The column of a position in the samples of a file (whole numbers are the pixels' centres). */
  private static double sampleColumn(GeoReference g, double[] position) {
    return g.toPixel(Position.of(position[0], position[1])).column() - 0.5;
  }

  /** A one-band file of the given type, tiled 256 by 256, with its top-left corner at (x, y) in EPSG:4326 (degrees) or EPSG:3006 (metres): the SDK's public writer. */
  private void writeTiff(String name, int type, int width, int height, int epsg, double x, double y, double pixelWidth, double pixelHeight, GeoTiffTestFiles.Values values) {
    boolean geographic = epsg == 4326;
    GeoTiffTestFiles.write(folder.resolve(name), GeoTiffTestFiles.grey(type, width, height, values), 256, -1, null, GeoTiffTestFiles.keys(geographic ? 2 : 1, 1, epsg, null),
        GeoTiffTestFiles.tiepoint(0, 0, x, y), GeoTiffTestFiles.scale(pixelWidth, pixelHeight), null, null);
  }

  /** The regions of the plugin's {@code readGeoTiff} calls, in order, as the fake folders recorded them. */
  private List<GeoTiffRegion> regions() {
    return ctx.folders().calls().stream().filter(c -> c.operation().equals("readGeoTiff")).map(FakeFolders.Call::region).toList();
  }

  /** The paths of the plugin's calls of one operation, in order, as the fake folders recorded them. */
  private List<String> paths(String operation) {
    return ctx.folders().calls().stream().filter(c -> c.operation().equals(operation)).map(FakeFolders.Call::path).toList();
  }

  /** A 400 by 400 file of 2 m pixels (800 m square) of 32-bit floats, 500 m and up to 540 m: height = 500 + column / 10. */
  private void plateau() {
    writeTiff("plateau-2m.tif", DataBuffer.TYPE_FLOAT, 400, 400, 3006, 615_000, 6_923_000, 2, 2, (c, r) -> 500 + c / 10.0);
  }

  /** A 1 200 by 1 200 file of 2 m pixels (2.4 km square) of 16-bit integers: height = 100 + column / 20 m. */
  private void big() {
    writeTiff("big-2m.tif", DataBuffer.TYPE_SHORT, 1_200, 1_200, 3006, 615_000, 6_923_000, 2, 2, (c, r) -> 100 + c / 20);
  }

  // ---------------------------------------------------------------- criterion 21: read

  @Test
  void criterion21TheTestFilesAreIndexedAndTheirHeightsAreTheFormulasAtPointsWhereLatitudeDiffersFromLongitude() {
    GeoTiffTestFiles.writeAll(folder);
    start();

    JsonObject status = status();
    assertThat(status.getString("state")).isEqualTo("ready");
    assertThat(number(status, "geoTiffFiles")).isEqualTo(3); // 3006 int16, 4326 float32, 4326 uint16 with PixelIsPoint
    assertThat(number(status, "skipped")).isEqualTo(4); // two RGB files, the rotated one and the one without a georeference
    assertThat(number(status, "geoTiffFinest")).isEqualTo(25);
    assertThat(flag(status, "geoTiffUnavailable")).isFalse();
    assertThat(number(status, "cells")).as("no DTED cell").isZero();
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.OK);
    assertThat(Manifest.heightLine(ctx.effectiveStatus().detail())).isEqualTo("Height data: 0 cells (level 2: 0, level 1: 0, level 0: 0), 3 GeoTIFF files (finest 25 m); 4 files skipped, see the log");
    // every call is the SDK's: a listing, or geoTiffInfo of a file of the listing; the plugin read no byte itself
    assertThat(ctx.folders().calls()).allSatisfy(c -> assertThat(c.operation()).isIn("list", "geoTiffInfo"));
    assertThat(paths("geoTiffInfo")).containsExactlyInAnyOrderElementsOf(GeoTiffTestFiles.ALL);

    // the float file: 30 x 20 pixels of 0.01 by 0.005 degrees from 17.2 E 62.45 N, height = column + row / 10 at the pixels' centres.
    // A circle of 1 km round 17.35 E 62.40 N holds the 3 x 3 nodes of the file's own grid round it: 17.34 to 17.36 E, 62.395 to 62.405 N
    JsonObject map = answer(heightMap(17.35, 62.40, 1_000), 200);
    assertThat(map.getString("source")).isEqualTo("GeoTIFF 556 m");
    assertThat(map.get("level")).isEqualTo(JsonNull.INSTANCE);
    assertThat(number(map, "spacing")).isEqualTo(556);
    double[] highest = positionOf(map.getObject("highest").get("position"));
    assertThat(highest[0]).isCloseTo(17.36, within(1e-9));
    assertThat(highest[1]).isCloseTo(62.395, within(1e-9));
    assertThat(number(map.getObject("highest"), "height")).isCloseTo(floatFormula(17.36, 62.395), within(1e-3)).isCloseTo(16.55, within(1e-3));
    assertThat(number(map, "lowest")).isCloseTo(floatFormula(17.34, 62.405), within(1e-3)).isCloseTo(14.35, within(1e-3));
    assertThat(flag(map, "partlyWithoutData")).isFalse();
    assertThat(number(map, "cells")).as("one file read").isEqualTo(1);
    assertThat(paths("readGeoTiff")).containsOnly(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32);
  }

  @Test
  void criterion21ASweref99FileIsReadAtItsOwnSpacing() {
    GeoTiffTestFiles.writeAll(folder);
    start();
    // the 3006 file: 50 x 40 pixels of 25 m from E 615 000 N 6 923 000, height = 10 column - row, pixel (0, 0) no data (-32768)
    GeoReference g = new GeoReference(GeoReference.Crs.EPSG_3006, 50, 40, 615_000, 6_923_000, 25, 25, 5613);
    Position centre = g.toWgs84(25, 20);
    assertThat(centre.longitude()).isNotEqualTo(centre.latitude());

    JsonObject map = answer(heightMap(centre, 200), 200);
    assertThat(map.getString("source")).isEqualTo("GeoTIFF 25 m");
    assertThat(number(map, "spacing")).isEqualTo(25);
    double[] highest = positionOf(map.getObject("highest").get("position"));
    GeoReference.Pixel at = g.toPixel(Position.of(highest[0], highest[1]));
    assertThat(number(map.getObject("highest"), "height")).isCloseTo(10 * (at.column() - 0.5) - (at.row() - 0.5), within(1e-3));
    assertThat(flag(map, "partlyWithoutData")).isFalse();
    assertThat(number(map, "cells")).isEqualTo(1);
  }

  @Test
  void criterion21TheFilesAreThoseWithTheExtensionTifOrTiffInAnyCaseInTheFolderAndTheFirstLevelOfItsSubfolders() throws IOException {
    Path made = Files.createDirectories(folder.resolveSibling(folder.getFileName() + "-made"));
    GeoTiffTestFiles.writeAll(made);
    Path model = made.resolve(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32);
    Files.copy(model, folder.resolve("a.tif"));
    Files.copy(model, Files.createDirectories(folder.resolve("sub")).resolve("b.TIFF"));
    Files.copy(model, Files.createDirectories(folder.resolve("e017")).resolve("n62.Tif"));
    Files.copy(model, Files.createDirectories(folder.resolve("sub").resolve("deeper")).resolve("c.tif")); // one level too deep
    Files.writeString(folder.resolve("notes.txt"), "not a height file");
    start();
    assertThat(paths("geoTiffInfo")).containsExactlyInAnyOrder("a.tif", "sub/b.TIFF", "e017/n62.Tif");
    assertThat(number(status(), "geoTiffFiles")).isEqualTo(3);
    assertThat(number(status(), "skipped")).isZero();
  }

  @Test
  void criterion21ManyFilesAreIndexedAndAWaitForAFreePlaceIsNeverLoggedAsAFailure() throws IOException {
    Path made = Files.createDirectories(folder.resolveSibling(folder.getFileName() + "-made"));
    GeoTiffTestFiles.writeAll(made);
    for (int i = 0; i < 20; i++) {
      Files.copy(made.resolve(GeoTiffTestFiles.POINT_4326_UINT16), folder.resolve("f" + i + ".tif"));
    }
    start();
    assertThat(number(status(), "geoTiffFiles")).isEqualTo(20);
    assertThat(warnings()).as("a BUSY answer is waited out, never logged as a failure of the file").isEmpty();
  }

  // ---------------------------------------------------------------- criterion 22: skipped files

  @Test
  void criterion22AnOrthophotoARotatedFileAndOneWithoutAGeoreferenceAreSkippedEachWithItsReasonInTheLog() {
    GeoTiffTestFiles.writeAll(folder);
    start();
    List<String> warnings = warnings();
    assertThat(warnings).anyMatch(m -> m.contains(GeoTiffTestFiles.ORTHO_4326_RGB) && m.contains("not a height model") && m.contains("3 bands"));
    assertThat(warnings).anyMatch(m -> m.contains(GeoTiffTestFiles.ORTHO_3006_RGB) && m.contains("not a height model"));
    assertThat(warnings).anyMatch(m -> m.contains(GeoTiffTestFiles.ROTATED) && m.contains("ROTATED"));
    assertThat(warnings).anyMatch(m -> m.contains(GeoTiffTestFiles.PLAIN) && m.contains("NOT_GEOTIFF"));
    assertThat(number(status(), "skipped")).isEqualTo(4);
  }

  @Test
  void criterion22AFileTheReaderAnswersTooLargeForIsSkippedAndTheRequestIsAnsweredWithoutIt() throws IOException {
    GeoTiffTestFiles.writeAll(folder);
    for (String other : GeoTiffTestFiles.ALL) {
      if (!other.equals(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32)) {
        Files.delete(folder.resolve(other));
      }
    }
    start();
    assertThat(number(status(), "geoTiffFiles")).isEqualTo(1);
    recording.tooLarge.add(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32);

    // the request that found it out is planned again without the file: nothing else has height data there
    JsonObject refused = answer(heightMap(17.35, 62.40, 1_000), 404);
    assertThat(refused.getString("error")).contains("no height data at the circle's centre");
    assertThat(warnings()).anyMatch(m -> m.contains("skipped " + GeoTiffTestFiles.HEIGHTS_4326_FLOAT32) && m.contains("TOO_LARGE"));
    JsonObject status = status();
    assertThat(number(status, "geoTiffFiles")).isZero();
    assertThat(number(status, "skipped")).isEqualTo(1);
    assertThat(Manifest.heightLine(ctx.effectiveStatus().detail())).isEqualTo("Height data: 0 cells (level 2: 0, level 1: 0, level 0: 0); 1 files skipped, see the log");
    assertThat(answer(heightMap(17.35, 62.40, 1_000), 404).getString("error")).contains("no height data");
  }

  @Test
  void criterion22AFileTheReaderCannotDecodeIsSkippedAndTheRequestIsServedByAnotherFileOfTheSameGround() throws IOException {
    // two files of the same ground, the first by name one the reader cannot decode (a Deflate file with a predictor, say)
    Path made = Files.createDirectories(folder.resolveSibling(folder.getFileName() + "-made"));
    GeoTiffTestFiles.writeAll(made);
    Files.copy(made.resolve(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32), folder.resolve("a-broken.tif"));
    Files.copy(made.resolve(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32), folder.resolve("b-good.tif"));
    start();
    assertThat(number(status(), "geoTiffFiles")).isEqualTo(2);
    recording.unsupported.add("a-broken.tif");

    JsonObject map = answer(heightMap(17.35, 62.40, 1_000), 200);
    assertThat(map.getString("source")).isEqualTo("GeoTIFF 556 m");
    assertThat(number(map.getObject("highest"), "height")).isCloseTo(16.55, within(1e-3));
    assertThat(recording.windowPaths).containsExactly("a-broken.tif", "b-good.tif");
    assertThat(warnings()).anyMatch(m -> m.contains("skipped a-broken.tif") && m.contains("UNSUPPORTED"));
    JsonObject status = status();
    assertThat(number(status, "geoTiffFiles")).isEqualTo(1);
    assertThat(number(status, "skipped")).isEqualTo(1);
  }

  // ---------------------------------------------------------------- criterion 23: the finest source

  @Test
  void criterion23APointInsideTheTwoMetreFileTakesItsHeightAndOneOutsideTheDted() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 100);
    plateau();
    start();
    assertThat(number(status(), "geoTiffFiles")).isEqualTo(1);
    assertThat(number(status(), "cells")).isEqualTo(1);

    // inside: a circle of 300 m round the file's middle
    Position middle = PLATEAU.toWgs84(200, 200);
    assertThat(middle.longitude()).isBetween(17.0, 18.0);
    assertThat(middle.latitude()).isBetween(62.0, 63.0);
    JsonObject inside = answer(heightMap(middle, 300), 200);
    assertThat(inside.getString("source")).isEqualTo("GeoTIFF 2 m");
    assertThat(number(inside, "spacing")).isEqualTo(2);
    assertThat(inside.get("level")).isEqualTo(JsonNull.INSTANCE);
    assertThat(number(inside, "lowest")).isBetween(500.0, 541.0);
    assertThat(number(inside.getObject("highest"), "height")).isBetween(500.0, 541.0);
    double[] highest = positionOf(inside.getObject("highest").get("position"));
    assertThat(number(inside.getObject("highest"), "height")).isCloseTo(500 + sampleColumn(PLATEAU, highest) / 10, within(1e-3));
    assertThat(flag(inside, "partlyFromCoarser")).as("the whole circle is inside the file").isFalse();
    assertThat(number(inside, "cells")).as("the DTED cell covers no ground the file does not").isEqualTo(1);

    // outside, 3 km east of the file's edge: the DTED's heights, 100 m, at its own spacing
    JsonObject outside = answer(heightMap(PLATEAU.toWgs84(1_900, 200), 300), 200);
    assertThat(outside.getString("source")).isEqualTo("DTED level 2");
    assertThat(number(outside, "level")).isEqualTo(2);
    assertThat(number(outside, "spacing")).isEqualTo(30.9);
    assertThat(number(outside, "lowest")).isEqualTo(100);
    assertThat(number(outside.getObject("highest"), "height")).isEqualTo(100);
    assertThat(flag(outside, "partlyFromCoarser")).isFalse();
    assertThat(number(outside, "cells")).isEqualTo(1);
  }

  @Test
  void criterion23ARangeThatLeavesTheFileUsesTheDtedBeyondItAndSaysPartlyFromCoarserData() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 100);
    plateau();
    start();

    // a circle at the file's east edge: half on the plateau (500 to 540 m), half on the DTED (100 m)
    Position edge = PLATEAU.toWgs84(399, 200);
    JsonObject map = answer(heightMap(edge, 300), 200);
    assertThat(map.getString("source")).isEqualTo("GeoTIFF 2 m");
    assertThat(number(map, "spacing")).isEqualTo(2);
    assertThat(number(map, "lowest")).isEqualTo(100);
    assertThat(number(map.getObject("highest"), "height")).isBetween(530.0, 541.0);
    assertThat(flag(map, "partlyFromCoarser")).isTrue();
    assertThat(flag(map, "partlyWithoutData")).isFalse();
    assertThat(number(map, "cells")).as("the file and the DTED cell").isEqualTo(2);

    // a viewshed from near the edge: the 2 m spacing, and its range leaves the file
    JsonObject viewshed = answer(viewshed(PLATEAU.toWgs84(380, 200), 500), 200);
    assertThat(viewshed.getString("source")).isEqualTo("GeoTIFF 2 m");
    assertThat(number(viewshed, "spacing")).isEqualTo(2);
    assertThat(flag(viewshed, "partlyFromCoarser")).isTrue();
    assertThat(number(viewshed, "cells")).isEqualTo(2);

    // from the middle with a short range it does not
    JsonObject near = answer(viewshed(PLATEAU.toWgs84(200, 200), 100), 200);
    assertThat(flag(near, "partlyFromCoarser")).isFalse();
    assertThat(number(near, "cells")).isEqualTo(1);
  }

  @Test
  void criterion23ADtedLevelAlsoFillsInWhereTheFinerLevelHasNoCellAndSaysPartlyFromCoarserData() {
    DtedFiles.write(folder, 2, 18, 59, (c, r) -> 100); // the observer's cell, level 2
    DtedFiles.write(folder, 1, 19, 59, (c, r) -> 200); // the next cell east, level 1 only
    start();
    JsonObject answer = answer(viewshed(Position.of(18.95, 59.4), 8_000), 200);
    assertThat(answer.getString("source")).isEqualTo("DTED level 2");
    assertThat(flag(answer, "partlyFromCoarser")).isTrue();
    assertThat(flag(answer, "partlyWithoutData")).as("level 1 covers the ground east of the level 2 cell").isFalse();
    assertThat(number(answer, "cells")).isEqualTo(2);
  }

  @Test
  void criterion23OfTwoFilesOfOneSpacingTheFirstByPathGivesTheHeightWhereTheyOverlap() {
    // two files of 400 x 400 pixels of 0.0001 by 0.00005 degrees, the second 0.02 degrees east of the first: a overlaps b from 17.32 to 17.34 E
    writeTiff("a-first.tif", DataBuffer.TYPE_SHORT, 400, 400, 4326, 17.30, 62.40, 0.0001, 0.00005, (c, r) -> 100);
    writeTiff("b-second.tif", DataBuffer.TYPE_SHORT, 400, 400, 4326, 17.32, 62.40, 0.0001, 0.00005, (c, r) -> 200);
    start();
    // a circle on a's eastern edge: its west half is in the overlap, its east half in b alone
    JsonObject map = answer(heightMap(17.34, 62.39, 300), 200);
    assertThat(number(map, "cells")).isEqualTo(2);
    assertThat(number(map.getObject("highest"), "height")).isEqualTo(200);
    assertThat(number(map, "lowest")).as("the overlap is a's: b's 200 m would give no 100 m at all, since a alone is further west").isEqualTo(100);
  }

  // ---------------------------------------------------------------- criterion 24: the cap

  @Test
  void criterion24ARangeThatNeedsMoreCellsThanTheCapAtTwoMetresUsesEveryFourthPixelAndSaysSo() {
    big();
    start("maxCells", 100_000);
    JsonObject answer = answer(viewshed(BIG.toWgs84(600, 600), 1_000), 200);
    assertThat(answer.getString("source")).isEqualTo("GeoTIFF 8 m");
    assertThat(number(answer, "spacing")).isEqualTo(8);
    assertThat(number(answer, "heightCells")).isLessThanOrEqualTo(100_000);
    JsonArray notes = (JsonArray) answer.get("notes");
    assertThat(notes.size()).isEqualTo(1);
    String note = ((JsonString) notes.get(0)).value();
    assertThat(note).startsWith("Every 4th pixel of the 2 m GeoTIFF (8 m) is used: the 2 m GeoTIFF needs ").endsWith(" height cells within the range, the cap is 100000.");
    // and it read it so: a window with a step of 4
    assertThat(regions()).isNotEmpty().allSatisfy(r -> assertThat(r.step()).isEqualTo(4));

    // within the cap it is 2 m, and says nothing
    JsonObject fine = answer(viewshed(BIG.toWgs84(600, 600), 200), 200);
    assertThat(fine.getString("source")).isEqualTo("GeoTIFF 2 m");
    assertThat((JsonArray) fine.get("notes")).isEqualTo(new JsonArray(List.of()));
  }

  // ---------------------------------------------------------------- criterion 25: windows

  @Test
  void criterion25AViewshedReadsOnlyTheWindowItsRangeNeedsAndAnotherOfTheSameRangeReadsNothing() {
    big();
    start();
    JsonObject first = answer(viewshed(BIG.toWgs84(600, 600), 300), 200);
    assertThat(first.getString("source")).isEqualTo("GeoTIFF 2 m");
    // a range of 300 m is 150 pixels each way, 300 across, and a sample more on each side; the grid of EPSG:3006 is turned about 2 degrees
    // against the meridians, which widens the box of the window to about 322: far from the whole file of 1 200
    assertThat(regions()).hasSize(1);
    GeoTiffRegion window = regions().get(0);
    assertThat(window.step()).isEqualTo(1);
    assertThat(window.width()).isBetween(300, 340);
    assertThat(window.height()).isBetween(300, 340);
    assertThat(window.x()).isBetween(420, 460);
    assertThat(window.y()).isBetween(420, 460);
    assertThat((long) window.outputWidth() * window.outputHeight() * 2).isLessThanOrEqualTo(LocalFolder.MAX_RASTER_BYTES);

    int made = regions().size();
    answer(viewshed(BIG.toWgs84(600, 600), 300), 200);
    assertThat(regions().size()).as("the window is held in the cache").isEqualTo(made);
  }

  @Test
  void criterion25ALargeWindowIsReadInPartsNoneLargerThanTheLimitAndTheResultIsTheSameAsOneRead() {
    big();
    start();
    JsonObject whole = answer(heightMap(BIG.toWgs84(600, 600), 300), 200);
    assertThat(regions()).hasSize(1);
    GeoTiffRegion unsplit = regions().get(0);

    // parts of at most 100 000 bytes: 16-bit samples of a window 300 wide are 600 bytes a row, so 166 rows a part
    startWith(100_000, false);
    JsonObject parts = answer(heightMap(BIG.toWgs84(600, 600), 300), 200);
    assertThat(regions().size()).isGreaterThanOrEqualTo(2);
    assertThat(regions()).allSatisfy(r -> {
      assertThat((long) r.outputWidth() * r.outputHeight() * 2).isLessThanOrEqualTo(100_000);
      assertThat((long) r.outputWidth() * r.outputHeight() * 2).isLessThanOrEqualTo(LocalFolder.MAX_RASTER_BYTES);
    });
    // together they are the window of one read: the same columns, the rows one below the other without a gap
    assertThat(regions()).allSatisfy(r -> {
      assertThat(r.x()).isEqualTo(unsplit.x());
      assertThat(r.width()).isEqualTo(unsplit.width());
    });
    assertThat(regions().stream().mapToInt(GeoTiffRegion::height).sum()).isEqualTo(unsplit.height());
    assertThat(regions().get(0).y()).isEqualTo(unsplit.y());
    assertThat(parts.get("bands")).isEqualTo(whole.get("bands"));
    assertThat(parts.get("highest")).isEqualTo(whole.get("highest"));
    assertThat(parts.get("lowest")).isEqualTo(whole.get("lowest"));
  }

  // ---------------------------------------------------------------- criterion 26: without ECore's calls

  @Test
  void criterion26AnEcoreWithoutTheGeoTiffCallsGivesTheStatusNoteOnceAndDtedAsBefore() {
    GeoTiffTestFiles.writeAll(folder);
    DtedFiles.write(folder, 0, 17, 62, (c, r) -> 100);
    startWith(Planner.PART_BYTES, true);

    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.OK);
    assertThat(Manifest.heightLine(ctx.effectiveStatus().detail())).isEqualTo("Height data: 1 cells (level 2: 0, level 1: 0, level 0: 1); GeoTIFF needs a newer emcc");
    assertThat(warnings().stream().filter(m -> m.contains("GeoTIFF needs a newer emcc"))).as("said once, for all seven files").hasSize(1);
    JsonObject status = status();
    assertThat(flag(status, "geoTiffUnavailable")).isTrue();
    assertThat(number(status, "geoTiffFiles")).isZero();
    assertThat(number(status, "skipped")).as("the files are not skipped, they are not looked at").isZero();
    assertThat(paths("geoTiffInfo")).isEmpty();

    // DTED as before
    JsonObject viewshed = answer(viewshed(Position.of(17.3, 62.4), 3_000), 200);
    assertThat(viewshed.getString("source")).isEqualTo("DTED level 0");
    assertThat(number(viewshed, "level")).isZero();
    assertThat(flag(viewshed, "partlyFromCoarser")).isFalse();
  }
}
