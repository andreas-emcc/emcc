package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.FakeServices;
import dev.emcc.sdk.testkit.ServiceContract;
import dev.emcc.sdk.testkit.TestJson;
import java.awt.image.DataBuffer;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The service {@code terrain.heights} (the brief's function 15, criteria 34 to 37 and 39): its declaration, its posts at points where
 * latitude differs from longitude (ADR-0007), its refusals, its answers "at once, incomplete while fetching", and the WMS level a call
 * uses. The asker is the test kit's {@link FakeServices#TEST_ASKER}; the WMS is the test kit's scripted server, plugin cache and clock.
 */
class HeightsServiceTest {

  private static final String SERVICE = "terrain.heights";

  @TempDir
  Path folder;

  private FakePluginContext ctx;
  private WmsSettings wms;

  // ---------------------------------------------------------------- helpers

  /** The ground of the DTED cell 17 E, 62 N at level 0 (30 arc-second latitude interval, 60 arc-second longitude): rising to the north and the east. */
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

  /** The plugin on {@code folder}, with the WMS setting (or none), its server's capabilities scripted before it starts, and the settings changed by {@code more}. */
  private void start(JsonObject wmsSetting, UnaryOperator<JsonObject> more) {
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString()));
    if (wmsSetting != null) {
      settings = settings.with("wms", wmsSetting);
    }
    ctx = FakePluginContext.builder(Manifest.id()).serverServices(Manifest.serverServices()).settings(more.apply(settings)).folder("heights", folder).build();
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

  private static JsonObject box(double west, double south, double east, double north, int columns, int rows) {
    return JsonObject.builder().put("west", JsonNumber.of(west)).put("south", JsonNumber.of(south)).put("east", JsonNumber.of(east)).put("north", JsonNumber.of(north))
        .put("columns", JsonNumber.of(columns)).put("rows", JsonNumber.of(rows)).build();
  }

  /** A box round a point whose posts are {@code spacing} metres of latitude apart, {@code n} by {@code n}. */
  private static JsonObject around(double lon, double lat, double spacing, int n) {
    double half = (n - 1) * spacing / WmsGrid.METRES_PER_DEGREE / 2;
    return box(lon - half, lat - half, lon + half, lat + half, n, n);
  }

  private ServiceResult ask(JsonObject request) {
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(request), Duration.ofSeconds(5));
    ctx.runUntilIdle();
    ServiceResult result = asked.result();
    assertThat(result).as("the call is answered").isNotNull();
    return result;
  }

  private ServiceData answered(JsonObject request) {
    ServiceResult result = ask(request);
    assertThat(result).as(result.toString()).isInstanceOf(ServiceResult.Answered.class);
    ServiceData data = ((ServiceResult.Answered) result).answer();
    assertThat(ServiceContract.read(Manifest.PLUGIN_FOLDER.resolve("plugin.json"), "heights").answerProblem(data)).isNull();
    return data;
  }

  private static float[] posts(ServiceData data) {
    ByteBuffer in = ByteBuffer.wrap(data.bytes().toArray()).order(ByteOrder.LITTLE_ENDIAN);
    float[] out = new float[data.bytes().size() / 4];
    for (int i = 0; i < out.length; i++) {
      out[i] = in.getFloat();
    }
    return out;
  }

  private static void allNaN(float[] heights) {
    for (float v : heights) {
      assertThat(v).isNaN();
    }
  }

  private static boolean flag(ServiceData data, String name) {
    return ((JsonBoolean) data.json().get(name)).value();
  }

  private List<String> maps() {
    return ctx.httpCalls().stream().map(c -> c.uri().toString()).filter(u -> u.contains("REQUEST=GetMap")).toList();
  }

  /** The tiles of the given levels over a box, answered with the ground and an offset per level, after {@code delay}. */
  private List<WmsGrid.Tile> serve(JsonObject box, Duration delay, Map<Integer, Double> offsets) {
    double west = box.getNumber("west").doubleValue();
    double south = box.getNumber("south").doubleValue();
    double east = box.getNumber("east").doubleValue();
    double north = box.getNumber("north").doubleValue();
    List<WmsGrid.Tile> served = new ArrayList<>();
    for (Map.Entry<Integer, Double> level : offsets.entrySet()) {
      double offset = level.getValue();
      for (WmsGrid.Tile tile : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, level.getKey(), west, south, east, north, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 10_000)) {
        Bytes body = WmsFixtures.bil(tile, false, (lon, lat) -> WmsFixtures.ground(lon, lat) + offset);
        ctx.upstream().respondAfter(delay, WmsFixtures.tileUrl(wms, tile), 200, Headers.of("Content-Type", "image/bil"), body);
        served.add(tile);
      }
    }
    return served;
  }

  private static Map<Integer, Double> levels(int... levels) {
    Map<Integer, Double> m = new LinkedHashMap<>();
    for (int level : levels) {
      m.put(level, 0.0);
    }
    return m;
  }

  // ---------------------------------------------------------------- criterion 34: the declaration

  @Test
  void criterion34TheManifestDeclaresTheServiceAndItsSchemasPassAndRefuseTheRightRequestsAndAnswers() {
    ServiceContract heights = ServiceContract.read(Manifest.PLUGIN_FOLDER.resolve("plugin.json"), "heights");
    assertThat(heights.id()).isEqualTo(SERVICE);
    assertThat(heights.version()).isEqualTo("1.0.0");
    assertThat(heights.answerBytes()).isEqualTo(4 * 1024 * 1024);
    assertThat(heights.requestBytes()).isZero();
    assertThat(Manifest.read().getString("sdkVersion")).isEqualTo("^1.14.0");

    assertThat(heights.requestProblem(ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 1024, 1024)))).isNull();
    assertThat(heights.requestProblem(ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 1025, 1024)))).contains("/columns");
    assertThat(heights.requestProblem(ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 1, 3)))).contains("/columns");
    JsonObject noRows = JsonObject.builder().put("west", JsonNumber.of(17.0)).put("south", JsonNumber.of(62.3)).put("east", JsonNumber.of(17.2)).put("north", JsonNumber.of(62.4))
        .put("columns", JsonNumber.of(3)).build();
    assertThat(heights.requestProblem(ServiceData.of(noRows))).contains("rows");
    assertThat(heights.requestProblem(ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 3, 2).with("extra", JsonNumber.of(1))))).contains("extra");
    assertThat(heights.requestProblem(new ServiceData(box(17.0, 62.3, 17.2, 62.4, 3, 2), Bytes.of(new byte[1])))).as("a request carries no bytes").isNotNull();

    JsonObject answer = JsonObject.builder().put("columns", JsonNumber.of(3)).put("rows", JsonNumber.of(2)).put("spacingMetres", JsonNumber.of(30)).put("incomplete", JsonBoolean.FALSE)
        .put("partlyWithoutData", JsonBoolean.FALSE).build();
    assertThat(heights.answerProblem(new ServiceData(answer, Bytes.of(new byte[24])))).isNull();
    // the declaration limits the bytes to answerBytes; that they are columns x rows x 4 is the plugin's own, checked with the answers below
    assertThat(heights.answerProblem(new ServiceData(answer, Bytes.of(new byte[4 * 1024 * 1024 + 1])))).as("over answerBytes").isNotNull();
    assertThat(heights.answerProblem(new ServiceData(answer.with("rows", JsonNumber.of(1025)), Bytes.of(new byte[24])))).as("1025 rows").isNotNull();
    assertThat(heights.answerProblem(new ServiceData(answer.with("spacingMetres", JsonNull.INSTANCE), Bytes.of(new byte[24])))).as("no data anywhere: spacing null").isNull();
  }

  // ---------------------------------------------------------------- criterion 35: the posts

  @Test
  void criterion35APostsHeightIsTheGridsAtItsPostRowZeroNorthLittleEndianAndTheSpacingIsTheSources() {
    dted();
    start(null, s -> s);
    begin();
    // 3 columns and 2 rows over 17.0 to 17.2 E and 62.3 to 62.4 N: the order of longitude before latitude, and latitude different from longitude
    ServiceData data = answered(box(17.0, 62.3, 17.2, 62.4, 3, 2));
    assertThat(data.bytes().size()).isEqualTo(24);
    float[] h = posts(data);
    double[] lons = {17.0, 17.1, 17.2};
    for (int i = 0; i < 3; i++) {
      assertThat((double) h[i]).as("row 0, the north, column " + i).isCloseTo(dtedGround(lons[i], 62.4), within(1e-3));
      assertThat((double) h[3 + i]).as("row 1, the south, column " + i).isCloseTo(dtedGround(lons[i], 62.3), within(1e-3));
    }
    assertThat(h[0]).as("the north is higher than the south").isGreaterThan(h[3]);
    assertThat((int) data.json().getNumber("columns").doubleValue()).isEqualTo(3);
    assertThat((int) data.json().getNumber("rows").doubleValue()).isEqualTo(2);
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).as("DTED level 0").isCloseTo(300 / 36_000.0 * GeoFile.METRES_PER_DEGREE, within(1e-3));
    assertThat(flag(data, "incomplete")).isFalse();
    assertThat(flag(data, "partlyWithoutData")).isFalse();
  }

  @Test
  void criterion35BABoxPartlyOffTheDataGivesNaNThereAndPartlyWithoutDataAndTheLastPostsAreTheBoxsEdges() {
    dted();
    start(null, s -> s);
    begin();
    // 16.9 to 17.1 E: the first post is west of the cell
    ServiceData data = answered(box(16.9, 62.3, 17.1, 62.4, 3, 2));
    float[] h = posts(data);
    assertThat(h[0]).isNaN();
    assertThat(h[3]).isNaN();
    assertThat((double) h[1]).isCloseTo(dtedGround(17.0, 62.4), within(1e-3));
    assertThat((double) h[2]).isCloseTo(dtedGround(17.1, 62.4), within(1e-3));
    assertThat(flag(data, "partlyWithoutData")).isTrue();
    // all of it off the data: every post NaN and no spacing
    ServiceData none = answered(box(40.0, 10.0, 40.2, 10.1, 4, 4));
    assertThat(posts(none)).hasSize(16);
    allNaN(posts(none));
    assertThat(none.json().get("spacingMetres")).isInstanceOf(JsonNull.class);
    assertThat(flag(none, "partlyWithoutData")).isTrue();
    assertThat(flag(none, "incomplete")).isFalse();
  }

  @Test
  void criterion35CAGeoTiffGivesItsHeightAtThePostsAndItsSpacing() {
    // 200 by 200 pixels of 30 m in EPSG:3006 north-west of Sundsvall: 777 m everywhere
    double[] corner = WmsGrid.Crs.EPSG_3006.project(17.22, 62.43);
    dev.emcc.sdk.testkit.GeoTiffTestFiles.write(folder.resolve("flat-30m.tif"), dev.emcc.sdk.testkit.GeoTiffTestFiles.grey(DataBuffer.TYPE_SHORT, 200, 200, (c, r) -> 777), 256, -1, null,
        dev.emcc.sdk.testkit.GeoTiffTestFiles.keys(1, 1, 3006, null), dev.emcc.sdk.testkit.GeoTiffTestFiles.tiepoint(0, 0, corner[0], corner[1]),
        dev.emcc.sdk.testkit.GeoTiffTestFiles.scale(30, 30), null, null);
    start(null, s -> s);
    begin();
    ServiceData data = answered(box(17.24, 62.40, 17.27, 62.42, 5, 4));
    assertThat(posts(data)).hasSize(20);
    for (float v : posts(data)) {
      assertThat((double) v).isCloseTo(777, within(1e-3));
    }
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).isCloseTo(30, within(1e-3));
    assertThat(flag(data, "partlyWithoutData")).isFalse();
  }

  @Test
  void aCallAskedBeforeTheIndexIsReadyIsAnsweredWhenItIs() {
    dted();
    start(null, s -> s);
    TerrainPlugin plugin = new TerrainPlugin(f -> f, Planner.PART_BYTES, ctx::clock);
    plugin.init(ctx);
    plugin.start();
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 3, 2)), Duration.ofSeconds(5));
    ctx.runUntilIdle();
    assertThat(asked.result()).isInstanceOf(ServiceResult.Answered.class);
    assertThat((double) posts(((ServiceResult.Answered) asked.result()).answer())[0]).isCloseTo(dtedGround(17.0, 62.4), within(1e-3));
  }

  @Test
  void withoutAHeightFolderTheAnswerHasNoDataAndIsNotAFailure() {
    start(null, s -> s.with("heightDataFolder", JsonString.of("")));
    begin();
    ServiceData data = answered(box(17.0, 62.3, 17.2, 62.4, 3, 2));
    allNaN(posts(data));
    assertThat(flag(data, "partlyWithoutData")).isTrue();
  }

  @Test
  void aServiceCallIsNotAUsersViewshedSoCallsRunAtOnceAndAViewshedMayRunBesideThem() {
    dted();
    start(null, s -> s);
    begin();
    FakeServices.Asked a = ctx.services().ask(SERVICE, ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 3, 2)), Duration.ofSeconds(5));
    FakeServices.Asked b = ctx.services().ask(SERVICE, ServiceData.of(box(17.1, 62.3, 17.3, 62.4, 3, 2)), Duration.ofSeconds(5));
    ctx.runUntilIdle();
    assertThat(a.result()).isInstanceOf(ServiceResult.Answered.class);
    assertThat(b.result()).isInstanceOf(ServiceResult.Answered.class);
    assertThat(ctx.services().invalidAnswers("heights")).isZero();
  }

  // ---------------------------------------------------------------- criterion 36: at once, incomplete while fetching

  @Test
  void criterion36AnAskIsAnsweredAtOnceFromTheDtedWhileTheWmsTilesAreFetchedAndAnswersWithTheWmsWhenTheyHaveCome() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    JsonObject request = around(17.25, 62.4, 80, 16);
    serve(request, Duration.ofSeconds(4), levels(10, 20, 40, 80)); // inside the WMS setting's 8 s timeout
    begin();
    ServiceData first = answered(request);
    float[] dtedHeights = posts(first);
    assertThat(flag(first, "incomplete")).as("the tiles are on their way").isTrue();
    assertThat((double) dtedHeights[0]).as("the DTED's height").isCloseTo(dtedGround(17.25 - 15 * 80 / 2 / WmsGrid.METRES_PER_DEGREE, 62.4 + 15 * 80 / 2 / WmsGrid.METRES_PER_DEGREE), within(1e-3));
    assertThat(maps()).as("the tiles are asked for").isNotEmpty();
    assertThat(first.json().getNumber("spacingMetres").doubleValue()).as("the DTED's").isGreaterThan(900);

    ctx.advance(Duration.ofSeconds(5)); // the tiles have come and are kept
    ServiceData second = answered(request);
    assertThat(flag(second, "incomplete")).isFalse();
    double half = 15 * 80 / 2 / WmsGrid.METRES_PER_DEGREE;
    float[] h = posts(second);
    assertThat((double) h[0]).as("the WMS's ground at the north-west post").isCloseTo(WmsFixtures.ground(17.25 - half, 62.4 + half), within(0.05));
    assertThat((double) h[h.length - 1]).as("and at the south-east post").isCloseTo(WmsFixtures.ground(17.25 + half, 62.4 - half), within(0.05));
    assertThat(second.json().getNumber("spacingMetres").doubleValue()).isCloseTo(80, within(1e-3));
    assertThat(flag(second, "partlyWithoutData")).isFalse();
  }

  @Test
  void anAskBeforeTheCapabilitiesHaveBeenReadIsIncompleteAndAnAskWithTheServerFailingIsNot() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    // the capabilities are slow: scripted after the start, so they come only when time passes
    ctx.upstream().respondAfter(Duration.ofSeconds(10), WmsFixtures.URL + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetCapabilities", 503, Headers.empty(), Bytes.utf8("down"));
    begin();
    ServiceData waiting = answered(box(17.0, 62.3, 17.2, 62.4, 3, 2));
    assertThat(flag(waiting, "incomplete")).as("the WMS may bring tiles once its capabilities are read").isTrue();
    assertThat((double) posts(waiting)[0]).isCloseTo(dtedGround(17.0, 62.4), within(1e-3));
    ctx.advance(Duration.ofSeconds(11)); // the server answers 503: nothing will come
    ServiceData failing = answered(box(17.0, 62.3, 17.2, 62.4, 3, 2));
    assertThat(flag(failing, "incomplete")).as("a failing server brings nothing").isFalse();
    assertThat((double) posts(failing)[0]).isCloseTo(dtedGround(17.0, 62.4), within(1e-3));
  }

  @Test
  void aCallNeverWaitsForAFetchTheAskersDeadlineIsTheAskers() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    JsonObject request = around(17.25, 62.4, 80, 8);
    serve(request, Duration.ofSeconds(600), levels(80));
    begin();
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(request), Duration.ofSeconds(1));
    ctx.runUntilIdle();
    assertThat(asked.result()).as("answered at once, long before the tiles").isInstanceOf(ServiceResult.Answered.class);
  }

  /** A fresh plugin whose cache already holds the 80 m tiles the settings would have kept over a box (and the layer's bounds): a restart. */
  private void startWithKept(JsonObject wmsSetting, JsonObject box) {
    start(wmsSetting, s -> s);
    WmsSettings kept = WmsSettings.read(JsonObject.builder().put("wms", wmsSetting(m -> m)).build());
    for (WmsGrid.Tile t : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 80, box.getNumber("west").doubleValue(), box.getNumber("south").doubleValue(), box.getNumber("east").doubleValue(),
        box.getNumber("north").doubleValue(), WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 1_000)) {
      ctx.cache().seed(t.key(), WmsKept.encode(kept, WmsFixtures.bil(t, false)));
    }
    ctx.cache().seed("wms-heights.layer", WmsKept.encodeLayer(new WmsKept.Layer(kept.host(), kept.layer(), WmsGrid.Crs.EPSG_4326, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326),
        new double[] {WmsFixtures.WEST, WmsFixtures.SOUTH, WmsFixtures.EAST, WmsFixtures.NORTH})));
  }

  @Test
  void keptTilesServeACallAfterARestartWithFetchingOffAndNothingIsFetched() {
    dted();
    JsonObject request = around(17.25, 62.4, 80, 16);
    startWithKept(wmsSetting(m -> {
      m.put("enabled", JsonBoolean.FALSE);
      return m;
    }), request);
    begin();
    ServiceData data = answered(request);
    assertThat(ctx.httpCalls()).as("nothing is asked of the server").isEmpty();
    assertThat(flag(data, "incomplete")).isFalse();
    double half = 15 * 80 / 2 / WmsGrid.METRES_PER_DEGREE;
    assertThat((double) posts(data)[0]).as("the kept tile's height, read from the plugin cache for this call").isCloseTo(WmsFixtures.ground(17.25 - half, 62.4 + half), within(0.5));
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).isCloseTo(80, within(1e-3));
  }

  @Test
  void keptTilesServeACallWithTheServerAwayAndASecondCallFindsThemHeld() {
    dted();
    JsonObject request = around(17.25, 62.4, 80, 16);
    startWithKept(wmsSetting(m -> m), request);
    ctx.upstream().fail(WmsFixtures.URL + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetCapabilities", "away");
    begin();
    ServiceData first = answered(request);
    assertThat(first.json().getNumber("spacingMetres").doubleValue()).as("from the cache's tile").isCloseTo(80, within(1e-3));
    assertThat(flag(first, "incomplete")).as("the server is away: nothing is coming").isFalse();
    assertThat(maps()).isEmpty();
    assertThat(posts(answered(request))).isEqualTo(posts(first));
  }

  // ---------------------------------------------------------------- criterion 37: the refusals

  @Test
  void criterion37ABoxWithWestNotBeforeEastOrSouthNotBeforeNorthIsRefusedWithItsReason() {
    dted();
    start(null, s -> s);
    begin();
    ServiceResult west = ask(box(17.2, 62.3, 17.0, 62.4, 3, 2));
    assertThat(west).isInstanceOf(ServiceResult.Failed.class);
    assertThat(((ServiceResult.Failed) west).reason()).isEqualTo(ServiceFailure.REFUSED);
    assertThat(((ServiceResult.Failed) west).detail()).contains("west must be less than east");
    ServiceResult south = ask(box(17.0, 62.4, 17.2, 62.3, 3, 2));
    assertThat(((ServiceResult.Failed) south).reason()).isEqualTo(ServiceFailure.REFUSED);
    assertThat(((ServiceResult.Failed) south).detail()).contains("south must be less than north");
    ServiceResult same = ask(box(17.0, 62.3, 17.0, 62.4, 3, 2));
    assertThat(((ServiceResult.Failed) same).detail()).as("a box of no width").contains("west must be less than east");
  }

  @Test
  void criterion37BABoxNeedingMoreCellsThanMaxCellsAtEverySpacingIsRefusedWithTheCellsAndTheCap() {
    dted();
    start(null, s -> s.with("maxCells", JsonNumber.of(100_000)));
    begin();
    // 5 by 5 degrees at DTED level 0's 30 arc-seconds (60 by 30 in longitude and latitude): some 184 000 cells
    ServiceResult result = ask(box(15.0, 60.0, 20.0, 65.0, 1024, 1024));
    assertThat(result).isInstanceOf(ServiceResult.Failed.class);
    ServiceResult.Failed failed = (ServiceResult.Failed) result;
    assertThat(failed.reason()).isEqualTo(ServiceFailure.REFUSED);
    assertThat(failed.detail()).startsWith("area too large: ").contains("height cells needed, at most 100000");
    // the same box over a box that fits is answered
    assertThat(ask(box(17.0, 62.0, 17.5, 62.5, 8, 8))).isInstanceOf(ServiceResult.Answered.class);
  }

  @Test
  void criterion37CARequestOverTheSchemaNeverReachesThePlugin() {
    dted();
    start(null, s -> s);
    begin();
    ServiceResult tooMany = ask(box(17.0, 62.3, 17.2, 62.4, 1025, 2));
    assertThat(tooMany).isInstanceOf(ServiceResult.Failed.class);
    assertThat(((ServiceResult.Failed) tooMany).reason()).isEqualTo(ServiceFailure.INVALID_REQUEST);
    ServiceResult notInteger = ask(box(17.0, 62.3, 17.2, 62.4, 3, 2).with("rows", JsonNumber.of(2.5)));
    assertThat(((ServiceResult.Failed) notInteger).reason()).isEqualTo(ServiceFailure.INVALID_REQUEST);
  }

  // ---------------------------------------------------------------- criterion 39: the WMS level for a call

  /** The GetMap URLs of the tiles of a level over a box, as the plugin asks for them. */
  private List<String> urls(JsonObject box, int level) {
    List<String> out = new ArrayList<>();
    for (WmsGrid.Tile tile : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, level, box.getNumber("west").doubleValue(), box.getNumber("south").doubleValue(), box.getNumber("east").doubleValue(),
        box.getNumber("north").doubleValue(), WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 10_000)) {
      out.add(WmsFixtures.tileUrl(wms, tile));
    }
    return out;
  }

  @Test
  void criterion39AnAskOf128Posts80MetresApartAsksOnlyThe80MetreTilesAndOneTenMetresApartOnlyTheTenMetreTiles() {
    start(wmsSetting(m -> m), s -> s);
    JsonObject coarse = around(17.25, 62.4, 80, 128);
    serve(coarse, Duration.ofSeconds(60), levels(10, 20, 40, 80, 160));
    begin();
    ask(coarse);
    assertThat(maps()).isNotEmpty().containsExactlyInAnyOrderElementsOf(urls(coarse, 80));
    // a fresh plugin for the fine grid: 128 posts 10 m apart
    ctx = null;
    start(wmsSetting(m -> m), s -> s);
    JsonObject fine = around(17.25, 62.4, 10, 128);
    serve(fine, Duration.ofSeconds(60), levels(10, 20, 40, 80, 160));
    begin();
    ask(fine);
    assertThat(maps()).isNotEmpty().containsExactlyInAnyOrderElementsOf(urls(fine, 10));
  }

  @Test
  void criterion39AHeldTenMetreTileIsUsedInsideThe80MetreAskAndTheAnswersSpacingIsTheFinest() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    JsonObject fine = around(17.25, 62.4, 10, 64);
    JsonObject coarse = around(17.25, 62.4, 80, 128);
    // the 10 m tiles' ground is 500 m higher than the 80 m tiles', so that the answer shows which was read
    Map<Integer, Double> offsets = new LinkedHashMap<>();
    offsets.put(10, 500.0);
    serve(fine, Duration.ZERO, offsets);
    serve(coarse, Duration.ZERO, Map.of(80, 0.0));
    begin();
    answered(fine); // the 10 m tiles are fetched and held
    ctx.advance(Duration.ofSeconds(2));
    assertThat(flag(answered(fine), "incomplete")).isFalse();
    ServiceData coarseFirst = answered(coarse);
    ctx.advance(Duration.ofSeconds(2));
    ServiceData data = answered(coarse);
    assertThat(flag(data, "incomplete")).isFalse();
    assertThat(coarseFirst.json().getNumber("spacingMetres").doubleValue()).as("the held 10 m tiles are used at once").isCloseTo(10, within(1e-3));
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).isCloseTo(10, within(1e-3));
    float[] h = posts(data);
    double halfCoarse = 127 * 80 / 2 / WmsGrid.METRES_PER_DEGREE;
    // the middle post is inside the 10 m tiles: 500 m above the 80 m level's ground; the north-west corner is not
    assertThat((double) h[64 * 128 + 64]).isCloseTo(WmsFixtures.ground(17.25, 62.4) + 500, within(0.1));
    assertThat((double) h[0]).isCloseTo(WmsFixtures.ground(17.25 - halfCoarse, 62.4 + halfCoarse), within(0.1));
    assertThat(maps().stream().filter(u -> urls(coarse, 10).contains(u)).count()).as("no 10 m tile is fetched for the 80 m ask beyond the 10 m ask's").isLessThanOrEqualTo(urls(fine, 10).size());
  }

  @Test
  void criterion39BWithMetresPerPost15TheLevelsAre15And30And60AndTheEightyMetreAskTakesTheSixtyMetreLevel() {
    start(wmsSetting(m -> {
      m.put("metresPerPost", JsonNumber.of(15));
      return m;
    }), s -> s);
    JsonObject coarse = around(17.25, 62.4, 80, 128);
    serve(coarse, Duration.ofSeconds(60), levels(15, 30, 60, 120));
    begin();
    ask(coarse);
    assertThat(maps()).isNotEmpty().containsExactlyInAnyOrderElementsOf(urls(coarse, 60));
  }

  @Test
  void criterion39CABoxWhosePostsComputeTo79Point99MetresCountsAs80() {
    start(wmsSetting(m -> m), s -> s);
    JsonObject box = around(17.25, 62.4, 79.99, 128);
    serve(box, Duration.ofSeconds(60), levels(10, 20, 40, 80, 160));
    begin();
    ask(box);
    assertThat(maps()).isNotEmpty().containsExactlyInAnyOrderElementsOf(urls(box, 80));
  }

  @Test
  void postLevelTakesTheCoarsestLevelNotCoarserThanThePostsElseTheFinest() {
    assertThat(Planner.postLevel(List.of(10, 20, 40, 80, 160), 80)).isEqualTo(80);
    assertThat(Planner.postLevel(List.of(10, 20, 40, 80, 160), 79.99)).isEqualTo(80);
    assertThat(Planner.postLevel(List.of(10, 20, 40, 80, 160), 79.4)).isEqualTo(40);
    assertThat(Planner.postLevel(List.of(10, 20, 40, 80, 160), 10)).isEqualTo(10);
    assertThat(Planner.postLevel(List.of(10, 20, 40, 80, 160), 3)).as("finer than the finest level: the finest").isEqualTo(10);
    assertThat(Planner.postLevel(List.of(15, 30, 60, 120), 80)).isEqualTo(60);
    assertThat(Planner.postLevel(List.of(10, 20), 5_000)).isEqualTo(20);
  }

  // ---------------------------------------------------------------- the WMS in EPSG:3006

  @Test
  void aCallInEpsg3006ReadsItsTilesAtPostsWhereLatitudeDiffersFromLongitude() {
    start(wmsSetting(m -> {
      m.put("crsCodes", new dev.emcc.sdk.json.JsonArray(List.of(JsonString.of("EPSG:3006"))));
      return m;
    }), s -> s);
    JsonObject request = around(17.25, 62.4, 80, 16);
    double[] box = {request.getNumber("west").doubleValue(), request.getNumber("south").doubleValue(), request.getNumber("east").doubleValue(), request.getNumber("north").doubleValue()};
    for (WmsGrid.Tile tile : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_3006, 80, box[0], box[1], box[2], box[3], WmsFixtures.bounds(WmsGrid.Crs.EPSG_3006), 10_000)) {
      ctx.upstream().respond(WmsFixtures.tileUrl(wms, tile), 200, Headers.of("Content-Type", "image/bil"), WmsFixtures.bil(tile, false));
    }
    begin();
    ask(request);
    ctx.advance(Duration.ofSeconds(2));
    ServiceData data = answered(request);
    assertThat(flag(data, "incomplete")).isFalse();
    double half = 15 * 80 / 2 / WmsGrid.METRES_PER_DEGREE;
    float[] h = posts(data);
    assertThat((double) h[0]).isCloseTo(WmsFixtures.ground(17.25 - half, 62.4 + half), within(0.1));
    assertThat((double) h[h.length - 1]).isCloseTo(WmsFixtures.ground(17.25 + half, 62.4 - half), within(0.1));
    assertThat(maps()).isNotEmpty().allSatisfy(u -> assertThat(u).contains("CRS=EPSG:3006"));
  }

  // ---------------------------------------------------------------- what else a call meets

  @Test
  void aSettingsChangeWhileACallWaitsForTheKeptTilesDoesNotLoseTheCall() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    JsonObject request = around(17.25, 62.4, 80, 16);
    serve(request, Duration.ofSeconds(4), levels(80));
    begin();
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(request), Duration.ofSeconds(5));
    // the server changes before the call has been seen: the call is planned under the new settings, or again, and still answered
    ctx.changeSettings(ctx.settings().with("wms", wmsSetting(m -> {
      m.put("layer", JsonString.of("other:layer"));
      return m;
    })));
    ctx.runUntilIdle();
    assertThat(asked.result()).isInstanceOf(ServiceResult.Answered.class);
    assertThat(ctx.services().invalidAnswers("heights")).isZero();
  }

  @Test
  void anEcoreWithoutServerServicesStartsThePluginAndServesItsEndpointsAsBefore() {
    dted();
    start(null, s -> s);
    PluginContext without = (PluginContext) Proxy.newProxyInstance(PluginContext.class.getClassLoader(), new Class<?>[] {PluginContext.class}, (proxy, method, args) -> {
      if (method.getName().equals("services")) {
        throw new UnsupportedOperationException("no server services");
      }
      try {
        return method.invoke(ctx, args);
      } catch (InvocationTargetException e) {
        throw e.getCause();
      }
    });
    TerrainPlugin plugin = new TerrainPlugin(f -> f, Planner.PART_BYTES, ctx::clock);
    plugin.init(without);
    plugin.start();
    ctx.runUntilIdle();
    assertThat(ctx.effectiveStatus().detail()).startsWith("Height data: 1 cells");
    var status = ctx.call("/status");
    ctx.runUntilIdle();
    assertThat(status.reply().status()).isEqualTo(200);
  }

  @Test
  void theServiceIsServedFromTheStart() {
    dted();
    start(null, s -> s);
    begin();
    assertThat(ctx.services().serving("heights")).isTrue();
  }

  @Test
  void aLowerLatitudeBoxAndAHigherOneKeepLongitudeBeforeLatitude() {
    // a post at 17.05 E, 62.35 N: swapped it would be at 62.35 E, 17.05 N, which the box check and the data would not accept
    dted();
    start(null, s -> s);
    begin();
    ServiceData data = answered(box(17.05, 62.35, 17.15, 62.45, 2, 2));
    float[] h = posts(data);
    assertThat((double) h[0]).as("north-west").isCloseTo(dtedGround(17.05, 62.45), within(1e-3));
    assertThat((double) h[1]).as("north-east").isCloseTo(dtedGround(17.15, 62.45), within(1e-3));
    assertThat((double) h[2]).as("south-west").isCloseTo(dtedGround(17.05, 62.35), within(1e-3));
    assertThat((double) h[3]).as("south-east").isCloseTo(dtedGround(17.15, 62.35), within(1e-3));
  }

  // ---------------------------------------------------------------- paths of a call that the first tests left out

  @Test
  void aCallsDeadlinePassingWhileItWaitsForTheIndexIsTheAskersTimeoutAndLeavesNothingBehind() {
    dted();
    start(null, s -> s);
    ctx.folders().hold(); // the folder's listing stays in progress: the index is not ready
    TerrainPlugin plugin = new TerrainPlugin(f -> f, Planner.PART_BYTES, ctx::clock);
    plugin.init(ctx);
    plugin.start();
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 3, 2)), Duration.ofSeconds(1));
    ctx.runUntilIdle();
    assertThat(asked.result()).isNull();
    ctx.advance(Duration.ofSeconds(2));
    assertThat(asked.result()).isInstanceOf(ServiceResult.Failed.class);
    assertThat(((ServiceResult.Failed) asked.result()).reason()).isEqualTo(ServiceFailure.TIMEOUT);
    ctx.folders().release();
    ctx.runUntilIdle();
    assertThat(ctx.services().lateAnswers("heights")).as("the plugin dropped the call at its deadline: it answers nothing late").isZero();
    assertThat(answered(box(17.0, 62.3, 17.2, 62.4, 3, 2)).bytes().size()).as("and still serves").isEqualTo(24);
  }

  @Test
  void aCallDoesNotWaitBehindAFetchThatAViewshedWaitsFor() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    JsonObject request = around(17.25, 62.4, 10, 16);
    serve(request, Duration.ofSeconds(4), levels(10));
    begin();
    // a height map over the same ground waits for its 10 m tiles; a call over it, asked at the same time, does not
    var map = ctx.post("/heightmap", JsonObject.builder().put("center", JsonArray.of(JsonNumber.of(17.25), JsonNumber.of(62.4))).put("radius", JsonNumber.of(500)).build(),
        new dev.emcc.sdk.User("alice", "Alice", java.util.Set.of(TerrainPlugin.PERMISSION), false));
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(request), Duration.ofSeconds(5));
    ctx.runUntilIdle();
    assertThat(asked.result()).as("the call is answered at once").isInstanceOf(ServiceResult.Answered.class);
    assertThat(flag(((ServiceResult.Answered) asked.result()).answer(), "incomplete")).isTrue();
    assertThat(map.isAnswered()).as("the height map still waits for the tiles").isFalse();
    ctx.advance(Duration.ofSeconds(5));
    assertThat(map.isAnswered()).isTrue();
    assertThat(map.reply().status()).isEqualTo(200);
    assertThat(map.reply().body().toUtf8()).contains("\"source\":\"WMS 10 m\"");
  }

  @Test
  void aTileThatFailsToComeLeavesTheNextCallCompleteFromWhatIsHeldBecauseNothingIsComing() {
    dted();
    start(wmsSetting(m -> m), s -> s);
    JsonObject request = around(17.25, 62.4, 80, 16);
    for (WmsGrid.Tile tile : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 80, request.getNumber("west").doubleValue(), request.getNumber("south").doubleValue(), request.getNumber("east").doubleValue(),
        request.getNumber("north").doubleValue(), WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 1_000)) {
      ctx.upstream().fail(WmsFixtures.tileUrl(wms, tile), "boom");
    }
    begin();
    assertThat(flag(answered(request), "incomplete")).as("the tiles were on their way").isTrue();
    ctx.advance(Duration.ofSeconds(1));
    ServiceData second = answered(request);
    assertThat(flag(second, "incomplete")).as("the server is failing and is tried again by its own back-off: nothing is on its way").isFalse();
    assertThat(second.json().getNumber("spacingMetres").doubleValue()).as("the DTED's").isGreaterThan(900);
    assertThat((double) posts(second)[0]).isGreaterThan(1000);
  }

  @Test
  void aBoxThatNeedsTooManyCellsAtTheFinestLevelIsAnsweredAtTheNextCoarserOne() {
    DtedFiles.write(folder, 1, 17, 62, (c, r) -> 3000);
    dted(); // level 0: the formula
    start(null, s -> s.with("maxCells", JsonNumber.of(100_000)));
    begin();
    // 0.8 by 0.8 degrees: level 1 (3 and 6 arc-seconds) needs some 580 000 cells, level 0 some 6 000
    ServiceData data = answered(box(17.1, 62.1, 17.9, 62.9, 4, 4));
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).isCloseTo(300 / 36_000.0 * GeoFile.METRES_PER_DEGREE, within(1e-3));
    assertThat((double) posts(data)[5]).isCloseTo(dtedGround(17.1 + 0.8 / 3, 62.9 - 0.8 / 3), within(1e-3));
  }

  @Test
  void aCoarserSourceNeededOnlyOverASliverAtTheBoxsEdgeIsStillRead() {
    // a 30 m GeoTIFF of 777 m inside the level 0 cell 17 E, 62 N: a box that reaches under 2 % of its width past the file's east edge
    double[] corner = WmsGrid.Crs.EPSG_3006.project(17.22, 62.43);
    dev.emcc.sdk.testkit.GeoTiffTestFiles.write(folder.resolve("flat-30m.tif"), dev.emcc.sdk.testkit.GeoTiffTestFiles.grey(DataBuffer.TYPE_SHORT, 200, 200, (c, r) -> 777), 256, -1, null,
        dev.emcc.sdk.testkit.GeoTiffTestFiles.keys(1, 1, 3006, null), dev.emcc.sdk.testkit.GeoTiffTestFiles.tiepoint(0, 0, corner[0], corner[1]),
        dev.emcc.sdk.testkit.GeoTiffTestFiles.scale(30, 30), null, null);
    start(null, s -> s);
    begin();
    var status = ctx.call("/status");
    ctx.runUntilIdle();
    JsonObject area = (JsonObject) ((JsonObject) TestJson.parse(status.reply().body().toUtf8())).get("area");
    double west = area.getNumber("west").doubleValue() + 0.005;
    double east0 = area.getNumber("east").doubleValue();
    double east = east0 + 0.0003; // the file ends a little inside its box's east edge: the box reaches under 2 % of its width past the file
    double lat = (area.getNumber("south").doubleValue() + area.getNumber("north").doubleValue()) / 2;
    dted(); // the level 0 cell, which covers the whole box
    start(null, s -> s);
    begin();
    ServiceData data = answered(box(west, lat - 0.002, east, lat + 0.002, 3, 2));
    float[] h = posts(data);
    assertThat((double) h[0]).as("the GeoTIFF's").isCloseTo(777, within(1e-3));
    assertThat((double) h[2]).as("the east post, past the file: the cell that is needed only there").isCloseTo(dtedGround(east, lat + 0.002), within(1e-3));
    assertThat(flag(data, "partlyWithoutData")).isFalse();
  }

  @Test
  void aLocalFileBeforeTheWmsOnATie() {
    double[] corner = WmsGrid.Crs.EPSG_3006.project(17.22, 62.43);
    dev.emcc.sdk.testkit.GeoTiffTestFiles.write(folder.resolve("flat-30m.tif"), dev.emcc.sdk.testkit.GeoTiffTestFiles.grey(DataBuffer.TYPE_SHORT, 200, 200, (c, r) -> 777), 256, -1, null,
        dev.emcc.sdk.testkit.GeoTiffTestFiles.keys(1, 1, 3006, null), dev.emcc.sdk.testkit.GeoTiffTestFiles.tiepoint(0, 0, corner[0], corner[1]),
        dev.emcc.sdk.testkit.GeoTiffTestFiles.scale(30, 30), null, null);
    start(wmsSetting(m -> {
      m.put("metresPerPost", JsonNumber.of(30));
      return m;
    }), s -> s);
    JsonObject request = around(17.25, 62.41, 30, 8);
    serve(request, Duration.ZERO, levels(30));
    begin();
    answered(request);
    ctx.advance(Duration.ofSeconds(2));
    ServiceData data = answered(request);
    assertThat(flag(data, "incomplete")).isFalse();
    for (float v : posts(data)) {
      assertThat((double) v).as("the 30 m GeoTIFF's, not the WMS's 30 m").isCloseTo(777, within(1e-3));
    }
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).isCloseTo(30, within(1e-3));
  }

  @Test
  void theLargestRequestIsAnsweredWithTheLargestAnswer() {
    dted();
    start(null, s -> s);
    begin();
    ServiceData data = answered(box(17.0, 62.0, 17.9, 62.9, 1024, 1024));
    assertThat(data.bytes().size()).isEqualTo(4 * 1024 * 1024);
    float[] h = posts(data);
    assertThat((double) h[0]).as("north-west").isCloseTo(dtedGround(17.0, 62.9), within(1e-2));
    assertThat((double) h[h.length - 1]).as("south-east").isCloseTo(dtedGround(17.9, 62.0), within(1e-2));
    assertThat((double) h[512 * 1024 + 700]).as("somewhere inside, row 512, column 700").isCloseTo(dtedGround(17.0 + 0.9 * 700 / 1023, 62.9 - 0.9 * 512 / 1023), within(1e-2));
  }

  @Test
  void moreCallsAtOnceThanTheComputeWorkersMailboxesHoldAreAllAnswered() {
    dted();
    start(null, s -> s);
    begin();
    List<FakeServices.Asked> asked = new ArrayList<>();
    for (int n = 0; n < 60; n++) {
      asked.add(ctx.services().ask(SERVICE, ServiceData.of(box(17.0, 62.0 + n * 0.01, 17.2, 62.1 + n * 0.01, 16, 16)), Duration.ofSeconds(30)));
    }
    ctx.runUntilIdle();
    for (FakeServices.Asked a : asked) {
      assertThat(a.result()).as(String.valueOf(a.result())).isInstanceOf(ServiceResult.Answered.class);
    }
  }

  // ---------------------------------------------------------------- the rate limit's timer (the UDA's finding on R1)

  /** A box 10 m posts apart, 1 024 by 256 posts, over 17.0 to 17.49 E from {@code south} on: some 40 tiles of the 10 m level. */
  private static JsonObject wide(double south) {
    return box(17.0, south, 17.49, south + 255 * 10 / WmsGrid.METRES_PER_DEGREE, 1024, 256);
  }

  @Test
  void aWaitUnderTenMillisecondsForTheRateLimitIsNotRefusedAndTheFetchGoesOn() {
    start(wmsSetting(m -> m), s -> s);
    JsonObject first = around(17.25, 62.25, 10, 16);
    JsonObject second = wide(62.45);
    serve(first, Duration.ZERO, levels(10));
    serve(second, Duration.ZERO, levels(10));
    begin();
    ask(first); // the first tiles start at once
    ctx.advance(Duration.ofMillis(3));
    ask(second); // 3 ms later: ten starts in the second, the rest wait for the first to leave it, and then for the next, 3 ms on
    ctx.advance(Duration.ofSeconds(30));
    int wanted = urls(first, 10).size() + urls(second, 10).size();
    assertThat(wanted).isGreaterThan(12);
    assertThat(maps()).as("every tile is fetched, the wait of 3 ms having been made 10 ms").hasSize(wanted);
    ServiceData data = answered(second);
    assertThat(flag(data, "incomplete")).isFalse();
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).isCloseTo(10, within(1e-3));
    assertThat(Manifest.wmsLine(ctx.effectiveStatus().detail())).startsWith("WMS heights: fetching from wms.test");
  }

  @Test
  void aSettingsChangeWhileTilesWaitForTheRateLimitLeavesTheSourceWorking() {
    start(wmsSetting(m -> m), s -> s);
    JsonObject box = wide(62.45);
    serve(box, Duration.ZERO, levels(10, 20));
    begin();
    ask(box); // some 40 tiles of the 10 m level: ten start, the rest wait for the rate limit
    ctx.advance(Duration.ofMillis(100));
    // the finest level is changed to 20 m: what waits is given up, and the new level is fetched and read
    ctx.changeSettings(ctx.settings().with("wms", wmsSetting(m -> {
      m.put("metresPerPost", JsonNumber.of(20));
      return m;
    })));
    ctx.runUntilIdle();
    ask(box);
    ctx.advance(Duration.ofSeconds(30));
    ServiceData data = answered(box);
    assertThat(flag(data, "incomplete")).isFalse();
    assertThat(data.json().getNumber("spacingMetres").doubleValue()).as("the 20 m level, the finest now").isCloseTo(20, within(1e-3));
    assertThat((double) posts(data)[0]).isCloseTo(WmsFixtures.ground(box.getNumber("west").doubleValue(), box.getNumber("north").doubleValue()), within(0.5));
  }

  @Test
  void aCallWhoseDeadlineIsUnderTenMillisecondsIsNotRefusedByTheTimer() {
    dted();
    start(null, s -> s);
    begin();
    FakeServices.Asked asked = ctx.services().ask(SERVICE, ServiceData.of(box(17.0, 62.3, 17.2, 62.4, 3, 2)), Duration.ofMillis(3));
    ctx.runUntilIdle();
    assertThat(asked.result()).isNotNull();
    assertThat(answered(box(17.0, 62.3, 17.2, 62.4, 3, 2)).bytes().size()).as("and the plugin serves on").isEqualTo(24);
  }
}
