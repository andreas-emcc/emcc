package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.Permissions;
import dev.emcc.sdk.User;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Operation;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.model.Style;
import dev.emcc.sdk.store.Change;
import dev.emcc.sdk.store.ChangeOutcome;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** SDK 1.10.0 (CR-0058, owner AHL A): a server part's late update keeps a user's move and style. */
class FakeStoreLateUpdateTest {

  private static final SecurityLabel LABEL = SecurityLabel.of("NATO", "UNCLASSIFIED");
  private static final Actor GMTI = Actor.plugin("gmti");
  private static final User USER = User.of("op", "Operator", Set.of(Permissions.OBJECTS_EDIT));
  private static final Style USERS_STYLE = new Style("#FF8800", 3.0, null, null, null, null, null, null, null);

  record Outcome(ChangeOutcome outcome) implements Message {}

  private final FakePluginContext ctx = FakePluginContext.builder("gmti").build();
  private final List<ChangeOutcome> outcomes = new ArrayList<>();
  private Layer linkLayer;
  private Layer otherLayer;
  private MapObject versionOne;

  private static MapObjectContent content(Layer layer, @org.jspecify.annotations.Nullable Style style, double lon, double lat) {
    return new MapObjectContent("core.shape", MapObjectContent.GENERAL, MapObjectContent.MANUAL, null, layer.id(),
        new Geometry.Point(Position.of(lon, lat)), null, style, null, LABEL, Extensions.empty());
  }

  @BeforeEach
  void aPlatformInItsLinksLayer() {
    linkLayer = ctx.store().seedLayer("GMTI link");
    otherLayer = ctx.store().seedLayer("Moved here");
    // lon differs from lat, so a swapped order would show
    var created = ctx.store().applyAs(GMTI, Change.createObject(UUID.randomUUID(), content(linkLayer, null, 17.3069, 62.3908)));
    versionOne = (MapObject) ((ChangeOutcome.Applied) created).event().state();
  }

  /** A user moves the platform and styles it: version 2, in the other layer. */
  private void usersMove() {
    var moved = ctx.store().applyAs(GMTI, USER, Change.updateObject(versionOne, content(otherLayer, USERS_STYLE, 17.3069, 62.3908)));
    assertThat(moved).isInstanceOf(ChangeOutcome.Applied.class);
  }

  private MapObject submit(Change change) {
    var w = ctx.workers().spawn(WorkerSpec.of("w-" + outcomes.size(), Outcome.class, () -> (m, c) -> outcomes.add(m.outcome())));
    ctx.store().submit(change, Duration.ofSeconds(5), w, Outcome::new);
    ctx.runUntilIdle();
    assertThat(outcomes.getLast()).isInstanceOf(ChangeOutcome.Applied.class);
    return ctx.store().object(versionOne.id());
  }

  @Test
  void aPluginsUpdateBasedOnAnOlderVersionKeepsTheUsersLayerAndStyleAndAppliesTheRest() {
    usersMove();
    // built from version 1, as a writer that has not heard of the move yet
    MapObject after = submit(Change.updateObject(versionOne, content(linkLayer, null, 17.4100, 62.4200)));

    assertThat(after.version()).isEqualTo(3);
    assertThat(after.content().layerId()).isEqualTo(otherLayer.id());
    assertThat(after.content().style()).isEqualTo(USERS_STYLE);
    assertThat(((Geometry.Point) after.content().geometry()).coordinates()).isEqualTo(Position.of(17.4100, 62.4200));
    assertThat(ctx.store().requests().getLast().data()).as("the request as the plugin sent it")
        .isInstanceOfSatisfying(MapObjectContent.class, c -> assertThat(c.layerId()).isEqualTo(linkLayer.id()));
  }

  @Test
  void anotherServerPartsLateUpdateKeepsThemToo() {
    usersMove();
    var outcome = ctx.store().applyAs(Actor.plugin("simulator"), Change.updateObject(versionOne, content(linkLayer, null, 17.4100, 62.4200)));

    MapObject after = (MapObject) ((ChangeOutcome.Applied) outcome).event().state();
    assertThat(after.content().layerId()).isEqualTo(otherLayer.id());
    assertThat(after.content().style()).isEqualTo(USERS_STYLE);
  }

  @Test
  void aPluginsUpdateBasedOnTheCurrentVersionStillMovesItsObject() {
    usersMove();
    MapObject current = ctx.store().object(versionOne.id());
    MapObject after = submit(Change.updateObject(current, content(linkLayer, null, 17.4100, 62.4200)));

    assertThat(after.content().layerId()).isEqualTo(linkLayer.id());
    assertThat(after.content().style()).isNull();
  }

  @Test
  void aLateUpdateThatChangesOnlyTheStyleKeepsTheStoredStyle() {
    MapObject styled = (MapObject) ((ChangeOutcome.Applied) ctx.store().applyAs(GMTI, USER,
        Change.updateObject(versionOne, content(linkLayer, USERS_STYLE, 17.3069, 62.3908)))).event().state();
    MapObject after = submit(Change.updateObject(versionOne, content(linkLayer, null, 17.4100, 62.4200)));

    assertThat(styled.content().layerId()).isEqualTo(linkLayer.id());
    assertThat(after.content().style()).isEqualTo(USERS_STYLE);
    assertThat(after.content().layerId()).isEqualTo(linkLayer.id());
  }

  @Test
  void anUpdateWithoutABaseVersionApplies() {
    usersMove();
    var change = new Change(EntityType.OBJECT, Operation.UPDATE, versionOne.id(), null, content(linkLayer, null, 17.4100, 62.4200), null, null);
    MapObject after = submit(change);

    assertThat(after.content().layerId()).isEqualTo(linkLayer.id());
    assertThat(after.content().style()).isNull();
  }

  @Test
  void aLateUpdateThatIsNotSavedKeepsTheLayerAndSoCountsAsAMoveOnly() {
    usersMove();
    // the moved object's other content, but the old layer and no style, from version 1
    MapObject after = submit(Change.updateObject(versionOne, content(linkLayer, null, 17.4100, 62.4200)).notSaved());

    assertThat(after.content().layerId()).isEqualTo(otherLayer.id());
    assertThat(((Geometry.Point) after.content().geometry()).coordinates()).isEqualTo(Position.of(17.4100, 62.4200));
    assertThat(ctx.store().unsaved()).hasSize(1);
  }

  @Test
  void aUsersUpdateBasedOnAnOlderVersionApplies() {
    usersMove();
    var outcome = ctx.store().applyAs(GMTI, USER, Change.updateObject(versionOne, content(linkLayer, null, 17.3069, 62.3908)));

    MapObject after = (MapObject) ((ChangeOutcome.Applied) outcome).event().state();
    assertThat(after.content().layerId()).isEqualTo(linkLayer.id());
    assertThat(after.content().style()).isNull();
  }
}
