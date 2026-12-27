package dev.emcc.ecore.store;

import static dev.emcc.ecore.store.Fixtures.LABEL;
import static dev.emcc.ecore.store.Fixtures.create;
import static dev.emcc.ecore.store.Fixtures.ext;
import static dev.emcc.ecore.store.Fixtures.layer;
import static dev.emcc.ecore.store.Fixtures.symbol;
import static dev.emcc.ecore.store.Fixtures.update;
import static dev.emcc.ecore.store.Fixtures.value;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeRejection;
import dev.emcc.sdk.model.ChangeRequest;
import dev.emcc.sdk.model.ExternalRef;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.Relation;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** ADR-0074 point 6 (M12 C4): ECore's import path in the object store, {@link StoreMsg.ImportBatch}. */
class ImportPathTest {

  private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
  private static final Requester.User EDITOR = Requester.user("u-editor", Set.of(Requester.OBJECTS_EDIT, Requester.LAYERS_EDIT));
  private static final Actor CORE = new Actor("core", "u-editor", null);

  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults());
  private final PictureState state = new PictureState();
  private final ObjectStore store = new ObjectStore(state, runtime, Clock.fixed(NOW, ZoneOffset.UTC), DataTypes.of(Set.of("cot.track")));
  private final UUID layerId = UUID.randomUUID();

  @AfterEach
  void close() {
    runtime.close();
  }

  private void applied(ChangeRequest request) {
    assertThat(store.apply(request, Requester.NO_USER)).isInstanceOf(ChangeOutcome.Applied.class);
  }

  /** An object with a data type, a relation kind and a field set that no plugin declares. */
  private MapObjectContent undeclared(double lon, double lat) {
    return new MapObjectContent(MapObjectContent.SYMBOL, "gone.track", MapObjectContent.MANUAL, null, layerId,
        new Geometry.Point(Position.of(lon, lat)), new Symbol(SymbolStandard.APP_6D, "10031000001211000000", null), null, null, LABEL,
        ext(Map.of("gone", value("a", "1"), "cot", value("b", "2"))), List.of("gone.set"),
        List.of(new Relation("gone.follows", UUID.randomUUID())), null, null);
  }

  @Test
  void anImportCreatesWhatTheRulesWouldRefuseOtherwise() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    UUID id = UUID.randomUUID();
    ChangeRequest request = ChangeRequest.create(UUID.randomUUID(), id, undeclared(17.3, 62.4), CORE);

    assertThat(store.apply(request, EDITOR)).as("an ordinary user's change").isInstanceOf(ChangeOutcome.Rejected.class);
    ImportOutcome outcome = store.importBatch(List.of(request), EDITOR);

    assertThat(outcome).isEqualTo(new ImportOutcome(1, null));
    MapObjectContent stored = state.object(id).content();
    assertThat(stored.dataType()).isEqualTo("gone.track");
    assertThat(stored.fieldSets()).containsExactly("gone.set");
    assertThat(stored.relations()).extracting(Relation::kind).containsExactly("gone.follows");
    assertThat(state.object(id).meta().created().by()).isEqualTo(CORE);
  }

  @Test
  void anImportsUpdateWritesEveryNamespaceAndTheSetsAsGiven() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    UUID id = UUID.randomUUID();
    applied(create(id, symbol(layerId, 17.3, 62.4, ext(Map.of("cot", value("b", "old"), "draw-symbols", value("c", "kept?")))),
        Fixtures.DRAW));
    MapObjectContent file = undeclared(17.5, 62.1);

    ImportOutcome outcome = store.importBatch(List.of(ChangeRequest.update(UUID.randomUUID(), id, 1, file, CORE)), EDITOR);

    assertThat(outcome.rejection()).isNull();
    MapObjectContent stored = state.object(id).content();
    assertThat(stored.extensions().namespaces()).containsOnlyKeys("gone", "cot");
    assertThat(stored.extensions().get("cot")).isEqualTo(value("b", "2"));
    assertThat(stored.fieldSets()).containsExactly("gone.set");
    assertThat(stored.geometry()).isEqualTo(new Geometry.Point(Position.of(17.5, 62.1)));
  }

  @Test
  void theExceptionsEndWithTheBatch() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    store.importBatch(List.of(ChangeRequest.create(UUID.randomUUID(), UUID.randomUUID(), undeclared(1, 2), CORE)), EDITOR);

    ChangeOutcome after = store.apply(ChangeRequest.create(UUID.randomUUID(), UUID.randomUUID(), undeclared(3, 4), CORE), EDITOR);

    assertThat(after).isInstanceOf(ChangeOutcome.Rejected.class);
  }

  @Test
  void theUsersRightsTheLocksAndHiddenWorkspacesStillCount() {
    UUID locked = UUID.randomUUID();
    applied(create(locked, layer("Locked").withLocked(Boolean.TRUE), Fixtures.LAYERS));
    ChangeRequest intoLocked = ChangeRequest.create(UUID.randomUUID(), UUID.randomUUID(), symbol(locked, 1, 2), CORE);
    assertThat(store.importBatch(List.of(intoLocked), EDITOR).rejection().code()).isEqualTo(ChangeRejection.Code.LAYER_LOCKED);

    Requester.User viewer = Requester.user("u-viewer", Set.of());
    ChangeRequest newLayer = ChangeRequest.create(UUID.randomUUID(), UUID.randomUUID(), layer("Mine"), CORE);
    assertThat(store.importBatch(List.of(newLayer), viewer).rejection().code()).isEqualTo(ChangeRejection.Code.PERMISSION_DENIED);
  }

  @Test
  void aBatchStopsAtTheFirstRejectionAndSaysHowFarItGot() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    UUID taken = UUID.randomUUID();
    applied(create(taken, symbol(layerId, 1, 2), Fixtures.DRAW));
    List<ChangeRequest> batch = List.of(
        ChangeRequest.create(UUID.randomUUID(), UUID.randomUUID(), symbol(layerId, 3, 4), CORE),
        ChangeRequest.create(UUID.randomUUID(), taken, symbol(layerId, 5, 6), CORE),
        ChangeRequest.create(UUID.randomUUID(), UUID.randomUUID(), symbol(layerId, 7, 8), CORE));

    ImportOutcome outcome = store.importBatch(batch, EDITOR);

    assertThat(outcome.applied()).isEqualTo(1);
    assertThat(outcome.rejection().code()).isEqualTo(ChangeRejection.Code.ENTITY_EXISTS);
    assertThat(state.objectCount(layerId)).isEqualTo(2);
  }

  @Test
  void theCheckFindsOtherLayersIdsUnchangedObjectsAndHeldIdentities() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    UUID other = UUID.randomUUID();
    applied(create(other, layer("Other"), Fixtures.LAYERS));
    UUID same = UUID.randomUUID();
    UUID moved = UUID.randomUUID();
    UUID elsewhere = UUID.randomUUID();
    applied(create(same, symbol(layerId, 17.3, 62.4), Fixtures.DRAW));
    applied(create(moved, symbol(layerId, 17.3, 62.4), Fixtures.DRAW));
    ExternalRef ref = new ExternalRef("cot", "ANDROID-1");
    applied(ChangeRequest.create(UUID.randomUUID(), elsewhere, symbol(other, 1, 2), ref, Fixtures.DRAW));

    ImportTargets targets = store.importTargets(layerId,
        Map.of(same, symbol(layerId, 17.3, 62.4), moved, symbol(layerId, 17.4, 62.4), elsewhere, symbol(layerId, 1, 2)),
        Set.of(ref, new ExternalRef("cot", "free")));

    assertThat(targets.layer().id()).isEqualTo(layerId);
    assertThat(targets.layerObjects()).extracting(o -> o.id()).containsExactlyInAnyOrder(same, moved);
    assertThat(targets.unchanged()).containsExactly(same);
    assertThat(targets.elsewhere()).containsOnlyKeys(elsewhere);
    assertThat(targets.elsewhere().get(elsewhere)).isEqualTo(new ImportTargets.Holder(other, Workspaces.VIEW));
    assertThat(targets.refsHeldElsewhere()).as("held by an object the file has: not elsewhere").isEmpty();

    ImportTargets without = store.importTargets(layerId, Map.of(), Set.of(ref));
    assertThat(without.refsHeldElsewhere()).containsExactly(ref);
  }

  @Test
  void theLayersContentsAreHiddenOutsideTheWorkspacesAskedFor() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    applied(create(UUID.randomUUID(), symbol(layerId, 17.3, 62.4), Fixtures.DRAW));

    assertThat(store.layerContents(layerId, null).objects()).hasSize(1);
    assertThat(store.layerContents(layerId, Set.of("other.workspace")).layer()).isNull();
    assertThat(store.layerContents(UUID.randomUUID(), null).layer()).isNull();
  }

  @Test
  void anImportsLayerUpdateKeepsItsWorkspaceAndSetsTheLockOnlyWhenNamed() {
    applied(create(layerId, layer("Imported"), Fixtures.LAYERS));
    store.importBatch(List.of(update(layerId, 1, layer("Renamed").inWorkspace("other.workspace"), CORE)), EDITOR);
    assertThat(state.layer(layerId).content().workspace()).as("rejected: no such workspace for the user").isNull();

    store.importBatch(List.of(update(layerId, 1, layer("Renamed"), CORE)), EDITOR);
    assertThat(state.layer(layerId).content().name()).isEqualTo("Renamed");
    store.importBatch(List.of(update(layerId, 2, layer("Renamed").withLocked(Boolean.TRUE), CORE)), EDITOR);
    assertThat(state.layer(layerId).content().isLocked()).isTrue();
  }
}
