package dev.emcc.ecore.layers;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.store.ImportTargets;
import dev.emcc.ecore.store.Requester;
import dev.emcc.ecore.store.Workspaces;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeRequest;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Meta;
import dev.emcc.sdk.model.Operation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0074 points 4 to 7 (M12 C4): the change requests that apply a layer file, and the preview's counts and refusals. */
class LayerImportPlanTest {

  private static final Actor SOURCE = new Actor("core", "u-editor", null);
  private static final UUID LAYER = UUID.fromString("0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f01");
  private static final UUID FIRST = UUID.fromString("0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f11");
  private static final UUID SECOND = UUID.fromString("0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f12");
  private static final ImportTargets NOTHING = new ImportTargets(null, List.of(), Set.of(), Map.of(), Set.of());

  private final LayerFile file;

  LayerImportPlanTest() throws IOException {
    file = new LayerFileReader(new ModelJson(), 100_000, 64).read(Files.readString(Path.of("../../model/examples/valid/layer-file.json")));
  }

  private static Deque<UUID> ids(int n) {
    Deque<UUID> ids = new ArrayDeque<>();
    for (int i = 0; i < n; i++) {
      ids.add(UUID.randomUUID());
    }
    return ids;
  }

  @Test
  void aCopyHasNewIdsTheRelationsInsideRemappedAndNoExternalRef() {
    Deque<UUID> ids = ids(3);
    List<UUID> expected = List.copyOf(ids);

    LayerImportPlan.Plan plan = LayerImportPlan.of(file, LayerImportPlan.Mode.COPY, NOTHING, Workspaces.VIEW, SOURCE, ids::removeFirst);

    assertThat(plan.layerId()).isEqualTo(expected.get(0));
    assertThat(plan.requests()).extracting(ChangeRequest::entityId).containsExactly(expected.get(0), expected.get(1), expected.get(2));
    assertThat(plan.requests()).allSatisfy(r -> {
      assertThat(r.operation()).isEqualTo(Operation.CREATE);
      assertThat(r.externalRef()).isNull();
      assertThat(r.source()).isEqualTo(SOURCE);
    });
    MapObjectContent first = (MapObjectContent) plan.requests().get(1).data();
    assertThat(first.layerId()).isEqualTo(expected.get(0));
    assertThat(first.relations()).singleElement().satisfies(r -> assertThat(r.objectId()).isEqualTo(expected.get(2)));
    assertThat(first.extensions().namespaces()).containsOnlyKeys("cot", "draw-symbols");
    assertThat(plan.created()).isEqualTo(2);
  }

  @Test
  void aRelationToAnObjectOutsideTheFileIsKept() {
    UUID outside = UUID.randomUUID();
    MapObjectContent c = file.objects().getFirst().content();
    MapObjectContent withOutside = LayerImportPlan.remapped(c, LAYER, Map.of(SECOND, UUID.randomUUID()));
    assertThat(withOutside.relations()).singleElement().satisfies(r -> assertThat(r.objectId()).isNotEqualTo(SECOND));
    MapObjectContent kept = LayerImportPlan.remapped(
        new MapObjectContent(c.type(), c.dataType(), c.dataSource(), c.time(), c.layerId(), c.geometry(), c.symbol(), c.style(),
            c.properties(), c.label(), c.extensions(), c.fieldSets(), List.of(new dev.emcc.sdk.model.Relation("x.y", outside)), c.text(),
            c.displayClass()), LAYER, Map.of(SECOND, UUID.randomUUID()));
    assertThat(kept.relations()).singleElement().satisfies(r -> assertThat(r.objectId()).isEqualTo(outside));
  }

  @Test
  void theIdsKeptIntoNothingCreateEverythingWithTheExternalRef() {
    LayerImportPlan.Plan plan = LayerImportPlan.of(file, LayerImportPlan.Mode.KEEP_IDS, NOTHING, Workspaces.VIEW, SOURCE, UUID::randomUUID);

    assertThat(plan.requests()).extracting(ChangeRequest::entityId).containsExactly(LAYER, FIRST, SECOND);
    assertThat(plan.requests().get(1).externalRef().id()).isEqualTo("ANDROID-358240051111110");
    assertThat(((LayerContent) plan.requests().getFirst().data()).workspace()).as("View: none").isNull();
  }

  @Test
  void theIdsKeptUpdateChangedSkipUnchangedAndDeleteWhatTheFileLacks() {
    Meta meta = file.objects().getFirst().meta();
    UUID extra = UUID.randomUUID();
    var layer = new dev.emcc.sdk.model.Layer(LAYER, 4, file.layer(), meta);
    MapObject first = new MapObject(FIRST, 7, file.objects().getFirst().content(), meta);
    MapObject second = new MapObject(SECOND, 2, file.objects().get(1).content(), meta);
    MapObject gone = new MapObject(extra, 3, file.objects().get(1).content(), meta);
    ImportTargets targets = new ImportTargets(layer, List.of(first, second, gone), Set.of(SECOND), Map.of(), Set.of());

    LayerImportPlan.Plan plan = LayerImportPlan.of(file, LayerImportPlan.Mode.KEEP_IDS, targets, Workspaces.VIEW, SOURCE, UUID::randomUUID);

    assertThat(plan.requests()).extracting(ChangeRequest::operation, ChangeRequest::entityType, ChangeRequest::entityId,
        ChangeRequest::baseVersion).containsExactly(
            org.assertj.core.groups.Tuple.tuple(Operation.UPDATE, EntityType.LAYER, LAYER, 4L),
            org.assertj.core.groups.Tuple.tuple(Operation.UPDATE, EntityType.OBJECT, FIRST, 7L),
            org.assertj.core.groups.Tuple.tuple(Operation.DELETE, EntityType.OBJECT, extra, 3L));
    assertThat(plan.created()).isZero();
    assertThat(plan.updated()).isEqualTo(1);
    assertThat(plan.deleted()).isEqualTo(1);
  }

  @Test
  void aLockedLayerIsLockedLastAndTheImportGoesIntoTheChosenWorkspace() {
    LayerFile locked = new LayerFile(file.dataModel(), file.exportedAt(), file.plugins(), file.highestClassification(), LAYER,
        file.layer().inWorkspace("somewhere.else").withLocked(Boolean.TRUE), file.objects());

    LayerImportPlan.Plan plan = LayerImportPlan.of(locked, LayerImportPlan.Mode.KEEP_IDS, NOTHING, "ops.plan", SOURCE, UUID::randomUUID);

    LayerContent created = (LayerContent) plan.requests().getFirst().data();
    assertThat(created.workspace()).isEqualTo("ops.plan");
    assertThat(created.locked()).isNull();
    ChangeRequest last = plan.requests().getLast();
    assertThat(last.operation()).isEqualTo(Operation.UPDATE);
    assertThat(((LayerContent) last.data()).isLocked()).isTrue();
    assertThat(((LayerContent) last.data()).workspace()).isEqualTo("ops.plan");
  }

  @Test
  void anExternalRefHeldElsewhereIsDroppedWithTheIdsKept() {
    ImportTargets targets = new ImportTargets(null, List.of(), Set.of(), Map.of(),
        Set.of(file.objects().getFirst().meta().externalRef()));

    LayerImportPlan.Plan plan = LayerImportPlan.of(file, LayerImportPlan.Mode.KEEP_IDS, targets, Workspaces.VIEW, SOURCE, UUID::randomUUID);

    assertThat(plan.requests().get(1).externalRef()).isNull();
  }

  // ---- The preview -------------------------------------------------------------------------------

  private static final Requester.User EDITOR = Requester.user("u-editor", Set.of(Requester.LAYERS_EDIT, Requester.OBJECTS_EDIT));
  private static final ImportPreview.Known KNOWS_COT = new ImportPreview.Known(Map.of("cot", "1.7.0"), "core.general"::equals,
      k -> false, s -> true);
  private final Classifications orders = new Classifications(Map.of("NATO", List.of("UNCLASSIFIED", "RESTRICTED", "CONFIDENTIAL")));

  @Test
  void thePreviewWarnsAndCounts() {
    ImportPreview p = ImportPreview.of(file, NOTHING, EDITOR, Workspaces.VIEW, new Workspaces(), KNOWS_COT, orders);

    assertThat(p.objects()).isEqualTo(2);
    assertThat(p.highestClassification()).containsExactly(new LayerFile.Classification("NATO", "RESTRICTED"));
    assertThat(p.warnings()).containsExactly(
        "Plugins not installed here: draw-symbols. Their data is kept untouched.",
        "Written with other plugin versions: cot 1.6.0 (here 1.7.0).",
        "Relation kinds no plugin here declares: draw-symbols.follows.");
    assertThat(p.copy()).isEqualTo(new ImportPreview.Copy(null, 1));
    assertThat(p.keepIds()).isEqualTo(new ImportPreview.KeepIds(null, List.of(), 0, false, 2, 0, 0, 0, 0));
  }

  @Test
  void theHigherOfTheFilesClassificationAndItsLabelsIsShown() {
    LayerFile low = new LayerFile(file.dataModel(), file.exportedAt(), file.plugins(),
        List.of(new LayerFile.Classification("nato", "UNCLASSIFIED"), new LayerFile.Classification("Other", "X")), LAYER, file.layer(),
        file.objects());

    ImportPreview p = ImportPreview.of(low, NOTHING, EDITOR, Workspaces.VIEW, new Workspaces(), KNOWS_COT, orders);

    assertThat(p.highestClassification()).containsExactly(new LayerFile.Classification("NATO", "RESTRICTED"),
        new LayerFile.Classification("Other", "X"));
  }

  @Test
  void withoutTheRightsBothModesAreRefused() {
    Requester.User viewer = Requester.user("u-viewer", Set.of(Requester.OBJECTS_EDIT));

    ImportPreview p = ImportPreview.of(file, NOTHING, viewer, Workspaces.VIEW, new Workspaces(), KNOWS_COT, orders);

    assertThat(p.copy().refusal()).isEqualTo("changing a layer needs the permission layers.edit");
    assertThat(p.keepIds().refusal()).isEqualTo(p.copy().refusal());
    assertThat(ImportPreview.of(file, NOTHING, EDITOR, "no.such", new Workspaces(), KNOWS_COT, orders).copy().refusal())
        .isEqualTo("there is no workspace no.such");
  }

  @Test
  void theIdsOfOtherLayersRefuseTheIdsKeptAndAreListedOnlyWhereTheUserMaySee() {
    Workspaces workspaces = Workspaces.of(List.of(new Workspaces.Declared("ops.secret", "ops.see", "ops.edit")));
    ImportTargets targets = new ImportTargets(null, List.of(), Set.of(), Map.of(
        FIRST, new ImportTargets.Holder(UUID.randomUUID(), Workspaces.VIEW),
        SECOND, new ImportTargets.Holder(UUID.randomUUID(), "ops.secret")), Set.of());

    ImportPreview p = ImportPreview.of(file, targets, EDITOR, Workspaces.VIEW, workspaces, KNOWS_COT, orders);

    assertThat(p.copy().refusal()).isNull();
    assertThat(p.keepIds().refusal()).isEqualTo("2 objects of the file are objects of other layers (1 in layers you cannot see)");
    assertThat(p.keepIds().otherLayersIds()).containsExactly(FIRST);
    assertThat(p.keepIds().hiddenIds()).isEqualTo(1);
  }

  @Test
  void aLockedLayerOrOneInAnotherWorkspaceRefusesTheIdsKept() {
    Meta meta = file.objects().getFirst().meta();
    var locked = new dev.emcc.sdk.model.Layer(LAYER, 1, file.layer().withLocked(Boolean.TRUE), meta);
    var elsewhere = new dev.emcc.sdk.model.Layer(LAYER, 1, file.layer().inWorkspace("ops.secret"), meta);
    Workspaces workspaces = Workspaces.of(List.of(new Workspaces.Declared("ops.secret", "ops.see", "ops.edit")));

    assertThat(ImportPreview.of(file, new ImportTargets(locked, List.of(), Set.of(), Map.of(), Set.of()), EDITOR, Workspaces.VIEW,
        workspaces, KNOWS_COT, orders).keepIds().refusal()).isEqualTo("the layer Sundsvall patrol is locked; unlock it first");
    assertThat(ImportPreview.of(file, new ImportTargets(elsewhere, List.of(), Set.of(), Map.of(), Set.of()), EDITOR, Workspaces.VIEW,
        workspaces, KNOWS_COT, orders).keepIds().refusal()).isEqualTo("the file's layer id is taken by a layer in another workspace");
  }

  @Test
  void theCountsWithTheIdsKept() {
    Meta meta = file.objects().getFirst().meta();
    var layer = new dev.emcc.sdk.model.Layer(LAYER, 1, file.layer(), meta);
    MapObject first = new MapObject(FIRST, 1, file.objects().getFirst().content(), meta);
    MapObject gone = new MapObject(UUID.randomUUID(), 1, file.objects().get(1).content(), meta);
    ImportTargets targets = new ImportTargets(layer, List.of(first, gone), Set.of(FIRST), Map.of(), Set.of());

    ImportPreview.KeepIds k = ImportPreview.of(file, targets, EDITOR, Workspaces.VIEW, new Workspaces(), KNOWS_COT, orders).keepIds();

    assertThat(k).isEqualTo(new ImportPreview.KeepIds(null, List.of(), 0, true, 1, 0, 1, 1, 0));
  }

  @Test
  void theFileNameIsTheLayersMadeSafe() {
    assertThat(dev.emcc.ecore.LayerFiles.fileName("Sundsvall patrol")).isEqualTo("Sundsvall patrol.emcc-layer.json");
    assertThat(dev.emcc.ecore.LayerFiles.fileName("a/b:c*?")).isEqualTo("a_b_c__.emcc-layer.json");
    assertThat(dev.emcc.ecore.LayerFiles.fileName("..")).isEqualTo("layer.emcc-layer.json");
    assertThat(Instant.parse("2026-12-13T09:30:00.000Z")).isEqualTo(file.exportedAt());
  }
}
