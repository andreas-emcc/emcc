package dev.emcc.plugins.fmv.out;

import dev.emcc.plugins.fmv.out.imagery.ImageryReader;
import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.plugins.fmv.out.render.GroundFallback;
import dev.emcc.plugins.fmv.out.render.ModelPlace;
import dev.emcc.plugins.fmv.out.render.Renderer;
import dev.emcc.plugins.fmv.out.terrain.GroundPlan;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.plugins.fmv.out.terrain.TileKey;
import dev.emcc.plugins.fmv.out.wms.WmsCache;
import dev.emcc.plugins.fmv.out.wms.WmsCapabilities;
import dev.emcc.plugins.fmv.out.wms.WmsGrid;
import dev.emcc.plugins.fmv.out.wms.WmsSettings;
import dev.emcc.plugins.fmv.out.wms.WmsView;
import dev.emcc.plugins.fmv.transport.Rate;
import dev.emcc.plugins.fmv.transport.TransportMsg;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.ClassificationLimit;
import dev.emcc.sdk.Classifications;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelRef;
import dev.emcc.sdk.channel.ChannelSpec;
import dev.emcc.sdk.channel.ChannelState;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.compute.ComputeEvent;
import dev.emcc.sdk.compute.ComputeRef;
import dev.emcc.sdk.compute.ComputeSpec;
import dev.emcc.sdk.connection.Backoff;
import dev.emcc.sdk.connection.ConnectionEvent;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.connection.Restart;
import dev.emcc.sdk.cache.CacheResult;
import dev.emcc.sdk.cache.PluginCache;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.HttpCall;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.http.HttpResult;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelTable;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceState;
import dev.emcc.sdk.stream.ConversionEvent;
import dev.emcc.sdk.stream.Conversions;
import dev.emcc.sdk.stream.EncoderRef;
import dev.emcc.sdk.stream.EncoderSpec;
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.Overflow;
import dev.emcc.sdk.worker.WorkerContext;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * The worker of the output links (brief sections 10.2 to 10.7; B1: one worker for them all). For
 * each enabled output link it offers a channel that takes {@code fmv.camera-pose}; for each pose it
 * checks the release limit and the link's one camera (O2), starts the link's pipeline on the first
 * one (a compute task that renders and muxes, ECore's encoder, a connection task that sends),
 * reads the imagery round the camera through the declared folder, asks {@code terrain}'s server
 * service {@code terrain.heights} for the ground round where it looks ({@link GroundPlan}; M12,
 * function 51; flat at 0 m without it), and stops the encoder and sender 2 s after the camera's
 * last pose, the task 60 s later unless a camera comes back ({@link #IDLE}; owner AJG A). With the WMS (F2) it also wants the WMS tiles round where
 * each camera looks, from {@code fmv}'s tile cache or the admin's server ({@link WmsCache}).
 * Its status lines go to the links' worker, which owns the
 * plugin's status. A handler handles one message at a time; it never blocks.
 */
public final class OutputWorker implements Handler<OutputMsg> {

  /** The worker's mailbox: poses coalesce in the channel's inbox, so a few a link at most wait here. */
  public static final int MAILBOX = 10_000;

  /** A link frees its camera this long after the camera's last pose (O2). */
  static final Duration HOLD = Duration.ofSeconds(2);

  /**
   * A freed link's render task waits this long with its ground and imagery, its encoder and sender
   * stopped (the conversion slot free), so that a camera back within it renders at once (owner AJG
   * A; 60 s, the owner, 2026-11-25, in PCA-fmv's session). It gives its thread up at once to a link
   * that waits for one.
   */
  static final Duration IDLE = Duration.ofSeconds(60);

  /** A refused compute task is tried again this long after the refusal, while poses arrive (section 10.3 point 9). */
  static final Duration RETRY = Duration.ofSeconds(10);

  /** The tick: holds, retries, readers and the status. */
  static final Duration TICK = Duration.ofMillis(500);

  /** The compute task's inbox (section 10.3 point 9). */
  static final int TASK_INBOX = 1_000;

  /** The sender's inbox, in pictures; its {@link Pacer} holds 2 s of bytes at {@code maxRate}. */
  static final int SEND_INBOX = 512;

  /** A failed compute task or sender is started again after 1 s, then up to 1 min. */
  static final Backoff BACKOFF = Backoff.exponential(Duration.ofSeconds(1), Duration.ofSeconds(60));

  private static final Duration FOLDER_TIMEOUT = Duration.ofSeconds(30);

  /** The most luma pixels a link's WMS tiles take: a quarter of the link's cap (Q4), about 1 000 tiles of 256 pixels. */
  static final long WMS_CAP_PIXELS = 64_000_000L;

  /** The WMS cache's answers as this worker's messages. */
  private static final WmsCache.Wrap<OutputMsg> WRAP = new WmsCache.Wrap<>() {
    @Override
    public OutputMsg cache(WmsCache.Op op, String key, CacheResult result) {
      return new OutputMsg.WmsCached(op, key, result);
    }

    @Override
    public OutputMsg document(WmsCache.Op op, String key, DocumentResult result) {
      return new OutputMsg.WmsDocument(op, key, result);
    }

    @Override
    public OutputMsg fetched(String key, HttpResult result) {
      return new OutputMsg.WmsFetched(key, result);
    }
  };

  private final PluginContext context;
  private final Supplier<Instant> now;
  private final WorkerRef<TransportMsg> links;
  private final Map<String, Out> outs = new LinkedHashMap<>();
  private final List<String> problems = new ArrayList<>();
  private @Nullable WorkerRef<OutputMsg> self;
  private @Nullable Cancellable ticker;
  private @Nullable WmsCache<OutputMsg> wms;
  /** The imagery folder setting last applied; a change restarts the pipelines. */
  private @Nullable String folders;
  /** {@code terrain.heights}' state, as {@code watch} last gave it; {@code null} before its first. */
  private @Nullable ServiceState heights;
  private @Nullable Cancellable heightsWatch;
  /** No height data: the view's centre is on flat ground at 0 m (owner, 2026-11-17). Never filled. */
  private final Terrain flat = new Terrain();
  private long ticks;
  /** The vehicles announced on {@code vehicle-video} (M12's F5): in memory only, never in the settings. */
  private final VehicleLinks vehicles = new VehicleLinks();
  /** The vehicles as last placed: each with its link, or why it has none. */
  private List<VehicleLinks.Placed> placed = List.of();
  private @Nullable ChannelRef vehicleChannel;
  /** Why the channel {@code vehicle-video} is not offered, or {@code null}. */
  private @Nullable String vehicleProblem;
  private long vehicleBadItems;

  /** One output link: its settings, its channel, its pipeline and what it counted. */
  static final class Out {
    OutLink link;
    /** The vehicle a vehicle link is for (M12's F5), or {@code null}: an admin's link from the settings. */
    VehicleLinks.@Nullable Vehicle vehicle;
    @Nullable ChannelRef channel;
    @Nullable UUID holder;
    Instant lastPose = Instant.EPOCH;
    @Nullable ComputeRef<TaskItem> task;
    /** Since when the task waits without a camera, its encoder and sender stopped ({@link #IDLE}); {@code null} otherwise. */
    @Nullable Instant idleSince;
    @Nullable ConnectionRef<SendItem> sender;
    /** The frame the pipeline runs for: size, rate and the link's bit rate and keyframe interval. */
    @Nullable EncoderSpec frame;
    /** The running encoder; {@code null} until it starts again after a failure ({@code encoderFailedAt}). */
    @Nullable EncoderRef encoder;
    /** Counts the encoders started; ECore's events of an older one are ignored. */
    int generation;
    boolean encoderWaiting;
    @Nullable Instant encoderFailedAt;
    /** ECore has no converter (UNAVAILABLE): nothing starts until the settings change (owner, 2026-11-17). */
    boolean noEncoder;
    /** The link's ground from {@code terrain.heights} (function 51): kept for the link's life, reset with its task. */
    final GroundPlan ground = new GroundPlan();
    final Rate groundAskRate = new Rate();
    @Nullable ImageryReader<OutputMsg> imagery;
    /** Counts the readers made; a folder's answer to an older generation is dropped. */
    int readers;
    /** The times the folders were read again after a pause (F1). */
    long rereads;
    @Nullable WmsView wmsView;
    /** Where the view's centre was at the last pose, and when: for its speed (owner, 2026-11-26: fetch ahead of the camera). */
    double viewLon = Double.NaN;
    double viewLat;
    @Nullable Instant viewAt;
    /** The view centre's speed east and north, in metres a second, smoothed. */
    double viewEast;
    double viewNorth;
    /** When the link's queued WMS tiles were last put in the order its movement asks for. */
    Instant prioritised = Instant.EPOCH;
    /** The view's WMS tiles the task has drawn, by key: whether each is one colour (M10's F3). */
    final Map<String, Boolean> wmsLooks = new HashMap<>();
    boolean restarting;
    @Nullable Instant refusedAt;
    @Nullable String refusal;
    @Nullable String failure;
    @Nullable String sendError;
    String state = "Waiting for a pose";
    boolean cannotRender;
    final Map<String, String> imageryRefused = new LinkedHashMap<>();
    long poses;
    long otherCamera;
    long aboveLimit;
    long tracksAbove;
    long tracksOutside;
    long tracksNoModel;
    long badPoses;
    long unmapped;
    long imageryFailed;
    long wmsFetched;
    long wmsFromCache;
    long wmsFailed;
    OutputMsg.@Nullable Rendered rendered;
    OutputMsg.@Nullable Sent sent;
    final Rate poseRate = new Rate();
    final Rate renderedRate = new Rate();
    final Rate sentRate = new Rate();

    Out(OutLink link) {
      this.link = link;
    }
  }

  OutputWorker(PluginContext context, Supplier<Instant> now, WorkerRef<TransportMsg> links) {
    this.context = context;
    this.now = now;
    this.links = links;
  }

  /** Spawns the worker; then subscribe it to the settings, as {@code FmvPlugin} does. */
  public static WorkerRef<OutputMsg> spawn(PluginContext context, Supplier<Instant> now, WorkerRef<TransportMsg> links) {
    return context.workers().spawn(WorkerSpec.of("outputs", OutputMsg.class, () -> new OutputWorker(context, now, links))
        .mailbox(MAILBOX, Overflow.dropNewest()));
  }

  /** {@code POST /wms/capabilities} (M10 F9): the plugin registers it, with {@code settings.admin}. */
  public static OutputMsg capabilities(EndpointRequest request) {
    return new OutputMsg.WmsCapabilitiesAsked(request);
  }

  /** {@code GET /wms/source} (M10 F9): the plugin registers it, with {@code settings.admin}. */
  public static OutputMsg source(EndpointRequest request) {
    return new OutputMsg.WmsSourceAsked(request);
  }

  /** {@code GET /vehicle-links} (M12's F5, function 66): the plugin registers it, for a login only, as {@code GET /streams}. */
  public static OutputMsg vehicleLinks(EndpointRequest request) {
    return new OutputMsg.VehicleLinksAsked(request);
  }

  /** The GetCapabilities call's timeout; the endpoint waits a little longer. */
  public static final Duration CAPABILITIES_TIMEOUT = Duration.ofSeconds(20);

  // The WMS source's capabilities (M10 F9): the last answer, or why there is none, and the requests waiting for one
  private WmsCapabilities.@Nullable Offer offer;
  private @Nullable String offerReason;
  private final List<EndpointRequest> capabilitiesWaiting = new ArrayList<>();
  private Instant capabilitiesAskedAt = Instant.EPOCH;

  /** Asks the <b>saved</b> server's capabilities (ADR-0030: never a host from the request), once for all who wait. */
  private void askCapabilities(EndpointRequest request) {
    WmsSettings s = cache().settings();
    String url = s.url();
    if (url == null) {
      request.response().respond(HttpReply.json(409, JsonObject.builder().put("reason", JsonString.of("no WMS server saved: save its address first")).build()));
      return;
    }
    Instant t = now.get();
    if (!capabilitiesWaiting.isEmpty() && Duration.between(capabilitiesAskedAt, t).compareTo(CAPABILITIES_TIMEOUT.plusSeconds(5)) > 0) {
      capabilitiesWaiting.clear(); // its answer never came (a full mailbox drops it): their endpoints have answered 504; ask again
    }
    capabilitiesWaiting.add(request);
    if (capabilitiesWaiting.size() > 1) {
      return; // a call is under way
    }
    capabilitiesAskedAt = t;
    HttpCall call = HttpCall.get(WmsCapabilities.request(url)).header("User-Agent", "emcc-fmv").maxResponseBytes(WmsCapabilities.MAX_BYTES);
    String token = s.token();
    if (token != null) {
      call = call.credential(token);
    }
    context.http().send(call, CAPABILITIES_TIMEOUT, Objects.requireNonNull(self), r -> new OutputMsg.WmsCapabilitiesFetched(url, r));
  }

  private void onCapabilities(OutputMsg.WmsCapabilitiesFetched m) {
    switch (WmsCapabilities.read(m.result(), m.url(), cache().settings().token(), now.get())) {
      case WmsCapabilities.Result.Ok ok -> {
        offer = ok.offer();
        offerReason = null;
      }
      case WmsCapabilities.Result.Failed f -> {
        offerReason = f.reason();
        context.log().warn("WMS: the capabilities of {} could not be read: {}", cache().settings().host(), f.reason());
      }
    }
    JsonObject answer = sourceJson();
    for (EndpointRequest r : capabilitiesWaiting) {
      r.response().respond(HttpReply.json(200, answer));
    }
    capabilitiesWaiting.clear();
  }

  /**
   * The source for the drawn fields: the saved address, the last capabilities (with the address they
   * came from) or why there are none, the tiles kept, their megabytes and those fetched since the
   * start, and F3's reason.
   */
  private JsonObject sourceJson() {
    WmsCache<OutputMsg> c = cache();
    WmsSettings s = c.settings();
    JsonObject.Builder b = JsonObject.builder();
    b.put("url", s.url() == null ? JsonNull.INSTANCE : JsonString.of(Objects.requireNonNull(s.url())));
    b.put("capabilities", offer == null ? JsonNull.INSTANCE : Objects.requireNonNull(offer).json());
    b.put("capabilitiesReason", offerReason == null ? JsonNull.INSTANCE : JsonString.of(Objects.requireNonNull(offerReason)));
    String notKeeping = c.notKeeping();
    b.put("tiles", JsonObject.builder().put("blocks", JsonNumber.of(c.keptBlocks())).put("bytes", JsonNumber.of(c.keptBytes()))
        .put("fetched", JsonNumber.of(c.fetchedTotal())).put("limitMegabytes", JsonNumber.of(s.cacheMegabytes()))
        .put("notKeeping", notKeeping == null ? JsonNull.INSTANCE : JsonString.of(notKeeping)).build()); // M11, function 50
    WmsCache.Reason reason = c.reason();
    b.put("reason", reason == null ? JsonNull.INSTANCE
        : JsonObject.builder().put("text", JsonString.of(reason.text())).put("since", JsonString.of(reason.sinceText())).build());
    return b.build();
  }

  @Override
  public void handle(OutputMsg message, WorkerContext<OutputMsg> ctx) {
    self = ctx.self();
    if (ticker == null) {
      ticker = context.timers().every(TICK, ctx.self(), new OutputMsg.Tick());
    }
    if (wms == null) {
      PluginCache pluginCache;
      try {
        pluginCache = context.cache(); // SDK 1.13.0 (function 50)
      } catch (UnsupportedOperationException e) {
        pluginCache = null; // an ECore before the CDA's part: tiles are fetched, not kept
        context.log().warn("WMS: this ECore gives no plugin cache; WMS tiles are fetched and not kept");
      }
      wms = new WmsCache<>(context.documents(), pluginCache, context.http(), ctx.self(), WRAP, now, context.log());
    }
    if (heightsWatch == null) {
      heightsWatch = context.services().watch(GroundPlan.SERVICE, ctx.self(), OutputMsg.GroundState::new); // from the start, no polling (function 51)
    }
    if (vehicleChannel == null && vehicleProblem == null) {
      offerVehicleChannel(); // at the start (function 63)
    }
    switch (message) {
      case OutputMsg.SettingsChanged m -> {
        apply(m.settings());
        publish();
      }
      case OutputMsg.Declared m -> onPose(m.link(), m.item());
      case OutputMsg.Ignored m -> { }
      case OutputMsg.Compute m -> onCompute(m.link(), m.event());
      case OutputMsg.Sender m -> onSender(m.link(), m.event());
      case OutputMsg.Encoder m -> onEncoder(m.link(), m.generation(), m.event());
      case OutputMsg.Folder m -> onFolder(m);
      case OutputMsg.GeoTiff m -> {
        Out out = outs.get(m.link());
        ImageryReader<OutputMsg> imagery = out == null ? null : out.imagery;
        if (out != null && imagery != null && m.readers() == out.readers) { // an answer to readers since replaced is dropped (F1)
          imageryOutcomes(out, imagery.onGeoTiff(m.result()));
        }
      }
      case OutputMsg.Rendered m -> {
        Out out = outs.get(m.link());
        if (out != null) {
          out.rendered = m;
        }
      }
      case OutputMsg.Sent m -> {
        Out out = outs.get(m.link());
        if (out != null) {
          out.sent = m;
        }
      }
      case OutputMsg.WmsDocument m -> cache().onDocument(m.op(), m.key(), m.result());
      case OutputMsg.WmsCached m -> wmsOutcomes(cache().onCache(m.op(), m.key(), m.result()));
      case OutputMsg.WmsFetched m -> wmsOutcomes(cache().onFetched(m.key(), m.result()));
      case OutputMsg.WmsLooked m -> onWmsLooked(m);
      case OutputMsg.GroundState m -> onGroundState(m.state());
      case OutputMsg.Heights m -> onHeights(m);
      case OutputMsg.WmsCapabilitiesAsked m -> askCapabilities(m.request());
      case OutputMsg.WmsCapabilitiesFetched m -> onCapabilities(m);
      case OutputMsg.WmsSourceAsked m -> m.request().response().respond(HttpReply.json(200, sourceJson()));
      case OutputMsg.VehicleItem m -> onVehicle(m.item());
      case OutputMsg.VehicleLinksAsked m -> m.request().response().respond(HttpReply.json(200, vehicleLinksJson()));
      case OutputMsg.Tick m -> {
        onTick();
        publish();
      }
    }
  }

  // ------------------------------------------------------------------- settings

  private void apply(JsonObject settings) {
    Map<String, OutLink> wanted = new LinkedHashMap<>();
    problems.clear();
    if (settings.get("links") instanceof JsonArray array) {
      for (JsonValue entry : array.values()) {
        if (entry instanceof JsonObject o && OutLink.isOut(o)) {
          try {
            OutLink link = OutLink.from(o);
            if (wanted.putIfAbsent(link.id(), link) != null) {
              problems.add("link " + link.name() + " is identified twice");
            }
          } catch (IllegalArgumentException e) {
            problems.add(e.getMessage());
          }
        }
      }
    }
    for (var it = outs.entrySet().iterator(); it.hasNext(); ) {
      Out out = it.next().getValue();
      if (out.vehicle == null && !wanted.containsKey(out.link.id())) { // a vehicle link is not in the settings (function 64)
        stopPipeline(out);
        withdraw(out);
        it.remove();
      }
    }
    for (OutLink link : wanted.values()) {
      Out out = outs.get(link.id());
      boolean renamed = false;
      if (out == null) {
        out = new Out(link);
        outs.put(link.id(), out);
      }
      if (!out.link.equals(link)) {
        out.noEncoder = false; // a change of the link's own settings tries the encoder again (owner, 2026-11-17)
        renamed = !out.link.name().equals(link.name());
        OutLink before = out.link;
        boolean encoder = !link.withLookOf(before).equals(before);
        boolean other = !link.withLookOf(before).withEncoderOf(before).equals(before);
        out.link = link;
        if (other) {
          stopPipeline(out); // the next pose starts it with the new settings
          out.refusedAt = null;
        } else {
          post(out, new TaskItem.Look(link)); // the name or the look: from the next frame, the stream goes on (owner, M9.2)
          if (encoder) {
            newEncoder(out); // the bit rate or keyframe interval: a new encoder; the task keeps its imagery (owner AJG A)
          }
        }
      }
      if (!link.enabled()) {
        stopPipeline(out);
        withdraw(out);
        out.state = "Disabled";
      } else {
        if (out.channel == null || renamed) {
          offer(out); // a rename keeps the channel's id (the link's), with its new name
        }
        if ("Disabled".equals(out.state)) {
          out.state = "Waiting for a pose";
        }
      }
    }
    String folders = String.valueOf(settings.get("imageryFolder"));
    if (this.folders != null && !this.folders.equals(folders)) {
      for (Out out : outs.values()) {
        stopPipeline(out); // a changed folder setting restarts the pipelines (O10): the next pose reads the new folders
      }
    }
    this.folders = folders;
    placeVehicles(); // an admin's link may have taken a vehicle's port, or given it back (function 65)
    for (Out out : outs.values()) {
      out.ground.unblock(); // a fault of a build is asked again after a settings change (G8)
      askGround(out);
    }
    WmsCache<OutputMsg> c = cache();
    WmsSettings w = WmsSettings.from(settings);
    boolean changed = !w.sameSource(c.settings()); // the requests at a time and the cache's size apply without planning again (M11)
    c.apply(w); // a change forgets the wants: each view plans again, on the new grid
    if (changed) {
      for (Out out : outs.values()) {
        if (out.wmsView != null) {
          out.wmsView = new WmsView(c.grid());
          out.wmsLooks.clear(); // the same keys may come from another layer or server now: what was drawn says nothing of them
          post(out, new TaskItem.UseWms(c.grid().crs()));
        }
      }
    }
  }

  private WmsCache<OutputMsg> cache() {
    return Objects.requireNonNull(wms);
  }

  private void offer(Out out) {
    withdraw(out);
    String id = out.link.id();
    VehicleLinks.Vehicle vehicle = out.vehicle;
    try {
      // a vehicle link's pose channel is vehicle-<vehicle id> (function 64), an admin's out-<link id>
      String link = vehicle != null ? vehicle.channelLink() : out.link.channelLink();
      ChannelSpec spec = ChannelSpec.of(link, out.link.name(), "stanag-4609").declaredKinds(Set.of(PoseJson.KIND)).kinds(Set.of());
      out.channel = context.channels().offer(spec, Objects.requireNonNull(self), item -> new OutputMsg.Ignored(), item -> new OutputMsg.Declared(id, item));
    } catch (UnsupportedOperationException e) {
      problems.add("output links wait for declared channel kinds in ECore (SDK 1.9.0, C8)");
    } catch (IllegalArgumentException | IllegalStateException e) {
      problems.add("link " + out.link.name() + ": its channel cannot be offered: " + e.getMessage());
    }
  }

  private void withdraw(Out out) {
    if (out.channel != null) {
      out.channel.withdraw();
      out.channel = null;
    }
  }

  // ------------------------------------------------------------------- vehicle links (M12's F5, section 16)

  /**
   * Offers the channel that takes {@code fmv.vehicle-video} (function 63). It belongs to no output
   * link and sends nothing out of emcc, so it has no release limit; it takes no other kind.
   */
  private void offerVehicleChannel() {
    try {
      ChannelSpec spec = ChannelSpec.of(VehicleLinks.CHANNEL, "Vehicle video", "fmv-vehicle-video").declaredKinds(Set.of(VehicleLinks.KIND)).kinds(Set.of());
      vehicleChannel = context.channels().offer(spec, Objects.requireNonNull(self), item -> new OutputMsg.Ignored(), OutputMsg.VehicleItem::new);
    } catch (UnsupportedOperationException | IllegalArgumentException | IllegalStateException e) {
      vehicleProblem = "the channel vehicle-video cannot be offered: " + e.getMessage();
      context.log().warn("{}", vehicleProblem);
    }
  }

  /** An item on {@code vehicle-video}: a vehicle announced, kept or withdrawn (functions 62 and 64). */
  private void onVehicle(DeclaredItem item) {
    if (!VehicleLinks.KIND.equals(item.kind())) {
      return;
    }
    VehicleLinks.Change change;
    try {
      change = vehicles.onItem(item.id(), item.payload(), now.get());
    } catch (IllegalArgumentException e) {
      vehicleBadItems++; // ECore checks the schema at send: none such come
      context.log().warn("a vehicle-video item for {} is refused: {}", item.id(), e.getMessage());
      return;
    }
    if (change == VehicleLinks.Change.CHANGED) {
      placeVehicles();
    }
  }

  /**
   * Places the vehicles again (function 65): each one with a link gets its {@link Out}, made or
   * changed; one refused or gone loses its own, which withdraws its pose channel. The ports an
   * enabled admin's {@code udp} link sends to on this machine are taken first.
   */
  private void placeVehicles() {
    Map<Integer, String> taken = new HashMap<>();
    for (Out o : outs.values()) {
      OutLink.Destination d = o.link.destination();
      if (o.vehicle == null && o.link.enabled() && d != null && !d.multicast()
          && (d.noAddressSet() || d.host().equals(OutLink.LOOPBACK) || d.host().equalsIgnoreCase("localhost"))) {
        taken.putIfAbsent(d.port(), o.link.name());
      }
    }
    placed = vehicles.place(taken);
    Set<String> kept = new java.util.HashSet<>();
    for (VehicleLinks.Placed p : placed) {
      if (p.refusal() == null) {
        kept.add(p.vehicle().linkId());
        vehicleLink(p.vehicle());
      }
    }
    for (var it = outs.values().iterator(); it.hasNext(); ) {
      Out out = it.next();
      if (out.vehicle != null && !kept.contains(out.link.id())) {
        stopPipeline(out);
        withdraw(out);
        it.remove();
      }
    }
  }

  /**
   * Makes a vehicle's link, or brings it up to the vehicle's newest item (function 64): an admin's
   * {@code udp} link with that link's defaults, to {@link OutLink#LOOPBACK} at the vehicle's port,
   * never elsewhere; its release limit the server's default label's. A new port restarts its
   * pipeline, as an admin's change of port does; a new name renames its channel.
   */
  private void vehicleLink(VehicleLinks.Vehicle v) {
    OutLink link = OutLink.from(JsonObject.builder()
        .put("id", JsonString.of(v.linkId()))
        .put("name", JsonString.of(v.displayName()))
        .put("direction", JsonString.of("out"))
        .put("mode", JsonString.of("udp"))
        .put("address", JsonString.of(OutLink.LOOPBACK)) // never a host from an item (ADR-0030 point 2): the port only
        .put("port", JsonNumber.of(v.port()))
        .build());
    Out out = outs.get(link.id());
    if (out == null) {
      out = new Out(link);
      out.vehicle = v;
      outs.put(link.id(), out);
      offer(out);
      return;
    }
    out.vehicle = v;
    if (!out.link.equals(link)) {
      boolean renamed = !out.link.name().equals(link.name());
      boolean moved = !Objects.equals(out.link.destination(), link.destination());
      out.link = link;
      if (moved) {
        stopPipeline(out); // the next pose starts it to the new port
        out.refusedAt = null;
      } else {
        post(out, new TaskItem.Look(link)); // the name: from the next frame
      }
      if (renamed) {
        offer(out); // the same channel id, with its new name
      }
    }
  }

  /**
   * {@code GET /vehicle-links} (function 66): one row per announced vehicle, in the order their first
   * items came: its name, the port on {@code 127.0.0.1}, the chip's state ({@code rendering}, {@code
   * waiting}, {@code refused} or {@code stopped}), what the state is or why, and the plugin that
   * announced it. No host and no user.
   */
  private JsonArray vehicleLinksJson() {
    List<JsonValue> rows = new ArrayList<>(placed.size());
    for (VehicleLinks.Placed p : placed) {
      VehicleLinks.Vehicle v = p.vehicle();
      Out out = outs.get(v.linkId());
      String chip;
      String detail;
      if (p.refusal() != null || out == null) {
        chip = "refused";
        detail = p.refusal() != null ? p.refusal() : "no link";
      } else {
        detail = out.state + (out.failure != null ? " (" + out.failure + ")" : "");
        // the brief's four chips; one that cannot render for its own reason (a conversion slot, the release
        // limit, the encoder) is Stopped, with the state as its detail (the owner, 2026-12-19, in PCA-fmv's session)
        chip = out.state.startsWith("Rendering") ? "rendering" : out.state.equals("Waiting for a pose") ? "waiting" : "stopped";
      }
      rows.add(JsonObject.builder()
          .put("id", JsonString.of(v.id().toString()))
          .put("name", JsonString.of(v.name()))
          .put("port", JsonNumber.of(v.port()))
          .put("state", JsonString.of(chip))
          .put("detail", JsonString.of(detail))
          .put("source", JsonString.of(v.source()))
          .build());
    }
    return new JsonArray(rows);
  }

  // ------------------------------------------------------------------- poses

  private void onPose(String linkId, DeclaredItem item) {
    Out out = outs.get(linkId);
    if (out == null || !out.link.enabled() || !PoseJson.KIND.equals(item.kind())) {
      return;
    }
    out.poses++;
    Instant t = now.get();
    if (out.holder != null && !out.holder.equals(item.id()) && Duration.between(out.lastPose, t).compareTo(HOLD) < 0) {
      out.otherCamera++; // one camera per link (section 10.2 point 6)
      return;
    }
    Pose pose;
    boolean overlay;
    List<Track> tracks;
    int softness;
    try {
      pose = PoseJson.read(item.payload());
      overlay = PoseJson.overlay(item.payload());
      softness = PoseJson.modelSoftness(item.payload());
      tracks = PoseJson.objects(item.payload());
    } catch (IllegalArgumentException e) {
      out.badPoses++;
      context.log().warn("{}: a pose is refused: {}", out.link.name(), e.getMessage());
      return;
    }
    // a camera stopped and started again within the hold: the pipeline ran on, so the folders are read again (F1)
    ComputeRef<TaskItem> taskBefore = out.task;
    boolean resumed = taskBefore != null && Duration.between(out.lastPose, t).compareTo(pause(pose)) > 0;
    out.holder = item.id();
    out.lastPose = t;
    ClassificationLimit limit = limit(out.link);
    if (!context.classifications().within(item.label(), limit)) {
      out.aboveLimit++;
      stopPipeline(out);
      say(out, "Above release limit", true);
      return;
    }
    if (out.link.destination() == null) {
      say(out, "No destination", true);
      return;
    }
    if (out.noEncoder) {
      say(out, "No encoder installed", true); // owner, Q3, and 2026-11-17: nothing starts until the settings change
      return;
    }
    EncoderSpec running = out.frame;
    if (out.task != null && running != null && (running.width() != pose.width() || running.height() != pose.height() || running.frameRate() != pose.rate())) {
      stopPipeline(out); // a new frame size or rate restarts the encoder (O10)
    }
    if (out.task == null) {
      Instant refused = out.refusedAt;
      if (refused != null && Duration.between(refused, t).compareTo(RETRY) < 0) {
        say(out, "No render thread (" + out.refusal + ")", true);
        return;
      }
      start(out, pose);
      if (out.task == null) {
        return;
      }
    } else if (out.idleSince != null) {
      resume(out);
      if (out.task == null) {
        return;
      }
    }
    if (resumed && out.task == taskBefore) {
      reread(out); // a pipeline started anew just now has fresh readers already
    }
    aim(out, pose);
    aimWms(out, pose);
    OutLink.Classification c = out.link.classification(item.label(), limit);
    if (c.unmapped()) {
      out.unmapped++;
    }
    String platform = pose.platform().name() != null ? pose.platform().name() : out.link.name();
    List<String> order = context.classifications().order(limit.policy());
    int rank = Math.max(0, order.indexOf(item.label().classification()));
    List<ModelPlace> models = tracks == null ? List.of() : keep(out, tracks, limit, order);
    Objects.requireNonNull(out.task).post(new TaskItem.Frame(pose, c.value(), Objects.requireNonNull(platform), overlay, rank, models, softness));
    if (out.encoderWaiting) {
      say(out, "Waiting for a conversion slot", true); // ECore drops the pictures until Running (section 10.4)
    } else if (out.encoder == null) {
      say(out, "Encoder failed, started again after " + Conversions.RETRY_AFTER.toSeconds() + " s", true);
    } else {
      // where it sends (M10's F2: "to 127.0.0.1:15000 (no address set)"), and the overlay last, as the brief's 10.7 point 22 writes it
      say(out, "Rendering " + platform + " " + pose.width() + "×" + pose.height() + " " + pose.rate() + " to " + Objects.requireNonNull(out.link.destination()).to()
          + (out.link.degraded() != null ? ", degraded" : "") + (overlay ? ", overlay" : ""), false);
    }
  }

  /**
   * The gap in a camera's poses that counts as a stop and a new start (F1; owner, M9.2): more than two
   * frame periods, and at least half a second, so that a late pose or two is no pause.
   */
  static Duration pause(Pose pose) {
    return Duration.ofMillis(Math.max(500, 2000L / pose.rate()));
  }

  /**
   * The tracks of a pose that may be drawn (CR-0059 part 3 points 4 and 5; brief section 12 function
   * 40), in the pose's order, each counted when it is left out: above the link's limit, outside the
   * limit's order (another policy than the camera's, or a classification the order lacks), or with
   * no model. This is the only guard for the tracks' labels: neither ECore nor the item's label looks
   * at them, so no track above the limit reaches the compute task.
   */
  private List<ModelPlace> keep(Out out, List<Track> tracks, ClassificationLimit limit, List<String> order) {
    List<ModelPlace> kept = new ArrayList<>(tracks.size());
    for (Track t : tracks) {
      SecurityLabel label;
      Classifications.Comparison compared;
      try {
        label = SecurityLabel.of(t.policy(), t.classification());
        compared = context.classifications().compare(label, limit);
      } catch (IllegalArgumentException e) {
        out.tracksOutside++; // a label ECore's labels cannot be: outside the order, on the safe side
        continue;
      }
      if (compared == Classifications.Comparison.HIGHER) {
        out.tracksAbove++;
        continue;
      }
      if (compared == Classifications.Comparison.OUTSIDE) {
        out.tracksOutside++;
        continue;
      }
      Model3d model;
      try {
        model = context.models().forSymbol(new Symbol(SymbolStandard.fromJson(t.standard()), t.sidc(), null));
      } catch (IllegalArgumentException e) {
        model = null;
      }
      if (model == null) {
        out.tracksNoModel++; // uav-simulation sends none such: it asks the same library
        continue;
      }
      // a ground track: the tank or the truck, or no height (CR-0059 part 3 point 2)
      boolean ground = t.height() == null || model.id().equals(ModelTable.TANK) || model.id().equals(ModelTable.TRUCK);
      kept.add(new ModelPlace(t.id(), model.id(), t.lon(), t.lat(), ground ? Double.NaN : Objects.requireNonNull(t.height()), t.heading(),
          Math.max(0, order.indexOf(t.classification())), out.link.classification(label, limit).value()));
    }
    return kept;
  }

  /** The link's release limit; absent, the classification of the server's default label (ADR-0037 point 8). */
  private ClassificationLimit limit(OutLink link) {
    return link.highest() != null ? Objects.requireNonNull(link.highest()) : ClassificationLimit.of(context.defaultLabel());
  }

  private void say(Out out, String state, boolean cannotRender) {
    out.state = state;
    out.cannotRender = cannotRender;
    ChannelRef channel = out.channel;
    if (channel != null) { // for the senders, e.g. uav-simulation's panel (part U, CR-0050 point 2); the same state again changes nothing
      // why there is no encoder, as ECore says it (owner AJI A: e.g. "Windows blocked tools\ffmpeg\ffmpeg.exe (Smart App Control …)"), as in the status
      String text = cannotRender ? state + (out.noEncoder && out.failure != null ? " (" + out.failure + ")" : "") : wmsDetail(out);
      String detail = text.length() > ChannelInfo.MAX_STATE_DETAIL ? text.substring(0, ChannelInfo.MAX_STATE_DETAIL - 1) + "…" : text;
      channel.state(cannotRender ? ChannelState.NOT_SENDING : ChannelState.READY, detail.replaceAll("\\p{Cntrl}", " "));
    }
  }

  /**
   * While a link renders with the WMS and the source does not work, why (M10's F3, function 33):
   * "WMS: unknown layer ortho_2024", the state staying READY (the camera still renders, grey where it
   * has no imagery). Empty otherwise.
   */
  private String wmsDetail(Out out) {
    WmsCache<OutputMsg> c = wms;
    WmsView view = out.wmsView;
    WmsCache.Reason reason = c == null ? null : c.reason();
    if (reason == null || view == null || view.wanted().isEmpty()) {
      return "";
    }
    return "WMS: " + reason.text();
  }

  // ------------------------------------------------------------------- the pipeline

  /** Starts the link's compute task, sender and encoder for a pose's frame, and its readers. */
  private void start(Out out, Pose pose) {
    OutLink link = out.link;
    String id = link.id();
    WorkerRef<OutputMsg> worker = Objects.requireNonNull(self);
    OutLink.Destination destination = Objects.requireNonNull(link.destination());
    EncoderSpec frame;
    try {
      frame = EncoderSpec.of(link.renderTask(), pose.width(), pose.height(), pose.rate())
          .bitrate(Math.round(link.bitrateMbps() * 1_000_000)).keyframeSeconds(link.keyframeSeconds());
    } catch (IllegalArgumentException e) {
      say(out, "Cannot start: " + e.getMessage(), true);
      return;
    }
    ComputeRef<TaskItem> task;
    try {
      task = context.compute().start(
          ComputeSpec.of(link.renderTask(), TaskItem.class).inbox(TASK_INBOX, Overflow.coalesceByKey()).restart(Restart.onFailure(BACKOFF)),
          () -> new RenderTask(id, worker, now), worker, e -> new OutputMsg.Compute(id, e));
    } catch (UnsupportedOperationException | IllegalArgumentException | IllegalStateException e) {
      out.refusedAt = now.get();
      out.refusal = e.getMessage();
      say(out, "No render thread (" + e.getMessage() + ")", true);
      freeIdle(out);
      return;
    }
    out.task = task;
    out.frame = frame;
    out.refusedAt = null;
    out.failure = null;
    out.sendError = null;
    try {
      out.sender = context.connections().start(ConnectionSpec.of(link.sendTask(), SendItem.class).inbox(SEND_INBOX, Overflow.dropOldest()).restart(Restart.always(BACKOFF)),
          () -> new UdpSendTask(id, destination, link.maxRateMbps(), worker), worker, e -> new OutputMsg.Sender(id, e));
    } catch (RuntimeException e) {
      out.failure = "cannot start: " + e.getMessage();
      stopPipeline(out);
      say(out, "Cannot start: " + e.getMessage(), true);
      return;
    }
    setup(out);
    startEncoder(out);
  }

  /**
   * A camera came to a link whose task waits idle ({@link #IDLE}; owner AJG A): a new sender and
   * encoder for the task, which still holds its ground and imagery, so the first picture has them.
   * The pose's frame is checked before (a new size or rate starts a new pipeline, O10); the folders
   * are looked at again as after a pause (F1). The link's bit rate and keyframe interval may have
   * changed meanwhile: the encoder takes them.
   */
  private void resume(Out out) {
    EncoderSpec frame = out.frame;
    ComputeRef<TaskItem> task = out.task;
    OutLink link = out.link;
    OutLink.Destination destination = link.destination();
    if (task == null || frame == null || destination == null) {
      stopPipeline(out);
      return;
    }
    out.idleSince = null;
    String id = link.id();
    WorkerRef<OutputMsg> worker = Objects.requireNonNull(self);
    try {
      out.frame = EncoderSpec.of(link.renderTask(), frame.width(), frame.height(), frame.frameRate())
          .bitrate(Math.round(link.bitrateMbps() * 1_000_000)).keyframeSeconds(link.keyframeSeconds());
      out.sender = context.connections().start(ConnectionSpec.of(link.sendTask(), SendItem.class).inbox(SEND_INBOX, Overflow.dropOldest()).restart(Restart.always(BACKOFF)),
          () -> new UdpSendTask(id, destination, link.maxRateMbps(), worker), worker, e -> new OutputMsg.Sender(id, e));
    } catch (RuntimeException e) {
      out.failure = "cannot start: " + e.getMessage();
      stopPipeline(out);
      say(out, "Cannot start: " + e.getMessage(), true);
      return;
    }
    out.failure = null;
    out.sendError = null;
    task.post(new TaskItem.Setup(Objects.requireNonNull(out.frame), Objects.requireNonNull(out.sender), link)); // a new sender: a new stream
    startEncoder(out);
  }

  /**
   * The camera's poses stopped (O2): the encoder and the sender stop, which frees the conversion
   * slot; the task waits idle with its ground and imagery ({@link #IDLE}), unless another link
   * waits for a thread: then it stops too.
   */
  private void release(Out out) {
    ComputeRef<TaskItem> task = out.task;
    Instant t = now.get();
    boolean wanted = outs.values().stream() // a link refused a thread whose camera still sends
        .anyMatch(o -> o != out && o.task == null && o.refusedAt != null && o.link.enabled() && Duration.between(o.lastPose, t).compareTo(HOLD) < 0);
    if (task == null || out.idleSince != null || wanted) {
      stopPipeline(out);
      return;
    }
    if (out.encoder != null) {
      out.encoder.stop(); // its Stopped event finds no encoder: ignored; its last pictures are not muxed
      out.encoder = null;
    }
    task.post(new TaskItem.UseEncoder(null, out.generation));
    if (out.sender != null) {
      out.sender.stop();
      out.sender = null;
    }
    out.encoderWaiting = false;
    out.encoderFailedAt = null;
    out.idleSince = t;
  }

  /** A link was refused a thread: the idle tasks of the others give theirs up, so that its next try finds one. */
  private void freeIdle(Out refused) {
    for (Out o : outs.values()) {
      if (o != refused && o.idleSince != null) {
        stopPipeline(o);
      }
    }
  }

  /**
   * Starts the link's encoder on ECore's conversion service (part U, section 10.4): the task's frame,
   * its access units into the task's inbox, its events to this worker; then posts it to the task.
   * A start ECore refuses counts as a failure, tried again after {@link Conversions#RETRY_AFTER};
   * without the service in this ECore, there is no encoder.
   */
  private void startEncoder(Out out) {
    ComputeRef<TaskItem> task = out.task;
    EncoderSpec frame = out.frame;
    if (task == null || frame == null) {
      return;
    }
    String id = out.link.id();
    int generation = ++out.generation;
    EncoderSpec spec = new EncoderSpec(out.link.encoderName(generation), frame.width(), frame.height(), frame.frameRate(), frame.bitrate(), frame.keyframeSeconds());
    out.encoderFailedAt = null;
    out.encoderWaiting = false;
    try {
      out.encoder = context.conversions().encode(spec, task, p -> TaskItem.Encoded.of(generation, p), Objects.requireNonNull(self),
          e -> new OutputMsg.Encoder(id, generation, e));
    } catch (UnsupportedOperationException e) {
      noEncoder(out, "this ECore has no encoder (SDK 1.9.0 part U)");
      return;
    } catch (IllegalArgumentException | IllegalStateException e) {
      encoderFailed(out, "cannot start the encoder: " + e.getMessage());
      return;
    }
    task.post(new TaskItem.UseEncoder(out.encoder, generation));
  }

  /**
   * A new bit rate or keyframe interval while the pipeline runs (owner AJG A): the old encoder stops,
   * and the running task gets a new one for the same frame, so it keeps its ground and imagery and
   * renders the next pose at once; the sender and the transport stream go on. Without a running
   * pipeline the next pose starts one with the new settings.
   */
  private void newEncoder(Out out) {
    EncoderSpec frame = out.frame;
    if (out.task == null || out.sender == null || frame == null) {
      return;
    }
    EncoderSpec next;
    try {
      next = EncoderSpec.of(out.link.renderTask(), frame.width(), frame.height(), frame.frameRate())
          .bitrate(Math.round(out.link.bitrateMbps() * 1_000_000)).keyframeSeconds(out.link.keyframeSeconds());
    } catch (IllegalArgumentException e) {
      stopPipeline(out); // the next pose says why
      return;
    }
    if (out.encoder != null) {
      out.encoder.stop(); // its Stopped event and its last pictures are of an older generation now
      out.encoder = null;
    }
    out.frame = next;
    out.failure = null; // an earlier encoder's failure no longer applies
    Objects.requireNonNull(out.task).post(new TaskItem.Setup(next, Objects.requireNonNull(out.sender), out.link));
    startEncoder(out);
  }

  /** ECore has no converter: the pipeline stops, and nothing starts until the settings change (owner, 2026-11-17). */
  private void noEncoder(Out out, String detail) {
    stopPipeline(out);
    out.noEncoder = true;
    out.failure = detail;
    say(out, "No encoder installed", true);
  }

  /** The encoder ended without the worker stopping it: none until {@link Conversions#RETRY_AFTER} has passed; the task and sender go on. */
  private void encoderFailed(Out out, String detail) {
    out.encoder = null;
    out.encoderWaiting = false;
    out.encoderFailedAt = now.get();
    out.failure = detail;
    post(out, new TaskItem.UseEncoder(null, out.generation));
  }

  /** The setup and fresh readers: after a start, and after ECore restarted the task (its state starts clean). */
  private void setup(Out out) {
    ComputeRef<TaskItem> task = out.task;
    if (task == null || out.sender == null || out.frame == null) {
      return;
    }
    task.post(new TaskItem.Setup(out.frame, out.sender, out.link));
    task.post(new TaskItem.UseEncoder(out.encoder, out.generation));
    readers(out);
  }

  /**
   * The camera came back after a pause while the pipeline ran on, or to a task waiting idle (F1; the
   * UDA's finding 2, owner ACW A; owner, M9.2: read the folders again; owner AJG A: keep what is
   * loaded): the imagery reader looks at the folder again, and the task keeps its imagery but for
   * the files that changed or went, which are read again; new files and sets are taken. The encoder
   * and the stream go on; the WMS view and the ground stay (M12: the ground is no folder's).
   */
  private void reread(Out out) {
    ImageryReader<OutputMsg> imagery = out.imagery;
    if (imagery != null) {
      out.imageryRefused.clear(); // named again if still refused
      imagery.refresh();
    }
    out.rereads++;
  }

  /** A fresh imagery reader, of a new generation, a fresh WMS view, and the ground planned anew (the task holds none). */
  private void readers(Out out) {
    ComputeRef<TaskItem> task = out.task;
    if (task == null) {
      return;
    }
    String id = out.link.id();
    int generation = ++out.readers;
    out.ground.reset();
    out.imagery = new ImageryReader<>(context.folders().folder("imagery"), Objects.requireNonNull(self), r -> new OutputMsg.Folder(id, "imagery", r, generation),
        r -> new OutputMsg.GeoTiff(id, r, generation), FOLDER_TIMEOUT, out.link.imagerySet());
    out.imageryRefused.clear();
    WmsCache<OutputMsg> c = cache();
    WmsView old = out.wmsView;
    if (old != null) {
      for (WmsGrid.Tile t : old.clear()) {
        c.unwant(id, t.key());
      }
    }
    out.wmsView = new WmsView(c.grid());
    out.wmsLooks.clear();
    task.post(new TaskItem.UseWms(c.grid().crs()));
  }

  private void stopPipeline(Out out) {
    if (out.task != null) {
      out.task.stop();
      out.task = null;
    }
    out.idleSince = null;
    if (out.sender != null) {
      out.sender.stop();
      out.sender = null;
    }
    if (out.encoder != null) {
      out.encoder.stop(); // frees the conversion slot; its Stopped event is of an old generation once another starts
      out.encoder = null;
    }
    out.frame = null;
    out.encoderWaiting = false;
    out.encoderFailedAt = null;
    out.ground.reset(); // the task's tiles are gone with it
    out.imagery = null;
    WmsView view = out.wmsView;
    if (view != null && wms != null) {
      for (WmsGrid.Tile t : view.clear()) {
        wms.unwant(out.link.id(), t.key());
      }
    }
    out.wmsView = null;
    out.wmsLooks.clear();
    out.restarting = false;
  }

  /**
   * Aims the imagery reader at the camera when it has moved far enough (O6), and plans the ground:
   * the fine tiles round where the camera looks, nearest the point ahead first, the coarse ring
   * round the camera (function 51).
   */
  private void aim(Out out, Pose pose) {
    double lon = pose.platform().lon();
    double lat = pose.platform().lat();
    double[] at = viewCentre(pose, flat);
    moved(out, at);
    double[] ahead = ahead(out, at, LEAD_MIN);
    out.ground.aim(at[0], at[1], ahead[0], ahead[1], lon, lat);
    askGround(out);
    ImageryReader<OutputMsg> imagery = out.imagery;
    if (imagery != null && imagery.shouldAim(lon, lat)) {
      imageryOutcomes(out, imagery.aim(lon, lat));
    }
  }

  /**
   * Plans the link's WMS tiles round where its camera looks (owner, 2026-11-17: 2 km, again after
   * 500 m), once the imagery folder's sets are known, so that a tile the set covers is not fetched.
   * The WMS tiles take what the set's tiles leave of the link's pixels (Q4), at most {@link #WMS_CAP_PIXELS}.
   */
  private void aimWms(Out out, Pose pose) {
    WmsCache<OutputMsg> c = wms;
    WmsView view = out.wmsView;
    if (c == null || view == null || !c.active()) {
      return;
    }
    ImageryReader<OutputMsg> imagery = out.imagery;
    if (imagery != null && !imagery.ready()) {
      return;
    }
    double[] at = viewCentre(pose, flat); // its speed is taken in aim, for this pose
    Instant time = now.get();
    if (!view.shouldAim(at[0], at[1])) {
      if (Duration.between(out.prioritised, time).compareTo(PRIORITISE_EVERY) >= 0 && Math.hypot(out.viewEast, out.viewNorth) >= MOVING_METRES_PER_SECOND) {
        double[] ahead = ahead(out, at, c.fetchTime());
        c.prioritise(view.order(ahead[0], ahead[1]).stream().map(WmsGrid.Tile::key).toList()); // between plans, the queue follows the camera
        out.prioritised = time;
      }
      return;
    }
    long left = ImageryReader.CAP_PIXELS - (imagery == null ? 0 : imagery.plannedPixels());
    double[] ahead = ahead(out, at, c.fetchTime());
    WmsView.Plan plan = view.aim(at[0], at[1], ahead[0], ahead[1], imagery == null ? null : imagery.coverage(), Math.max(0, Math.min(WMS_CAP_PIXELS, left))); // its GeoTIFFs too (M10 F8)
    String id = out.link.id();
    for (WmsGrid.Tile t : plan.drop()) {
      c.unwant(id, t.key());
      out.wmsLooks.remove(t.key());
      post(out, new TaskItem.DropWmsTile(t.key(), t.spec()));
    }
    for (WmsGrid.Tile t : plan.add()) {
      wmsOutcomes(c.want(id, t));
    }
    c.prioritise(plan.order().stream().map(WmsGrid.Tile::key).toList()); // this plan first: what older ones queued may be behind the camera now
    out.prioritised = time;
  }

  /** Slower than this a view counts as still: its speed only decays towards 0 while it hovers. */
  static final double MOVING_METRES_PER_SECOND = 1;

  /** How often (at least) a moving view's queued tiles are put in order again between plans. */
  static final Duration PRIORITISE_EVERY = Duration.ofMillis(500);

  /** The view centre's speed, smoothed over the poses; nothing known after a gap of more than {@link #HOLD}. */
  private void moved(Out out, double[] at) {
    Instant t = now.get();
    Instant before = out.viewAt;
    double seconds = before == null ? 0 : Duration.between(before, t).toMillis() / 1000.0;
    if (before == null || Double.isNaN(out.viewLon) || seconds > HOLD.toSeconds()) {
      out.viewEast = 0;
      out.viewNorth = 0;
    } else if (seconds >= 0.02) {
      double east = Math.toRadians(at[0] - out.viewLon) * Math.cos(Math.toRadians(at[1])) * 6_371_009 / seconds;
      double north = Math.toRadians(at[1] - out.viewLat) * 6_371_009 / seconds;
      out.viewEast = out.viewEast * (1 - SPEED_SMOOTHING) + east * SPEED_SMOOTHING;
      out.viewNorth = out.viewNorth * (1 - SPEED_SMOOTHING) + north * SPEED_SMOOTHING;
    } else {
      return; // poses closer than 20 ms: kept for the next
    }
    out.viewLon = at[0];
    out.viewLat = at[1];
    out.viewAt = t;
  }

  /**
   * Where the view's centre will be when a tile asked for now comes: its speed times the server's
   * time for a tile, at least {@link #LEAD_MIN} and at most {@link #LEAD_MAX} (owner, 2026-11-26).
   */
  static double[] ahead(Out out, double[] at, Duration fetchTime) {
    double lead = Math.max(LEAD_MIN.toMillis(), Math.min(LEAD_MAX.toMillis(), fetchTime.toMillis())) / 1000.0;
    double east = out.viewEast * lead;
    double north = out.viewNorth * lead;
    double far = Math.hypot(east, north);
    if (far > WmsView.RADIUS_METRES) { // a jump of the line of sight (a sweep, the fallback point) gives no point outside the round
      east *= WmsView.RADIUS_METRES / far;
      north *= WmsView.RADIUS_METRES / far;
    }
    return new double[] {at[0] + Math.toDegrees(east / (6_371_009 * Math.max(0.01, Math.cos(Math.toRadians(at[1]))))),
        at[1] + Math.toDegrees(north / 6_371_009)};
  }

  /** The weight of the newest pose in the view centre's speed. */
  static final double SPEED_SMOOTHING = 0.3;

  /** The least and the most a view looks ahead for its WMS tiles. */
  static final Duration LEAD_MIN = Duration.ofSeconds(1);
  static final Duration LEAD_MAX = Duration.ofSeconds(10);

  /**
   * Where the camera looks: the line of sight on flat ground at 0 m; where it meets none within the
   * folder's round ({@link ImageryReader#RADIUS_METRES}), the point {@link WmsView#RADIUS_METRES} ahead
   * along the line of sight's bearing (owner, 2026-11-17). Longitude, latitude.
   */
  static double[] viewCentre(Pose pose, Terrain flat) {
    Pose.Platform p = pose.platform();
    Renderer.FrameCentre c = Renderer.centre(pose, flat, GroundFallback.SEA_LEVEL);
    if (c != null && metres(p.lon(), p.lat(), c.lon(), c.lat()) <= ImageryReader.RADIUS_METRES) {
      return new double[] {c.lon(), c.lat()};
    }
    double bearing = Math.toRadians(p.heading() + pose.pointing().azimuth());
    double north = WmsView.RADIUS_METRES * Math.cos(bearing);
    double east = WmsView.RADIUS_METRES * Math.sin(bearing);
    return new double[] {p.lon() + Math.toDegrees(east / (6_371_009 * Math.max(0.01, Math.cos(Math.toRadians(p.lat()))))),
        p.lat() + Math.toDegrees(north / 6_371_009)};
  }

  private static double metres(double lon1, double lat1, double lon2, double lat2) {
    double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
    double y = Math.toRadians(lat2 - lat1);
    return Math.hypot(x, y) * 6_371_009;
  }

  /**
   * A WMS tile drawn by a link's task (M10's F3, function 33): one with imagery ends "no imagery for
   * the area"; when every tile of the link's planned area has been drawn and each is one colour, it
   * begins.
   */
  private void onWmsLooked(OutputMsg.WmsLooked m) {
    Out out = outs.get(m.link());
    WmsView view = out == null ? null : out.wmsView;
    WmsCache<OutputMsg> c = wms;
    if (out == null || view == null || c == null || !view.wants(m.key())) {
      return;
    }
    out.wmsLooks.put(m.key(), m.oneColour());
    if (!m.oneColour()) {
      c.imageryArrived();
      return;
    }
    for (WmsGrid.Tile t : view.wanted()) {
      if (!Boolean.TRUE.equals(out.wmsLooks.get(t.key()))) {
        return; // not all drawn yet, or one with imagery
      }
    }
    c.noImagery();
  }

  private void wmsOutcomes(List<WmsCache.Outcome> outcomes) {
    for (WmsCache.Outcome o : outcomes) {
      switch (o) {
        case WmsCache.Outcome.Deliver d -> {
          for (String link : d.links()) {
            Out out = outs.get(link);
            WmsView view = out == null ? null : out.wmsView;
            if (out != null && view != null && view.wants(d.tile().key())) {
              post(out, new TaskItem.WmsTile(d.tile().key(), d.tile().spec(), d.image()));
              if (d.fromCache()) {
                out.wmsFromCache++;
              } else {
                out.wmsFetched++;
              }
            }
          }
        }
        case WmsCache.Outcome.Failed f -> {
          for (String link : f.links()) {
            Out out = outs.get(link);
            if (out != null) {
              out.wmsFailed++;
            }
          }
        }
      }
    }
  }

  private void onFolder(OutputMsg.Folder m) {
    Out out = outs.get(m.link());
    if (out == null || m.readers() != out.readers) {
      return; // readers since replaced asked: what they read may be the old files (F1)
    }
    ImageryReader<OutputMsg> imagery = out.imagery;
    if (imagery != null) {
      imageryOutcomes(out, imagery.onResult(m.result()));
    }
  }

  private void imageryOutcomes(Out out, List<ImageryReader.Outcome> outcomes) {
    for (ImageryReader.Outcome o : outcomes) {
      switch (o) {
        case ImageryReader.Outcome.UseSet u -> post(out, new TaskItem.UseSet(u.set()));
        case ImageryReader.Outcome.Tile t -> post(out, new TaskItem.Tile(t.set().folder(), t.spec(), t.data()));
        case ImageryReader.Outcome.Raster r -> post(out, new TaskItem.Raster(r.set().folder(), r.spec(), r.width(), r.height(), r.bands(), r.samples()));
        case ImageryReader.Outcome.FileRefused r -> {
          if (out.imageryRefused.put(r.path(), r.reason()) == null) {
            context.log().warn("{}: the imagery file {} is refused: {}", out.link.name(), r.path(), r.reason());
          }
        }
        case ImageryReader.Outcome.DropTile d -> post(out, new TaskItem.DropTile(d.set().folder(), d.spec()));
        case ImageryReader.Outcome.Refused r -> {
          if (out.imageryRefused.put(r.folder(), r.reason()) == null) {
            context.log().warn("{}: the imagery set {} is refused: {}", out.link.name(), r.folder(), r.reason());
          }
        }
        case ImageryReader.Outcome.Failed f -> {
          out.imageryFailed++;
          context.log().warn("{}: imagery {}: {}", out.link.name(), f.path(), f.reason());
        }
      }
    }
  }

  // ------------------------------------------------------------------- the ground (M12, function 51)

  private boolean heightsUp() {
    return heights instanceof ServiceState.Up;
  }

  /** Sends the link's asks that may go now: only while its task renders and the service is up. */
  private void askGround(Out out) {
    WorkerRef<OutputMsg> me = self;
    if (me == null || out.task == null || out.idleSince != null) {
      return;
    }
    String id = out.link.id();
    for (GroundPlan.Ask a : out.ground.next(now.get(), heightsUp())) {
      long ask = a.id();
      context.services().ask(GroundPlan.SERVICE, a.request(), GroundPlan.TIMEOUT, me, r -> new OutputMsg.Heights(id, ask, r));
    }
  }

  /**
   * {@code watch}'s news of {@code terrain.heights}: up, every link asks what it wants (a fault of a
   * build is asked again); down, every link's task drops its tiles, so the ground is flat at 0 m
   * until the service is up again (criterion 86).
   */
  private void onGroundState(ServiceState state) {
    boolean wasUp = heightsUp();
    heights = state;
    switch (state) {
      case ServiceState.Up up -> {
        for (Out out : outs.values()) {
          out.ground.unblock();
          askGround(out);
        }
      }
      case ServiceState.Down down -> {
        if (wasUp) {
          context.log().info("{} is down ({}): the output links' ground is flat at 0 m", GroundPlan.SERVICE, down.detail());
        }
        for (Out out : outs.values()) {
          for (TileKey k : out.ground.dropAll()) {
            post(out, new TaskItem.DropGround(k));
          }
        }
      }
    }
  }

  private void onHeights(OutputMsg.Heights m) {
    Out out = outs.get(m.link());
    if (out == null) {
      return;
    }
    String fault = out.ground.fault();
    GroundPlan.Taken taken = out.ground.onResult(m.ask(), m.result(), now.get());
    if (taken != null) {
      post(out, new TaskItem.Ground(taken.key(), taken.posts()));
      for (TileKey k : taken.dropped()) {
        post(out, new TaskItem.DropGround(k));
      }
    }
    String after = out.ground.fault();
    if (after != null && !after.equals(fault)) {
      context.log().warn("{}: {}: {}", out.link.name(), GroundPlan.SERVICE, after); // a fault of a build, once while it lasts
    }
    askGround(out);
  }

  /** The ground's short state and whether it is a fault (listed first, as the WMS part's). */
  record Ground(String text, boolean fault) {}

  /**
   * The ground's state over some links (function 51's status): {@code null} with no enabled link;
   * faults first (a down service's version or declaration, a fault of a build, {@code terrain}'s
   * refusal), then {@code no height service}, {@code waiting for heights} (asks outstanding and no
   * tile held for a rendering link) or {@code from terrain}.
   */
  private @Nullable Ground groundState(Iterable<Out> links) {
    boolean any = false;
    boolean waiting = false;
    String refusal = null;
    for (Out out : links) {
      if (!out.link.enabled()) {
        continue;
      }
      any = true;
      String fault = out.ground.fault();
      if (fault != null) {
        return new Ground(fault, true);
      }
      if (refusal == null) {
        refusal = out.ground.refusal();
      }
      waiting |= out.task != null && out.idleSince == null && out.ground.waiting();
    }
    if (!any) {
      return null;
    }
    ServiceState s = heights;
    if (s instanceof ServiceState.Down d && d.reason() != ServiceFailure.NO_PROVIDER) {
      return new Ground(d.detail(), true); // e.g. "version 2.0.0 outside ^1.0.0"
    }
    if (refusal != null) {
      return new Ground(refusal, true);
    }
    if (!(s instanceof ServiceState.Up)) {
      return new Ground("no height service", false);
    }
    return new Ground(waiting ? "waiting for heights" : "from terrain", false);
  }

  /** The compute task's detail {@code ground}: the state, the finest spacing, the tiles held, the asks a minute, the incomplete answers and the failures. */
  private String groundLine(Out out) {
    Ground g = groundState(List.of(out));
    StringBuilder b = new StringBuilder(g == null ? "off" : g.text());
    GroundPlan p = out.ground;
    Double spacing = p.finestSpacing();
    if (spacing != null) {
      b.append(", finest ").append(spacing >= 10 ? String.valueOf(Math.round(spacing)) : String.format(java.util.Locale.ROOT, "%.1f", spacing)).append(" m");
    }
    b.append(", ").append(p.held()).append(p.held() == 1 ? " tile" : " tiles").append(" held");
    b.append(", ").append(out.groundAskRate.perMinute(p.asks())).append(" asks/min");
    appendNonZero(b, "outstanding", p.outstanding());
    appendNonZero(b, "incomplete", p.incomplete());
    appendNonZero(b, "bad answer", p.badAnswers());
    for (var f : p.failures().entrySet()) {
      appendNonZero(b, f.getKey().name(), f.getValue());
    }
    return b.toString();
  }

  private void post(Out out, TaskItem item) {
    if (out.task != null) {
      out.task.post(item);
    }
  }

  // ------------------------------------------------------------------- ECore's news

  private void onCompute(String linkId, ComputeEvent event) {
    Out out = outs.get(linkId);
    if (out == null) {
      return;
    }
    switch (event) {
      case ComputeEvent.Running e -> {
        if (out.restarting && out.task != null) {
          out.restarting = false;
          if (out.idleSince != null) {
            out.failure = null; // what failed is gone with it: the idle link only waits
            stopPipeline(out); // an idle task that started clean holds no imagery: nothing to keep it for
          } else {
            setup(out); // a restarted task starts clean: the setup, the ground and the tiles again (section 10.3 point 12)
          }
        }
      }
      case ComputeEvent.Restarting e -> {
        out.restarting = true;
        out.failure = e.reason();
      }
      case ComputeEvent.Refused e -> {
        stopPipeline(out);
        out.refusedAt = now.get();
        out.refusal = e.refusal().name();
        say(out, "No render thread (" + e.refusal().name() + ")", true);
        freeIdle(out);
      }
      case ComputeEvent.Stopped e -> {
        if (e.reason() != null) { // ECore stopped it (the admin lowered the threads); the plugin's own stops have none
          stopPipeline(out);
          out.refusedAt = now.get();
          out.refusal = e.reason();
          say(out, "No render thread (" + e.reason() + ")", true);
        }
      }
      case ComputeEvent.Failed e -> {
        stopPipeline(out);
        out.failure = e.reason();
        say(out, "Render failed: " + e.reason(), true);
      }
      case ComputeEvent.Hung e -> out.failure = "the render task hung";
    }
  }

  private void onSender(String linkId, ConnectionEvent event) {
    Out out = outs.get(linkId);
    if (out == null) {
      return;
    }
    switch (event) {
      case ConnectionEvent.Running e -> out.sendError = null;
      case ConnectionEvent.Restarting e -> out.sendError = e.reason();
      case ConnectionEvent.Failed e -> out.sendError = e.reason();
      case ConnectionEvent.Stopped e -> { }
    }
  }

  /** ECore's news of the link's current encoder (section 10.4); an older encoder's is of no interest. */
  private void onEncoder(String linkId, int generation, ConversionEvent event) {
    Out out = outs.get(linkId);
    if (out == null || generation != out.generation || out.encoder == null) {
      return;
    }
    switch (event) {
      case ConversionEvent.Waiting e -> {
        out.encoderWaiting = true;
        say(out, "Waiting for a conversion slot", true);
      }
      case ConversionEvent.Running e -> {
        out.encoderWaiting = false;
        out.failure = null;
      }
      case ConversionEvent.Failed e when e.failure() == ConversionEvent.Failure.UNAVAILABLE -> noEncoder(out, e.detail());
      case ConversionEvent.Failed e -> {
        encoderFailed(out, "encoder " + e.failure().name().toLowerCase(java.util.Locale.ROOT) + (e.detail().isEmpty() ? "" : ": " + e.detail()));
        say(out, "Encoder failed, started again after " + Conversions.RETRY_AFTER.toSeconds() + " s", true);
      }
      case ConversionEvent.Stopped e -> {
        encoderFailed(out, "encoder stopped: " + e.reason()); // not by this worker: ECore's, e.g. its conversion service stopping
        say(out, "Encoder failed, started again after " + Conversions.RETRY_AFTER.toSeconds() + " s", true);
      }
    }
  }

  // ------------------------------------------------------------------- the tick and the status

  private void onTick() {
    Instant t = now.get();
    if (wms != null) {
      wms.tick();
    }
    boolean second = ++ticks % 2 == 0;
    if (!vehicles.expire(t).isEmpty()) {
      placeVehicles(); // 30 s with no item, e.g. mavlink stopped (function 64): within half a second
    }
    for (Out out : outs.values()) {
      Instant idle = out.idleSince;
      if (idle != null && Duration.between(idle, t).compareTo(IDLE) >= 0) {
        stopPipeline(out); // no camera came back: the thread is free too
      }
      if (out.idleSince == null && (out.task != null || out.cannotRender || out.holder != null) && Duration.between(out.lastPose, t).compareTo(HOLD) >= 0) {
        release(out); // the camera's poses stopped: the conversion slot is free, the task waits a while with its imagery (O2; owner AJG A)
        out.holder = null;
        if (!out.noEncoder) {
          out.failure = null; // what failed belonged to the camera's pipeline: an idle link only waits (owner AJG A)
          out.sendError = null;
        }
        if (out.link.enabled() && !out.noEncoder) {
          say(out, out.link.destination() == null ? "No destination" : "Waiting for a pose", false);
        }
      }
      Instant failed = out.encoderFailedAt;
      if (out.task != null && out.encoder == null && failed != null && Duration.between(failed, t).compareTo(Conversions.RETRY_AFTER) >= 0) {
        startEncoder(out); // a failed encoder is started again after ECore's RETRY_AFTER (section 10.4)
      }
      askGround(out); // a tile held back 1 s (a timeout, a busy provider, an incomplete answer)
      if (out.imagery != null) {
        out.imagery.pump();
      }
      if (second) {
        out.poseRate.sample(out.poses);
        out.renderedRate.sample(out.rendered != null ? out.rendered.rendered() : 0);
        out.sentRate.sample(out.sent != null ? out.sent.datagrams() : 0);
        out.groundAskRate.sample(out.ground.asks());
      }
    }
  }

  /**
   * The output links' states, to the links' worker, which puts them in the plugin's status (section
   * 10.7); M10: only each link's state and a short WMS part there, within {@code
   * PluginStatus.MAX_DETAIL}. The full line of each link and the WMS line go to the link's compute
   * task, whose details the Monitor shows ({@link TaskItem.Status}).
   */
  private void publish() {
    List<String> faults = new ArrayList<>(problems);
    List<String> lines = new ArrayList<>();
    boolean degraded = !problems.isEmpty();
    String wmsLine = wmsLine();
    List<Out> ordered = new ArrayList<>(outs.size()); // the admin's links, then the vehicle links (function 66)
    outs.values().stream().filter(o -> o.vehicle == null).forEach(ordered::add);
    outs.values().stream().filter(o -> o.vehicle != null).forEach(ordered::add);
    for (Out out : ordered) {
      OutLink.Destination d = out.link.destination();
      String state = out.link.enabled() && d == null && !out.cannotRender ? "No destination" : out.state;
      String failure = out.failure != null ? " (" + out.failure + ")" : "";
      (out.link.enabled() && (out.cannotRender || out.failure != null) ? faults : lines).add(out.link.name() + ": " + state + failure);
      VehicleLinks.Vehicle vehicle = out.vehicle;
      StringBuilder b = new StringBuilder(out.link.name());
      if (vehicle != null) { // " to 127.0.0.1:<port>" and "announced by <source>" (function 66, L3)
        b.append(" [vehicle to ").append(d == null ? "no destination" : d.to()).append(", announced by ").append(vehicle.source()).append("]: ");
      } else {
        b.append(" [out, ").append(d == null ? "no destination" : d.where()).append("]: ");
      }
      b.append(state).append(failure);
      if (out.sendError != null) {
        b.append(", send: ").append(out.sendError);
      }
      b.append(", ").append(out.poseRate.perMinute(out.poses)).append(" poses/min");
      long rendered = out.rendered != null ? out.rendered.rendered() : 0;
      b.append(", ").append(out.renderedRate.perMinute(rendered)).append(" frames/min");
      long sent = out.sent != null ? out.sent.datagrams() : 0;
      b.append(", ").append(out.sentRate.perMinute(sent)).append(" datagrams/min");
      appendNonZero(b, "other camera", out.otherCamera);
      appendNonZero(b, "above release limit", out.aboveLimit);
      appendNonZero(b, "tracks above release limit", out.tracksAbove);
      appendNonZero(b, "tracks outside the order", out.tracksOutside);
      appendNonZero(b, "tracks without a model", out.tracksNoModel);
      appendNonZero(b, "bad pose", out.badPoses);
      appendNonZero(b, "unmapped classification", out.unmapped);
      if (out.rendered != null) {
        appendNonZero(b, "late", out.rendered.late());
        appendNonZero(b, "encoder dropped", out.rendered.encoderDropped());
        appendNonZero(b, "no imagery", out.rendered.noImagery());
        appendNonZero(b, "part without imagery", out.rendered.partImagery());
        appendNonZero(b, "bit error events", out.rendered.bitErrorEvents());
        appendNonZero(b, "bit error blocks", out.rendered.bitErrorBlocks());
      }
      if (out.sent != null) {
        appendNonZero(b, "send dropped", out.sent.dropped());
      }
      if (out.imagery != null) {
        appendNonZero(b, "imagery over cap", out.imagery.overCap());
      }
      appendNonZero(b, "wms fetched", out.wmsFetched);
      appendNonZero(b, "wms from cache", out.wmsFromCache);
      appendNonZero(b, "wms failed", out.wmsFailed);
      if (out.wmsView != null) {
        appendNonZero(b, "wms over cap", out.wmsView.overCap());
      }
      appendNonZero(b, "folders read again", out.rereads);
      appendNonZero(b, "imagery failed", out.imageryFailed);
      ImagerySet set = out.imagery != null ? out.imagery.chosen() : null;
      if (set != null) {
        b.append(", imagery ").append(set.name()).append(" (").append(set.source()).append(", ").append(set.licence()).append(')');
      }
      for (var r : out.imageryRefused.entrySet()) {
        b.append(r.getKey().contains("/") ? ", imagery file " : ", imagery set ").append(r.getKey()).append(" refused: ").append(r.getValue()); // a GeoTIFF of a set (M10 F8)
      }
      post(out, new TaskItem.Status(b.toString(), wmsLine != null ? wmsLine : "off", groundLine(out)));
      degraded |= out.link.enabled() && out.cannotRender && Duration.between(out.lastPose, now.get()).compareTo(HOLD) < 0;
    }
    for (VehicleLinks.Placed p : placed) {
      if (p.refusal() != null) { // a fault, and the level degraded (the owner, 2026-12-19, in PCA-fmv's session)
        faults.add(p.vehicle().displayName() + ": refused (" + p.refusal() + ")");
        degraded = true;
      }
    }
    if (vehicleProblem != null) {
      faults.add(vehicleProblem);
      degraded = true;
    }
    if (vehicles.dropped() > 0 || vehicleBadItems > 0) {
      StringBuilder b = new StringBuilder("Vehicle video");
      appendNonZero(b, "items for more than " + VehicleLinks.MAX_KEPT + " vehicles dropped", vehicles.dropped());
      appendNonZero(b, "bad items", vehicleBadItems);
      lines.add(b.toString().replaceFirst(", ", ": "));
    }
    String wmsShort = wmsShort();
    if (wmsShort != null) {
      WmsCache<OutputMsg> c = wms;
      (c != null && c.settings().enabled() && (c.settings().whyNotFetching() != null || c.reason() != null) ? faults : lines).add(wmsShort);
    }
    Ground ground = groundState(outs.values());
    if (ground != null) {
      (ground.fault() ? faults : lines).add("Ground: " + ground.text()); // after the WMS part; the level stays (G10)
    }
    links.send(new TransportMsg.OutputStatus(faults, lines, degraded));
  }

  /**
   * Why the WMS fetches nothing: the settings' reason, or {@code outside EPSG:3857} while a camera
   * looks beyond the projection's edge (M11, function 47).
   */
  private @Nullable String whyNotFetching(WmsSettings s) {
    String why = s.whyNotFetching();
    if (why == null) {
      for (Out out : outs.values()) {
        WmsView view = out.wmsView;
        if (view != null && view.outside()) {
          return "outside EPSG:3857";
        }
      }
    }
    return why;
  }

  /** The WMS in the plugin's status, short: whether it fetches, why not, and the tiles kept (M10). */
  private @Nullable String wmsShort() {
    WmsCache<OutputMsg> c = wms;
    if (c == null || !c.settings().enabled() && c.keptBlocks() == 0) {
      return null;
    }
    WmsSettings s = c.settings();
    String why = whyNotFetching(s);
    WmsCache.Reason reason = c.reason();
    String state = why != null ? "not fetching (" + why + ")"
        : reason != null ? "not fetching from " + s.host() + " (" + reason.text() + ")" : "fetching from " + s.host();
    return "WMS: " + state + ", " + c.keptText(); // "<size> MB of <limit> kept (<n> blocks)" (M11, function 50)
  }

  /** The WMS and its cache in the Monitor (section 10.7 point 24): what it fetches from, the tiles kept, the source and licence. */
  private @Nullable String wmsLine() {
    WmsCache<OutputMsg> c = wms;
    if (c == null || !c.settings().enabled() && c.keptBlocks() == 0) {
      return null;
    }
    WmsSettings s = c.settings();
    String why = whyNotFetching(s);
    WmsCache.Reason reason = c.reason();
    StringBuilder b = new StringBuilder("WMS imagery: ");
    if (why != null) {
      b.append("not fetching (").append(why).append(")");
    } else if (reason != null) { // M10's F3: why the source does not work, since when
      b.append("not fetching from ").append(s.host()).append(" (").append(reason.text()).append(", since ").append(reason.sinceText()).append(")");
    } else {
      b.append("fetching from ").append(s.host());
    }
    b.append(", ").append(c.keptText()); // "<size> MB of <limit> kept (<n> blocks)" (M11, function 50)
    // either may be empty (M10's F2): the line says so
    b.append(s.source() != null ? ", source " : ", ").append(s.sourceText());
    b.append(s.licence() != null ? ", licence " : ", ").append(s.licenceText());
    appendNonZero(b, "fetched", c.fetchedTotal());
    appendNonZero(b, "from cache", c.fromCacheTotal());
    appendNonZero(b, "failed", c.failedTotal());
    appendNonZero(b, "not kept", c.keepFailedTotal());
    appendNonZero(b, "too large to keep", c.tooLargeTotal());
    appendNonZero(b, "waiting", c.queued());
    if (c.lastFailure() != null) {
      b.append(", last failure: ").append(c.lastFailure());
    }
    return b.toString();
  }

  private static void appendNonZero(StringBuilder b, String name, long n) {
    if (n > 0) {
      b.append(", ").append(name).append(' ').append(n);
    }
  }

  /** The output links' state for tests: a link's line in the status. */
  @Nullable String state(String linkId) {
    Out out = outs.get(linkId);
    return out == null ? null : out.state;
  }
}
