package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.FakeServices;
import dev.emcc.sdk.testkit.TestJson;
import java.awt.image.DataBuffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code GET /heights} (the brief's function 18, criteria 40 to 42): the heights at up to 64 positions for the settings form's position
 * field, a login only. Every position has latitude different from longitude (ADR-0007). The DTED cell is 17 E, 62 N at level 0, the WMS's
 * ground is {@link WmsFixtures#ground}; the two differ by hundreds of metres, so an answer says which source gave it.
 */
class HeightsLookupTest {

  private static final User ALICE = new User("alice", "Alice", Set.of(TerrainPlugin.PERMISSION), false);
  private static final User BOB = new User("bob", "Bob", Set.of(), false);
  private static final User CARL = new User("carl", "Carl", Set.of(), false);

  @TempDir
  Path folder;

  private FakePluginContext ctx;
  private WmsSettings wms;

  // ---------------------------------------------------------------- helpers

  /** The ground of the DTED cell 17 E, 62 N at level 0 (as the service's tests have it): rising to the north and the east. */
  private static double dtedGround(double lon, double lat) {
    return 1000 + 2 * (lon - 17) * 60 + 3 * (lat - 62) * 120;
  }

  private void dted() {
    DtedFiles.write(folder, 0, 17, 62, (c, r) -> 1000 + 2 * c + 3 * r);
  }

  private static JsonObject wmsSetting(UnaryOperator<Map<String, JsonValue>> change) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("enabled", JsonBoolean.TRUE);
    members.put("url", JsonString.of(WmsFixtures.URL));
    members.put("layer", JsonString.of(WmsFixtures.LAYER));
    members.put("byteOrder", JsonString.of("little"));
    members.put("noData", JsonNumber.of(-32768));
    return JsonObject.of(change.apply(members));
  }

  private static JsonObject wmsSetting() {
    return wmsSetting(m -> m);
  }

  /** The plugin with the folder set, the WMS (or none) and its capabilities scripted; nothing is started. */
  private void start(JsonObject wmsSetting, UnaryOperator<JsonObject> more) {
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString()));
    if (wmsSetting != null) {
      settings = settings.with("wms", wmsSetting);
    }
    settings = more.apply(settings);
    ctx = FakePluginContext.builder(Manifest.id()).serverServices(Manifest.serverServices()).settings(settings).folder("heights", folder).build();
    wms = WmsSettings.read(settings);
    if (wmsSetting != null) {
      WmsFixtures.script(ctx, wms.version(), WmsFixtures.capabilities(wms.version(), List.of("EPSG:4326", "EPSG:3006"), List.of("application/bil32"), WmsFixtures.LAYER));
    }
  }

  private void begin() {
    TerrainPlugin plugin = new TerrainPlugin(f -> f, Planner.PART_BYTES, ctx::clock);
    plugin.init(ctx);
    plugin.start();
    ctx.runUntilIdle();
  }

  /** The tiles of the given levels that hold the posts round a point, answered after {@code delay}. */
  private void serve(double lon, double lat, Duration delay, int... levels) {
    WmsFixtures.serve(ctx, wms, false, WmsGrid.Crs.EPSG_4326, lon, lat, 0.001, delay, levels);
  }

  private FakeHttpExchange lookup(String at, User user) {
    return ctx.call("/heights?at=" + at, user);
  }

  /** A lookup answered with 200: its heights, {@code null} for no data. */
  private List<Double> heights(String at, User user) {
    FakeHttpExchange exchange = lookup(at, user);
    ctx.runUntilIdle();
    return heightsOf(exchange);
  }

  private static List<Double> heightsOf(FakeHttpExchange exchange) {
    assertThat(exchange.isAnswered()).as("answered").isTrue();
    assertThat(exchange.reply().status()).as(exchange.reply().body().toUtf8()).isEqualTo(200);
    JsonObject body = (JsonObject) TestJson.parse(exchange.reply().body().toUtf8());
    assertThat(body.members().keySet()).containsExactly("heights");
    List<Double> out = new ArrayList<>();
    JsonArray array = (JsonArray) body.get("heights");
    for (int n = 0; n < array.size(); n++) {
      JsonValue v = array.get(n);
      out.add(v instanceof JsonNull ? null : ((JsonNumber) v).doubleValue());
    }
    return out;
  }

  /** A refusal: its status and its reason. */
  private String refused(String at, int status) {
    FakeHttpExchange exchange = lookup(at, ALICE);
    ctx.runUntilIdle();
    assertThat(exchange.reply().status()).as(at + ": " + exchange.reply().body().toUtf8()).isEqualTo(status);
    return ((JsonObject) TestJson.parse(exchange.reply().body().toUtf8())).getString("error");
  }

  private List<String> maps() {
    return ctx.httpCalls().stream().map(c -> c.uri().toString()).filter(u -> u.contains("REQUEST=GetMap")).toList();
  }

  /** The width in degrees of a tile asked for. */
  private static double tileSpan(String url) {
    String bbox = url.substring(url.indexOf("BBOX=") + 5);
    String[] b = bbox.split(",");
    return Math.abs(Double.parseDouble(b[2]) - Double.parseDouble(b[0]));
  }

  // ---------------------------------------------------------------- criterion 40: the heights

  @Test
  void criterion40TwoPositionsAnswerTheGridsHeightsInOrderAtPointsWhereLatitudeDiffersFromLongitude() {
    dted();
    start(null, s -> s);
    begin();
    List<Double> h = heights("17.31,62.39;17.32,62.40", ALICE);
    assertThat(h).hasSize(2);
    assertThat(h.get(0)).as("17.31 E, 62.39 N").isCloseTo(dtedGround(17.31, 62.39), within(1e-3));
    assertThat(h.get(1)).as("17.32 E, 62.40 N").isCloseTo(dtedGround(17.32, 62.40), within(1e-3));
    assertThat(h.get(0)).isNotEqualTo(h.get(1));
    // the same two points through the service's grid: the corners of a box of 2 x 2 posts, row 0 north
    ServiceData data = answered(17.31, 62.39, 17.32, 62.40);
    float[] posts = posts(data);
    assertThat((double) posts[2]).as("south-west post").isCloseTo(h.get(0), within(1e-3));
    assertThat((double) posts[1]).as("north-east post").isCloseTo(h.get(1), within(1e-3));
    // the order is longitude before latitude: swapped, the position is 62.39 E, 17.31 N, where no source has data
    assertThat(heights("62.39,17.31", ALICE)).containsExactly((Double) null);
    // a position off every source is null, among others that are not
    assertThat(heights("17.31,62.39;40.0,10.0;17.32,62.40", ALICE)).containsExactly(h.get(0), null, h.get(1));
  }

  @Test
  void aPositionOnTheEdgeOfACellAndOneRoundedToAMillimetreAreAnswered() {
    dted();
    start(null, s -> s);
    begin();
    List<Double> h = heights("17.0,62.0;17.5,62.5;+17.5,+62.5", ALICE);
    assertThat(h.get(0)).as("the cell's south-west corner").isCloseTo(dtedGround(17.0, 62.0), within(1e-3));
    assertThat(h.get(1)).isCloseTo(dtedGround(17.5, 62.5), within(1e-3));
    assertThat(h.get(2)).isEqualTo(h.get(1));
    assertThat(h.get(1) * 1000).as("to a millimetre").isEqualTo(Math.rint(h.get(1) * 1000));
  }

  @Test
  void sixtyFourPositionsAreAnsweredInTheirOrderAndSharingTheirCell() {
    dted();
    DtedFiles.write(folder, 0, 18, 62, (c, r) -> 5000 + c + r);
    start(null, s -> s);
    begin();
    StringBuilder at = new StringBuilder();
    List<double[]> points = new ArrayList<>();
    for (int n = 0; n < 64; n++) {
      double lon = n < 32 ? 17.01 + n * 0.0123 : 18.01 + (n - 32) * 0.0111;
      double lat = 62.05 + n * 0.0071;
      points.add(new double[] {lon, lat});
      at.append(n == 0 ? "" : ";").append(lon).append(',').append(lat);
    }
    List<Double> h = heights(at.toString(), ALICE);
    assertThat(h).hasSize(64);
    for (int n = 0; n < 32; n++) {
      assertThat(h.get(n)).as("position " + n).isCloseTo(dtedGround(points.get(n)[0], points.get(n)[1]), within(1e-2));
    }
    for (int n = 32; n < 64; n++) {
      double lon = points.get(n)[0];
      double lat = points.get(n)[1];
      assertThat(h.get(n)).as("position " + n + " in the second cell").isCloseTo(5000 + (lon - 18) * 60 + (lat - 62) * 120, within(1e-2));
    }
  }

  @Test
  void aGeoTiffsHeightIsUsedWhereItHasThePositionAndTheDtedsElsewhere() {
    dted();
    double[] corner = WmsGrid.Crs.EPSG_3006.project(17.22, 62.43);
    dev.emcc.sdk.testkit.GeoTiffTestFiles.write(folder.resolve("flat-30m.tif"), dev.emcc.sdk.testkit.GeoTiffTestFiles.grey(DataBuffer.TYPE_SHORT, 200, 200, (c, r) -> 777), 256, -1, null,
        dev.emcc.sdk.testkit.GeoTiffTestFiles.keys(1, 1, 3006, null), dev.emcc.sdk.testkit.GeoTiffTestFiles.tiepoint(0, 0, corner[0], corner[1]),
        dev.emcc.sdk.testkit.GeoTiffTestFiles.scale(30, 30), null, null);
    start(null, s -> s);
    begin();
    List<Double> h = heights("17.25,62.41;17.9,62.9", ALICE);
    assertThat(h.get(0)).as("the file's, the finest").isCloseTo(777, within(1e-3));
    assertThat(h.get(1)).as("the DTED's, outside the file").isCloseTo(dtedGround(17.9, 62.9), within(1e-2));
  }

  @Test
  void noFolderAtAllAnswersNullForEveryPositionAndTheLookupDoesNotFail() {
    start(null, s -> s.with("heightDataFolder", JsonString.of("")));
    begin();
    assertThat(heights("17.31,62.39;17.32,62.40", ALICE)).containsExactly(null, null);
  }

  // ---------------------------------------------------------------- criterion 41: the limits

  @Test
  void criterion41BadPositionsAnswer400WithTheirReasons() {
    dted();
    start(null, s -> s);
    begin();
    List<String> sixtyFive = new ArrayList<>();
    for (int n = 0; n < 65; n++) {
      sixtyFive.add("17." + (10 + n) + ",62.39");
    }
    assertThat(refused(String.join(";", sixtyFive), 400)).isEqualTo("at: 65 positions, at most 64");
    assertThat(refused("", 400)).contains("at: no positions");
    assertThat(refused("17.31", 400)).startsWith("at 1: a position is <longitude>,<latitude>");
    assertThat(refused("17.31,62.39;17.32", 400)).startsWith("at 2: a position is <longitude>,<latitude>");
    assertThat(refused("17.31,95", 400)).startsWith("at 1: latitude 95 outside -90 to 90");
    assertThat(refused("17.31,62.39;190,62.39", 400)).startsWith("at 2: longitude 190 outside -180 to 180");
    assertThat(refused("17.31,-90.5", 400)).startsWith("at 1: latitude -90.5 outside");
    assertThat(refused("17.31,62.39;", 400)).as("an empty last position").startsWith("at 2: a position is");
    assertThat(refused("a,b", 400)).contains("not a decimal number");
    assertThat(refused("NaN,62", 400)).contains("not a decimal number");
    assertThat(refused("Infinity,62", 400)).contains("not a decimal number");
    assertThat(refused("1e1,62", 400)).contains("not a decimal number");
    assertThat(refused("0x10,62", 400)).contains("not a decimal number");
    assertThat(refused("17.31,62.39,100", 400)).as("a height is not a position's third number here").startsWith("at 1: a position is");
    // no at, and two
    FakeHttpExchange none = ctx.call("/heights", ALICE);
    ctx.runUntilIdle();
    assertThat(none.reply().status()).isEqualTo(400);
    assertThat(none.reply().body().toUtf8()).contains("at: the positions are missing");
    FakeHttpExchange twice = ctx.call("/heights?at=17.3,62.4&at=17.4,62.4", ALICE);
    ctx.runUntilIdle();
    assertThat(twice.reply().status()).isEqualTo(400);
    assertThat(twice.reply().body().toUtf8()).contains("at: given 2 times");
    // exactly 64 are fine
    assertThat(heights(String.join(";", sixtyFive.subList(0, 64)), ALICE)).hasSize(64);
  }

  @Test
  void criterion41ASecondRequestOfTheSameUserWhileOneWaitsIsRefused409AndAnotherUserIsNot() {
    dted();
    start(wmsSetting(), s -> s);
    serve(17.25, 62.4, Duration.ofSeconds(4), 10);
    begin();
    FakeHttpExchange first = lookup("17.25,62.4", BOB);
    ctx.advance(Duration.ofSeconds(1));
    assertThat(first.isAnswered()).as("it waits for the tile").isFalse();
    FakeHttpExchange second = lookup("17.31,62.39", BOB);
    ctx.runUntilIdle();
    assertThat(second.reply().status()).isEqualTo(409);
    assertThat(second.reply().body().toUtf8()).contains("a heights request is already running for you");
    FakeHttpExchange other = lookup("17.31,62.39", CARL);
    ctx.runUntilIdle();
    assertThat(other.isAnswered()).as("another user is not held up by Bob's").isTrue();
    assertThat(other.reply().status()).isEqualTo(200);
    ctx.advance(Duration.ofSeconds(4));
    assertThat(heightsOf(first).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    // once it has answered, the user may ask again
    assertThat(heights("17.31,62.39", BOB)).hasSize(1);
  }

  @Test
  void criterion41ALoginIsAllItNeedsAndNoRequestReachesAHostButTheWmsSetting() {
    dted();
    start(wmsSetting(), s -> s);
    serve(17.25, 62.4, Duration.ZERO, 10);
    begin();
    FakeHttpExchange status = ctx.call("/status", BOB);
    ctx.runUntilIdle();
    assertThat(status.reply().status()).as("the other endpoints need plugin.terrain.use").isEqualTo(403);
    assertThat(heights("17.25,62.4", BOB)).as("a user without the permission").hasSize(1);
    // the host is never taken from the request: a position, and nothing else, goes in
    FakeHttpExchange tricky = ctx.call("/heights?at=17.25,62.4&url=http://evil.example/&host=evil.example", BOB);
    ctx.runUntilIdle();
    assertThat(tricky.reply().status()).isEqualTo(200);
    assertThat(ctx.httpCalls()).isNotEmpty().allMatch(c -> c.uri().toString().startsWith(WmsFixtures.URL));
  }

  // ---------------------------------------------------------------- criterion 42: the WMS

  @Test
  void criterion42TheWmsHeightIsUsedWhenItsTilesComeAndOnlyTheDefaultLevelsTilesOfThePositionAreAsked() {
    dted();
    start(wmsSetting(), s -> s);
    serve(17.25, 62.4, Duration.ofMillis(300), 10, 20, 40);
    begin();
    FakeHttpExchange exchange = lookup("17.25,62.4", ALICE);
    ctx.advance(Duration.ofSeconds(1));
    List<Double> h = heightsOf(exchange);
    assertThat(h.get(0)).as("the WMS's ground, not the DTED's " + dtedGround(17.25, 62.4)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    assertThat(maps()).isNotEmpty().hasSizeLessThanOrEqualTo(4);
    double level10 = 256 * 10 / WmsGrid.METRES_PER_DEGREE;
    for (String url : maps()) {
      assertThat(tileSpan(url)).as(url).isCloseTo(level10, within(1e-9));
    }
    // asked again: the tiles are held, nothing more is fetched, and it answers at once
    int fetched = maps().size();
    assertThat(heights("17.25,62.4", ALICE).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    assertThat(maps()).hasSize(fetched);
  }

  @Test
  void theDefaultLevelIsMetresPerPostWhateverItIs() {
    dted();
    start(wmsSetting(m -> {
      m.put("metresPerPost", JsonNumber.of(25));
      return m;
    }), s -> s);
    serve(17.25, 62.4, Duration.ZERO, 25, 50);
    begin();
    assertThat(heights("17.25,62.4", ALICE).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    for (String url : maps()) {
      assertThat(tileSpan(url)).as(url).isCloseTo(256 * 25 / WmsGrid.METRES_PER_DEGREE, within(1e-9));
    }
  }

  @Test
  void criterion42TilesThatComeTooLateLeaveThePositionTheNextSourcesHeightInTimeAndTheLaterTilesAreKept() {
    dted();
    start(wmsSetting(m -> {
      m.put("timeoutSeconds", JsonNumber.of(20));
      return m;
    }), s -> s);
    serve(17.25, 62.4, Duration.ofSeconds(15), 10);
    begin();
    FakeHttpExchange exchange = lookup("17.25,62.4;17.31,62.39", ALICE);
    ctx.advance(Duration.ofSeconds(7));
    assertThat(exchange.isAnswered()).as("it waits until 2 s before its 10 s").isFalse();
    ctx.advance(Duration.ofSeconds(2));
    assertThat(exchange.isAnswered()).as("answered in time").isTrue();
    List<Double> h = heightsOf(exchange);
    assertThat(h.get(0)).as("the DTED's").isCloseTo(dtedGround(17.25, 62.4), within(1e-3));
    assertThat(h.get(1)).as("the DTED's: its tile was not scripted").isCloseTo(dtedGround(17.31, 62.39), within(1e-3));
    // the tiles come later and are kept for the next time
    ctx.advance(Duration.ofSeconds(20));
    assertThat(heights("17.25,62.4", ALICE).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
  }

  @Test
  void aWmsThatFailsLeavesTheNextSourcesHeightsAndTheLookupAnswersAtOnce() {
    dted();
    start(wmsSetting(), s -> s);
    begin(); // no tile is scripted: the server answers nothing it knows
    assertThat(heights("17.25,62.4", ALICE).get(0)).isCloseTo(dtedGround(17.25, 62.4), within(1e-3));
  }

  @Test
  void aPositionOutsideTheLayersBoundsAsksForNoTile() {
    dted();
    start(wmsSetting(), s -> s);
    begin();
    assertThat(heights("17.7,62.8", ALICE).get(0)).isCloseTo(dtedGround(17.7, 62.8), within(1e-2));
    assertThat(maps()).isEmpty();
  }

  @Test
  void theWmsAloneServesAFolderThatIsNotSet() {
    start(wmsSetting(), s -> s.with("heightDataFolder", JsonString.of("")));
    serve(17.25, 62.4, Duration.ZERO, 10);
    begin();
    assertThat(heights("17.25,62.4;40.0,10.0", ALICE)).hasSize(2).first().satisfies(h -> assertThat(h).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2)));
  }

  @Test
  void aPositionOnTheEdgeTwoCellsShareTakesTheNeighbourCellsHeightAndIsAnswered() {
    dted();
    DtedFiles.write(folder, 0, 18, 62, (c, r) -> 5000 + c + r);
    start(null, s -> s);
    begin();
    // lon 18.0 is the east edge of cell 17 and the west edge of cell 18; latitude 62.5 is row 60 of both
    List<Double> h = heights("18.0,62.5", ALICE);
    assertThat(h.get(0)).as("the cell that starts there").isCloseTo(5060, within(1e-3));
    assertThat(heights("17.999999,62.5", ALICE).get(0)).as("just west of the edge: cell 17's").isCloseTo(dtedGround(17.999999, 62.5), within(1e-2));
  }

  /** A position whose first sample of the default level 10 is {@code (column, row)} within its tile, 0.3 of a sample to the east and the north. */
  private static double[] atSample(int column, int row) {
    WmsGrid.Crs crs = WmsGrid.Crs.EPSG_4326;
    double s = 10 / WmsGrid.METRES_PER_DEGREE;
    long i = (long) Math.floor((17.25 - crs.originX) / s) / 256 * 256 + column;
    long j = (long) Math.floor((62.4 - crs.originY) / s) / 256 * 256 + row;
    return new double[] {crs.originX + (i + 0.3) * s, crs.originY + (j + 0.3) * s};
  }

  private int tilesAskedFor(double[] at) {
    start(wmsSetting(), s -> s);
    WmsFixtures.serve(ctx, wms, false, WmsGrid.Crs.EPSG_4326, at[0], at[1], 3 * 10 / WmsGrid.METRES_PER_DEGREE, Duration.ZERO, 10);
    begin();
    List<Double> h = heights(at[0] + "," + at[1], ALICE);
    assertThat(h.get(0)).as("the layer's ground at " + at[0] + ", " + at[1]).isCloseTo(WmsFixtures.ground(at[0], at[1]), within(1e-2));
    return maps().size();
  }

  @Test
  void aPositionInsideATileAsksForOneTileAndOneAtTheLastSampleOfARowOrColumnAsksForTheNeighbourToo() {
    dted();
    assertThat(tilesAskedFor(atSample(100, 100))).as("inside a tile").isEqualTo(1);
  }

  @Test
  void aPositionAtTheLastSampleOfATilesColumnAsksForTwoTiles() {
    dted();
    assertThat(tilesAskedFor(atSample(255, 100))).as("its east neighbour holds the next sample").isEqualTo(2);
  }

  @Test
  void aPositionAtTheLastSampleOfATilesColumnAndRowAsksForFourTilesAndTheHeightIsStillTheGrounds() {
    dted();
    assertThat(tilesAskedFor(atSample(255, 255))).as("a corner").isEqualTo(4);
  }

  @Test
  void aPositionAtTheFirstSampleOfATileDoesNotAskForTheTileBefore() {
    dted();
    assertThat(tilesAskedFor(atSample(0, 0))).as("the posts before are not needed").isEqualTo(1);
  }

  @Test
  void positionsInManyBigCellsAreRefusedWith413AndTheUserMayAskAgain() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 100);
    DtedFiles.write(folder, 2, 18, 62, (c, r) -> 100);
    DtedFiles.write(folder, 2, 19, 62, (c, r) -> 100); // 13 MB each at 62 N, where a longitude line has half the points
    start(null, s -> s.with("cacheMegabytes", JsonNumber.of(32)));
    begin();
    String reason = refused("17.5,62.5;18.5,62.5;19.5,62.5", 413);
    assertThat(reason).startsWith("the positions need 37 MB of height cells at once, at most 32 MB");
    assertThat(heights("17.5,62.5;18.5,62.5", ALICE)).as("two cells fit").hasSize(2);
    assertThat(heights("17.5,62.5;17.6,62.6", ALICE)).as("one cell fits, and the user is not held").hasSize(2);
  }

  @Test
  void twoUsersWaitingForTheSameTileShareItsFetch() {
    dted();
    start(wmsSetting(), s -> s);
    serve(17.25, 62.4, Duration.ofSeconds(4), 10);
    begin();
    FakeHttpExchange bob = lookup("17.25,62.4", BOB);
    FakeHttpExchange carl = lookup("17.25,62.4", CARL);
    ctx.advance(Duration.ofSeconds(5));
    assertThat(heightsOf(bob).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    assertThat(heightsOf(carl).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    assertThat(maps()).as("one fetch of the tile for both").hasSize(1);
  }

  @Test
  void aChangeOfTheWmsServerSettingsWhileALookupWaitsReplansItUnderTheNewSettings() {
    dted();
    start(wmsSetting(), s -> s);
    serve(17.25, 62.4, Duration.ofSeconds(5), 10);
    begin();
    FakeHttpExchange first = lookup("17.25,62.4", ALICE);
    ctx.advance(Duration.ofSeconds(1));
    assertThat(first.isAnswered()).as("the tile is in flight").isFalse();
    // WMS 1.1.1 now: the capabilities and the tiles of that version answer at once
    JsonObject v111 = wmsSetting(m -> {
      m.put("version", JsonString.of("1.1.1"));
      return m;
    });
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", v111);
    wms = WmsSettings.read(settings);
    WmsFixtures.script(ctx, "1.1.1", WmsFixtures.capabilities("1.1.1", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    serve(17.25, 62.4, Duration.ZERO, 10);
    ctx.changeSettings(settings);
    ctx.advance(Duration.ofSeconds(1));
    assertThat(first.isAnswered()).as("answered within a second of the change").isTrue();
    assertThat(heightsOf(first).get(0)).isCloseTo(WmsFixtures.ground(17.25, 62.4), within(1e-2));
    ctx.advance(Duration.ofSeconds(10)); // the old tile's answer comes in later and changes nothing
    assertThat(heights("17.31,62.39", ALICE)).hasSize(1);
  }

  @Test
  void aLookupThatWaitsForTheIndexAnswersAfterIt() {
    dted();
    start(null, s -> s);
    TerrainPlugin plugin = new TerrainPlugin(f -> f, Planner.PART_BYTES, ctx::clock);
    plugin.init(ctx);
    plugin.start();
    FakeHttpExchange early = lookup("17.31,62.39", ALICE); // before the folder has been listed
    ctx.runUntilIdle();
    assertThat(heightsOf(early).get(0)).isCloseTo(dtedGround(17.31, 62.39), within(1e-3));
  }

  // ---------------------------------------------------------------- the service's grid, for the comparison

  private ServiceData answered(double west, double south, double east, double north) {
    JsonObject request = JsonObject.builder().put("west", JsonNumber.of(west)).put("south", JsonNumber.of(south)).put("east", JsonNumber.of(east)).put("north", JsonNumber.of(north))
        .put("columns", JsonNumber.of(2)).put("rows", JsonNumber.of(2)).build();
    FakeServices.Asked asked = ctx.services().ask("terrain.heights", ServiceData.of(request), Duration.ofSeconds(5));
    ctx.runUntilIdle();
    ServiceResult result = asked.result();
    assertThat(result).isInstanceOf(ServiceResult.Answered.class);
    return ((ServiceResult.Answered) result).answer();
  }

  private static float[] posts(ServiceData data) {
    ByteBuffer in = ByteBuffer.wrap(data.bytes().toArray()).order(ByteOrder.LITTLE_ENDIAN);
    float[] out = new float[data.bytes().size() / 4];
    for (int i = 0; i < out.length; i++) {
      out[i] = in.getFloat();
    }
    return out;
  }
}
