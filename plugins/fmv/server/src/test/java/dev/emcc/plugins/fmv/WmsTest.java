package dev.emcc.plugins.fmv;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.plugins.fmv.out.wms.WmsCache;
import dev.emcc.plugins.fmv.out.wms.WmsCapabilities;
import dev.emcc.plugins.fmv.out.wms.WmsGrid;
import dev.emcc.plugins.fmv.out.wms.WmsSettings;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelState;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.document.Documents;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The WMS fetch and {@code fmv}'s tile cache (brief section 10.5 point 17; criterion 33; the owner's
 * answers of 2026-11-17: the 2 km round where the camera looks, WMS 1.3.0, a kept tile of another
 * server used and fetched again). The test kit's HTTP fake is the WMS and its documents the cache.
 */
class WmsTest {

  static final String LINK = OutputTest.LINK;
  static final UUID CAMERA = OutputTest.CAMERA;
  static final SecurityLabel UNCLASSIFIED = OutputTest.UNCLASSIFIED;
  static final String URL = "https://wms.example/ows";

  @TempDir Path imagery;

  FakePluginContext ctx;

  void start(Consumer<FakePluginContext.Builder> builder, Consumer<FakePluginContext> before) {
    FakePluginContext.Builder b = Manifest.context().compute(8).folder("imagery", imagery);
    builder.accept(b);
    ctx = b.build();
    Manifest.declareKinds(ctx); // camera-pose and vehicle-video, as ECore declares them
    before.accept(ctx);
    FmvPlugin plugin = new FmvPlugin(ctx::clock);
    plugin.init(ctx);
    plugin.start();
    ctx.runUntilIdle();
  }

  void start() {
    start(b -> { }, c -> { });
  }

  @AfterEach
  void stop() {
    if (ctx != null) {
      ctx.compute().stopAll();
      ctx.connections().stopAll();
      assertThat(ctx.handlerErrors()).isEmpty();
    }
  }

  /** The settings: one output link with a destination (the same link on each change of one test), and the WMS. */
  void use(String wms) {
    if (link == null) {
      link = OutputTest.out(LINK, "UAV North", OutputTest.to(OutputTest.freePort()));
    }
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + link + "],\"wms\":" + wms + "}"));
    ctx.runUntilIdle();
  }

  String link;

  static String wms(double metresPerPixel, String more) {
    return "{\"enabled\":true,\"url\":\"" + URL + "\",\"layer\":\"ortho\",\"crs\":\"EPSG:3006\",\"format\":\"image/jpeg\",\"tilePixels\":256,"
        + "\"metresPerPixel\":" + metresPerPixel + more + "}";
  }

  static final String SOURCED = ",\"source\":\"Example\",\"licence\":\"CC0-1.0\"";

  /** Two poses: the first lists the imagery folder (empty), the second plans the WMS tiles once the sets are known. */
  void fly() {
    for (int i = 0; i < 2; i++) {
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
      ctx.runUntilIdle();
      ctx.advance(Duration.ofMillis(40));
    }
    ctx.runUntilIdle();
  }

  /**
   * 2.1 s without poses and a tick, then the idle task's 60 s (owner AJG A): the camera has left,
   * its pipeline and view stopped (O2).
   */
  void land() {
    ctx.advance(Duration.ofMillis(2100));
    ctx.runUntilIdle();
    ctx.advance(Duration.ofSeconds(61));
    ctx.runUntilIdle();
  }

  String status() {
    ctx.advance(Duration.ofMillis(500));
    ctx.runUntilIdle();
    return FullStatus.of(ctx, ctx.pluginStatus().detail()); // the short status, then the tasks' details (M10)
  }

  static byte[] jpeg(Color colour) {
    try {
      BufferedImage im = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      g.setColor(colour);
      g.fillRect(0, 0, 256, 256);
      g.dispose();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(im, "jpeg", out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  static final Headers JPEG = Headers.of("Content-Type", "image/jpeg");

  /** The grid's tiles within 6 km of the camera, all that the round where it looks can hold. */
  static List<WmsGrid.Tile> near(WmsGrid grid, double km) {
    double[] xy = new double[2];
    grid.project(17.3, 62.4, xy);
    double m = km * 1000;
    double reach = grid.crs() == ImagerySet.Crs.EPSG_3006 ? m : m / 50_000;
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int r = grid.row(xy[1] - reach); r <= grid.row(xy[1] + reach); r++) {
      for (int c = grid.column(xy[0] - reach); c <= grid.column(xy[0] + reach); c++) {
        tiles.add(grid.tile(c, r));
      }
    }
    return tiles;
  }

  /** The tile under where the test pose looks: 1 000 m up, heading 45° and azimuth 90°, 30° down, so 1 732 m to the south-east. */
  static WmsGrid.Tile looked(WmsGrid grid) {
    double d = 1000 / Math.tan(Math.toRadians(30));
    double b = Math.toRadians(135);
    double lon = 17.3 + Math.toDegrees(d * Math.sin(b) / (6_371_009 * Math.cos(Math.toRadians(62.4))));
    double lat = 62.4 + Math.toDegrees(d * Math.cos(b) / 6_371_009);
    double[] xy = new double[2];
    grid.project(lon, lat, xy);
    return grid.tile(grid.column(xy[0]), grid.row(xy[1]));
  }

  void serve(WmsGrid grid, byte[] image) {
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().respond(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, Bytes.of(image));
    }
  }

  /** A tile as its block entry holds it (functions 32 and 50). */
  static WmsCache.Kept kept(WmsGrid.Tile t, String url, String layer, byte[] image) {
    return new WmsCache.Kept(t.column(), t.row(), 1_763_373_600_000L, url, layer, "image/jpeg", "Example", "CC0-1.0", Bytes.of(image));
  }

  /** Seeds one tile in its block entry of the plugin cache, as a run before left it. */
  static void seedTile(FakePluginContext c, WmsGrid grid, WmsGrid.Tile t, String url, String layer, byte[] image) {
    c.cache().seed(grid.blockKey(t.column(), t.row()), WmsCache.encode(grid, List.of(kept(t, url, layer, image))));
  }

  /** The kept tiles of every block entry in the plugin cache, by tile key. */
  Map<String, WmsCache.Kept> keptTiles(WmsGrid grid) {
    Map<String, WmsCache.Kept> tiles = new LinkedHashMap<>();
    for (String key : ctx.cache().keys()) {
      if (key.startsWith(WmsGrid.PREFIX)) {
        Map<Long, WmsCache.Kept> content = new LinkedHashMap<>();
        if (WmsCache.decode(key, ctx.cache().peek(key), content) != null) {
          content.values().forEach(k -> tiles.put(grid.key(k.column(), k.row()), k));
        }
      }
    }
    return tiles;
  }

  Set<String> fetchedUris() {
    Set<String> uris = new LinkedHashSet<>();
    for (HttpCall c : ctx.httpCalls()) {
      uris.add(c.uri().toString());
    }
    return uris;
  }

  // ------------------------------------------------------------------- criterion 33

  @Test
  void criterion33TheTilesAreFetchedOnceThenRenderedFromTheCacheWithTheServerGone() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10); // 2 560 m tiles: a handful in the round
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    Set<String> fetched = fetchedUris();
    assertThat(fetched).hasSizeBetween(3, 9).hasSameSizeAs(ctx.httpCalls()); // each tile once
    assertThat(fetched).allSatisfy(u -> assertThat(u).startsWith(URL + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=ortho&STYLES=&CRS=EPSG:3006&BBOX="));
    assertThat(fetched).contains(grid.getMap(URL, "ortho", "image/jpeg", looked(grid)).toString());
    assertThat(ctx.httpCalls()).allSatisfy(c -> assertThat(c.credential()).isNull());
    String line = status();
    assertThat(line).containsPattern("WMS imagery: fetching from wms\\.example, \\d+\\.\\d MB of 250 MB kept \\(\\d+ blocks?\\)").contains("source Example",
        "licence CC0-1.0", "wms fetched " + fetched.size());

    // the plugin cache (function 50): blocks of 4 × 4 tiles under the prefix, by the owner's key; no tile in the documents
    Set<String> blockKeys = new HashSet<>(ctx.cache().keys());
    assertThat(blockKeys).allSatisfy(key -> assertThat(PluginCache.checkKey(key)).matches("wms-tile-cache\\.3006-10\\.0-256-b\\d+-\\d+"));
    assertThat(ctx.documents().stored().keySet()).noneMatch(k -> k.startsWith(WmsGrid.PREFIX) || k.equals(WmsCache.OLD_INDEX_KEY));
    Map<String, WmsCache.Kept> kept = keptTiles(grid);
    assertThat(kept).hasSize(fetched.size());
    assertThat(blockKeys).hasSizeLessThan(fetched.size()); // several to a block
    kept.forEach((key, t) -> {
      assertThat(blockKeys).contains(grid.blockKey(t.column(), t.row()));
      assertThat(t.source()).isEqualTo("Example");
      assertThat(t.licence()).isEqualTo("CC0-1.0");
      assertThat(t.url()).isEqualTo(URL);
      assertThat(t.image().toArray()).isEqualTo(jpeg(Color.GREEN));
    });

    // the server gone: the camera flies again and the tiles come from the cache
    land();
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().fail(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), "connection refused");
    }
    fly();
    assertThat(ctx.httpCalls()).hasSize(fetched.size()); // no new call
    assertThat(status()).contains("wms from cache " + fetched.size()).doesNotContain("wms failed");
  }

  @Test
  void criterion73PastTheCacheSizeTheLeastRecentlyUsedBlocksGoAndTheMonitorSaysTheSizeOfTheLimit() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    WmsGrid.Tile used = looked(grid);
    long limit = 10L * 1024 * 1024;
    List<String> fillers = new ArrayList<>();
    start(b -> { }, c -> {
      seedTile(c, grid, used, URL, "ortho", jpeg(Color.BLUE)); // the oldest, but used below
      byte[] big = new byte[400_000];
      big[0] = (byte) 0xFF;
      big[1] = (byte) 0xD8;
      big[2] = (byte) 0xFF;
      for (int i = 0; ; i++) { // far away, a block each, until the cache is within 300 bytes of 10 MB
        WmsGrid.Tile f = grid.tile(5000 + 4 * i, 0);
        int room = (int) (limit - c.cache().bytes()) - 300;
        int size = Math.min(big.length, room - (WmsCache.encode(grid, List.of(kept(f, URL, "ortho", new byte[0]))).size()));
        if (size < 1000) {
          break;
        }
        c.cache().seed(grid.blockKey(f.column(), f.row()), WmsCache.encode(grid, List.of(kept(f, URL, "ortho", java.util.Arrays.copyOf(big, size)))));
        fillers.add(grid.blockKey(f.column(), f.row()));
      }
    });
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED + ",\"cacheMegabytes\":10"));
    fly();
    int fetched = ctx.httpCalls().size();
    assertThat(fetched).isGreaterThanOrEqualTo(2);
    assertThat(fetchedUris()).doesNotContain(grid.getMap(URL, "ortho", "image/jpeg", used).toString()); // kept: from the cache
    assertThat(ctx.cache().currentLimit()).isEqualTo(limit);
    assertThat(ctx.cache().bytes()).isLessThanOrEqualTo(limit);

    // past the 10 MB the least recently used blocks went: the first fillers, not the used tile's block (read: a use)
    List<String> keys = ctx.cache().keys();
    assertThat(keys).contains(grid.blockKey(used.column(), used.row())).doesNotContain(fillers.get(0)).contains(fillers.get(fillers.size() - 1));
    assertThat(keys.indexOf(grid.blockKey(used.column(), used.row()))).isGreaterThan(keys.indexOf(fillers.get(fillers.size() - 1)));
    ctx.advance(WmsCache.USAGE_EVERY); // the count: asked at most once a minute
    frames();
    assertThat(source().getObject("tiles").getNumber("bytes").doubleValue()).isEqualTo(ctx.cache().bytes());
    assertThat(source().getObject("tiles").getNumber("blocks").doubleValue()).isEqualTo(keys.size());
    assertThat(source().getObject("tiles").getNumber("limitMegabytes").doubleValue()).isEqualTo(10);
    assertThat(source().getObject("tiles").get("notKeeping")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);
    assertThat(status()).containsPattern("\\d+\\.\\d MB of 10 MB kept \\(" + keys.size() + " blocks\\)").contains("wms from cache 1", "wms fetched " + fetched);
  }

  @Test
  void criterion76AtTheDrivesReserveTilesAreDrawnNotKeptAndTheWmsLineSaysWhy() {
    start(b -> { }, c -> c.cache().driveReserve(true));
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    int fetched = ctx.httpCalls().size();
    assertThat(fetched).isPositive();
    assertThat(ctx.cache().keys()).isEmpty();
    assertThat(status()).contains("wms fetched " + fetched, "kept (0 blocks); not keeping tiles (the drive is nearly full)");
    assertThat(source().getObject("tiles").getString("notKeeping")).isEqualTo("the drive is nearly full");
    assertThat(ctx.effectiveStatus().state()).isEqualTo(dev.emcc.sdk.PluginState.OK); // the plugin's status stays as it is
  }

  @Test
  void criterion48WithoutASourceOrALicenceTheWmsFetchesAndTheMonitorSaysTheyAreNotGiven() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, ",\"source\":\"\",\"licence\":\"\""));
    fly();
    assertThat(ctx.httpCalls()).isNotEmpty();
    assertThat(status()).contains("WMS imagery: fetching from wms.example", "source not given, licence not given");
    // the kept tiles keep the empty values
    assertThat(keptTiles(grid)).isNotEmpty().allSatisfy((key, t) -> {
      assertThat(t.source()).isEmpty();
      assertThat(t.licence()).isEmpty();
    });
    // one of the two given: the line names it, and says the other is not
    use(wms(10, ",\"source\":\"Example\""));
    assertThat(status()).contains("source Example, licence not given");
  }

  @Test
  void criterion33AKeptTileOfAnotherLayerIsUsedAndFetchedAgain() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    WmsGrid.Tile old = looked(grid);
    start(b -> { }, c -> seedTile(c, grid, old, URL, "old-layer", jpeg(Color.BLUE)));
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    assertThat(status()).contains("wms from cache 1"); // used at once
    assertThat(fetchedUris()).contains(grid.getMap(URL, "ortho", "image/jpeg", old).toString()); // and fetched again from the layer set now
    WmsCache.Kept replaced = keptTiles(grid).get(old.key());
    assertThat(replaced.layer()).isEqualTo("ortho");
    assertThat(replaced.image().toArray()).isEqualTo(jpeg(Color.GREEN));
  }

  // ------------------------------------------------------------------- the owner's answers and O7

  @Test
  void aKeptTileOfAnotherServerIsUsedAndFetchedAgainOwner20261117() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    WmsGrid.Tile old = looked(grid);
    start(b -> { }, c -> seedTile(c, grid, old, "https://old.example/wms", "ortho", jpeg(Color.BLUE)));
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    assertThat(fetchedUris()).contains(grid.getMap(URL, "ortho", "image/jpeg", old).toString());
    WmsCache.Kept replaced = keptTiles(grid).get(old.key());
    assertThat(replaced.url()).isEqualTo(URL);
    assertThat(replaced.image().toArray()).isEqualTo(jpeg(Color.GREEN));
    assertThat(status()).contains("wms from cache 1");
  }

  @Test
  void aKeptTileOfAnotherTileSizeIsNeverUsed() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    WmsGrid.Tile other = looked(grid);
    WmsGrid large = new WmsGrid(ImagerySet.Crs.EPSG_3006, 512, 10); // the same column and row, twice the ground
    start(b -> { }, c -> seedTile(c, large, other, URL, "ortho", jpeg(Color.BLUE)));
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    assertThat(fetchedUris()).contains(grid.getMap(URL, "ortho", "image/jpeg", other).toString());
    assertThat(status()).doesNotContain("wms from cache");
    // a block of its own, by its tile size; the other block left as it was
    assertThat(WmsCache.decode(grid.blockKey(other.column(), other.row()), ctx.cache().peek(grid.blockKey(other.column(), other.row())), new LinkedHashMap<>()))
        .isEqualTo(grid);
    assertThat(WmsCache.decode(large.blockKey(other.column(), other.row()), ctx.cache().peek(large.blockKey(other.column(), other.row())), new LinkedHashMap<>()))
        .isEqualTo(large);
  }

  @Test
  void criterion67EightRequestsAtATimeByDefaultTwelveOnceSetAndAGetCapabilitiesStillGoesOut() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1); // 256 m tiles: about 240 in the round
    for (WmsGrid.Tile t : near(grid, 6)) { // the fake holds its answers
      ctx.upstream().respondAfter(Duration.ofSeconds(8), grid.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, Bytes.of(jpeg(Color.GREEN)));
    }
    use(wms(1, SOURCED));
    fly();
    assertThat(ctx.httpCalls()).hasSize(WmsSettings.DEFAULT_REQUESTS_AT_ONCE);
    for (int s = 0; s < 3; s++) { // never a ninth while the 8 are under way
      ctx.advance(Duration.ofSeconds(1));
      ctx.runUntilIdle();
      assertThat(ctx.httpCalls()).hasSize(8);
    }
    assertThat(status()).contains("waiting");

    use(wms(1, SOURCED + ",\"requestsAtOnce\":12")); // the next request, without a restart or a new plan
    ctx.advance(Duration.ofMillis(500));
    ctx.runUntilIdle();
    assertThat(ctx.httpCalls()).hasSize(12);
    ctx.advance(Duration.ofSeconds(1));
    ctx.runUntilIdle();
    assertThat(ctx.httpCalls()).hasSize(12);

    String caps = WmsCapabilities.request(URL).toString(); // with 12 tiles under way, the SDK's 16 leave room for GetCapabilities
    ctx.upstream().respond(caps, 200, Headers.of("Content-Type", "text/xml"), Bytes.utf8(CAPABILITIES));
    var call = ctx.post("/wms/capabilities", JsonObject.empty());
    ctx.runUntilIdle();
    assertThat(call.reply().status()).isEqualTo(200);
    assertThat(ctx.httpCalls()).hasSize(13).last().satisfies(c -> assertThat(c.uri().toString()).isEqualTo(caps));
  }

  @Test
  void o7AtMostTwentyASecond() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1); // 256 m tiles: about 240 in the round
    serve(grid, jpeg(Color.GREEN));
    use(wms(1, SOURCED));
    fly();
    assertThat(ctx.httpCalls()).hasSize(WmsCache.MAX_PER_SECOND);
    ctx.advance(Duration.ofMillis(1500));
    ctx.runUntilIdle();
    assertThat(ctx.httpCalls()).hasSize(2 * WmsCache.MAX_PER_SECOND);
    assertThat(status()).contains("waiting");
  }

  @Test
  void theTokenSettingNamesTheCallsCredentialNeverTheToken() {
    start(b -> b.httpCredentials("lantmateriet"), c -> { });
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED + ",\"token\":\"lantmateriet\""));
    fly();
    assertThat(ctx.httpCalls()).isNotEmpty().allSatisfy(c -> {
      assertThat(c.credential()).isEqualTo("lantmateriet");
      assertThat(c.uri().toString()).doesNotContain("lantmateriet");
    });
    assertThat(status()).contains("wms fetched");
  }

  @Test
  void aWmsExceptionIsNoTileItIsCountedAndNamed() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().respond(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, Headers.of("Content-Type", "text/xml"),
          Bytes.utf8("<ServiceExceptionReport><ServiceException>Layer not defined</ServiceException></ServiceExceptionReport>"));
    }
    use(wms(10, SOURCED));
    fly();
    String line = status();
    assertThat(line).contains("wms failed", "last failure: not an image", "0.0 MB of 250 MB kept (0 blocks)");
    assertThat(ctx.cache().keys()).isEmpty();
  }

  // ------------------------------------------------------------------- criterion 50: why a source does not work

  ChannelInfo outChannel() {
    return ctx.channels().offered().stream().filter(c -> c.id().equals(new ChannelId("fmv", "out-" + LINK))).findFirst().orElseThrow();
  }

  long logged(String text) {
    return ctx.logEntries().stream().filter(e -> e.message().contains(text)).count();
  }

  void serveAll(WmsGrid grid, int status, Headers headers, Bytes body) {
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().respond(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), status, headers, body);
    }
  }

  /** A JPEG with a stripe across it: imagery, not one colour. */
  static byte[] striped() {
    try {
      BufferedImage im = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      g.setColor(Color.GREEN);
      g.fillRect(0, 0, 256, 256);
      g.setColor(Color.BLUE);
      g.fillRect(0, 100, 256, 40);
      g.dispose();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(im, "jpeg", out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** The camera flies again: a new pipeline and view, so every tile is wanted again. */
  void flyAgain() {
    land();
    fly();
    ctx.advance(Duration.ofMillis(40));
    ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
    ctx.runUntilIdle();
  }

  /** Each reason's text where the brief puts it: the WMS line with its time, the channel's detail with READY, the log once. */
  /** More frames' poses: the task loads a few tiles at each frame and says what it drew; a gap of 0.5 s would be a new start. */
  void frames() {
    for (int i = 0; i < 8; i++) {
      ctx.advance(Duration.ofMillis(40));
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
      ctx.runUntilIdle();
      ctx.computeTask("render-" + LINK).awaitIdle();
      ctx.runUntilIdle();
    }
  }

  void assertReason(String reason) {
    frames();
    assertThat(outChannel().state()).isEqualTo(ChannelState.READY); // the camera still renders
    assertThat(outChannel().stateDetail()).isEqualTo(("WMS: " + reason).length() > ChannelInfo.MAX_STATE_DETAIL
        ? ("WMS: " + reason).substring(0, ChannelInfo.MAX_STATE_DETAIL - 1) + "…" : "WMS: " + reason);
    assertThat(status()).contains("WMS imagery: not fetching from wms.example (" + reason + ", since 20");
    assertThat(logged("WMS: wms.example does not work: " + reason)).isEqualTo(1); // once, not per tile
  }

  @Test
  void criterion50NoConnectionIsServerNotReachedAndATileArrivingEndsIt() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().fail(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), "java.net.ConnectException: Connection refused");
    }
    use(wms(10, SOURCED));
    fly();
    assertThat(ctx.httpCalls().size()).isGreaterThan(1);
    assertReason("server not reached");

    serve(grid, striped()); // the server back: a tile arrives
    flyAgain();
    String line = status();
    assertThat(line).contains("WMS imagery: fetching from wms.example").doesNotContain("not fetching");
    assertThat(outChannel().stateDetail()).isEmpty();
    assertThat(logged("WMS: wms.example works again (\"server not reached\" since 20")).isEqualTo(1);
  }

  @Test
  void criterion50Http404() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serveAll(grid, 404, Headers.of("Content-Type", "text/html"), Bytes.utf8("<html>Not Found</html>"));
    use(wms(10, SOURCED));
    fly();
    assertReason("HTTP 404");
  }

  @Test
  void criterion50Http401NamesTheToken() {
    start(b -> b.httpCredentials("lantmateriet"), c -> { });
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serveAll(grid, 401, Headers.of("Content-Type", "text/plain"), Bytes.utf8("Unauthorized"));
    use(wms(10, SOURCED + ",\"token\":\"lantmateriet\""));
    fly();
    assertReason("HTTP 401 (token lantmateriet)"); // the credential's name, never its value
  }

  static Bytes report(String code, String text) {
    return Bytes.utf8("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ServiceExceptionReport version=\"1.3.0\" xmlns=\"http://www.opengis.net/ogc\">"
        + "<ServiceException code=\"" + code + "\">\n      " + text + "\n</ServiceException></ServiceExceptionReport>");
  }

  @Test
  void criterion50ServiceExceptionsNameTheLayerTheFormatAndTheCrs() {
    String[][] cases = {
        {"LayerNotDefined", "Could not find layer ortho", "unknown layer ortho"},
        {"InvalidFormat", "Unsupported format", "unknown format image/jpeg"},
        {"InvalidCRS", "Unsupported CRS", "the server does not offer EPSG:3006"},
        {"OperationNotSupported", "x".repeat(300), "service exception: OperationNotSupported " + "x".repeat(200 - "OperationNotSupported ".length() - 1) + "…"},
    };
    for (String[] c : cases) {
      start();
      WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
      serveAll(grid, 200, Headers.of("Content-Type", "application/vnd.ogc.se_xml"), report(c[0], c[1]));
      use(wms(10, SOURCED));
      fly();
      assertReason(c[2]);
      assertThat(ctx.cache().keys()).isEmpty(); // nothing kept
      stop();
      ctx = null;
    }
  }

  @Test
  void criterion50OneColourTilesAreNoImageryForTheArea() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.WHITE)); // a server with nothing there answers blank tiles
    use(wms(10, SOURCED));
    fly();
    ctx.computeTask("render-" + LINK).awaitIdle();
    ctx.runUntilIdle();
    assertReason(WmsCache.NO_IMAGERY);
  }

  @Test
  void criterion50SomeTilesOfOneColourWhileOthersAreStillComingAreNoReason() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    WmsGrid.Tile first = looked(grid);
    for (WmsGrid.Tile t : near(grid, 6)) { // blank, but all except one a second late
      String uri = grid.getMap(URL, "ortho", "image/jpeg", t).toString();
      if (t.key().equals(first.key())) {
        ctx.upstream().respond(uri, 200, JPEG, Bytes.of(jpeg(Color.WHITE)));
      } else {
        ctx.upstream().respondAfter(Duration.ofSeconds(1), uri, 200, JPEG, Bytes.of(jpeg(Color.WHITE)));
      }
    }
    use(wms(10, SOURCED));
    fly();
    frames(); // 0.32 s: the first tile drawn, the others not yet here
    assertThat(outChannel().stateDetail()).isEmpty();
    assertThat(logged(WmsCache.NO_IMAGERY)).isZero();
    for (int i = 0; i < 10; i++) {
      frames(); // 3.2 s, a pose each frame so that the camera flies on: four calls at a time, each answered a second late
    }
    assertReason(WmsCache.NO_IMAGERY); // all drawn, all blank
  }

  @Test
  void criterion50AfterASettingsChangeTheTilesDrawnBeforeSayNothing() {
    start(b -> { }, c -> c.cache().driveReserve(true)); // nothing is kept, so the second layer's tiles cannot come from the cache
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.WHITE));
    use(wms(10, SOURCED));
    fly();
    assertReason(WmsCache.NO_IMAGERY); // every tile of the layer blank

    WmsGrid.Tile first = looked(grid);
    for (WmsGrid.Tile t : near(grid, 6)) { // another layer: the same keys, blank too, but all except one a second late
      String uri = grid.getMap(URL, "ortho2", "image/jpeg", t).toString();
      if (t.key().equals(first.key())) {
        ctx.upstream().respond(uri, 200, JPEG, Bytes.of(jpeg(Color.WHITE)));
      } else {
        ctx.upstream().respondAfter(Duration.ofSeconds(1), uri, 200, JPEG, Bytes.of(jpeg(Color.WHITE)));
      }
    }
    use(wms(10, SOURCED).replace("\"layer\":\"ortho\"", "\"layer\":\"ortho2\"")); // the link itself unchanged: its view plans again
    frames();
    assertThat(outChannel().stateDetail()).isEmpty(); // the first tile alone says nothing yet
    assertThat(logged("does not work: " + WmsCache.NO_IMAGERY)).isEqualTo(1); // only the first layer's
  }

  @Test
  void theReasonsBeyondTheBrief() {
    String[][] cases = { // status, body or failure, reason; "!" fails the call with that text
        {"403", "Forbidden", "HTTP 403 (no token set)"},
        {"200", "<html>maintenance</html>", "not an image"},
        {"!", "redirect not followed (SDK v1): 302", "the server redirects (not followed)"},
        {"!", "response body larger than 1048576 bytes", "a tile larger than 1 MiB"},
        {"200", "<ServiceExceptionReport version=\"1.1.1\"><ServiceException code=\"InvalidSRS\">no</ServiceException></ServiceExceptionReport>",
            "the server does not offer EPSG:3006"},
    };
    for (String[] c : cases) {
      start();
      link = null;
      WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
      for (WmsGrid.Tile t : near(grid, 6)) {
        String uri = grid.getMap(URL, "ortho", "image/jpeg", t).toString();
        if (c[0].equals("!")) {
          ctx.upstream().fail(uri, c[1]);
        } else {
          ctx.upstream().respond(uri, Integer.parseInt(c[0]), Headers.of("Content-Type", "text/html"), Bytes.utf8(c[1]));
        }
      }
      use(wms(10, SOURCED));
      fly();
      assertReason(c[2]);
      stop();
      ctx = null;
    }
  }

  @Test
  void aTokenWithoutItsCredentialOnThisServerIsNamed() {
    start(); // no credential "lantmateriet" configured
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, striped());
    use(wms(10, SOURCED + ",\"token\":\"lantmateriet\""));
    fly();
    assertReason("no credential lantmateriet on this server");
  }

  @Test
  void criterion50ASettingsChangeEndsTheReason() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serveAll(grid, 404, Headers.of("Content-Type", "text/html"), Bytes.utf8("<html>Not Found</html>"));
    use(wms(10, SOURCED));
    fly();
    assertReason("HTTP 404");
    use(wms(5, SOURCED)); // the admin changes the source's settings
    assertThat(status()).doesNotContain("HTTP 404,").contains("WMS imagery: fetching from wms.example");
    assertThat(logged("the settings changed; \"HTTP 404\"")).isEqualTo(1);
  }

  @Test
  void criterion50AnEmptyImageIsNoImageryAndATileWithImageryEndsIt() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serveAll(grid, 200, JPEG, Bytes.of(new byte[0]));
    use(wms(10, SOURCED));
    fly();
    assertReason(WmsCache.NO_IMAGERY);

    serve(grid, striped());
    flyAgain();
    frames();
    assertThat(outChannel().stateDetail()).isEmpty();
    assertThat(status()).contains("WMS imagery: fetching from wms.example");
    assertThat(logged("works again (\"" + WmsCache.NO_IMAGERY + "\"")).isEqualTo(1);
  }

  @Test
  void criterion50AnXmlAnswerWithADtdOrAnExternalEntityIsRefusedAndFetchesNothing() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serveAll(grid, 200, Headers.of("Content-Type", "text/xml"), Bytes.utf8("<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"http://evil.example/x\">]>"
        + "<ServiceExceptionReport><ServiceException code=\"LayerNotDefined\">&x;</ServiceException></ServiceExceptionReport>"));
    use(wms(10, SOURCED));
    fly();
    assertReason("not an image (XML with a DTD, refused)");
    assertThat(ctx.httpCalls()).allSatisfy(c -> assertThat(c.uri().getHost()).isEqualTo("wms.example")); // nothing from the entity's host
  }

  // ------------------------------------------------------------------- M10: the short status, the long lines in the task's details

  @Test
  void thePluginsStatusHasEachLinksStateAndTheWmsShortTheCountersAreInTheTasksDetails() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    status();
    String plugin = ctx.pluginStatus().detail();
    assertThat(plugin).matches("UAV North: Rendering Hawk 1 640×360 25 to 127\\.0\\.0\\.1:\\d+; WMS: fetching from wms\\.example, \\d+\\.\\d MB of 250 MB kept \\(\\d+ blocks?\\); Ground: no height service"); // the ground's part after the WMS's (M12)
    assertThat(plugin).doesNotContain("poses/min", "wms fetched", "source Example");
    var details = ctx.computeTask("render-" + LINK).details();
    assertThat(details.get("status")).startsWith("UAV North [out, udp 127.0.0.1:").contains("poses/min", "frames/min", "wms fetched");
    assertThat(details.get("wms")).startsWith("WMS imagery: fetching from wms.example, ").contains(" MB of 250 MB kept (", "source Example", "licence CC0-1.0");
    assertThat(details.get("ground")).startsWith("no height service, 0 tiles held, 0 asks/min");
  }

  @Test
  void aSourceThatDoesNotWorkIsShortInThePluginsStatusWithItsReason() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serveAll(grid, 404, Headers.of("Content-Type", "text/html"), Bytes.utf8("<html>Not Found</html>"));
    use(wms(10, SOURCED));
    fly();
    status();
    // a fault first, so that "… and N more" never hides it
    assertThat(ctx.pluginStatus().detail()).startsWith("WMS: not fetching from wms.example (HTTP 404), 0.0 MB of 250 MB kept (0 blocks); UAV North: Rendering Hawk 1");
  }

  // ------------------------------------------------------------------- M10 F9: the source's endpoints (criterion 54)

  static final String CAPABILITIES = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><WMS_Capabilities version=\"1.3.0\" xmlns=\"http://www.opengis.net/wms\">"
      + "<Service><Name>WMS</Name></Service><Capability><Request><GetMap><Format>image/png</Format><Format>image/jpeg</Format>"
      + "<Format>image/tiff</Format></GetMap></Request><Layer><Title>Root</Title><CRS>EPSG:4326</CRS>"
      + "<Layer><Name>ortho</Name><Title>Orthophoto</Title><CRS>EPSG:3006</CRS></Layer>"
      + "<Layer><Name>roads</Name><Title>Roads</Title></Layer></Layer></Capability></WMS_Capabilities>";

  JsonObject source() {
    var call = ctx.call("/wms/source");
    ctx.runUntilIdle();
    assertThat(call.reply().status()).isEqualTo(200);
    return (JsonObject) TestJson.parse(call.reply().body().toUtf8());
  }

  @Test
  void criterion54CapabilitiesNeedSettingsAdminAndAskTheSavedServerOnlyWhateverTheRequestCarries() {
    start();
    String saved = WmsCapabilities.request(URL).toString();
    ctx.upstream().respond(saved, 200, Headers.of("Content-Type", "text/xml"), Bytes.utf8(CAPABILITIES));
    use(wms(10, SOURCED));
    var viewer = dev.emcc.sdk.User.of("u1", "Viewer", Set.of("plugin.fmv.view"));
    var refused = ctx.post("/wms/capabilities", JsonObject.empty(), viewer);
    ctx.runUntilIdle();
    assertThat(refused.reply().status()).isEqualTo(403);
    assertThat(ctx.call("/wms/source", viewer).reply().status()).isEqualTo(403);
    assertThat(ctx.httpCalls()).isEmpty();

    var call = ctx.post("/wms/capabilities", TestJson.parse("{\"url\":\"https://evil.example/wms\",\"host\":\"evil.example\"}")); // ignored
    ctx.runUntilIdle();
    assertThat(call.reply().status()).isEqualTo(200);
    assertThat(ctx.httpCalls()).singleElement().satisfies(c -> assertThat(c.uri().toString()).isEqualTo(saved));
    JsonObject answer = (JsonObject) TestJson.parse(call.reply().body().toUtf8());
    JsonObject caps = answer.getObject("capabilities");
    assertThat(caps.getString("url")).isEqualTo(URL);
    assertThat(((JsonArray) caps.get("formats")).values()).extracting(v -> ((JsonString) v).value()).containsExactly("image/png", "image/jpeg", "image/tiff");
    List<JsonValue> layers = ((JsonArray) caps.get("layers")).values();
    assertThat(layers).hasSize(2);
    JsonObject ortho = (JsonObject) layers.get(0);
    assertThat(ortho.getString("name")).isEqualTo("ortho");
    assertThat(ortho.getString("title")).isEqualTo("Orthophoto");
    assertThat(((JsonArray) ortho.get("crs")).values()).extracting(v -> ((JsonString) v).value()).containsExactly("EPSG:4326", "EPSG:3006"); // inherited first
    assertThat(((JsonArray) ((JsonObject) layers.get(1)).get("crs")).values()).extracting(v -> ((JsonString) v).value()).containsExactly("EPSG:4326");
  }

  @Test
  void criterion54TheSourceGivesTheTileCountsAndTheReason() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    status();
    JsonObject s = source();
    assertThat(s.getString("url")).isEqualTo(URL);
    assertThat(s.get("capabilities")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE); // none asked yet
    assertThat(s.get("reason")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);
    ctx.advance(WmsCache.USAGE_EVERY); // the cache's usage: asked at most once a minute (function 50)
    frames();
    JsonObject tiles = source().getObject("tiles");
    int fetched = ctx.httpCalls().size();
    assertThat(tiles.getNumber("blocks").doubleValue()).isEqualTo(ctx.cache().keys().size()).isPositive();
    assertThat(tiles.getNumber("fetched").doubleValue()).isEqualTo(fetched);
    assertThat(tiles.getNumber("bytes").doubleValue()).isEqualTo(ctx.cache().bytes()).isPositive();
    assertThat(tiles.get("notKeeping")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);

    WmsGrid finer = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 5); // other tiles, not kept: fetched, and the server answers 404
    for (WmsGrid.Tile t : near(finer, 6)) {
      ctx.upstream().respond(finer.getMap(URL, "ortho", "image/jpeg", t).toString(), 404, Headers.of("Content-Type", "text/html"), Bytes.utf8("no"));
    }
    use(wms(5, SOURCED));
    flyAgain();
    JsonObject reason = source().getObject("reason");
    assertThat(reason.getString("text")).isEqualTo("HTTP 404");
    assertThat(reason.getString("since")).startsWith("20");
  }

  @Test
  void criterion54WithoutASavedServerTheCapabilitiesSaySoAndAFailureGivesItsReason() {
    start();
    var none = ctx.post("/wms/capabilities", JsonObject.empty());
    ctx.runUntilIdle();
    assertThat(none.reply().status()).isEqualTo(409);
    assertThat(none.reply().body().toUtf8()).contains("save its address first");

    ctx.upstream().respond(WmsCapabilities.request(URL).toString(), 200, Headers.of("Content-Type", "text/xml"),
        Bytes.utf8("<ServiceExceptionReport><ServiceException code=\"InvalidUpdateSequence\">busy</ServiceException></ServiceExceptionReport>"));
    use(wms(10, SOURCED));
    var failed = ctx.post("/wms/capabilities", JsonObject.empty());
    ctx.runUntilIdle();
    JsonObject answer = (JsonObject) TestJson.parse(failed.reply().body().toUtf8());
    assertThat(answer.getString("capabilitiesReason")).isEqualTo("service exception: InvalidUpdateSequence busy");
    assertThat(answer.get("capabilities")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);
  }

  @Test
  void aUrlNoUriTakesFetchesNothingAndBreaksNothing() {
    start();
    use("{\"enabled\":true,\"url\":\"https://wms.example/a|b\",\"layer\":\"ortho\"" + SOURCED + "}");
    fly();
    assertThat(ctx.httpCalls()).isEmpty();
    assertThat(status()).contains("WMS imagery: not fetching (no server)");
    // the handler threw nothing: checked after each test
  }

  @Test
  void offByDefaultNoRequestAndNoLine() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 1);
    serve(grid, jpeg(Color.GREEN));
    String link = OutputTest.out(LINK, "UAV North", OutputTest.to(OutputTest.freePort()));
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + link + "]}"));
    ctx.runUntilIdle();
    fly();
    assertThat(ctx.httpCalls()).isEmpty();
    assertThat(status()).doesNotContain("WMS");
  }

  /** Encodes what waits in the link's newest encoder (the test kit's takes two pictures at most until then). */
  void encodeAll() {
    var e = ctx.conversions().encoders().getLast();
    while (e.state() == dev.emcc.sdk.testkit.FakeConversions.FakeConversion.State.RUNNING && e.waiting() > 0) {
      byte[] au = new byte[600];
      au[2] = 1;
      au[3] = 0x09;
      au[4] = (byte) 0xF0;
      au[7] = 1;
      au[8] = 0x65;
      e.emit(true, Bytes.of(au));
    }
  }

  /** A pose at 750 m, heading east and looking right (south), 30° down, at {@code lon} on 62.4° N. */
  DeclaredItem poseAt(double lon) {
    String json = String.format(java.util.Locale.ROOT, """
        {"camera":"%s","time":"%s","platform":{"position":[%.7f,62.4,750],"heading":90,"pitch":0,"roll":0,"name":"Hawk 1"},
         "pointing":{"azimuth":90,"depression":30,"roll":0},"fieldOfView":{"horizontal":20,"vertical":11.4},
         "frame":{"width":640,"height":360,"rate":25}}""", CAMERA, ctx.clock(), lon);
    return new DeclaredItem("fmv.camera-pose", CAMERA, UNCLASSIFIED, (JsonObject) TestJson.parse(json));
  }

  /** The share of the picture's near half (its lower half) whose chroma is the tiles' green, in per cent. */
  int greenShare() {
    byte[] pic = ctx.conversions().encoders().getLast().pictures().getLast().data().toArray();
    int w = 640;
    int h = 360;
    int green = 0;
    int all = 0;
    for (int y = h / 4; y < h / 2; y++) {
      for (int x = 0; x < w / 2; x++) {
        all++;
        if ((pic[w * h + y * (w / 2) + x] & 0xFF) < 90) { // Cb of green is about 50, grey's 128
          green++;
        }
      }
    }
    return 100 * green / all;
  }

  @Test
  void t5Finding3AnEpsg4326TileIsDrawnWhereThePictureLooksAtAPointWhereLatitudeIsNotLongitude() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_4326, 256, 10);
    WmsGrid.Tile seen = looked(grid); // where the test pose's line of sight meets the ground: about 17.33 E, 62.39 N
    assertThat(seen.spec().minX()).isLessThan(17.4).isGreaterThan(17.3);
    assertThat(seen.spec().minY()).isGreaterThan(62.3).isLessThan(62.4);
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().respond(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, Bytes.of(jpeg(t.key().equals(seen.key()) ? Color.GREEN : Color.GRAY)));
    }
    assertThat(grid.getMap(URL, "ortho", "image/jpeg", seen).toString()).contains("&CRS=EPSG:4326&BBOX=" + String.format(java.util.Locale.ROOT, "%.6f", seen.spec().minY()).substring(0, 6)); // latitude first
    use(wms(10, SOURCED).replace("EPSG:3006", "EPSG:4326"));
    String task = "render-" + LINK;
    for (int i = 0; i < 20; i++) {
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
      ctx.runUntilIdle();
      if (ctx.compute().names().contains(task)) {
        ctx.computeTask(task).awaitIdle();
        encodeAll();
        ctx.computeTask(task).awaitIdle();
      }
      ctx.advance(Duration.ofMillis(40));
    }
    byte[] pic = ctx.conversions().encoders().getLast().pictures().getLast().data().toArray();
    int w = 640;
    int h = 360;
    int cb = pic[w * h + (h / 4) * (w / 2) + w / 4] & 0xFF; // the picture's centre, in the Cb plane
    int cr = pic[w * h + (w / 2) * (h / 2) + (h / 4) * (w / 2) + w / 4] & 0xFF;
    assertThat(cb).as("the centre has the green tile's chroma, not grey (128)").isLessThan(90);
    assertThat(cr).isLessThan(90);
  }

  // ------------------------------------------------------------------- M11, EPSG:3857 (function 47)

  static final Color[] QUARTERS = {Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW}; // top left, top right, bottom left, bottom right

  static byte[] quarters() {
    try {
      BufferedImage im = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
      var g = im.createGraphics();
      for (int q = 0; q < 4; q++) {
        g.setColor(QUARTERS[q]);
        g.fillRect(q % 2 * 128, q / 2 * 128, 128, 128);
      }
      g.dispose();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(im, "jpeg", out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void criterion71AnEpsg3857TileInFourColoursShowsTheQuarterWhereThePictureLooks() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 10).at(62.4);
    assertThat(grid.level()).isEqualTo(13);
    WmsGrid.Tile seen = looked(grid); // where the test pose's line of sight meets the ground: about 17.33 E, 62.39 N
    double d = 1000 / Math.tan(Math.toRadians(30));
    double b = Math.toRadians(135);
    double[] xy = new double[2];
    grid.project(17.3 + Math.toDegrees(d * Math.sin(b) / (6_371_009 * Math.cos(Math.toRadians(62.4)))), 62.4 + Math.toDegrees(d * Math.cos(b) / 6_371_009), xy);
    ImagerySet.TileSpec spec = seen.spec();
    double fx = (xy[0] - spec.minX()) / (spec.maxX() - spec.minX());
    double fy = (spec.maxY() - xy[1]) / (spec.maxY() - spec.minY()); // from the top, as the image's rows
    assertThat(Math.abs(fx - 0.5)).as("not on a quarter's edge").isGreaterThan(0.1);
    assertThat(Math.abs(fy - 0.5)).isGreaterThan(0.1);
    int quarter = (fy < 0.5 ? 0 : 2) + (fx < 0.5 ? 0 : 1);
    for (int r = seen.row() - 3; r <= seen.row() + 3; r++) {
      for (int c = seen.column() - 3; c <= seen.column() + 3; c++) {
        WmsGrid.Tile t = grid.tile(c, r);
        ctx.upstream().respond(grid.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG,
            Bytes.of(t.key().equals(seen.key()) ? quarters() : jpeg(Color.GRAY)));
      }
    }
    use(wms(10, SOURCED).replace("EPSG:3006", "EPSG:3857"));
    String task = "render-" + LINK;
    for (int i = 0; i < 20; i++) {
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
      ctx.runUntilIdle();
      if (ctx.compute().names().contains(task)) {
        ctx.computeTask(task).awaitIdle();
        encodeAll();
        ctx.computeTask(task).awaitIdle();
      }
      ctx.advance(Duration.ofMillis(40));
    }
    assertThat(fetchedUris()).contains(grid.getMap(URL, "ortho", "image/jpeg", seen).toString());
    byte[] pic = ctx.conversions().encoders().getLast().pictures().getLast().data().toArray();
    int w = 640;
    int h = 360;
    int cb = pic[w * h + (h / 4) * (w / 2) + w / 4] & 0xFF; // the picture's centre, in the Cb plane
    int cr = pic[w * h + (w / 2) * (h / 2) + (h / 4) * (w / 2) + w / 4] & 0xFF;
    int nearest = -1;
    double best = Double.MAX_VALUE;
    for (int q = 0; q < 4; q++) { // BT.601's chroma of each quarter's colour
      Color c = QUARTERS[q];
      double qcb = 128 - 0.1687 * c.getRed() - 0.3313 * c.getGreen() + 0.5 * c.getBlue();
      double qcr = 128 + 0.5 * c.getRed() - 0.4187 * c.getGreen() - 0.0813 * c.getBlue();
      double dist = Math.hypot(qcb - cb, qcr - cr);
      if (dist < best) {
        best = dist;
        nearest = q;
      }
    }
    assertThat(nearest).as("the centre (Cb %d, Cr %d) shows the quarter where the camera looks", cb, cr).isEqualTo(quarter);
  }

  @Test
  void anotherLayerSetWhileTheCameraFliesUsesTheKeptTilesAndFetchesThemAgainInEpsg3857() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3857, 256, 10).at(62.4);
    WmsGrid.Tile seen = looked(grid);
    for (String layer : new String[] {"ortho", "other"}) {
      for (int r = seen.row() - 3; r <= seen.row() + 3; r++) {
        for (int c = seen.column() - 3; c <= seen.column() + 3; c++) {
          ctx.upstream().respond(grid.getMap(URL, layer, "image/jpeg", grid.tile(c, r)).toString(), 200, JPEG, Bytes.of(jpeg(Color.GREEN)));
        }
      }
    }
    String mercator = wms(10, SOURCED).replace("EPSG:3006", "EPSG:3857");
    use(mercator);
    fly();
    int first = ctx.httpCalls().size();
    assertThat(first).isPositive();
    use(mercator.replace("\"layer\":\"ortho\"", "\"layer\":\"other\"")); // the camera flies on: no landing
    for (int i = 0; i < 3; i++) {
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
      ctx.runUntilIdle();
      ctx.advance(Duration.ofMillis(40));
    }
    ctx.advance(Duration.ofSeconds(2));
    ctx.runUntilIdle();
    assertThat(fetchedUris()).contains(grid.getMap(URL, "other", "image/jpeg", seen).toString());
    assertThat(ctx.httpCalls()).hasSize(2 * first);
  }

  @Test
  void criterion72ACameraLookingAt86NorthAsksForNoTileAndTheWmsLineSaysOutsideEpsg3857() {
    start();
    use(wms(10, SOURCED).replace("EPSG:3006", "EPSG:3857"));
    for (int i = 0; i < 3; i++) {
      String json = String.format(java.util.Locale.ROOT, """
          {"camera":"%s","time":"%s","platform":{"position":[17.3,86.0,1000],"heading":45,"pitch":0,"roll":0,"name":"Hawk 1"},
           "pointing":{"azimuth":90,"depression":30,"roll":0},"fieldOfView":{"horizontal":20,"vertical":11.4},
           "frame":{"width":640,"height":360,"rate":25}}""", CAMERA, ctx.clock());
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), new DeclaredItem("fmv.camera-pose", CAMERA, UNCLASSIFIED, (JsonObject) TestJson.parse(json)));
      ctx.runUntilIdle();
      ctx.advance(Duration.ofMillis(40));
    }
    assertThat(ctx.httpCalls()).isEmpty();
    String status = status();
    assertThat(status).contains("not fetching (outside EPSG:3857)");

    ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock())); // back south: it fetches again
    ctx.runUntilIdle();
    ctx.advance(Duration.ofMillis(40));
    ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), OutputTest.pose(CAMERA, UNCLASSIFIED, ctx.clock()));
    ctx.runUntilIdle();
    assertThat(ctx.httpCalls()).isNotEmpty().allSatisfy(c -> assertThat(c.uri().toString()).contains("&CRS=EPSG:3857&"));
    assertThat(status()).doesNotContain("outside EPSG:3857");
  }

  @Test
  void ownerFetchAheadAMovingCameraOverAServerSlowerThanItSeesWmsImageryMostOfTheTime() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_4326, 256, 1); // T5's 1 m a pixel: tiles of about 256 × 120 m
    double[] xy = new double[2];
    grid.project(17.3, 62.4, xy);
    int c0 = grid.column(xy[0]);
    int r0 = grid.row(xy[1]);
    for (int r = r0 - 25; r <= r0 + 25; r++) {
      for (int c = c0 - 25; c <= c0 + 80; c++) { // T5's GeoServer: about 3 s a tile, 4 at a time
        ctx.upstream().respondAfter(Duration.ofSeconds(3), grid.getMap(URL, "ortho", "image/jpeg", grid.tile(c, r)).toString(), 200, JPEG, Bytes.of(jpeg(Color.GREEN)));
      }
    }
    use(wms(1, SOURCED).replace("EPSG:3006", "EPSG:4326"));
    String task = "render-" + LINK;
    List<Integer> shares = new ArrayList<>();
    for (int i = 0; i < 300; i++) { // 60 s at 110 m/s (T5's camera), a pose every 200 ms
      double metres = 110 * i * 0.2;
      ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), poseAt(17.3 + Math.toDegrees(metres / (6_371_009 * Math.cos(Math.toRadians(62.4))))));
      ctx.runUntilIdle();
      if (ctx.compute().names().contains(task)) {
        ctx.computeTask(task).awaitIdle();
        encodeAll();
      }
      if (i >= 49 && i % 25 == 24) { // every 5 s from 10 s on
        shares.add(greenShare());
      }
      ctx.advance(Duration.ofMillis(200));
    }
    // before (the queue in want order, nearest the view's centre): 0 % in every sample
    assertThat(shares).as("the share of the picture's near half with WMS imagery, every 5 s").hasSize(11);
    assertThat(shares.stream().filter(p -> p > 5).count()).as("%s", shares).isGreaterThanOrEqualTo(8);
  }
}
