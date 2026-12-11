package dev.emcc.plugins.fmv.out.wms;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The cache's blocks in the plugin cache (brief section 11 function 32 and section 13 function 50,
 * criteria 73, 76 and 77), driven directly: a worker of the test kit takes the cache's answers, the
 * test kit's HTTP fake is the WMS, its {@code FakeCache} the plugin cache and its documents the old
 * store that the move empties.
 */
class WmsCacheTest {

  sealed interface Msg extends Message {
    record Cached(WmsCache.Op op, String key, CacheResult result) implements Msg {}

    record Doc(WmsCache.Op op, String key, DocumentResult result) implements Msg {}

    record Fetched(String key, HttpResult result) implements Msg {}
  }

  static final WmsCache.Wrap<Msg> WRAP = new WmsCache.Wrap<>() {
    @Override
    public Msg cache(WmsCache.Op op, String key, CacheResult result) {
      return new Msg.Cached(op, key, result);
    }

    @Override
    public Msg document(WmsCache.Op op, String key, DocumentResult result) {
      return new Msg.Doc(op, key, result);
    }

    @Override
    public Msg fetched(String key, HttpResult result) {
      return new Msg.Fetched(key, result);
    }
  };

  static final String URL = "https://wms.example/ows";
  static final Headers JPEG = Headers.of("Content-Type", "image/jpeg");
  static final WmsSettings SETTINGS = settings("");
  static final long MB = 1024 * 1024;

  /** The test's WMS settings with more members, e.g. {@code ,"cacheMegabytes":10}. */
  static WmsSettings settings(String more) {
    return layer("ortho", more);
  }

  static WmsSettings layer(String layer, String more) {
    return WmsSettings.from((JsonObject) TestJson.parse("{\"wms\":{\"enabled\":true,\"url\":\"" + URL + "\",\"layer\":\"" + layer
        + "\",\"crs\":\"EPSG:3006\",\"format\":\"image/jpeg\",\"tilePixels\":256,\"metresPerPixel\":1,\"source\":\"Example\",\"licence\":\"CC0-1.0\""
        + more + "}}"));
  }

  static final WmsGrid GRID = SETTINGS.grid();

  final FakePluginContext ctx = FakePluginContext.builder("fmv").build();
  int workers;

  @AfterEach
  void noHandlerErrors() {
    assertThat(ctx.handlerErrors()).isEmpty();
  }

  /** One start of the cache: a worker of its own, the settings applied, the limit given and the move done. */
  final class Driver {
    final List<WmsCache.Outcome> outcomes = new ArrayList<>();
    final WmsCache<Msg> cache;

    Driver() {
      this(SETTINGS);
    }

    Driver(WmsSettings settings) {
      this(settings, WmsCache.MAX_BLOCK_BYTES, ctx.cache());
    }

    Driver(WmsSettings settings, int maxBlockBytes, @Nullable PluginCache pluginCache) {
      WorkerRef<Msg> self = ctx.workers().spawn(WorkerSpec.of("wms-" + workers++, Msg.class, () -> (m, wc) -> {
        switch (m) {
          case Msg.Cached c -> outcomes.addAll(cache().onCache(c.op(), c.key(), c.result()));
          case Msg.Doc d -> cache().onDocument(d.op(), d.key(), d.result());
          case Msg.Fetched f -> outcomes.addAll(cache().onFetched(f.key(), f.result()));
        }
      }));
      cache = new WmsCache<>(ctx.documents(), pluginCache, ctx.http(), self, WRAP, ctx::clock, ctx.log(), maxBlockBytes);
      cache.apply(settings);
      ctx.runUntilIdle();
    }

    WmsCache<Msg> cache() {
      return cache;
    }

    /** Wants the tiles, then lets time run, a tick a second, until each is delivered or failed. */
    void fetch(List<WmsGrid.Tile> tiles) {
      for (WmsGrid.Tile t : tiles) {
        outcomes.addAll(cache.want("a", t));
      }
      ctx.runUntilIdle();
      for (int s = 0; s < 1000 && cache.queued() > 0; s++) {
        ctx.advance(Duration.ofSeconds(1));
        cache.tick();
        ctx.runUntilIdle();
      }
      ctx.runUntilIdle();
    }

    /** A minute on and a tick: the cache's usage is asked. */
    void usage() {
      ctx.advance(WmsCache.USAGE_EVERY);
      cache.tick();
      ctx.runUntilIdle();
    }

    List<WmsGrid.Tile> delivered(boolean fromCache) {
      List<WmsGrid.Tile> tiles = new ArrayList<>();
      for (WmsCache.Outcome o : outcomes) {
        if (o instanceof WmsCache.Outcome.Deliver d && d.fromCache() == fromCache) {
          tiles.add(d.tile());
        }
      }
      return tiles;
    }
  }

  /** A JPEG's first bytes, then {@code size} bytes in all that do not compress: what the cache checks of an image. */
  static Bytes image(int size, int seed) {
    byte[] b = new byte[size];
    new Random(seed).nextBytes(b);
    b[0] = (byte) 0xFF;
    b[1] = (byte) 0xD8;
    b[2] = (byte) 0xFF;
    return Bytes.of(b);
  }

  void serve(List<WmsGrid.Tile> tiles, Bytes image) {
    for (WmsGrid.Tile t : tiles) {
      ctx.upstream().respond(t.grid().getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, image);
    }
  }

  /** The block entries in the plugin cache, by key; reading them is not a use. */
  Map<String, Bytes> blocks() {
    Map<String, Bytes> blocks = new TreeMap<>();
    for (String k : ctx.cache().keys()) {
      if (k.startsWith(WmsGrid.PREFIX)) {
        blocks.put(k, ctx.cache().peek(k));
      }
    }
    return blocks;
  }

  /** The tiles in a block entry, as "column,row", in its order (the block's least recently used first). */
  static List<String> places(String key, Bytes block) {
    Map<Long, WmsCache.Kept> content = new LinkedHashMap<>();
    assertThat(WmsCache.decode(key, block, content)).as("a sound block").isNotNull();
    return content.values().stream().map(k -> k.column() + "," + k.row()).toList();
  }

  List<String> places(WmsGrid.Tile t) {
    String key = t.grid().blockKey(t.column(), t.row());
    assertThat(blocks()).containsKey(key);
    return places(key, blocks().get(key));
  }

  static List<WmsGrid.Tile> square(int n) {
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      tiles.add(GRID.tile(1000 + i % 25, 2000 + i / 25)); // 25 a row: a square
    }
    return tiles;
  }

  // ------------------------------------------------------------------- fetching ahead (owner, 2026-11-26)

  @Test
  void ownerFetchAheadPrioritiseFetchesTheNewestOrderFirstAndFetchTimeFollowsTheServer() {
    Driver d = new Driver();
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      WmsGrid.Tile t = GRID.tile(60_000 + i, 690_000);
      tiles.add(t);
      ctx.upstream().respondAfter(Duration.ofSeconds(3), GRID.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, image(3000, i));
    }
    assertThat(d.cache.fetchTime()).as("before any tile").isEqualTo(Duration.ofSeconds(2));
    for (WmsGrid.Tile t : tiles) {
      d.outcomes.addAll(d.cache.want("a", t)); // looked up in the cache first
    }
    ctx.runUntilIdle(); // not kept: 8 fetched at once (the default, M11), 12 queued in this order
    assertThat(d.cache.queued()).isEqualTo(12);
    List<String> newest = List.of(tiles.get(19).key(), tiles.get(18).key(), tiles.get(0).key()); // the camera moved: the last first; one under way already
    d.cache.prioritise(newest);
    for (int s = 0; s < 30 && d.cache.queued() > 0; s++) {
      ctx.advance(Duration.ofSeconds(1));
      d.cache.tick();
      ctx.runUntilIdle();
    }
    List<String> order = ctx.httpCalls().stream().map(c -> c.uri().toString()).toList();
    assertThat(order.subList(8, 10)).containsExactly(GRID.getMap(URL, "ortho", "image/jpeg", tiles.get(19)).toString(),
        GRID.getMap(URL, "ortho", "image/jpeg", tiles.get(18)).toString());
    assertThat(order).hasSize(20); // each once
    assertThat(d.cache.fetchTime()).as("smoothed towards the server's 3 s").isGreaterThan(Duration.ofMillis(2500)).isLessThanOrEqualTo(Duration.ofSeconds(3));
  }

  // ------------------------------------------------------------------- criteria 73 and 76: the size

  @Test
  void criterion76TheSizeIsGivenToTheCacheAtTheStartAndAtOnceOnAChange() {
    assertThat(ctx.cache().currentLimit()).isEqualTo(PluginCache.DEFAULT_LIMIT);
    Driver d = new Driver(settings(",\"cacheMegabytes\":10"));
    assertThat(ctx.cache().currentLimit()).isEqualTo(10_485_760);
    d.cache.apply(settings(",\"cacheMegabytes\":20")); // without a restart
    ctx.runUntilIdle();
    assertThat(ctx.cache().currentLimit()).isEqualTo(20_971_520);
  }

  @Test
  void criterion73And76WithTenMegabytesTheBlocksStayWithinItTheLeastRecentlyUsedGoingAndARestartKeepsThem() {
    List<WmsGrid.Tile> tiles = square(800); // 25 × 32 tiles in 7 × 8 blocks
    serve(tiles, image(20_000, 1)); // about 20 KB each: 16 MB in all
    WmsSettings ten = settings(",\"cacheMegabytes\":10");
    Driver d = new Driver(ten);
    d.fetch(tiles);
    assertThat(d.cache.fetchedTotal()).isEqualTo(800);
    assertThat(d.cache.keepFailedTotal()).isZero();
    assertThat(ctx.cache().bytes()).isLessThanOrEqualTo(10 * MB).isGreaterThan(9 * MB); // ECore's least recently used blocks went
    blocks().forEach((key, block) -> {
      assertThat(PluginCache.checkKey(key)).matches("wms-tile-cache\\.3006-1\\.0-256-b\\d+-\\d+"); // function 32's keys
      assertThat(block.size()).isLessThanOrEqualTo(PluginCache.MAX_ENTRY_BYTES);
    });
    assertThat(blocks()).doesNotContainKey(GRID.blockKey(1000, 2000)).containsKey(GRID.blockKey(1024, 2031)); // the oldest gone, the newest kept
    d.usage();
    assertThat(d.cache.keptText()).matches("\\d+\\.\\d MB of 10 MB kept \\(" + blocks().size() + " blocks\\)");
    assertThat(d.cache.keptBlocks()).isEqualTo(blocks().size());
    assertThat(d.cache.active()).isTrue();

    // a restart keeps them: the oldest is fetched again, the newest comes from the cache
    int calls = ctx.httpCalls().size();
    Driver again = new Driver(ten);
    again.fetch(List.of(tiles.get(0), tiles.get(799)));
    assertThat(again.delivered(true)).containsExactly(tiles.get(799));
    assertThat(again.delivered(false)).containsExactly(tiles.get(0));
    assertThat(ctx.httpCalls()).hasSize(calls + 1);
  }

  @Test
  void criterion73LoweredFrom250To10TheCacheGoesDownAtOnceWithoutARestartAndRaisedAgainNothingGoes() {
    List<WmsGrid.Tile> tiles = square(800);
    serve(tiles, image(20_000, 2));
    Driver d = new Driver(); // 250 MB
    d.fetch(tiles);
    assertThat(ctx.cache().bytes()).isGreaterThan(16_000_000);
    int all = blocks().size();

    d.cache.apply(settings(",\"cacheMegabytes\":10"));
    ctx.runUntilIdle(); // limit(10 485 760) at once: the cache answers with its usage
    assertThat(ctx.cache().currentLimit()).isEqualTo(10 * MB);
    assertThat(ctx.cache().bytes()).isLessThanOrEqualTo(10 * MB);
    assertThat(d.cache.keptBytes()).isEqualTo(ctx.cache().bytes());
    assertThat(d.cache.keptBlocks()).isEqualTo(blocks().size()).isLessThan(all);
    assertThat(blocks()).doesNotContainKey(GRID.blockKey(1000, 2000)).containsKey(GRID.blockKey(1024, 2031));
    long kept = ctx.cache().bytes();

    d.cache.apply(SETTINGS); // raised again: nothing goes, nothing comes back
    ctx.runUntilIdle();
    assertThat(ctx.cache().bytes()).isEqualTo(kept);
    d.fetch(List.of(tiles.get(799)));
    assertThat(d.delivered(true)).contains(tiles.get(799)); // the cache still answers
  }

  @Test
  void criterion76With100GigabytesTwoThousandBlocksAreKeptWithNoStorageFull() {
    WmsSettings huge = settings(",\"cacheMegabytes\":102400");
    assertThat(huge.cacheMegabytes()).isEqualTo(102_400);
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int i = 0; i < 2000; i++) {
      tiles.add(GRID.tile(4 * i, 0)); // a block each
    }
    serve(tiles, image(1_000, 16));
    Driver d = new Driver(huge);
    d.fetch(tiles);
    assertThat(ctx.cache().currentLimit()).isEqualTo(102_400 * MB);
    assertThat(blocks()).hasSize(2000);
    d.usage();
    assertThat(d.cache.keptText()).matches("\\d+\\.\\d MB of 100 GB kept \\(2000 blocks\\)").doesNotContain("storage");
  }

  @Test
  void theLimitIsShownAsTheFieldShowsIt() {
    assertThat(WmsCache.limitText(250)).isEqualTo("250 MB");
    assertThat(WmsCache.limitText(1500)).isEqualTo("1500 MB");
    assertThat(WmsCache.limitText(1536)).isEqualTo("1.5 GB");
    assertThat(WmsCache.limitText(2048)).isEqualTo("2 GB");
    assertThat(WmsCache.limitText(102_400)).isEqualTo("100 GB");
    assertThat(WmsCache.limitText(1024 + 10)).isEqualTo("1034 MB");
  }

  // ------------------------------------------------------------------- criterion 76: the reserve, a lost block, the order of use

  @Test
  void criterion76AtTheDrivesReserveANewTileIsDrawnAndNotKeptUntilAPutSucceeds() {
    WmsGrid.Tile first = GRID.tile(0, 0);
    WmsGrid.Tile second = GRID.tile(1, 0); // the same block
    WmsGrid.Tile third = GRID.tile(8, 0);
    serve(List.of(first, second, third), image(1_000, 20));
    Driver d = new Driver(settings(",\"cacheMegabytes\":10"));
    d.fetch(List.of(first));
    assertThat(places(first)).containsExactly("0,0");

    ctx.cache().driveReserve(true);
    d.fetch(List.of(second));
    assertThat(d.delivered(false)).containsExactly(first, second); // drawn
    assertThat(places(first)).containsExactly("0,0"); // a refused put changes nothing
    assertThat(d.cache.notKeeping()).isEqualTo(WmsCache.DRIVE_RESERVE);
    d.usage();
    assertThat(d.cache.keptText()).matches("\\d\\.\\d MB of 10 MB kept \\(1 block\\); not keeping tiles \\(the drive is nearly full\\)");
    assertThat(ctx.logEntries()).filteredOn(e -> e.message().contains("not keeping tiles")).hasSize(1); // once, not per tile

    ctx.cache().driveReserve(false);
    d.fetch(List.of(third));
    assertThat(d.cache.notKeeping()).isNull();
    assertThat(places(third)).containsExactly("8,0");
    assertThat(d.cache.keptText()).doesNotContain("not keeping");
  }

  @Test
  void aStartAfterAPutRefusedAtTheReserveSaysSoBeforeAnyPut() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(1_000, 31));
    ctx.cache().driveReserve(true);
    new Driver().fetch(List.of(t)); // refused
    Driver d = new Driver(); // a restart: the limit's answer is the cache's usage, with the refusal
    assertThat(d.cache.notKeeping()).isEqualTo(WmsCache.DRIVE_RESERVE);
  }

  @Test
  void criterion76ALostBlocksTilesAreFetchedAgainAndKept() {
    List<WmsGrid.Tile> two = List.of(GRID.tile(0, 0), GRID.tile(1, 0));
    serve(two, image(1_000, 21));
    Driver d = new Driver();
    d.fetch(two);
    ctx.cache().lose(GRID.blockKey(0, 0)); // a damaged file, an admin emptying the cache

    d.outcomes.clear();
    d.fetch(two);
    assertThat(d.delivered(false)).containsExactlyInAnyOrderElementsOf(two); // fetched again, as a block never kept
    assertThat(ctx.httpCalls()).hasSize(4);
    assertThat(places(two.get(0))).containsExactlyInAnyOrder("0,0", "1,0");
  }

  @Test
  void everyLookUpReadsItsBlockSoItCountsInEcoresOrderOfUse() {
    WmsGrid.Tile a = GRID.tile(0, 0);
    WmsGrid.Tile b = GRID.tile(8, 0);
    serve(List.of(a, b), image(1_000, 22));
    Driver d = new Driver();
    d.fetch(List.of(a));
    d.fetch(List.of(b));
    assertThat(ctx.cache().keys()).containsExactly(GRID.blockKey(0, 0), GRID.blockKey(8, 0));

    d.fetch(List.of(a)); // its block is in memory, and read all the same (owner, 2026-12-08)
    assertThat(d.delivered(true)).containsExactly(a);
    assertThat(ctx.cache().keys()).containsExactly(GRID.blockKey(8, 0), GRID.blockKey(0, 0)); // a's block the most recently used now
  }

  @Test
  void severalWantsOfOneBlockAreAllAnsweredFromOneRead() {
    List<WmsGrid.Tile> four = List.of(GRID.tile(0, 0), GRID.tile(1, 0), GRID.tile(0, 1), GRID.tile(1, 1));
    serve(four, image(1_000, 11));
    new Driver().fetch(four);

    Driver d = new Driver();
    d.fetch(four);
    assertThat(d.delivered(true)).containsExactlyInAnyOrderElementsOf(four);
    assertThat(d.cache.fromCacheTotal()).isEqualTo(4);
    assertThat(ctx.httpCalls()).hasSize(4);
  }

  @Test
  void aKeptTileOfAnotherLayerIsUsedAndFetchedAgain() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(1_000, 23));
    new Driver().fetch(List.of(t));
    ctx.upstream().respond(GRID.getMap(URL, "relief", "image/jpeg", t).toString(), 200, JPEG, image(1_000, 24));
    Driver d = new Driver(layer("relief", ""));
    d.fetch(List.of(t));
    assertThat(d.delivered(true)).containsExactly(t); // the kept one first
    assertThat(d.delivered(false)).containsExactly(t); // then the new layer's
    Map<Long, WmsCache.Kept> content = new LinkedHashMap<>();
    WmsCache.decode(GRID.blockKey(0, 0), blocks().get(GRID.blockKey(0, 0)), content);
    assertThat(content.values()).singleElement().satisfies(k -> assertThat(k.layer()).isEqualTo("relief"));
  }

  // ------------------------------------------------------------------- the blocks' own limit (function 50)

  @Test
  void aBlockFullOfLargeTilesDropsItsOwnLeastRecentlyUsedOneForANewOne() {
    int limit = 70_000; // three 20 000-byte tiles fit, four do not
    List<WmsGrid.Tile> row = List.of(GRID.tile(0, 0), GRID.tile(1, 0), GRID.tile(2, 0), GRID.tile(8, 0), GRID.tile(3, 0));
    serve(row, image(20_000, 3));
    Driver d = new Driver(SETTINGS, limit, ctx.cache());
    for (WmsGrid.Tile t : row) {
      d.fetch(List.of(t)); // one at a time: the order of use is the list's
    }
    assertThat(d.cache.fetchedTotal()).isEqualTo(5);
    assertThat(places(row.get(0))).containsExactly("1,0", "2,0", "3,0"); // (0, 0), the block's oldest, made room
    assertThat(blocks().get(GRID.blockKey(0, 0)).size()).isLessThanOrEqualTo(limit);
    assertThat(places(row.get(3))).containsExactly("8,0"); // the other block untouched
    assertThat(d.cache.keepFailedTotal()).isZero();
  }

  @Test
  void aTileTooLargeForAnEmptyBlockIsDrawnCountedAndNotKept() {
    WmsGrid.Tile large = GRID.tile(0, 0);
    WmsGrid.Tile fits = GRID.tile(4, 0);
    serve(List.of(large), image(60_000, 4));
    serve(List.of(fits), image(30_000, 5));
    Driver d = new Driver(SETTINGS, 50_000, ctx.cache());
    d.fetch(List.of(large, fits));
    assertThat(d.delivered(false)).containsExactlyInAnyOrder(large, fits); // both drawn
    assertThat(d.cache.tooLargeTotal()).isEqualTo(1);
    assertThat(blocks()).containsOnlyKeys(GRID.blockKey(4, 0));
    assertThat(ctx.logEntries()).anySatisfy(e -> assertThat(e.message()).contains("too large to keep"));
  }

  @Test
  void theLargestTileFitsAnEmptyBlockOfTheCache() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(WmsCache.MAX_TILE_BYTES, 6));
    Driver d = new Driver();
    d.fetch(List.of(t));
    assertThat(d.cache.tooLargeTotal()).isZero();
    assertThat(places(t)).containsExactly("0,0");
  }

  @Test
  void aTileOverTheFetchLimitFails() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(WmsCache.MAX_TILE_BYTES + 1, 6));
    Driver d = new Driver();
    d.fetch(List.of(t));
    assertThat(d.cache.failedTotal()).isEqualTo(1);
    assertThat(blocks()).isEmpty();
  }

  // ------------------------------------------------------------------- failures

  @Test
  void aBlockThatCannotBeWrittenKeepsNoneOfItsNewTilesAndCountsThem() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    ctx.upstream().respondAfter(Duration.ofSeconds(1), GRID.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, image(1_000, 9));
    Driver d = new Driver();
    d.outcomes.addAll(d.cache.want("a", t));
    ctx.runUntilIdle(); // looked up (missing) and fetching
    ctx.cache().failNext("disk full"); // the next cache call: the block's write
    ctx.advance(Duration.ofSeconds(2));
    ctx.runUntilIdle();
    assertThat(d.delivered(false)).containsExactly(t); // drawn all the same
    assertThat(d.cache.keepFailedTotal()).isEqualTo(1);
    assertThat(blocks()).isEmpty();
  }

  @Test
  void aBlockThatCannotBeReadIsNotOverwrittenAndItsTileIsFetched() {
    List<WmsGrid.Tile> two = List.of(GRID.tile(0, 0), GRID.tile(1, 0));
    serve(two, image(1_000, 14));
    new Driver().fetch(two);

    Driver d = new Driver();
    ctx.cache().failNext("disk error"); // the look-up's read
    d.fetch(List.of(two.get(0)));
    assertThat(d.delivered(false)).containsExactly(two.get(0)); // fetched and drawn
    assertThat(places(two.get(0))).containsExactlyInAnyOrder("0,0", "1,0"); // read again before the write: not overwritten
    d.outcomes.clear();
    d.fetch(two);
    assertThat(d.delivered(true)).containsExactlyInAnyOrderElementsOf(two);
  }

  @Test
  void aDamagedBlockIsFetchedAgainAndWrittenAnew() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(1_000, 25));
    ctx.cache().seed(GRID.blockKey(0, 0), Bytes.utf8("not a block"));
    Driver d = new Driver();
    d.fetch(List.of(t));
    assertThat(d.delivered(false)).containsExactly(t);
    assertThat(ctx.logEntries()).anySatisfy(e -> assertThat(e.message()).contains("cannot be read"));
    assertThat(places(t)).containsExactly("0,0");
  }

  @Test
  void withoutThePluginCacheTilesAreFetchedAndDrawnNotKept() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(1_000, 26));
    Driver d = new Driver(SETTINGS, WmsCache.MAX_BLOCK_BYTES, null);
    d.fetch(List.of(t));
    d.fetch(List.of(t));
    assertThat(d.delivered(false)).containsExactly(t, t); // fetched each time
    assertThat(d.cache.notKeeping()).isEqualTo(WmsCache.NO_CACHE);
    assertThat(d.cache.keptText()).isEqualTo("0.0 MB of 250 MB kept (0 blocks); not keeping tiles (no plugin cache in this ECore)");
    assertThat(ctx.documents().stored().keySet()).noneMatch(k -> k.startsWith(WmsGrid.PREFIX)); // never documents
  }

  // ------------------------------------------------------------------- the block entry

  @Test
  void aBlockEntryReadsBackAsWritten() {
    WmsCache.Kept k = new WmsCache.Kept(5, 9, 1_765_000_000_000L, URL, "ortho", "image/png", "Lantmäteriet ☃", "", image(500, 27));
    WmsCache.Kept other = new WmsCache.Kept(6, 9, 1, URL, "ortho", "image/png", "", "CC0-1.0", image(300, 28));
    WmsCache.Kept stray = new WmsCache.Kept(9, 9, 1, URL, "ortho", "image/png", "", "", image(300, 29)); // another block's
    String key = GRID.blockKey(5, 9);
    Map<Long, WmsCache.Kept> content = new LinkedHashMap<>();
    WmsGrid g = WmsCache.decode(key, WmsCache.encode(GRID, List.of(k, other, stray)), content);
    assertThat(g).isEqualTo(GRID);
    assertThat(content.values()).containsExactly(k, other);
    assertThat(WmsCache.encode(GRID, List.of(k)).size()).isEqualTo(WmsCache.HEADER_BYTES + k.bytes());
    assertThat(WmsCache.decode(key, Bytes.of(new byte[] {1, 2, 3}), new LinkedHashMap<>())).isNull();
  }

  @Test
  void criterion70Epsg3857TilesAreKeptInBlocksOfTheirLevelAndARestartReadsThemBack() {
    WmsSettings mercator = WmsSettings.from((JsonObject) TestJson.parse("{\"wms\":{\"enabled\":true,\"url\":\"" + URL + "\",\"layer\":\"ortho\",\"crs\":\"EPSG:3857\"}}"));
    assertThat(mercator.crs()).isEqualTo(dev.emcc.plugins.fmv.out.imagery.ImagerySet.Crs.EPSG_3857);
    WmsGrid z16 = mercator.grid().at(62.4);
    WmsGrid z17 = mercator.grid().at(0);
    List<WmsGrid.Tile> tiles = List.of(z16.tile(35_917, 18_124), z16.tile(35_918, 18_124), z17.tile(70_000, 65_000));
    serve(tiles, image(1_000, 19));
    Driver d = new Driver(mercator);
    d.fetch(tiles);
    assertThat(d.delivered(false)).containsExactlyInAnyOrderElementsOf(tiles);
    assertThat(blocks()).containsOnlyKeys("wms-tile-cache.3857-z16-256-b8979-4531", "wms-tile-cache.3857-z17-256-b17500-16250");
    String key = "wms-tile-cache.3857-z16-256-b8979-4531";
    WmsGrid g = WmsCache.decode(key, blocks().get(key), new LinkedHashMap<>());
    assertThat(g).isNotNull();
    assertThat(g.level()).isEqualTo(16);
    assertThat(places(key, blocks().get(key))).containsExactlyInAnyOrder("35917,18124", "35918,18124");

    int calls = ctx.httpCalls().size();
    Driver again = new Driver(mercator);
    again.fetch(tiles);
    assertThat(again.delivered(true)).containsExactlyInAnyOrderElementsOf(tiles);
    assertThat(ctx.httpCalls()).hasSize(calls);
  }

  // ------------------------------------------------------------------- criterion 77: the move

  /** A block document as M10 and M11's F2 wrote it (one tile, its image as base64). */
  static JsonObject oldBlock(int column, int row) {
    JsonObject tile = JsonObject.builder().put("column", JsonNumber.of(column)).put("row", JsonNumber.of(row)).put("url", JsonString.of(URL))
        .put("layer", JsonString.of("ortho")).put("format", JsonString.of("image/jpeg")).put("image", JsonString.of("/9j/")).build();
    return JsonObject.builder().put("version", JsonNumber.of(2)).put("crs", JsonNumber.of(3006)).put("metresPerPixel", JsonNumber.of(1))
        .put("tilePixels", JsonNumber.of(256)).put("tiles", JsonArray.of(tile)).build();
  }

  @Test
  void criterion77TheFirstStartDeletesTheBlocksTheIndexNamesThenTheIndexAndFetchesTheTilesAgain() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    List<String> named = List.of(GRID.blockKey(0, 0), GRID.blockKey(4, 0));
    String unnamed = GRID.blockKey(8, 0); // a lost index's: stays as an unused document
    List<JsonValue> keys = new ArrayList<>();
    for (String k : named) {
      keys.add(JsonString.of(k));
      ctx.documents().seed(k, oldBlock(0, 0));
    }
    ctx.documents().seed(unnamed, oldBlock(8, 0));
    ctx.documents().seed(WmsCache.OLD_INDEX_KEY, JsonObject.builder().put("version", JsonNumber.of(2)).put("sizes", JsonString.of("stored"))
        .put("blocks", new JsonArray(keys)).put("tiles", JsonArray.of(JsonArray.of(JsonNumber.of(0), JsonNumber.of(0), JsonNumber.of(0), JsonNumber.of(400)),
            JsonArray.of(JsonNumber.of(1), JsonNumber.of(4), JsonNumber.of(0), JsonNumber.of(400)))).build()); // as M11's F2 left it
    serve(List.of(t), image(1_000, 30));

    Driver d = new Driver();
    assertThat(ctx.documents().stored()).doesNotContainKeys(named.toArray(String[]::new)).doesNotContainKey(WmsCache.OLD_INDEX_KEY).containsKey(unnamed);
    assertThat(ctx.logEntries()).anySatisfy(e -> assertThat(e.message()).contains("the 2 old tile documents are removed"));
    d.fetch(List.of(t));
    assertThat(d.delivered(false)).containsExactly(t); // fetched again: nothing is copied across
    assertThat(places(t)).containsExactly("0,0"); // into the plugin cache
    assertThat(ctx.documents().stored().keySet()).filteredOn(k -> k.startsWith(WmsGrid.PREFIX)).containsExactly(unnamed);

    new Driver(); // the next start: nothing more to move
    assertThat(ctx.logEntries()).filteredOn(e -> e.message().contains("old tile documents are removed")).hasSize(1);
  }

  @Test
  void theMoveDeletesTheOneTileDocumentsOf190Too() {
    List<String> old = List.of("wms-tile-cache.3006-1.0-10-20", "wms-tile-cache.3006-1.0-11-20", "wms-tile-cache.3006-10.0-5-5");
    List<JsonValue> entries = new ArrayList<>();
    for (String k : old) {
      entries.add(JsonArray.of(JsonString.of(k), JsonNumber.of(1000)));
      ctx.documents().seed(k, JsonObject.builder().put("image", JsonString.of("/9j/")).build());
    }
    ctx.documents().seed("other-document", JsonObject.empty());
    ctx.documents().seed(WmsCache.OLD_INDEX_KEY, JsonObject.builder().put("tiles", new JsonArray(entries)).build()); // 1.9.0's: no version
    new Driver();
    assertThat(ctx.documents().stored()).containsOnlyKeys("other-document");
  }

  @Test
  void anOldIndexThatCannotBeReadIsTriedAgainAtTheNextStart() {
    ctx.documents().seed(GRID.blockKey(0, 0), oldBlock(0, 0));
    ctx.documents().seed(WmsCache.OLD_INDEX_KEY, JsonObject.builder().put("version", JsonNumber.of(2))
        .put("blocks", JsonArray.of(JsonString.of(GRID.blockKey(0, 0)))).put("tiles", JsonArray.of()).build());
    ctx.documents().failNext("disk error");
    new Driver();
    assertThat(ctx.documents().stored()).containsKeys(GRID.blockKey(0, 0), WmsCache.OLD_INDEX_KEY);
    assertThat(ctx.logEntries()).anySatisfy(e -> assertThat(e.message()).contains("tried again at the next start"));
    new Driver();
    assertThat(ctx.documents().stored()).doesNotContainKeys(GRID.blockKey(0, 0), WmsCache.OLD_INDEX_KEY);
  }

  @Test
  void theOldIndexNamesOnlySoundKeysUnderThePrefix() {
    JsonObject index = JsonObject.builder().put("blocks", JsonArray.of(JsonString.of("wms-tile-cache.3006-1.0-256-b0-0"), JsonString.of("filler-1"),
        JsonString.of("wms-tile-cache.BAD KEY"), JsonNumber.of(3))).build();
    assertThat(WmsCache.oldKeys(index)).containsExactly("wms-tile-cache.3006-1.0-256-b0-0");
    assertThat(WmsCache.oldKeys(JsonObject.empty())).isEmpty();
  }
}
