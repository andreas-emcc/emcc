package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.http.ResponseHandle;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.timer.Timers;
import dev.emcc.sdk.worker.WorkerRef;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The WMS as the third height source (the brief's function 14, ADR-0070 points 1 to 6): the capabilities,
 * the tiles fetched as BIL32 and kept in the plugin cache, the back-off of a failing server and the
 * Monitor's line. It is a plain object owned by the {@code heights} worker, which hands it the answers
 * of its HTTP and cache calls ({@link WmsOp}) and the timers it set; it never blocks and starts no
 * thread. The host comes from the settings' {@code wms.url} only (ADR-0030).
 *
 * <p><b>A tile</b> is asked for with {@link #want}: from the plugin cache when a kept tile of this host,
 * layer and data settings is there, else from the server when fetching is on, the server is not failing and
 * the tile lies in the layer's bounds, else not at all. {@link Sink#tile} says which, once, and
 * {@link Sink#changed} says that the state the planning reads or the status shows has changed.
 */
final class WmsSource {

  /** Who is told what the source learns. */
  interface Sink {
    /** A tile that was asked for is ready ({@code raster}), or cannot be had ({@code null}). */
    void tile(WmsGrid.Tile tile, GeoTiffResult.@Nullable Raster raster);

    /** The capabilities, the failing state or the kept count changed. */
    void changed();

    /**
     * A tile that was asked for is not kept and is now queued to be fetched: whoever does not wait for a fetch (a service call, function 15)
     * need not wait for it any longer. It is then answered by {@link #tile} when it has come.
     */
    default void fetching(WmsGrid.Tile tile) {}
  }

  /** Where the WMS covers, for the planning: the layer and CRS the capabilities (or the kept entry) gave. */
  record Info(String host, String layer, WmsGrid.Crs crs, double[] bounds, double[] geo, List<Integer> levels, boolean fetching) {}

  /** Most requests started in one second (function 14). */
  static final int STARTS_PER_SECOND = 10;
  private static final Duration CAPABILITIES_EVERY = Duration.ofHours(1);
  private static final Duration USAGE_AFTER = Duration.ofSeconds(1);
  private static final Duration FIRST_RETRY = Duration.ofMinutes(1);
  private static final Duration LAST_RETRY = Duration.ofMinutes(15);
  /** How many cache reads may be outstanding: ECore limits a plugin's outstanding asks. */
  private static final int MAX_CACHE_READS = 32;
  private static final int MAX_BODY = 1024 * 1024;
  private static final String LAYER_KEY = WmsGrid.PREFIX + "layer";

  private final PluginContext plugin;
  private final PluginCache cache;
  private final WorkerRef<HeightsMsg> self;
  private final Sink sink;
  private final Supplier<Instant> now;

  private WmsSettings settings;
  private long epoch;

  // the capabilities
  private WmsCapabilities.@Nullable Choice choice;
  private @Nullable String capabilitiesReason;
  private @Nullable Instant capabilitiesAt;
  private WmsCapabilities.@Nullable Parsed lastParsed;
  private @Nullable String lastParsedUrl;
  private final List<ResponseHandle> askers = new ArrayList<>();
  private boolean capabilitiesInFlight;
  private int capabilitiesFailures;
  private WmsKept.@Nullable Layer keptLayer;

  // the tiles
  private enum Stage {
    CACHE,
    QUEUED,
    FETCHING
  }

  private final Map<WmsGrid.Tile, Stage> tiles = new HashMap<>();
  private final Deque<WmsGrid.Tile> cacheQueue = new ArrayDeque<>();
  private final Deque<WmsGrid.Tile> fetchQueue = new ArrayDeque<>();
  private final Deque<Instant> starts = new ArrayDeque<>();
  private int cacheReads;
  private int fetching;
  private final Map<WmsOp.Kind, Boolean> timers = new HashMap<>();

  // the server's health
  private @Nullable String failure;
  private @Nullable Instant failingSince;
  private @Nullable Instant nextTry;
  private int failures;
  private boolean checkByteOrder;
  private long fetched;
  private long outOfRange;

  // the cache
  private long cachedTiles;
  private long cachedBytes;
  private boolean keptLayerEntry;
  private @Nullable String notKeeping;

  WmsSource(PluginContext plugin, WorkerRef<HeightsMsg> self, Sink sink, Supplier<Instant> now) {
    this.plugin = plugin;
    this.self = self;
    this.sink = sink;
    this.now = now;
    this.cache = plugin.cache();
    this.settings = WmsSettings.read(plugin.settings());
  }

  // ---------------------------------------------------------------- settings and start

  /** At start: the cache's size, the layer kept last time and the capabilities. */
  void start() {
    settings = WmsSettings.read(plugin.settings());
    epoch++;
    cache.limit(settings.cacheMegabytes() * 1_048_576L, self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.LIMIT, epoch), r));
    cache.get(LAYER_KEY, self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.LAYER_GET, epoch), r));
    askUsage();
    refreshCapabilities();
  }

  /** The settings changed (ADR-0031): a changed server asks the capabilities again; the kept tiles stay. */
  void apply(WmsSettings next) {
    WmsSettings before = settings;
    settings = next;
    if (next.cacheMegabytes() != before.cacheMegabytes()) {
      cache.limit(next.cacheMegabytes() * 1_048_576L, self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.LIMIT, epoch), r));
    }
    if (!next.sameServerAs(before) || !next.sameDataAs(before) || next.enabled() != before.enabled()) {
      epoch++;
      choice = null;
      capabilitiesReason = null;
      lastParsed = null;
      failure = null;
      failingSince = null;
      nextTry = null;
      failures = 0;
      checkByteOrder = false;
      // every tile that was asked for is given up: what is in flight, queued or being read from the cache belongs to the old settings, and its
      // answer, which comes back with an older epoch, is ignored; whoever still wants a tile asks again under the new ones
      List<WmsGrid.Tile> given = new ArrayList<>(tiles.keySet());
      tiles.clear();
      cacheQueue.clear();
      fetchQueue.clear();
      // the calls still under way are the old settings' (ECore's own limit of calls at once still holds); the new ones are counted afresh
      fetching = 0;
      for (WmsGrid.Tile t : given) {
        sink.tile(t, null);
      }
      refreshCapabilities();
    }
    sink.changed();
  }

  // ---------------------------------------------------------------- what the planning reads

  /** Where the WMS covers and at which spacings, or {@code null} when no layer is known to be usable (function 14, "Offline"). */
  @Nullable Info info() {
    WmsCapabilities.Choice c = choice;
    if (c instanceof WmsCapabilities.Chosen chosen) {
      return new Info(settings.host(), chosen.layer().name(), chosen.crs(), chosen.bounds(), chosen.geo(), settings.levels(), canFetch());
    }
    WmsKept.Layer k = keptLayer;
    if (c == null && k != null && k.host().equals(settings.host()) && k.layer().equals(settings.layer()) && settings.crsCodes().contains(k.crs().code)) {
      // the capabilities have not been read (the server is away, or fetching is off): the layer the cache kept
      return new Info(k.host(), k.layer(), k.crs(), k.bounds(), k.geo(), settings.levels(), false);
    }
    return null;
  }

  /** Whether tiles are fetched now: on, a usable layer, and the server not failing. */
  boolean canFetch() {
    return settings.enabled() && choice instanceof WmsCapabilities.Chosen && (nextTry == null || !now.get().isBefore(nextTry));
  }

  /** Whether a tile is queued or on its way from the server. */
  boolean beingFetched(WmsGrid.Tile tile) {
    Stage stage = tiles.get(tile);
    return stage == Stage.QUEUED || stage == Stage.FETCHING;
  }

  /**
   * Whether the WMS is on and its capabilities have not been read yet, so that tiles may be fetched once they have: a
   * {@code terrain.heights} answer is then incomplete (function 15).
   */
  boolean capabilitiesPending() {
    return settings.enabled() && settings.configured() && choice == null && capabilitiesReason == null;
  }

  /** Whether the WMS is on, for the answer's "partly without WMS heights". */
  boolean enabled() {
    return settings.enabled() && settings.configured();
  }

  WmsSettings settings() {
    return settings;
  }

  // ---------------------------------------------------------------- tiles

  /** Asks for a tile; {@link Sink#tile} answers once. A tile already asked for is not asked again. */
  void want(WmsGrid.Tile tile) {
    if (tiles.containsKey(tile)) {
      return;
    }
    tiles.put(tile, Stage.CACHE);
    cacheQueue.add(tile);
    pumpCache();
  }

  private void pumpCache() {
    while (cacheReads < MAX_CACHE_READS && !cacheQueue.isEmpty()) {
      WmsGrid.Tile tile = cacheQueue.poll();
      cacheReads++;
      long made = epoch;
      cache.get(tile.key(), self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.TILE_GET, tile, made), r));
    }
  }

  private void toFetch(WmsGrid.Tile tile) {
    if (!canFetch()) {
      tiles.remove(tile);
      sink.tile(tile, null);
      return;
    }
    tiles.put(tile, Stage.QUEUED);
    fetchQueue.add(tile);
    sink.fetching(tile);
    pumpFetch();
  }

  private void pumpFetch() {
    Instant t = now.get();
    while (!starts.isEmpty() && !starts.peekFirst().plusSeconds(1).isAfter(t)) {
      starts.pollFirst();
    }
    while (fetching < settings.requestsAtOnce() && !fetchQueue.isEmpty()) {
      if (starts.size() >= STARTS_PER_SECOND) {
        schedule(WmsOp.Kind.RATE_TICK, Duration.between(t, starts.peekFirst().plusSeconds(1)).plusMillis(1));
        return;
      }
      WmsGrid.Tile tile = fetchQueue.poll();
      start(tile, t);
    }
  }

  private void start(WmsGrid.Tile tile, Instant t) {
    starts.addLast(t);
    fetching++;
    tiles.put(tile, Stage.FETCHING);
    HttpCall call = HttpCall.get(tileUri(tile)).maxResponseBytes(MAX_BODY);
    if (!settings.token().isEmpty()) {
      call = call.credential(settings.token());
    }
    long made = epoch;
    plugin.http().send(call, Duration.ofSeconds(settings.timeoutSeconds()), self, r -> new HeightsMsg.WmsHttp(WmsOp.of(WmsOp.Kind.FETCH, tile, made), r));
  }

  /** The {@code GetMap} request of a tile: the host is {@code wms.url}'s, with a query of its own (ADR-0030). */
  URI tileUri(WmsGrid.Tile tile) {
    String v = settings.version();
    boolean v130 = v.equals(WmsSettings.V130);
    String query = "SERVICE=WMS&VERSION=" + v + "&REQUEST=GetMap&LAYERS=" + encode(settings.layer()) + "&STYLES=&FORMAT=" + WmsCapabilities.FORMAT
        + "&WIDTH=" + WmsGrid.POSTS + "&HEIGHT=" + WmsGrid.POSTS + "&" + (v130 ? "CRS=" : "SRS=") + tile.crs().code + "&BBOX=" + tile.bbox(v);
    return URI.create(settings.url() + "?" + query);
  }

  private URI capabilitiesUri() {
    return URI.create(settings.url() + "?SERVICE=WMS&VERSION=" + settings.version() + "&REQUEST=GetCapabilities");
  }

  private static String encode(String text) {
    StringBuilder out = new StringBuilder();
    for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
      char c = (char) (b & 0xFF);
      if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || "-._~:,/".indexOf(c) >= 0) {
        out.append(c);
      } else {
        out.append('%').append(String.format(Locale.ROOT, "%02X", b & 0xFF));
      }
    }
    return out.toString();
  }

  // ---------------------------------------------------------------- answers

  void onCache(WmsOp op, CacheResult result) {
    switch (op.kind()) {
      case TILE_GET -> tileRead(op, result);
      case TILE_PUT -> tileWritten(result);
      case LAYER_GET -> {
        if (result instanceof CacheResult.Found f) {
          keptLayer = WmsKept.decodeLayer(f.data());
          keptLayerEntry = true;
          sink.changed();
        }
      }
      case LAYER_PUT -> keptLayerEntry = true;
      case LIMIT, USAGE -> {
        if (result instanceof CacheResult.Usage u) {
          cachedTiles = Math.max(0, u.entries() - (keptLayerEntry ? 1 : 0));
          cachedBytes = u.bytes();
          if (op.kind() == WmsOp.Kind.USAGE) {
            notKeeping = u.driveReserve() ? "the drive is nearly full" : null;
          }
          sink.changed();
        }
      }
      default -> { }
    }
  }

  private void tileRead(WmsOp op, CacheResult result) {
    cacheReads--;
    WmsGrid.Tile tile = op.tile();
    if (tile != null && op.epoch() == epoch && tiles.get(tile) == Stage.CACHE) {
      GeoTiffResult.@Nullable Raster raster = null;
      if (result instanceof CacheResult.Found found) {
        raster = fromKept(tile, found.data());
      } else if (result instanceof CacheResult.Failed failed) {
        plugin.log().warn("the cache could not give the tile {}: {} ({})", tile.key(), failed.reason(), failed.message());
      }
      if (raster != null) {
        tiles.remove(tile);
        sink.tile(tile, raster);
      } else {
        toFetch(tile);
      }
    }
    pumpCache();
  }

  /** The tile of a kept entry, when it is of this host, layer and data settings and decodes. */
  private GeoTiffResult.@Nullable Raster fromKept(WmsGrid.Tile tile, Bytes data) {
    WmsKept.@Nullable Entry entry = WmsKept.decode(data);
    if (entry == null || !entry.matches(settings)) {
      return null;
    }
    BilTile.Result decoded = BilTile.decode(entry.body(), null, entry.bigEndian(), entry.noData());
    return decoded instanceof BilTile.Decoded d ? d.raster(tile) : null;
  }

  private void tileWritten(CacheResult result) {
    if (result instanceof CacheResult.Written) {
      notKeeping = null;
      scheduleUsage();
    } else if (result instanceof CacheResult.Failed failed) {
      if (failed.reason() == CacheResult.Reason.DRIVE_RESERVE) {
        notKeeping = "the drive is nearly full";
        sink.changed();
      } else {
        plugin.log().warn("a WMS tile was not kept: {} ({})", failed.reason(), failed.message());
      }
    }
  }

  void onHttp(WmsOp op, HttpResult result) {
    switch (op.kind()) {
      case CAPABILITIES -> capabilitiesAnswered(op, result);
      case FETCH -> fetchAnswered(op, result);
      default -> { }
    }
  }

  private void fetchAnswered(WmsOp op, HttpResult result) {
    if (op.epoch() == epoch) {
      fetching--;
    }
    WmsGrid.Tile tile = op.tile();
    if (tile == null) {
      return;
    }
    boolean current = op.epoch() == epoch && tiles.get(tile) == Stage.FETCHING;
    @Nullable String problem;
    GeoTiffResult.@Nullable Raster raster = null;
    switch (result) {
      case HttpResult.Response response -> {
        @Nullable String type = response.headers().first("Content-Type");
        BilTile.Result decoded = BilTile.decode(response.body(), type, settings.bigEndian(), settings.noData());
        if (response.status() != 200) {
          problem = "HTTP " + response.status() + (decoded instanceof BilTile.Failed f ? " (" + f.reason() + ")" : "");
        } else if (decoded instanceof BilTile.Failed f) {
          problem = f.reason();
        } else if (decoded instanceof BilTile.Decoded d) {
          problem = null;
          raster = d.raster(tile);
          outOfRange += d.outOfRange();
          if (d.checkByteOrder()) {
            checkByteOrder = true; // kept until the settings change: a good tile after a bad one does not say the order is right
          }
          if (current && !d.checkByteOrder()) {
            long made = epoch;
            cache.put(tile.key(), WmsKept.encode(settings, response.body()), self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.TILE_PUT, tile, made), r));
          }
        } else {
          problem = "an unknown answer";
        }
      }
      case HttpResult.Failed failed -> problem = failed.reason();
      case HttpResult.TimedOut timedOut -> problem = "no answer in " + settings.timeoutSeconds() + " s";
    }
    if (!current) {
      pumpFetch();
      return; // the settings changed while it was on its way: its tile is asked for again by whoever still wants it
    }
    tiles.remove(tile);
    if (problem == null) {
      fetched++;
      failures = 0;
      failure = null;
      failingSince = null;
      nextTry = null;
      sink.tile(tile, raster);
      sink.changed();
      pumpFetch();
      return;
    }
    failed(problem);
    sink.tile(tile, null);
    // while the server fails, what waits takes the next source (function 14)
    List<WmsGrid.Tile> waiting = new ArrayList<>(fetchQueue);
    fetchQueue.clear();
    for (WmsGrid.Tile t : waiting) {
      tiles.remove(t);
      sink.tile(t, null);
    }
    sink.changed();
  }

  /** Marks the server failing: tried again after 1 minute, then 2, 4 and 8, then every 15 minutes (the brief's G6). */
  private void failed(String reason) {
    Instant t = now.get();
    if (failingSince == null) {
      failingSince = t;
    }
    failure = reason;
    if (nextTry != null && t.isBefore(nextTry)) {
      return; // another request that was under way failed at the same time: one failure, one step of the back-off
    }
    failures++;
    nextTry = t.plus(backoff(failures));
    plugin.log().warn("the WMS {} fails: {}; tried again at {}", settings.host(), reason, nextTry.truncatedTo(ChronoUnit.SECONDS));
  }

  // ---------------------------------------------------------------- the capabilities

  /** Reads the capabilities when a server and a layer are set; hourly, and after a change. */
  void refreshCapabilities() {
    // off: no request is made (the setting says so); an admin's Get layers still asks, as it is an explicit act
    if (!settings.enabled() || !settings.configured() || capabilitiesInFlight) {
      sink.changed();
      return;
    }
    capabilitiesInFlight = true;
    sendCapabilities();
  }

  private void sendCapabilities() {
    long made = epoch;
    HttpCall call = HttpCall.get(capabilitiesUri()).maxResponseBytes(WmsCapabilities.MAX_BODY);
    if (!settings.token().isEmpty()) {
      call = call.credential(settings.token());
    }
    plugin.http().send(call, Duration.ofSeconds(settings.timeoutSeconds()), self, r -> new HeightsMsg.WmsHttp(WmsOp.of(WmsOp.Kind.CAPABILITIES, made), r));
  }

  /** An admin pressed Get layers: the saved server is asked, and the answer is the source's state. */
  void askCapabilities(ResponseHandle response) {
    if (settings.url().isEmpty()) {
      capabilitiesReason = "no server address is saved";
      response.respond(HttpReply.json(200, sourceJson()));
      return;
    }
    askers.add(response);
    if (!capabilitiesInFlight) {
      capabilitiesInFlight = true;
      sendCapabilities();
    }
  }

  private void capabilitiesAnswered(WmsOp op, HttpResult result) {
    capabilitiesInFlight = false;
    if (op.epoch() != epoch) {
      // the server's settings changed while it was on its way: ask the new one
      if (settings.configured() || !askers.isEmpty()) {
        refreshOrAsk();
      }
      return;
    }
    capabilitiesAt = now.get();
    capabilitiesReason = null;
    switch (result) {
      case HttpResult.Response response -> {
        if (response.status() != 200) {
          capabilitiesReason = "HTTP " + response.status();
          capabilitiesFailed();
        } else {
          try {
            WmsCapabilities.Parsed parsed = WmsCapabilities.parse(response.body(), settings.version(), settings.crsCodes());
            lastParsed = parsed;
            lastParsedUrl = settings.url();
            choice = WmsCapabilities.choose(parsed, settings);
            if (choice instanceof WmsCapabilities.Chosen chosen) {
              capabilitiesReason = null;
              capabilitiesFailures = 0;
              if (failure == null) {
                failingSince = null;
              }
              keep(chosen);
            } else if (choice instanceof WmsCapabilities.Unusable unusable) {
              capabilitiesReason = String.join(", ", unusable.problems());
              plugin.log().warn("the WMS {} cannot be used: {}", settings.host(), capabilitiesReason);
            }
          } catch (WmsCapabilities.Unreadable e) {
            capabilitiesReason = e.getMessage();
            capabilitiesFailed();
          }
        }
      }
      case HttpResult.Failed failed -> {
        capabilitiesReason = failed.reason();
        capabilitiesFailed();
      }
      case HttpResult.TimedOut timedOut -> {
        capabilitiesReason = "no answer in " + settings.timeoutSeconds() + " s";
        capabilitiesFailed();
      }
    }
    // read again in an hour; a failure is tried again after 1 minute, then 2, 4 and 8, then every 15 minutes, as a failing server's tiles are
    if (settings.configured()) {
      schedule(WmsOp.Kind.CAPABILITIES_TICK, capabilitiesReason != null && !(choice instanceof WmsCapabilities.Unusable) ? backoff(capabilitiesFailures) : CAPABILITIES_EVERY);
    }
    List<ResponseHandle> waiting = List.copyOf(askers);
    askers.clear();
    for (ResponseHandle asker : waiting) {
      asker.respond(HttpReply.json(200, sourceJson()));
    }
    sink.changed();
  }

  private static Duration backoff(int failures) {
    Duration wait = FIRST_RETRY.multipliedBy(1L << Math.min(Math.max(failures, 1) - 1, 10));
    return wait.compareTo(LAST_RETRY) > 0 ? LAST_RETRY : wait;
  }

  private void refreshOrAsk() {
    if (!askers.isEmpty()) {
      List<ResponseHandle> waiting = List.copyOf(askers);
      askers.clear();
      for (ResponseHandle h : waiting) {
        askCapabilities(h);
      }
    } else {
      refreshCapabilities();
    }
  }

  private void capabilitiesFailed() {
    capabilitiesFailures++;
    plugin.log().warn("the WMS {} capabilities cannot be read: {}", settings.host(), capabilitiesReason);
    if (settings.enabled()) {
      failedSince();
    }
  }

  private void failedSince() {
    if (failingSince == null) {
      failingSince = now.get();
    }
  }

  /** The layer the capabilities gave is kept, so that kept tiles serve with the server away (function 14). */
  private void keep(WmsCapabilities.Chosen chosen) {
    WmsKept.Layer layer = new WmsKept.Layer(settings.host(), chosen.layer().name(), chosen.crs(), chosen.bounds(), chosen.geo());
    keptLayer = layer;
    long made = epoch;
    cache.put(LAYER_KEY, WmsKept.encodeLayer(layer), self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.LAYER_PUT, made), r));
  }

  // ---------------------------------------------------------------- timers

  void onTimer(WmsOp op) {
    timers.remove(op.kind());
    switch (op.kind()) {
      case RATE_TICK -> pumpFetch();
      case USAGE_TICK -> askUsage();
      case CAPABILITIES_TICK -> refreshCapabilities();
      default -> { }
    }
  }

  /**
   * Sets a timer of one kind, never shorter than ECore's least ({@link Timers#MIN_PERIOD}): the rate limit's wait can be a millisecond or two
   * when the oldest start is about to leave the second, and a timer that is refused must never leave the kind marked as set, or the
   * pump would wait for a tick that never comes. The mark is made only once the timer is set; a refusal is logged, and the next answer
   * or request pumps again.
   */
  private void schedule(WmsOp.Kind kind, Duration delay) {
    if (timers.containsKey(kind)) {
      return;
    }
    Duration wait = delay.compareTo(Timers.MIN_PERIOD) < 0 ? Timers.MIN_PERIOD : delay;
    try {
      plugin.timers().once(wait, self, new HeightsMsg.WmsTimer(WmsOp.of(kind, epoch)));
      timers.put(kind, Boolean.TRUE);
    } catch (RuntimeException e) {
      plugin.log().warn("the WMS source could not set its {} timer: {}", kind, e.getMessage());
    }
  }

  private void scheduleUsage() {
    schedule(WmsOp.Kind.USAGE_TICK, USAGE_AFTER);
  }

  private void askUsage() {
    cache.usage(self, r -> new HeightsMsg.WmsCacheDone(WmsOp.of(WmsOp.Kind.USAGE, epoch), r));
  }

  // ---------------------------------------------------------------- status

  /** DEGRADED while the WMS is on and its server fails or its capabilities lack what is needed (G4). */
  PluginState state() {
    boolean failing = choice instanceof WmsCapabilities.Unusable || failure != null || (choice == null && capabilitiesReason != null);
    return enabled() && failing ? PluginState.DEGRADED : PluginState.OK;
  }

  /** The Monitor's line (function 17). */
  String line() {
    if (!settings.enabled()) {
      return "WMS heights: not fetching (off)" + kept();
    }
    if (!settings.configured()) {
      return "WMS heights: not fetching (no server or layer set)" + kept();
    }
    String host = settings.host();
    String why = null;
    if (choice instanceof WmsCapabilities.Unusable) {
      why = capabilitiesReason;
    } else if (failure != null) {
      why = failure;
    } else if (choice == null && capabilitiesReason != null) {
      why = capabilitiesReason;
    }
    if (why != null) {
      Instant since = failingSince != null ? failingSince : capabilitiesAt;
      return "WMS heights: not fetching from " + host + " (" + why + (since == null ? "" : ", since " + since.truncatedTo(ChronoUnit.SECONDS)) + ")" + skipped() + order();
    }
    if (choice == null) {
      return "WMS heights: reading the capabilities from " + host;
    }
    return "WMS heights: fetching from " + host + ", " + sizeText() + skipped() + order() + keptNote() + "; source " + given(settings.source()) + ", licence " + given(settings.licence());
  }

  private static String given(String text) {
    return text.isEmpty() ? "not given" : text;
  }

  private String kept() {
    return cachedTiles > 0 ? ", " + sizeText() : "";
  }

  private String keptNote() {
    return notKeeping == null ? "" : "; not keeping tiles (" + notKeeping + ")";
  }

  private String order() {
    return checkByteOrder ? "; check the byte order" : "";
  }

  private String skipped() {
    WmsCapabilities.Choice c = choice;
    List<String> notes = c instanceof WmsCapabilities.Chosen ch ? ch.notes() : c instanceof WmsCapabilities.Unusable u ? u.notes() : List.of();
    return notes.isEmpty() ? "" : "; " + String.join(", ", notes);
  }

  /** "12.3 MB of 512 MB kept (41 tiles)". */
  private String sizeText() {
    return String.format(Locale.ROOT, "%.1f MB of %d MB kept (%d %s)", cachedBytes / 1_048_576.0, settings.cacheMegabytes(), cachedTiles, cachedTiles == 1 ? "tile" : "tiles");
  }

  // ---------------------------------------------------------------- the settings panel

  /** What {@code GET /wms/source} and {@code POST /wms/capabilities} answer (function 17). */
  JsonObject sourceJson() {
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("url", settings.url().isEmpty() ? JsonNull.INSTANCE : JsonString.of(settings.url()));
    m.put("enabled", JsonBoolean.of(settings.enabled()));
    WmsCapabilities.Parsed parsed = lastParsed;
    if (parsed != null && lastParsedUrl != null) {
      Map<String, JsonValue> caps = new LinkedHashMap<>();
      caps.put("url", JsonString.of(lastParsedUrl));
      caps.put("at", JsonString.of(String.valueOf(capabilitiesAt == null ? now.get() : capabilitiesAt)));
      List<JsonValue> layers = new ArrayList<>();
      for (WmsCapabilities.Layer l : parsed.layers()) {
        Map<String, JsonValue> layer = new LinkedHashMap<>();
        layer.put("name", JsonString.of(l.name()));
        layer.put("title", JsonString.of(l.title()));
        List<JsonValue> crs = new ArrayList<>();
        l.crs().forEach(c -> crs.add(JsonString.of(c)));
        layer.put("crs", new JsonArray(crs));
        layer.put("usable", JsonBoolean.of(WmsCapabilities.usable(l, settings)));
        layers.add(JsonObject.of(layer));
      }
      caps.put("layers", new JsonArray(layers));
      List<JsonValue> formats = new ArrayList<>();
      parsed.formats().forEach(f -> formats.add(JsonString.of(f)));
      caps.put("formats", new JsonArray(formats));
      m.put("capabilities", JsonObject.of(caps));
    } else {
      m.put("capabilities", JsonNull.INSTANCE);
    }
    m.put("capabilitiesReason", capabilitiesReason == null ? JsonNull.INSTANCE : JsonString.of(capabilitiesReason));
    Map<String, JsonValue> t = new LinkedHashMap<>();
    t.put("count", JsonNumber.of(cachedTiles));
    t.put("bytes", JsonNumber.of(cachedBytes));
    t.put("fetched", JsonNumber.of(fetched));
    t.put("limitMegabytes", JsonNumber.of(settings.cacheMegabytes()));
    t.put("notKeeping", notKeeping == null ? JsonNull.INSTANCE : JsonString.of(notKeeping));
    m.put("tiles", JsonObject.of(t));
    String why = failure != null ? failure : (choice instanceof WmsCapabilities.Unusable ? capabilitiesReason : null);
    if (why != null && failingSince != null) {
      m.put("reason", JsonObject.of(Map.of("text", JsonString.of(why), "since", JsonString.of(String.valueOf(failingSince)))));
    } else if (why != null) {
      m.put("reason", JsonObject.of(Map.of("text", JsonString.of(why), "since", JsonString.of(String.valueOf(capabilitiesAt == null ? now.get() : capabilitiesAt)))));
    } else {
      m.put("reason", JsonNull.INSTANCE);
    }
    m.put("line", JsonString.of(line()));
    m.put("source", JsonString.of(settings.source()));
    m.put("licence", JsonString.of(settings.licence()));
    m.put("checkByteOrder", JsonBoolean.of(checkByteOrder));
    return JsonObject.of(m);
  }

  /** A short state for {@code GET /status}. */
  JsonObject statusJson() {
    Map<String, JsonValue> m = new LinkedHashMap<>();
    m.put("enabled", JsonBoolean.of(settings.enabled()));
    m.put("host", JsonString.of(settings.host()));
    m.put("line", JsonString.of(line()));
    m.put("tiles", JsonNumber.of(cachedTiles));
    m.put("fetched", JsonNumber.of(fetched));
    return JsonObject.of(m);
  }

  long fetchedTotal() {
    return fetched;
  }

  long outOfRangeTotal() {
    return outOfRange;
  }
}
