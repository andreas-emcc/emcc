package dev.emcc.ecore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.layers.ImportPreview;
import dev.emcc.ecore.layers.LayerImportPlan;
import dev.emcc.ecore.layers.LayerImports;
import dev.emcc.ecore.store.ChangeOutcome;
import dev.emcc.ecore.store.LayerContents;
import dev.emcc.ecore.store.Requester;
import dev.emcc.ecore.store.StoreMsg;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.Actor;
import dev.emcc.sdk.model.ChangeRequest;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.ExternalRef;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.LayerContent;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.Relation;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ADR-0074 (M12 C4): layer files through a running ECore, from the export to the import's job and back. */
class LayerFilesTest {

  private static final Duration WAIT = Duration.ofSeconds(10);
  private static final Actor COT = Actor.plugin("cot");
  private static final Requester.User EDITOR = Requester.user("u-editor", Set.of(Requester.LAYERS_EDIT, Requester.OBJECTS_EDIT));
  private static final SecurityLabel RESTRICTED = SecurityLabel.of("NATO", "RESTRICTED");

  @TempDir Path data;
  private ECore core;
  private final UUID layerId = UUID.randomUUID();
  private final UUID first = UUID.randomUUID();
  private final UUID second = UUID.randomUUID();

  @AfterEach
  void stop() {
    if (core != null) {
      core.stop();
    }
  }

  private void apply(ChangeRequest request) {
    FutureReply<ChangeOutcome> reply = new FutureReply<>();
    core.objectStore().send(new StoreMsg.Apply(request, Requester.NO_USER, reply));
    assertThat(reply.await(WAIT)).isInstanceOf(ChangeOutcome.Applied.class);
  }

  /** Through ECore's import path, which alone accepts the undeclared relation kind (no plugins run here). */
  private void imported(ChangeRequest request) {
    FutureReply<dev.emcc.ecore.store.ImportOutcome> reply = new FutureReply<>();
    core.objectStore().send(new StoreMsg.ImportBatch(List.of(request), EDITOR, reply));
    assertThat(reply.await(WAIT)).isEqualTo(new dev.emcc.ecore.store.ImportOutcome(1, null));
  }

  /** A layer of two objects: two plugins' namespaces, a relation, an external identity, latitude ≠ longitude. */
  private void seed() {
    core = new ECore(ECoreConfig.defaults().dataDirectory(data));
    core.start();
    apply(ChangeRequest.create(UUID.randomUUID(), layerId, new LayerContent("Patrol", 3.5, true, RESTRICTED, Extensions.empty()), COT));
    Extensions two = new Extensions(Map.of("cot", JsonObject.of(Map.of("how", JsonString.of("m-g"))),
        "draw-symbols", JsonObject.of(Map.of("note", JsonString.of("kept")))));
    imported(ChangeRequest.create(UUID.randomUUID(), first, object(17.3069, 62.3908, two, List.of(new Relation("draw-symbols.follows", second))),
        new ExternalRef("cot", "ANDROID-1"), COT));
    apply(ChangeRequest.create(UUID.randomUUID(), second, object(17.2954, 62.4012, Extensions.empty(), List.of()), COT));
  }

  private MapObjectContent object(double lon, double lat, Extensions extensions, List<Relation> relations) {
    return new MapObjectContent(MapObjectContent.SYMBOL, MapObjectContent.GENERAL, MapObjectContent.MANUAL, null, layerId,
        new Geometry.Point(Position.of(lon, lat)), new Symbol(SymbolStandard.APP_6D, "10031000001211000000", null), null, null,
        RESTRICTED, extensions, List.of(), relations, null, null);
  }

  private String export(UUID layer) {
    LayerContents contents = core.layerFiles().contents(layer, EDITOR);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    core.layerFiles().export(contents, EDITOR, out);
    return out.toString(StandardCharsets.UTF_8);
  }

  private LayerImports.JobStatus finished(String job) throws InterruptedException {
    long until = System.nanoTime() + WAIT.toNanos();
    LayerImports.JobStatus status = core.layerFiles().status(job, EDITOR);
    while (status.state() == LayerImports.State.RUNNING && System.nanoTime() < until) {
      Thread.sleep(20);
      status = core.layerFiles().status(job, EDITOR);
    }
    return status;
  }

  private List<MapObjectContent> contents(UUID layer) {
    return core.layerFiles().contents(layer, EDITOR).objects().stream().map(MapObject::content).toList();
  }

  @Test
  void theSummaryCountsAndGivesTheHighestClassification() {
    seed();

    LayerFiles.Summary summary = core.layerFiles().summary(layerId, EDITOR);

    assertThat(summary.name()).isEqualTo("Patrol");
    assertThat(summary.objects()).isEqualTo(2);
    assertThat(summary.highestClassification()).singleElement().satisfies(c -> assertThat(c.classification()).isEqualTo("RESTRICTED"));
    assertThat(core.layerFiles().summary(UUID.randomUUID(), EDITOR)).isNull();
  }

  @Test
  void aCopyHasNewIdsAndTheSameContent() throws InterruptedException {
    seed();
    String file = export(layerId);

    ImportPreview preview = core.layerFiles().check(file, EDITOR, "core.view");
    assertThat(preview.keepIds().refusal()).as("the ids are this layer's own: kept, nothing changes").isNull();
    assertThat(preview.keepIds().unchanged()).isEqualTo(2);
    LayerFiles.Started started = core.layerFiles().start(file, EDITOR, "core.view", LayerImportPlan.Mode.COPY, core.layerFiles().enter(EDITOR));
    LayerImports.JobStatus done = finished(started.jobId());

    assertThat(done.state()).isEqualTo(LayerImports.State.DONE);
    assertThat(done.applied()).isEqualTo(3);
    UUID copy = done.layerId();
    assertThat(copy).isNotEqualTo(layerId);
    List<MapObject> copied = core.layerFiles().contents(copy, EDITOR).objects();
    assertThat(copied).extracting(MapObject::id).doesNotContain(first, second);
    MapObject withRelation = copied.stream().filter(o -> !o.content().relations().isEmpty()).findFirst().orElseThrow();
    assertThat(withRelation.content().relations().getFirst().objectId()).as("remapped to the copy")
        .isIn(copied.stream().map(MapObject::id).toList());
    assertThat(withRelation.content().extensions().namespaces()).containsOnlyKeys("cot", "draw-symbols");
    assertThat(withRelation.content().geometry()).isEqualTo(new Geometry.Point(Position.of(17.3069, 62.3908)));
    assertThat(withRelation.meta().externalRef()).as("dropped: it must be unique").isNull();
    assertThat(withRelation.meta().created().by()).isEqualTo(new Actor("core", "u-editor", null));
  }

  @Test
  void theIdsKeptMakeTheLayerAsTheFileAgain() throws InterruptedException {
    seed();
    String file = export(layerId);
    List<MapObjectContent> before = contents(layerId);
    UUID added = UUID.randomUUID();
    apply(ChangeRequest.create(UUID.randomUUID(), added, object(1, 2, Extensions.empty(), List.of()), COT));
    apply(ChangeRequest.update(UUID.randomUUID(), second, 1, object(5, 6, Extensions.empty(), List.of()), COT));

    ImportPreview.KeepIds preview = core.layerFiles().check(file, EDITOR, "core.view").keepIds();
    assertThat(preview).isEqualTo(new ImportPreview.KeepIds(null, List.of(), 0, true, 0, 1, 1, 1, 0));
    LayerImports.JobStatus done = finished(core.layerFiles().start(file, EDITOR, "core.view", LayerImportPlan.Mode.KEEP_IDS, core.layerFiles().enter(EDITOR)).jobId());

    assertThat(done.state()).isEqualTo(LayerImports.State.DONE);
    assertThat(done.updated()).as("the changed object; the layer is not counted").isEqualTo(1);
    assertThat(done.deleted()).isEqualTo(1);
    assertThat(contents(layerId)).containsExactlyInAnyOrderElementsOf(before);
  }

  @Test
  void aFileWithoutAnObjectRemovesItOnReimport() throws InterruptedException {
    seed();
    apply(ChangeRequest.delete(UUID.randomUUID(), dev.emcc.sdk.model.EntityType.OBJECT, second, null, COT));
    apply(ChangeRequest.update(UUID.randomUUID(), first, 1, object(17.3069, 62.3908, Extensions.empty(), List.of()), COT));
    String without = export(layerId);
    apply(ChangeRequest.create(UUID.randomUUID(), second, object(17.2954, 62.4012, Extensions.empty(), List.of()), COT));

    LayerImports.JobStatus done = finished(core.layerFiles().start(without, EDITOR, "core.view", LayerImportPlan.Mode.KEEP_IDS, core.layerFiles().enter(EDITOR)).jobId());

    assertThat(done.deleted()).isEqualTo(1);
    assertThat(core.layerFiles().contents(layerId, EDITOR).objects()).extracting(MapObject::id).containsExactly(first);
  }

  /** SEC-062: a check or an import takes the user's place before the file is read, an import until its job ends. */
  @Test
  void aUsersCheckOrImportHoldsItsPlaceUntilItEnds() throws InterruptedException {
    seed();
    String file = export(layerId);
    var held = core.layerFiles().enter(EDITOR);

    assertThatThrownBy(() -> core.layerFiles().enter(EDITOR)).isInstanceOfSatisfying(LayerFiles.Refused.class,
        e -> assertThat(e.why()).isEqualTo(LayerFiles.Why.BUSY));
    held.release();
    held.release(); // once only
    LayerImports.JobStatus done = finished(core.layerFiles().start(file, EDITOR, "core.view", LayerImportPlan.Mode.COPY,
        core.layerFiles().enter(EDITOR)).jobId());

    assertThat(done.state()).isEqualTo(LayerImports.State.DONE);
    core.layerFiles().enter(EDITOR).release(); // the ended job gave its place back
  }

  /** SEC-062: the edge asks for the rights before it reads a file. */
  @Test
  void aUserWhoMayNotEditTheWorkspaceIsRefusedBeforeTheFile() {
    seed();
    assertThat(core.layerFiles().importRefusal(Requester.user("u-viewer", Set.of()), "core.view"))
        .isEqualTo("changing a layer needs the permission layers.edit");
    assertThat(core.layerFiles().importRefusal(EDITOR, "core.view")).isNull();
    assertThat(core.layerFiles().importRefusal(EDITOR, "nowhere")).isEqualTo("there is no workspace nowhere");
  }

  @Test
  void aRefusedModeAndAnotherUsersJobAreRefused() {
    seed();
    String file = export(layerId);
    Requester.User viewer = Requester.user("u-viewer", Set.of());

    assertThatThrownBy(() -> core.layerFiles().start(file, viewer, "core.view", LayerImportPlan.Mode.COPY, core.layerFiles().enter(viewer)))
        .isInstanceOf(LayerFiles.Refused.class).hasMessage("changing a layer needs the permission layers.edit");
    String job = core.layerFiles().start(file, EDITOR, "core.view", LayerImportPlan.Mode.COPY, core.layerFiles().enter(EDITOR)).jobId();
    assertThat(core.layerFiles().status(job, viewer)).isNull();
  }
}
