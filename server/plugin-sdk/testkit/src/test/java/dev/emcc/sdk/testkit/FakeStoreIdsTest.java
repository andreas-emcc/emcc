package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.store.Change;
import dev.emcc.sdk.store.ChangeOutcome;
import dev.emcc.sdk.store.ObjectQuery;
import dev.emcc.sdk.store.QueryResult;
import dev.emcc.sdk.store.StoreUpdate;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** SDK 1.10.0 (CR-0056 part 4; G27): the fake store queries and follows objects by their ids. */
class FakeStoreIdsTest {

  private static final SecurityLabel LABEL = SecurityLabel.of("NATO", "UNCLASSIFIED");
  private static final Actor SIM = Actor.plugin("uav-simulation");

  private final FakePluginContext ctx = FakePluginContext.builder("uav-simulation").build();

  private Layer layer() {
    var outcome = ctx.store().applyAs(SIM, Change.createLayer(UUID.randomUUID(), new LayerContent("Tracks", 1, true, LABEL, Extensions.empty())));
    return (Layer) ((ChangeOutcome.Applied) outcome).event().state();
  }

  private MapObject create(Layer layer, UUID id) {
    // lon differs from lat, so a swapped order would show
    var content = new MapObjectContent("core.shape", MapObjectContent.GENERAL, MapObjectContent.MANUAL, null, layer.id(),
        new Geometry.Point(Position.of(17.3069, 62.3908)), null, null, null, LABEL, Extensions.empty());
    var outcome = ctx.store().applyAs(SIM, Change.createObject(id, content));
    return (MapObject) ((ChangeOutcome.Applied) outcome).event().state();
  }

  @Test
  void aSubscriptionByIdsGetsThoseThatExistThenTheirChangesAndALaterCreate() {
    Layer layer = layer();
    MapObject platform = create(layer, UUID.randomUUID());
    MapObject other = create(layer, UUID.randomUUID());
    UUID target = UUID.randomUUID(); // reserved, created later

    record Got(StoreUpdate update) implements Message {}
    var updates = new ArrayList<StoreUpdate>();
    var w = ctx.workers().spawn(WorkerSpec.of("w", Got.class, () -> (m, c) -> updates.add(m.update())));
    ctx.store().subscribe(ObjectQuery.all().ids(Set.of(platform.id(), target)), w, Got::new);
    ctx.runUntilIdle();
    assertThat(updates.getFirst()).isInstanceOfSatisfying(StoreUpdate.Snapshot.class,
        s -> assertThat(s.objects()).extracting(MapObject::id).containsExactly(platform.id()));

    create(layer, UUID.randomUUID());
    ctx.store().applyAs(SIM, Change.updateObject(other, other.content()));
    MapObject created = create(layer, target);
    ctx.store().applyAs(SIM, Change.deleteObject(platform));
    ctx.runUntilIdle();
    List<UUID> followed = updates.stream().skip(1)
        .flatMap(u -> ((StoreUpdate.Changes) u).events().stream())
        .filter(e -> e.entityType() == dev.emcc.sdk.model.EntityType.OBJECT)
        .map(ChangeEvent::entityId).toList();
    assertThat(followed).as("the later create and the delete, nothing of the others").containsExactly(created.id(), platform.id());
  }

  @Test
  void aQueryByIdsReturnsOnlyThose() {
    Layer layer = layer();
    MapObject a = create(layer, UUID.randomUUID());
    create(layer, UUID.randomUUID());
    record Got(QueryResult result) implements Message {}
    var results = new ArrayList<QueryResult>();
    var w = ctx.workers().spawn(WorkerSpec.of("q", Got.class, () -> (m, c) -> results.add(m.result())));
    ctx.store().query(ObjectQuery.all().ids(Set.of(a.id(), UUID.randomUUID())), Duration.ofSeconds(5), w, Got::new);
    ctx.runUntilIdle();
    assertThat(results.getFirst()).isInstanceOfSatisfying(QueryResult.Found.class,
        f -> assertThat(f.objects()).extracting(MapObject::id).containsExactly(a.id()));
  }
}
