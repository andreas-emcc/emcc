package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.PluginState;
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
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.Reply;
import dev.emcc.sdk.worker.WorkerContext;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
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
    final ResponseHandle response;
    final Planner.Request request;
    final long startedNanos;
    /** A height map (function 10), else a viewshed. */
    final boolean heightMap;
    final Map<Long, DtedCell> loaded = new HashMap<>();
    final Map<CellCache.WindowKey, GeoTiffResult.Raster> windows = new HashMap<>();
    /** What the request still waits for: a DTED cell's key ({@code Long}) or a GeoTIFF window ({@link CellCache.WindowKey}). */
    final Set<Object> missing = new HashSet<>();
    Phase phase = Phase.WAITING_FOR_INDEX;
    Planner.@Nullable Plan plan;
    @Nullable Cancellable timer;
    int unreadable;

    Pending(long id, String user, ResponseHandle response, Planner.Request request, long startedNanos, boolean heightMap) {
      this.id = id;
      this.user = user;
      this.response = response;
      this.request = request;
      this.startedNanos = startedNanos;
      this.heightMap = heightMap;
    }

    /** What the request is, for the words of an answer. */
    String subject() {
      return heightMap ? "height map" : "viewshed";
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
  private int inFlight;
  private int inFlightCurrent;
  private boolean busyWait;
  private Duration retryDelay = RETRY_DELAY;
  private final Set<Object> loading = new HashSet<>();
  private final Map<Object, List<Long>> waiters = new HashMap<>();
  private final Map<Long, Pending> pendings = new LinkedHashMap<>();
  private final Map<String, Long> running = new HashMap<>();
  private long nextRequest = 1;

  Heights(PluginContext plugin, @Nullable LocalFolder folder, List<WorkerRef<ComputeMsg>> computers) {
    this(plugin, folder, computers, Planner.PART_BYTES);
  }

  /** As above, splitting a GeoTIFF window into parts of at most {@code partBytes} (a test makes them small). */
  Heights(PluginContext plugin, @Nullable LocalFolder folder, List<WorkerRef<ComputeMsg>> computers, int partBytes) {
    this.partBytes = partBytes;
    this.plugin = plugin;
    this.folder = folder;
    this.computers = List.copyOf(computers);
    this.computing = new int[computers.size()];
    this.limits = Limits.read(plugin.settings());
    this.cache = new CellCache(limits.cacheBytes());
  }

  @Override
  public void handle(HeightsMsg message, WorkerContext<HeightsMsg> context) {
    switch (message) {
      case HeightsMsg.Begin begin -> {
        limits = Limits.read(plugin.settings());
        cache.setLimit(limits.cacheBytes());
        rebuild(context);
      }
      case HeightsMsg.SettingsChanged changed -> settingsChanged(Limits.read(changed.settings()), context);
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
      case HeightsMsg.ComputeReply reply -> computeReply(reply, context);
      case HeightsMsg.MapReply reply -> mapReply(reply, context);
      case HeightsMsg.RequestTimeout timeout -> requestTimeout(timeout.requestId());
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
        p.missing.clear();
        p.unreadable = 0;
        p.plan = null;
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
        if (p.phase != Phase.COMPUTING) {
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
      case BUILDING -> plugin.status().set(PluginState.OK, "Height data: indexing");
      case NOT_SET -> plugin.status().set(PluginState.OK, "Height folder not set");
      case NOT_READABLE -> plugin.status().set(PluginState.DEGRADED, "Height folder not readable" + (stateReason.isBlank() ? "" : ": " + stateReason));
      case NO_FOLDERS -> plugin.status().set(PluginState.DEGRADED, "Height folder not readable: ECore does not provide local folders yet");
      case READY -> {
        String skipped = index.skipped() == 0 ? "" : "; " + index.skipped() + " files skipped, see the log";
        String tiffs = index.tiffCount() == 0 ? "" : ", " + index.tiffCount() + " GeoTIFF " + (index.tiffCount() == 1 ? "file" : "files") + " (finest " + GeoFile.spacing(index.finestTiffSpacing()) + ")";
        String newer = geoTiffUnavailable ? "; GeoTIFF needs a newer emcc" : "";
        // A readable folder with no cells is OK (owner, SC A, 2026-11-12): the release ships an empty one.
        // Only a folder that is not set or not readable is an error.
        plugin.status().set(
            PluginState.OK,
            "Height data: " + index.total() + " cells (level 2: " + index.count(2) + ", level 1: " + index.count(1) + ", level 0: " + index.count(0) + ")" + tiffs + skipped + newer);
      }
    }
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
      if (p.phase != Phase.LOADING || plan == null || plan.windows().stream().noneMatch(w -> w.path().equals(path))) {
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
      p.unreadable = 0;
      p.plan = null;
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

  private void plan(Pending p, WorkerContext<HeightsMsg> context) {
    switch (Planner.plan(index, p.request, limits, p.heightMap ? Planner.Subject.HEIGHT_MAP : Planner.Subject.VIEWSHED, partBytes)) {
      case Planner.Refused refused -> fail(p, refused.status(), refused.message());
      case Planner.Planned planned -> {
        p.plan = planned.plan();
        p.phase = Phase.LOADING;
        for (CellId id : planned.plan().cells()) {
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
        for (Planner.WindowRequest w : planned.plan().windows()) {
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
        pump(context);
        if (p.missing.isEmpty()) {
          dispatch(p, context);
        }
      }
    }
  }

  private void dispatch(Pending p, WorkerContext<HeightsMsg> context) {
    Planner.Plan plan = p.plan;
    if (plan == null || (p.loaded.isEmpty() && p.windows.isEmpty())) {
      fail(p, 503, "none of the height cells could be read");
      return;
    }
    long remaining = Duration.ofSeconds(limits.timeoutSeconds()).toNanos() - (System.nanoTime() - p.startedNanos);
    long budget = Math.max(1_000_000_000L, Math.min(remaining, Viewshed.MAX_COMPUTE_NANOS));
    ViewshedJob job = new ViewshedJob(plan.params(), List.copyOf(p.loaded.values()), List.copyOf(p.windows.values()), plan.spacingMetres(), budget);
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
    p.response.respond(HttpReply.json(200, JsonObject.of(members)));
  }

  /**
   * What the answer says about the data it came from: the DTED level the raster was planned at (null for
   * a GeoTIFF file), the source in words, the raster's ground spacing, how many files and cells were read
   * and whether some ground took its height from a coarser source (function 13).
   */
  private static void sourceMembers(Map<String, JsonValue> members, Pending p, Planner.Plan plan, boolean partlyFromCoarser) {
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
  }

  /** A height in metres to a millimetre: bilinear heights between samples are not whole, and the answer need not say 412.0000001. */
  private static double round(double metres) {
    return Math.rint(metres * 1000) / 1000;
  }

  private void computeReply(HeightsMsg.ComputeReply reply, WorkerContext<HeightsMsg> context) {
    Integer on = computingOn.remove(reply.requestId());
    if (on != null) {
      computing[on]--;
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
    p.response.respond(HttpReply.json(200, JsonObject.of(members)));
  }

  private void requestTimeout(long requestId) {
    Pending p = pendings.get(requestId);
    if (p != null) {
      fail(p, 503, "the " + p.subject() + " took longer than " + limits.timeoutSeconds() + " seconds");
    }
  }

  private void fail(Pending p, int status, String message) {
    finish(p);
    p.response.respond(Bodies.error(status, message));
  }

  /** Forgets a request: its timer, its place among the waiters and the user's running mark. */
  private void finish(Pending p) {
    pendings.remove(p.id);
    running.remove(p.user, p.id);
    Cancellable timer = p.timer;
    if (timer != null) {
      timer.cancel();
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
    members.put("cacheCells", JsonNumber.of(cache.size()));
    members.put("cacheBytes", JsonNumber.of(cache.bytes()));
    members.put("running", JsonNumber.of(running.size()));
    return JsonObject.of(members);
  }
}
