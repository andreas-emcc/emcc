package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.plugins.fmv.out.geo.WebMercator;
import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.PluginLog;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.document.Documents;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.http.OutboundHttp;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.worker.WorkerRef;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * {@code fmv}'s WMS tiles and their cache (brief section 10.5 point 17, section 11 function 32 and
 * section 13 functions 46 to 50; ADR-0058 point 4, ADR-0059 point 8), the output worker's helper. A
 * tile a link wants is looked up in the plugin cache first; one that is not kept is fetched through
 * the SDK's outbound HTTP from the admin's server, at most the setting's requests at a time (function
 * 46) and {@link #MAX_PER_SECOND} a second (O7). A kept tile of another server, layer or format is
 * used, and fetched again when it can be (owner, 2026-11-17).
 *
 * <p><b>The plugin cache</b> (SDK 1.13.0, CR-0062; function 50): the tiles of one block of {@link
 * WmsGrid#BLOCK} × {@link WmsGrid#BLOCK} grid tiles share one cache entry under the block's key
 * ({@link WmsGrid#blockKey}), packed as {@link #encode} writes it, at most {@link
 * PluginCache#MAX_ENTRY_BYTES}. The cache's size is the setting's ({@link
 * WmsSettings#cacheMegabytes}), given to ECore with {@code limit}; ECore removes the least recently
 * used blocks past it, and {@code fmv} removes nothing for the size. Every look-up reads its block
 * from the cache (owner, in PCA-fmv's session, 2026-12-08), so each use counts in ECore's order; a
 * block's content stays in memory only for its next write, so a block filled tile by tile is not read
 * again for each. A block over the entry limit drops its own least recently used tiles; a tile too
 * large for an empty block is not kept and is counted. Reads and writes of one block go one at a time.
 *
 * <p><b>The move</b> (function 50): the tiles' documents of M11's F2 and before, named by the index
 * document {@link #OLD_INDEX_KEY}, are deleted at the first start, then the index; nothing is copied.
 * Without the plugin cache (an ECore before the CDA's part) tiles are fetched and drawn, not kept.
 * Pure worker code: it never blocks, and every answer comes back as a message.
 *
 * @param <M> the worker's message type
 */
public final class WmsCache<M extends Message> {

  /**
   * The largest tile fetched: 1 MiB, so that a large PNG tile of 512 pixels is drawn (owner,
   * 2026-11-24, in PCA-fmv's session; section 10.5 point 17 said 512 KiB).
   */
  public static final int MAX_TILE_BYTES = 1024 * 1024;

  /** The largest block entry: the plugin cache's. */
  public static final int MAX_BLOCK_BYTES = PluginCache.MAX_ENTRY_BYTES;

  /** Requests a second (O7). */
  public static final int MAX_PER_SECOND = 20;

  /** Each request's timeout. */
  public static final Duration TIMEOUT = Duration.ofSeconds(10);

  /** The index document of the tiles' documents before the plugin cache (M9 to M11's F2): deleted by the move. */
  public static final String OLD_INDEX_KEY = "wms-cache-index";

  /** The cache's usage is asked at most this often (function 50), and after a change of its size. */
  public static final Duration USAGE_EVERY = Duration.ofMinutes(1);

  /** The blocks whose content stays in memory between writes (at most 4 MiB each), the least recently used freed first. */
  public static final int HELD_BLOCKS = 16;

  /** The block entry's format: its first four bytes. */
  static final int MAGIC = 0x464D5642; // "FMVB"

  /** The block entry's version; the documents' blocks of M10 and M11's F2 were 2. */
  static final int VERSION = 3;

  /** Why no tile is kept: the ECore gives no plugin cache (function 50). */
  public static final String NO_CACHE = "no plugin cache in this ECore";

  /** Why no tile is kept: the cache refused a put at the drive's reserve (function 50, APQ A). */
  public static final String DRIVE_RESERVE = "the drive is nearly full";

  /** Which call an answer belongs to. */
  public enum Op {
    /** A block read from the cache. */
    GET,
    /** A block written to the cache. */
    PUT,
    /** The cache's size given. */
    LIMIT,
    /** The cache's usage asked. */
    USAGE,
    /** The move: the old index read. */
    OLD_INDEX,
    /** The move: an old tile document deleted. */
    OLD_DELETE,
    /** The move: the old index deleted. */
    OLD_INDEX_DELETE
  }

  /** Wraps the answers as the worker's messages. */
  public interface Wrap<M> {
    M cache(Op op, String key, CacheResult result);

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

  /**
   * A kept tile as its block holds it: its place, when it was fetched, the server, layer, format,
   * source and licence it came from, and its image.
   */
  public record Kept(int column, int row, long fetched, String url, String layer, String format, String source, String licence, Bytes image) {
    /** Its bytes in the block entry. */
    public int bytes() {
      return 4 + 4 + 8 + text(url) + text(layer) + text(format) + text(source) + text(licence) + 4 + image.size();
    }

    public String server() {
      return url + " " + layer + " " + format;
    }

    private static int text(String s) {
      return 4 + s.getBytes(StandardCharsets.UTF_8).length;
    }
  }

  /** One block entry and what waits on it. */
  private static final class Block {
    final String key;
    /** Its tiles by place, the least recently used first, while something needs them; null when not known. */
    @Nullable LinkedHashMap<Long, Kept> content;
    /** The content before the write under way, restored when the cache refuses it. */
    @Nullable LinkedHashMap<Long, Kept> before;
    /** Tiles to add at the next write, by place. */
    final Map<Long, Kept> adds = new LinkedHashMap<>();
    /** The wants' tile keys waiting for the block's read. */
    final Set<String> lookups = new LinkedHashSet<>();
    /** A read or a write is under way. */
    boolean busy;
    /** Its grid, for its header: from its entry or its first tile added (in EPSG:3857 its level's, M11). */
    @Nullable WmsGrid grid;
    /** The tiles the write under way adds. */
    int adding;

    Block(String key) {
      this.key = key;
    }
  }

  private enum MoveState {
    NOT_ASKED,
    DELETING,
    DONE
  }

  private final Documents documents;
  private final @Nullable PluginCache cache;
  private final OutboundHttp http;
  private final WorkerRef<M> self;
  private final Wrap<M> wrap;
  private final Supplier<Instant> now;
  private final PluginLog log;
  private final int maxBlockBytes;

  private WmsSettings settings = WmsSettings.OFF;
  private WmsGrid grid = WmsSettings.OFF.grid();
  private final Map<String, Block> blocks = new HashMap<>();
  /** The blocks whose content is kept in memory between writes, least recently used first. */
  private final LinkedHashMap<String, Block> held = new LinkedHashMap<>(32, 0.75f, true);
  private final Map<String, Want> wants = new HashMap<>();
  private final Deque<String> queue = new ArrayDeque<>();
  private final Deque<Instant> starts = new ArrayDeque<>();
  private int inFlight;
  private long fetched;
  private long fromCache;
  private long failed;
  private long keepFailed;
  private long tooLarge;
  private @Nullable String lastFailure;

  /** The limit given to the cache, or -1. */
  private long limitGiven = -1;
  private boolean usageAsked;
  private Instant usageAt = Instant.EPOCH;
  /** The cache's entries and bytes, as its last usage said. */
  private long usageBlocks;
  private long usageBytes;
  /** A put was refused at the drive's reserve, and none has succeeded since. */
  private boolean atReserve;

  private MoveState move = MoveState.NOT_ASKED;
  private int moveLeft;
  private int moved;
  private boolean moveFailed;

  /**
   * @param cache the plugin cache, or null when this ECore gives none: tiles are then fetched and not kept
   */
  public WmsCache(Documents documents, @Nullable PluginCache cache, OutboundHttp http, WorkerRef<M> self, Wrap<M> wrap, Supplier<Instant> now, PluginLog log) {
    this(documents, cache, http, self, wrap, now, log, MAX_BLOCK_BYTES);
  }

  /** With a smaller block limit, for the tests of a block that is full and of a tile too large to keep. */
  WmsCache(Documents documents, @Nullable PluginCache cache, OutboundHttp http, WorkerRef<M> self, Wrap<M> wrap, Supplier<Instant> now, PluginLog log,
      int maxBlockBytes) {
    this.documents = documents;
    this.cache = cache;
    this.http = http;
    this.self = self;
    this.wrap = wrap;
    this.now = now;
    this.log = log;
    this.maxBlockBytes = maxBlockBytes;
  }

  // ------------------------------------------------------------------- settings and wants

  /**
   * Takes the settings; the first call starts the move. A change of the source or the grid forgets
   * the wants (the views plan again); one of the requests at a time applies to the next request
   * (function 46), and one of the cache's size goes to the cache at once (function 50).
   */
  public void apply(WmsSettings next) {
    if (move == MoveState.NOT_ASKED) {
      move = MoveState.DELETING;
      documents.get(OLD_INDEX_KEY, self, r -> wrap.document(Op.OLD_INDEX, OLD_INDEX_KEY, r));
    }
    if (next.sameSource(settings)) {
      settings = next;
      giveLimit();
      pump(); // more at a time start now (function 46)
      return;
    }
    Reason r = reason;
    if (r != null) {
      log.info("WMS: the settings changed; \"{}\" (since {}) no longer applies", r.text(), r.sinceText());
      reason = null;
    }
    settings = next;
    grid = next.grid();
    wants.clear();
    queue.clear();
    lastFailure = null;
    giveLimit();
  }

  /** Gives the cache the setting's size when it has not had it: at the start and at once on a change (function 50). */
  private void giveLimit() {
    PluginCache c = cache;
    long bytes = settings.cacheBytes();
    if (c == null || bytes == limitGiven) {
      return;
    }
    limitGiven = bytes;
    c.limit(bytes, self, r -> wrap.cache(Op.LIMIT, "", r));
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
    return fetching() || usageBlocks > 0;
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
    if (cache == null) {
      notKept(w);
    } else {
      Block b = blocks.computeIfAbsent(blockKey(tile), Block::new);
      b.lookups.add(tile.key());
      process(b, out);
    }
    pump();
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

  private void notKept(Want w) {
    if (fetching()) {
      w.state = State.QUEUED;
      queue.add(w.tile.key());
    } else {
      wants.remove(w.tile.key());
    }
  }

  // ------------------------------------------------------------------- answers

  /** Takes a plugin cache answer. */
  public List<Outcome> onCache(Op op, String key, CacheResult result) {
    List<Outcome> out = new ArrayList<>();
    switch (op) {
      case GET -> onRead(key, result, out);
      case PUT -> onWritten(key, result, out);
      case LIMIT, USAGE -> onUsage(op, result);
      default -> { }
    }
    pump();
    return out;
  }

  /** Takes a document answer: the move's. */
  public void onDocument(Op op, String key, DocumentResult result) {
    switch (op) {
      case OLD_INDEX -> onOldIndex(result);
      case OLD_DELETE -> onOldDeleted(key, result);
      case OLD_INDEX_DELETE -> onOldIndexDeleted(result);
      default -> { }
    }
  }

  private void onRead(String key, CacheResult result, List<Outcome> out) {
    Block b = blocks.get(key);
    if (b == null || !b.busy) {
      return;
    }
    b.busy = false;
    switch (result) {
      case CacheResult.Found f -> {
        LinkedHashMap<Long, Kept> content = new LinkedHashMap<>();
        WmsGrid g = decode(key, f.data(), content);
        if (g == null) {
          log.warn("WMS: the block {} in the cache cannot be read; its tiles are fetched again", key);
        } else if (b.grid == null) {
          b.grid = g;
        }
        b.content = content;
      }
      case CacheResult.Missing m -> b.content = new LinkedHashMap<>(); // never kept, removed for the size, or lost: fetched (function 50)
      case CacheResult.Failed f -> {
        readFailed(b, f.reason() + " (" + f.message() + ")", out);
        return;
      }
      default -> {
        readFailed(b, "an unexpected answer", out);
        return;
      }
    }
    answer(b, out);
    process(b, out);
  }

  /**
   * A block that could not be read: its wanted tiles are fetched, and the tiles to add are not kept
   * (counted), since writing the block without its content would lose its other tiles. It is read
   * again when next needed.
   */
  private void readFailed(Block b, String reason, List<Outcome> out) {
    log.warn("WMS: the block {} could not be read: {}", b.key, reason);
    for (String key : b.lookups) {
      Want w = wants.get(key);
      if (w != null && w.state == State.GETTING && blockKey(w.tile).equals(b.key)) {
        notKept(w);
      }
    }
    b.lookups.clear();
    keepFailed += b.adds.size();
    b.adds.clear();
    b.content = null;
    process(b, out);
  }

  private void onWritten(String key, CacheResult result, List<Outcome> out) {
    Block b = blocks.get(key);
    if (b == null || !b.busy) {
      return;
    }
    b.busy = false;
    switch (result) {
      case CacheResult.Written w -> {
        if (atReserve) {
          atReserve = false;
          log.info("WMS: the plugin cache keeps tiles again");
        }
      }
      case CacheResult.Failed f when f.reason() == CacheResult.Reason.DRIVE_RESERVE -> {
        if (!atReserve) {
          atReserve = true; // the tile is drawn; nothing more is kept until a put succeeds (function 50, APQ A)
          log.warn("WMS: not keeping tiles: {}", f.message());
        }
        b.content = b.before; // a refused put changes nothing
      }
      case CacheResult.Failed f when f.reason() == CacheResult.Reason.TOO_LARGE -> {
        tooLarge += b.adding;
        log.warn("WMS: the block {} is larger than the cache's size: {}", key, f.message());
        b.content = b.before;
      }
      case CacheResult.Failed f -> {
        keepFailed += b.adding;
        log.warn("WMS: the block {} could not be kept: {}", key, f.message());
        b.content = null; // what is kept is not known now: read again before the next write
      }
      default -> b.content = null;
    }
    b.before = null;
    b.adding = 0;
    process(b, out);
  }

  private void onUsage(Op op, CacheResult result) {
    if (op == Op.USAGE) {
      usageAsked = false;
    }
    switch (result) {
      case CacheResult.Usage u -> {
        usageBlocks = u.entries();
        usageBytes = u.bytes();
        if (u.driveReserve() && !atReserve) { // ECore's last put was refused at the reserve, e.g. before a restart: said before a put of ours
          atReserve = true;
          log.warn("WMS: not keeping tiles: the plugin cache's last put was refused at the drive's reserve");
        }
      }
      case CacheResult.Failed f -> log.warn("WMS: the plugin cache's {} failed: {}", op == Op.LIMIT ? "size" : "usage", f.message());
      default -> { }
    }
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

  /** Starts queued fetches while there is room, and asks the cache's usage when it is due. */
  public void tick() {
    pump();
    PluginCache c = cache;
    Instant t = now.get();
    if (c != null && !usageAsked && Duration.between(usageAt, t).compareTo(USAGE_EVERY) >= 0) {
      usageAsked = true;
      usageAt = t;
      c.usage(self, r -> wrap.cache(Op.USAGE, "", r));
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
    while (inFlight < settings.requestsAtOnce() && starts.size() < MAX_PER_SECOND && !queue.isEmpty()) {
      String key = queue.poll();
      Want w = wants.get(key);
      if (w == null || w.state != State.QUEUED) {
        continue;
      }
      HttpCall call = HttpCall.get(w.tile.grid().getMap(url, layer, settings.format(), w.tile)).header("User-Agent", "emcc-fmv").header("Accept", settings.format())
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
   * Moves a block on: reads it for its look-ups (every look-up is a read, a use in ECore's order) or
   * for the tiles to add when its content is not known, answers the look-ups, and writes the tiles to
   * add. One read or write at a time; the answer moves it on again.
   */
  private void process(Block b, List<Outcome> out) {
    PluginCache c = cache;
    if (b.busy || c == null) {
      return;
    }
    if (!b.lookups.isEmpty() || (!b.adds.isEmpty() && b.content == null)) {
      b.busy = true;
      c.get(b.key, self, r -> wrap.cache(Op.GET, b.key, r));
      return;
    }
    if (!b.adds.isEmpty() && write(b, c)) {
      return;
    }
    hold(b);
  }

  /**
   * Keeps a block's content for its next tile, at most {@link #HELD_BLOCKS} of them, an empty one too
   * (a block read as missing, whose fetched tile comes next); a block whose content is not known and
   * that has nothing to do is forgotten.
   */
  private void hold(Block b) {
    if (b.content == null) {
      held.remove(b.key);
      blocks.remove(b.key);
      return;
    }
    held.put(b.key, b);
    if (held.size() > HELD_BLOCKS) {
      Iterator<Block> it = held.values().iterator();
      Block eldest = it.next();
      it.remove();
      if (!eldest.busy && eldest.lookups.isEmpty() && eldest.adds.isEmpty()) {
        blocks.remove(eldest.key);
      }
    }
  }

  /** Answers the look-ups waiting for a block's read; a tile found counts as used in the block's own order. */
  private void answer(Block b, List<Outcome> out) {
    LinkedHashMap<Long, Kept> content = Objects.requireNonNull(b.content);
    for (String key : b.lookups) {
      Want w = wants.get(key);
      if (w == null || w.state != State.GETTING || !blockKey(w.tile).equals(b.key)) {
        continue; // a want of another grid with the same tile key: its own block answers it
      }
      long place = place(w.tile.column(), w.tile.row());
      Kept k = content.remove(place);
      if (k == null) {
        notKept(w);
        continue;
      }
      content.put(place, k); // used now: the block's most recently used tile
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
   * Writes a block whole: its tiles and the tiles to add, its own least recently used ones dropped
   * while it is over the entry limit. Whether a write was sent.
   */
  private boolean write(Block b, PluginCache c) {
    LinkedHashMap<Long, Kept> content = Objects.requireNonNull(b.content);
    LinkedHashMap<Long, Kept> next = new LinkedHashMap<>(content);
    Set<Long> adding = new HashSet<>();
    for (var e : b.adds.entrySet()) {
      next.remove(e.getKey());
      next.put(e.getKey(), e.getValue()); // the newest last
      adding.add(e.getKey());
    }
    b.adds.clear();
    long size = HEADER_BYTES;
    for (Kept k : next.values()) {
      size += k.bytes();
    }
    Iterator<Map.Entry<Long, Kept>> it = next.entrySet().iterator();
    while (size > maxBlockBytes && next.size() > 1 && it.hasNext()) { // the block's own least recently used tiles go until it fits
      Map.Entry<Long, Kept> e = it.next();
      size -= e.getValue().bytes();
      adding.remove(e.getKey());
      it.remove();
    }
    WmsGrid g = b.grid;
    if (next.isEmpty() || g == null) { // a grid is known for every block with tiles: read or added
      return false;
    }
    b.before = content;
    b.content = next;
    b.adding = adding.size();
    b.busy = true;
    c.put(b.key, encode(g, next.values()), self, r -> wrap.cache(Op.PUT, b.key, r));
    return true;
  }

  /** A fetched tile is kept in its block (with the plugin cache), or counted when it is too large for an empty block. */
  private void keep(WmsGrid.Tile tile, Bytes image, List<Outcome> out) {
    if (cache == null) {
      return; // fetched and drawn, not kept (function 50): the WMS line says why
    }
    Kept k = new Kept(tile.column(), tile.row(), now.get().toEpochMilli(), Objects.requireNonNullElse(settings.url(), ""),
        Objects.requireNonNullElse(settings.layer(), ""), settings.format(), Objects.requireNonNullElse(settings.source(), ""), // may be empty (M10's F2)
        Objects.requireNonNullElse(settings.licence(), ""), image);
    if (HEADER_BYTES + k.bytes() > maxBlockBytes) {
      tooLarge++;
      log.warn("WMS: the tile {} is too large to keep ({} bytes)", tile.key(), image.size());
      return;
    }
    Block b = blocks.computeIfAbsent(blockKey(tile), Block::new);
    b.grid = tile.grid();
    b.adds.put(place(tile.column(), tile.row()), k);
    process(b, out);
  }

  private static String blockKey(WmsGrid.Tile tile) {
    return tile.grid().blockKey(tile.column(), tile.row()); // the tile's own grid: in EPSG:3857 its round's level
  }

  private static long place(int column, int row) {
    return ((long) column << 32) | (row & 0xFFFF_FFFFL);
  }

  // ------------------------------------------------------------------- the move (function 50)

  private void onOldIndex(DocumentResult result) {
    switch (result) {
      case DocumentResult.Found f -> {
        List<String> keys = oldKeys(f.value());
        moveLeft = keys.size();
        if (keys.isEmpty()) {
          documents.delete(OLD_INDEX_KEY, self, r -> wrap.document(Op.OLD_INDEX_DELETE, OLD_INDEX_KEY, r));
          return;
        }
        for (String key : keys) {
          documents.delete(key, self, r -> wrap.document(Op.OLD_DELETE, key, r));
        }
      }
      case DocumentResult.Failed f -> {
        move = MoveState.DONE;
        log.warn("WMS: the old tile cache's index could not be read: {}; tried again at the next start", f.reason());
      }
      default -> move = MoveState.DONE; // nothing to move
    }
  }

  private void onOldDeleted(String key, DocumentResult result) {
    if (result instanceof DocumentResult.Failed f) {
      moveFailed = true;
      log.warn("WMS: the old tile document {} could not be removed: {}", key, f.reason());
    } else {
      moved++;
    }
    if (--moveLeft > 0) {
      return;
    }
    if (moveFailed) { // the index stays, so that the next start removes what is left
      move = MoveState.DONE;
      log.warn("WMS: {} old tile documents removed, some not; the rest at the next start", moved);
      return;
    }
    documents.delete(OLD_INDEX_KEY, self, r -> wrap.document(Op.OLD_INDEX_DELETE, OLD_INDEX_KEY, r));
  }

  private void onOldIndexDeleted(DocumentResult result) {
    move = MoveState.DONE;
    if (result instanceof DocumentResult.Failed f) {
      log.warn("WMS: the old tile cache's index could not be removed: {}", f.reason());
      return;
    }
    log.info("WMS: the tiles now go into the plugin cache; the {} old tile documents are removed, and their tiles are fetched again as they are used", moved);
  }

  /**
   * The documents an old index names: the block documents of M10 and M11's F2 ({@code blocks}), or
   * 1.9.0's one-tile documents ({@code tiles}, each {@code [key, size]}), those under {@link
   * WmsGrid#PREFIX} with a sound key. A block document the index does not name stays (function 50).
   */
  static List<String> oldKeys(JsonObject index) {
    Set<String> keys = new LinkedHashSet<>();
    if (index.get("blocks") instanceof JsonArray a) {
      for (JsonValue v : a.values()) {
        oldKey(v, keys);
      }
    }
    if (index.get("tiles") instanceof JsonArray a) {
      for (JsonValue v : a.values()) {
        if (v instanceof JsonArray t && t.size() == 2) {
          oldKey(t.get(0), keys);
        }
      }
    }
    return List.copyOf(keys);
  }

  private static void oldKey(JsonValue v, Set<String> keys) {
    if (v instanceof JsonString s && s.value().startsWith(WmsGrid.PREFIX) && s.value().length() <= 128 && Documents.KEY_PATTERN.matcher(s.value()).matches()) {
      keys.add(s.value());
    }
  }

  // ------------------------------------------------------------------- the status

  /** The blocks in the plugin cache, as its last usage said. */
  public long keptBlocks() {
    return usageBlocks;
  }

  /** The plugin cache's bytes, as its last usage said. */
  public long keptBytes() {
    return usageBytes;
  }

  /** Why fetched tiles are not kept now (function 50), or null. */
  public @Nullable String notKeeping() {
    return cache == null ? NO_CACHE : atReserve ? DRIVE_RESERVE : null;
  }

  /**
   * The tile count (function 50): {@code <size> MB of <limit> kept (<n> blocks)}, then {@code ; not
   * keeping tiles (<why>)} at the drive's reserve or without the plugin cache, as the web part shows it.
   */
  public String keptText() {
    String why = notKeeping();
    return String.format(Locale.ROOT, "%.1f", usageBytes / 1_048_576.0) + " MB of " + limitText(settings.cacheMegabytes()) + " kept (" + usageBlocks
        + (usageBlocks == 1 ? " block)" : " blocks)") + (why == null ? "" : "; not keeping tiles (" + why + ")");
  }

  /**
   * A size in MB as the cache size's field shows it (function 48): in GB when it is at least 1 024 MB
   * and two decimals of GB give it back exactly ({@code 2 GB}, {@code 1.5 GB}), else in MB ({@code 1500 MB}).
   */
  public static String limitText(long megabytes) {
    if (megabytes >= 1024) {
      BigDecimal gb = BigDecimal.valueOf(megabytes).divide(BigDecimal.valueOf(1024), 2, RoundingMode.HALF_UP);
      if (gb.multiply(BigDecimal.valueOf(1024)).compareTo(BigDecimal.valueOf(megabytes)) == 0) {
        return gb.stripTrailingZeros().toPlainString() + " GB";
      }
    }
    return megabytes + " MB";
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

  // ------------------------------------------------------------------- the block entry

  /** A block entry's header: the format, the version, the grid and the tile count. */
  static final int HEADER_BYTES = 4 + 4 + 4 + 4 + 8 + 4 + 4;

  /**
   * A block as its cache entry holds it (function 50, packed: owner, in PCA-fmv's session,
   * 2026-12-08), all numbers big-endian, each text as its UTF-8 bytes' count and the bytes:
   * {@link #MAGIC}, {@link #VERSION}, the CRS's code, the tile pixels, the metres per pixel, the
   * Web Mercator level (-1 when none), the tile count; then each tile, the least recently used first:
   * column, row, when fetched (ms since 1970), url, layer, format, source, licence, the image's
   * bytes' count and the image.
   */
  public static Bytes encode(WmsGrid g, Iterable<Kept> tiles) {
    int size = HEADER_BYTES;
    int n = 0;
    for (Kept k : tiles) {
      size += k.bytes();
      n++;
    }
    ByteBuffer b = ByteBuffer.allocate(size);
    b.putInt(MAGIC).putInt(VERSION).putInt(g.crs().code()).putInt(g.tilePixels()).putDouble(g.metresPerPixel()).putInt(g.webMercator() ? g.level() : -1).putInt(n);
    for (Kept k : tiles) {
      b.putInt(k.column()).putInt(k.row()).putLong(k.fetched());
      for (String s : List.of(k.url(), k.layer(), k.format(), k.source(), k.licence())) {
        byte[] t = s.getBytes(StandardCharsets.UTF_8);
        b.putInt(t.length).put(t);
      }
      b.putInt(k.image().size()).put(k.image().toArray());
    }
    return Bytes.of(b.array());
  }

  /**
   * A block entry's tiles by place, in its order, those of its own grid and block that are sound
   * images; its grid, or null when the entry cannot be read (then no tile is taken).
   */
  public static @Nullable WmsGrid decode(String key, Bytes data, Map<Long, Kept> content) {
    ByteBuffer b = ByteBuffer.wrap(data.toArray());
    try {
      if (b.getInt() != MAGIC || b.getInt() != VERSION) {
        return null;
      }
      int code = b.getInt();
      int pixels = b.getInt();
      double mpp = b.getDouble();
      int level = b.getInt();
      int n = b.getInt();
      ImagerySet.Crs crs = null;
      for (ImagerySet.Crs c : ImagerySet.Crs.values()) {
        if (c.code() == code) {
          crs = c;
        }
      }
      WmsGrid grid;
      if (crs == ImagerySet.Crs.EPSG_3857 && level >= WebMercator.MIN_LEVEL && level <= WebMercator.MAX_LEVEL && pixels > 0) {
        grid = new WmsGrid(crs, pixels, 0, level);
      } else if (crs != null && crs != ImagerySet.Crs.EPSG_3857 && pixels > 0 && mpp > 0) {
        grid = new WmsGrid(crs, pixels, mpp);
      } else {
        return null;
      }
      Map<Long, Kept> tiles = new LinkedHashMap<>();
      for (int i = 0; i < n; i++) {
        int column = b.getInt();
        int row = b.getInt();
        long fetchedAt = b.getLong();
        String[] t = new String[5];
        for (int j = 0; j < t.length; j++) {
          t[j] = new String(bytes(b, MAX_TEXT_BYTES), StandardCharsets.UTF_8);
        }
        Bytes image = Bytes.of(bytes(b, MAX_TILE_BYTES));
        if (column >= 0 && row >= 0 && grid.blockKey(column, row).equals(key) && isImage(image)) {
          tiles.put(place(column, row), new Kept(column, row, fetchedAt, t[0], t[1], t[2], t[3], t[4], image));
        }
      }
      content.putAll(tiles);
      return grid;
    } catch (BufferUnderflowException | IllegalArgumentException e) {
      return null;
    }
  }

  /** The longest text a block entry holds for a tile (an address, a source or a licence). */
  private static final int MAX_TEXT_BYTES = 64 * 1024;

  private static byte[] bytes(ByteBuffer b, int max) {
    int n = b.getInt();
    if (n < 0 || n > max || n > b.remaining()) {
      throw new IllegalArgumentException("a length of " + n);
    }
    byte[] t = new byte[n];
    b.get(t);
    return t;
  }

  private static String server(WmsSettings s) {
    return s.url() + " " + s.layer() + " " + s.format();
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
