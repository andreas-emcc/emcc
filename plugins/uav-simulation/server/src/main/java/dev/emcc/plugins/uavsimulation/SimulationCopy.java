package dev.emcc.plugins.uavsimulation;

import dev.emcc.plugins.uavsimulation.pose.Platform;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.Operation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What the worker keeps of the Simulation workspace (brief function 3; owner Q3 A): its layers, and a
 * small {@link Platform} record for each {@code core.symbol} in them that it follows, read when its
 * update reached the worker. Everything else is dropped at once. After the simulator's {@code
 * Picture}: a snapshot replaces everything, changes apply in sequence order, and changes that come
 * before the first snapshot or query answer wait for it.
 *
 * <p>From M10's V6 (brief function 20) the worker follows only its cameras' platforms and targets, by
 * id: each new subscription's snapshot replaces the copy ({@link #expectSnapshot}), a query's answer
 * adds the objects it checked ({@link #add}), and the worker drops what no camera takes ({@link #retain}).
 */
final class SimulationCopy {

  /** The simulator's workspace (ADR-0039). */
  static final String WORKSPACE = "simulator.simulation";

  /** Changes kept before the first snapshot; more means one is coming anyway (the store's MAX_PENDING_UPDATES). */
  static final int MAX_WAITING = 10_000;

  private record Entry(UUID layer, long version, Platform platform) {}

  private final Set<UUID> layers = new HashSet<>();
  private final Map<UUID, Entry> symbols = new HashMap<>();
  private final List<ChangeEvent> waiting = new ArrayList<>();
  private long sequenceNo = -1;
  private boolean loaded;
  /** The next snapshot is a new subscription's first, which is not counted. */
  private boolean firstPending = true;
  private int newSnapshots;

  boolean loaded() {
    return loaded;
  }

  /** Snapshots after a subscription's first one: each means the subscription fell behind or the store restarted. */
  int newSnapshots() {
    return newSnapshots;
  }

  /** A new subscription begins: its first snapshot replaces the copy and is not counted as a new one. */
  void expectSnapshot() {
    firstPending = true;
  }

  /** Nothing to follow (no camera has a platform or a target): the copy is empty, and loaded. */
  void clear() {
    symbols.clear();
    waiting.clear();
    loaded = true;
    firstPending = true;
  }

  /**
   * Adds a query's objects (the ones it checked) to what is held, with its layers; a symbol held at a
   * newer version is kept. The sequence number stays the subscription's, so none of its changes is skipped.
   */
  void add(List<MapObject> objects, List<Layer> allLayers, Instant now) {
    layers.clear();
    for (Layer layer : allLayers) {
      if (WORKSPACE.equals(layer.content().workspace())) {
        layers.add(layer.id());
      }
    }
    for (MapObject object : objects) {
      Entry held = symbols.get(object.id());
      if (held == null || object.version() >= held.version) {
        keep(object, now, held);
      }
    }
  }

  /** Drops every symbol but those of {@code ids}: an object checked by a query that no camera took. */
  void retain(Set<UUID> ids) {
    symbols.keySet().retainAll(ids);
  }

  /**
   * Replaces everything with a snapshot or a query's answer, read at {@code now}. A symbol held before
   * and not moved since keeps its last move's time and its climb rate: another camera's
   * change makes a new subscription, and must not make this one's picture hop.
   */
  void replace(List<MapObject> objects, List<Layer> allLayers, long sequence, Instant now) {
    Map<UUID, Entry> before = Map.copyOf(symbols);
    layers.clear();
    symbols.clear();
    for (Layer layer : allLayers) {
      if (WORKSPACE.equals(layer.content().workspace())) {
        layers.add(layer.id());
      }
    }
    for (MapObject object : objects) {
      keep(object, now, before.get(object.id()));
    }
    sequenceNo = sequence;
    if (firstPending) {
      firstPending = false;
    } else {
      newSnapshots++;
    }
    if (!loaded) {
      loaded = true;
      List<ChangeEvent> after = List.copyOf(waiting);
      waiting.clear();
      after.forEach(e -> apply(e, now));
    }
    waiting.clear();
  }

  /** Changes from the subscription, read at {@code now}. Returns false when too many wait for the first snapshot. */
  boolean changes(List<ChangeEvent> events, Instant now) {
    if (!loaded) {
      waiting.addAll(events);
      if (waiting.size() > MAX_WAITING) {
        waiting.clear();
        return false;
      }
      return true;
    }
    events.forEach(e -> apply(e, now));
    return true;
  }

  /** The symbol's platform record, or {@code null} when it is not a {@code core.symbol} in a Simulation layer. */
  @Nullable Platform platform(UUID id) {
    Entry e = symbols.get(id);
    return e != null && layers.contains(e.layer) ? e.platform : null;
  }

  /**
   * The one symbol in a Simulation layer named {@code name}, or {@code null} when none or more than one
   * has it: the import's search by name (M10's V5, brief function 19; Q12 A).
   */
  @Nullable UUID onlyNamed(String name) {
    UUID found = null;
    for (Map.Entry<UUID, Entry> e : symbols.entrySet()) {
      if (layers.contains(e.getValue().layer) && name.equals(e.getValue().platform.name())) {
        if (found != null) {
          return null;
        }
        found = e.getKey();
      }
    }
    return found;
  }

  /** How many symbols it holds (for tests and the status). */
  int size() {
    return symbols.size();
  }

  private void apply(ChangeEvent event, Instant now) {
    if (event.sequenceNo() <= sequenceNo) {
      return;
    }
    sequenceNo = event.sequenceNo();
    if (event.entityType() == EntityType.LAYER) {
      if (event.operation() == Operation.DELETE || !(event.state() instanceof Layer layer) || !WORKSPACE.equals(layer.content().workspace())) {
        layers.remove(event.entityId());
      } else {
        layers.add(layer.id());
      }
      return;
    }
    if (event.operation() == Operation.DELETE || !(event.state() instanceof MapObject object)) {
      symbols.remove(event.entityId());
      return;
    }
    Entry held = symbols.get(object.id());
    if (held == null || object.version() >= held.version) {
      symbols.remove(object.id());
      keep(object, now, held);
    }
  }

  /**
   * Keeps a symbol in a Simulation layer. An update that leaves the position, direction and speed as
   * they were (a new name or label) keeps the time of the last move, so the extrapolation does not
   * start again from an old position. Another update takes its climb rate from the one held.
   */
  private void keep(MapObject object, Instant now, @Nullable Entry held) {
    if (!layers.contains(object.content().layerId())) {
      return;
    }
    Platform p = Platform.of(object.content(), now);
    if (p == null) {
      return;
    }
    if (held != null) {
      p = new Platform(p.fix().after(held.platform.fix()), p.name(), p.label());
    }
    symbols.put(object.id(), new Entry(object.content().layerId(), object.version(), p));
  }
}
