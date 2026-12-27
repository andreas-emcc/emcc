package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.PluginStatus;
import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.http.ResponseHandle;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.service.ServiceCall;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.timer.Timers;
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.Reply;
import dev.emcc.sdk.worker.WorkerContext;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The {@code heights} worker: it owns the index of cells, the cache of parsed cells, the queue of
 * folder calls and who is computing (brief, "Server part"). The line of sight itself runs on the
 * compute workers.
 *
 * <p><b>The folder, with the ACA's R2:</b> the worker queues its own calls so that at most {@link
 * LocalFolder#MAX_CONCURRENT_CALLS} are in progress; a call answered {@code BUSY} goes back to the
 * front of the queue and waits for one of the calls in progress to finish, never retried in a loop.
 * It never opens a file: every byte comes from {@link LocalFolder}.
 *
 * <p><b>The index</b> is made at start and again when the folder setting changes (A5): the folder's
 * listing, its subfolders' listings, the first 3 428 bytes of each DTED cell in an {@code e…}/{@code
 * w…} subfolder (the headers, checked against the name) and, for each {@code .tif} or {@code .tiff}
 * file (function 13, M10), what {@code geoTiffInfo} says. A cell is read whole, and a GeoTIFF file
 * as the windows the raster needs ({@code readGeoTiff}), when a viewshed needs them. The worker never
 * reads a GeoTIFF file's bytes itself: ECore decodes them with the SDK's reader.
 */
final class Heights implements Handler<HeightsMsg> {

  private static final Duration LIST_TIMEOUT = Duration.ofSeconds(15);
  private static final Duration HEADER_TIMEOUT = Duration.ofSeconds(15);
  private static final Duration CELL_TIMEOUT = Duration.ofSeconds(60);
  private static final Duration INFO_TIMEOUT = Duration.ofSeconds(15);
  private static final Duration WINDOW_TIMEOUT = Duration.ofSeconds(60);
  /** The most folders besides the DTED longitude folders that are listed for GeoTIFF files. */
  private static final int MAX_OTHER_FOLDERS = 1_000;
  /**
   * The most compute asks outstanding at one compute worker: its mailbox holds 10 and drops the newest, which would reach the asker as a
   * refusal, so a call that would not fit waits in {@link #serviceQueue} instead.
   */
  private static final int MAX_PER_COMPUTER = 8;
  /** How long before ECore's own timeout a {@code GET /heights} gives up, and how long before it the WMS tiles are no longer waited for (function 18). */
  private static final Duration LOOKUP_MARGIN = Duration.ofMillis(500);
  private static final Duration LOOKUP_WMS_MARGIN = Duration.ofSeconds(2);
  /** The endpoint's timeout (SDK 1.11.0 gives the request's deadline; a request without one is given this). */
  static final Duration LOOKUP_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration RETRY_DELAY = Duration.ofMillis(100);
  private static final Duration RETRY_DELAY_MAX = Duration.ofSeconds(5);

  /** Where the height data stands. */
  enum State {
    BUILDING,
    READY,
    NOT_SET,
    NOT_READABLE,
    /** ECore does not provide local folders yet (SDK 1.4.0 part 6). */
    NO_FOLDERS
  }

  private enum Phase {
    WAITING_FOR_INDEX,
    LOADING,
    COMPUTING
  }

  /** One viewshed request from the endpoint to its answer; owned by this worker alone. */
  private static final class Pending {
    final long id;
    final String user;
    final @Nullable ResponseHandle response;
    final Planner.@Nullable Request request;
    /** A call of the service {@code terrain.heights} (function 15), else {@code null}: it has no response, and the box is what it asks for. */
    final @Nullable ServiceCall service;
    final Planner.@Nullable BoxRequest box;
    final long startedNanos;
    /** A height map (function 10), else a viewshed. */
    final boolean heightMap;
    final Map<Long, DtedCell> loaded = new HashMap<>();
    final Map<CellCache.WindowKey, GeoTiffResult.Raster> windows = new HashMap<>();
    /** The WMS tiles that came (function 14). */
    final Map<CellCache.WmsKey, GeoTiffResult.Raster> tiles = new HashMap<>();
    /** What the request still waits for: a DTED cell's key ({@code Long}), a GeoTIFF window ({@link CellCache.WindowKey}) or a WMS tile ({@link CellCache.WmsKey}). */
    final Set<Object> missing = new HashSet<>();
    Phase phase = Phase.WAITING_FOR_INDEX;
    Planner.@Nullable Plan plan;
    /** The plan of a service call's box. */
    Planner.@Nullable BoxPlan boxPlan;
    /** A service call whose posts wait in {@link #serviceQueue} for a compute worker. */
    @Nullable HeightsJob job;
    /** The positions of a {@code GET /heights} (function 18), else {@code null}; they are answered with a response, one at a time per user. */
    final @Nullable List<double[]> points;
    /** When ECore answers the lookup {@code 504} itself: the lookup gives up a little before, and waits for WMS tiles until 2 s before it. */
    final @Nullable Instant deadline;
    /** The sources of each position of a lookup, in the order of the positions. */
    @Nullable List<Planner.Selection> pointPlans;
    /** A lookup whose positions wait in {@link #serviceQueue} for a compute worker. */
    @Nullable PointsJob pointJob;
    /** Some WMS tile a service call needs is on its way from the server: it never waits for one, and its answer is incomplete. */
    boolean fetching;
    @Nullable Cancellable timer;
    /** Fires 2 s before the timeout: the WMS tiles that have not come are given up for this request. */
    @Nullable Cancellable wmsTimer;
    int unreadable;
    /** WMS tiles that could not be had (the server fails, a tile is outside the layer, nothing was kept). */
    int wmsMissed;
    /** The request went on at the deadline without WMS tiles that had not come. */
    boolean wmsLate;

    Pending(long id, String user, ResponseHandle response, Planner.Request request, long startedNanos, boolean heightMap) {
      this.id = id;
      this.user = user;
      this.response = response;
      this.request = request;
      this.service = null;
      this.box = null;
      this.points = null;
      this.deadline = null;
      this.startedNanos = startedNanos;
      this.heightMap = heightMap;
    }

    /** A {@code GET /heights} (function 18). */
    Pending(long id, String user, ResponseHandle response, List<double[]> points, Instant deadline, long startedNanos) {
      this.id = id;
      this.user = user;
      this.response = response;
      this.request = null;
      this.service = null;
      this.box = null;
      this.points = points;
      this.deadline = deadline;
      this.startedNanos = startedNanos;
      this.heightMap = false;
    }

    /** A call of {@code terrain.heights}. The asker's id stands where a user's would: no real user's running mark has this request's id. */
    Pending(long id, ServiceCall call, Planner.BoxRequest box, long startedNanos) {
      this.id = id;
      this.user = call.asker();
      this.response = null;
      this.request = null;
      this.service = call;
      this.box = box;
      this.points = null;
      this.deadline = null;
      this.startedNanos = startedNanos;
      this.heightMap = false;
    }

    /** What the request is, for the words of an answer. */
    String subject() {
      return service != null ? "heights call" : points != null ? "heights request" : heightMap ? "height map" : "viewshed";
    }
  }

  private final PluginContext plugin;
  private final @Nullable LocalFolder folder;
  private final List<WorkerRef<ComputeMsg>> computers;
  private final int[] computing;
  private final Map<Long, Integer> computingOn = new HashMap<>();

  private Limits limits;
  private CellCache cache;
  private Index index = new Index();
  private State state = State.BUILDING;
  private String stateReason = "";
  private long generation;
  private final Deque<Work> queue = new ArrayDeque<>();
  private final Set<Long> found = new HashSet<>();
  private int otherFolders;
  /** ECore has no GeoTIFF calls yet (SDK 1.10.0 part 3): DTED only, and the status says so. */
  private boolean geoTiffUnavailable;
  private final int partBytes;
  private final Supplier<Instant> now;
  private @Nullable WmsSource wms;
  private @Nullable WorkerContext<HeightsMsg> context;
  private int inFlight;
  private int inFlightCurrent;
  private boolean busyWait;
  private Duration retryDelay = RETRY_DELAY;
  private final Set<Object> loading = new HashSet<>();
  private final Map<Object, List<Long>> waiters = new HashMap<>();
  private final Map<Long, Pending> pendings = new LinkedHashMap<>();
  private final Map<String, Long> running = new HashMap<>();
  /** The user's {@code GET /heights} that runs (function 18): one at a time per user, apart from a viewshed or a height map. */
  private final Map<String, Long> lookups = new HashMap<>();
  /** The service calls that have all they read and wait for a compute worker (function 15). */
  private final Deque<Long> serviceQueue = new ArrayDeque<>();
  private long nextRequest = 1;

  Heights(PluginContext plugin, @Nullable LocalFolder folder, List<WorkerRef<ComputeMsg>> computers) {
    this(plugin, folder, computers, Planner.PART_BYTES, Instant::now);
  }

  /** As above, splitting a GeoTIFF window into parts of at most {@code partBytes} (a test makes them small), and with a clock (a test's is virtual). */
  Heights(PluginContext plugin, @Nullable LocalFolder folder, List<WorkerRef<ComputeMsg>> computers, int partBytes, Supplier<Instant> now) {
    this.partBytes = partBytes;
    this.now = now;
    this.plugin = plugin;
    this.folder = folder;
    this.computers = List.copyOf(computers);
    this.computing = new int[computers.size()];
    this.limits = Limits.read(plugin.settings());
    this.cache = new CellCache(limits.cacheBytes());
  }

  @Override
  public void handle(HeightsMsg message, WorkerContext<HeightsMsg> context) {
    this.context = context;
    switch (message) {
      case HeightsMsg.Begin begin -> {
        limits = Limits.read(plugin.settings());
        cache.setLimit(limits.cacheBytes());
        wms(context).start();
        rebuild(context);
      }
      case HeightsMsg.SettingsChanged changed -> {
        wmsSettingsChanged(WmsSettings.read(changed.settings()), context);
        settingsChanged(Limits.read(changed.settings()), context);
      }
      case HeightsMsg.WmsHttp done -> wms(context).onHttp(done.op(), done.result());
      case HeightsMsg.WmsCacheDone done -> wms(context).onCache(done.op(), done.result());
      case HeightsMsg.WmsTimer timer -> wms(context).onTimer(timer.op());
      case HeightsMsg.WmsCapabilitiesAsk ask -> wms(context).askCapabilities(ask.request().response());
      case HeightsMsg.WmsSourceAsk ask -> ask.request().response().respond(HttpReply.json(200, wms(context).sourceJson()));
      case HeightsMsg.WmsDeadline deadline -> wmsDeadline(deadline.requestId(), context);
      case HeightsMsg.FolderDone done -> folderDone(done, context);
      case HeightsMsg.GeoTiffDone done -> geoTiffDone(done, context);
      case HeightsMsg.RetryPump retry -> {
        if (retry.generation() == generation && busyWait) {
          busyWait = false;
          pump(context);
        }
      }
      case HeightsMsg.Viewshed viewshed -> viewshed(viewshed.request(), context);
      case HeightsMsg.HeightMap heightMap -> heightMap(heightMap.request(), context);
      case HeightsMsg.Status status -> status.request().response().respond(HttpReply.json(200, statusJson()));
      case HeightsMsg.Call call -> serviceCall(call.call(), context);
      case HeightsMsg.HeightsReply reply -> heightsReply(reply, context);
      case HeightsMsg.Lookup lookup -> lookup(lookup.request(), context);
      case HeightsMsg.PointsReply reply -> pointsReply(reply, context);
      case HeightsMsg.ComputeReply reply -> computeReply(reply, context);
      case HeightsMsg.MapReply reply -> mapReply(reply, context);
      case HeightsMsg.RequestTimeout timeout -> requestTimeout(timeout.requestId());
    }
  }

  // ---------------------------------------------------------------- the WMS (function 14)

  /** The WMS source, made with the first message (it needs the worker's own address). */
  private WmsSource wms(WorkerContext<HeightsMsg> c) {
    WmsSource w = wms;
    if (w == null) {
      w = new WmsSource(plugin, c.self(), wmsSink, now);
      wms = w;
    }
    return w;
  }

  private final WmsSource.Sink wmsSink = new WmsSource.Sink() {
    @Override
    public void tile(WmsGrid.Tile tile, GeoTiffResult.@Nullable Raster raster) {
      CellCache.WmsKey key = new CellCache.WmsKey(tile);
      loading.remove(key);
      if (raster != null) {
        cache.put(tile, raster);
      }
      WorkerContext<HeightsMsg> c = context;
      if (c != null) {
        deliver(key, raster, null, c);
      }
    }

    @Override
    public void changed() {
      updateStatus();
    }

    /** A tile that nobody has kept is queued: a service call does not wait for a fetch, so it goes on without it and says it is incomplete (function 15). */
    @Override
    public void fetching(WmsGrid.Tile tile) {
      WorkerContext<HeightsMsg> c = context;
      List<Long> waiting = waiters.get(new CellCache.WmsKey(tile));
      if (c == null || waiting == null) {
        return;
      }
      CellCache.WmsKey key = new CellCache.WmsKey(tile);
      for (long requestId : List.copyOf(waiting)) {
        Pending p = pendings.get(requestId);
        if (p == null || p.service == null || p.phase != Phase.LOADING) {
          continue;
        }
        waiting.remove(Long.valueOf(requestId));
        p.missing.remove(key);
        p.fetching = true;
        if (p.missing.isEmpty()) {
          dispatch(p, c);
        }
      }
      if (waiting.isEmpty()) {
        waiters.remove(key);
      }
    }
  };

  /**
   * The WMS settings changed. The tiles held in memory belong to the old host, layer and data settings (function 14: a tile of another
   * layer is never used), so they are dropped, and the requests that have not begun computing are planned again under the new ones.
   */
  private void wmsSettingsChanged(WmsSettings next, WorkerContext<HeightsMsg> c) {
    WmsSource w = wms(c);
    WmsSettings before = w.settings();
    boolean data = !next.sameDataAs(before);
    boolean server = !next.sameServerAs(before) || next.enabled() != before.enabled();
    List<Pending> replan = new ArrayList<>();
    if (data || server) {
      for (Pending p : List.copyOf(pendings.values())) {
        Planner.Plan plan = p.plan;
        Planner.BoxPlan boxPlan = p.boxPlan;
        List<Planner.Selection> pointPlans = p.pointPlans;
        boolean usesWms = plan != null ? !plan.tiles().isEmpty()
            : boxPlan != null ? !boxPlan.tiles().isEmpty() || !p.tiles.isEmpty()
            : pointPlans != null && pointPlans.stream().anyMatch(s -> !s.tiles().isEmpty());
        if (p.phase == Phase.LOADING && usesWms) {
          for (Object key : p.missing) {
            List<Long> waiting = waiters.get(key);
            if (waiting != null) {
              waiting.remove(Long.valueOf(p.id));
              if (waiting.isEmpty()) {
                waiters.remove(key);
              }
            }
          }
          Cancellable timer = p.wmsTimer;
          if (timer != null) {
            timer.cancel();
          }
          p.missing.clear();
          p.loaded.clear();
          p.windows.clear();
          p.tiles.clear();
          p.unreadable = 0;
          p.wmsMissed = 0;
          p.wmsLate = false;
          p.plan = null;
          p.boxPlan = null;
          p.pointPlans = null;
          p.fetching = false;
          replan.add(p);
        }
      }
      if (data) {
        cache.dropTiles();
      }
      loading.removeIf(k -> k instanceof CellCache.WmsKey);
      waiters.keySet().removeIf(k -> k instanceof CellCache.WmsKey);
    }
    w.apply(next);
    for (Pending p : replan) {
      if (pendings.containsKey(p.id) && p.phase == Phase.LOADING) {
        plan(p, c);
      }
    }
  }

  /** A request has waited long enough for WMS tiles (2 s before its timeout): it goes on with what it has, and says so. */
  private void wmsDeadline(long requestId, WorkerContext<HeightsMsg> c) {
    Pending p = pendings.get(requestId);
    if (p == null || p.phase != Phase.LOADING) {
      return;
    }
    for (Object key : List.copyOf(p.missing)) {
      if (key instanceof CellCache.WmsKey) {
        p.missing.remove(key);
        List<Long> waiting = waiters.get(key);
        if (waiting != null) {
          waiting.remove(Long.valueOf(p.id));
          if (waiting.isEmpty()) {
            waiters.remove(key);
          }
        }
        p.wmsLate = true;
      }
    }
    if (p.wmsLate && p.missing.isEmpty()) {
      dispatch(p, c);
    }
  }

  // ---------------------------------------------------------------- settings and the index

  private void settingsChanged(Limits next, WorkerContext<HeightsMsg> context) {
    boolean folderChanged = !next.folder().equals(limits.folder());
    limits = next;
    cache.setLimit(next.cacheBytes());
    if (folderChanged) {
      rebuild(context);
    }
  }

  /** Starts a new index: the folder's listing first. Answers to calls of an older index are ignored. */
  private void rebuild(WorkerContext<HeightsMsg> context) {
    generation++;
    queue.clear();
    found.clear();
    otherFolders = 0;
    geoTiffUnavailable = false;
    busyWait = false;
    inFlightCurrent = 0;
    loading.clear();
    waiters.clear();
    index = new Index();
    cache.clear();
    for (Pending p : pendings.values()) {
      if (p.phase != Phase.COMPUTING) {
        p.phase = Phase.WAITING_FOR_INDEX;
        p.loaded.clear();
        p.windows.clear();
        p.tiles.clear();
        p.missing.clear();
        p.unreadable = 0;
        p.wmsMissed = 0;
        p.wmsLate = false;
        p.plan = null;
        p.boxPlan = null;
        p.pointPlans = null;
        p.fetching = false;
      }
    }
    stateReason = "";
    if (folder == null) {
      setState(State.NO_FOLDERS, "ECore does not provide local folders", context);
      return;
    }
    state = State.BUILDING;
    updateStatus();
    queue.add(Work.list("", LIST_TIMEOUT));
    pump(context);
  }

  private void setState(State next, String reason, WorkerContext<HeightsMsg> context) {
    state = next;
    stateReason = reason;
    updateStatus();
    if (next == State.READY) {
      for (Pending p : List.copyOf(pendings.values())) {
        if (p.phase == Phase.WAITING_FOR_INDEX) {
          plan(p, context);
        }
      }
    } else if (next != State.BUILDING) {
      for (Pending p : List.copyOf(pendings.values())) {
        if (p.service != null || p.points != null) {
          // a service call or a lookup goes on without local files: the index is empty, and the WMS's kept tiles may still serve it (functions 15 and 18)
          if (p.phase == Phase.WAITING_FOR_INDEX) {
            plan(p, context);
          }
        } else if (p.phase != Phase.COMPUTING) {
          fail(p, 503, unavailable());
        }
      }
    }
  }

  private String unavailable() {
    return switch (state) {
      case NOT_SET -> "the height folder is not set";
      case NOT_READABLE -> "the height folder is not readable" + (stateReason.isBlank() ? "" : ": " + stateReason);
      case NO_FOLDERS -> "this server cannot read local folders yet";
      default -> "the height data is not ready";
    };
  }

  private void updateStatus() {
    switch (state) {
      case BUILDING -> publish(PluginState.OK, "Height data: indexing");
      case NOT_SET -> publish(PluginState.OK, "Height folder not set");
      case NOT_READABLE -> publish(PluginState.DEGRADED, "Height folder not readable" + (stateReason.isBlank() ? "" : ": " + stateReason));
      case NO_FOLDERS -> publish(PluginState.DEGRADED, "Height folder not readable: ECore does not provide local folders yet");
      case READY -> {
        String skipped = index.skipped() == 0 ? "" : "; " + index.skipped() + " files skipped, see the log";
        String tiffs = index.tiffCount() == 0 ? "" : ", " + index.tiffCount() + " GeoTIFF " + (index.tiffCount() == 1 ? "file" : "files") + " (finest " + GeoFile.spacing(index.finestTiffSpacing()) + ")";
        String newer = geoTiffUnavailable ? "; GeoTIFF needs a newer emcc" : "";
        // A readable folder with no cells is OK (owner, SC A, 2026-11-12): the release ships an empty one.
        // Only a folder that is not set or not readable is an error.
        publish(
            PluginState.OK,
            "Height data: " + index.total() + " cells (level 2: " + index.count(2) + ", level 1: " + index.count(1) + ", level 0: " + index.count(0) + ")" + tiffs + skipped + newer);
      }
    }
  }

  /** The height data's line and the WMS's, in one status: DEGRADED when either is (function 17, G4). */
  private void publish(PluginState state, String text) {
    WmsSource w = wms;
    if (w == null) {
      plugin.status().set(state, text);
      return;
    }
    PluginState combined = state == PluginState.OK && w.state() == PluginState.DEGRADED ? PluginState.DEGRADED : state;
    String both = text + " · " + w.line();
    // a status detail is at most 512 characters (PluginStatus.MAX_DETAIL): a server's long words must not make it fail
    plugin.status().set(combined, both.length() <= PluginStatus.MAX_DETAIL ? both : both.substring(0, PluginStatus.MAX_DETAIL - 1) + "…");
  }

  // ---------------------------------------------------------------- the queue of folder calls

  private void pump(WorkerContext<HeightsMsg> context) {
    while (!busyWait && inFlight < LocalFolder.MAX_CONCURRENT_CALLS && !queue.isEmpty()) {
      issue(queue.poll(), context);
    }
  }

  private void issue(Work work, WorkerContext<HeightsMsg> context) {
    LocalFolder f = folder;
    if (f == null) {
      return;
    }
    if (work.isTiff() && geoTiffUnavailable) {
      return; // ECore has no GeoTIFF calls: the work is dropped
    }
    inFlight++;
    inFlightCurrent++;
    long made = generation;
    Function<FolderResult, HeightsMsg> toMessage = result -> new HeightsMsg.FolderDone(made, work, result);
    Function<GeoTiffResult, HeightsMsg> toTiffMessage = result -> new HeightsMsg.GeoTiffDone(made, work, result);
    try {
      switch (work.kind()) {
        case LIST -> f.list(work.path(), work.timeout(), context.self(), toMessage);
        case HEADER -> f.read(work.path(), 0, DtedCell.HEADER_BYTES, work.timeout(), context.self(), toMessage);
        case CELL -> f.read(work.path(), 0, (int) work.size(), work.timeout(), context.self(), toMessage);
        case TIFF_INFO -> f.geoTiffInfo(work.path(), work.timeout(), context.self(), toTiffMessage);
        case TIFF_WINDOW -> {
          var region = work.region();
          if (region == null) {
            throw new IllegalStateException("a window read without a region");
          }
          f.readGeoTiff(work.path(), region, work.timeout(), context.self(), toTiffMessage);
        }
      }
    } catch (UnsupportedOperationException noGeoTiff) {
      // an ECore older than SDK 1.10.0 part 3: the call was never made. DTED goes on as before; the status says it once (function 13).
      inFlight--;
      inFlightCurrent--;
      if (!geoTiffUnavailable) {
        geoTiffUnavailable = true;
        plugin.log().warn("GeoTIFF needs a newer emcc: this ECore does not have the GeoTIFF calls; heights come from DTED only");
      }
      queue.removeIf(Work::isTiff);
      updateStatus();
      failWindowWaiters(context);
      if (state == State.BUILDING && queue.isEmpty() && inFlightCurrent == 0) {
        setState(State.READY, "", context);
      }
    }
  }

  private void folderDone(HeightsMsg.FolderDone done, WorkerContext<HeightsMsg> context) {
    FolderResult result = done.result();
    boolean busy = result instanceof FolderResult.Failed failed && failed.reason() == FolderResult.Reason.BUSY;
    if (finished(done.generation(), done.work(), busy, context)) {
      return;
    }
    if (done.generation() == generation) {
      switch (done.work().kind()) {
        case LIST -> listed(done.work(), result, context);
        case HEADER -> headerRead(done.work(), result, context);
        case CELL -> cellRead(done.work(), result, context);
        case TIFF_INFO, TIFF_WINDOW -> plugin.log().warn("a GeoTIFF call was answered with a folder result: {}", done.work().path());
      }
    }
    afterCall(done.generation(), context);
  }

  private void geoTiffDone(HeightsMsg.GeoTiffDone done, WorkerContext<HeightsMsg> context) {
    GeoTiffResult result = done.result();
    boolean busy = result instanceof GeoTiffResult.Failed failed && failed.reason() == GeoTiffResult.Reason.BUSY;
    if (finished(done.generation(), done.work(), busy, context)) {
      return;
    }
    if (done.generation() == generation) {
      switch (done.work().kind()) {
        case TIFF_INFO -> infoRead(done.work(), result);
        case TIFF_WINDOW -> windowRead(done.work(), result, context);
        default -> plugin.log().warn("a folder call was answered with a GeoTIFF result: {}", done.work().path());
      }
    }
    afterCall(done.generation(), context);
  }

  /**
   * Counts a call as finished. A call answered BUSY was never made: it goes back to the front
   * of the queue and waits for one in progress to finish; true says so, and nothing more is done with it.
   */
  private boolean finished(long made, Work work, boolean busy, WorkerContext<HeightsMsg> context) {
    inFlight--;
    boolean current = made == generation;
    if (current) {
      inFlightCurrent--;
    }
    if (busy) {
      if (current) {
        queue.addFirst(work);
        busyWait = true;
        if (inFlight == 0) {
          // nothing of ours is in progress that could free a place: one timer, backing off, never a loop of calls
          plugin.timers().once(retryDelay, context.self(), new HeightsMsg.RetryPump(generation));
          retryDelay = retryDelay.multipliedBy(2).compareTo(RETRY_DELAY_MAX) > 0 ? RETRY_DELAY_MAX : retryDelay.multipliedBy(2);
        }
      }
      return true;
    }
    busyWait = false;
    retryDelay = RETRY_DELAY;
    return false;
  }

  private void afterCall(long made, WorkerContext<HeightsMsg> context) {
    pump(context);
    if (made == generation && state == State.BUILDING && queue.isEmpty() && inFlightCurrent == 0) {
      setState(State.READY, "", context);
    }
  }

  private void listed(Work work, FolderResult result, WorkerContext<HeightsMsg> context) {
    boolean root = work.path().isEmpty();
    switch (result) {
      case FolderResult.Listing listing -> {
        for (FolderResult.Entry entry : listing.entries()) {
          String path = root ? entry.name() : work.path() + "/" + entry.name();
          if (entry.directory()) {
            // the DTED longitude folders, and, for GeoTIFF files (function 13), any other folder of the first level
            if (root) {
              if (CellId.isLongitudeDirectory(entry.name()) || ++otherFolders <= MAX_OTHER_FOLDERS) {
                queue.add(Work.list(entry.name(), LIST_TIMEOUT));
              } else if (otherFolders == MAX_OTHER_FOLDERS + 1) {
                plugin.log().warn("the height folder has more than {} folders besides the DTED ones: the rest are not searched for GeoTIFF files", MAX_OTHER_FOLDERS);
              }
            }
            continue;
          }
          if (isGeoTiffName(entry.name())) {
            queue.add(Work.tiffInfo(path, INFO_TIMEOUT));
            continue;
          }
          if (root) {
            continue;
          }
          CellId id = CellId.parse(work.path(), entry.name());
          if (id == null) {
            continue;
          }
          if (!found.add(id.key())) {
            plugin.log().warn("skipped {}/{}: the cell {} is there twice, under names that differ in case only", work.path(), entry.name(), id.displayName());
            index.skip();
            continue;
          }
          queue.add(Work.header(work.path() + "/" + entry.name(), id, HEADER_TIMEOUT));
        }
      }
      case FolderResult.Failed failed -> {
        if (root) {
          plugin.log().warn("the height folder cannot be listed: {} ({})", failed.reason(), failed.message());
          queue.clear();
          // ECore words the reason (for a folder setting under %emcc%/ that leaves the emcc folder: "outside the emcc folder"); the status and the 503 pass it on
          setState(failed.reason() == FolderResult.Reason.NOT_SET ? State.NOT_SET : State.NOT_READABLE, failed.message(), context);
        } else {
          plugin.log().warn("the folder {} cannot be listed: {} ({})", work.path(), failed.reason(), failed.message());
          index.skip();
        }
      }
      case FolderResult.Read read -> plugin.log().warn("a listing of {} was answered with a read", read.path());
    }
  }

  /** A GeoTIFF file by its name: .tif or .tiff, in any case. */
  static boolean isGeoTiffName(String name) {
    int dot = name.lastIndexOf('.');
    if (dot < 0) {
      return false;
    }
    String extension = name.substring(dot + 1);
    return extension.equalsIgnoreCase("tif") || extension.equalsIgnoreCase("tiff");
  }

  /** What geoTiffInfo said about a file: the file is indexed, or skipped with the reason in a log line (criteria 21 and 22). */
  private void infoRead(Work work, GeoTiffResult result) {
    switch (result) {
      case GeoTiffResult.Info info -> {
        String problem = GeoFile.problem(info);
        if (problem != null) {
          plugin.log().warn("skipped {}: {}", work.path(), problem);
          index.skip();
          return;
        }
        try {
          index.put(GeoFile.of(info));
        } catch (IllegalArgumentException e) {
          plugin.log().warn("skipped {}: its position cannot be worked out: {}", work.path(), e.getMessage());
          index.skip();
        }
      }
      case GeoTiffResult.Failed failed -> {
        plugin.log().warn("skipped {}: {} ({})", work.path(), failed.reason(), failed.message());
        index.skip();
      }
      case GeoTiffResult.Raster raster -> plugin.log().warn("a GeoTIFF info of {} was answered with a raster", raster.path());
    }
  }

  /** A window of a GeoTIFF file that a request waited for: it is kept in the cache and handed to those who wait. */
  private void windowRead(Work work, GeoTiffResult result, WorkerContext<HeightsMsg> context) {
    var region = work.region();
    if (region == null) {
      return;
    }
    CellCache.WindowKey key = new CellCache.WindowKey(work.path(), region);
    loading.remove(key);
    GeoTiffResult.Raster window = null;
    switch (result) {
      case GeoTiffResult.Raster raster -> {
        window = raster;
        cache.put(key, raster);
      }
      case GeoTiffResult.Failed failed -> {
        plugin.log().warn("{} cannot be read at {}: {} ({})", work.path(), region, failed.reason(), failed.message());
        // a file the reader cannot give a window of is not used again (function 13): skipped with its reason, as a cell that does not match its name is
        if (failed.reason() == GeoTiffResult.Reason.TOO_LARGE || failed.reason() == GeoTiffResult.Reason.UNSUPPORTED || failed.reason() == GeoTiffResult.Reason.NOT_TIFF) {
          if (index.removeTiff(work.path())) {
            plugin.log().warn("skipped {}: {} ({})", work.path(), failed.reason(), failed.message());
            index.skip();
            updateStatus();
            skippedFile(work.path(), context);
            return;
          }
        }
      }
      case GeoTiffResult.Info info -> plugin.log().warn("a GeoTIFF read of {} was answered with an info", info.path());
    }
    deliver(key, window, null, context);
  }

  /**
   * A file was skipped because a window of it cannot be read: the requests that waited for its windows
   * are planned again without it (another file or DTED may serve them, or none does and they are
   * answered 404), instead of failing with the file's fault.
   */
  private void skippedFile(String path, WorkerContext<HeightsMsg> context) {
    for (Object key : List.copyOf(waiters.keySet())) {
      if (key instanceof CellCache.WindowKey k && k.path().equals(path)) {
        loading.remove(key);
      }
    }
    for (Pending p : List.copyOf(pendings.values())) {
      Planner.Plan plan = p.plan;
      Planner.BoxPlan boxPlan = p.boxPlan;
      List<Planner.Selection> pointPlans = p.pointPlans;
      List<Planner.WindowRequest> planned = plan != null ? plan.windows()
          : boxPlan != null ? boxPlan.windows()
          : pointPlans != null ? pointPlans.stream().flatMap(s -> s.windows().stream()).toList()
          : List.of();
      if (p.phase != Phase.LOADING || planned.stream().noneMatch(w -> w.path().equals(path))) {
        continue;
      }
      for (Object key : p.missing) {
        List<Long> waiting = waiters.get(key);
        if (waiting != null) {
          waiting.remove(Long.valueOf(p.id));
          if (waiting.isEmpty()) {
            waiters.remove(key);
          }
        }
      }
      p.missing.clear();
      p.loaded.clear();
      p.windows.clear();
      p.tiles.clear();
      p.unreadable = 0;
      p.wmsMissed = 0;
      p.plan = null;
      p.boxPlan = null;
      p.pointPlans = null;
      p.fetching = false;
      plan(p, context);
    }
  }

  /** When ECore has no GeoTIFF calls, requests that wait for windows go on without them. */
  private void failWindowWaiters(WorkerContext<HeightsMsg> context) {
    for (Object key : List.copyOf(waiters.keySet())) {
      if (key instanceof CellCache.WindowKey) {
        loading.remove(key);
        deliver(key, null, null, context);
      }
    }
  }

  /** Hands what was read, or nothing, to every request that waited for it; one that has all it waited for is computed. */
  private void deliver(Object key, GeoTiffResult.@Nullable Raster window, @Nullable DtedCell cell, WorkerContext<HeightsMsg> context) {
    List<Long> waiting = waiters.remove(key);
    if (waiting == null) {
      return;
    }
    for (long requestId : waiting) {
      Pending p = pendings.get(requestId);
      if (p == null || p.phase != Phase.LOADING) {
        continue;
      }
      p.missing.remove(key);
      if (cell != null) {
        p.loaded.put((Long) key, cell);
      } else if (window != null && key instanceof CellCache.WindowKey k) {
        p.windows.put(k, window);
      } else if (window != null && key instanceof CellCache.WmsKey k) {
        p.tiles.put(k, window);
      } else if (key instanceof CellCache.WmsKey) {
        p.wmsMissed++;
      } else {
        p.unreadable++;
      }
      if (p.missing.isEmpty()) {
        dispatch(p, context);
      }
    }
  }

  private void headerRead(Work work, FolderResult result, WorkerContext<HeightsMsg> context) {
    CellId id = work.cell();
    if (id == null) {
      return;
    }
    switch (result) {
      case FolderResult.Read read -> {
        try {
          index.put(DtedCell.parseHeader(id, read.data(), read.fileSize()), work.path());
        } catch (DtedException e) {
          plugin.log().warn("skipped {}: {}", work.path(), e.getMessage());
          index.skip();
        }
      }
      case FolderResult.Failed failed -> {
        plugin.log().warn("skipped {}: {} ({})", work.path(), failed.reason(), failed.message());
        index.skip();
      }
      case FolderResult.Listing listing -> plugin.log().warn("a read of {} was answered with a listing", listing.path());
    }
  }

  private void cellRead(Work work, FolderResult result, WorkerContext<HeightsMsg> context) {
    CellId id = work.cell();
    if (id == null) {
      return;
    }
    long key = id.key();
    loading.remove(key);
    DtedCell cell = null;
    switch (result) {
      case FolderResult.Read read -> {
        if (read.data().size() != work.size()) {
          plugin.log().warn("{} was read short: {} of {} bytes", work.path(), read.data().size(), work.size());
        } else {
          try {
            cell = DtedCell.parse(id, read.data());
            cache.put(cell);
          } catch (DtedException e) {
            plugin.log().warn("skipped {}: {}", work.path(), e.getMessage());
            index.remove(id);
            index.skip();
            updateStatus();
          }
        }
      }
      case FolderResult.Failed failed -> plugin.log().warn("{} cannot be read: {} ({})", work.path(), failed.reason(), failed.message());
      case FolderResult.Listing listing -> plugin.log().warn("a read of {} was answered with a listing", listing.path());
    }
    deliver(key, null, cell, context);
  }

  // ---------------------------------------------------------------- the service terrain.heights (function 15)

  /**
   * A call of the service: checked, then planned as soon as the index is ready. It never waits for a WMS fetch (ADR-0070 point 7): it
   * answers from what is held, says {@code incomplete} while tiles are on their way, and asks for them. A viewshed's one-at-a-time rule
   * does not apply; ECore's own limit of outstanding asks does.
   */
  private void serviceCall(ServiceCall call, WorkerContext<HeightsMsg> context) {
    Planner.BoxRequest box;
    try {
      box = Bodies.box(call.request().json());
    } catch (BadRequest e) {
      call.reply().fail(e.getMessage());
      return;
    }
    long id = nextRequest++;
    Pending p = new Pending(id, call, box, System.nanoTime());
    pendings.put(id, p);
    Duration left = Duration.between(now.get(), call.deadline());
    p.timer = plugin.timers().once(left.compareTo(Timers.MIN_PERIOD) < 0 ? Timers.MIN_PERIOD : left, context.self(), new HeightsMsg.RequestTimeout(id)); // never under ECore's least
    if (state != State.BUILDING) {
      plan(p, context); // with a folder that is not set or not readable the index is empty, and the WMS's kept tiles may still serve
    }
  }

  private void planService(Pending p, WorkerContext<HeightsMsg> context) {
    Planner.BoxRequest box = p.box;
    if (box == null) {
      return;
    }
    WmsSource w = wms(context);
    WmsSource.Info info = w.info();
    switch (Planner.planBox(index, info, box, limits, partBytes)) {
      case Planner.BoxRefused refused -> fail(p, 0, refused.message());
      case Planner.BoxEmpty empty -> {
        p.phase = Phase.LOADING;
        answerHeights(p, BoxHeights.none(p.id, box));
      }
      case Planner.BoxPlanned planned -> {
        Planner.BoxPlan plan = planned.plan();
        p.boxPlan = plan;
        p.phase = Phase.LOADING;
        loadLocal(p, plan.cells(), plan.windows());
        // the tiles of the level the posts need: held ones are taken, the others are asked for and waited for only while the plugin cache
        // is read; a tile that has to be fetched is not waited for (the sink's fetching), and a tile already on its way is not either
        List<WmsGrid.Tile> asked = new ArrayList<>();
        for (WmsGrid.Tile tile : plan.tiles()) {
          CellCache.WmsKey key = new CellCache.WmsKey(tile);
          GeoTiffResult.Raster held = cache.tile(tile);
          if (held != null) {
            p.tiles.put(key, held);
            continue;
          }
          if (w.beingFetched(tile)) {
            p.fetching = true;
            continue;
          }
          p.missing.add(key);
          waiters.computeIfAbsent(key, k -> new ArrayList<>()).add(p.id);
          if (loading.add(key)) {
            asked.add(tile);
          }
        }
        holdTiles(p, info, box);
        pump(context);
        for (WmsGrid.Tile tile : asked) {
          w.want(tile);
        }
        if (p.phase == Phase.LOADING && p.missing.isEmpty()) {
          dispatch(p, context);
        }
      }
    }
  }

  /**
   * The WMS tiles of any level that are held in memory over the box, finer or coarser than the one the posts need: a finer held tile
   * is used where it is held, a coarser one fills in while the tiles of the right level are on their way (ADR-0070 point 7, amended).
   * Tiles kept only in the plugin cache are not listed by ECore: they are read when they are the planned level's.
   */
  private void holdTiles(Pending p, WmsSource.@Nullable Info info, Planner.BoxRequest box) {
    if (info == null) {
      return;
    }
    for (int level : info.levels()) {
      List<WmsGrid.Tile> tiles = WmsGrid.tilesFor(info.crs(), level, box.west(), box.south(), box.east(), box.north(), info.bounds(), Planner.MAX_TILES);
      if (tiles == null) {
        continue;
      }
      for (WmsGrid.Tile tile : tiles) {
        GeoTiffResult.Raster held = cache.tile(tile);
        if (held != null) {
          p.tiles.putIfAbsent(new CellCache.WmsKey(tile), held);
        }
      }
    }
  }

  private void dispatchService(Pending p, WorkerContext<HeightsMsg> context) {
    Planner.BoxRequest box = p.box;
    Planner.BoxPlan plan = p.boxPlan;
    ServiceCall call = p.service;
    if (box == null || plan == null || call == null) {
      return;
    }
    if (p.loaded.isEmpty() && p.windows.isEmpty() && p.tiles.isEmpty()) {
      answerHeights(p, BoxHeights.none(p.id, box));
      return;
    }
    long remaining = Duration.between(now.get(), call.deadline()).toNanos();
    if (remaining <= 0) {
      finish(p); // the asker has had its TIMEOUT
      return;
    }
    HeightsJob job = new HeightsJob(box, List.copyOf(p.loaded.values()), List.copyOf(p.windows.values()), List.copyOf(p.tiles.values()), plan.spacingMetres(), Math.min(remaining, Viewshed.MAX_COMPUTE_NANOS));
    p.phase = Phase.COMPUTING; // loaded and waiting for a compute worker: a rebuild or a settings change leaves it be
    p.job = job;
    serviceQueue.add(p.id);
    pumpService(context);
  }

  /** Sends the queued service calls to the compute workers while one has room. */
  private void pumpService(WorkerContext<HeightsMsg> context) {
    while (!serviceQueue.isEmpty()) {
      int best = 0;
      for (int c = 1; c < computing.length; c++) {
        if (computing[c] < computing[best]) {
          best = c;
        }
      }
      if (computing[best] >= MAX_PER_COMPUTER) {
        return;
      }
      long id = serviceQueue.poll();
      Pending p = pendings.get(id);
      PointsJob points = p == null ? null : p.pointJob;
      if (p != null && points != null) {
        p.pointJob = null;
        Instant deadline = p.deadline;
        long left = deadline == null ? 0 : Duration.between(now.get(), deadline).minus(LOOKUP_MARGIN).toNanos();
        if (left <= 0) {
          fail(p, 503, "the heights took longer than the time they are given");
          continue;
        }
        PointsJob send = new PointsJob(points.points(), Math.min(left, points.budgetNanos()));
        computing[best]++;
        computingOn.put(id, best);
        context.<ComputeMsg, PointsComputed>ask(computers.get(best), replyTo -> new ComputeMsg.RunPoints(id, send, replyTo), Duration.ofSeconds(15), reply -> new HeightsMsg.PointsReply(id, reply));
        continue;
      }
      HeightsJob job = p == null ? null : p.job;
      if (job == null) {
        continue; // the call's deadline passed while it waited
      }
      p.job = null;
      ServiceCall call = p.service;
      if (call != null) {
        // the time that is left now, not when the call was queued
        long remaining = Duration.between(now.get(), call.deadline()).toNanos();
        if (remaining <= 0) {
          finish(p); // the asker has had its TIMEOUT
          continue;
        }
        job = new HeightsJob(job.box(), job.cells(), job.windows(), job.tiles(), job.spacingMetres(), Math.min(remaining, Viewshed.MAX_COMPUTE_NANOS));
      }
      HeightsJob send = job;
      computing[best]++;
      computingOn.put(id, best);
      context.<ComputeMsg, HeightsComputed>ask(computers.get(best), replyTo -> new ComputeMsg.RunHeights(id, send, replyTo), Duration.ofSeconds(60), reply -> new HeightsMsg.HeightsReply(id, reply));
    }
  }

  private void heightsReply(HeightsMsg.HeightsReply reply, WorkerContext<HeightsMsg> context) {
    Integer on = computingOn.remove(reply.requestId());
    if (on != null) {
      computing[on]--;
      pumpService(context);
    }
    Pending p = pendings.get(reply.requestId());
    if (p == null) {
      return; // the deadline passed already
    }
    switch (reply.reply()) {
      case Reply.Ok<HeightsComputed> ok -> {
        if (ok.value().outcome() == HeightsComputed.Outcome.DONE) {
          answerHeights(p, ok.value());
        } else {
          fail(p, 0, "the heights took longer to compute than the time left");
        }
      }
      case Reply.Failed<HeightsComputed> failed -> fail(p, 0, "the heights could not be computed: " + failed.reason());
      case Reply.TimedOut<HeightsComputed> timedOut -> fail(p, 0, "the heights were not computed in time");
    }
  }

  /**
   * The answer of a call: the grid's size as asked, the spacing of the finest source that gave a post its height ({@code null} when none
   * did), whether WMS tiles the box needs are still on their way, and whether some post has no height. The bytes are the posts.
   */
  private void answerHeights(Pending p, HeightsComputed computed) {
    Planner.BoxRequest box = p.box;
    ServiceCall call = p.service;
    if (box == null || call == null) {
      return;
    }
    WmsSource w = wms;
    boolean incomplete = p.fetching || (w != null && w.capabilitiesPending());
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("columns", JsonNumber.of(box.columns()));
    members.put("rows", JsonNumber.of(box.rows()));
    double spacing = computed.spacingMetres();
    members.put("spacingMetres", Double.isNaN(spacing) ? JsonNull.INSTANCE : JsonNumber.of(Math.rint(spacing * 1000) / 1000));
    members.put("incomplete", JsonBoolean.of(incomplete));
    members.put("partlyWithoutData", JsonBoolean.of(computed.partlyWithoutData())); // some post has no height, whatever the cause
    Bytes posts = computed.posts();
    finish(p);
    call.reply().reply(new ServiceData(JsonObject.of(members), posts));
  }

  // ---------------------------------------------------------------- the heights at some positions (function 18, GET /heights)

  /**
   * {@code GET /heights?at=…}: a login is all it needs (ASU A), and one lookup per user runs at a time. Each position takes its height as a
   * viewshed's point does: the finest source with data there, bilinear. Where the WMS covers a position, the tiles of its default level are
   * asked for and waited for until 2 s before the endpoint's timeout (as a height map waits); a position whose tile has not come takes the
   * next source's height. The fetches go only to the host in {@code wms.url} (ADR-0030): no request names a host.
   */
  private void lookup(EndpointRequest request, WorkerContext<HeightsMsg> context) {
    ResponseHandle response = request.response();
    List<double[]> points;
    try {
      points = Bodies.positions(request);
    } catch (BadRequest e) {
      response.respond(Bodies.error(400, e.getMessage()));
      return;
    }
    String user = request.user().id();
    if (lookups.containsKey(user)) {
      response.respond(Bodies.error(409, "a heights request is already running for you"));
      return;
    }
    Instant deadline = request.deadline() != null ? request.deadline() : now.get().plus(LOOKUP_TIMEOUT);
    long id = nextRequest++;
    Pending p = new Pending(id, user, response, points, deadline, System.nanoTime());
    pendings.put(id, p);
    lookups.put(user, id);
    Duration left = Duration.between(now.get(), deadline).minus(LOOKUP_MARGIN);
    p.timer = plugin.timers().once(left.compareTo(Timers.MIN_PERIOD) < 0 ? Timers.MIN_PERIOD : left, context.self(), new HeightsMsg.RequestTimeout(id));
    if (state != State.BUILDING) {
      plan(p, context); // with a folder that is not set or not readable the index is empty, and the WMS's kept tiles may still serve
    }
  }

  private void planLookup(Pending p, WorkerContext<HeightsMsg> context) {
    List<double[]> points = p.points;
    Instant deadline = p.deadline;
    if (points == null || deadline == null) {
      return;
    }
    WmsSource w = wms(context);
    WmsSource.Info info = w.info();
    List<Planner.Selection> plans = new ArrayList<>(points.size());
    Set<CellId> cells = new LinkedHashSet<>();
    Set<Planner.WindowRequest> windows = new LinkedHashSet<>();
    Set<WmsGrid.Tile> tiles = new LinkedHashSet<>();
    for (double[] point : points) {
      Planner.Selection selected = Planner.planPoint(index, info, point[0], point[1], partBytes);
      plans.add(selected);
      cells.addAll(selected.cells());
      windows.addAll(selected.windows());
      tiles.addAll(selected.tiles());
    }
    // what a login can make terrain read for one lookup is bounded by what its cache may hold: 64 positions in 64 cells are refused
    long bytes = 0;
    for (CellId id : cells) {
      bytes += index.header(id).expectedSize();
    }
    if (bytes > limits.cacheBytes()) {
      fail(p, 413, "the positions need " + (bytes >> 20) + " MB of height cells at once, at most " + (limits.cacheBytes() >> 20) + " MB: ask for fewer places");
      return;
    }
    p.pointPlans = List.copyOf(plans);
    p.phase = Phase.LOADING;
    loadLocal(p, List.copyOf(cells), List.copyOf(windows));
    // the tiles are noted as missing before any is asked for: an answer may come at once, and a request must not go on before all are noted
    List<WmsGrid.Tile> asked = new ArrayList<>();
    for (WmsGrid.Tile tile : tiles) {
      CellCache.WmsKey key = new CellCache.WmsKey(tile);
      GeoTiffResult.Raster held = cache.tile(tile);
      if (held != null) {
        p.tiles.put(key, held);
        continue;
      }
      p.missing.add(key);
      waiters.computeIfAbsent(key, k -> new ArrayList<>()).add(p.id);
      if (loading.add(key)) {
        asked.add(tile);
      }
    }
    if (p.missing.stream().anyMatch(k -> k instanceof CellCache.WmsKey)) {
      Duration wait = Duration.between(now.get(), deadline).minus(LOOKUP_WMS_MARGIN);
      Cancellable earlier = p.wmsTimer;
      if (earlier != null) {
        earlier.cancel();
      }
      p.wmsTimer = plugin.timers().once(wait.compareTo(Timers.MIN_PERIOD) < 0 ? Timers.MIN_PERIOD : wait, context.self(), new HeightsMsg.WmsDeadline(p.id));
    }
    pump(context);
    for (WmsGrid.Tile tile : asked) {
      w.want(tile);
    }
    if (p.phase == Phase.LOADING && p.missing.isEmpty()) {
      dispatch(p, context);
    }
  }

  /** All the sources a lookup waited for are here (or given up): each position gets its own, and the heights are computed on a compute worker. */
  private void dispatchLookup(Pending p, WorkerContext<HeightsMsg> context) {
    List<double[]> points = p.points;
    List<Planner.Selection> plans = p.pointPlans;
    if (points == null || plans == null) {
      return;
    }
    List<PointsJob.Point> job = new ArrayList<>(points.size());
    boolean any = false;
    for (int n = 0; n < points.size(); n++) {
      Planner.Selection selected = plans.get(n);
      List<DtedCell> cells = new ArrayList<>();
      for (CellId id : selected.cells()) {
        DtedCell cell = p.loaded.get(id.key());
        if (cell != null) {
          cells.add(cell);
        }
      }
      List<GeoTiffResult.Raster> windows = new ArrayList<>();
      for (Planner.WindowRequest request : selected.windows()) {
        GeoTiffResult.Raster window = p.windows.get(new CellCache.WindowKey(request.path(), request.region()));
        if (window != null) {
          windows.add(window);
        }
      }
      List<GeoTiffResult.Raster> tiles = new ArrayList<>();
      for (WmsGrid.Tile tile : selected.tiles()) {
        GeoTiffResult.Raster raster = p.tiles.get(new CellCache.WmsKey(tile));
        if (raster != null) {
          tiles.add(raster);
        }
      }
      PointsJob.Point point = new PointsJob.Point(points.get(n)[0], points.get(n)[1], cells, windows, tiles);
      any |= point.hasSources();
      job.add(point);
    }
    if (!any) {
      answerLookup(p, Collections.nCopies(points.size(), Double.NaN)); // no source has any of the positions
      return;
    }
    p.phase = Phase.COMPUTING;
    p.pointJob = new PointsJob(job, Viewshed.MAX_COMPUTE_NANOS);
    serviceQueue.add(p.id);
    pumpService(context);
  }

  private void pointsReply(HeightsMsg.PointsReply reply, WorkerContext<HeightsMsg> context) {
    Integer on = computingOn.remove(reply.requestId());
    if (on != null) {
      computing[on]--;
      pumpService(context);
    }
    Pending p = pendings.get(reply.requestId());
    if (p == null) {
      return; // timed out already
    }
    switch (reply.reply()) {
      case Reply.Ok<PointsComputed> ok -> {
        if (ok.value().outcome() == PointsComputed.Outcome.DONE) {
          answerLookup(p, ok.value().heights());
        } else {
          fail(p, 503, "the heights took longer than the time they are given");
        }
      }
      case Reply.Failed<PointsComputed> failed -> fail(p, 503, "the heights could not be computed: " + failed.reason());
      case Reply.TimedOut<PointsComputed> timedOut -> fail(p, 503, "the heights were not computed in time");
    }
  }

  /** The answer of a lookup: {@code {"heights": [h | null, …]}}, one for each position in order, in metres to a millimetre. */
  private void answerLookup(Pending p, List<Double> heights) {
    List<JsonValue> out = new ArrayList<>(heights.size());
    for (double h : heights) {
      out.add(Double.isNaN(h) ? JsonNull.INSTANCE : JsonNumber.of(round(h)));
    }
    finish(p);
    respond(p, HttpReply.json(200, JsonObject.of(Map.of("heights", new JsonArray(out)))));
  }

  // ---------------------------------------------------------------- viewsheds

  private void viewshed(EndpointRequest request, WorkerContext<HeightsMsg> context) {
    ResponseHandle response = request.response();
    Planner.Request wanted;
    try {
      JsonObject body = Bodies.object(request);
      double[] observer = Bodies.position(body, "observer");
      double observerHeight = Bodies.number(body, "observerHeight", 0, 1000, "m");
      double targetHeight = Bodies.number(body, "targetHeight", 0, 1000, "m");
      double range = Bodies.number(body, "maxRange", 100, limits.maxRange(), "m");
      if (Math.abs(observer[1]) + range / 110_574.0 > 89.5) {
        throw new BadRequest("a viewshed stays at least half a degree from a pole: the observer's latitude and the range reach " + Bodies.plain(Math.abs(observer[1]) + range / 110_574.0) + " degrees");
      }
      wanted = new Planner.Request(observer[0], observer[1], observerHeight, targetHeight, range);
    } catch (BadRequest e) {
      response.respond(Bodies.error(400, e.getMessage()));
      return;
    }
    admit(request, wanted, false, context);
  }

  /** {@code POST /heightmap} (function 10): checked as a viewshed is, then planned and computed the same way. */
  private void heightMap(EndpointRequest request, WorkerContext<HeightsMsg> context) {
    Planner.Request wanted;
    try {
      JsonObject body = Bodies.object(request);
      double[] centre = Bodies.position(body, "center");
      double radius = Bodies.number(body, "radius", 100, limits.maxRange(), "m");
      if (Math.abs(centre[1]) + radius / 110_574.0 > 89.5) {
        throw new BadRequest("a height map stays at least half a degree from a pole: the centre's latitude and the radius reach " + Bodies.plain(Math.abs(centre[1]) + radius / 110_574.0) + " degrees");
      }
      wanted = new Planner.Request(centre[0], centre[1], 0, 0, radius);
    } catch (BadRequest e) {
      request.response().respond(Bodies.error(400, e.getMessage()));
      return;
    }
    admit(request, wanted, true, context);
  }

  /** One viewshed or height map per user at a time (ADR-0049 point 7); then the request waits for the index, or is planned. */
  private void admit(EndpointRequest request, Planner.Request wanted, boolean heightMap, WorkerContext<HeightsMsg> context) {
    ResponseHandle response = request.response();
    String user = request.user().id();
    Long runningId = running.get(user);
    if (runningId != null) {
      Pending other = pendings.get(runningId);
      response.respond(Bodies.error(409, "a " + (other != null ? other.subject() : "viewshed") + " is already running for you"));
      return;
    }
    if (state == State.NOT_SET || state == State.NOT_READABLE || state == State.NO_FOLDERS) {
      response.respond(Bodies.error(503, unavailable()));
      return;
    }
    long id = nextRequest++;
    Pending p = new Pending(id, user, response, wanted, System.nanoTime(), heightMap);
    pendings.put(id, p);
    running.put(user, id);
    p.timer = plugin.timers().once(Duration.ofSeconds(limits.timeoutSeconds()), context.self(), new HeightsMsg.RequestTimeout(id));
    if (state == State.READY) {
      plan(p, context);
    }
  }

  /** The cells and windows a request needs: those held are taken, the others are queued to be read, and the request waits for them. */
  private void loadLocal(Pending p, List<CellId> cells, List<Planner.WindowRequest> windows) {
    for (CellId id : cells) {
      long key = id.key();
      DtedCell cached = cache.get(key);
      if (cached != null) {
        p.loaded.put(key, cached);
        continue;
      }
      p.missing.add(key);
      waiters.computeIfAbsent(key, k -> new ArrayList<>()).add(p.id);
      if (loading.add(key)) {
        queue.add(Work.cell(index.path(id), id, index.header(id).expectedSize(), CELL_TIMEOUT));
      }
    }
    for (Planner.WindowRequest w : windows) {
      CellCache.WindowKey key = new CellCache.WindowKey(w.path(), w.region());
      GeoTiffResult.Raster cached = cache.window(w.path(), w.region());
      if (cached != null) {
        p.windows.put(key, cached);
        continue;
      }
      if (geoTiffUnavailable) {
        p.unreadable++;
        continue;
      }
      p.missing.add(key);
      waiters.computeIfAbsent(key, k -> new ArrayList<>()).add(p.id);
      if (loading.add(key)) {
        queue.add(Work.tiffWindow(w.path(), w.region(), WINDOW_TIMEOUT));
      }
    }
  }

  private void plan(Pending p, WorkerContext<HeightsMsg> context) {
    if (p.service != null) {
      planService(p, context);
      return;
    }
    if (p.points != null) {
      planLookup(p, context);
      return;
    }
    Planner.Request wanted = p.request;
    if (wanted == null) {
      return;
    }
    switch (Planner.plan(index, wms(context).info(), wanted, limits, p.heightMap ? Planner.Subject.HEIGHT_MAP : Planner.Subject.VIEWSHED, partBytes)) {
      case Planner.Refused refused -> fail(p, refused.status(), refused.message());
      case Planner.Planned planned -> {
        p.plan = planned.plan();
        p.phase = Phase.LOADING;
        loadLocal(p, planned.plan().cells(), planned.plan().windows());
        // the tiles are noted as missing before any is asked for: an answer may come at once, and a request must not go on before all are noted
        List<WmsGrid.Tile> asked = new ArrayList<>();
        for (WmsGrid.Tile tile : planned.plan().tiles()) {
          CellCache.WmsKey key = new CellCache.WmsKey(tile);
          GeoTiffResult.Raster cached = cache.tile(tile);
          if (cached != null) {
            p.tiles.put(key, cached);
            continue;
          }
          p.missing.add(key);
          waiters.computeIfAbsent(key, k -> new ArrayList<>()).add(p.id);
          if (loading.add(key)) {
            asked.add(tile);
          }
        }
        if (p.missing.stream().anyMatch(k -> k instanceof CellCache.WmsKey)) {
          long wait = Duration.ofSeconds(limits.timeoutSeconds() - 2).toNanos() - (System.nanoTime() - p.startedNanos);
          p.wmsTimer = plugin.timers().once(Duration.ofNanos(Math.max(500_000_000L, wait)), context.self(), new HeightsMsg.WmsDeadline(p.id));
        }
        pump(context);
        for (WmsGrid.Tile tile : asked) {
          wms(context).want(tile);
        }
        if (p.phase == Phase.LOADING && p.missing.isEmpty()) {
          dispatch(p, context);
        }
      }
    }
  }

  private void dispatch(Pending p, WorkerContext<HeightsMsg> context) {
    Planner.Plan plan = p.plan;
    if (p.phase != Phase.LOADING) {
      return;
    }
    if (p.service != null) {
      dispatchService(p, context);
      return;
    }
    if (p.points != null) {
      dispatchLookup(p, context);
      return;
    }
    if (plan == null || (p.loaded.isEmpty() && p.windows.isEmpty() && p.tiles.isEmpty())) {
      fail(p, 503, "none of the height cells could be read");
      return;
    }
    long remaining = Duration.ofSeconds(limits.timeoutSeconds()).toNanos() - (System.nanoTime() - p.startedNanos);
    long budget = Math.max(1_000_000_000L, Math.min(remaining, Viewshed.MAX_COMPUTE_NANOS));
    ViewshedJob job = new ViewshedJob(plan.params(), List.copyOf(p.loaded.values()), List.copyOf(p.windows.values()), List.copyOf(p.tiles.values()), plan.spacingMetres(), budget);
    int best = 0;
    for (int c = 1; c < computing.length; c++) {
      if (computing[c] < computing[best]) {
        best = c;
      }
    }
    computing[best]++;
    computingOn.put(p.id, best);
    p.phase = Phase.COMPUTING;
    long id = p.id;
    if (p.heightMap) {
      context.<ComputeMsg, MapComputed>ask(computers.get(best), replyTo -> new ComputeMsg.RunMap(id, job, replyTo), Duration.ofMinutes(5), reply -> new HeightsMsg.MapReply(id, reply));
    } else {
      context.<ComputeMsg, Computed>ask(computers.get(best), replyTo -> new ComputeMsg.Run(id, job, replyTo), Duration.ofMinutes(5), reply -> new HeightsMsg.ComputeReply(id, reply));
    }
  }

  private void mapReply(HeightsMsg.MapReply reply, WorkerContext<HeightsMsg> context) {
    Integer on = computingOn.remove(reply.requestId());
    if (on != null) {
      computing[on]--;
      pumpService(context);
    }
    Pending p = pendings.get(reply.requestId());
    if (p == null) {
      return; // timed out already
    }
    switch (reply.reply()) {
      case Reply.Ok<MapComputed> ok -> {
        MapComputed c = ok.value();
        switch (c.outcome()) {
          case DONE -> answerMap(p, c);
          case TIMED_OUT -> fail(p, 503, "the height map took longer than " + limits.timeoutSeconds() + " seconds");
          case NO_DATA -> fail(p, 404, "there is no height data inside the circle");
        }
      }
      case Reply.Failed<MapComputed> failed -> fail(p, 503, "the height map could not be computed: " + failed.reason());
      case Reply.TimedOut<MapComputed> timedOut -> fail(p, 503, "the height map was not answered in time");
    }
  }

  /**
   * The answer of a height map: the bands from the lowest, each with its index and its lowest and
   * highest height (the span divided evenly), the highest point, the lowest height, and what a viewshed's answer has.
   */
  private void answerMap(Pending p, MapComputed c) {
    Planner.Plan plan = p.plan;
    if (plan == null) {
      fail(p, 503, "the height map has no plan");
      return;
    }
    List<JsonValue> notes = new ArrayList<>();
    for (String note : plan.notes()) {
      notes.add(JsonString.of(note));
    }
    if (c.simplified() > 0) {
      notes.add(JsonString.of("The bands were simplified to " + (1 << c.simplified()) + " cells to fit the map's limits."));
    }
    if (c.leftOut() > 0) {
      notes.add(JsonString.of(c.leftOut() + " of the smallest areas were left out to fit the map's limits."));
    }
    if (p.unreadable > 0) {
      notes.add(JsonString.of(p.unreadable + " height cells could not be read."));
    }
    int count = c.bands().size();
    double span = c.highest() - c.lowest();
    List<JsonValue> bands = new ArrayList<>(count);
    for (int b = 0; b < count; b++) {
      Map<String, JsonValue> band = new LinkedHashMap<>();
      band.put("index", JsonNumber.of(b));
      band.put("lowest", JsonNumber.of(round(c.lowest() + span * b / count)));
      band.put("highest", JsonNumber.of(round(b == count - 1 ? c.highest() : c.lowest() + span * (b + 1) / count)));
      band.put("areas", c.bands().get(b));
      bands.add(JsonObject.of(band));
    }
    Map<String, JsonValue> highest = new LinkedHashMap<>();
    highest.put("position", c.highestPosition());
    highest.put("height", JsonNumber.of(round(c.highest())));
    long millis = (System.nanoTime() - p.startedNanos) / 1_000_000;
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("bands", new JsonArray(bands));
    members.put("highest", JsonObject.of(highest));
    members.put("lowest", JsonNumber.of(round(c.lowest())));
    sourceMembers(members, p, plan, c.partlyFromCoarser());
    members.put("heightCells", JsonNumber.of(plan.nodes()));
    members.put("simplified", JsonNumber.of(c.simplified()));
    members.put("leftOut", JsonNumber.of(c.leftOut()));
    members.put("positions", JsonNumber.of(c.positions()));
    members.put("partlyWithoutData", JsonBoolean.of(c.partlyWithoutData() || p.unreadable > 0));
    members.put("millis", JsonNumber.of(millis));
    members.put("notes", new JsonArray(notes));
    finish(p);
    respond(p, HttpReply.json(200, JsonObject.of(members)));
  }

  /**
   * What the answer says about the data it came from: the DTED level the raster was planned at (null for
   * a GeoTIFF file), the source in words, the raster's ground spacing, how many files and cells were read
   * and whether some ground took its height from a coarser source (function 13).
   */
  private void sourceMembers(Map<String, JsonValue> members, Pending p, Planner.Plan plan, boolean partlyFromCoarser) {
    Integer level = plan.level();
    members.put("level", level == null ? JsonNull.INSTANCE : JsonNumber.of(level));
    members.put("source", JsonString.of(plan.source()));
    members.put("spacing", JsonNumber.of(Math.rint(plan.spacingMetres() * 10) / 10));
    Set<String> files = new HashSet<>();
    for (CellCache.WindowKey key : p.windows.keySet()) {
      files.add(key.path());
    }
    members.put("cells", JsonNumber.of(p.loaded.size() + files.size()));
    members.put("partlyFromCoarser", JsonBoolean.of(partlyFromCoarser));
    // the WMS (function 16): tiles read, and whether some ground lacked its tiles while the WMS was on
    members.put("wmsTiles", JsonNumber.of(p.tiles.size()));
    WmsSource w = wms;
    members.put("partlyWithoutWmsHeights", JsonBoolean.of(w != null && w.enabled() && (p.wmsMissed > 0 || p.wmsLate)));
  }

  /** A height in metres to a millimetre: bilinear heights between samples are not whole, and the answer need not say 412.0000001. */
  private static double round(double metres) {
    return Math.rint(metres * 1000) / 1000;
  }

  private void computeReply(HeightsMsg.ComputeReply reply, WorkerContext<HeightsMsg> context) {
    Integer on = computingOn.remove(reply.requestId());
    if (on != null) {
      computing[on]--;
      pumpService(context);
    }
    Pending p = pendings.get(reply.requestId());
    if (p == null) {
      return; // timed out already
    }
    switch (reply.reply()) {
      case Reply.Ok<Computed> ok -> {
        Computed c = ok.value();
        switch (c.outcome()) {
          case DONE -> answer(p, c);
          case TIMED_OUT -> fail(p, 503, "the viewshed took longer than " + limits.timeoutSeconds() + " seconds");
          case NO_OBSERVER_DATA -> fail(p, 404, "there is no height data at the observer's point");
        }
      }
      case Reply.Failed<Computed> failed -> fail(p, 503, "the viewshed could not be computed: " + failed.reason());
      case Reply.TimedOut<Computed> timedOut -> fail(p, 503, "the viewshed was not answered in time");
    }
  }

  private void answer(Pending p, Computed c) {
    Planner.Plan plan = p.plan;
    if (plan == null) {
      fail(p, 503, "the viewshed has no plan");
      return;
    }
    List<JsonValue> notes = new ArrayList<>();
    for (String note : plan.notes()) {
      notes.add(JsonString.of(note));
    }
    if (c.simplified() > 0) {
      notes.add(JsonString.of("The areas were simplified to " + (1 << c.simplified()) + " cells to fit the map's limits."));
    }
    if (c.leftOut() > 0) {
      notes.add(JsonString.of(c.leftOut() + " of the smallest areas were left out to fit the map's limits."));
    }
    if (p.unreadable > 0) {
      notes.add(JsonString.of(p.unreadable + " height cells could not be read."));
    }
    long millis = (System.nanoTime() - p.startedNanos) / 1_000_000;
    Map<String, JsonValue> members = new LinkedHashMap<>();
    members.put("areas", c.areas());
    sourceMembers(members, p, plan, c.partlyFromCoarser());
    members.put("heightCells", JsonNumber.of(plan.nodes()));
    members.put("simplified", JsonNumber.of(c.simplified()));
    members.put("leftOut", JsonNumber.of(c.leftOut()));
    members.put("positions", JsonNumber.of(c.positions()));
    members.put("partlyWithoutData", JsonBoolean.of(c.partlyWithoutData() || p.unreadable > 0));
    members.put("millis", JsonNumber.of(millis));
    members.put("notes", new JsonArray(notes));
    finish(p);
    respond(p, HttpReply.json(200, JsonObject.of(members)));
  }

  private void requestTimeout(long requestId) {
    Pending p = pendings.get(requestId);
    if (p == null) {
      return;
    }
    if (p.service != null) {
      finish(p); // the deadline is the asker's: ECore has answered it TIMEOUT, and an answer now would be dropped
      return;
    }
    if (p.points != null) {
      fail(p, 503, "the heights took longer than the time they are given");
      return;
    }
    fail(p, 503, "the " + p.subject() + " took longer than " + limits.timeoutSeconds() + " seconds");
  }

  private void fail(Pending p, int status, String message) {
    finish(p);
    ServiceCall call = p.service;
    if (call != null) {
      call.reply().fail(message);
      return;
    }
    respond(p, Bodies.error(status, message));
  }

  private static void respond(Pending p, HttpReply reply) {
    ResponseHandle response = p.response;
    if (response != null) {
      response.respond(reply);
    }
  }

  /** Forgets a request: its timer, its place among the waiters and the user's running mark. */
  private void finish(Pending p) {
    pendings.remove(p.id);
    running.remove(p.user, p.id);
    lookups.remove(p.user, p.id);
    Cancellable timer = p.timer;
    if (timer != null) {
      timer.cancel();
    }
    Cancellable wmsTimer = p.wmsTimer;
    if (wmsTimer != null) {
      wmsTimer.cancel();
    }
    for (Object key : p.missing) {
      List<Long> waiting = waiters.get(key);
      if (waiting != null) {
        waiting.remove(Long.valueOf(p.id));
        if (waiting.isEmpty()) {
          waiters.remove(key);
        }
      }
    }
    p.missing.clear();
  }

  // ---------------------------------------------------------------- status

  private JsonObject statusJson() {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    String name = switch (state) {
      case BUILDING -> "building";
      case READY -> "ready";
      case NOT_SET -> "notSet";
      case NOT_READABLE -> "notReadable";
      case NO_FOLDERS -> "noFolders";
    };
    members.put("state", JsonString.of(name));
    members.put("reason", JsonString.of(stateReason));
    members.put("cells", JsonNumber.of(index.total()));
    Map<String, JsonValue> levels = new LinkedHashMap<>();
    for (int level = 2; level >= 0; level--) {
      levels.put(Integer.toString(level), JsonNumber.of(index.count(level)));
    }
    members.put("levels", JsonObject.of(levels));
    members.put("skipped", JsonNumber.of(index.skipped()));
    members.put("geoTiffFiles", JsonNumber.of(index.tiffCount()));
    if (index.tiffCount() > 0) {
      members.put("geoTiffFinest", JsonNumber.of(Math.rint(index.finestTiffSpacing() * 10) / 10));
    }
    members.put("geoTiffUnavailable", JsonBoolean.of(geoTiffUnavailable));
    double[] area = index.area();
    if (area != null) {
      Map<String, JsonValue> box = new LinkedHashMap<>();
      box.put("west", JsonNumber.of(area[0]));
      box.put("south", JsonNumber.of(area[1]));
      box.put("east", JsonNumber.of(area[2]));
      box.put("north", JsonNumber.of(area[3]));
      members.put("area", JsonObject.of(box));
    }
    WmsSource w = wms;
    if (w != null) {
      members.put("wms", w.statusJson());
    }
    members.put("cacheCells", JsonNumber.of(cache.size()));
    members.put("cacheBytes", JsonNumber.of(cache.bytes()));
    members.put("running", JsonNumber.of(running.size()));
    return JsonObject.of(members);
  }
}
