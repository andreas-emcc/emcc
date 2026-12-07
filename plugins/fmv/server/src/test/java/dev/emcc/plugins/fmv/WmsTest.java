package dev.emcc.plugins.fmv;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.plugins.fmv.out.wms.WmsCache;
import dev.emcc.plugins.fmv.out.wms.WmsCapabilities;
import dev.emcc.plugins.fmv.out.wms.WmsGrid;
import dev.emcc.sdk.Bytes;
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

  @TempDir Path terrain;
  @TempDir Path imagery;

  FakePluginContext ctx;

  void start(Consumer<FakePluginContext.Builder> builder, Consumer<FakePluginContext> before) {
    FakePluginContext.Builder b = Manifest.context().compute(8).folder("terrain", terrain).folder("imagery", imagery);
    builder.accept(b);
    ctx = b.build();
    JsonObject kind = (JsonObject) ((JsonArray) Manifest.read().get("channelKinds")).get(0);
    ctx.channels().declare("fmv.camera-pose", kind.getObject("payload"));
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

  /** A tile as a block document holds it (function 32). */
  static JsonObject tileEntry(WmsGrid.Tile t, String url, String layer, byte[] image) {
    return JsonObject.builder().put("column", JsonNumber.of(t.column())).put("row", JsonNumber.of(t.row()))
        .put("url", JsonString.of(url)).put("layer", JsonString.of(layer)).put("format", JsonString.of("image/jpeg"))
        .put("source", JsonString.of("Example")).put("licence", JsonString.of("CC0-1.0")).put("fetched", JsonString.of("2026-11-17T10:00:00Z"))
        .put("image", JsonString.of(Base64.getEncoder().encodeToString(image))).build();
  }

  /** A block document of a grid with these tiles. */
  static JsonObject block(WmsGrid grid, JsonObject... tiles) {
    return JsonObject.builder().put("version", JsonNumber.of(2)).put("crs", JsonNumber.of(grid.crs().code()))
        .put("metresPerPixel", JsonNumber.of(grid.metresPerPixel())).put("tilePixels", JsonNumber.of(grid.tilePixels()))
        .put("tiles", new JsonArray(List.of(tiles))).build();
  }

  /** Seeds one tile in its block, and an index naming it. */
  static void seedTile(FakePluginContext c, WmsGrid grid, WmsGrid.Tile t, String url, String layer, byte[] image) {
    c.documents().seed(grid.blockKey(t.column(), t.row()), block(grid, tileEntry(t, url, layer, image)));
    c.documents().seed(WmsCache.INDEX_KEY, JsonObject.builder().put("version", JsonNumber.of(2))
        .put("blocks", JsonArray.of(JsonString.of(grid.blockKey(t.column(), t.row()))))
        .put("tiles", JsonArray.of(JsonArray.of(JsonNumber.of(0), JsonNumber.of(t.column()), JsonNumber.of(t.row()), JsonNumber.of(image.length)))).build());
  }

  /** The kept tiles of every block document, by tile key. */
  Map<String, JsonObject> keptTiles(WmsGrid grid) {
    Map<String, JsonObject> tiles = new LinkedHashMap<>();
    ctx.documents().stored().forEach((key, doc) -> {
      if (key.startsWith(WmsGrid.PREFIX)) {
        for (JsonValue v : ((JsonArray) doc.get("tiles")).values()) {
          JsonObject t = (JsonObject) v;
          tiles.put(grid.key((int) t.getNumber("column").doubleValue(), (int) t.getNumber("row").doubleValue()), t);
        }
      }
    });
    return tiles;
  }

  Set<String> fetchedUris() {
    Set<String> uris = new LinkedHashSet<>();
    for (HttpCall c : ctx.httpCalls()) {
      uris.add(c.uri().toString());
    }
    return uris;
  }

  /** The written index's tiles by tile key, least recently used first. */
  List<String> indexKeys(WmsGrid grid) {
    JsonObject index = ctx.documents().stored().get(WmsCache.INDEX_KEY);
    assertThat(index.getNumber("version").doubleValue()).isEqualTo(2);
    List<String> keys = new ArrayList<>();
    for (JsonValue v : ((JsonArray) index.get("tiles")).values()) {
      JsonArray a = (JsonArray) v;
      keys.add(grid.key((int) ((JsonNumber) a.get(1)).doubleValue(), (int) ((JsonNumber) a.get(2)).doubleValue()));
    }
    return keys;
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
    assertThat(line).contains("WMS imagery: fetching from wms.example, " + fetched.size() + " tiles kept", "source Example", "licence CC0-1.0",
        "wms fetched " + fetched.size());

    // the documents: blocks of 4 × 4 tiles under the prefix, by the owner's key and the documents' rule, and the index outside it
    Set<String> blockKeys = new HashSet<>();
    ctx.documents().stored().forEach((key, doc) -> {
      if (key.startsWith(WmsGrid.PREFIX)) {
        blockKeys.add(key);
        assertThat(Documents.checkKey(key)).matches("wms-tile-cache\\.3006-10\\.0-256-b\\d+-\\d+");
        assertThat(doc.getNumber("version").doubleValue()).isEqualTo(2);
      } else {
        assertThat(key).isEqualTo(WmsCache.INDEX_KEY).doesNotStartWith(WmsGrid.PREFIX); // no other document of fmv starts with the prefix
      }
    });
    Map<String, JsonObject> kept = keptTiles(grid);
    assertThat(kept).hasSize(fetched.size());
    assertThat(blockKeys).hasSizeLessThan(fetched.size()); // several to a block
    kept.forEach((key, t) -> {
      int column = (int) t.getNumber("column").doubleValue();
      int row = (int) t.getNumber("row").doubleValue();
      assertThat(blockKeys).contains(grid.blockKey(column, row));
      assertThat(t.getString("source")).isEqualTo("Example");
      assertThat(t.getString("licence")).isEqualTo("CC0-1.0");
      assertThat(t.getString("url")).isEqualTo(URL);
      assertThat(Base64.getDecoder().decode(t.getString("image"))).isEqualTo(jpeg(Color.GREEN));
    });
    assertThat(indexKeys(grid)).containsExactlyInAnyOrderElementsOf(kept.keySet());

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
  void criterion49TheTile9001RemovesTheLeastRecentlyUsedOne() {
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    WmsGrid.Tile used = looked(grid);
    List<WmsGrid.Tile> fillers = new ArrayList<>();
    for (int i = 1; i < WmsCache.MAX_TILES; i++) {
      fillers.add(grid.tile(5000 + i % 100, i / 100)); // far away, 100 a row: 25 × 23 blocks
    }
    start(b -> { }, c -> {
      List<String> blocks = new ArrayList<>(List.of(grid.blockKey(used.column(), used.row())));
      List<JsonValue> tiles = new ArrayList<>();
      tiles.add(JsonArray.of(JsonNumber.of(0), JsonNumber.of(used.column()), JsonNumber.of(used.row()), JsonNumber.of(1000))); // the oldest, but used again below
      for (WmsGrid.Tile f : fillers) {
        String key = grid.blockKey(f.column(), f.row());
        if (!blocks.contains(key)) {
          blocks.add(key);
        }
        tiles.add(JsonArray.of(JsonNumber.of(blocks.indexOf(key)), JsonNumber.of(f.column()), JsonNumber.of(f.row()), JsonNumber.of(1000)));
      }
      c.documents().seed(WmsCache.INDEX_KEY, JsonObject.builder().put("version", JsonNumber.of(2))
          .put("blocks", new JsonArray(blocks.stream().map(k -> (JsonValue) JsonString.of(k)).toList())).put("tiles", new JsonArray(tiles)).build());
      c.documents().seed(grid.blockKey(used.column(), used.row()), block(grid, tileEntry(used, URL, "ortho", jpeg(Color.BLUE))));
    });
    serve(grid, jpeg(Color.GREEN));
    use(wms(10, SOURCED));
    fly();
    int fetched = ctx.httpCalls().size();
    assertThat(fetched).isGreaterThanOrEqualTo(2);
    assertThat(fetchedUris()).doesNotContain(grid.getMap(URL, "ortho", "image/jpeg", used).toString()); // kept: from the cache

    // each fetched tile beyond 9 000 removed the least recently used one: the oldest fillers, not the tile just used
    assertThat(status()).contains(WmsCache.MAX_TILES + " tiles kept", "wms from cache 1", "wms fetched " + fetched);
    List<String> index = indexKeys(grid);
    List<String> fillerKeys = fillers.stream().map(WmsGrid.Tile::key).toList();
    assertThat(index).hasSize(WmsCache.MAX_TILES).contains(used.key()).doesNotContainAnyElementsOf(fillerKeys.subList(0, fetched));
    assertThat(index).contains(fillerKeys.get(fetched)); // the next oldest stays
    assertThat(index.indexOf(used.key())).isGreaterThan(index.indexOf(fillerKeys.get(fillerKeys.size() - 1))); // used: now among the newest
  }

  @Test
  void criterion49ATileTooLargeToKeepIsCountedInTheStatusAndNotKept() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    byte[] large = new byte[800 * 1024]; // within the 1 MiB fetched (owner, 2026-11-24), over a block as base64
    new java.util.Random(1).nextBytes(large);
    large[0] = (byte) 0xFF;
    large[1] = (byte) 0xD8;
    large[2] = (byte) 0xFF;
    serve(grid, large);
    use(wms(10, SOURCED));
    fly();
    int fetched = ctx.httpCalls().size();
    assertThat(fetched).isPositive();
    assertThat(status()).contains("wms fetched " + fetched, "0 tiles kept", "fetched " + fetched + ", too large to keep " + fetched); // the WMS line, as "not kept"
    assertThat(ctx.documents().stored().keySet()).noneMatch(k -> k.startsWith(WmsGrid.PREFIX));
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
      assertThat(t.getString("source")).isEmpty();
      assertThat(t.getString("licence")).isEmpty();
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
    JsonObject replaced = keptTiles(grid).get(old.key());
    assertThat(replaced.getString("layer")).isEqualTo("ortho");
    assertThat(Base64.getDecoder().decode(replaced.getString("image"))).isEqualTo(jpeg(Color.GREEN));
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
    JsonObject replaced = keptTiles(grid).get(old.key());
    assertThat(replaced.getString("url")).isEqualTo(URL);
    assertThat(Base64.getDecoder().decode(replaced.getString("image"))).isEqualTo(jpeg(Color.GREEN));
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
    assertThat(ctx.documents().stored().get(grid.blockKey(other.column(), other.row())).getNumber("tilePixels").doubleValue()).isEqualTo(256);
    assertThat(ctx.documents().stored().get(large.blockKey(other.column(), other.row())).getNumber("tilePixels").doubleValue()).isEqualTo(512);
  }

  @Test
  void o7AtMostFourAtATime() {
    start();
    WmsGrid grid = new WmsGrid(ImagerySet.Crs.EPSG_3006, 256, 10);
    for (WmsGrid.Tile t : near(grid, 6)) {
      ctx.upstream().respondAfter(Duration.ofMillis(300), grid.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, Bytes.of(jpeg(Color.GREEN)));
    }
    use(wms(10, SOURCED));
    fly();
    assertThat(ctx.httpCalls()).hasSize(WmsCache.MAX_IN_FLIGHT);
    ctx.advance(Duration.ofMillis(300));
    ctx.runUntilIdle();
    assertThat(ctx.httpCalls()).hasSizeGreaterThan(WmsCache.MAX_IN_FLIGHT);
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
    assertThat(line).contains("wms failed", "last failure: not an image", "0 tiles kept");
    assertThat(ctx.documents().stored().keySet()).noneMatch(k -> k.startsWith(WmsGrid.PREFIX));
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
      assertThat(ctx.documents().stored().keySet()).noneMatch(k -> k.startsWith(WmsGrid.PREFIX)); // nothing kept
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
    start(b -> { }, c -> { // the plugin's 1 000 documents used up: nothing is kept, so the second layer's tiles cannot come from the cache
      for (int i = 0; i < Documents.MAX_DOCUMENTS; i++) {
        c.documents().seed("filler-" + i, JsonObject.empty());
      }
    });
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
    assertThat(plugin).matches("UAV North: Rendering Hawk 1 640×360 25 to 127\\.0\\.0\\.1:\\d+; WMS: fetching from wms\\.example, \\d+ tiles kept");
    assertThat(plugin).doesNotContain("poses/min", "wms fetched", "source Example");
    var details = ctx.computeTask("render-" + LINK).details();
    assertThat(details.get("status")).startsWith("UAV North [out, udp 127.0.0.1:").contains("poses/min", "frames/min", "wms fetched");
    assertThat(details.get("wms")).startsWith("WMS imagery: fetching from wms.example, ").contains("tiles kept (", "source Example", "licence CC0-1.0");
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
    assertThat(ctx.pluginStatus().detail()).startsWith("WMS: not fetching from wms.example (HTTP 404), 0 tiles kept; UAV North: Rendering Hawk 1");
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
    JsonObject tiles = s.getObject("tiles");
    int fetched = ctx.httpCalls().size();
    assertThat(tiles.getNumber("kept").doubleValue()).isEqualTo(fetched);
    assertThat(tiles.getNumber("fetched").doubleValue()).isEqualTo(fetched);
    assertThat(tiles.getNumber("bytes").doubleValue()).isPositive();
    assertThat(s.get("reason")).isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);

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
