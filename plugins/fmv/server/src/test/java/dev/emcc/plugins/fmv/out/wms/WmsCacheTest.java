package dev.emcc.plugins.fmv.out.wms;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.document.Documents;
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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The cache's blocks (brief section 11 function 32, criterion 49), driven directly: a worker of the
 * test kit takes the cache's answers, the test kit's HTTP fake is the WMS and its documents the
 * store, with ECore's limits (1 000 documents of at most 1 MiB).
 */
class WmsCacheTest {

  sealed interface Msg extends Message {
    record Doc(WmsCache.Op op, String key, DocumentResult result) implements Msg {}

    record Fetched(String key, HttpResult result) implements Msg {}
  }

  static final WmsCache.Wrap<Msg> WRAP = new WmsCache.Wrap<>() {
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
  static final WmsSettings SETTINGS = WmsSettings.from((JsonObject) TestJson.parse("{\"wms\":{\"enabled\":true,\"url\":\"" + URL
      + "\",\"layer\":\"ortho\",\"crs\":\"EPSG:3006\",\"format\":\"image/jpeg\",\"tilePixels\":256,\"metresPerPixel\":1,\"source\":\"Example\",\"licence\":\"CC0-1.0\"}}"));
  static final WmsGrid GRID = SETTINGS.grid();

  final FakePluginContext ctx = FakePluginContext.builder("fmv").build();
  int workers;

  @AfterEach
  void noHandlerErrors() {
    assertThat(ctx.handlerErrors()).isEmpty();
  }

  /** One start of the cache: a worker of its own, the settings applied and the index read. */
  final class Driver {
    final List<WmsCache.Outcome> outcomes = new ArrayList<>();
    final WmsCache<Msg> cache;

    Driver(int maxBlockBytes) {
      WorkerRef<Msg> self = ctx.workers().spawn(WorkerSpec.of("wms-" + workers++, Msg.class, () -> (m, wc) -> outcomes.addAll(switch (m) {
        case Msg.Doc d -> cache().onDocument(d.op(), d.key(), d.result());
        case Msg.Fetched f -> cache().onFetched(f.key(), f.result());
      })));
      cache = new WmsCache<>(ctx.documents(), ctx.http(), self, WRAP, ctx::clock, ctx.log(), maxBlockBytes);
      cache.apply(SETTINGS);
      ctx.runUntilIdle();
    }

    Driver() {
      this(WmsCache.MAX_BLOCK_BYTES);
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

    /** 30 s on and a tick: the index is written. */
    void writeIndex() {
      ctx.advance(WmsCache.INDEX_EVERY);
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
      ctx.upstream().respond(GRID.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, image);
    }
  }

  Set<String> fetchedUris() {
    Set<String> uris = new HashSet<>();
    ctx.httpCalls().forEach(c -> uris.add(c.uri().toString()));
    return uris;
  }

  Map<String, JsonObject> blocks() {
    Map<String, JsonObject> blocks = new TreeMap<>();
    ctx.documents().stored().forEach((k, v) -> {
      if (k.startsWith(WmsGrid.PREFIX)) {
        blocks.put(k, v);
      }
    });
    return blocks;
  }

  /** The tiles in a block document, as "column,row". */
  static Set<String> places(JsonObject block) {
    Set<String> places = new HashSet<>();
    for (JsonValue v : ((JsonArray) block.get("tiles")).values()) {
      JsonObject t = (JsonObject) v;
      places.add((int) t.getNumber("column").doubleValue() + "," + (int) t.getNumber("row").doubleValue());
    }
    return places;
  }

  /** The written index's tiles, as "block column,row", least recently used first. */
  List<String> index() {
    JsonObject index = ctx.documents().stored().get(WmsCache.INDEX_KEY);
    assertThat(index.getNumber("version").doubleValue()).isEqualTo(2);
    List<JsonValue> keys = ((JsonArray) index.get("blocks")).values();
    List<String> tiles = new ArrayList<>();
    for (JsonValue v : ((JsonArray) index.get("tiles")).values()) {
      List<JsonValue> a = ((JsonArray) v).values();
      tiles.add(((JsonString) keys.get((int) ((JsonNumber) a.get(0)).doubleValue())).value() + " " + (int) ((JsonNumber) a.get(1)).doubleValue() + ","
          + (int) ((JsonNumber) a.get(2)).doubleValue());
    }
    return tiles;
  }

  static String ref(WmsGrid.Tile t) {
    return GRID.blockKey(t.column(), t.row()) + " " + t.column() + "," + t.row();
  }

  static int bytes(JsonValue doc) {
    return TestJson.write(doc).getBytes(StandardCharsets.UTF_8).length;
  }

  // ------------------------------------------------------------------- criterion 49

  @Test
  void ownerFetchAheadPrioritiseFetchesTheNewestOrderFirstAndFetchTimeFollowsTheServer() {
    Driver d = new Driver();
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      WmsGrid.Tile t = GRID.tile(60_000 + i, 690_000);
      tiles.add(t);
      ctx.upstream().respondAfter(Duration.ofSeconds(3), GRID.getMap(URL, "ortho", "image/jpeg", t).toString(), 200, JPEG, image(3000, i));
    }
    assertThat(d.cache.fetchTime()).as("before any tile").isEqualTo(Duration.ofSeconds(2));
    for (WmsGrid.Tile t : tiles) {
      d.outcomes.addAll(d.cache.want("a", t)); // 4 fetched at once, 8 queued in this order
    }
    ctx.runUntilIdle();
    assertThat(d.cache.queued()).isEqualTo(8);
    List<String> newest = List.of(tiles.get(11).key(), tiles.get(10).key(), tiles.get(0).key()); // the camera moved: the last first; one under way already
    d.cache.prioritise(newest);
    for (int s = 0; s < 30 && d.cache.queued() > 0; s++) {
      ctx.advance(Duration.ofSeconds(1));
      d.cache.tick();
      ctx.runUntilIdle();
    }
    List<String> order = ctx.httpCalls().stream().map(c -> c.uri().toString()).toList();
    assertThat(order.subList(4, 6)).containsExactly(GRID.getMap(URL, "ortho", "image/jpeg", tiles.get(11)).toString(),
        GRID.getMap(URL, "ortho", "image/jpeg", tiles.get(10)).toString());
    assertThat(order).hasSize(12); // each once
    assertThat(d.cache.fetchTime()).as("smoothed towards the server's 3 s").isGreaterThan(Duration.ofMillis(2500)).isLessThanOrEqualTo(Duration.ofSeconds(3));
  }

  @Test
  void criterion49NineThousandAndOneTilesOverASquareLeave9000InAtMost950DocumentsOfAtMost1MiBAndARestartKeepsThem() {
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int i = 0; i < WmsCache.MAX_TILES + 1; i++) {
      tiles.add(GRID.tile(1000 + i % 95, 2000 + i / 95)); // 95 a row: a square
    }
    serve(tiles, image(20_000, 1)); // about 20 KB each
    Driver d = new Driver();
    d.fetch(tiles);
    assertThat(d.cache.fetchedTotal()).isEqualTo(WmsCache.MAX_TILES + 1);
    assertThat(d.cache.kept()).isEqualTo(WmsCache.MAX_TILES);
    assertThat(d.cache.keepFailedTotal()).isZero();
    assertThat(d.cache.tooLargeTotal()).isZero();

    Map<String, JsonObject> blocks = blocks();
    assertThat(blocks).hasSizeLessThanOrEqualTo(WmsCache.MAX_BLOCKS);
    assertThat(d.cache.keptBlocks()).isEqualTo(blocks.size()).isLessThanOrEqualTo(WmsCache.MAX_BLOCKS);
    blocks.forEach((key, block) -> {
      assertThat(Documents.checkKey(key)).matches("wms-tile-cache\\.3006-1\\.0-256-b\\d+-\\d+");
      assertThat(bytes(block)).isLessThanOrEqualTo(Documents.MAX_DOCUMENT_BYTES);
      assertThat(places(block)).hasSizeLessThanOrEqualTo(WmsGrid.BLOCK * WmsGrid.BLOCK);
    });

    d.writeIndex();
    List<String> index = index();
    assertThat(index).hasSize(WmsCache.MAX_TILES).doesNotHaveDuplicates();
    assertThat(index).doesNotContain(ref(tiles.get(0))); // the least recently used gone
    assertThat(index.get(index.size() - 1)).isEqualTo(ref(tiles.get(tiles.size() - 1))); // the newest last
    assertThat(bytes(ctx.documents().stored().get(WmsCache.INDEX_KEY))).isLessThan(Documents.MAX_DOCUMENT_BYTES / 2);

    // a restart keeps them: the oldest is fetched again, the others come from the documents
    int calls = ctx.httpCalls().size();
    Driver again = new Driver();
    assertThat(again.cache.kept()).isEqualTo(WmsCache.MAX_TILES);
    again.fetch(List.of(tiles.get(0), tiles.get(1), tiles.get(WmsCache.MAX_TILES)));
    assertThat(again.delivered(true)).containsExactlyInAnyOrder(tiles.get(1), tiles.get(WmsCache.MAX_TILES));
    assertThat(ctx.httpCalls()).hasSize(calls + 1);
    assertThat(again.delivered(false)).containsExactly(tiles.get(0));
  }

  @Test
  void criterion49TilesAlongALineFillNoMoreThan950DocumentsTheLeastRecentlyUsedBlockDeleted() {
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    for (int i = 0; i < WmsCache.MAX_BLOCKS + 1; i++) {
      tiles.add(GRID.tile(4 * i, 0)); // a block each
    }
    serve(tiles, image(1_000, 2));
    Driver d = new Driver();
    d.fetch(tiles);
    assertThat(d.cache.kept()).isEqualTo(WmsCache.MAX_BLOCKS);
    assertThat(d.cache.keptBlocks()).isEqualTo(WmsCache.MAX_BLOCKS);
    assertThat(blocks()).hasSize(WmsCache.MAX_BLOCKS).doesNotContainKey(GRID.blockKey(0, 0)).containsKey(GRID.blockKey(4, 0));
    d.writeIndex();
    assertThat(index()).hasSize(WmsCache.MAX_BLOCKS).doesNotContain(ref(tiles.get(0)));
    assertThat(ctx.documents().stored()).hasSizeLessThanOrEqualTo(Documents.MAX_DOCUMENTS);
  }

  @Test
  void criterion49ARemovedTileLeavesItsBlockAtTheBlocksNextWrite() {
    List<WmsGrid.Tile> tiles = new ArrayList<>();
    tiles.add(GRID.tile(0, 0)); // block 0's first: the least recently used
    for (int i = 1; i < WmsCache.MAX_BLOCKS; i++) {
      tiles.add(GRID.tile(4 * i, 0)); // a block each: 950 blocks in all
    }
    tiles.add(GRID.tile(1, 0)); // block 0's second
    tiles.add(GRID.tile(4 * WmsCache.MAX_BLOCKS, 0)); // block 951: (0, 0) goes, then block 1's tile and block 1
    serve(tiles, image(1_000, 12));
    Driver d = new Driver();
    for (WmsGrid.Tile t : tiles) {
      d.fetch(List.of(t)); // one at a time: the order of use is the list's
    }
    assertThat(d.cache.keptBlocks()).isEqualTo(WmsCache.MAX_BLOCKS);
    assertThat(blocks()).doesNotContainKey(GRID.blockKey(4, 0));
    assertThat(d.cache.kept()).isEqualTo(WmsCache.MAX_BLOCKS);

    WmsGrid.Tile third = GRID.tile(2, 0); // block 0 written again: without (0, 0)
    serve(List.of(third), image(1_000, 13));
    d.fetch(List.of(third));
    assertThat(places(blocks().get(GRID.blockKey(0, 0)))).containsExactlyInAnyOrder("1,0", "2,0");
  }

  @Test
  void criterion49ABlockFullOfLargeTilesDropsItsOwnLeastRecentlyUsedOneForANewOne() {
    int limit = 100_000; // three 20 000-byte tiles as base64 fit, four do not
    List<WmsGrid.Tile> row = List.of(GRID.tile(0, 0), GRID.tile(1, 0), GRID.tile(2, 0), GRID.tile(8, 0), GRID.tile(3, 0));
    serve(row, image(20_000, 3));
    Driver d = new Driver(limit);
    d.fetch(row);
    assertThat(d.cache.fetchedTotal()).isEqualTo(5);
    JsonObject full = blocks().get(GRID.blockKey(0, 0));
    assertThat(places(full)).containsExactlyInAnyOrder("1,0", "2,0", "3,0"); // (0, 0), the block's oldest, made room
    assertThat(bytes(full)).isLessThanOrEqualTo(limit);
    assertThat(places(blocks().get(GRID.blockKey(8, 0)))).containsExactly("8,0"); // the other block untouched
    assertThat(d.cache.kept()).isEqualTo(4);
    assertThat(d.cache.keepFailedTotal()).isZero();
    d.writeIndex();
    assertThat(index()).doesNotContain(ref(row.get(0))).contains(ref(row.get(4)));
  }

  @Test
  void criterion49ATileTooLargeForAnEmptyBlockIsDrawnCountedAndNotKept() {
    WmsGrid.Tile large = GRID.tile(0, 0);
    WmsGrid.Tile fits = GRID.tile(4, 0);
    serve(List.of(large), image(800 * 1024, 4)); // 1.07 MB as base64
    serve(List.of(fits), image(700 * 1024, 5)); // 0.96 MB as base64: one block of its own
    Driver d = new Driver();
    d.fetch(List.of(large, fits));
    assertThat(d.delivered(false)).containsExactlyInAnyOrder(large, fits); // both drawn
    assertThat(d.cache.tooLargeTotal()).isEqualTo(1);
    assertThat(d.cache.kept()).isEqualTo(1);
    assertThat(blocks()).containsOnlyKeys(GRID.blockKey(4, 0));
    assertThat(bytes(blocks().get(GRID.blockKey(4, 0)))).isLessThanOrEqualTo(Documents.MAX_DOCUMENT_BYTES);
    assertThat(ctx.logEntries()).anySatisfy(e -> assertThat(e.message()).contains("too large to keep"));
  }

  @Test
  void aTileOverTheFetchLimitFails() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(WmsCache.MAX_TILE_BYTES + 1, 6));
    Driver d = new Driver();
    d.fetch(List.of(t));
    assertThat(d.cache.failedTotal()).isEqualTo(1);
    assertThat(d.cache.kept()).isZero();
  }

  @Test
  void criterion49TheOneTileDocumentsOfA190CacheAreDroppedAtTheFirstStart() {
    List<String> old = List.of("wms-tile-cache.3006-1.0-10-20", "wms-tile-cache.3006-1.0-11-20", "wms-tile-cache.3006-10.0-5-5");
    List<JsonValue> entries = new ArrayList<>();
    for (String k : old) {
      entries.add(JsonArray.of(JsonString.of(k), JsonNumber.of(1000)));
      ctx.documents().seed(k, JsonObject.builder().put("image", JsonString.of("/9j/")).build());
    }
    ctx.documents().seed(WmsCache.INDEX_KEY, JsonObject.builder().put("tiles", new JsonArray(entries)).build()); // 1.9.0's: no version
    Driver d = new Driver();
    assertThat(ctx.documents().stored()).doesNotContainKeys(old.toArray(String[]::new));
    assertThat(d.cache.kept()).isZero();
    assertThat(ctx.logEntries()).anySatisfy(e -> assertThat(e.message()).contains("one tile a document is dropped"));
    d.writeIndex();
    assertThat(index()).isEmpty(); // the new index replaces the old one

    WmsGrid.Tile t = GRID.tile(10, 20); // the same place: fetched again, kept in its block
    serve(List.of(t), image(1_000, 7));
    d.fetch(List.of(t));
    assertThat(d.delivered(false)).containsExactly(t);
    assertThat(blocks()).containsOnlyKeys(GRID.blockKey(10, 20));
  }

  @Test
  void anIndexThatCannotBeReadMakesEachLookUpReadItsBlockAndTakesItsTilesIn() {
    List<WmsGrid.Tile> three = List.of(GRID.tile(0, 0), GRID.tile(1, 0), GRID.tile(2, 1));
    serve(three, image(1_000, 8));
    Driver first = new Driver();
    first.fetch(three);
    int calls = ctx.httpCalls().size();

    // a stray tile of another block, written into this one behind the cache's back: not taken in
    JsonObject block = ctx.documents().stored().get(GRID.blockKey(0, 0));
    List<JsonValue> tiles = new ArrayList<>(((JsonArray) block.get("tiles")).values());
    tiles.add(((JsonObject) tiles.get(0)).with("column", JsonNumber.of(9)).with("row", JsonNumber.of(9)));
    ctx.documents().seed(GRID.blockKey(0, 0), block.with("tiles", new JsonArray(tiles)));

    ctx.documents().failNext("disk error"); // the next start's index read
    Driver d = new Driver();
    assertThat(d.cache.active()).isTrue(); // tiles are planned, to be looked up
    d.fetch(List.of(three.get(0)));
    assertThat(d.delivered(true)).containsExactly(three.get(0));
    assertThat(ctx.httpCalls()).hasSize(calls); // nothing fetched
    assertThat(d.cache.kept()).isEqualTo(3); // the block's tiles taken in
  }

  @Test
  void aBlockThatCannotBeWrittenKeepsNoneOfItsNewTilesAndCountsThem() {
    WmsGrid.Tile t = GRID.tile(0, 0);
    serve(List.of(t), image(1_000, 9));
    Driver d = new Driver();
    ctx.documents().failNext("disk full"); // the next document call: the new block's write (a new block is not read)
    d.fetch(List.of(t));
    assertThat(d.delivered(false)).containsExactly(t); // drawn all the same
    assertThat(d.cache.keepFailedTotal()).isEqualTo(1);
    assertThat(d.cache.kept()).isZero();
    assertThat(blocks()).isEmpty();
  }

  @Test
  void aBlockThatCannotBeReadIsNotOverwrittenItsNewTileIsNotKeptAndItsOldOnesStay() {
    List<WmsGrid.Tile> two = List.of(GRID.tile(0, 0), GRID.tile(1, 0));
    WmsGrid.Tile third = GRID.tile(2, 0); // the same block
    serve(two, image(1_000, 14));
    serve(List.of(third), image(1_000, 15));
    Driver first = new Driver();
    first.fetch(two);
    first.writeIndex();

    Driver d = new Driver(); // the block's content not in memory
    ctx.documents().failNext("disk error"); // the block's read before the third tile's write
    d.fetch(List.of(third));
    assertThat(d.delivered(false)).containsExactly(third); // drawn
    assertThat(d.cache.keepFailedTotal()).isEqualTo(1);
    assertThat(places(blocks().get(GRID.blockKey(0, 0)))).containsExactlyInAnyOrder("0,0", "1,0"); // not overwritten
    assertThat(d.cache.kept()).isEqualTo(2);

    d.fetch(two); // read again: both from the block
    assertThat(d.delivered(true)).containsExactlyInAnyOrderElementsOf(two);
  }

  @Test
  void aTileNamedByTheIndexButMissingFromItsBlockIsFetchedAndForgotten() {
    List<WmsGrid.Tile> two = List.of(GRID.tile(0, 0), GRID.tile(1, 0));
    serve(two, image(1_000, 10));
    Driver first = new Driver();
    first.fetch(two);
    first.writeIndex();
    ctx.documents().seed(GRID.blockKey(0, 0), JsonObject.builder().put("version", JsonNumber.of(2)).put("tiles", new JsonArray(List.of())).build()); // emptied behind its back

    Driver d = new Driver();
    assertThat(d.cache.kept()).isEqualTo(2);
    d.fetch(List.of(two.get(0)));
    assertThat(d.delivered(false)).containsExactly(two.get(0)); // fetched again
    assertThat(d.cache.kept()).isEqualTo(2); // and kept
  }

  @Test
  void severalWantsOfOneBlockAreAllAnsweredFromIt() {
    List<WmsGrid.Tile> four = List.of(GRID.tile(0, 0), GRID.tile(1, 0), GRID.tile(0, 1), GRID.tile(1, 1));
    serve(four, image(1_000, 11));
    Driver first = new Driver();
    first.fetch(four);
    first.writeIndex();

    Driver d = new Driver();
    d.fetch(four);
    assertThat(d.delivered(true)).containsExactlyInAnyOrderElementsOf(four);
    assertThat(d.cache.fromCacheTotal()).isEqualTo(4);
  }

  @Test
  void theSizeCountIsNeverBelowTheWrittenSize() {
    JsonObject o = JsonObject.builder().put("a\"b", JsonString.of("é\n\\/x")).put("n", JsonNumber.of(-1.2345678901234567E-300))
        .put("l", JsonArray.of(JsonNumber.of(1), JsonString.of("☃"))).build();
    assertThat(WmsCache.jsonBytes(o)).isGreaterThanOrEqualTo(bytes(o));
  }
}
