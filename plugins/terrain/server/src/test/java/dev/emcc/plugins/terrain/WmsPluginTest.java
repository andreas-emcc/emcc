package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.User;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import java.awt.image.DataBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The WMS as the third height source (the brief's function 14, 16 and 17, criteria 27 to 33), through the plugin's own
 * endpoints with the test kit's scripted server, plugin cache and clock. Every point has latitude different from
 * longitude (ADR-0007); the ground is {@link WmsFixtures#ground}, linear in longitude and latitude.
 */
class WmsPluginTest {

  private static final User ALICE = new User("alice", "Alice", Set.of(TerrainPlugin.PERMISSION), false);
  private static final String CACHE_LAYER_KEY = "wms-heights.layer";

  @TempDir
  Path folder;

  private FakePluginContext ctx;

  // ---------------------------------------------------------------- helpers

  /** The {@code wms} setting: on, the fixtures' server and layer, and what the test changes. */
  private static JsonObject wms(UnaryOperator<Members> change) {
    Members b = new Members().put("enabled", JsonBoolean.TRUE).put("url", JsonString.of(WmsFixtures.URL)).put("layer", JsonString.of(WmsFixtures.LAYER))
        .put("byteOrder", JsonString.of("little")).put("noData", JsonNumber.of(-32768));
    return change.apply(b).build();
  }

  /** An object's members, a later one replacing an earlier one of the same name. */
  private static final class Members {
    private final java.util.Map<String, JsonValue> members = new java.util.LinkedHashMap<>();

    Members put(String name, JsonValue value) {
      members.put(name, value);
      return this;
    }

    JsonObject build() {
      return JsonObject.of(members);
    }
  }

  private static JsonObject wms() {
    return wms(b -> b);
  }

  private static JsonArray codes(String... codes) {
    return new JsonArray(java.util.Arrays.stream(codes).<JsonValue>map(JsonString::of).toList());
  }

  private WmsSettings parsed(JsonObject wms) {
    return WmsSettings.read(JsonObject.builder().put("wms", wms).build());
  }

  private void start(JsonObject wms, UnaryOperator<JsonObject> more) {
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", wms);
    ctx = FakePluginContext.builder(Manifest.id()).serverServices(Manifest.serverServices()).settings(more.apply(settings)).folder("heights", folder).build();
    begin();
  }

  private void start(JsonObject wms) {
    start(wms, s -> s);
  }

  private void begin() {
    TerrainPlugin plugin = new TerrainPlugin(f -> f, Planner.PART_BYTES, ctx::clock);
    plugin.init(ctx);
    plugin.start();
    ctx.runUntilIdle();
  }

  private static JsonArray position(double lon, double lat) {
    return JsonArray.of(JsonNumber.of(lon), JsonNumber.of(lat));
  }

  private FakeHttpExchange heightMap(double lon, double lat, double radius) {
    return ctx.post("/heightmap", JsonObject.builder().put("center", position(lon, lat)).put("radius", JsonNumber.of(radius)).build(), ALICE);
  }

  private JsonObject answer(FakeHttpExchange exchange, int status) {
    ctx.runUntilIdle();
    assertThat(exchange.reply().status()).as(exchange.reply().body().toUtf8()).isEqualTo(status);
    return (JsonObject) TestJson.parse(exchange.reply().body().toUtf8());
  }

  private JsonObject source() {
    return answer(ctx.call("/wms/source"), 200);
  }

  private static double number(JsonObject o, String name) {
    return o.getNumber(name).doubleValue();
  }

  private String line() {
    return Manifest.wmsLine(ctx.effectiveStatus().detail());
  }

  private List<String> getMaps() {
    return ctx.httpCalls().stream().map(c -> c.uri().toString()).filter(u -> u.contains("REQUEST=GetMap")).toList();
  }

  private static String param(String url, String name) {
    for (String part : url.substring(url.indexOf('?') + 1).split("&")) {
      if (part.startsWith(name + "=")) {
        return part.substring(name.length() + 1);
      }
    }
    return "";
  }

  /** A server of 1.3.0 in EPSG:4326: its capabilities and the tiles round the test point. */
  private WmsSettings serve4326(JsonObject wms, double lon, double lat, double span, int... levels) {
    WmsSettings s = parsed(wms);
    WmsFixtures.script(ctx, s.version(), WmsFixtures.capabilities(s.version(), List.of("EPSG:4326", "EPSG:3006"), List.of("image/png", "application/bil32"), WmsFixtures.LAYER));
    WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, lon, lat, span, Duration.ZERO, levels);
    return s;
  }

  // ---------------------------------------------------------------- criterion 27: the capabilities

  @Test
  void criterion27TheFirstCodeOfCrsCodesThatTheLayerOffersAndTerrainConvertsIsUsedAndTheSkippedAreNamed() {
    JsonObject w = wms(b -> b.put("crsCodes", codes("EPSG:3857", "EPSG:4326")));
    start(w);
    // the server is scripted after the start in this test: the capabilities are read again by Get layers
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326", "EPSG:3006", "EPSG:3857"), List.of("application/bil32"), WmsFixtures.LAYER));
    JsonObject got = answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(((JsonString) got.get("line")).value()).contains("fetching from wms.test").contains("EPSG:3857 not converted");
    JsonObject caps = (JsonObject) got.get("capabilities");
    JsonArray layers = (JsonArray) caps.get("layers");
    assertThat(layers.size()).isEqualTo(1);
    JsonObject layer = (JsonObject) layers.get(0);
    assertThat(layer.getString("name")).isEqualTo(WmsFixtures.LAYER);
    assertThat(layer.getBoolean("usable")).isTrue();
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.OK);
    // 4326 is what is asked for
    serveTiles(parsed(w), 17.3, 62.4);
    answer(heightMap(17.3, 62.4, 300), 200);
    assertThat(getMaps()).isNotEmpty().allSatisfy(u -> assertThat(param(u, "CRS")).isEqualTo("EPSG:4326"));
  }

  private void serveTiles(WmsSettings s, double lon, double lat) {
    WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, lon, lat, 0.01, Duration.ZERO, 10, 20);
  }

  @Test
  void criterion27Epsg3006IsUsedWhenListedFirstAndOfferedAlsoWhenTheLayerOnlyInheritsIt() {
    for (boolean inherit : new boolean[] {true, false}) {
      JsonObject w = wms(b -> b.put("crsCodes", codes("EPSG:3006", "EPSG:4326")));
      start(w);
      WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326", "EPSG:3006"), List.of("application/bil32"), WmsFixtures.LAYER, inherit));
      answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
      assertThat(line()).as("inherit " + inherit).contains("fetching from wms.test");
      WmsSettings s = parsed(w);
      WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_3006, 17.3, 62.4, 0.01, Duration.ZERO, 10, 20);
      JsonObject map = answer(heightMap(17.3, 62.4, 300), 200);
      assertThat(map.getString("source")).isEqualTo("WMS 10 m");
      assertThat(getMaps()).isNotEmpty().allSatisfy(u -> assertThat(param(u, "CRS")).isEqualTo("EPSG:3006"));
    }
  }

  @Test
  void criterion27ALayerWithoutBil32OrWithoutAUsableCodeIsNamedAndNothingIsFetched() {
    start(wms());
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("image/png", "image/jpeg"), WmsFixtures.LAYER));
    JsonObject got = answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("not fetching from wms.test").contains("application/bil32 not offered");
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.DEGRADED);
    assertThat(got.get("reason")).isInstanceOf(JsonObject.class);
    FakeHttpExchange map = heightMap(17.3, 62.4, 300);
    ctx.runUntilIdle();
    assertThat(map.reply().status()).isEqualTo(404); // no height data anywhere
    assertThat(getMaps()).isEmpty();

    start(wms(b -> b.put("crsCodes", codes("EPSG:3857"))));
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326", "EPSG:3857"), List.of("application/bil32"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("no usable CRS in crsCodes").contains("EPSG:3857 not converted");

    start(wms(b -> b.put("layer", JsonString.of("not:there"))));
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("layer not offered");
  }

  @Test
  void criterion27AServerThatListsOnlyImageBilIsUsedAndAskedForBil32AllTheSame() {
    start(wms());
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("image/png", "image/bil"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("fetching from wms.test").contains("image/bil, not application/bil32");
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.OK);
  }

  @Test
  void criterion27AnExternalEntityInTheDocumentIsNeverResolvedAndTheDocumentIsRefused() {
    start(wms());
    String xml = "<?xml version=\"1.0\"?><!DOCTYPE WMS_Capabilities [<!ENTITY xxe SYSTEM \"file:///C:/Windows/win.ini\">]><WMS_Capabilities version=\"1.3.0\"><Service><Title>&xxe;</Title></Service></WMS_Capabilities>";
    WmsFixtures.script(ctx, "1.3.0", xml);
    JsonObject got = answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(((JsonString) got.get("capabilitiesReason")).value()).contains("not readable XML").contains("declares something");
    assertThat(line()).contains("not fetching from wms.test");
  }

  @Test
  void criterion27Wms111IsReadWithItsBareDoctypeAndSrs() {
    JsonObject w = wms(b -> b.put("version", JsonString.of("1.1.1")));
    start(w);
    WmsFixtures.script(ctx, "1.1.1", WmsFixtures.capabilities("1.1.1", List.of("EPSG:4326", "EPSG:3006"), List.of("application/bil32"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("fetching from wms.test");
    WmsFixtures.serve(ctx, parsed(w), false, WmsGrid.Crs.EPSG_4326, 17.3, 62.4, 0.01, Duration.ZERO, 10, 20);
    answer(heightMap(17.3, 62.4, 300), 200);
    assertThat(getMaps()).isNotEmpty().allSatisfy(u -> {
      assertThat(param(u, "VERSION")).isEqualTo("1.1.1");
      assertThat(param(u, "SRS")).isEqualTo("EPSG:4326");
      assertThat(u).doesNotContain("CRS=EPSG");
    });
  }

  // ---------------------------------------------------------------- criterion 28: the request

  @Test
  void criterion28TheTileHoldingAPointIsAskedForWithItsBboxInTheVersionsAxisOrderWidenedByHalfAPost() {
    for (String version : new String[] {"1.3.0", "1.1.1"}) {
      start(wms(b -> b.put("version", JsonString.of(version))));
      WmsSettings s = parsed(wms(b -> b.put("version", JsonString.of(version))));
      WmsFixtures.script(ctx, version, WmsFixtures.capabilities(version, List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
      WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, 17.3, 62.4, 0.01, Duration.ZERO, 10, 20);
      answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
      answer(heightMap(17.3, 62.4, 300), 200);
      List<String> maps = getMaps();
      assertThat(maps).isNotEmpty();
      String first = maps.get(0);
      String base = WmsFixtures.URL + "?SERVICE=WMS&VERSION=" + version + "&REQUEST=GetMap&LAYERS=emc2:terrain&STYLES=&FORMAT=application/bil32&WIDTH=256&HEIGHT=256&";
      assertThat(first).startsWith(base + (version.equals("1.3.0") ? "CRS=" : "SRS=") + "EPSG:4326&BBOX=");
      String[] b = param(first, "BBOX").split(",");
      double a = Double.parseDouble(b[0]);
      double c = Double.parseDouble(b[1]);
      if (version.equals("1.3.0")) {
        assertThat(a).as("latitude first").isBetween(62.3, 62.5);
        assertThat(c).as("longitude second").isBetween(17.2, 17.4);
      } else {
        assertThat(a).as("longitude first").isBetween(17.2, 17.4);
        assertThat(c).as("latitude second").isBetween(62.3, 62.5);
      }
      // the box is 256 posts wide and starts half a post before a post of the lattice (10 m of latitude is 8.98e-5 degrees)
      double s10 = 10 / WmsGrid.METRES_PER_DEGREE;
      double minLat = version.equals("1.3.0") ? a : c;
      assertThat(((minLat + 90 + s10 / 2) / s10) % 256).isCloseTo(0, within(1e-3)); // a whole tile from -90 plus the half post
    }
  }

  @Test
  void criterion28ATileOutsideTheLayersBoundsIsNotAskedFor() {
    JsonObject w = wms();
    start(w);
    // the layer covers 17.0 to 17.5 E: a circle at 17.5 asks for the tiles inside it only
    serve4326(w, 17.49, 62.4, 0.2, 10, 20);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    answer(heightMap(17.49, 62.4, 300), 200);
    for (String url : getMaps()) {
      String[] b = param(url, "BBOX").split(",");
      assertThat(Double.parseDouble(b[1])).as("the tile's west edge, longitude").isLessThanOrEqualTo(17.5);
    }
  }

  // ---------------------------------------------------------------- a height map and a viewshed from the WMS

  @Test
  void aHeightMapFromTheWmsHasTheGroundsHeightsAtAPointWhereLatitudeDiffersFromLongitude() {
    JsonObject w = wms();
    start(w);
    serve4326(w, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    JsonObject map = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
    assertThat(map.get("level")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);
    assertThat(number(map, "spacing")).isEqualTo(10);
    assertThat(number(map, "wmsTiles")).isGreaterThanOrEqualTo(1);
    // the highest is on the circle towards the gradient: 260 m at the centre plus the gradient, 0.0082 m per metre, times 500 m
    double centre = WmsFixtures.ground(17.25, 62.4);
    double highest = number((JsonObject) map.get("highest"), "height");
    assertThat(highest).isBetween(centre + 3.5, centre + 4.6);
    assertThat(number(map, "lowest")).isBetween(centre - 4.6, centre - 3.5);
    assertThat(((JsonBoolean) map.get("partlyWithoutWmsHeights")).value()).isFalse();
    // the Monitor
    assertThat(line()).startsWith("WMS heights: fetching from wms.test, ").contains("MB of 512 MB kept");
  }

  @Test
  void aViewshedFromTheWmsIsComputedOverItsTiles() {
    JsonObject w = wms();
    start(w);
    serve4326(w, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange v = ctx.post("/viewshed", JsonObject.builder().put("observer", position(17.25, 62.4)).put("observerHeight", JsonNumber.of(2)).put("targetHeight", JsonNumber.of(2))
        .put("maxRange", JsonNumber.of(800)).build(), ALICE);
    JsonObject got = answer(v, 200);
    assertThat(got.getString("source")).isEqualTo("WMS 10 m");
    assertThat(number(got, "heightCells")).isGreaterThan(1000);
  }

  // ---------------------------------------------------------------- criterion 30: the cache and offline

  private void seed(WmsSettings kept, WmsGrid.Crs crs, double lon, double lat, double span, int... levels) {
    for (int level : levels) {
      for (WmsGrid.Tile t : WmsGrid.tilesFor(crs, level, lon - span, lat - span, lon + span, lat + span, WmsFixtures.bounds(crs), 1_000)) {
        ctx.cache().seed(t.key(), WmsKept.encode(kept, WmsFixtures.bil(t, false)));
      }
    }
    double[] bounds = WmsFixtures.bounds(crs);
    ctx.cache().seed(CACHE_LAYER_KEY, WmsKept.encodeLayer(new WmsKept.Layer(kept.host(), kept.layer(), crs, bounds, new double[] {WmsFixtures.WEST, WmsFixtures.SOUTH, WmsFixtures.EAST, WmsFixtures.NORTH})));
  }

  /** A fresh context whose cache already holds what the settings would have kept. */
  private void startWithKept(JsonObject wms, JsonObject keptAs, Runnable before) {
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", wms);
    ctx = FakePluginContext.builder(Manifest.id()).serverServices(Manifest.serverServices()).settings(settings).folder("heights", folder).build();
    seed(parsed(keptAs), WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.03, 10, 20);
    before.run();
    begin();
  }

  @Test
  void criterion30FetchedTilesAreKeptUnderTheirKeysWithTheHostAndTheLayerAndTheLimitFollowsTheSetting() {
    JsonObject w = wms(b -> b.put("cacheMegabytes", JsonNumber.of(40)));
    start(w);
    assertThat(ctx.cache().currentLimit()).isEqualTo(40L * 1_048_576);
    serve4326(w, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    answer(heightMap(17.25, 62.4, 500), 200);
    ctx.advance(Duration.ofSeconds(2));
    List<String> keys = ctx.cache().keys().stream().filter(k -> k.matches("wms-heights\\.4326-10-\\d+-\\d+")).toList();
    assertThat(keys).isNotEmpty();
    WmsKept.Entry entry = WmsKept.decode(ctx.cache().peek(keys.get(0)));
    assertThat(entry).isNotNull();
    assertThat(entry.host()).isEqualTo("wms.test");
    assertThat(entry.layer()).isEqualTo(WmsFixtures.LAYER);
    assertThat(entry.body().size()).isEqualTo(WmsGrid.TILE_BYTES);
    assertThat(ctx.cache().keys()).contains(CACHE_LAYER_KEY);
    assertThat(line()).contains("kept (" + keys.size() + " tile");
    // a changed limit applies at once
    ctx.changeSettings(Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", wms(b -> b.put("cacheMegabytes", JsonNumber.of(25)))));
    ctx.runUntilIdle();
    assertThat(ctx.cache().currentLimit()).isEqualTo(25L * 1_048_576);
  }

  @Test
  void criterion30WithTheServerAwayAndFetchingOffAViewshedOverKeptGroundUsesTheKeptTiles() {
    JsonObject off = wms(b -> b.put("enabled", JsonBoolean.FALSE));
    startWithKept(off, wms(), () -> { });
    assertThat(line()).startsWith("WMS heights: not fetching (off)");
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.OK);
    JsonObject map = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
    assertThat(number((JsonObject) map.get("highest"), "height")).isCloseTo(WmsFixtures.ground(17.25, 62.4) + 4.1, within(0.6));
    assertThat(ctx.httpCalls()).as("nothing is asked of the server").isEmpty();
    assertThat(((JsonBoolean) map.get("partlyWithoutWmsHeights")).value()).as("the WMS is off: no WMS heights were expected").isFalse();
  }

  @Test
  void criterion30WithTheServerFailingTheKeptTilesServeAndTheMonitorSaysWhyItIsNotFetching() {
    JsonObject on = wms();
    startWithKept(on, on, () -> { });
    // the capabilities cannot be read: the server is away
    ctx.advance(Duration.ofSeconds(1));
    assertThat(line()).startsWith("WMS heights: not fetching from wms.test (").contains("since ");
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.DEGRADED);
    JsonObject map = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
  }

  @Test
  void criterion30AKeptTileOfAnotherLayerIsNotUsedAndIsFetchedAgainAndOverwritten() {
    JsonObject other = wms(b -> b.put("layer", JsonString.of("other:layer")));
    JsonObject w = wms();
    startWithKept(w, other, () -> { });
    // the cache holds the other layer's tiles and its bounds: offline they give nothing for this layer
    ctx.cache().seed(CACHE_LAYER_KEY, WmsKept.encodeLayer(new WmsKept.Layer("wms.test", "other:layer", WmsGrid.Crs.EPSG_4326, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326),
        new double[] {WmsFixtures.WEST, WmsFixtures.SOUTH, WmsFixtures.EAST, WmsFixtures.NORTH})));
    FakeHttpExchange offline = heightMap(17.25, 62.4, 500);
    ctx.runUntilIdle();
    assertThat(offline.reply().status()).as("nothing of this layer is kept, the server does not answer").isEqualTo(404);
    // the server comes back
    serve4326(w, 17.25, 62.4, 0.02, 10);
    ctx.advance(Duration.ofMinutes(2)); // the capabilities are tried again after a minute
    JsonObject map = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
    assertThat(getMaps()).isNotEmpty();
    String key = keyOfFirstTile();
    WmsKept.Entry overwritten = WmsKept.decode(ctx.cache().peek(key));
    assertThat(overwritten).isNotNull();
    assertThat(overwritten.layer()).isEqualTo(WmsFixtures.LAYER);
  }

  /** The tile whose box holds a point, at the 10 m level of EPSG:4326. */
  private static WmsGrid.Tile holding(double lon, double lat) {
    for (WmsGrid.Tile t : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 10, lon, lat, lon, lat, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 20)) {
      double[] b = t.box();
      if (lon >= b[0] && lon < b[2] && lat >= b[1] && lat < b[3]) {
        return t;
      }
    }
    throw new AssertionError("no tile");
  }

  private String keyOfFirstTile() {
    String url = getMaps().get(0);
    String[] b = param(url, "BBOX").split(",");
    double minLat = Double.parseDouble(b[0]);
    double minLon = Double.parseDouble(b[1]);
    double s = 10 / WmsGrid.METRES_PER_DEGREE;
    long col = Math.round((minLon + 180 + s / 2) / s) / 256;
    long row = Math.round((minLat + 90 + s / 2) / s) / 256;
    return "wms-heights.4326-10-" + col + "-" + row;
  }

  @Test
  void criterion30TheDrivesReserveIsSaidInTheMonitorAndTheTileIsStillUsed() {
    JsonObject w = wms();
    start(w);
    ctx.cache().driveReserve(true);
    serve4326(w, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    JsonObject map = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
    ctx.advance(Duration.ofSeconds(2));
    assertThat(line()).contains("not keeping tiles (the drive is nearly full)");
  }

  @Test
  void criterion30ALostEntryIsFetchedAgainWhenTheServerAnswers() {
    JsonObject w = wms();
    startWithKept(w, w, () -> { });
    ctx.advance(Duration.ofSeconds(1));
    serve4326(w, 17.25, 62.4, 0.02, 10);
    ctx.advance(Duration.ofMinutes(2));
    WmsGrid.Tile tile = holding(17.25, 62.4);
    ctx.cache().lose(tile.key());
    JsonObject map = answer(heightMap(17.25, 62.4, 100), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
    assertThat(getMaps()).as("the lost tile is fetched again").contains(WmsFixtures.tileUrl(parsed(w), tile));
  }

  // ---------------------------------------------------------------- criterion 31: fetching

  @Test
  void criterion31AtMostRequestsAtOnceAreInFlightAndAtMostTenStartInASecond() {
    JsonObject w = wms(b -> b.put("requestsAtOnce", JsonNumber.of(5)).put("timeoutSeconds", JsonNumber.of(20)));
    start(w, s -> s.with("timeoutSeconds", JsonNumber.of(55)));
    WmsSettings s = parsed(w);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    // a circle of 4 km needs tiles of 2.56 km: 8 by 4 or so; each is answered after 3 s
    List<WmsGrid.Tile> served = WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.12, Duration.ofSeconds(3), 10);
    assertThat(served.size()).isGreaterThanOrEqualTo(20);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange map = heightMap(17.25, 62.4, 4_000);
    ctx.runUntilIdle();
    assertThat(getMaps()).as("five at once, the rest wait").hasSize(5);
    ctx.advance(Duration.ofMillis(3_100));
    assertThat(getMaps()).as("the next five start as the first five answer").hasSize(10);
    ctx.advance(Duration.ofSeconds(60));
    assertThat(map.isAnswered()).isTrue();
    assertThat(map.reply().status()).isEqualTo(200);
  }

  @Test
  void criterion31NoMoreThanTenRequestsStartInOneSecond() {
    JsonObject w = wms(b -> b.put("requestsAtOnce", JsonNumber.of(8)).put("timeoutSeconds", JsonNumber.of(20)));
    start(w, s -> s.with("timeoutSeconds", JsonNumber.of(55)));
    WmsSettings s = parsed(w);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.12, Duration.ZERO, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange map = heightMap(17.25, 62.4, 4_000);
    ctx.runUntilIdle();
    assertThat(getMaps()).as("answered at once, yet only ten start in the first second").hasSize(10);
    ctx.advance(Duration.ofMillis(1_100));
    assertThat(getMaps().size()).isBetween(11, 20);
    ctx.advance(Duration.ofSeconds(30));
    assertThat(map.isAnswered()).isTrue();
  }

  @Test
  void criterion31AFailingServerIsTriedAgainAfterOneMinuteThenTwoFourEightAndEveryFifteen() {
    JsonObject w = wms();
    start(w);
    WmsSettings s = parsed(w);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    for (WmsGrid.Tile t : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 10, 17.25, 62.4, 17.25, 62.4, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 10)) {
      ctx.upstream().fail(WmsFixtures.tileUrl(s, t), "connection refused");
    }
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    int[] minutesBefore = {0, 1, 3, 7, 15, 30}; // attempts at 0, then after 1, 2, 4, 8 and 15 minutes
    int attempts = 0;
    long elapsedSeconds = 0;
    for (int i = 0; i < minutesBefore.length; i++) {
      long target = minutesBefore[i] * 60L + (i == 0 ? 0 : 1);
      ctx.advance(Duration.ofSeconds(target - elapsedSeconds));
      elapsedSeconds = target;
      int before = getMaps().size();
      FakeHttpExchange map = heightMap(17.25, 62.4, 100);
      ctx.runUntilIdle();
      assertThat(map.reply().status()).as("no tile came: 503").isEqualTo(503);
      assertThat(getMaps().size() - before).as("attempt " + i + " at " + elapsedSeconds + " s").isGreaterThanOrEqualTo(1);
      attempts++;
      // before the next time it is not asked again
      ctx.advance(Duration.ofSeconds(20));
      elapsedSeconds += 20;
      int during = getMaps().size();
      FakeHttpExchange again = heightMap(17.25, 62.4, 100);
      ctx.runUntilIdle();
      assertThat(again.reply().status()).isEqualTo(503);
      assertThat(getMaps().size()).as("not asked again while failing").isEqualTo(during);
    }
    assertThat(attempts).isEqualTo(minutesBefore.length);
    assertThat(line()).contains("not fetching from wms.test (connection refused, since ");
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.DEGRADED);
  }

  // ---------------------------------------------------------------- criterion 32: the order of the sources

  @Test
  void criterion32ATenMetreWmsOverPartOfALevel2CellGivesItsHeightsInsideItAndTheCellsOutside() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 900);
    JsonObject w = wms();
    start(w);
    // a circle on the layer's east edge at 17.5 E: its west part is in the WMS, its east part in the DTED alone
    serve4326(w, 17.49, 62.4, 0.03, 10, 20, 40);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    JsonObject map = answer(heightMap(17.49, 62.4, 2_000), 200);
    assertThat(map.getString("source")).isEqualTo("WMS 10 m");
    assertThat(number((JsonObject) map.get("highest"), "height")).as("the DTED's 900 m beyond the layer").isEqualTo(900);
    assertThat(number(map, "lowest")).as("the WMS's ground inside it").isBetween(WmsFixtures.ground(17.49, 62.4) - 18, WmsFixtures.ground(17.49, 62.4) + 18);
    assertThat(((JsonBoolean) map.get("partlyFromCoarser")).value()).as("the DTED is coarser than the 10 m raster").isTrue();
  }

  @Test
  void criterion32AWmsLevelOfThirtyMetresOverAThirtyMetreGeoTiffGivesTheGeoTiffsHeightATieTheLocalFileFirst() {
    // 200 by 200 pixels of 30 m in EPSG:3006 round Sundsvall: 6 km square, 777 m everywhere
    double[] corner = WmsGrid.Crs.EPSG_3006.project(17.22, 62.43);
    dev.emcc.sdk.testkit.GeoTiffTestFiles.write(folder.resolve("flat-30m.tif"), dev.emcc.sdk.testkit.GeoTiffTestFiles.grey(DataBuffer.TYPE_SHORT, 200, 200, (c, r) -> 777), 256, -1, null,
        dev.emcc.sdk.testkit.GeoTiffTestFiles.keys(1, 1, 3006, null), dev.emcc.sdk.testkit.GeoTiffTestFiles.tiepoint(0, 0, corner[0], corner[1]),
        dev.emcc.sdk.testkit.GeoTiffTestFiles.scale(30, 30), null, null);
    JsonObject w = wms(b -> b.put("metresPerPost", JsonNumber.of(30)));
    start(w);
    serve4326(w, 17.25, 62.4, 0.05, 30, 60);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    JsonObject map = answer(heightMap(17.25, 62.4, 800), 200);
    assertThat(number((JsonObject) map.get("highest"), "height")).as("the GeoTIFF's, not the WMS's 200 m or so").isEqualTo(777);
    assertThat(number(map, "lowest")).isEqualTo(777);
    assertThat(map.getString("source")).isEqualTo("GeoTIFF 30 m");
  }

  // ---------------------------------------------------------------- criterion 33: waiting

  @Test
  void criterion33AViewshedWhoseTilesComeTooLateAnswersInTimeWithTheNextSourcesHeights() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 555);
    JsonObject w = wms(b -> b.put("timeoutSeconds", JsonNumber.of(20)));
    start(w, s -> s.with("timeoutSeconds", JsonNumber.of(10)));
    WmsSettings s = parsed(w);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.02, Duration.ofSeconds(40), 10, 20, 40);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange map = heightMap(17.25, 62.4, 500);
    ctx.advance(Duration.ofSeconds(7));
    assertThat(map.isAnswered()).as("it waits until 2 s before its 10 s").isFalse();
    ctx.advance(Duration.ofSeconds(2));
    assertThat(map.isAnswered()).isTrue();
    JsonObject got = (JsonObject) TestJson.parse(map.reply().body().toUtf8());
    assertThat(map.reply().status()).isEqualTo(200);
    assertThat(number((JsonObject) got.get("highest"), "height")).as("the DTED's").isEqualTo(555);
    assertThat(((JsonBoolean) got.get("partlyWithoutWmsHeights")).value()).isTrue();
    // the tiles that came later are kept for the next time
    ctx.advance(Duration.ofSeconds(60));
  }

  @Test
  void criterion33TilesThatComeInTimeAreUsedAndTheAnswerDoesNotSayPartlyWithoutWmsHeights() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 555);
    JsonObject w = wms();
    start(w, s -> s.with("timeoutSeconds", JsonNumber.of(10)));
    WmsSettings s = parsed(w);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    WmsFixtures.serve(ctx, s, false, WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.02, Duration.ofSeconds(3), 10, 20, 40);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange map = heightMap(17.25, 62.4, 500);
    ctx.advance(Duration.ofSeconds(4));
    assertThat(map.isAnswered()).isTrue();
    JsonObject got = (JsonObject) TestJson.parse(map.reply().body().toUtf8());
    assertThat(got.getString("source")).isEqualTo("WMS 10 m");
    assertThat(number((JsonObject) got.get("highest"), "height")).isBetween(WmsFixtures.ground(17.25, 62.4), WmsFixtures.ground(17.25, 62.4) + 5);
    assertThat(((JsonBoolean) got.get("partlyWithoutWmsHeights")).value()).isFalse();
  }

  // ---------------------------------------------------------------- the settings panel

  @Test
  void theSettingsPanelsEndpointsNeedSettingsAdminAndAnswerTheSavedServersLayers() {
    start(wms());
    assertThat(ctx.call("/wms/source", ALICE).reply().status()).as("plugin.terrain.use is not settings.admin").isEqualTo(403);
    assertThat(ctx.post("/wms/capabilities", JsonObject.empty(), ALICE).reply().status()).isEqualTo(403);
    JsonObject before = source();
    assertThat(before.get("capabilities")).isInstanceOf(dev.emcc.sdk.json.JsonNull.class);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    JsonObject after = answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    JsonObject caps = (JsonObject) after.get("capabilities");
    assertThat(caps.getString("url")).isEqualTo(WmsFixtures.URL);
    assertThat(((JsonArray) caps.get("formats")).size()).isEqualTo(1);
    assertThat(((JsonObject) after.get("tiles")).getNumber("limitMegabytes").doubleValue()).isEqualTo(512);
    // the host is the saved setting's: the request names no address
    assertThat(ctx.httpCalls().stream().map(HttpCall::uri).map(Object::toString)).allSatisfy(u -> assertThat(u).startsWith(WmsFixtures.URL + "?"));
    // no address saved: the answer says so
    start(JsonObject.builder().put("enabled", JsonBoolean.FALSE).build());
    assertThat(((JsonString) answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200).get("capabilitiesReason")).value()).contains("no server address");
  }

  @Test
  void aChangeInTheWmsSettingsReadsTheCapabilitiesAgainAndTheKeptTilesStay() {
    JsonObject w = wms();
    start(w);
    serve4326(w, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    answer(heightMap(17.25, 62.4, 500), 200);
    ctx.advance(Duration.ofSeconds(2));
    List<String> kept = ctx.cache().keys().stream().filter(k -> k.matches("wms-heights\\.4326-.*-.*-.*")).toList();
    assertThat(kept).isNotEmpty();
    long before = ctx.httpCalls().stream().filter(c -> c.uri().toString().contains("GetCapabilities")).count();
    // another layer: the capabilities are read again, and the tiles of the first layer are not thrown away
    ctx.changeSettings(Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", wms(b -> b.put("layer", JsonString.of("other:layer")))));
    ctx.runUntilIdle();
    assertThat(ctx.httpCalls().stream().filter(c -> c.uri().toString().contains("GetCapabilities")).count()).isGreaterThan(before);
    assertThat(ctx.cache().keys()).containsAll(kept);
    assertThat(line()).contains("not fetching from wms.test").contains("layer not offered");
  }

  @Test
  void aServersLongWordsAndManySkippedCodesNeverMakeTheStatusLongerThanItMayBe() {
    // eight codes that terrain does not convert: each is named in the status
    start(wms(b -> b.put("crsCodes", codes("EPSG:900000", "EPSG:900001", "EPSG:900002", "EPSG:900003", "EPSG:900004", "EPSG:900005", "EPSG:900006", "EPSG:900007"))));
    String exception = "<ServiceExceptionReport version=\"1.3.0\"><ServiceException>" + "a very long explanation ".repeat(60) + "</ServiceException></ServiceExceptionReport>";
    WmsFixtures.script(ctx, "1.3.0", exception);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(ctx.effectiveStatus().detail().length()).isLessThanOrEqualTo(512);
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.DEGRADED);
  }

  /** Answers every tile round a point with the ground raised by {@code raise} metres, for the layer and version of the settings. */
  private void serveRaised(WmsSettings settings, double lon, double lat, double raise, Duration delay) {
    for (WmsGrid.Tile tile : WmsGrid.tilesFor(WmsGrid.Crs.EPSG_4326, 10, lon - 0.02, lat - 0.02, lon + 0.02, lat + 0.02, WmsFixtures.bounds(WmsGrid.Crs.EPSG_4326), 10_000)) {
      ctx.upstream().respondAfter(delay, WmsFixtures.tileUrl(settings, tile), 200, dev.emcc.sdk.http.Headers.of("Content-Type", "image/bil"),
          WmsFixtures.bil(tile, false, (lo, la) -> WmsFixtures.ground(lo, la) + raise));
    }
  }

  @Test
  void aChangeOfLayerDropsTheDecodedTilesOfTheOldOneSoNoViewshedUsesTheWrongLayersHeights() {
    JsonObject a = wms();
    start(a);
    serve4326(a, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    double centre = WmsFixtures.ground(17.25, 62.4);
    assertThat(number((JsonObject) answer(heightMap(17.25, 62.4, 500), 200).get("highest"), "height")).isBetween(centre, centre + 5);
    // the admin picks another layer, whose ground is 1 000 m higher: the tiles held in memory are of the first
    JsonObject b = wms(x -> x.put("layer", JsonString.of("other:layer")));
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), "other:layer"));
    serveRaised(parsed(b), 17.25, 62.4, 1_000, Duration.ZERO);
    ctx.changeSettings(Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", b));
    ctx.runUntilIdle();
    JsonObject map = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(number((JsonObject) map.get("highest"), "height")).as("the new layer's heights, not the old one's").isBetween(centre + 1_000, centre + 1_005);
    assertThat(getMaps().stream().anyMatch(u -> param(u, "LAYERS").equals("other:layer"))).isTrue();
  }

  @Test
  void aTileInFlightWhenTheServerSettingsChangeDoesNotStayStuckAndTheWaitingRequestGoesOnUnderTheNewSettings() {
    JsonObject v130 = wms();
    start(v130);
    WmsSettings s130 = parsed(v130);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    WmsFixtures.serve(ctx, s130, false, WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.02, Duration.ofSeconds(5), 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange first = heightMap(17.25, 62.4, 500);
    ctx.advance(Duration.ofSeconds(1));
    assertThat(first.isAnswered()).as("the tiles are in flight").isFalse();
    // WMS 1.1.1 now: the capabilities and the tiles of that version answer at once
    JsonObject v111 = wms(x -> x.put("version", JsonString.of("1.1.1")));
    WmsFixtures.script(ctx, "1.1.1", WmsFixtures.capabilities("1.1.1", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    WmsFixtures.serve(ctx, parsed(v111), false, WmsGrid.Crs.EPSG_4326, 17.25, 62.4, 0.02, Duration.ZERO, 10);
    ctx.changeSettings(Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", v111));
    ctx.advance(Duration.ofSeconds(1));
    assertThat(first.isAnswered()).as("answered within a second of the change").isTrue();
    assertThat(first.reply().status()).isEqualTo(200);
    // the old answers come in later and change nothing; a request now is not stuck
    ctx.advance(Duration.ofSeconds(10));
    JsonObject later = answer(heightMap(17.25, 62.4, 500), 200);
    assertThat(((JsonBoolean) later.get("partlyWithoutWmsHeights")).value()).isFalse();
    assertThat(later.getString("source")).isEqualTo("WMS 10 m");
  }

  @Test
  void anAddressThatDoesNotParseIsNotAnAddressAndTheIndexIsStillBuilt() {
    DtedFiles.write(folder, 2, 17, 62, (c, r) -> 100);
    for (String bad : new String[] {"http://wms.test/a%zz", "http://wms.test/a[b]"}) {
      start(wms(x -> x.put("url", JsonString.of(bad))));
      assertThat(ctx.effectiveStatus().detail()).as(bad).contains("Height data: 1 cells").contains("WMS heights: not fetching (no server or layer set)");
      assertThat(ctx.httpCalls()).isEmpty();
    }
  }

  @Test
  void theMonitorSaysTheSourceAndTheLicenceOrThatTheyAreNotGiven() {
    JsonObject w = wms(x -> x.put("source", JsonString.of("SRTM, ESA test layer")).put("licence", JsonString.of("public domain")));
    start(w);
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("source SRTM, ESA test layer, licence public domain");
    start(wms());
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("source not given, licence not given");
  }

  @Test
  void aServerThatListsOtherBilFormatsButNotImageBilIsNotUsed() {
    start(wms());
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("image/png", "application/bil16"), WmsFixtures.LAYER));
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    assertThat(line()).contains("application/bil32 not offered");
  }

  @Test
  void aTokenIsSentAsTheNamedCredentialAndNeverAsASetting() {
    JsonObject w = wms(b -> b.put("token", JsonString.of("heights")));
    JsonObject settings = Manifest.settingDefaults().with("heightDataFolder", JsonString.of(folder.toString())).with("wms", w);
    ctx = FakePluginContext.builder(Manifest.id()).serverServices(Manifest.serverServices()).settings(settings).folder("heights", folder).httpCredentials("heights").build();
    WmsFixtures.script(ctx, "1.3.0", WmsFixtures.capabilities("1.3.0", List.of("EPSG:4326"), List.of("application/bil32"), WmsFixtures.LAYER));
    begin();
    assertThat(ctx.httpCalls()).isNotEmpty().allSatisfy(c -> assertThat(c.credential()).isEqualTo("heights"));
    assertThat(line()).contains("fetching from wms.test");
  }

  @Test
  void aTileOfTheWrongByteOrderMakesTheMonitorSayToCheckTheByteOrder() {
    JsonObject w = wms(b -> b.put("byteOrder", JsonString.of("big"))); // the server answers little endian
    start(w);
    serve4326(w, 17.25, 62.4, 0.02, 10);
    answer(ctx.post("/wms/capabilities", JsonObject.empty()), 200);
    FakeHttpExchange map = heightMap(17.25, 62.4, 500);
    ctx.runUntilIdle();
    assertThat(line()).contains("check the byte order");
    assertThat(map.isAnswered()).isTrue();
    assertThat(map.reply().status()).as("no heights from a tile of the wrong order").isEqualTo(404);
    assertThat(ctx.cache().keys().stream().filter(k -> k.matches("wms-heights\\.4326-.*"))).as("it is not kept").isEmpty();
  }
}
