package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.PluginLog;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.document.Documents;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.http.OutboundHttp;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * {@code fmv}'s WMS tiles and their cache (brief section 10.5 point 17 and section 11 function 32;
 * ADR-0058 point 4, ADR-0059 point 8), the output worker's helper. A tile a link wants is looked up
 * in the plugin's documents first; one that is not kept is fetched through the SDK's outbound HTTP
 * from the admin's server, at most {@link #MAX_IN_FLIGHT} at a time and {@link #MAX_PER_SECOND} a
 * second (O7). A kept tile of another server, layer or format is used, and fetched again when it can
 * be (owner, 2026-11-17).
 *
 * <p><b>Blocks</b> (M10, function 32): the tiles of one block of {@link WmsGrid#BLOCK} × {@link
 * WmsGrid#BLOCK} grid tiles share one document ({@link WmsGrid#blockKey}), at most {@link
 * #MAX_TILES} tiles in at most {@link #MAX_BLOCKS} documents, the least recently used tiles removed
 * first until both hold. A block is rewritten whole when a tile is added; a removed tile leaves the
 * index at once and its block at the block's next write, and a block left without tiles is deleted.
 * A block over the document limit drops its own least recently used tiles; a tile too large for an
 * empty block is not kept and is counted. Reads and writes of one block go one at a time.
 *
 * <p><b>The index</b>: the documents cannot be listed, so the tiles and their order of use live in
 * one more document, {@link #INDEX_KEY}, outside the prefix, written at most every {@link
 * #INDEX_EVERY}. A tile not in it is fetched; a block's tiles not in it are dropped at the block's next
 * write. An index of 1.9.0 (one tile a document) names its documents, which are deleted at the first
 * start. An index that cannot be read makes every look-up read its block, and the block's tiles are
 * taken in. Pure worker code: it never blocks, and every answer comes back as a message.
 *
 * @param <M> the worker's message type
 */
public final class WmsCache<M extends Message> {

  /** The most tiles kept (function 32). */
  public static final int MAX_TILES = 9_000;

  /** The most block documents (function 32): of the 1 000 a plugin may keep, the rest for the index and {@code fmv}'s others. */
  public static final int MAX_BLOCKS = 950;

  /**
   * The largest tile fetched: 1 MiB, so that a large PNG tile of 512 pixels is drawn; one over about
   * 760 KiB does not fit a block as base64 and is not kept (owner, 2026-11-24, in PCA-fmv's session;
   * section 10.5 point 17 said 512 KiB).
   */
  public static final int MAX_TILE_BYTES = 1024 * 1024;

  /** The largest block document, as this class counts it: below the SDK's limit by a margin. */
  public static final int MAX_BLOCK_BYTES = Documents.MAX_DOCUMENT_BYTES - 4 * 1024;

  /** Requests at a time (O7). */
  public static final int MAX_IN_FLIGHT = 4;

  /** Requests a second (O7). */
  public static final int MAX_PER_SECOND = 20;

  /** Each request's timeout. */
  public static final Duration TIMEOUT = Duration.ofSeconds(10);

  /** The document of the tiles and their order of use; outside {@link WmsGrid#PREFIX}, so no other document starts with it. */
  public static final String INDEX_KEY = "wms-cache-index";

  /** The index is written at most this often while it has changed. */
  public static final Duration INDEX_EVERY = Duration.ofSeconds(30);

  /** The blocks whose content stays in memory between writes (at most about 1 MiB each), so a block filled tile by tile is not read again for each. */
  public static final int HELD_BLOCKS = 16;

  /** The index's and the blocks' format; 1.9.0's index had none. */
  public static final int VERSION = 2;

  /** Which call a document answer belongs to. */
  public enum Op {
    GET,
    PUT,
    DELETE,
    INDEX_GET,
    INDEX_PUT
  }

  /** Wraps the answers as the worker's messages. */
  public interface Wrap<M> {
    M document(Op op, String key, DocumentResult result);

    M fetched(String key, HttpResult result);
  }

  /** What the cache gives the worker. */
  public sealed interface Outcome {
    /** A tile's image for the links that want it: from the cache, or fetched. */
    record Deliver(WmsGrid.Tile tile, Bytes image, Set<String> links, boolean fromCache) implements Outcome {}

    /** A fetch that failed, for the links that wanted the tile. */
    record Failed(WmsGrid.Tile tile, Set<String> links, String reason) implements Outcome {}
  }

  private enum State {
    GETTING,
    QUEUED,
    FETCHING
  }

  private static final class Want {
    final WmsGrid.Tile tile;
    final Set<String> links = new LinkedHashSet<>();
    State state = State.GETTING;
    /** The kept image of another server, already delivered, while a new one is fetched. */
    @Nullable Bytes kept;
    /** When its fetch began, for the server's {@link #fetchTime}. */
    @Nullable Instant fetchStarted;

    Want(WmsGrid.Tile tile) {
      this.tile = tile;
    }
  }

  /** A kept tile: its block, column and row. */
  private record Ref(String block, int column, int row) {
    long place() {
      return place(column, row);
    }

    static long place(int column, int row) {
      return ((long) column << 32) | (row & 0xFFFF_FFFFL);
    }
  }

  /** One block document and what waits on it. */
  private static final class Block {
    final String key;
    /** The index's tiles in it. */
    int tiles;
    /** Whether a document is kept under the key. */
    boolean stored;
    /** The document's tiles by place, while something needs them. */
    @Nullable Map<Long, JsonObject> content;
    /** Tiles to add at the next write, by place. */
    final Map<Long, JsonObject> adds = new LinkedHashMap<>();
    /** The wants' tile keys waiting for the content. */
    final Set<String> lookups = new LinkedHashSet<>();
    /** A read or a write is under way. */
    boolean busy;
    /** The tiles the write under way adds. */
    Set<Long> adding = Set.of();

    Block(String key) {
      this.key = key;
    }
  }

  private enum IndexState {
    NOT_ASKED,
    LOADING,
    LOADED
  }

  private final Documents documents;
  private final OutboundHttp http;
  private final WorkerRef<M> self;
  private final Wrap<M> wrap;
  private final Supplier<Instant> now;
  private final PluginLog log;
  private final int maxBlockBytes;

  private WmsSettings settings = WmsSettings.OFF;
  private WmsGrid grid = WmsSettings.OFF.grid();
  /** The kept tiles' sizes, least recently used first. */
  private final LinkedHashMap<Ref, Integer> index = new LinkedHashMap<>(16_384, 0.75f, true);
  private final Map<String, Block> blocks = new HashMap<>();
  /** The blocks whose content is kept in memory between writes, least recently used first. */
  private final LinkedHashMap<String, Block> held = new LinkedHashMap<>(32, 0.75f, true);
  /** The blocks with tiles. */
  private int liveBlocks;
  private IndexState indexState = IndexState.NOT_ASKED;
  /** The index could not be read: every look-up reads its block. */
  private boolean indexLost;
  private boolean dirty;
  private Instant written = Instant.EPOCH;
  private final Map<String, Want> wants = new HashMap<>();
  /** Wants waiting for the index. */
  private final List<String> waiting = new ArrayList<>();
  private final Deque<String> queue = new ArrayDeque<>();
  private final Deque<Instant> starts = new ArrayDeque<>();
  private int inFlight;
  private long fetched;
  private long fromCache;
  private long failed;
  private long keepFailed;
  private long tooLarge;
  private @Nullable String lastFailure;

  public WmsCache(Documents documents, OutboundHttp http, WorkerRef<M> self, Wrap<M> wrap, Supplier<Instant> now, PluginLog log) {
    this(documents, http, self, wrap, now, log, MAX_BLOCK_BYTES);
  }

  /** With a smaller block limit, for the tests of a block that is full and of a tile too large to keep. */
  WmsCache(Documents documents, OutboundHttp http, WorkerRef<M> self, Wrap<M> wrap, Supplier<Instant> now, PluginLog log, int maxBlockBytes) {
    this.documents = documents;
    this.http = http;
    this.self = self;
    this.wrap = wrap;
    this.now = now;
    this.log = log;
    this.maxBlockBytes = maxBlockBytes;
  }

  // ------------------------------------------------------------------- settings and wants

  /** Takes the settings; the first call reads the index. A change forgets the wants (the views plan again). */
  public void apply(WmsSettings next) {
    if (indexState == IndexState.NOT_ASKED) {
      indexState = IndexState.LOADING;
      documents.get(INDEX_KEY, self, r -> wrap.document(Op.INDEX_GET, INDEX_KEY, r));
    }
    if (!next.equals(settings)) {
      Reason r = reason;
      if (r != null) {
        log.info("WMS: the settings changed; \"{}\" (since {}) no longer applies", r.text(), r.sinceText());
        reason = null;
      }
      settings = next;
      grid = next.grid();
      wants.clear();
      waiting.clear();
      queue.clear();
      lastFailure = null;
    }
  }

  // ------------------------------------------------------------------- why a source does not work (M10's F3)

  /** Why the source does not work, and since when (function 33): one at a time, the newest. */
  public record Reason(String text, Instant since) {
    public String sinceText() {
      return since.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
    }
  }

  /** The reason "no imagery for the area" (function 33). */
  public static final String NO_IMAGERY = "no imagery for the area";

  private @Nullable Reason reason;

  /** Why the source does not work now, or null. */
  public @Nullable Reason reason() {
    return reason;
  }

  /** Every tile of a link's planned area came as one colour (the worker, from its render task). */
  public void noImagery() {
    begin(NO_IMAGERY);
  }

  /** A tile with imagery in it was drawn: "no imagery for the area" ends. */
  public void imageryArrived() {
    Reason r = reason;
    if (r != null && r.text().equals(NO_IMAGERY)) {
      end();
    }
  }

  /** A reason begins: logged once, not per tile; the same reason again changes nothing. */
  private void begin(String text) {
    Reason r = reason;
    if (r != null && r.text().equals(text)) {
      return;
    }
    reason = new Reason(text, now.get());
    log.warn("WMS: {} does not work: {}", settings.host(), text);
  }

  /** The reason ends: logged once. */
  private void end() {
    Reason r = reason;
    if (r != null) {
      reason = null;
      log.info("WMS: {} works again (\"{}\" since {})", settings.host(), r.text(), r.sinceText());
    }
  }

  /**
   * The reason of a failed fetch, as function 33 names it, or null when the failure says nothing of
   * the source (too many calls at once).
   */
  private @Nullable String reasonOf(HttpResult result) {
    return switch (result) {
      case HttpResult.Response r when r.status() == 200 && r.body().size() == 0 -> NO_IMAGERY; // an empty image
      case HttpResult.Response r -> {
        ServiceExceptions.Read read = r.body().size() == 0 ? new ServiceExceptions.Read.Other() : ServiceExceptions.read(r.body());
        yield switch (read) {
          case ServiceExceptions.Read.Report rep -> exception(rep);
          case ServiceExceptions.Read.Refused ref -> "not an image (" + ref.why() + ", refused)";
          case ServiceExceptions.Read.Other o when r.status() == 401 || r.status() == 403 ->
              "HTTP " + r.status() + (settings.token() != null ? " (token " + settings.token() + ")" : " (no token set)"); // named, never shown
          case ServiceExceptions.Read.Other o when r.status() != 200 -> "HTTP " + r.status();
          case ServiceExceptions.Read.Other o -> "not an image";
        };
      }
      case HttpResult.TimedOut t -> "server not reached";
      case HttpResult.Failed f when f.reason().startsWith("no credential") -> "no credential " + settings.token() + " on this server";
      case HttpResult.Failed f when f.reason().contains("larger than") -> "a tile larger than " + MAX_TILE_BYTES / (1024 * 1024) + " MiB";
      case HttpResult.Failed f when f.reason().contains("redirect") -> "the server redirects (not followed)";
      case HttpResult.Failed f when f.reason().contains("concurrent") || f.reason().contains("calls at a time") -> null;
      case HttpResult.Failed f -> "server not reached";
    };
  }

  private String exception(ServiceExceptions.Read.Report r) {
    String code = r.code();
    if ("LayerNotDefined".equals(code)) {
      return "unknown layer " + settings.layer();
    }
    if ("InvalidFormat".equals(code)) {
      return "unknown format " + settings.format();
    }
    if ("InvalidCRS".equals(code) || "InvalidSRS".equals(code)) {
      return "the server does not offer " + settings.crs().text();
    }
    String text = ((code == null ? "" : code + " ") + r.text()).strip();
    return "service exception" + (text.isEmpty() ? "" : ": " + ServiceExceptions.clean(text, ServiceExceptions.MAX_TEXT));
  }

  public WmsSettings settings() {
    return settings;
  }

  public WmsGrid grid() {
    return grid;
  }

  /** Whether the views plan WMS tiles: when tiles are fetched, or some are kept (they are used while it is off). */
  public boolean active() {
    return fetching() || (indexState == IndexState.LOADED && (!index.isEmpty() || indexLost));
  }

  /** Whether tiles are fetched now. */
  public boolean fetching() {
    return settings.whyNotFetching() == null;
  }

  /** A link wants a tile: it is looked up, then fetched. A tile already being fetched for another server's kept one is delivered at once. */
  public List<Outcome> want(String link, WmsGrid.Tile tile) {
    Want w = wants.get(tile.key());
    if (w != null) {
      w.links.add(link);
      Bytes kept = w.kept;
      return kept == null ? List.of() : List.of(new Outcome.Deliver(tile, kept, Set.of(link), true));
    }
    w = new Want(tile);
    w.links.add(link);
    wants.put(tile.key(), w);
    List<Outcome> out = new ArrayList<>();
    if (indexState == IndexState.LOADED) {
      lookUp(w, out);
      pump();
    } else {
      waiting.add(tile.key());
    }
    return out;
  }

  /** A link no longer wants a tile. A fetch under way goes on, so its tile is kept. */
  public void unwant(String link, String key) {
    Want w = wants.get(key);
    if (w == null) {
      return;
    }
    w.links.remove(link);
    if (w.links.isEmpty() && w.state != State.FETCHING) {
      wants.remove(key);
      queue.remove(key);
    }
  }

  private void lookUp(Want w, List<Outcome> out) {
    Ref ref = ref(w.tile);
    if (index.get(ref) != null || indexLost) { // used now: not the least recently used while its block is read
      Block b = blocks.computeIfAbsent(ref.block(), Block::new);
      b.lookups.add(w.tile.key());
      process(b, out);
    } else {
      notKept(w);
    }
  }

  private void notKept(Want w) {
    if (fetching()) {
      w.state = State.QUEUED;
      queue.add(w.tile.key());
    } else {
      wants.remove(w.tile.key());
    }
  }

  // ------------------------------------------------------------------- answers

  /** Takes a document answer. */
  public List<Outcome> onDocument(Op op, String key, DocumentResult result) {
    List<Outcome> out = new ArrayList<>();
    switch (op) {
      case INDEX_GET -> loadIndex(result, out);
      case GET -> onRead(key, result, out);
      case PUT -> onWritten(key, result, out);
      case DELETE -> onDeleted(key, result, out);
      case INDEX_PUT -> {
        if (result instanceof DocumentResult.Failed f) {
          dirty = true; // written again at the next chance
          log.warn("WMS: the cache's index could not be written: {}", f.reason());
        }
      }
    }
    pump();
    return out;
  }

  private void onRead(String key, DocumentResult result, List<Outcome> out) {
    Block b = blocks.get(key);
    if (b == null || !b.busy) {
      return;
    }
    b.busy = false;
    if (result instanceof DocumentResult.Failed f) {
      readFailed(b, f.reason(), out);
      return;
    }
    Map<Long, JsonObject> content = new LinkedHashMap<>();
    if (result instanceof DocumentResult.Found f) {
      b.stored = true;
      readBlock(key, f.value(), content);
    } else {
      b.stored = false;
    }
    b.content = content;
    if (indexLost) {
      for (var e : content.entrySet()) { // the block's tiles taken in
        Ref ref = new Ref(key, (int) (e.getKey() >> 32), (int) (long) e.getKey());
        if (!index.containsKey(ref)) {
          addTile(b);
          index.put(ref, Kept.size(e.getValue()));
          dirty = true;
        }
      }
      evict(null, out);
    }
    process(b, out);
  }

  /**
   * A block that could not be read is left as it is kept: its wanted tiles are fetched, still named
   * by the index, and the tiles to add are not kept (counted), since writing the block without its
   * content would lose its other tiles. It is read again when next needed.
   */
  private void readFailed(Block b, String reason, List<Outcome> out) {
    log.warn("WMS: the block {} could not be read: {}", b.key, reason);
    for (String key : b.lookups) {
      Want w = wants.get(key);
      if (w != null && w.state == State.GETTING && ref(w.tile).block().equals(b.key)) {
        notKept(w);
      }
    }
    b.lookups.clear();
    for (long place : b.adds.keySet()) {
      if (index.remove(new Ref(b.key, (int) (place >> 32), (int) place)) != null) {
        removeTile(b);
        keepFailed++;
        dirty = true;
      }
    }
    b.adds.clear();
    b.content = null;
    process(b, out);
  }

  private void onWritten(String key, DocumentResult result, List<Outcome> out) {
    Block b = blocks.get(key);
    if (b == null || !b.busy) {
      return;
    }
    b.busy = false;
    if (result instanceof DocumentResult.Failed f) {
      log.warn("WMS: the block {} could not be kept: {}", key, f.reason());
      for (long place : b.adding) {
        Ref ref = new Ref(key, (int) (place >> 32), (int) place);
        if (index.remove(ref) != null) {
          removeTile(b);
          keepFailed++;
          dirty = true;
        }
      }
      b.content = null; // what is kept is not known now: read again before the next write
    } else {
      b.stored = true;
    }
    b.adding = Set.of();
    process(b, out);
  }

  private void onDeleted(String key, DocumentResult result, List<Outcome> out) {
    Block b = blocks.get(key);
    if (b == null || !b.busy) { // a one-tile document of 1.9.0
      if (result instanceof DocumentResult.Failed f) {
        log.warn("WMS: the old tile {} could not be removed: {}", key, f.reason());
      }
      return;
    }
    b.busy = false;
    if (result instanceof DocumentResult.Failed f) {
      log.warn("WMS: the block {} could not be removed: {}", key, f.reason());
    }
    b.stored = false; // not tried again: a failed delete would repeat for ever
    process(b, out);
  }

  /** Takes a fetch's answer. */
  public List<Outcome> onFetched(String key, HttpResult result) {
    inFlight--;
    List<Outcome> out = new ArrayList<>();
    Want w = wants.get(key);
    if (w != null && w.state == State.FETCHING) {
      wants.remove(key);
      String why = switch (result) {
        case HttpResult.Response r when r.status() == 200 && isImage(r.body()) -> null;
        case HttpResult.Response r when r.status() == 200 -> "not an image (a WMS exception?)";
        case HttpResult.Response r -> "HTTP " + r.status();
        case HttpResult.Failed f -> f.reason();
        case HttpResult.TimedOut t -> "timed out after " + TIMEOUT.toSeconds() + " s";
      };
      if (why == null) {
        Bytes image = ((HttpResult.Response) result).body();
        fetched++;
        Instant began = w.fetchStarted;
        if (began != null) { // how long the server takes, smoothed: how far ahead the views order their tiles
          double seconds = Duration.between(began, now.get()).toMillis() / 1000.0;
          fetchSeconds = fetchSeconds * (1 - FETCH_SMOOTHING) + seconds * FETCH_SMOOTHING;
        }
        lastFailure = null;
        Reason r = reason;
        if (r != null && !r.text().equals(NO_IMAGERY)) {
          end(); // a tile of the source arrived (function 33); whether it has imagery the render task says
        }
        out.add(new Outcome.Deliver(w.tile, image, Set.copyOf(w.links), false));
        keep(w.tile, image, out);
      } else {
        failed++;
        lastFailure = why;
        String text = reasonOf(result);
        if (text != null) {
          begin(text); // logged once when it begins, not per tile
        }
        out.add(new Outcome.Failed(w.tile, Set.copyOf(w.links), text != null ? text : why));
      }
    }
    pump();
    return out;
  }

  // ------------------------------------------------------------------- the tick

  /** Starts queued fetches while there is room, and writes the index when it is due. */
  public void tick() {
    pump();
    Instant t = now.get();
    if (dirty && indexState == IndexState.LOADED && Duration.between(written, t).compareTo(INDEX_EVERY) >= 0) {
      documents.put(INDEX_KEY, indexDocument(), self, r -> wrap.document(Op.INDEX_PUT, INDEX_KEY, r));
      dirty = false;
      written = t;
    }
  }

  private void pump() {
    if (!fetching()) {
      return;
    }
    Instant t = now.get();
    while (!starts.isEmpty() && Duration.between(starts.peekFirst(), t).compareTo(Duration.ofSeconds(1)) >= 0) {
      starts.removeFirst();
    }
    String url = Objects.requireNonNull(settings.url());
    String layer = Objects.requireNonNull(settings.layer());
    while (inFlight < MAX_IN_FLIGHT && starts.size() < MAX_PER_SECOND && !queue.isEmpty()) {
      String key = queue.poll();
      Want w = wants.get(key);
      if (w == null || w.state != State.QUEUED) {
        continue;
      }
      HttpCall call = HttpCall.get(grid.getMap(url, layer, settings.format(), w.tile)).header("User-Agent", "emcc-fmv").header("Accept", settings.format())
          .maxResponseBytes(MAX_TILE_BYTES);
      String token = settings.token();
      if (token != null) {
        call = call.credential(token);
      }
      w.state = State.FETCHING;
      w.fetchStarted = t;
      inFlight++;
      starts.addLast(t);
      http.send(call, TIMEOUT, self, r -> wrap.fetched(key, r));
    }
  }

  // ------------------------------------------------------------------- the blocks

  /**
   * Moves a block on: reads it when something needs its content, answers the look-ups, writes the
   * tiles to add, and deletes it once it has no tiles. One read or write at a time; the answer moves
   * it on again.
   */
  private void process(Block b, List<Outcome> out) {
    if (b.busy) {
      return;
    }
    if (!b.lookups.isEmpty() || !b.adds.isEmpty()) {
      if (b.content == null) {
        if (b.stored || indexLost) {
          b.busy = true;
          documents.get(b.key, self, r -> wrap.document(Op.GET, b.key, r));
          return;
        }
        b.content = new LinkedHashMap<>();
      }
      answer(b, out);
      if (!b.adds.isEmpty() && write(b)) {
        return;
      }
    }
    if (b.tiles > 0) {
      hold(b);
      return;
    }
    b.content = null;
    held.remove(b.key);
    if (b.stored) {
      b.busy = true;
      documents.delete(b.key, self, r -> wrap.document(Op.DELETE, b.key, r));
    } else {
      blocks.remove(b.key);
    }
  }

  /** Keeps a block's content for its next tile, at most {@link #HELD_BLOCKS} of them, the least recently used freed first. */
  private void hold(Block b) {
    if (b.content == null) {
      held.remove(b.key);
      return;
    }
    held.put(b.key, b);
    if (held.size() > HELD_BLOCKS) {
      Iterator<Block> it = held.values().iterator();
      Block eldest = it.next();
      it.remove();
      if (!eldest.busy) {
        eldest.content = null;
      }
    }
  }

  /** Answers the look-ups waiting for a block's content. */
  private void answer(Block b, List<Outcome> out) {
    Map<Long, JsonObject> content = Objects.requireNonNull(b.content);
    for (String key : b.lookups) {
      Want w = wants.get(key);
      if (w == null || w.state != State.GETTING) {
        continue;
      }
      Ref ref = ref(w.tile);
      if (!ref.block().equals(b.key)) {
        continue; // a want of another grid with the same tile key: its own block answers it
      }
      JsonObject t = content.get(ref.place());
      Kept k = t == null || !index.containsKey(ref) ? null : Kept.read(t);
      if (k == null) {
        if (index.remove(ref) != null) { // named by the index, not in its block
          removeTile(b);
          dirty = true;
        }
        notKept(w);
        continue;
      }
      index.get(ref); // used now
      dirty = true;
      fromCache++;
      out.add(new Outcome.Deliver(w.tile, k.image(), Set.copyOf(w.links), true));
      if (fetching() && !k.server().equals(server(settings))) {
        w.kept = k.image(); // another server's tile: used, and fetched again (owner, 2026-11-17)
        w.state = State.QUEUED;
        queue.add(key);
      } else {
        wants.remove(key);
      }
    }
    b.lookups.clear();
  }

  /**
   * Writes a block whole: its tiles still in the index and the tiles to add, its own least recently
   * used ones dropped while it is over the limit. Whether a write or a delete was sent.
   */
  private boolean write(Block b) {
    Map<Long, JsonObject> content = Objects.requireNonNull(b.content);
    Map<Long, JsonObject> next = new LinkedHashMap<>();
    for (var e : content.entrySet()) {
      if (index.containsKey(new Ref(b.key, (int) (e.getKey() >> 32), (int) (long) e.getKey()))) {
        next.put(e.getKey(), e.getValue());
      }
    }
    Set<Long> adding = new HashSet<>();
    for (var e : b.adds.entrySet()) {
      if (index.containsKey(new Ref(b.key, (int) (e.getKey() >> 32), (int) (long) e.getKey()))) { // not removed since
        next.put(e.getKey(), e.getValue());
        adding.add(e.getKey());
      }
    }
    b.adds.clear();
    long size = HEADER_BYTES;
    for (JsonObject t : next.values()) {
      size += tileBytes(t);
    }
    if (size > maxBlockBytes) { // the block's own least recently used tiles go until it fits
      Iterator<Ref> it = index.keySet().iterator();
      while (size > maxBlockBytes && it.hasNext()) {
        Ref r = it.next();
        JsonObject t = r.block().equals(b.key) && next.size() > 1 ? next.remove(r.place()) : null;
        if (t != null) {
          size -= tileBytes(t);
          adding.remove(r.place());
          it.remove();
          removeTile(b);
          dirty = true;
        }
      }
    }
    b.content = next;
    if (next.isEmpty()) {
      return false;
    }
    List<JsonValue> tiles = new ArrayList<>(next.values());
    JsonObject doc = JsonObject.builder()
        .put("version", JsonNumber.of(VERSION))
        .put("crs", JsonNumber.of(grid.crs().code()))
        .put("metresPerPixel", JsonNumber.of(grid.metresPerPixel()))
        .put("tilePixels", JsonNumber.of(grid.tilePixels()))
        .put("tiles", new JsonArray(tiles))
        .build();
    b.adding = adding;
    b.busy = true;
    documents.put(b.key, doc, self, r -> wrap.document(Op.PUT, b.key, r));
    return true;
  }

  /** A fetched tile is kept in its block, the least recently used tiles removed until the limits hold. */
  private void keep(WmsGrid.Tile tile, Bytes image, List<Outcome> out) {
    JsonObject t = JsonObject.builder()
        .put("column", JsonNumber.of(tile.column()))
        .put("row", JsonNumber.of(tile.row()))
        .put("url", JsonString.of(Objects.requireNonNull(settings.url())))
        .put("layer", JsonString.of(Objects.requireNonNull(settings.layer())))
        .put("format", JsonString.of(settings.format()))
        .put("source", JsonString.of(Objects.requireNonNullElse(settings.source(), ""))) // may be empty (M10's F2)
        .put("licence", JsonString.of(Objects.requireNonNullElse(settings.licence(), "")))
        .put("fetched", JsonString.of(now.get().toString()))
        .put("image", JsonString.of(Base64.getEncoder().encodeToString(image.toArray())))
        .build();
    if (HEADER_BYTES + tileBytes(t) > maxBlockBytes) {
      tooLarge++;
      log.warn("WMS: the tile {} is too large to keep ({} bytes)", tile.key(), image.size());
      return;
    }
    Ref ref = ref(tile);
    Block b = blocks.computeIfAbsent(ref.block(), Block::new);
    if (index.put(ref, image.size()) == null) {
      addTile(b);
    }
    b.adds.put(ref.place(), t);
    dirty = true;
    evict(ref, out);
    process(b, out);
  }

  /** Removes the least recently used tiles, other than {@code keep}, while there are too many tiles or blocks. */
  private void evict(@Nullable Ref keep, List<Outcome> out) {
    while (index.size() > MAX_TILES || liveBlocks > MAX_BLOCKS) {
      Iterator<Ref> it = index.keySet().iterator();
      Ref oldest = it.next();
      if (oldest.equals(keep)) {
        if (!it.hasNext()) {
          return;
        }
        oldest = it.next();
      }
      index.remove(oldest);
      dirty = true;
      Block ob = Objects.requireNonNull(blocks.get(oldest.block()));
      ob.adds.remove(oldest.place());
      removeTile(ob);
      if (ob.tiles == 0) {
        process(ob, out); // deleted
      }
    }
  }

  private void addTile(Block b) {
    if (b.tiles++ == 0) {
      liveBlocks++;
    }
  }

  private void removeTile(Block b) {
    if (--b.tiles == 0) {
      liveBlocks--;
    }
  }

  private Ref ref(WmsGrid.Tile tile) {
    return new Ref(grid.blockKey(tile.column(), tile.row()), tile.column(), tile.row());
  }

  // ------------------------------------------------------------------- the index

  private JsonObject indexDocument() {
    List<JsonValue> keys = new ArrayList<>();
    Map<String, Integer> numbers = new HashMap<>();
    List<JsonValue> tiles = new ArrayList<>(index.size());
    for (var e : index.entrySet()) {
      Ref r = e.getKey();
      int n = numbers.computeIfAbsent(r.block(), k -> {
        keys.add(JsonString.of(k));
        return keys.size() - 1;
      });
      tiles.add(JsonArray.of(JsonNumber.of(n), JsonNumber.of(r.column()), JsonNumber.of(r.row()), JsonNumber.of(e.getValue())));
    }
    return JsonObject.builder().put("version", JsonNumber.of(VERSION)).put("blocks", new JsonArray(keys)).put("tiles", new JsonArray(tiles)).build();
  }

  private void loadIndex(DocumentResult result, List<Outcome> out) {
    if (result instanceof DocumentResult.Found f) {
      JsonObject doc = f.value();
      if (doc.get("version") instanceof JsonNumber v && v.doubleValue() == VERSION) {
        readIndex(doc);
      } else {
        dropOldTiles(doc);
      }
    } else if (result instanceof DocumentResult.Failed f) {
      indexLost = true;
      log.warn("WMS: the cache's index could not be read: {}; each block is read when one of its tiles is wanted", f.reason());
    }
    indexState = IndexState.LOADED;
    evict(null, out);
    for (String key : waiting) {
      Want w = wants.get(key);
      if (w != null && w.state == State.GETTING) {
        lookUp(w, out);
      }
    }
    waiting.clear();
  }

  private void readIndex(JsonObject doc) {
    List<String> keys = new ArrayList<>();
    if (doc.get("blocks") instanceof JsonArray a) {
      for (JsonValue v : a.values()) {
        keys.add(v instanceof JsonString s && WmsGrid.isBlockKey(s.value()) && s.value().length() <= 128 && Documents.KEY_PATTERN.matcher(s.value()).matches()
            ? s.value() : "");
      }
    }
    if (!(doc.get("tiles") instanceof JsonArray tiles)) {
      return;
    }
    for (JsonValue v : tiles.values()) {
      if (v instanceof JsonArray a && a.size() == 4 && whole(a.get(0)) instanceof Integer n && n < keys.size() && !keys.get(n).isEmpty()
          && whole(a.get(1)) instanceof Integer c && whole(a.get(2)) instanceof Integer r && a.get(3) instanceof JsonNumber bytes
          && keys.get(n).endsWith("-b" + c / WmsGrid.BLOCK + "-" + r / WmsGrid.BLOCK)) {
        Ref ref = new Ref(keys.get(n), c, r);
        Block b = blocks.computeIfAbsent(ref.block(), Block::new);
        b.stored = true;
        if (index.put(ref, (int) Math.max(0, Math.min(MAX_TILE_BYTES, bytes.doubleValue()))) == null) {
          addTile(b);
        }
      }
    }
  }

  /** 1.9.0's index names one document a tile: each is deleted, and the cache starts empty (function 32). */
  private void dropOldTiles(JsonObject doc) {
    int n = 0;
    if (doc.get("tiles") instanceof JsonArray tiles) {
      for (JsonValue v : tiles.values()) {
        if (v instanceof JsonArray a && a.size() == 2 && a.get(0) instanceof JsonString k && k.value().startsWith(WmsGrid.PREFIX) && !WmsGrid.isBlockKey(k.value())
            && k.value().length() <= 128 && Documents.KEY_PATTERN.matcher(k.value()).matches()) {
          String key = k.value();
          documents.delete(key, self, r -> wrap.document(Op.DELETE, key, r));
          n++;
        }
      }
    }
    dirty = true; // the new index replaces the old one
    if (n == 0) {
      return;
    }
    log.info("WMS: the cache of one tile a document is dropped ({} tiles); they are fetched again as they are used", n);
  }

  // ------------------------------------------------------------------- the status

  /** The tiles kept. */
  public int kept() {
    return index.size();
  }

  /** The block documents with tiles. */
  public int keptBlocks() {
    return liveBlocks;
  }

  /** The kept tiles' bytes. */
  public long keptBytes() {
    long n = 0;
    for (int b : index.values()) {
      n += b;
    }
    return n;
  }

  public long fetchedTotal() {
    return fetched;
  }

  public long fromCacheTotal() {
    return fromCache;
  }

  public long failedTotal() {
    return failed;
  }

  public long keepFailedTotal() {
    return keepFailed;
  }

  /** The tiles too large for an empty block, not kept. */
  public long tooLargeTotal() {
    return tooLarge;
  }

  /** The last fetch's failure, until one succeeds. */
  public @Nullable String lastFailure() {
    return lastFailure;
  }

  /** The tiles waiting to be fetched. */
  public int queued() {
    return queue.size();
  }

  /** The weight of the newest fetch in {@link #fetchTime}. */
  static final double FETCH_SMOOTHING = 0.2;

  /** The server's time for one tile, smoothed; 2 s until a tile has come. */
  private double fetchSeconds = 2;

  /**
   * How long the server takes for a tile, smoothed over the last fetches (owner, 2026-11-26: fetch
   * ahead of the camera). Only tiles it answered count, not failures or timeouts; the views clamp
   * their lead to 1 to 10 s anyway.
   */
  public Duration fetchTime() {
    return Duration.ofMillis(Math.round(fetchSeconds * 1000));
  }

  /**
   * Puts the queued tiles among {@code keys} first, in that order (owner, 2026-11-26: fetch ahead
   * of the camera): a view's newest plan comes before what older plans queued, which the camera may
   * have left behind. Keys not queued are passed over.
   */
  public void prioritise(List<String> keys) {
    if (queue.isEmpty()) {
      return;
    }
    Set<String> first = new LinkedHashSet<>(keys);
    Set<String> queued = new HashSet<>(queue);
    List<String> rest = new ArrayList<>();
    for (String k : queue) {
      if (!first.contains(k)) {
        rest.add(k);
      }
    }
    queue.clear(); // one pass: the keys asked for that are queued, in their order, then the rest as they were
    for (String k : first) {
      if (queued.contains(k)) {
        queue.add(k);
      }
    }
    queue.addAll(rest);
  }

  // ------------------------------------------------------------------- helpers

  /** A block document's header, as {@link #jsonBytes} counts it at most. */
  private static final int HEADER_BYTES = 256;

  /** A block's tiles by place, those of its own grid and block whose column and row are sound. */
  private static void readBlock(String key, JsonObject doc, Map<Long, JsonObject> content) {
    if (!(doc.get("version") instanceof JsonNumber v) || v.doubleValue() != VERSION || !(whole(doc.get("crs")) instanceof Integer crs)
        || !(doc.get("metresPerPixel") instanceof JsonNumber mpp) || !(whole(doc.get("tilePixels")) instanceof Integer pixels)
        || !(doc.get("tiles") instanceof JsonArray tiles)) {
      return;
    }
    for (JsonValue t : tiles.values()) {
      if (t instanceof JsonObject o && whole(o.get("column")) instanceof Integer c && whole(o.get("row")) instanceof Integer r
          && WmsGrid.blockKey(crs, mpp.doubleValue(), pixels, c, r).equals(key)) {
        content.put(Ref.place(c, r), o);
      }
    }
  }

  /** A whole number of 0 or more that fits an int, or null. */
  private static @Nullable Integer whole(@Nullable JsonValue v) {
    if (v instanceof JsonNumber n) {
      double d = n.doubleValue();
      if (d >= 0 && d <= Integer.MAX_VALUE && d == Math.rint(d)) {
        return (int) d;
      }
    }
    return null;
  }

  /** A tile's bytes in its block, with the comma before it. */
  private static long tileBytes(JsonObject t) {
    return jsonBytes(t) + 1;
  }

  /**
   * At least the bytes a value takes as UTF-8 JSON, however it is written: every character outside
   * ASCII and every control character counted as a six-character escape, every number as 25.
   */
  static long jsonBytes(JsonValue v) {
    return switch (v) {
      case JsonObject o -> {
        long n = 2;
        for (var e : o.members().entrySet()) {
          n += stringBytes(e.getKey()) + 2 + jsonBytes(e.getValue());
        }
        yield n;
      }
      case JsonArray a -> {
        long n = 2;
        for (JsonValue e : a.values()) {
          n += jsonBytes(e) + 1;
        }
        yield n;
      }
      case JsonString s -> stringBytes(s.value());
      default -> 25;
    };
  }

  private static long stringBytes(String s) {
    long n = 2;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      n += c == '"' || c == '\\' ? 2 : c < 0x20 || c >= 0x80 ? 6 : 1;
    }
    return n;
  }

  /** A kept tile: its image and the server, layer and format it came from. */
  private record Kept(Bytes image, String server) {
    static @Nullable Kept read(JsonObject t) {
      if (!(t.get("image") instanceof JsonString image)) {
        return null;
      }
      byte[] bytes;
      try {
        bytes = Base64.getDecoder().decode(image.value());
      } catch (IllegalArgumentException e) {
        return null;
      }
      if (bytes.length > MAX_TILE_BYTES || !isImage(Bytes.of(bytes))) {
        return null;
      }
      return new Kept(Bytes.of(bytes), text(t, "url") + " " + text(t, "layer") + " " + text(t, "format"));
    }

    /** A kept tile's image bytes, from its base64. */
    static int size(JsonObject t) {
      return t.get("image") instanceof JsonString s ? (int) Math.min(MAX_TILE_BYTES, s.value().length() / 4L * 3) : 0;
    }
  }

  private static String server(WmsSettings s) {
    return s.url() + " " + s.layer() + " " + s.format();
  }

  private static String text(JsonObject o, String key) {
    return o.get(key) instanceof JsonString s ? s.value() : "";
  }

  /** A JPEG or a PNG, by its first bytes: a WMS sends an XML exception with status 200. */
  static boolean isImage(Bytes b) {
    if (b.size() >= 3 && (b.get(0) & 0xFF) == 0xFF && (b.get(1) & 0xFF) == 0xD8 && (b.get(2) & 0xFF) == 0xFF) {
      return true;
    }
    return b.size() >= 8 && (b.get(0) & 0xFF) == 0x89 && b.get(1) == 'P' && b.get(2) == 'N' && b.get(3) == 'G' && b.get(4) == 0x0D && b.get(5) == 0x0A
        && b.get(6) == 0x1A && b.get(7) == 0x0A;
  }
}
