package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.LinkConfig;
import dev.emcc.plugins.mavlink.link.LinkInbox;
import dev.emcc.plugins.mavlink.link.LinkMsg;
import dev.emcc.plugins.mavlink.link.LinkTasks;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.ClassificationLimit;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.connection.ConnectionEvent;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.ChangeRejection;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.FieldValue;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Ids;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Modifiers;
import dev.emcc.sdk.model.ObjectProperties;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model.TimeAttributes;
import dev.emcc.sdk.store.Change;
import dev.emcc.sdk.store.ChangeOutcome;
import dev.emcc.sdk.store.ObjectQuery;
import dev.emcc.sdk.store.QueryResult;
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.WorkerContext;
import dev.emcc.sdk.worker.SendResult;
import dev.emcc.sdk.worker.WorkerRef;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The worker of one link (the brief, function 2): its layer, its vehicles, their telemetry and the
 * controller's messages. The plugin spawns {@link LinkConfig#MAX_LINKS} of them at its start, since
 * workers cannot be stopped; {@link LinksWorker} gives each link one of them.
 *
 * <p>A link's start: read its document ({@code link.<id>}: the layer's and the vehicles' ids), find
 * the layer and its objects, make what is gone (the layer locked, the vehicles at home), delete the
 * objects of vehicles no longer in the settings, then open the task and send the telemetry.
 *
 * <p>While it runs, the flight model moves the vehicles at 10 Hz ({@link Flight}), the telemetry goes
 * out at 4 Hz and 1 Hz, and once a second each flying vehicle is written, and each vehicle on the
 * ground whose object differs (the brief, function 16).
 */
public final class LinkWorker implements Handler<LinkMsg> {

  /** The Simulation workspace (the simulator's), where the links' layers are. */
  public static final String WORKSPACE = "simulator.simulation";
  /** The vehicles' data type and field (the manifest). */
  public static final String DATA_TYPE = "mavlink.vehicle";
  public static final String PLUGIN = "mavlink";
  public static final String FIELD = "vehicle";
  public static final String FIELD_SET = "mavlink.vehicle";

  /** How long the link waits before it tries again without Simulation. */
  static final Duration RETRY = Duration.ofSeconds(30);
  static final Duration STORE_TIMEOUT = Duration.ofSeconds(10);
  static final Duration FAST = Duration.ofMillis(250);
  static final Duration SLOW = Duration.ofSeconds(1);
  /** The video announcements' repeat (the brief, function 32; M16: half of fmv's 30 s). */
  static final Duration VIDEO_EVERY = Duration.ofSeconds(5);
  /** The flight model's step (the brief, function 13). */
  static final Duration STEP = Duration.ofMillis(100);
  /** The shortest time between two camera items of a vehicle: at most 10 a second (the brief, function 18; a little below 100 ms for the timer's jitter). */
  static final Duration ITEM_MIN = Duration.ofMillis(95);
  /** The controller is heard while its heartbeat came within this. */
  static final Duration HEARD = Duration.ofSeconds(5);

  private final PluginContext context;
  private final int slot;
  private final WorkerRef<LinksMsg> manager;
  private final InstantSource clock;
  private final Instant boot;

  private @Nullable WorkerRef<LinkMsg> self;
  private @Nullable LinkConfig link;
  private @Nullable UUID session;
  private @Nullable ConnectionRef<LinkInbox> task;
  private final List<Cancellable> timers = new ArrayList<>();
  private @Nullable UUID layerId;
  private @Nullable Layer layer;
  /** The vehicles by item id, in the settings' order. */
  private final Map<String, Vehicle> vehicles = new LinkedHashMap<>();
  /** The vehicles' object ids by item id, as the document had them. */
  private final Map<String, UUID> known = new HashMap<>();
  /** The vehicles of a running link whose settings changed: they fly on once the link is back. */
  private final Map<String, Vehicle> carried = new HashMap<>();
  private @Nullable Instant lastStep;
  private String state = "Starting";
  private boolean degraded;
  private @Nullable Instant heardAt;
  private boolean wasHeard;
  private boolean up;
  /** The link's task failed (STPA-6): its vehicles stand still in the model and the picture until the link starts again. */
  private boolean halted;
  private long answers;
  /** {@code uav-simulation}'s camera-control channel, or null (function 17). */
  private @Nullable ChannelId cameraChannel;
  /** The channels that take {@code fmv.vehicle-video} (the brief, function 32). */
  private List<ChannelId> videoChannels = List.of();
  /** What was announced with {@code on} true and not withdrawn, by the vehicle's settings id. */
  private final Map<String, Video.Announced> announced = new LinkedHashMap<>();
  private @Nullable Cancellable videoTimer;
  /** The link's vehicles whose cameras' fields of view are the wrong way round, named for the state, or null. */
  private @Nullable String cameraProblem;
  /** The link's highest classification is not one the server knows: nothing is offered (the brief, function 23), or null. */
  private @Nullable String classificationProblem;

  public LinkWorker(PluginContext context, int slot, WorkerRef<LinksMsg> manager, InstantSource clock) {
    this.context = context;
    this.slot = slot;
    this.manager = manager;
    this.clock = clock;
    this.boot = clock.instant();
  }

  @Override
  public void handle(LinkMsg message, WorkerContext<LinkMsg> ctx) {
    self = ctx.self();
    switch (message) {
      case LinkMsg.Assign a -> assign(a.link());
      case LinkMsg.DocumentRead m when m.session().equals(session) -> documentRead(m.result());
      case LinkMsg.Found m when m.session().equals(session) -> found(m.result());
      case LinkMsg.LayerWritten m when m.session().equals(session) -> layerWritten(m.layer(), m.outcome());
      case LinkMsg.VehicleWritten m when m.session().equals(session) -> vehicleWritten(m.vehicle(), m.outcome());
      case LinkMsg.Retry m when m.session().equals(session) -> begin();
      case LinkMsg.Tick m when m.session().equals(session) -> tick(m.fast());
      case LinkMsg.Step m when m.session().equals(session) -> step();
      case LinkMsg.HandOver m -> handOver(m.request(), m.vehicle(), m.give());
      case LinkMsg.MissionGet m -> missionGet(m.request(), m.vehicle());
      case LinkMsg.MissionRead m when m.session().equals(session) -> missionRead(m.vehicle(), m.result());
      case LinkMsg.CameraChannel m -> {
        cameraChannel = m.channel();
        vehicles.values().forEach(this::cameraUp);
      }
      case LinkMsg.VideoChannels m -> {
        videoChannels = m.channels();
        video(false); // a channel that appears gets the announceable vehicles at once (criterion 44)
      }
      case LinkMsg.VideoTick m -> video(true);
      case LinkMsg.TaskEvent m when m.session().equals(session) -> taskEvent(m.event());
      case LinkMsg.Up m when m.session().equals(session) -> {
        up = true;
        report(heard() ? "Controller heard" : "Waiting for the controller", false);
      }
      case LinkMsg.KeyNotUsable m when m.session().equals(session) -> keyNotUsable();
      case LinkMsg.CannotListen m when m.session().equals(session) ->
          report("Cannot listen on " + m.address() + " (" + m.reason() + ")", true);
      case LinkMsg.Controller m when m.session().equals(session) -> { } // the heartbeat says whether it is heard
      case LinkMsg.Received m when m.session().equals(session) -> received(m.system(), m.component(), m.message());
      case LinkMsg.DocumentWritten m -> {
        if (m.result() instanceof DocumentResult.Failed f) {
          ctx.log().warn("mavlink: the link's document could not be written: {}", f.reason());
        }
      }
      default -> { } // from an earlier session
    }
  }

  // ---- the link's start and stop ----

  private void assign(@Nullable LinkConfig next) {
    if (videoTimer == null) {
      videoTimer = context.timers().every(VIDEO_EVERY, self(), new LinkMsg.VideoTick());
    }
    assignLink(next);
    video(false); // a vehicle turned on or off, renamed, given another port, removed; a link removed or disabled
  }

  private void assignLink(@Nullable LinkConfig next) {
    LinkConfig before = link;
    if (next == null) {
      stop();
      link = null;
      return;
    }
    boolean same = before != null && before.id().equals(next.id());
    link = next;
    if (!next.enabled()) {
      stop();
      report("Disabled", false);
      return;
    }
    if (same && session != null && before.enabled() && before.equals(next)) {
      return;
    }
    // Any other change: start the link again. A running link's vehicles fly on, as they were told;
    // a link that was not running stands its vehicles at their saved positions (function 16).
    Map<String, Vehicle> flying = same && session != null ? new HashMap<>(vehicles) : Map.of();
    stop();
    carried.putAll(flying);
    session = UUID.randomUUID();
    begin();
  }

  private void stop() {
    if (link != null) {
      manager.send(new LinksMsg.View(slot, link.id(), null)); // GET vehicles shows none of a stopped link
    }
    if (task != null) {
      task.stop();
      task = null;
    }
    timers.forEach(Cancellable::cancel);
    timers.clear();
    session = null;
    vehicles.clear();
    known.clear();
    layer = null;
    layerId = null;
    heardAt = null;
    wasHeard = false;
    up = false;
    halted = false;
    lastStep = null;
    carried.clear();
  }

  /** Checks the link, then reads its document. */
  private void begin() {
    LinkConfig l = Objects.requireNonNull(link);
    Integer duplicate = l.duplicateSystemId();
    if (duplicate != null) {
      report("Duplicate system id " + duplicate, true);
      return;
    }
    if (l.signingKey().isEmpty() && !l.onLoopback()) {
      report("Signing key required", true);
      return;
    }
    List<String> wrong = new ArrayList<>();
    for (VehicleConfig v : l.vehicles()) {
      if (v.camera() && !fieldsOfViewOk(v)) {
        wrong.add(v.name());
      }
    }
    cameraProblem = wrong.isEmpty() ? null : "camera off, narrowest field of view above the widest: " + String.join(", ", wrong);
    ClassificationLimit highest = l.highest();
    classificationProblem = context.classifications().knows(highest) ? null
        : "nothing offered, unknown classification " + highest.policy() + " " + highest.classification();
    UUID s = Objects.requireNonNull(session);
    context.documents().get(documentKey(l.id()), self(), r -> new LinkMsg.DocumentRead(s, r));
  }

  static String documentKey(String linkId) {
    return "link." + linkId.toLowerCase(java.util.Locale.ROOT);
  }

  private void documentRead(DocumentResult result) {
    known.clear();
    layerId = null;
    if (result instanceof DocumentResult.Found found) {
      JsonObject doc = found.value();
      layerId = uuid(doc.get("layer"));
      if (doc.get("vehicles") instanceof JsonObject v) {
        v.members().forEach((item, id) -> {
          UUID u = uuid(id);
          if (u != null) {
            known.put(item, u);
          }
        });
      }
    } else if (result instanceof DocumentResult.Failed f) {
      report("Plugin document not readable (" + f.reason() + ")", true);
      retryLater();
      return;
    }
    UUID s = Objects.requireNonNull(session);
    UUID in = layerId != null ? layerId : Ids.uuidV7(); // an id no layer has: the answer lists every layer
    context.store().query(ObjectQuery.all().inLayer(in), STORE_TIMEOUT, self(), r -> new LinkMsg.Found(s, r));
  }

  private void found(QueryResult result) {
    if (!(result instanceof QueryResult.Found found)) {
      report("The object store did not answer", true);
      retryLater();
      return;
    }
    LinkConfig l = Objects.requireNonNull(link);
    UUID s = Objects.requireNonNull(session);
    layer = found.layers().stream().filter(x -> x.id().equals(layerId)).findFirst().orElse(null);
    SecurityLabel label = layerLabel(l);
    if (layer == null) {
      UUID id = Ids.uuidV7();
      double top = found.layers().stream().mapToDouble(x -> x.content().drawOrder()).max().orElse(0) + 1;
      LayerContent content = new LayerContent(l.name(), top, true, label, Extensions.empty(), WORKSPACE).withLocked(Boolean.TRUE);
      context.store().submit(Change.createLayer(id, content), STORE_TIMEOUT, self(), o -> new LinkMsg.LayerWritten(s, id, o));
      return; // the vehicles follow once the layer exists
    }
    if (!layer.content().name().equals(l.name()) || !layer.content().label().equals(label)) {
      LayerContent c = layer.content();
      LayerContent content = new LayerContent(l.name(), c.drawOrder(), c.visible(), label, c.extensions(), null).withLocked(null);
      UUID id = layer.id();
      context.store().submit(Change.updateLayer(layer, content), STORE_TIMEOUT, self(), o -> new LinkMsg.LayerWritten(s, id, o));
    }
    vehiclesFrom(found.objects());
  }

  private static SecurityLabel layerLabel(LinkConfig l) {
    return SecurityLabel.of(l.highest().policy(), l.highest().classification());
  }

  private void layerWritten(UUID id, ChangeOutcome outcome) {
    switch (outcome) {
      case ChangeOutcome.Applied a -> {
        if (a.event().state() instanceof Layer l) {
          boolean made = layer == null;
          layer = l;
          layerId = l.id();
          if (made) {
            vehiclesFrom(List.of());
          }
        }
      }
      case ChangeOutcome.Rejected r when layer == null && r.rejection().code() == ChangeRejection.Code.VALIDATION_FAILED
          && r.rejection().details().stream().anyMatch(d -> d.path().equals("/data/workspace")) -> {
        report("No Simulation workspace", true);
        retryLater();
      }
      case ChangeOutcome.Rejected r -> {
        if (layer == null) {
          report("Layer not made (" + r.rejection().code() + ")", true);
          retryLater();
        }
      }
      case ChangeOutcome.Unknown u -> {
        if (layer == null) {
          report("Layer not made (" + u.reason() + ")", true);
          retryLater();
        }
      }
    }
  }

  private void retryLater() {
    UUID s = Objects.requireNonNull(session);
    timers.add(context.timers().once(RETRY, self(), new LinkMsg.Retry(s)));
  }

  /** The vehicles from the objects found in the layer; then the document, the task and the telemetry. */
  private void vehiclesFrom(List<MapObject> objects) {
    LinkConfig l = Objects.requireNonNull(link);
    UUID s = Objects.requireNonNull(session);
    Map<UUID, MapObject> byId = new HashMap<>();
    objects.forEach(o -> byId.put(o.id(), o));
    vehicles.clear();
    for (VehicleConfig v : l.vehicles()) {
      UUID id = known.get(v.id());
      MapObject stored = id != null ? byId.remove(id) : null;
      Vehicle before = carried.remove(v.id());
      Vehicle vehicle;
      if (before != null && stored != null && before.objectId.equals(stored.id())) {
        vehicle = before; // the link's settings changed while it ran: it flies on
        vehicle.config = v;
        vehicle.writing = false;
      } else {
        vehicle = new Vehicle(v, stored != null ? stored.id() : Ids.uuidV7());
        if (stored != null && stored.content().geometry() instanceof Geometry.Point p) {
          vehicle.standAt(p.coordinates().longitude(), p.coordinates().latitude()); // on the ground below where it was (function 16)
        }
      }
      if (stored != null) {
        vehicle.version = stored.version();
        vehicle.stored = stored;
      }
      vehicles.put(v.id(), vehicle);
      cameraUp(vehicle);
      write(vehicle);
      String key = Mission.documentKey(v.id());
      if (vehicle != before && key != null) {
        context.documents().get(key, self(), r -> new LinkMsg.MissionRead(s, v.id(), r)); // kept, not running (function 16)
      }
    }
    carried.clear();
    for (String item : known.keySet()) {
      String key = Mission.documentKey(item);
      if (!vehicles.containsKey(item) && key != null) {
        context.documents().delete(key, self(), LinkMsg.DocumentWritten::new); // a vehicle no longer in the settings: its mission too
      }
    }
    // Objects of vehicles no longer in the settings are deleted (M15); other objects in the layer stay.
    for (MapObject gone : byId.values()) {
      if (DATA_TYPE.equals(gone.content().dataType())) {
        context.store().submit(Change.deleteObject(gone), STORE_TIMEOUT, self(), o -> new LinkMsg.VehicleWritten(s, "", o));
      }
    }
    saveDocument();
    startTask();
  }

  private void saveDocument() {
    LinkConfig l = Objects.requireNonNull(link);
    JsonObject.Builder ids = JsonObject.builder();
    vehicles.forEach((item, v) -> ids.put(item, JsonString.of(v.objectId.toString())));
    JsonObject doc = JsonObject.builder().put("layer", JsonString.of(Objects.requireNonNull(layerId).toString())).put("vehicles", ids.build()).build();
    context.documents().put(documentKey(l.id()), doc, self(), LinkMsg.DocumentWritten::new);
  }

  private void startTask() {
    LinkConfig l = Objects.requireNonNull(link);
    UUID s = Objects.requireNonNull(session);
    try {
      task = LinkTasks.start(context, l, s, self(), clock);
    } catch (IllegalArgumentException | IllegalStateException e) {
      report("Cannot start (" + e.getMessage() + ")", true);
      return;
    }
    report("Waiting for the controller", false);
    videoDetails(); // the new task's details
    timers.add(context.timers().every(FAST, self(), new LinkMsg.Tick(s, true)));
    timers.add(context.timers().every(SLOW, self(), new LinkMsg.Tick(s, false)));
    timers.add(context.timers().every(STEP, self(), new LinkMsg.Step(s)));
    lastStep = clock.instant();
  }

  private void taskEvent(ConnectionEvent event) {
    switch (event) {
      case ConnectionEvent.Running e -> { }
      case ConnectionEvent.Restarting e -> {
        up = false;
        if (!degraded) {
          report("Restarting (" + e.reason() + ")", true);
        }
      }
      case ConnectionEvent.Failed e -> {
        up = false;
        task = null;
        report("Failed (" + e.reason() + ")", true);
        halt();
      }
      case ConnectionEvent.Stopped e -> up = false;
    }
  }

  /**
   * The link's task failed (the external review's STPA-6): nothing is saved any more, so each
   * vehicle is written once more where it is, with speed 0 and the time it was observed, and its
   * flight model stops. Otherwise the picture would show it moving on at its last speed and course.
   * A link that is stopped or restarted keeps its vehicles as the brief says (function 16).
   */
  private void halt() {
    halted = true;
    if (layerId == null || session == null) {
      return; // no vehicle written yet
    }
    for (Vehicle v : vehicles.values()) {
      write(v);
    }
  }

  // ---- the vehicles' objects ----

  private void write(Vehicle v) {
    if (v.writing) {
      v.dirty = true;
      return;
    }
    LinkConfig l = Objects.requireNonNull(link);
    UUID s = Objects.requireNonNull(session);
    v.writing = true;
    v.dirty = false;
    v.lastSaved = v.saved();
    MapObject stored = v.stored;
    String dataSource = stored != null ? stored.content().dataSource() : l.name(); // a renamed link's vehicles keep theirs (model rule 14)
    Extensions extensions = stored != null ? stored.content().extensions() : Extensions.empty(); // other namespaces untouched
    Modifiers modifiers = Modifiers.builder().direction(v.heading >= 360 ? 0 : v.heading).speed(halted ? 0 : v.groundSpeed).build();
    TimeAttributes time = new TimeAttributes(clock.instant(), null, null); // when the vehicle was where it is written (STPA-6)
    MapObjectContent content = new MapObjectContent(MapObjectContent.SYMBOL, DATA_TYPE, dataSource, time, Objects.requireNonNull(layerId),
        new Geometry.Point(Position.of(v.longitude, v.latitude, v.height)), new Symbol(SymbolStandard.APP_6D, v.config.sidc(), modifiers), null,
        new ObjectProperties(v.config.name(), null), v.config.label(), extensions).withFieldSet(FIELD_SET);
    List<FieldValue> fields = List.of(new FieldValue(PLUGIN, FIELD, JsonString.of(Vehicle.fieldValue(l.id(), v.config.systemId()))));
    Change change = stored == null ? Change.createObject(v.objectId, content).withFields(fields) : Change.updateObject(stored, content).withFields(fields);
    String item = v.config.id();
    context.store().submit(change, STORE_TIMEOUT, self(), o -> new LinkMsg.VehicleWritten(s, item, o));
  }

  private void vehicleWritten(String item, ChangeOutcome outcome) {
    Vehicle v = vehicles.get(item);
    if (v == null) {
      if (!(outcome instanceof ChangeOutcome.Applied) && task != null) {
        task.count("writes refused", 1);
      }
      return;
    }
    v.writing = false;
    switch (outcome) {
      case ChangeOutcome.Applied a -> {
        if (a.event().state() instanceof MapObject o) {
          v.stored = o;
          v.version = o.version();
        }
        if (halted && v.dirty) {
          write(v); // nothing saves after a failure: the halted write that waited goes now
        }
      }
      case ChangeOutcome.Rejected r -> {
        v.dirty = true; // the next second's write sends the whole state again (function 16)
        if (r.rejection().code() == ChangeRejection.Code.ENTITY_NOT_FOUND) {
          v.stored = null; // deleted under it: made again
        }
        count("writes refused");
      }
      case ChangeOutcome.Unknown u -> {
        v.dirty = true;
        count("writes refused");
      }
    }
  }

  /** Once a second (function 16): a flying vehicle always, one on the ground when its object would change. */
  private void save() {
    for (Vehicle v : vehicles.values()) {
      if (!v.onGround() || v.dirty || !v.saved().equals(v.lastSaved)) {
        write(v);
      }
    }
  }

  // ---- flying ----

  /** One step of the flight model, by the time since the last one (at most a second). */
  private void step() {
    Instant now = clock.instant();
    Instant last = lastStep != null ? lastStep : now;
    lastStep = now;
    double dt = Math.min(1.0, Duration.between(last, now).toNanos() / 1e9);
    if (dt <= 0 || halted) {
      return;
    }
    double geoidHeight = Objects.requireNonNull(link).geoidHeight();
    for (Vehicle v : vehicles.values()) {
      boolean offered = offered(v);
      for (MavMessage out : Missions.retry(v, now)) {
        if (offered) {
          send(v, out, false);
        }
      }
      List<Integer> reached = Missions.run(v, dt, geoidHeight);
      Flight.step(v, dt);
      v.camera.step(dt);
      cameraItem(v, now);
      if (offered) {
        for (int seq : reached) {
          send(v, MavMessage.of(Messages.MISSION_ITEM_REACHED).set("seq", seq).build(), false);
        }
        missionCurrent(v, false);
      }
    }
  }

  /** {@code MISSION_CURRENT} at 1 Hz ({@code always}), and at once when the current item or the mission's state changed (function 15). */
  private void missionCurrent(Vehicle v, boolean always) {
    String now = v.mission.version() + "/" + v.current + "/" + Missions.state(v) + "/" + v.mode;
    if (always || !now.equals(v.missionShown)) {
      v.missionShown = now;
      send(v, Telemetry.missionCurrent(v), always);
    }
  }

  // ---- missions (the brief, functions 15 and 26) ----

  private void missionRead(String item, DocumentResult result) {
    Vehicle v = vehicles.get(item);
    if (v == null || !(result instanceof DocumentResult.Found found)) {
      return; // none kept: no mission
    }
    Mission mission = Mission.of(found.value());
    if (mission == null) {
      context.log().warn("mavlink: the mission of {} is not readable; it starts without one", v);
      return;
    }
    if (v.mission.version() == 0) {
      v.mission = mission;
    } else { // uploaded or cleared before the document came: that one stays, its version after the kept one's
      v.mission = new Mission(v.mission.items(), mission.version() + v.mission.version());
      saveMission(v);
    }
  }

  private void saveMission(Vehicle v) {
    String key = Mission.documentKey(v.config.id());
    if (key != null) {
      context.documents().put(key, v.mission.json(), self(), LinkMsg.DocumentWritten::new);
    }
  }

  /** {@code GET vehicles/{id}/mission}: the items' commands and positions, for the overlay (function 26). */
  private void missionGet(EndpointRequest request, String item) {
    Vehicle v = session != null ? vehicles.get(item) : null;
    if (v == null) {
      Replies.error(request, 409, "The vehicle's link is not running");
      return;
    }
    double geoidHeight = Objects.requireNonNull(link).geoidHeight();
    List<JsonValue> items = new ArrayList<>();
    for (int seq = 0; seq < v.mission.size(); seq++) {
      Mission.Item i = v.mission.get(seq);
      double height = i.positioned() ? i.height(v, geoidHeight) : Double.NaN;
      items.add(JsonObject.builder()
          .put("seq", JsonNumber.of(seq))
          .put("command", JsonNumber.of(i.command()))
          .put("position", i.hasPoint() ? JsonArray.of(JsonNumber.of(i.longitude()), JsonNumber.of(i.latitude())) : JsonNull.INSTANCE)
          .put("height", Double.isFinite(height) ? JsonNumber.of(Math.round(height * 10) / 10.0) : JsonNull.INSTANCE)
          .build());
    }
    Replies.json(request, 200, JsonObject.builder()
        .put("vehicle", JsonString.of(item))
        .put("version", JsonNumber.of(v.mission.version()))
        .put("current", v.mission.isEmpty() ? JsonNull.INSTANCE : JsonNumber.of(v.current))
        .put("items", new JsonArray(items))
        .build());
  }

  // ---- the camera (the brief, functions 17 and 18) ----

  static boolean fieldsOfViewOk(VehicleConfig v) {
    return v.narrowestFieldOfView() <= v.widestFieldOfView();
  }

  /** Whether the controller can point the vehicle's camera: it has one, its fields of view are sound, and the channel is there. */
  private void cameraUp(Vehicle v) {
    v.cameraUp = cameraChannel != null && v.config.camera() && fieldsOfViewOk(v.config);
  }

  /**
   * Sends the camera's whole commanded state to {@code uav-simulation}: when it changed, at most 10
   * times a second, and once a second otherwise, while the vehicle is handed over or holds a
   * commanded state. A refusal is counted, never fatal.
   */
  private void cameraItem(Vehicle v, Instant now) {
    ChannelId channel = cameraChannel;
    Camera c = v.camera;
    if (channel == null || !v.cameraUp || !(v.handedOver || c.commanded)) {
      return;
    }
    Instant last = c.lastItem;
    boolean due = last == null || (c.changed && !now.isBefore(last.plus(ITEM_MIN))) || !now.isBefore(last.plus(SLOW));
    if (!due) {
      return;
    }
    c.lastItem = now;
    c.changed = false;
    try {
      SendResult r = context.channels().send(channel, new DeclaredItem(Camera.KIND, v.objectId, v.config.label(), c.payload(v.config, now)));
      count(r == SendResult.ACCEPTED ? "camera: items sent" : "camera: items refused");
    } catch (IllegalArgumentException e) {
      count("camera: items refused");
    }
  }

  /**
   * The vehicles' video announcements to {@code fmv} (the brief, section 10): each vehicle of the
   * enabled link whose camera is on and whose {@code videoUri} is a port here is announced to every
   * channel that takes the kind, at once when that is new or changed, and again with {@code repeat}
   * (every 5 s, M16); a vehicle that no longer is gets one withdrawal. Without such a channel nothing
   * is sent, and nothing is remembered as announced. A refused item is counted, never fatal.
   */
  private void video(boolean repeat) {
    LinkConfig l = link;
    Map<String, Video.Announced> want = new LinkedHashMap<>();
    if (l != null && l.enabled()) {
      for (VehicleConfig v : l.vehicles()) {
        UUID id = Video.idOf(v);
        if (id != null && Video.of(v) instanceof Video.Port p) {
          want.put(v.id(), new Video.Announced(id, v.name(), p.port(), v.label()));
        }
      }
    }
    for (var it = announced.entrySet().iterator(); it.hasNext(); ) {
      var e = it.next();
      if (!want.containsKey(e.getKey())) {
        sendVideo(Video.item(e.getValue(), false));
        it.remove();
      }
    }
    if (!videoChannels.isEmpty()) {
      want.forEach((id, a) -> {
        if (repeat || !a.equals(announced.get(id))) {
          sendVideo(Video.item(a, true));
          announced.put(id, a);
        }
      });
    }
    videoDetails();
  }

  private void sendVideo(DeclaredItem item) {
    for (ChannelId channel : videoChannels) {
      try {
        context.channels().send(channel, item);
      } catch (IllegalArgumentException e) {
        count("video announcement refused");
      }
    }
  }

  /** Each vehicle's detail in the link's task (function 33). */
  private void videoDetails() {
    LinkConfig l = link;
    ConnectionRef<LinkInbox> t = task;
    if (l == null || t == null) {
      return;
    }
    for (VehicleConfig v : l.vehicles()) {
      Video.Target target = Video.idOf(v) == null ? new Video.NotAnnounced("the vehicle's id is not a UUID") : Video.of(v);
      t.detail("video " + v.name(), Video.detail(target, !videoChannels.isEmpty()));
    }
  }

  /** Hands a vehicle over to the link's controller, or takes it back (the brief, function 22). */
  private void handOver(EndpointRequest request, String item, boolean give) {
    Vehicle v = session != null ? vehicles.get(item) : null;
    if (v == null) {
      Replies.error(request, 409, "The vehicle's link is not running");
      return;
    }
    if (!give && v.handedOver) {
      if (v.onGround()) {
        v.takenBackOnGround(); // it leaves its mission: a later arm starts nothing (STPA-9)
      } else {
        v.holdHere(); // taken back: it holds where it is
      }
      v.resume = null;
    }
    v.handedOver = give;
    Replies.json(request, 200, JsonObject.builder().put("vehicle", JsonString.of(item)).put("handedOver", JsonBoolean.of(give)).build());
  }

  private void count(String counter) {
    if (task != null) {
      task.count(counter, 1);
    }
  }

  // ---- telemetry ----

  private void tick(boolean fast) {
    if (task == null) {
      return;
    }
    LinkConfig l = Objects.requireNonNull(link);
    Instant now = clock.instant();
    long bootMs = Duration.between(boot, now).toMillis() & 0xFFFF_FFFFL;
    long micros = now.getEpochSecond() * 1_000_000L + now.getNano() / 1_000;
    for (Vehicle v : vehicles.values()) {
      if (!offered(v)) {
        continue; // above the link's highest classification: it sends nothing (function 23)
      }
      if (fast) {
        send(v, Telemetry.gpsRawInt(v, l.geoidHeight(), micros), true);
        send(v, Telemetry.attitude(v, bootMs), true);
        send(v, Telemetry.globalPositionInt(v, l.geoidHeight(), bootMs), true);
        send(v, Telemetry.vfrHud(v, l.geoidHeight()), true);
        if (v.cameraUp) {
          send(v, Mav.COMP_GIMBAL, Telemetry.gimbalDeviceAttitudeStatus(v, bootMs), true);
        }
      } else {
        send(v, Telemetry.heartbeat(v), true);
        send(v, Telemetry.sysStatus(), true);
        send(v, Telemetry.homePosition(v.config, l.geoidHeight(), micros), true);
        send(v, Telemetry.extendedSysState(v), true);
        missionCurrent(v, true);
        if (v.cameraUp) {
          send(v, Mav.COMP_CAMERA, Telemetry.componentHeartbeat(Mav.TYPE_CAMERA), true);
          send(v, Mav.COMP_GIMBAL, Telemetry.componentHeartbeat(Mav.TYPE_GIMBAL), true);
          send(v, Telemetry.gimbalManagerStatus(v, bootMs), true);
        }
      }
    }
    if (!fast) {
      save();
      view();
      boolean heard = heard();
      if (heard != wasHeard && up) {
        report(heard ? "Controller heard" : "Waiting for the controller", false);
      }
      wasHeard = heard;
    }
  }

  /** Tells the manager what {@code GET vehicles} says of this link (the brief, section 6). */
  private void view() {
    LinkConfig l = link;
    if (l == null) {
      return;
    }
    List<LinkView.VehicleView> list = new ArrayList<>();
    vehicles.forEach((item, v) -> list.add(LinkView.VehicleView.of(item, v)));
    manager.send(new LinksMsg.View(slot, l.id(), new LinkView(heard(), !l.signingKey().isEmpty(), list)));
  }

  private boolean heard() {
    return heardAt != null && Duration.between(heardAt, clock.instant()).compareTo(HEARD) <= 0;
  }

  /** Posts one message from the vehicle's autopilot. */
  private void send(Vehicle v, MavMessage message, boolean telemetry) {
    send(v, Mav.COMP_AUTOPILOT, message, telemetry);
  }

  /** Posts one message from one of the vehicle's components; telemetry is keyed so a slow socket keeps only the newest. */
  private void send(Vehicle v, int component, MavMessage message, boolean telemetry) {
    if (task == null) {
      return;
    }
    String key = telemetry ? v.config.systemId() + "/" + component + "/" + message.id() : "a" + (++answers);
    task.post(new LinkInbox.Send(v.config.systemId(), component, message, key));
  }

  // ---- the controller's messages ----

  private void received(int system, int component, MavMessage m) {
    if (m.id() == Messages.HEARTBEAT.id()) {
      if (m.integer("type") == Mav.TYPE_GCS) {
        heardAt = clock.instant();
        if (!wasHeard && up) {
          wasHeard = true;
          report("Controller heard", false);
        }
      }
      return;
    }
    if (!m.def().hasField("target_system")) {
      return; // nothing else without a target is for a vehicle
    }
    Vehicle v = bySystem((int) m.integer("target_system"));
    if (v == null) {
      count("dropped: not for a vehicle");
      return;
    }
    if (!offered(v)) {
      count("dropped: above classification"); // no answer: the controller learns nothing of it (function 23)
      return;
    }
    Instant now = clock.instant();
    long bootMs = Duration.between(boot, now).toMillis() & 0xFFFF_FFFFL;
    long micros = now.getEpochSecond() * 1_000_000L + now.getNano() / 1_000;
    long version = v.mission.version();
    Commands.Reply reply = Commands.answer(v, system, component, m, Objects.requireNonNull(link).geoidHeight(), micros, bootMs);
    if (v.mission.version() != version) {
      saveMission(v); // uploaded or cleared: kept across a restart (function 15)
    }
    for (MavMessage out : reply.messages()) {
      int from = out.id() == Messages.COMMAND_ACK.id() ? reply.component() : Telemetry.componentOf(out.id(), reply.component());
      send(v, from, out, false);
    }
    if (reply.counter() != null) {
      count(reply.counter());
    }
  }

  /** Whether the vehicle's label is within the link's highest classification (the brief, function 23). */
  private boolean offered(Vehicle v) {
    return context.classifications().within(v.config.label(), Objects.requireNonNull(link).highest());
  }

  /** The link names a key the server has none of: no socket, its state names the setting (function 21; owner APC). */
  private void keyNotUsable() {
    if (task != null) {
      task.stop();
      task = null;
    }
    LinkConfig l = Objects.requireNonNull(link);
    manager.send(new LinksMsg.View(slot, l.id(), null));
    context.log().warn("mavlink: link {} names the signing key {}, which the credentials folder does not hold as 64 hex digits;"
        + " the link does not start", l.name(), l.signingKey()); // the key's name, never the key
    report("Signing key not usable (signingKey)", true);
  }

  private @Nullable Vehicle bySystem(int systemId) {
    for (Vehicle v : vehicles.values()) {
      if (v.config.systemId() == systemId) {
        return v;
      }
    }
    return null;
  }

  // ---- the status ----

  private void report(String text, boolean bad) {
    List<String> problems = new ArrayList<>();
    if (classificationProblem != null) {
      problems.add(classificationProblem);
    }
    if (cameraProblem != null) {
      problems.add(cameraProblem);
    }
    boolean running = text.equals("Controller heard") || text.equals("Waiting for the controller");
    state = running && !problems.isEmpty() ? text + "; " + String.join("; ", problems) : text;
    degraded = bad || running && !problems.isEmpty();
    LinkConfig l = link;
    if (l != null) {
      manager.send(new LinksMsg.State(slot, l.id(), l.name(), state, degraded));
    }
  }

  private WorkerRef<LinkMsg> self() {
    return Objects.requireNonNull(self);
  }

  private static @Nullable UUID uuid(@Nullable JsonValue value) {
    if (value instanceof JsonString s) {
      try {
        return UUID.fromString(s.value());
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
    return null;
  }
}
