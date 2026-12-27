package dev.emcc.plugins.mavlink;

import dev.emcc.plugins.mavlink.link.LinkConfig;
import dev.emcc.plugins.mavlink.link.LinkMsg;
import dev.emcc.plugins.mavlink.vehicle.LinkWorker;
import dev.emcc.plugins.mavlink.vehicle.LinksMsg;
import dev.emcc.plugins.mavlink.vehicle.LinksWorker;
import dev.emcc.plugins.mavlink.vehicle.Video;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.http.Endpoint;
import dev.emcc.sdk.worker.Overflow;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The entry class (ADR-0069): a manager worker for the links, and {@link LinkConfig#MAX_LINKS} link
 * workers, one per link that runs (the brief, function 2). All work happens in workers and the links'
 * connection tasks.
 */
public final class MavlinkPlugin implements Plugin {

  /** A link worker's mailbox: the controller's messages, the timers and the store's answers. */
  static final int LINK_MAILBOX = 5_000;
  /** Handing a vehicle over and taking it back (the brief, sections 5 and 6). */
  static final String VIEW = "plugin.mavlink.view";
  static final String CONTROL = "plugin.mavlink.control";

  private final InstantSource clock;
  private @Nullable PluginContext context;
  private @Nullable WorkerRef<LinksMsg> links;
  private @Nullable Cancellable settings;
  private @Nullable Cancellable channels;

  public MavlinkPlugin() {
    this(InstantSource.system());
  }

  /** For tests: the clock the telemetry's times come from. */
  MavlinkPlugin(InstantSource clock) {
    this.clock = clock;
  }

  @Override
  public void init(PluginContext context) {
    this.context = context;
    // The manager needs the link workers and they need the manager: the manager first, then the workers, sent to it.
    WorkerRef<LinksMsg> manager = context.workers().spawn(
        WorkerSpec.of("links", LinksMsg.class, () -> new LinksWorker(context)).mailbox(1_000, Overflow.dropNewest()));
    List<WorkerRef<LinkMsg>> slots = new ArrayList<>();
    for (int i = 0; i < LinkConfig.MAX_LINKS; i++) {
      int slot = i;
      slots.add(context.workers().spawn(WorkerSpec.of("link-" + (i + 1), LinkMsg.class, () -> new LinkWorker(context, slot, manager, clock))
          .mailbox(LINK_MAILBOX, Overflow.dropNewest())));
    }
    manager.send(new LinksMsg.Slots(slots));
    context.endpoints().register(Endpoint.get("/vehicles").requires(VIEW), manager, LinksMsg.Vehicles::new);
    context.endpoints().register(Endpoint.get("/vehicles/{id}/mission").requires(VIEW), manager, LinksMsg.Mission::new);
    context.endpoints().register(Endpoint.post("/vehicles/{id}/hand-over").requires(CONTROL), manager, r -> new LinksMsg.HandOver(r, true));
    context.endpoints().register(Endpoint.post("/vehicles/{id}/take-back").requires(CONTROL), manager, r -> new LinksMsg.HandOver(r, false));
    links = manager;
  }

  @Override
  public void start() {
    if (context != null && links != null) {
      settings = context.subscribeSettings(links, LinksMsg.SettingsChanged::new);
      links.send(new LinksMsg.SettingsChanged(context.settings()));
      channels = context.channels().watch(links, LinksMsg.Channels::new); // uav-simulation's camera-control channel (function 17)
    }
  }

  @Override
  public void stop() {
    if (context != null) {
      Video.withdrawAll(context); // before the workers go, while fmv's channel is there (the brief, function 32)
    }
    if (settings != null) {
      settings.cancel();
    }
    if (channels != null) {
      channels.cancel();
    }
  }
}
