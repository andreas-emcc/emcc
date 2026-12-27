package dev.emcc.plugins.uavsimulation;

import dev.emcc.plugins.uavsimulation.pose.Aim;
import dev.emcc.plugins.uavsimulation.pose.Command;
import dev.emcc.plugins.uavsimulation.pose.Easing;
import dev.emcc.plugins.uavsimulation.pose.Fix;
import dev.emcc.plugins.uavsimulation.pose.Footprint;
import dev.emcc.plugins.uavsimulation.pose.Platform;
import dev.emcc.plugins.uavsimulation.pose.Pose;
import dev.emcc.plugins.uavsimulation.pose.Sway;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelList;
import dev.emcc.sdk.channel.ChannelState;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.http.HttpReply;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.store.ObjectQuery;
import dev.emcc.sdk.store.QueryResult;
import dev.emcc.sdk.store.StoreUpdate;
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.SendResult;
import dev.emcc.sdk.worker.WorkerContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The {@code cameras} worker: it owns the cameras, follows its cameras' platforms and targets in
 * Simulation by id through one store subscription of its own (brief function 20, replacing function
 * 3's record of every symbol), runs one timer per running camera (function 7), answers the
 * endpoints (function 13) and keeps the status (function 10). It watches the output channels and
 * offers those that take {@code fmv.camera-pose} (function 9). Each tick computes one pose, keeps it as
 * the camera's latest (owner Q4 A) and sends it to the camera's output as a {@link DeclaredItem}
 * (section 4), unless the camera has none (C3), its output is missing (C4) or the platform's height is
 * outside the kind's bounds (C5). While a camera with the 3D models checkbox on runs, a second
 * subscription keeps the tracks' record, and that camera's poses carry the tracks in view (brief
 * functions 21 to 24; CR-0059 part 3).
 */
final class CameraWorker implements Handler<CameraMsg> {

  static final String VIEW = "plugin.uav-simulation.view";
  static final String EDIT = "plugin.uav-simulation.edit";
  static final String RUN = "plugin.uav-simulation.run";

  /** The Simulation workspace's view permission (the simulator's): every endpoint needs it too (brief section 6). */
  static final String WORKSPACE_VIEW = "plugin.simulator.view";

  /** The pose's channel kind, which {@code fmv} declares (brief section 4). */
  static final String KIND = "fmv.camera-pose";

  /** C5: the platform heights {@code fmv}'s schema takes ({@code platform.position[2]}, its brief's 10.1), metres HAE. */
  static final double MIN_SEND_HEIGHT = Fix.LOWEST;
  static final double MAX_SEND_HEIGHT = Fix.HIGHEST;

  /** U1: the most cameras. */
  static final int MAX_CAMERAS = 50;

  /** The index document: the cameras' ids, in their order (owner Q2 A). */
  static final String INDEX = "cameras";

  static final Duration QUERY_TIMEOUT = Duration.ofSeconds(10);

  /**
   * A request's query (function 20) has the time left to the request's {@code deadline()}, less this
   * margin for sending the answer (SDK 1.11.0, CR-0059 part 7), so the answer still reaches the user
   * before ECore answers {@code 504}. An answer handled after that is taken as none: nothing is done.
   */
  static final Duration REPLY_MARGIN = Duration.ofMillis(250);

  /** The shortest query worth sending: with less time left, the request is answered at once. */
  static final Duration MIN_ASK = Duration.ofMillis(10);

  /** The import's search by name: Simulation's objects, at most this many (brief function 20). */
  static final int IMPORT_LIMIT = 10_000;

  /** The status timer's period: the counts are per minute (brief function 10). */
  static final Duration REPORT = Duration.ofMinutes(1);

  /** A camera's document key: {@code camera.<uuid>} (document keys allow no {@code /}). */
  static String key(UUID camera) {
    return "camera." + camera;
  }

  /** A camera: what is stored (its id, platform and settings), and its run state, which is not. */
  private static final class Camera {
    final UUID id;
    /** The platform's id, or {@code null} for an imported camera kept with "Platform missing" (function 19; Q12 A). */
    @Nullable UUID platform;
    /** The platform's last known name, kept so a camera whose platform is gone is still recognised. */
    @Nullable String platformName;
    /** The target's last known name, for the cameras' file (function 19), so a gone target keeps its name there. */
    @Nullable String targetName;
    /** The output's last known name, kept so a missing output is still recognised (C1). */
    @Nullable String outputName;
    CameraSettings settings;
    @Nullable Cancellable timer;
    Instant startedAt = Instant.EPOCH;
    /** The previous frame's aim without the sway, so Track an object's kept aim does not wander. */
    @Nullable Aim last;
    /** Track an object's easing after its target's updates (BEJ A); {@code null} at a start and after a change of target, mode or platform. */
    @Nullable Easing easing;
    /** The micro sway while the camera runs with it on (M10 plan point 8), else {@code null}. */
    @Nullable Sway sway;
    /** The latest pose's payload (Q4 A); the label goes beside it, as it will go with the channel item. */
    @Nullable JsonObject pose;
    /** The latest pose itself, sway included, for its field of view (M10's V4, function 18). */
    @Nullable Pose lastPose;
    @Nullable String poseClassification;
    boolean targetGone;
    boolean platformGone;
    long poses;
    long sent;
    /** C4: the last send to the output answered {@code CLOSED}; cleared by the next list of outputs. */
    boolean closed;
    /** C6: the last send was refused by ECore; logged once per start. */
    boolean refused;
    boolean refusalLogged;
    /** Why the latest pose was not sent (C5, C6), or {@code null}. */
    @Nullable String notSent;
    /** The record's tracks within 20 km of the camera (brief function 22), and when that list was made. */
    List<UUID> near = List.of();
    @Nullable Instant nearAt;
    /**
     * Controlled (M11, function 28): the newest command for its platform, held with no time-out (U14),
     * kept while the camera is stopped (U16); dropped when the camera leaves Controlled or its platform.
     */
    @Nullable Command command;

    Camera(UUID id, @Nullable UUID platform, @Nullable String platformName, CameraSettings settings) {
      this.id = id;
      this.platform = platform;
      this.platformName = platformName;
      this.settings = settings;
    }

    boolean running() {
      return timer != null;
    }

    JsonObject document() {
      return JsonObject.builder().put("id", JsonString.of(id.toString()))
          .put("platform", platform == null ? JsonNull.INSTANCE : JsonString.of(platform.toString()))
          .put("platformName", platformName == null ? JsonNull.INSTANCE : JsonString.of(platformName))
          .put("targetName", targetName == null ? JsonNull.INSTANCE : JsonString.of(targetName))
          .put("outputName", outputName == null ? JsonNull.INSTANCE : JsonString.of(outputName)).put("settings", settings.json()).build();
    }
  }

  private final PluginContext context;
  private final Clock clock;
  private final Map<UUID, Camera> cameras = new LinkedHashMap<>();
  private final SimulationCopy copy = new SimulationCopy();
  private ChannelList outputs = ChannelList.empty();
  private final Set<String> reading = new HashSet<>();
  private boolean readStarted;
  private boolean loaded;
  private boolean querying;
  /** Function 20: the ids the subscription follows, the subscription, and its generation; older generations' updates are ignored. */
  private Set<UUID> followed = Set.of();
  private @Nullable Cancellable following;
  private long generation;
  /** Function 21: the tracks' record and its subscription while a camera with the 3D models checkbox on runs, and its generation. */
  private @Nullable TrackRecord record;
  private @Nullable Cancellable tracking;
  private long trackGeneration;
  /** The record's subscribe was refused (ECore is stopping the plugin): not tried again until no camera wants it. */
  private boolean trackRefused;
  /** A document that could not be read: cameras may be missing until a restart. */
  private @Nullable String readProblem;
  /** A document that could not be written; cleared by the next write that succeeds. */
  private @Nullable String writeProblem;
  private Minute thisMinute = new Minute();
  private Minute lastMinute = new Minute();

  /** The counts of one minute (brief function 10). */
  private static final class Minute {
    long poses;
    long held;
    long sent;
    long dropped;
    long closed;
    long notSent;
    long refused;
    /** Function 24's status: poses with {@code objects}, the tracks they carried, and the tracks over the cap. */
    long modelPoses;
    long modelTracks;
    long overCap;
    /** Function 30: the camera-control items taken by a Controlled camera, and those dropped (function 29). */
    long controlReceived;
    long controlDropped;
  }

  CameraWorker(PluginContext context, Clock clock) {
    this.context = context;
    this.clock = clock;
  }

  @Override
  public void handle(CameraMsg message, WorkerContext<CameraMsg> ctx) {
    if (!readStarted) {
      readStarted = true;
      reading.add(INDEX);
      context.documents().get(INDEX, ctx.self(), CameraMsg.Document::new);
      // ECore cancels the plugin's timers when it stops the plugin.
      context.timers().every(REPORT, ctx.self(), new CameraMsg.Report());
    }
    switch (message) {
      case CameraMsg.Updated(long g, StoreUpdate.Snapshot s) when g == generation -> {
        copy.replace(s.objects(), s.layers(), s.sequenceNo(), clock.instant());
        platformsChecked();
      }
      case CameraMsg.Updated(long g, StoreUpdate.Changes c) when g == generation -> {
        if (!copy.loaded() && !querying) {
          querying = true;
          context.store().query(byIds(followed), QUERY_TIMEOUT, ctx.self(), r -> new CameraMsg.Found(g, r));
        }
        copy.changes(c.events(), clock.instant());
        platformsChecked();
      }
      case CameraMsg.Found(long g, QueryResult r) when g == generation -> {
        querying = false;
        if (r instanceof QueryResult.Found f && !copy.loaded()) {
          copy.replace(f.objects(), f.layers(), f.sequenceNo(), clock.instant());
          platformsChecked();
        }
      }
      case CameraMsg.Tracks(long g, StoreUpdate.Snapshot s) when g == trackGeneration && record != null -> {
        record.replace(s.objects(), s.layers(), s.sequenceNo(), clock.instant());
        status(); // the record's count, which the subscribe's status could not know yet
      }
      case CameraMsg.Tracks(long g, StoreUpdate.Changes c) when g == trackGeneration && record != null -> record.changes(c.events(), clock.instant());
      case CameraMsg.Checked(EndpointRequest request, CameraMsg.Check check, Instant due, QueryResult r) ->
          checked(request, check, clock.instant().isAfter(due) ? new QueryResult.TimedOut() : r, ctx);
      case CameraMsg.Tick(UUID id) -> tick(id);
      case CameraMsg.Control(DeclaredItem item) -> control(item);
      case CameraMsg.NotControl n -> {
        // the camera-control channel takes no SDK item (function 27), so ECore hands it none
      }
      case CameraMsg.Outputs(ChannelList list) -> {
        outputs = list;
        for (Camera c : cameras.values()) {
          c.closed = false; // C4: a new list says again what is on offer
          ChannelInfo info = onOffer(c.settings.output());
          if (info != null && !info.name().equals(c.outputName)) {
            c.outputName = info.name(); // a renamed output: stored, so a restart shows the new name
            save(c, ctx);
          }
        }
        status();
      }
      case CameraMsg.Report() -> {
        lastMinute = thisMinute;
        thisMinute = new Minute();
        status();
      }
      case CameraMsg.Document(DocumentResult r) -> document(r, ctx);
      case CameraMsg.Get g when seesSimulation(g.request()) -> respond(g.request(), 200, list());
      case CameraMsg.Footprints f when seesSimulation(f.request()) -> footprints(f.request());
      case CameraMsg.Export m when seesSimulation(m.request()) -> export(m.request());
      case CameraMsg.Import m when seesSimulation(m.request()) -> importFile(m.request(), ctx, null);
      case CameraMsg.Scenario m when seesSimulation(m.request()) -> scenario(m.request(), ctx, null);
      case CameraMsg.Create m when seesSimulation(m.request()) -> create(m.request(), ctx, false);
      case CameraMsg.Change m when seesSimulation(m.request()) -> change(m.request(), ctx, false);
      case CameraMsg.Remove m when seesSimulation(m.request()) -> remove(m.request(), ctx);
      case CameraMsg.Start m when seesSimulation(m.request()) -> start(m.request(), ctx);
      case CameraMsg.Stop m when seesSimulation(m.request()) -> stop(m.request());
      default -> {
        // an endpoint's request from a user who may not see the Simulation workspace: answered in
        // seesSimulation; or an update of a subscription that has been replaced (function 20)
      }
    }
    if (message instanceof CameraMsg.Document || message instanceof CameraMsg.Checked || message instanceof CameraMsg.Create
        || message instanceof CameraMsg.Change || message instanceof CameraMsg.Remove || message instanceof CameraMsg.Import
        || message instanceof CameraMsg.Scenario) {
      follow(ctx); // what may change the cameras' platforms and targets
    }
    if (!(message instanceof CameraMsg.Tracks)) {
      track(ctx); // a camera may have started or stopped, or its checkbox changed
    }
  }

  // ---------------------------------------------------------------- the tracks' record (function 21)

  /**
   * Brief function 21: the tracks' record exists while at least one camera with the 3D models checkbox
   * on runs. The first such camera subscribes to all of Simulation; when the last stops, or its checkbox
   * is switched off, the subscription ends and the record is dropped.
   */
  private void track(WorkerContext<CameraMsg> ctx) {
    boolean wanted = false;
    for (Camera c : cameras.values()) {
      wanted |= c.running() && c.settings.models();
    }
    if (!wanted) {
      trackRefused = false;
    }
    if (wanted == (tracking != null) || wanted && trackRefused) {
      return;
    }
    long g = ++trackGeneration;
    if (!wanted) {
      Objects.requireNonNull(tracking).cancel();
      tracking = null;
      record = null;
      status();
      return;
    }
    TrackRecord r = new TrackRecord(context.models());
    try {
      tracking = context.store().subscribe(ObjectQuery.all().inWorkspaces(SimulationCopy.WORKSPACE), ctx.self(), u -> new CameraMsg.Tracks(g, u));
      record = r;
    } catch (IllegalStateException e) {
      // ECore is stopping the plugin: a late message finds the store feed closed. Not tried on each tick.
      trackRefused = true;
      context.log().info("the tracks for the 3D models are not followed: {}", e.getMessage());
    }
    status();
  }

  /**
   * The {@code objects} of a pose of camera {@code c} (brief functions 22 and 23): its near list made
   * again once a second, then the tracks in view, nearest first, at most 32. Empty until the record's
   * first snapshot.
   */
  private JsonArray objects(Camera c, Pose pose, Instant now) {
    TrackRecord r = record;
    if (r == null || !r.loaded()) {
      return JsonArray.of();
    }
    if (c.nearAt == null || Duration.between(c.nearAt, now).toNanos() >= TrackChoice.NEAR_EVERY * 1e9) {
      c.near = TrackChoice.near(r, pose.position());
      c.nearAt = now;
    }
    TrackChoice.Picked picked = TrackChoice.pick(pose, r, c.near, c.platform);
    thisMinute.modelPoses++;
    thisMinute.modelTracks += picked.objects().size();
    thisMinute.overCap += picked.over();
    return picked.objects();
  }

  // ---------------------------------------------------------------- following by id (M10's V6)

  /**
   * Brief function 20 (CR-0056 part 4, G27): the subscription names exactly the cameras' platforms and
   * targets, at most 100 for U1's 50 cameras ({@link ObjectQuery#MAX_IDS} is 500). When that set changes
   * the worker subscribes anew and ends the old subscription; the new one's snapshot replaces the copy,
   * and the old one's late updates are ignored by their generation. With no camera it holds none
   * ({@code ids} refuses an empty set) and the copy is empty. ECore ends it when the plugin stops.
   */
  private void follow(WorkerContext<CameraMsg> ctx) {
    if (!loaded) {
      return;
    }
    var wanted = new HashSet<UUID>();
    for (Camera c : cameras.values()) {
      if (c.platform != null) {
        wanted.add(c.platform);
      }
      if (c.settings.target() != null) {
        wanted.add(c.settings.target());
      }
    }
    copy.retain(wanted); // an object a request checked that no camera took is not kept
    if (wanted.equals(followed) && (following != null || (wanted.isEmpty() && copy.loaded()))) {
      return;
    }
    if (following != null) {
      following.cancel();
      following = null;
    }
    followed = Set.copyOf(wanted);
    long g = ++generation;
    querying = false;
    if (followed.isEmpty()) {
      copy.clear();
      platformsChecked();
      status();
      return;
    }
    copy.expectSnapshot();
    try {
      following = context.store().subscribe(byIds(followed), ctx.self(), u -> new CameraMsg.Updated(g, u));
    } catch (IllegalStateException e) {
      // ECore is stopping the plugin: a late message's change of set finds the store feed closed.
      context.log().info("the cameras' tracks are not followed: {}", e.getMessage());
    }
    status();
  }

  private static ObjectQuery byIds(Set<UUID> ids) {
    return ObjectQuery.all().inWorkspaces(SimulationCopy.WORKSPACE).ids(ids);
  }

  /** Function 20: of {@code a} and {@code b}, the ids the worker does not hold; a null one is left out. */
  private Set<UUID> unknown(@Nullable UUID a, @Nullable UUID b) {
    var ids = new HashSet<UUID>();
    if (a != null && copy.platform(a) == null) {
      ids.add(a);
    }
    if (b != null && copy.platform(b) == null) {
      ids.add(b);
    }
    return ids;
  }

  /** Function 20: one query by id for objects a request names that the worker does not follow; the request waits for it. */
  private void check(EndpointRequest request, CameraMsg.Check check, Set<UUID> ids, WorkerContext<CameraMsg> ctx) {
    ask(request, check, byIds(ids), ctx);
  }

  /**
   * Asks the store for {@code query} with the time left to {@code request}'s deadline, less {@link
   * #REPLY_MARGIN} (SDK 1.11.0, CR-0059 part 7); with too little left, answers at once. A request a test
   * builds by hand has no deadline: it gets the endpoints' timeout from now.
   */
  private void ask(EndpointRequest request, CameraMsg.Check check, ObjectQuery query, WorkerContext<CameraMsg> ctx) {
    Instant now = clock.instant();
    Instant deadline = request.deadline() != null ? request.deadline() : now.plus(UavSimulationPlugin.ENDPOINT_TIMEOUT);
    Instant due = deadline.minus(REPLY_MARGIN);
    Duration left = Duration.between(now, due);
    if (left.compareTo(MIN_ASK) < 0) {
      respond(request, 503, error("the store did not answer in time; try again", null));
      return;
    }
    context.store().query(query, left, ctx.self(), r -> new CameraMsg.Checked(request, check, due, r));
  }

  /**
   * A request's query answered: the objects it found join the copy (until {@link #follow} drops those
   * no camera took), and the request goes on from the start, without asking again. An import gets
   * Simulation's objects to search by name.
   */
  private void checked(EndpointRequest request, CameraMsg.Check check, QueryResult result, WorkerContext<CameraMsg> ctx) {
    switch (result) {
      case QueryResult.Found f when check == CameraMsg.Check.IMPORT -> importFile(request, ctx, f);
      case QueryResult.Found f when check == CameraMsg.Check.SCENARIO -> scenario(request, ctx, f);
      case QueryResult.Found f -> {
        copy.add(f.objects(), f.layers(), clock.instant());
        if (check == CameraMsg.Check.CREATE) {
          create(request, ctx, true);
        } else {
          change(request, ctx, true);
        }
      }
      case QueryResult.Failed(String reason) when check == CameraMsg.Check.IMPORT ->
          respond(request, 409, error("Simulation's objects could not be searched by name (" + reason + "); at most " + IMPORT_LIMIT
              + " are searched; nothing was imported", null));
      case QueryResult.Failed(String reason) when check == CameraMsg.Check.SCENARIO ->
          respond(request, 503, error("the store could not look up the simulation's tracks (" + reason + "); nothing was changed", null));
      case QueryResult.Failed(String reason) -> respond(request, 503, error("the store could not check the track: " + reason, null));
      case QueryResult.TimedOut() -> respond(request, 503, error("the store did not answer in time; try again", null));
    }
  }

  // ---------------------------------------------------------------- storage

  private void document(DocumentResult result, WorkerContext<CameraMsg> ctx) {
    switch (result) {
      case DocumentResult.Found(String key, JsonObject value) when reading.remove(key) -> {
        if (key.equals(INDEX)) {
          readIndex(value, ctx);
        } else {
          readCamera(value);
        }
        loadedIfRead();
      }
      case DocumentResult.Missing(String key) when reading.remove(key) -> {
        if (!key.equals(INDEX)) {
          context.log().warn("camera document {} is missing; its camera is dropped", key);
        }
        loadedIfRead();
      }
      case DocumentResult.Written w when writeProblem != null -> {
        writeProblem = null;
        status();
      }
      case DocumentResult.Failed(String key, String reason) -> {
        if (reading.remove(key)) {
          readProblem = "cameras could not be read: " + reason;
        } else {
          writeProblem = "cameras could not be saved: " + reason;
        }
        context.log().warn("document {}: {}", key, reason);
        loadedIfRead();
        status();
      }
      default -> {
        // a write's answer, or an answer to a read no longer waited for
      }
    }
  }

  private void readIndex(JsonObject index, WorkerContext<CameraMsg> ctx) {
    if (!(index.get("ids") instanceof JsonArray ids)) {
      return;
    }
    for (JsonValue v : ids.values()) {
      UUID id = v instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
      if (id != null) {
        reading.add(key(id));
        context.documents().get(key(id), ctx.self(), CameraMsg.Document::new);
      }
    }
  }

  /** A stored camera: back stopped, with its settings (brief function 1, criterion 5). */
  private void readCamera(JsonObject doc) {
    UUID id = doc.get("id") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
    JsonValue storedPlatform = doc.get("platform");
    UUID platform = storedPlatform instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
    // A null platform is an imported camera's "Platform missing" (function 19); anything else unreadable drops it.
    if (id == null || platform == null && !(storedPlatform instanceof JsonNull) || !(doc.get("settings") instanceof JsonObject stored)) {
      context.log().warn("a camera document cannot be read; it is dropped");
      return;
    }
    try {
      String name = doc.get("platformName") instanceof JsonString s ? s.value() : null;
      Camera c = new Camera(id, platform, name, CameraSettings.parse(stored, CameraSettings.DEFAULTS));
      c.outputName = c.settings.output() != null && doc.get("outputName") instanceof JsonString s ? s.value() : null;
      c.targetName = c.settings.target() != null && doc.get("targetName") instanceof JsonString s ? s.value() : null;
      cameras.put(id, c);
    } catch (CameraSettings.Invalid e) {
      context.log().warn("camera {}: stored {} is not valid ({}); it is dropped", id, e.field, e.getMessage());
    }
  }

  private void loadedIfRead() {
    if (!loaded && reading.isEmpty()) {
      loaded = true;
      platformsChecked(); // the snapshot may have come first
      status();
    }
  }

  private void save(Camera camera, WorkerContext<CameraMsg> ctx) {
    context.documents().put(key(camera.id), camera.document(), ctx.self(), CameraMsg.Document::new);
  }

  private void saveIndex(WorkerContext<CameraMsg> ctx) {
    var ids = new ArrayList<JsonValue>();
    cameras.keySet().forEach(id -> ids.add(JsonString.of(id.toString())));
    context.documents().put(INDEX, JsonObject.builder().put("ids", new JsonArray(ids)).build(), ctx.self(), CameraMsg.Document::new);
  }

  // ---------------------------------------------------------------- the platforms and the frames

  /** A running camera whose platform is gone stops by itself (brief function 8). */
  private void platformsChecked() {
    if (!copy.loaded()) {
      return;
    }
    boolean changed = false;
    for (Camera c : cameras.values()) {
      Platform p = c.platform == null ? null : copy.platform(c.platform);
      boolean gone = c.platform != null && p == null; // a missing platform (function 19) is not a gone one
      if (p != null && p.name() != null) {
        c.platformName = p.name();
      }
      Platform t = c.settings.target() == null ? null : copy.platform(c.settings.target());
      if (t != null && t.name() != null) {
        c.targetName = t.name();
      }
      if (gone && c.running()) {
        halt(c);
        changed = true;
      }
      changed |= gone != c.platformGone;
      c.platformGone = gone;
    }
    if (changed) {
      status();
    }
  }

  private void tick(UUID id) {
    Camera c = cameras.get(id);
    if (c == null || !c.running()) {
      return; // a tick that was on its way when the camera stopped
    }
    Platform platform = c.platform == null ? null : copy.platform(c.platform);
    Pose.Setup setup = c.settings.setup(c.command);
    if (platform == null || setup == null) {
      halt(c);
      c.platformGone = c.platform != null && platform == null;
      status();
      return;
    }
    Instant now = clock.instant();
    Fix target = null;
    if (c.settings.mode() == CameraSettings.Mode.TRACK_OBJECT && c.settings.target() != null) {
      Platform t = copy.platform(c.settings.target());
      target = t == null ? null : t.fix();
    }
    Duration sinceStart = Duration.between(c.startedAt, now);
    Pose.Computed computed = Pose.at(c.id.toString(), setup, platform, target, now, sinceStart, c.last, c.easing);
    c.last = computed.pose().aim();
    c.easing = computed.easing();
    Pose pose = c.sway == null ? computed.pose() : computed.pose().swayed(c.sway.at(sinceStart.toNanos() / 1e9));
    // CR-0055 and CR-0059 part 3 point 7: a change of the overlay or the 3D models reaches the next pose
    JsonObject payload = PoseJson.of(pose, c.settings.overlay(), c.settings.models() ? objects(c, pose, now) : null, c.settings.modelSoftness());
    c.pose = payload;
    c.lastPose = pose;
    c.poseClassification = pose.label().classification();
    if (computed.targetGone() != c.targetGone) {
      c.targetGone = computed.targetGone();
      status();
    }
    c.poses++;
    thisMinute.poses++;
    if (computed.held()) {
      thisMinute.held++;
    }
    send(c, pose, payload);
  }

  /**
   * An item of the camera-control channel (M11, functions 28 and 29): the newest command for the
   * Controlled camera on the item's platform, running or stopped (U16); for a platform without one,
   * or a camera in another mode, counted and dropped.
   */
  private void control(DeclaredItem item) {
    Camera c = null;
    for (Camera k : cameras.values()) {
      if (item.id().equals(k.platform) && k.settings.mode() == CameraSettings.Mode.CONTROLLED) {
        c = k; // U2: one camera per platform
      }
    }
    Command command = c == null ? null : ControlJson.command(item.payload());
    if (c == null || command == null) {
      thisMinute.controlDropped++;
      return;
    }
    c.command = command;
    thisMinute.controlReceived++;
  }

  /**
   * Sends one pose to the camera's output (brief section 4, function 9): nothing without an output
   * (C3) or while it is missing (C4); nothing, counted and shown, for a height outside the kind's
   * bounds (C5). A send ECore refuses is a bug here: counted, logged once per start, never retried (C6).
   */
  private void send(Camera c, Pose pose, JsonObject payload) {
    ChannelId output = c.settings.output();
    if (output == null || missing(c)) {
      c.notSent = null; // the state says why: no output, or Output missing
      return;
    }
    double height = Objects.requireNonNull(pose.position().altitude());
    if (height < MIN_SEND_HEIGHT || height > MAX_SEND_HEIGHT) {
      thisMinute.notSent++;
      c.notSent = "the platform's height, " + Math.round(height) + " m, is outside −1 000 to 20 000 m";
      return;
    }
    c.notSent = null; // a refusal below sets it again
    SendResult result;
    try {
      result = context.channels().send(output, new DeclaredItem(KIND, c.id, pose.label(), payload));
    } catch (IllegalArgumentException e) {
      thisMinute.refused++;
      c.notSent = "refused by ECore: " + e.getMessage();
      if (!c.refusalLogged) {
        c.refusalLogged = true;
        context.log().warn("camera {}: ECore refused its pose for {}: {}", c.id, output, e.getMessage());
      }
      if (!c.refused) {
        c.refused = true;
        status();
      }
      return;
    }
    switch (result) {
      case ACCEPTED -> {
        thisMinute.sent++;
        c.sent++;
        c.notSent = null;
        if (c.refused) {
          c.refused = false;
          status();
        }
      }
      case DROPPED -> thisMinute.dropped++;
      case CLOSED -> {
        thisMinute.closed++;
        c.closed = true;
        status();
      }
    }
  }

  /** The output on offer by this id that takes the pose kind, or {@code null}. */
  private @Nullable ChannelInfo onOffer(@Nullable ChannelId id) {
    if (id == null) {
      return null;
    }
    ChannelInfo info = outputs.find(id).orElse(null);
    return info != null && info.takesDeclared(KIND) ? info : null;
  }

  /** C4: the camera has an output, and it is not on offer or answered {@code CLOSED}. */
  private boolean missing(Camera c) {
    return c.settings.output() != null && (c.closed || onOffer(c.settings.output()) == null);
  }

  private void run(Camera c, WorkerContext<CameraMsg> ctx) {
    halt(c);
    c.startedAt = clock.instant();
    c.last = null;
    c.easing = null;
    c.targetGone = false;
    c.refused = false;
    c.refusalLogged = false;
    c.notSent = null;
    c.near = List.of();
    c.nearAt = null;
    c.sway = sway(c);
    c.timer = context.timers().every(c.settings.frame().period(), ctx.self(), new CameraMsg.Tick(c.id));
  }

  private static void halt(Camera c) {
    if (c.timer != null) {
      c.timer.cancel();
      c.timer = null;
    }
    c.sway = null;
  }

  /** The camera's micro sway from its settings, or {@code null} when it is off. */
  private static @Nullable Sway sway(Camera c) {
    return c.settings.sway() ? new Sway(c.settings.swaySettings()) : null;
  }

  // ---------------------------------------------------------------- the endpoints

  /**
   * The cameras show and name Simulation's objects, so every endpoint also needs the workspace's view
   * permission (brief section 6; ADR-0039). ECore checks the plugin's own permission; this one is
   * checked here, and refused with 403 like ECore's.
   */
  private static boolean seesSimulation(EndpointRequest request) {
    if (request.user().has(WORKSPACE_VIEW)) {
      return true;
    }
    respond(request, 403, error("you may not see the Simulation workspace", null));
    return false;
  }

  private boolean ready(EndpointRequest request) {
    if (!loaded || !copy.loaded()) {
      respond(request, 503, error("the cameras are loading; try again", null));
      return false;
    }
    return true;
  }

  /**
   * {@code GET /footprints} (M10's V4, brief function 18; ADR-0066 point 4): for each running camera
   * with a pose, from its latest pose with the sway, the footprint's four corners and the centre's point
   * on flat ground at 0 m HAE, each {@code [longitude, latitude]}, and which were cut at 20 km. Computed
   * here, on request, from what the worker holds; nothing is stored or sent. The user needs this
   * plugin's view and Simulation's (checked before), which is M10's read access to the platform.
   */
  private void footprints(EndpointRequest request) {
    if (!ready(request)) {
      return;
    }
    var list = new ArrayList<JsonValue>();
    for (Camera c : cameras.values()) {
      Pose pose = c.lastPose;
      if (!c.running() || pose == null) {
        continue;
      }
      Footprint f = Footprint.of(pose);
      var corners = new ArrayList<JsonValue>();
      var cut = new ArrayList<JsonValue>();
      for (Footprint.Ground g : f.corners()) {
        corners.add(lonLat(g.longitude(), g.latitude()));
        cut.add(JsonBoolean.of(g.cut()));
      }
      list.add(JsonObject.builder().put("camera", JsonString.of(c.id.toString()))
          .put("position", lonLat(f.camera().longitude(), f.camera().latitude()))
          .put("corners", new JsonArray(corners)).put("cut", new JsonArray(cut))
          .put("centre", lonLat(f.centre().longitude(), f.centre().latitude())).put("centreCut", JsonBoolean.of(f.centre().cut())).build());
    }
    respond(request, 200, JsonObject.builder().put("footprints", new JsonArray(list)).build());
  }

  private static JsonArray lonLat(double lon, double lat) {
    return new JsonArray(java.util.List.of(JsonNumber.of(lon), JsonNumber.of(lat)));
  }

  // ---------------------------------------------------------------- the cameras' file (M10's V5)

  /**
   * {@code GET /cameras/export} (brief function 19): every camera with its settings, the sway's and the
   * overlay's included, and its platform, target and output by id and name ({@link CamerasFile}). A
   * missing platform has no id, only its last known name, which the next import searches by.
   */
  private void export(EndpointRequest request) {
    if (!ready(request)) {
      return;
    }
    var list = new ArrayList<JsonValue>();
    for (Camera c : cameras.values()) {
      Platform p = c.platform == null ? null : copy.platform(c.platform);
      String platformName = p != null && p.name() != null ? p.name() : c.platformName;
      UUID target = c.settings.target();
      Platform t = target == null ? null : copy.platform(target);
      ChannelId output = c.settings.output();
      list.add(JsonObject.builder()
          .put("platform", CamerasFile.reference(c.platform == null ? null : c.platform.toString(), platformName))
          .put("target", target == null ? JsonNull.INSTANCE : CamerasFile.reference(target.toString(), t != null && t.name() != null ? t.name() : c.targetName))
          .put("output", output == null ? JsonNull.INSTANCE : CamerasFile.reference(output.toString(), outputName(c) instanceof JsonString s ? s.value() : null))
          .put("settings", c.settings.json().without("target").without("output"))
          .build());
    }
    respond(request, 200, CamerasFile.write(list, context.pluginVersion(), clock.instant()));
  }

  /**
   * {@code POST /cameras/import} (brief function 19; Q12 A). The file is checked whole first ({@link
   * CamerasFile#read}, and U1's 50 with the cameras here): a refusal adds nothing. Then each camera is
   * added, stopped, with a new id, never replacing one; the answer reports each.
   */
  private void importFile(EndpointRequest request, WorkerContext<CameraMsg> ctx, QueryResult.@Nullable Found simulation) {
    if (!ready(request)) {
      return;
    }
    CamerasFile file;
    try {
      file = CamerasFile.read(request.body());
    } catch (CamerasFile.Refused e) {
      respond(request, 400, error(e.getMessage(), null));
      return;
    }
    if (cameras.size() + file.cameras().size() > MAX_CAMERAS) {
      respond(request, 409, error("at most " + MAX_CAMERAS + " cameras: " + cameras.size() + " here and " + file.cameras().size()
          + " in the file; nothing was imported", null));
      return;
    }
    if (simulation == null) {
      // Function 20: the search by id and by name is one query of Simulation's objects; the file is checked again then.
      ask(request, CameraMsg.Check.IMPORT, ObjectQuery.all().inWorkspaces(SimulationCopy.WORKSPACE).limit(IMPORT_LIMIT), ctx);
      return;
    }
    copy.add(simulation.objects(), simulation.layers(), clock.instant()); // follow() keeps only the platforms and targets taken
    var report = new ArrayList<JsonValue>();
    for (CamerasFile.Entry e : file.cameras()) {
      report.add(add(e, ctx));
    }
    saveIndex(ctx);
    status();
    respond(request, 200, JsonObject.builder().put("report", new JsonArray(report)).build());
  }

  /**
   * One imported camera, added. Its platform by id in Simulation, else by name when one symbol alone has
   * it, else none: "Platform missing"; a track that already has a camera (U2, also one added earlier in
   * this file) takes none. Its target the same way, else kept by its id (Target gone, U7). Its output by
   * id: kept, also while it is not on offer (Output missing, C4), unless another camera has chosen it (U10).
   */
  private JsonObject add(CamerasFile.Entry e, WorkerContext<CameraMsg> ctx) {
    var notes = new ArrayList<String>();
    var missing = new ArrayList<JsonValue>();
    UUID platform = inSimulation(e.platform());
    if (platform == null) {
      notes.add("Platform missing: no track in Simulation has its id, or alone its name");
    } else if (onPlatform(platform, null) != null) {
      notes.add("Platform missing: its track already has a camera");
      platform = null;
    } else if (!platform.equals(e.platform().id())) {
      notes.add("platform found by name");
    }
    if (platform == null) {
      missing.add(JsonString.of("platform"));
    }
    boolean tracks = e.settings().mode() == CameraSettings.Mode.TRACK_OBJECT;
    UUID target = null;
    String targetName = null;
    UUID found = null;
    if (e.target() != null) {
      found = inSimulation(e.target());
      UUID kept = e.target().id();
      // The target cannot be the platform (section 5), neither as found nor as kept.
      if (found != null && found.equals(platform)) {
        found = null;
      }
      if (kept != null && kept.equals(platform)) {
        kept = null;
      }
      target = found != null ? found : kept;
      Platform t = found == null ? null : copy.platform(found);
      targetName = target == null ? null : t != null && t.name() != null ? t.name() : e.target().name();
      if (tracks && found != null && !found.equals(e.target().id())) {
        notes.add("target found by name");
      }
    }
    if (tracks && found == null) {
      // Track an object: a target kept by its id is Target gone (U7); without one it cannot start until it has one (B4).
      notes.add(target == null ? "no target" : "Target gone");
      missing.add(JsonString.of("target"));
    }
    ChannelId output = null;
    String outputName = null;
    if (e.output() != null) {
      Camera by = onOutput(e.output().id());
      if (by != null) {
        notes.add("no output: " + (e.output().name() == null ? e.output().id() : e.output().name()) + " is used by the camera on "
            + (by.platformName == null ? "a track without a name" : by.platformName));
        missing.add(JsonString.of("output"));
      } else {
        output = e.output().id();
        ChannelInfo info = onOffer(output);
        outputName = info != null ? info.name() : e.output().name();
        if (info == null) {
          notes.add("Output missing");
          missing.add(JsonString.of("output"));
        }
      }
    }
    CameraSettings settings = e.settings().withLinks(target, output);
    Platform at = platform == null ? null : copy.platform(platform);
    if (at != null) {
      settings = settings.withDefaultPoint(at.fix().position());
    }
    Camera c = new Camera(UUID.randomUUID(), platform, at != null ? at.name() : e.platform().name(), settings);
    c.targetName = targetName;
    c.outputName = outputName;
    cameras.put(c.id, c);
    save(c, ctx);
    String name = c.platformName == null ? "(no name)" : c.platformName;
    return JsonObject.builder().put("camera", JsonString.of(c.id.toString())).put("name", JsonString.of(name))
        .put("missing", new JsonArray(missing))
        .put("text", JsonString.of(name + ": added" + (notes.isEmpty() ? "" : " (" + String.join("; ", notes) + ")"))).build();
  }

  /** A scenario's request (function 33): its part, its old-to-new ids, and whether it replaces the cameras. */
  private record ScenarioPart(CamerasFile file, Map<UUID, UUID> remap, boolean asNew) {

    /**
     * The ids a reference may become, in order: the one {@code remap} gives it, then its own (the brief's
     * "else its own id when that object still exists", also when remap's object is not there).
     */
    List<UUID> ids(CamerasFile.@Nullable Ref ref) {
      if (ref == null || ref.id() == null) {
        return List.of();
      }
      UUID mapped = remap.get(ref.id());
      return mapped == null || mapped.equals(ref.id()) ? List.of(ref.id()) : List.of(mapped, ref.id());
    }
  }

  /** {@code {part, remap, mode}}, checked whole: the part as function 19's file (it may hold no camera), the ids as UUIDs. */
  private static ScenarioPart scenarioPart(@Nullable JsonValue body) throws CamerasFile.Refused {
    if (!(body instanceof JsonObject b)) {
      throw new CamerasFile.Refused("the body must be {\"part\": …, \"remap\": {…}, \"mode\": \"as-new\" or \"merge\"}");
    }
    boolean asNew;
    if (b.get("mode") instanceof JsonString m && m.value().equals("as-new")) {
      asNew = true;
    } else if (b.get("mode") instanceof JsonString m && m.value().equals("merge")) {
      asNew = false;
    } else {
      throw new CamerasFile.Refused("mode must be \"as-new\" or \"merge\"");
    }
    var remap = new HashMap<UUID, UUID>();
    if (b.get("remap") instanceof JsonObject r) {
      for (var e : r.members().entrySet()) {
        // The scenario's remap holds every object, not only the cameras': an entry that is not an object
        // id to an object id names nothing a camera can have, so it is left out, not a reason to refuse.
        UUID from = CameraSettings.uuid(e.getKey());
        UUID to = e.getValue() instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
        if (from != null && to != null) {
          remap.put(from, to);
        }
      }
    } else if (b.get("remap") != null) {
      throw new CamerasFile.Refused("remap must be an object of the simulation's old ids to its new ones");
    }
    return new ScenarioPart(CamerasFile.read(b.get("part"), true), Map.copyOf(remap), asNew);
  }

  /**
   * {@code POST /cameras/scenario} (M11's V2; brief function 33, U17): a scenario's cameras, after its
   * objects. The part is checked as function 19's file, and U1's 50 with the cameras kept: a refusal
   * changes nothing. The cameras' platforms and targets are looked up by id in one query; then {@code
   * as-new} removes every camera (stopping the running ones), and each camera of the part is added,
   * stopped, or dropped. Unlike function 19's file, no search by name and no "Platform missing".
   */
  private void scenario(EndpointRequest request, WorkerContext<CameraMsg> ctx, QueryResult.@Nullable Found found) {
    if (!ready(request)) {
      return;
    }
    ScenarioPart part;
    try {
      part = scenarioPart(request.body());
    } catch (CamerasFile.Refused e) {
      respond(request, 400, error(e.getMessage(), null));
      return;
    }
    int kept = part.asNew() ? 0 : cameras.size();
    if (kept + part.file().cameras().size() > MAX_CAMERAS) {
      respond(request, 409, error("at most " + MAX_CAMERAS + " cameras: " + kept + " here and " + part.file().cameras().size()
          + " in the simulation; nothing was added", null));
      return;
    }
    if (found == null) {
      var ids = new HashSet<UUID>();
      for (CamerasFile.Entry e : part.file().cameras()) {
        ids.addAll(part.ids(e.platform()));
        ids.addAll(part.ids(e.target()));
      }
      if (!ids.isEmpty()) {
        ask(request, CameraMsg.Check.SCENARIO, byIds(ids), ctx);
        return;
      }
      found = new QueryResult.Found(List.of(), List.of(), 0);
    }
    copy.add(found.objects(), found.layers(), clock.instant()); // follow() keeps only the platforms and targets taken
    if (part.asNew()) {
      for (Camera c : List.copyOf(cameras.values())) {
        halt(c);
        cameras.remove(c.id);
        context.documents().delete(key(c.id), ctx.self(), CameraMsg.Document::new);
      }
    }
    var lines = new ArrayList<JsonValue>();
    for (CamerasFile.Entry e : part.file().cameras()) {
      lines.add(fromScenario(e, part, ctx));
    }
    saveIndex(ctx);
    status();
    respond(request, 200, JsonObject.builder().put("lines", new JsonArray(lines)).build());
  }

  /**
   * One camera of a scenario (function 33): its platform by the id {@code remap} gives it, else its own
   * when that object is in Simulation; else, or when the platform has a camera already (U2), it is
   * dropped and named. Its target the same way, else kept by that id (Target gone, U7); its output by
   * id as function 19's (Output missing, C4; none when another camera has it, U10). Added stopped.
   */
  private JsonObject fromScenario(CamerasFile.Entry e, ScenarioPart part, WorkerContext<CameraMsg> ctx) {
    UUID platform = found(part.ids(e.platform()));
    Platform at = platform == null ? null : copy.platform(platform);
    String name = at != null && at.name() != null ? at.name() : e.platform().name() != null ? e.platform().name() : "(no name)";
    if (at == null || onPlatform(platform, null) != null) {
      String why = at == null ? "no track in Simulation has its platform's id" : "its platform has a camera already";
      return JsonObject.builder().put("camera", JsonString.of("#" + e.number())).put("name", JsonString.of(name)).put("outcome", JsonString.of("dropped"))
          .put("missing", JsonArray.of(JsonString.of("platform"))).put("text", JsonString.of(name + ": dropped (" + why + ")")).build();
    }
    var notes = new ArrayList<String>();
    var missing = new ArrayList<JsonValue>();
    List<UUID> targets = part.ids(e.target());
    UUID target = found(targets);
    if (target == null && !targets.isEmpty()) {
      target = targets.get(0); // kept by remap's id, else its own: Target gone (U7)
    }
    if (target != null && target.equals(platform)) {
      target = null; // the target cannot be the platform (section 5)
    }
    Platform t = target == null ? null : copy.platform(target);
    if (e.settings().mode() == CameraSettings.Mode.TRACK_OBJECT && t == null) {
      notes.add(target == null ? "no target" : "Target gone");
      missing.add(JsonString.of("target"));
    }
    ChannelId output = null;
    String outputName = null;
    if (e.output() != null) {
      Camera by = onOutput(e.output().id());
      if (by != null) {
        notes.add("no output: " + (e.output().name() == null ? e.output().id() : e.output().name()) + " is used by the camera on "
            + (by.platformName == null ? "a track without a name" : by.platformName));
        missing.add(JsonString.of("output"));
      } else {
        output = e.output().id();
        ChannelInfo info = onOffer(output);
        outputName = info != null ? info.name() : e.output().name();
        if (info == null) {
          notes.add("Output missing");
          missing.add(JsonString.of("output"));
        }
      }
    }
    CameraSettings settings = e.settings().withLinks(target, output).withDefaultPoint(at.fix().position());
    Camera c = new Camera(UUID.randomUUID(), platform, at.name(), settings);
    c.targetName = target == null ? null : t != null ? t.name() : e.target() == null ? null : e.target().name();
    c.outputName = outputName;
    cameras.put(c.id, c);
    save(c, ctx);
    var line = JsonObject.builder().put("camera", JsonString.of(c.id.toString())).put("name", JsonString.of(name)).put("outcome", JsonString.of("added"));
    if (!missing.isEmpty()) {
      line.put("missing", new JsonArray(missing));
    }
    return line.put("text", JsonString.of(name + ": added" + (notes.isEmpty() ? "" : " (" + String.join("; ", notes) + ")"))).build();
  }

  /** The first of {@code ids} that is in Simulation, or {@code null}. */
  private @Nullable UUID found(List<UUID> ids) {
    for (UUID id : ids) {
      if (copy.platform(id) != null) {
        return id;
      }
    }
    return null;
  }

  /** The object {@code ref} names in Simulation: by its id, else by its name when one symbol alone has it; else {@code null}. */
  private @Nullable UUID inSimulation(CamerasFile.Ref ref) {
    if (ref.id() != null && copy.platform(ref.id()) != null) {
      return ref.id();
    }
    return ref.name() == null ? null : copy.onlyNamed(ref.name());
  }

  /** The camera that has chosen output {@code id}, also while it is missing, or {@code null} (U10). */
  private @Nullable Camera onOutput(ChannelId id) {
    for (Camera c : cameras.values()) {
      if (id.equals(c.settings.output())) {
        return c;
      }
    }
    return null;
  }

  /**
   * {@code POST /cameras}: {@code {platform, …settings}} (brief functions 2 and 13). A platform or
   * target the worker does not follow is first checked by one query by id (function 20); {@code
   * checked} is the request's second pass, after it.
   */
  private void create(EndpointRequest request, WorkerContext<CameraMsg> ctx, boolean checked) {
    if (!ready(request)) {
      return;
    }
    if (!(request.body() instanceof JsonObject body)) {
      respond(request, 400, error("the body must be {\"platform\": \"<track id>\", …settings}", null));
      return;
    }
    UUID platform = body.get("platform") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
    if (!checked && platform != null) {
      Set<UUID> unknown = unknown(platform, body.get("target") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null);
      if (!unknown.isEmpty()) {
        check(request, CameraMsg.Check.CREATE, unknown, ctx);
        return;
      }
    }
    if (platform == null || copy.platform(platform) == null) {
      respond(request, 404, error("not a symbol in the Simulation workspace", "platform"));
      return;
    }
    Camera onIt = onPlatform(platform, null);
    if (onIt != null) {
      // U2: a track carries one camera; the panel opens that one.
      respond(request, 409, error("the track already has a camera", "platform").with("camera", JsonString.of(onIt.id.toString())));
      return;
    }
    if (cameras.size() >= MAX_CAMERAS) {
      respond(request, 409, error("at most " + MAX_CAMERAS + " cameras", null));
      return;
    }
    CameraSettings settings;
    try {
      settings = CameraSettings.parse(body.without("platform"), CameraSettings.DEFAULTS)
          .withDefaultPoint(copy.platform(platform).fix().position());
      checkTarget(settings, platform, null);
    } catch (CameraSettings.Invalid e) {
      respond(request, 400, error(e.getMessage(), e.field));
      return;
    }
    if (outputRefused(request, settings, null)) {
      return;
    }
    UUID id = UUID.randomUUID();
    if (!body.has("swaySeed")) {
      // brief section 5: a new camera's sway gets a seed of its own, here from its random id
      settings = settings.withSeed(Math.floorMod(id.getLeastSignificantBits(), CameraSettings.MAX_SEED + 1));
    }
    Camera c = new Camera(id, platform, copy.platform(platform).name(), settings);
    c.outputName = outputNameOf(settings.output());
    Platform t = settings.target() == null ? null : copy.platform(settings.target());
    c.targetName = t == null ? null : t.name();
    cameras.put(c.id, c);
    save(c, ctx);
    saveIndex(ctx);
    status();
    respond(request, 200, camera(c));
  }

  /**
   * {@code POST /cameras/{id}}: any settings, and {@code platform} (B7). A new platform or target the
   * worker does not follow is first checked by one query by id (function 20), as for {@link #create}.
   */
  private void change(EndpointRequest request, WorkerContext<CameraMsg> ctx, boolean checked) {
    Camera c = found(request);
    if (c == null) {
      return;
    }
    if (!(request.body() instanceof JsonObject body)) {
      respond(request, 400, error("the body must be an object of settings", null));
      return;
    }
    if (!checked) {
      UUID newPlatform = body.get("platform") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
      UUID newTarget = body.get("target") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
      Set<UUID> unknown = unknown(newPlatform, newTarget == null || newTarget.equals(c.settings.target()) ? null : newTarget);
      if (!unknown.isEmpty()) {
        check(request, CameraMsg.Check.CHANGE, unknown, ctx);
        return;
      }
    }
    UUID platform = c.platform; // null while it is missing (function 19), until "Use selection" names one
    if (body.get("platform") != null) {
      platform = body.get("platform") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
      if (platform == null || copy.platform(platform) == null) {
        respond(request, 404, error("not a symbol in the Simulation workspace", "platform"));
        return;
      }
      Camera onIt = onPlatform(platform, c);
      if (onIt != null) {
        respond(request, 409, error("the track already has a camera", "platform").with("camera", JsonString.of(onIt.id.toString())));
        return;
      }
      // M11's V3 (function 34): by function 2's rules, not the camera's own target, as the request leaves it.
      UUID target = body.has("target") ? (body.get("target") instanceof JsonString s ? CameraSettings.uuid(s.value()) : null) : c.settings.target();
      if (platform.equals(target) && !platform.equals(c.platform)) {
        respond(request, 400, error("the platform cannot be the camera's target; choose another target in Track an object first", "platform"));
        return;
      }
    }
    Platform at = platform == null ? null : copy.platform(platform);
    CameraSettings settings;
    try {
      settings = CameraSettings.parse(body.without("platform"), c.settings);
      if (at != null) {
        settings = settings.withDefaultPoint(at.fix().position());
      }
      checkTarget(settings, platform, c.settings.target());
      CameraSettings.Invalid missing = settings.missing();
      if (c.running() && missing != null) {
        throw missing;
      }
    } catch (CameraSettings.Invalid e) {
      respond(request, 400, error(e.getMessage(), e.field));
      return;
    }
    if (outputRefused(request, settings, c)) {
      return;
    }
    boolean newRate = settings.frame().rate() != c.settings.frame().rate();
    boolean newSway = settings.sway() != c.settings.sway() || !settings.swaySettings().equals(c.settings.swaySettings());
    if (!Objects.equals(settings.output(), c.settings.output())) {
      c.closed = false;
      c.notSent = null;
      c.outputName = outputNameOf(settings.output());
    }
    if (!Objects.equals(settings.target(), c.settings.target())) {
      Platform t = settings.target() == null ? null : copy.platform(settings.target());
      c.targetName = t == null ? null : t.name();
    }
    if (settings.mode() != CameraSettings.Mode.CONTROLLED || !Objects.equals(platform, c.platform)) {
      c.command = null; // U16: a camera in another mode, or on another platform, drops its commands
    }
    if (!Objects.equals(platform, c.platform)) {
      c.near = List.of(); // function 22: the near list is made again from the new platform's position at the next pose
      c.nearAt = null;
    }
    if (settings.mode() != c.settings.mode() || !Objects.equals(settings.target(), c.settings.target()) || !Objects.equals(platform, c.platform)) {
      c.easing = null; // BEJ A: a new aim is taken at once
    }
    c.platform = platform;
    c.platformGone = platform != null && at == null;
    if (at != null) {
      c.platformName = at.name();
    }
    c.settings = settings;
    if (c.running() && newRate) {
      // Function 8: a new frame rate restarts the timer; the sweep's phase still counts from the start (B2).
      Instant started = c.startedAt;
      Aim last = c.last;
      Easing easing = c.easing;
      run(c, ctx);
      c.startedAt = started;
      c.last = last;
      c.easing = easing;
    } else if (c.running() && newSway) {
      c.sway = sway(c); // from the next pose (M10 plan point 8); its time still counts from the start
    }
    save(c, ctx);
    status();
    respond(request, 200, camera(c));
  }

  private void remove(EndpointRequest request, WorkerContext<CameraMsg> ctx) {
    Camera c = found(request);
    if (c == null) {
      return;
    }
    halt(c);
    cameras.remove(c.id);
    saveIndex(ctx);
    context.documents().delete(key(c.id), ctx.self(), CameraMsg.Document::new);
    status();
    respond(request, 200, list());
  }

  /** {@code POST /cameras/{id}/start} (brief function 8; B4). */
  private void start(EndpointRequest request, WorkerContext<CameraMsg> ctx) {
    Camera c = found(request);
    if (c == null) {
      return;
    }
    if (c.platform == null) {
      respond(request, 409, error("the platform is missing; select a track and choose Use selection", "platform"));
      return;
    }
    if (copy.platform(c.platform) == null) {
      c.platformGone = true;
      respond(request, 409, error("the platform is gone; pick another", "platform"));
      return;
    }
    CameraSettings.Invalid missing = c.settings.missing();
    if (missing != null) {
      respond(request, 400, error(missing.getMessage(), missing.field));
      return;
    }
    if (c.settings.mode() == CameraSettings.Mode.TRACK_OBJECT && copy.platform(c.settings.target()) == null) {
      respond(request, 409, error("the target is not in the Simulation workspace", "target"));
      return;
    }
    if (!c.running()) {
      run(c, ctx);
    }
    status();
    respond(request, 200, camera(c));
  }

  private void stop(EndpointRequest request) {
    Camera c = found(request);
    if (c == null) {
      return;
    }
    halt(c);
    status();
    respond(request, 200, camera(c));
  }

  private @Nullable Camera found(EndpointRequest request) {
    if (!ready(request)) {
      return null;
    }
    UUID id = CameraSettings.uuid(request.pathParameter("id"));
    Camera c = id == null ? null : cameras.get(id);
    if (c == null) {
      respond(request, 404, error("no such camera", null));
    }
    return c;
  }

  private @Nullable Camera onPlatform(UUID platform, @Nullable Camera except) {
    for (Camera c : cameras.values()) {
      if (c != except && platform.equals(c.platform)) {
        return c;
      }
    }
    return null;
  }

  /**
   * The output must be on offer and take the pose kind (function 9; C1), unless it is the camera's own
   * missing one, kept; and no other camera may have chosen it (U10; C2). Answers the refusal.
   */
  private boolean outputRefused(EndpointRequest request, CameraSettings settings, @Nullable Camera self) {
    ChannelId output = settings.output();
    if (output == null || self != null && output.equals(self.settings.output())) {
      return false;
    }
    if (onOffer(output) == null) {
      respond(request, 404, error("not an output on offer that takes camera poses", "output"));
      return true;
    }
    for (Camera other : cameras.values()) {
      if (other != self && output.equals(other.settings.output())) {
        respond(request, 409, error("the output is used by another camera", "output").with("camera", JsonString.of(other.id.toString())));
        return true;
      }
    }
    return false;
  }

  /**
   * The target must be a symbol in Simulation, and not the platform (brief section 5). The camera's
   * own target, {@code kept}, may be gone: a camera whose target was deleted can still be saved, and
   * keeps holding its angles (brief function 17, ACW A finding 1; U7).
   */
  private void checkTarget(CameraSettings settings, UUID platform, @Nullable UUID kept) throws CameraSettings.Invalid {
    UUID target = settings.target();
    if (target == null) {
      return;
    }
    if (target.equals(platform)) {
      throw new CameraSettings.Invalid("target", "the target cannot be the platform");
    }
    if (!target.equals(kept) && copy.platform(target) == null) {
      throw new CameraSettings.Invalid("target", "not a symbol in the Simulation workspace");
    }
  }

  // ---------------------------------------------------------------- answers and status

  /** A camera's state, as the panel and the status show it (brief function 10). */
  private String state(Camera c) {
    if (c.running()) {
      if (missing(c)) {
        return "outputMissing";
      }
      return c.targetGone ? "targetGone" : "running";
    }
    if (c.platform == null) {
      return "platformMissing";
    }
    return c.platformGone ? "platformGone" : "stopped";
  }

  private JsonObject camera(Camera c) {
    Platform p = c.platform == null ? null : copy.platform(c.platform);
    String name = p != null ? p.name() : c.platformName;
    return JsonObject.builder()
        .put("id", JsonString.of(c.id.toString()))
        .put("platform", c.platform == null ? JsonNull.INSTANCE : JsonString.of(c.platform.toString()))
        .put("platformName", name == null ? JsonNull.INSTANCE : JsonString.of(name))
        .put("platformPosition", platformPosition(p))
        .put("targetName", targetName(c))
        .put("state", JsonString.of(state(c)))
        .put("running", JsonBoolean.of(c.running()))
        .put("settings", c.settings.json())
        .put("poses", JsonNumber.of(c.poses))
        .put("targetGone", JsonBoolean.of(c.running() && c.targetGone))
        .put("output", c.settings.output() == null ? JsonNull.INSTANCE : JsonString.of(c.settings.output().toString()))
        .put("outputName", outputName(c))
        .put("outputMissing", JsonBoolean.of(missing(c)))
        .put("outputState", outputState(c))
        .put("outputDetail", outputDetail(c))
        .put("sent", JsonNumber.of(c.sent))
        .put("notSent", c.notSent == null || !c.running() ? JsonNull.INSTANCE : JsonString.of(c.notSent))
        // Without its tracks: the list stays small with 50 cameras; the count is beside it.
        .put("pose", c.pose == null || !c.running() ? JsonNull.INSTANCE : c.pose.without("objects"))
        .put("poseTracks", c.pose == null || !c.running() || !(c.pose.get("objects") instanceof JsonArray a) ? JsonNull.INSTANCE : JsonNumber.of(a.size()))
        .put("poseClassification", c.poseClassification == null || !c.running() ? JsonNull.INSTANCE : JsonString.of(c.poseClassification))
        // M11, function 30: a Controlled camera has had a command ("Controlled", else "Controlled (no commands yet)").
        .put("commanded", JsonBoolean.of(c.settings.mode() == CameraSettings.Mode.CONTROLLED && c.command != null))
        .build();
  }

  /**
   * The platform's last reported position, {@code [longitude, latitude]}, or null while it is gone: the
   * form's default point when Track a point is chosen (brief section 5), as {@code withDefaultPoint} is the server's.
   */
  private static JsonValue platformPosition(@Nullable Platform p) {
    if (p == null) {
      return JsonNull.INSTANCE;
    }
    Position at = p.fix().position();
    return JsonArray.of(JsonNumber.of(at.longitude()), JsonNumber.of(at.latitude()));
  }

  /** Track an object's target's name for the panel; null without a target, a name or the target itself. */
  private JsonValue targetName(Camera c) {
    UUID target = c.settings.target();
    Platform t = target == null ? null : copy.platform(target);
    return t == null || t.name() == null ? JsonNull.INSTANCE : JsonString.of(t.name());
  }

  /** The output's name: as offered now, else the last known (a missing output's), else none. */
  private JsonValue outputName(Camera c) {
    if (c.settings.output() == null) {
      return JsonNull.INSTANCE;
    }
    ChannelInfo info = onOffer(c.settings.output());
    String name = info != null ? info.name() : c.outputName;
    return name == null ? JsonNull.INSTANCE : JsonString.of(name);
  }

  /**
   * What the output link says back (function 9, part U): its state as its plugin set it, "ready",
   * "degraded" or "notSending"; null without an output or while it is missing (C4). The camera sends
   * in every state: the link takes items in each, and {@code fmv} needs poses to try again.
   */
  private JsonValue outputState(Camera c) {
    ChannelInfo info = missing(c) ? null : onOffer(c.settings.output());
    return info == null ? JsonNull.INSTANCE : JsonString.of(stateName(info.state()));
  }

  /** The link's plain-text detail for its state, e.g. "No destination"; null as {@link #outputState}. */
  private JsonValue outputDetail(Camera c) {
    ChannelInfo info = missing(c) ? null : onOffer(c.settings.output());
    return info == null ? JsonNull.INSTANCE : JsonString.of(info.stateDetail());
  }

  private static String stateName(ChannelState state) {
    return switch (state) {
      case READY -> "ready";
      case DEGRADED -> "degraded";
      case NOT_SENDING -> "notSending";
    };
  }

  private @Nullable String outputNameOf(@Nullable ChannelId id) {
    ChannelInfo info = onOffer(id);
    return info == null ? null : info.name();
  }

  private JsonObject list() {
    var list = new ArrayList<JsonValue>();
    cameras.values().forEach(c -> list.add(camera(c)));
    // Function 13: the outputs on offer, each with the camera that has chosen it (U10).
    var offered = new ArrayList<JsonValue>();
    for (ChannelInfo info : outputs.channels()) {
      if (info.takesDeclared(KIND)) {
        Camera by = null;
        for (Camera c : cameras.values()) {
          if (info.id().equals(c.settings.output())) {
            by = c;
          }
        }
        offered.add(JsonObject.builder().put("id", JsonString.of(info.id().toString())).put("name", JsonString.of(info.name()))
            .put("camera", by == null ? JsonNull.INSTANCE : JsonString.of(by.id.toString()))
            .put("state", JsonString.of(stateName(info.state()))).put("detail", JsonString.of(info.stateDetail())).build());
      }
    }
    return JsonObject.builder().put("cameras", new JsonArray(list)).put("outputs", new JsonArray(offered)).put("max", JsonNumber.of(MAX_CAMERAS)).build();
  }

  private void status() {
    if (!loaded) {
      context.status().set(PluginState.OK, "loading the cameras");
      return;
    }
    long running = cameras.values().stream().filter(Camera::running).count();
    var states = new LinkedHashMap<String, Integer>();
    cameras.values().forEach(c -> states.merge(state(c), 1, Integer::sum));
    var text = new StringBuilder();
    text.append(cameras.size()).append(cameras.size() == 1 ? " camera" : " cameras").append(", ").append(running).append(" running");
    states.forEach((s, n) -> {
      if (!s.equals("running") && !s.equals("stopped")) {
        text.append(", ").append(n).append(' ').append(switch (s) {
          case "platformGone" -> "platform gone";
          case "platformMissing" -> "platform missing";
          case "outputMissing" -> "output missing";
          default -> "target gone";
        });
      }
    });
    // Part U: running cameras whose link says it is not sending or degraded; text only, the status stays OK (owner, 2026-11-17).
    var linkStates = new LinkedHashMap<ChannelState, Integer>();
    cameras.values().stream().filter(c -> c.running() && !missing(c)).map(c -> onOffer(c.settings.output())).filter(Objects::nonNull)
        .map(ChannelInfo::state).filter(s -> s != ChannelState.READY).sorted().forEach(s -> linkStates.merge(s, 1, Integer::sum));
    linkStates.forEach((s, n) -> text.append(", ").append(n).append(n == 1 ? " output " : " outputs ")
        .append(s == ChannelState.NOT_SENDING ? "not sending" : "degraded"));
    Minute m = lastMinute;
    text.append("; last minute: ").append(m.poses).append(" poses, ").append(m.sent).append(" sent");
    if (m.dropped + m.closed + m.notSent + m.refused > 0) {
      text.append(" (").append(m.dropped).append(" dropped, ").append(m.closed).append(" closed, ").append(m.notSent).append(" not sent, ")
          .append(m.refused).append(" refused)");
    }
    text.append(", ").append(m.held).append(" held");
    text.append("; following ").append(followed.size()).append(followed.size() == 1 ? " track" : " tracks");
    TrackRecord r = record;
    if (r != null || m.modelPoses > 0) {
      // Function 24's status: the record, and last minute's tracks per pose and over the cap.
      double mean = m.modelPoses == 0 ? 0 : (double) m.modelTracks / m.modelPoses;
      int held = r == null ? 0 : r.size();
      text.append("; 3D models: ").append(held).append(held == 1 ? " track" : " tracks").append(" in the record, ")
          .append(String.format(java.util.Locale.ROOT, "%.1f", mean)).append(" per pose, ").append(m.overCap).append(" over the cap");
    }
    boolean controlled = cameras.values().stream().anyMatch(c -> c.settings.mode() == CameraSettings.Mode.CONTROLLED);
    if (controlled || m.controlReceived + m.controlDropped > 0) {
      // Function 30: last minute's camera-control items (the SDK gives a worker no details of its own).
      text.append("; camera-control ").append(m.controlReceived).append(" received, ").append(m.controlDropped).append(" dropped");
    }
    text.append("; new snapshots ").append(copy.newSnapshots());
    var problems = new ArrayList<String>();
    if (readProblem != null) {
      problems.add(readProblem);
    }
    if (writeProblem != null) {
      problems.add(writeProblem);
    }
    long missing = cameras.values().stream().filter(c -> c.running() && missing(c)).count();
    if (missing > 0) {
      problems.add(missing + (missing == 1 ? " running camera's output is missing" : " running cameras' outputs are missing"));
    }
    long refused = cameras.values().stream().filter(c -> c.running() && c.refused).count();
    if (refused > 0) {
      problems.add(refused + (refused == 1 ? " camera's poses are refused by ECore" : " cameras' poses are refused by ECore"));
    }
    if (!problems.isEmpty()) {
      context.status().set(PluginState.DEGRADED, String.join("; ", problems) + "; " + text);
    } else {
      context.status().set(PluginState.OK, text.toString());
    }
  }

  private static JsonObject error(String message, @Nullable String field) {
    var b = JsonObject.builder().put("error", JsonString.of(message));
    if (field != null) {
      b.put("field", JsonString.of(field));
    }
    return b.build();
  }

  private static void respond(EndpointRequest request, int status, JsonObject body) {
    HttpReply reply = HttpReply.json(status, body);
    request.response().respond(new HttpReply(reply.status(), reply.headers().with("Cache-Control", "no-store"), reply.body()));
  }
}
