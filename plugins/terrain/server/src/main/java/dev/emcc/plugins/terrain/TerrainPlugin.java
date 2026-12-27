package dev.emcc.plugins.terrain;

import dev.emcc.sdk.Permissions;
import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.http.Endpoint;
import dev.emcc.sdk.worker.Overflow;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * The entry class ({@code server.entryClass} in {@code plugin.json}): the terrain tools' server part
 * (ADR-0049, T-142).
 *
 * <ul>
 *   <li>{@code range}: {@code POST /range}, range and bearing by the SDK's geodesy;
 *   <li>{@code heights}: owns the index of DTED cells and GeoTIFF files (M10), the cache and who is computing; {@code POST
 *       /viewshed}, {@code POST /heightmap} (M7, T-166) and {@code GET /status};
 *   <li>{@code viewshed-1}, {@code viewshed-2}: compute workers that run the line of sight, the height map and the posts of the service
 *       {@code terrain.heights} (M12, function 15), which {@code heights} serves from {@link #start}.
 * </ul>
 *
 * Every endpoint needs {@value #PERMISSION}, except {@code GET /heights} (M12, function 18: a login only, ASU A), and {@code POST /wms/capabilities} and
 * {@code GET /wms/source}, which need {@code settings.admin}. No request names a path or a file: the folder comes from
 * the settings only (ADR-0030).
 */
public final class TerrainPlugin implements Plugin {

  /** The permission both tools and every endpoint need (A2). */
  static final String PERMISSION = "plugin.terrain.use";

  /** The id of the folder in the manifest's {@code folders}. */
  static final String FOLDER = "heights";

  /** How many viewsheds may be computed at once, on ECore's bounded pool of compute threads. */
  private static final int COMPUTE_WORKERS = 2;

  /** The longest ECore waits for an answer: the SDK's limit, a little over the longest {@code timeoutSeconds} setting (55). */
  private static final Duration VIEWSHED_TIMEOUT = Duration.ofSeconds(60);

  /** How long ECore waits for a {@code GET /heights} (function 18): the SDK's default, which the brief names ("until 2 s before its 10 s timeout"). */
  private static final Duration LOOKUP_TIMEOUT = Heights.LOOKUP_TIMEOUT;

  /** The service's name in the manifest's {@code serverServices.provides}: {@code terrain.heights} (function 15). */
  static final String HEIGHTS_SERVICE = "heights";

  private @Nullable WorkerRef<HeightsMsg> heights;
  private @Nullable PluginContext context;
  private final UnaryOperator<LocalFolder> wrap;
  private final int partBytes;
  private final Supplier<Instant> now;

  /** ECore creates the plugin by this constructor. */
  public TerrainPlugin() {
    this(folder -> folder, Planner.PART_BYTES, Instant::now);
  }

  /**
   * For tests: {@code wrap} decorates the folder the plugin reads (to record its calls, or to make
   * the GeoTIFF calls fail) and {@code partBytes} sets how large a window read is before it is split.
   */
  TerrainPlugin(UnaryOperator<LocalFolder> wrap, int partBytes) {
    this(wrap, partBytes, Instant::now);
  }

  /** As above, with a clock: a test's is virtual, so that the WMS server's back-off can be advanced (function 14). */
  TerrainPlugin(UnaryOperator<LocalFolder> wrap, int partBytes, Supplier<Instant> now) {
    this.wrap = wrap;
    this.partBytes = partBytes;
    this.now = now;
  }

  @Override
  public void init(PluginContext context) {
    List<WorkerRef<ComputeMsg>> computers = new ArrayList<>();
    for (int i = 1; i <= COMPUTE_WORKERS; i++) {
      computers.add(context.workers().spawn(
          WorkerSpec.of("viewshed-" + i, ComputeMsg.class, ViewshedWorker::new)
              .compute(true)
              .budget(Duration.ofSeconds(60))
              .mailbox(10, Overflow.dropNewest())));
    }
    LocalFolder raw = folderOrNull(context);
    LocalFolder folder = raw == null ? null : wrap.apply(raw);
    WorkerRef<HeightsMsg> worker = context.workers().spawn(
        WorkerSpec.of("heights", HeightsMsg.class, () -> new Heights(context, folder, computers, partBytes, now)).mailbox(1_000, Overflow.dropNewest()));
    WorkerRef<RangeMsg> range = context.workers().spawn(
        WorkerSpec.of("range", RangeMsg.class, RangeWorker::new).mailbox(100, Overflow.dropNewest()));
    heights = worker;
    this.context = context;

    context.endpoints().register(Endpoint.post("/range").requires(PERMISSION).maxBody(4_096), range, RangeMsg.Range::new);
    context.endpoints().register(Endpoint.post("/viewshed").requires(PERMISSION).maxBody(4_096).timeout(VIEWSHED_TIMEOUT), worker, HeightsMsg.Viewshed::new);
    context.endpoints().register(Endpoint.post("/heightmap").requires(PERMISSION).maxBody(4_096).timeout(VIEWSHED_TIMEOUT), worker, HeightsMsg.HeightMap::new);
    context.endpoints().register(Endpoint.get("/status").requires(PERMISSION), worker, HeightsMsg.Status::new);
    // M12 (function 17): an admin asks the saved WMS server for its layers, and reads the source's state; both read the admin's server
    context.endpoints().register(Endpoint.post("/wms/capabilities").requires(Permissions.SETTINGS_ADMIN).maxBody(1_024).timeout(Duration.ofSeconds(30)), worker, HeightsMsg.WmsCapabilitiesAsk::new);
    context.endpoints().register(Endpoint.get("/wms/source").requires(Permissions.SETTINGS_ADMIN), worker, HeightsMsg.WmsSourceAsk::new);
    // M12 (function 18): the heights at up to 64 positions for the settings form's position field; a login is all it needs (ASU A, G12)
    context.endpoints().register(Endpoint.get("/heights").timeout(LOOKUP_TIMEOUT), worker, HeightsMsg.Lookup::new);
    context.subscribeSettings(worker, HeightsMsg.SettingsChanged::new);
  }

  @Override
  public void start() {
    WorkerRef<HeightsMsg> worker = heights;
    if (worker != null) {
      worker.send(new HeightsMsg.Begin());
      serveHeights(worker);
    }
  }

  /** The service {@code terrain.heights} is up from here on (function 15); an ECore without server services serves range and viewsheds as before. */
  private void serveHeights(WorkerRef<HeightsMsg> worker) {
    PluginContext c = context;
    if (c == null) {
      return;
    }
    try {
      c.services().serve(HEIGHTS_SERVICE, worker, HeightsMsg.Call::new);
    } catch (UnsupportedOperationException e) {
      c.log().warn("ECore does not provide server services yet: the service terrain.heights is not served");
    }
  }

  @Override
  public void stop() {
    // Nothing to stop: ECore stops the workers and the timers.
  }

  /** The folder, or {@code null} while ECore does not provide local folders (SDK 1.4.0 part 6): the plugin then reports it and serves range and bearing. */
  private static @Nullable LocalFolder folderOrNull(PluginContext context) {
    try {
      return context.folders().folder(FOLDER);
    } catch (UnsupportedOperationException e) {
      context.log().warn("ECore does not provide local folders yet: viewsheds are unavailable");
      return null;
    }
  }
}
