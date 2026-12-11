package dev.emcc.plugins.uavsimulation;

import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.channel.ChannelRef;
import dev.emcc.sdk.channel.ChannelSpec;
import dev.emcc.sdk.http.Endpoint;
import dev.emcc.sdk.worker.Overflow;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The entry class ({@code server.entryClass} in {@code plugin.json}): a simulated camera on a
 * simulated track (ADR-0059, brief {@code docs/plugins/briefs/uav-simulation.md}).
 *
 * <p>One worker, {@code cameras}, owns the cameras. It follows its cameras' platforms and targets in
 * Simulation by id through one store subscription of its own (M10's V6, brief function 20), and runs
 * one timer per running camera. The plugin creates no thread of its own
 * (rule C1). It watches the output channels and sends each running camera's poses to the one the
 * camera chose, as {@code fmv.camera-pose} items (brief section 4 and function 9). It offers one
 * channel of its own, {@code camera-control}, whose items point its Controlled cameras (M11, functions 26 to 29).
 */
public final class UavSimulationPlugin implements Plugin {

  /** Store updates and document answers are always delivered; this bounds ticks and requests. */
  static final int MAILBOX = 10_000;

  /** The worker answers from what it holds, so an answer comes at once unless it is busy. */
  static final Duration ENDPOINT_TIMEOUT = Duration.ofSeconds(5);

  /** M11 (brief function 26): the camera-control channel's kind, which this plugin declares in its manifest. */
  static final String CONTROL_KIND = "uav-simulation.camera-control";

  /** Function 27: the camera-control channel's link name, so its id is {@code uav-simulation/camera-control}. */
  static final String CONTROL_LINK = "camera-control";

  /** A camera's settings are well under 2 KB. */
  static final int BODY = 16 * 1024;

  private final Clock clock;
  private @Nullable PluginContext context;
  private @Nullable WorkerRef<CameraMsg> worker;
  private @Nullable Cancellable outputs;
  private @Nullable ChannelRef control;

  /** ECore creates the plugin with this constructor; ECore's clock is the JVM's UTC clock (B6). */
  public UavSimulationPlugin() {
    this(Clock.systemUTC());
  }

  UavSimulationPlugin(Clock clock) {
    this.clock = clock;
  }

  @Override
  public void init(PluginContext context) {
    this.context = context;
    WorkerRef<CameraMsg> cameras = context.workers().spawn(
        WorkerSpec.of("cameras", CameraMsg.class, () -> new CameraWorker(context, clock)).mailbox(MAILBOX, Overflow.dropNewest()));
    this.worker = cameras;
    // Brief function 13: every endpoint names its permission, which ECore checks (overview 4.4).
    context.endpoints().register(Endpoint.get("/cameras").requires(CameraWorker.VIEW).timeout(ENDPOINT_TIMEOUT), cameras, CameraMsg.Get::new);
    // M10's V4 (function 18): the web part reads it twice a second while it draws the fields of view.
    context.endpoints().register(Endpoint.get("/footprints").requires(CameraWorker.VIEW).timeout(ENDPOINT_TIMEOUT), cameras, CameraMsg.Footprints::new);
    // M10's V5 (function 19): the cameras' file. ECore takes the first registered path that matches, so
    // /cameras/import comes before /cameras/{id} (a camera's id is a UUID, never "import").
    context.endpoints().register(Endpoint.get("/cameras/export").requires(CameraWorker.EDIT).timeout(ENDPOINT_TIMEOUT), cameras, CameraMsg.Export::new);
    context.endpoints().register(Endpoint.post("/cameras/import").requires(CameraWorker.EDIT).timeout(ENDPOINT_TIMEOUT).maxBody(Endpoint.MAX_BODY),
        cameras, CameraMsg.Import::new);
    // M11's V2 (function 33): a scenario's cameras, at most 1 MiB, before /cameras/{id} as the import is.
    context.endpoints().register(Endpoint.post("/cameras/scenario").requires(CameraWorker.EDIT).timeout(ENDPOINT_TIMEOUT).maxBody(Endpoint.MAX_BODY),
        cameras, CameraMsg.Scenario::new);
    context.endpoints().register(post("/cameras", CameraWorker.EDIT), cameras, CameraMsg.Create::new);
    context.endpoints().register(post("/cameras/{id}", CameraWorker.EDIT), cameras, CameraMsg.Change::new);
    context.endpoints().register(post("/cameras/{id}/remove", CameraWorker.EDIT), cameras, CameraMsg.Remove::new);
    context.endpoints().register(post("/cameras/{id}/start", CameraWorker.RUN), cameras, CameraMsg.Start::new);
    context.endpoints().register(post("/cameras/{id}/stop", CameraWorker.RUN), cameras, CameraMsg.Stop::new);
    context.status().set(PluginState.OK, "starting");
  }

  private static Endpoint post(String path, String permission) {
    return Endpoint.post(path).requires(permission).timeout(ENDPOINT_TIMEOUT).maxBody(BODY);
  }

  @Override
  public void start() {
    if (context != null && worker != null) {
      // The worker subscribes to its cameras' platforms and targets itself, once it has read them (function 20).
      outputs = context.channels().watch(worker, CameraMsg.Outputs::new);
      // M11, function 27 (ADR-0069 point 9): one channel taking the camera-control kind, always, whether or not a
      // camera is Controlled. It belongs to no output link and sends nothing out of emcc, so it has no highest
      // classification, and its state stays READY. ECore checks each item against the kind's schema at send.
      control = context.channels().offer(
          ChannelSpec.of(CONTROL_LINK, "Camera control", "uav-simulation").declaredKinds(Set.of(CONTROL_KIND)).kinds(Set.of()),
          worker, CameraMsg.NotControl::new, CameraMsg.Control::new);
    }
  }

  @Override
  public void stop() {
    // ECore stops the worker and the plugin's timers, cancels its watches and ends the worker's store
    // subscription (StoreFeed.closeAll); the outputs' watch is cancelled here as before.
    if (outputs != null) {
      outputs.cancel();
    }
    if (control != null) {
      control.withdraw();
    }
  }
}
