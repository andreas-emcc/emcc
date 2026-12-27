package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.link.LinkConfig;
import dev.emcc.plugins.mavlink.link.LinkMsg;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.PluginStatus;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelList;
import dev.emcc.sdk.document.DocumentResult;
import dev.emcc.sdk.http.EndpointRequest;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.store.Change;
import dev.emcc.sdk.store.ChangeOutcome;
import dev.emcc.sdk.store.ObjectQuery;
import dev.emcc.sdk.store.QueryResult;
import dev.emcc.sdk.worker.Handler;
import dev.emcc.sdk.worker.WorkerContext;
import dev.emcc.sdk.worker.WorkerRef;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The links' manager: reads the {@code links} setting, gives each link one of the link workers,
 * removes the layer, vehicles and document of a link that is gone from the settings (M15), and
 * writes the plugin's status, {@code <name>: <state>} per link (the brief, function 28).
 *
 * <p>Its document {@code links} lists the links that have a document, so a link removed while the
 * plugin was stopped is removed at the next start.
 */
public final class LinksWorker implements Handler<LinksMsg> {

  static final String INDEX = "links";
  /** Simulation's view permission: the vehicles are Simulation's data, so the endpoints check it too (the brief, section 5). */
  static final String SIMULATION_VIEW = "plugin.simulator.view";

  private final PluginContext context;
  private List<WorkerRef<LinkMsg>> slots = List.of();
  /** The link in each slot, by its id, or null. */
  private final @Nullable String[] assigned;
  private final Map<String, LinksMsg.State> states = new LinkedHashMap<>();
  /** Each running link's last view, by its id. */
  private final Map<String, LinkView> views = new HashMap<>();
  private final List<String> problems = new ArrayList<>();
  /** The links in the settings, in their order. */
  private final Map<String, LinkConfig> wanted = new LinkedHashMap<>();
  /** The links that have a document. */
  private final Set<String> indexed = new LinkedHashSet<>();
  private boolean indexRead;
  private @Nullable JsonObject pending;
  /** Removals in progress: the objects still to delete, then the layer. */
  private final Map<String, Removal> removals = new HashMap<>();
  /** The layer of each removal whose objects are being looked up. */
  private final Map<String, UUID> pendingLayer = new HashMap<>();
  private @Nullable WorkerRef<LinksMsg> self;
  /** The camera-control channel the link workers were last told of. */
  private @Nullable ChannelId cameraChannel;
  /** The channels that take {@code fmv.vehicle-video} (function 32). */
  private List<ChannelId> videoChannels = List.of();

  private static final class Removal {
    @Nullable Layer layer;
    int objectsLeft;
  }

  public LinksWorker(PluginContext context) {
    this.context = context;
    this.assigned = new String[LinkConfig.MAX_LINKS];
  }

  @Override
  public void handle(LinksMsg message, WorkerContext<LinksMsg> ctx) {
    boolean first = self == null;
    self = ctx.self();
    if (first) {
      context.documents().get(INDEX, self, LinksMsg.Index::new);
    }
    switch (message) {
      case LinksMsg.Slots m -> slots = m.workers();
      case LinksMsg.Channels m -> channels(m.list());
      case LinksMsg.SettingsChanged m -> {
        if (indexRead) {
          apply(m.settings());
        } else {
          pending = m.settings(); // after the index: the removed links' ids come from it
        }
      }
      case LinksMsg.Index m -> index(m.result());
      case LinksMsg.State m -> {
        if (m.linkId().equals(assigned[m.slot()])) {
          states.put(m.linkId(), m);
        }
      }
      case LinksMsg.RemovedDocument m -> removedDocument(m.linkId(), m.result());
      case LinksMsg.RemovedFound m -> removedFound(m.linkId(), m.result());
      case LinksMsg.RemovedDeleted m -> removedDeleted(m.linkId(), m.layer(), m.outcome());
      case LinksMsg.DocumentDeleted m -> { }
      case LinksMsg.HandOver m -> {
        route(m.request(), item -> new LinkMsg.HandOver(m.request(), item, m.give()));
        return;
      }
      case LinksMsg.Mission m -> {
        route(m.request(), item -> new LinkMsg.MissionGet(m.request(), item));
        return;
      }
      case LinksMsg.View m -> {
        if (m.linkId().equals(assigned[m.slot()]) && m.view() != null) {
          views.put(m.linkId(), m.view());
        } else {
          views.remove(m.linkId());
        }
        return; // nothing for the status
      }
      case LinksMsg.Vehicles m -> {
        vehicles(m.request());
        return;
      }
    }
    status();
  }

  /** Tells the link workers of the channel that takes {@code uav-simulation.camera-control}, when it changed (function 17). */
  private void channels(ChannelList list) {
    ChannelId found = null;
    for (ChannelInfo info : list.channels()) {
      if (info.takesDeclared(Camera.KIND)) {
        found = info.id();
        break;
      }
    }
    List<ChannelId> video = new ArrayList<>();
    for (ChannelInfo info : list.channels()) {
      if (info.takesDeclared(Video.KIND)) {
        video.add(info.id()); // fmv's, for the vehicles' video announcements (function 32)
      }
    }
    if (!video.equals(videoChannels)) {
      videoChannels = List.copyOf(video);
      for (WorkerRef<LinkMsg> slot : slots) {
        slot.send(new LinkMsg.VideoChannels(videoChannels));
      }
    }
    if (Objects.equals(found, cameraChannel)) {
      return;
    }
    cameraChannel = found;
    for (WorkerRef<LinkMsg> slot : slots) {
      slot.send(new LinkMsg.CameraChannel(found));
    }
  }

  private void index(DocumentResult result) {
    if (indexRead) {
      return; // the answer to a write
    }
    indexRead = true;
    if (result instanceof DocumentResult.Found f && f.value().get("ids") instanceof JsonArray ids) {
      for (JsonValue v : ids.values()) {
        if (v instanceof JsonString s) {
          indexed.add(s.value());
        }
      }
    }
    if (pending != null) {
      JsonObject settings = pending;
      pending = null;
      apply(settings);
    }
  }

  private void apply(JsonObject settings) {
    problems.clear();
    wanted.clear();
    Set<String> names = new HashSet<>();
    if (settings.get("links") instanceof JsonArray links) {
      for (JsonValue item : links.values()) {
        try {
          LinkConfig link = LinkConfig.from(item instanceof JsonObject o ? o : JsonObject.empty(), context.defaultLabel());
          if (!names.add(link.name())) {
            problems.add("link " + link.name() + " is named twice");
          } else if (wanted.size() >= LinkConfig.MAX_LINKS) {
            problems.add("more than " + LinkConfig.MAX_LINKS + " links: " + link.name() + " does not run");
          } else {
            wanted.put(link.id(), link);
          }
        } catch (IllegalArgumentException e) {
          problems.add(e.getMessage());
        }
      }
    }
    // Links that are gone: free their slots and remove what they made.
    for (int i = 0; i < assigned.length; i++) {
      String id = assigned[i];
      if (id != null && !wanted.containsKey(id)) {
        slots.get(i).send(new LinkMsg.Assign(null));
        assigned[i] = null;
        states.remove(id);
      }
    }
    for (String id : List.copyOf(indexed)) {
      if (!wanted.containsKey(id)) {
        remove(id);
      }
    }
    // Links that stay or are new: one slot each.
    for (LinkConfig link : wanted.values()) {
      int slot = slotOf(link.id());
      if (slot < 0) {
        slot = slotOf(null);
        assigned[slot] = link.id(); // there are as many slots as links may be
      }
      slots.get(slot).send(new LinkMsg.Assign(link));
      if (indexed.add(link.id())) {
        writeIndex();
      }
    }
  }

  private int slotOf(@Nullable String id) {
    for (int i = 0; i < assigned.length; i++) {
      if (Objects.equals(assigned[i], id)) {
        return i;
      }
    }
    return -1;
  }

  // ---- a removed link (M15): its vehicles, its layer, its document ----

  private void remove(String id) {
    if (removals.containsKey(id)) {
      return;
    }
    removals.put(id, new Removal());
    context.documents().get(LinkWorker.documentKey(id), self(), r -> new LinksMsg.RemovedDocument(id, r));
  }

  private void removedDocument(String id, DocumentResult result) {
    UUID layer = null;
    if (result instanceof DocumentResult.Found f && f.value().get("vehicles") instanceof JsonObject vehicles) {
      for (String item : vehicles.members().keySet()) {
        String key = Mission.documentKey(item);
        if (key != null) {
          context.documents().delete(key, self(), LinksMsg.DocumentDeleted::new); // its vehicles' missions go with it
        }
      }
    }
    if (result instanceof DocumentResult.Found f && f.value().get("layer") instanceof JsonString s) {
      try {
        layer = UUID.fromString(s.value());
      } catch (IllegalArgumentException e) {
        layer = null;
      }
    }
    if (layer == null) {
      finishRemoval(id);
      return;
    }
    context.store().query(ObjectQuery.all().inLayer(layer).limit(ObjectQuery.MAX_LIMIT), LinkWorker.STORE_TIMEOUT, self(),
        r -> new LinksMsg.RemovedFound(id, r));
    pendingLayer.put(id, layer);
  }

  private void removedFound(String id, QueryResult result) {
    Removal r = removals.get(id);
    UUID layerId = pendingLayer.remove(id);
    if (r == null || layerId == null || !(result instanceof QueryResult.Found found)) {
      removals.remove(id); // tried again at the next settings change or start
      return;
    }
    r.layer = found.layers().stream().filter(l -> l.id().equals(layerId)).findFirst().orElse(null);
    List<MapObject> objects = found.objects();
    r.objectsLeft = objects.size();
    for (MapObject o : objects) {
      context.store().submit(Change.deleteObject(o), LinkWorker.STORE_TIMEOUT, self(), c -> new LinksMsg.RemovedDeleted(id, false, c));
    }
    if (objects.isEmpty()) {
      deleteLayer(id, r);
    }
  }

  private void removedDeleted(String id, boolean layer, ChangeOutcome outcome) {
    Removal r = removals.get(id);
    if (r == null) {
      return;
    }
    if (layer) {
      finishRemoval(id); // removed, or refused: the document goes either way, so nothing tries forever
      return;
    }
    if (--r.objectsLeft == 0) {
      deleteLayer(id, r);
    }
  }

  private void deleteLayer(String id, Removal r) {
    if (r.layer == null) {
      finishRemoval(id);
      return;
    }
    context.store().submit(Change.deleteLayer(r.layer), LinkWorker.STORE_TIMEOUT, self(), c -> new LinksMsg.RemovedDeleted(id, true, c));
  }

  private void finishRemoval(String id) {
    removals.remove(id);
    context.documents().delete(LinkWorker.documentKey(id), self(), LinksMsg.DocumentDeleted::new);
    if (indexed.remove(id)) {
      writeIndex();
    }
  }

  private void writeIndex() {
    List<JsonValue> ids = indexed.stream().map(s -> (JsonValue) JsonString.of(s)).toList();
    context.documents().put(INDEX, JsonObject.builder().put("ids", new JsonArray(ids)).build(), self(), LinksMsg.Index::new);
  }

  // ---- one vehicle's endpoints: handing it over (function 22), its mission (function 26) ----

  /** Finds the vehicle's link and lets its worker answer. */
  private void route(EndpointRequest request, java.util.function.Function<String, LinkMsg> toWorker) {
    if (!request.user().has(SIMULATION_VIEW)) {
      Replies.error(request, 403, "You may not see the Simulation workspace");
      return;
    }
    String item = request.pathParameter("id");
    for (LinkConfig link : wanted.values()) {
      if (link.vehicles().stream().anyMatch(v -> v.id().equals(item))) {
        int slot = slotOf(link.id());
        if (slot >= 0 && link.enabled()) {
          slots.get(slot).send(toWorker.apply(item));
        } else {
          Replies.error(request, 409, "The vehicle's link is not running");
        }
        return;
      }
    }
    Replies.error(request, 404, "No such vehicle");
  }

  /**
   * {@code GET vehicles} (the brief, section 6): per link its state, whether the controller is heard
   * and whether it signs; per vehicle what the Vehicles panel shows, its mission's count, current item and version.
   */
  private void vehicles(EndpointRequest request) {
    if (!request.user().has(SIMULATION_VIEW)) {
      Replies.error(request, 403, "You may not see the Simulation workspace");
      return;
    }
    List<JsonValue> links = new ArrayList<>();
    for (LinkConfig link : wanted.values()) {
      LinksMsg.State s = states.get(link.id());
      LinkView view = link.enabled() ? views.get(link.id()) : null;
      List<JsonValue> list = new ArrayList<>();
      if (view != null) {
        for (LinkView.VehicleView v : view.vehicles()) {
          list.add(JsonObject.builder()
              .put("id", JsonString.of(v.item()))
              .put("object", JsonString.of(v.object().toString()))
              .put("name", JsonString.of(v.name()))
              .put("systemId", JsonNumber.of(v.systemId()))
              .put("kind", JsonString.of(v.kind()))
              .put("handedOver", JsonBoolean.of(v.handedOver()))
              .put("armed", JsonBoolean.of(v.armed()))
              .put("mode", JsonString.of(v.mode()))
              .put("onGround", JsonBoolean.of(v.onGround()))
              .put("altitude", JsonNumber.of(Math.round(v.altitude() * 10) / 10.0))
              .put("speed", JsonNumber.of(Math.round(v.speed() * 10) / 10.0))
              .put("mission", JsonObject.builder().put("count", JsonNumber.of(v.missionCount()))
                  .put("current", v.missionCurrent() < 0 ? JsonNull.INSTANCE : JsonNumber.of(v.missionCurrent()))
                  .put("version", JsonNumber.of(v.missionVersion())).build())
              .build());
        }
      }
      links.add(JsonObject.builder()
          .put("id", JsonString.of(link.id()))
          .put("name", JsonString.of(link.name()))
          .put("state", JsonString.of(s != null ? s.state() : (link.enabled() ? "Starting" : "Disabled")))
          .put("degraded", JsonBoolean.of(s != null && s.degraded()))
          .put("heard", JsonBoolean.of(view != null && view.heard()))
          .put("signed", JsonBoolean.of(!link.signingKey().isEmpty()))
          .put("vehicles", JsonArray.of(list.toArray(JsonValue[]::new)))
          .build());
    }
    Replies.json(request, 200, JsonObject.builder().put("links", JsonArray.of(links.toArray(JsonValue[]::new))).build());
  }

  // ---- the status ----

  private void status() {
    List<String> parts = new ArrayList<>(problems);
    boolean degraded = !problems.isEmpty();
    for (LinkConfig link : wanted.values()) {
      LinksMsg.State s = states.get(link.id());
      String state = s != null ? s.state() : (link.enabled() ? "Starting" : "Disabled");
      degraded |= s != null && s.degraded();
      parts.add(link.name() + ": " + state);
    }
    String detail = parts.isEmpty() ? "No links" : String.join("; ", parts);
    if (detail.length() > PluginStatus.MAX_DETAIL) {
      detail = detail.substring(0, PluginStatus.MAX_DETAIL - 3) + "...";
    }
    context.status().set(degraded ? PluginState.DEGRADED : PluginState.OK, detail);
  }

  private WorkerRef<LinksMsg> self() {
    return Objects.requireNonNull(self);
  }
}
