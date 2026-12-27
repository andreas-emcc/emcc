package dev.emcc.plugins.uavsimulation;

import dev.emcc.plugins.uavsimulation.pose.Fix;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Modifiers;
import dev.emcc.sdk.model.Operation;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The tracks' record (brief function 21; CR-0059 part 3): while a camera with the 3D models checkbox on
 * runs, the worker subscribes to all of Simulation and keeps here a small {@link Track} for each {@code
 * core.symbol} in a Simulation layer whose symbol has a model ({@code context.models().forSymbol}).
 * Every other object is dropped at once. A snapshot replaces the record; changes apply in sequence
 * order; a delete takes a track out, and an update replaces it, or takes it out when it no longer has
 * a model or is no longer a symbol. Changes before the first snapshot are ignored: the snapshot comes first.
 *
 * <p>A track that {@code fmv}'s schema would refuse is not kept either, since ECore refuses a whole
 * pose with one bad member: an SIDC that is not 20 or 30 digits, or an air track's height outside −1 000
 * to 20 000 m, or a label's policy name longer than 64 characters (its classification is 1 to 64 by
 * the data model already).
 */
final class TrackRecord {

  /** The models drawn as air tracks when the track has an altitude (CR-0059 part 3 point 2); the others are ground tracks. */
  static final Set<String> AIR_MODELS = Set.of("helicopter", "fighter");

  /** {@code fmv}'s longest label policy name, {@code objects[].label.policy}. */
  static final int MAX_POLICY = 64;

  /** {@code fmv}'s SIDC pattern for {@code objects[].symbol.sidc}. */
  private static final Pattern SIDC = Pattern.compile("[0-9]{20}([0-9]{10})?");

  /**
   * One track, as the pose needs it.
   *
   * @param id the object's id
   * @param layer its layer, which must be in Simulation when it is used
   * @param version the object's version
   * @param standard {@code APP-6D} or {@code APP-6E}
   * @param sidc the SIDC, as stored
   * @param fix its position, {@code direction} and {@code speed}, and the update's time on ECore's clock
   * @param policy its label's policy name
   * @param classification its label's classification
   * @param model its model's id
   * @param length its model's length, metres
   * @param air an air track: a helicopter or fighter with an altitude, sent with its height
   */
  record Track(UUID id, UUID layer, long version, String standard, String sidc, Fix fix, String policy, String classification, String model,
      double length, boolean air) {}

  private final ModelLibrary models;
  private final Set<UUID> layers = new HashSet<>();
  private final Map<UUID, Track> tracks = new HashMap<>();
  private long sequenceNo = -1;
  private boolean loaded;

  TrackRecord(ModelLibrary models) {
    this.models = models;
  }

  boolean loaded() {
    return loaded;
  }

  /** The tracks in a Simulation layer. */
  List<Track> tracks() {
    var list = new ArrayList<Track>(tracks.size());
    for (Track t : tracks.values()) {
      if (layers.contains(t.layer())) {
        list.add(t);
      }
    }
    return list;
  }

  /** The track, or {@code null} when it is not held or not in a Simulation layer. */
  @Nullable Track track(UUID id) {
    Track t = tracks.get(id);
    return t != null && layers.contains(t.layer()) ? t : null;
  }

  /** How many tracks are held in Simulation's layers (the status). */
  int size() {
    int n = 0;
    for (Track t : tracks.values()) {
      if (layers.contains(t.layer())) {
        n++;
      }
    }
    return n;
  }

  /** A snapshot, read at {@code now}: it replaces everything. A track not moved since keeps its last move's time and climb rate. */
  void replace(List<MapObject> objects, List<Layer> allLayers, long sequence, Instant now) {
    Map<UUID, Track> before = Map.copyOf(tracks);
    layers.clear();
    tracks.clear();
    for (Layer layer : allLayers) {
      if (SimulationCopy.WORKSPACE.equals(layer.content().workspace())) {
        layers.add(layer.id());
      }
    }
    for (MapObject object : objects) {
      keep(object, now, before.get(object.id()));
    }
    sequenceNo = sequence;
    loaded = true;
  }

  /** Changes from the subscription, read at {@code now}; before the first snapshot they are ignored. */
  void changes(List<ChangeEvent> events, Instant now) {
    if (!loaded) {
      return;
    }
    for (ChangeEvent event : events) {
      apply(event, now);
    }
  }

  private void apply(ChangeEvent event, Instant now) {
    if (event.sequenceNo() <= sequenceNo) {
      return;
    }
    sequenceNo = event.sequenceNo();
    if (event.entityType() == EntityType.LAYER) {
      if (event.operation() == Operation.DELETE || !(event.state() instanceof Layer layer) || !SimulationCopy.WORKSPACE.equals(layer.content().workspace())) {
        layers.remove(event.entityId());
      } else {
        layers.add(layer.id());
      }
      return;
    }
    Track held = tracks.get(event.entityId());
    if (event.operation() == Operation.DELETE || !(event.state() instanceof MapObject object)) {
      tracks.remove(event.entityId());
      return;
    }
    if (held == null || object.version() >= held.version()) {
      tracks.remove(object.id());
      keep(object, now, held);
    }
  }

  /**
   * Keeps the object when it is a symbol with a model that the pose can carry; else drops it. An update
   * that leaves the position, direction and speed as they were keeps the time of the last move, as
   * {@link SimulationCopy} does, so the extrapolation does not start again from an old position. An
   * air track's height goes on at its climb rate, as a target's does.
   */
  private void keep(MapObject object, Instant now, @Nullable Track held) {
    MapObjectContent c = object.content();
    if (!MapObjectContent.SYMBOL.equals(c.type()) || !(c.geometry() instanceof Geometry.Point point) || c.symbol() == null) {
      return;
    }
    SymbolStandard standard = c.symbol().standard();
    if (standard != SymbolStandard.APP_6D && standard != SymbolStandard.APP_6E || !SIDC.matcher(c.symbol().sidc()).matches()) {
      return;
    }
    Model3d model = models.forSymbol(c.symbol());
    if (model == null) {
      return;
    }
    Double altitude = point.coordinates().altitude();
    boolean air = AIR_MODELS.contains(model.id()) && altitude != null;
    if (air && (altitude < CameraWorker.MIN_SEND_HEIGHT || altitude > CameraWorker.MAX_SEND_HEIGHT)) {
      return;
    }
    String policy = c.label().policyIdentifier().name();
    if (policy.isEmpty() || policy.length() > MAX_POLICY) {
      return;
    }
    Modifiers m = c.symbol().modifiers();
    Fix fix = new Fix(point.coordinates(), m == null ? null : m.direction(), m == null ? null : m.speed(), now);
    if (held != null) {
      fix = fix.after(held.fix());
    }
    tracks.put(object.id(), new Track(object.id(), c.layerId(), object.version(), standard.json(), c.symbol().sidc(), fix,
        policy, c.label().classification(), model.id(), model.length(), air));
  }
}
