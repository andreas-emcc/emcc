package dev.emcc.ecore.history;

import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Meta;
import dev.emcc.sdk.model.Operation;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * One object's change events for the thinning tests, as a plugin's link and a user would make them:
 * its create, moves (nothing changes but the place), a user's move, another change, and its delete.
 * The sequence numbers come from the test's counter.
 */
final class Track {

  static final SecurityLabel LABEL = SecurityLabel.of("NATO", "UNCLASSIFIED");
  /** A plugin's link: no user. */
  static final Actor LINK = new Actor("cot", null, "tak-north");
  /** A user moving a symbol on the map. */
  static final Actor USER = new Actor("map-view-2d", "user-1", null);
  static final UUID LAYER = UUID.fromString("0199b2c4-0000-7000-8000-000000000001");

  final UUID id = UUID.randomUUID();
  private final AtomicLong seq;
  private long version;
  private String source = "cot-in";

  Track(AtomicLong seq) {
    this.seq = seq;
  }

  static ChangeEvent layerCreated(AtomicLong seq, Instant at) {
    UUID id = UUID.randomUUID();
    Layer layer = new Layer(id, 1, new LayerContent("Tracks", 1, true, LABEL, Extensions.empty()),
        new Meta(new Meta.Audit(at, LINK), new Meta.Audit(at, LINK), null));
    return new ChangeEvent(seq.incrementAndGet(), UUID.randomUUID(), EntityType.LAYER, Operation.CREATE, id, 1, null, null, layer,
        LABEL, at, LINK);
  }

  ChangeEvent create(Instant at) {
    version = 1;
    return new ChangeEvent(seq.incrementAndGet(), UUID.randomUUID(), EntityType.OBJECT, Operation.CREATE, id, 1, null, null,
        state(at), LABEL, at, LINK);
  }

  /** A move by the link: the place follows the version, with latitude != longitude. */
  ChangeEvent move(Instant at) {
    return update(at, LINK);
  }

  /** A move a user made: kept by thinning (ADR-0073 point 2). */
  ChangeEvent userMove(Instant at) {
    return update(at, USER);
  }

  /** A change that is more than a move: the data source changes too. */
  ChangeEvent change(Instant at) {
    source = source + "-2";
    return update(at, LINK);
  }

  ChangeEvent delete(Instant at) {
    long before = version++;
    return new ChangeEvent(seq.incrementAndGet(), UUID.randomUUID(), EntityType.OBJECT, Operation.DELETE, id, version, before, null,
        null, LABEL, at, LINK);
  }

  private ChangeEvent update(Instant at, Actor by) {
    long before = version++;
    return new ChangeEvent(seq.incrementAndGet(), UUID.randomUUID(), EntityType.OBJECT, Operation.UPDATE, id, version, before, null,
        state(at), LABEL, at, by);
  }

  private MapObject state(Instant at) {
    MapObjectContent content = new MapObjectContent(MapObjectContent.SYMBOL, MapObjectContent.GENERAL, source, null, LAYER,
        new Geometry.Point(Position.of(15 + version * 0.01, 60 + version * 0.001, 100.0 * version)),
        new Symbol(SymbolStandard.APP_6D, "10031000001211000000", null), null, null, LABEL, Extensions.empty());
    return new MapObject(id, version, content, new Meta(new Meta.Audit(at, LINK), new Meta.Audit(at, LINK), null));
  }
}
