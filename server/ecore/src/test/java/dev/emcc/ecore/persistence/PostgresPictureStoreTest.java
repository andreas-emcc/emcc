package dev.emcc.ecore.persistence;

import static dev.emcc.ecore.persistence.Events.layerCreated;
import static dev.emcc.ecore.persistence.Events.object;
import static dev.emcc.ecore.persistence.Events.objectCreated;
import static dev.emcc.ecore.persistence.Events.objectDeleted;
import static dev.emcc.ecore.persistence.Events.objectUpdated;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.store.PictureSnapshot;
import dev.emcc.ecore.store.PictureState;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.Operation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The PostgreSQL picture store against a real database (ADR-0068). Skipped unless {@code
 * -Demc2.test.postgres=<file>} names a credentials file with {@code host}, {@code port}, {@code
 * database}, {@code user} and {@code password} (the ESA's {@code postgres.json}). Each test uses a
 * schema of its own and drops it.
 */
class PostgresPictureStoreTest {

  private static final ModelJson JSON = new ModelJson();
  private PostgresSettings settings;

  @BeforeEach
  void settings() throws Exception {
    String file = System.getProperty("emc2.test.postgres");
    Assumptions.assumeTrue(file != null && !file.isBlank(), "no -Demc2.test.postgres: no database to test against");
    JsonNode c = JSON.parse(Files.readString(Path.of(file)));
    settings = new PostgresSettings(c.get("host").asString(), c.get("port").asInt(), c.get("database").asString(),
        c.get("user").asString(), c.get("password").asString(),
        "t_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toLowerCase(Locale.ROOT));
  }

  @AfterEach
  void dropSchema() throws SQLException {
    if (settings != null) {
      sql("drop schema if exists " + settings.schema() + " cascade");
    }
  }

  private PostgresPictureStore store() {
    return new PostgresPictureStore(settings, JSON, Clock.systemUTC());
  }

  @Test
  void anEmptyDatabaseHoldsAnEmptyPictureWithItsTables() throws SQLException {
    try (PostgresPictureStore store = store()) {
      assertThat(store.load().snapshot()).isEqualTo(PictureSnapshot.empty());
      assertThat(store.isEmpty()).isTrue();
    }
    assertThat(longOf("select schema_version from " + settings.schema() + ".store_state")).isEqualTo(PostgresPictureStore.SCHEMA_VERSION);
  }

  @Test
  void theCurrentStateAndTheEventsSurviveARestart() throws SQLException {
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    List<ChangeEvent> events = List.of(layerCreated(1), objectCreated(2, a), objectCreated(3, b), objectUpdated(4, a, 2),
        objectDeleted(5, b, 1));
    PictureState expected = new PictureState();
    events.forEach(expected::apply);
    try (PostgresPictureStore store = store()) {
      store.load();
      events.forEach(store::append);
      assertThat(store.backlog()).isEqualTo(5);
      store.flush();
      assertThat(store.backlog()).isZero();
      assertThat(store.compacts()).isFalse();
    }

    try (PostgresPictureStore store = store()) {
      PictureStore.Stored stored = store.load();
      assertThat(stored.journal()).isEmpty();
      assertThat(stored.snapshot()).isEqualTo(expected.snapshot());
      assertThat(stored.snapshot().sequenceNo()).isEqualTo(5);
    }
    assertThat(longOf("select count(*) from " + settings.schema() + ".events")).isEqualTo(5);
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where state is null")).isEqualTo(1);
    // The events' other fields beside the columns and the state: together they are the whole event, with nothing twice.
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where meta ? 'requestId' and meta ? 'by'"))
        .isEqualTo(5);
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where meta ?| array['state', 'sequenceNo', "
        + "'entityId', 'version', 'at', 'operation', 'entityType']")).isZero();
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where meta ? 'label'")).isEqualTo(1); // the delete
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where meta ? 'previousVersion'")).isEqualTo(2);
  }

  @Test
  void anUpdateThatOnlyMovesIsMarkedSoAndOthersAreNot() throws SQLException {
    UUID a = UUID.randomUUID();
    MapObject renamed = object(a, 3);
    renamed = new MapObject(a, 3, new dev.emcc.sdk.model.MapObjectContent(renamed.content().type(), renamed.content().dataType(),
        "another-source", renamed.content().time(), renamed.content().layerId(), renamed.content().geometry(),
        renamed.content().symbol(), renamed.content().style(), renamed.content().properties(), renamed.content().label(),
        renamed.content().extensions()), renamed.meta());
    ChangeEvent notAMove = new ChangeEvent(4, UUID.randomUUID(), EntityType.OBJECT, Operation.UPDATE, a, 3, 2L, null, renamed,
        Events.LABEL, Events.AT, Events.BY);
    try (PostgresPictureStore store = store()) {
      store.load();
      store.append(objectCreated(1, a));
      store.flush();
      store.append(objectUpdated(2, a, 2)); // geometry only: a move, in a later batch than its create
      store.append(notAMove);
      store.flush();
    }
    assertThat(longOf("select seq from " + settings.schema() + ".events where move_only")).isEqualTo(2);
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where move_only")).isEqualTo(1);
  }

  @Test
  void aPointWhereLatitudeIsNotLongitudeIsKeptAsGeographyUnchanged() throws SQLException {
    UUID a = UUID.randomUUID();
    try (PostgresPictureStore store = store()) {
      store.load();
      store.append(objectCreated(1, a)); // at 15.01 E, 60.001 N (Events.object)
      store.flush();
    }
    try (Connection c = connect(); Statement st = c.createStatement();
        ResultSet rs = st.executeQuery("select public.st_x(geog::public.geometry), public.st_y(geog::public.geometry) from "
            + settings.schema() + ".objects")) {
      rs.next();
      assertThat(rs.getDouble(1)).isEqualTo(15.01);
      assertThat(rs.getDouble(2)).isEqualTo(60.001);
    }
  }

  @Test
  void theCopyInKeepsVersionsWritesCreateEventsAndRefusesADatabaseThatIsNotEmpty() throws SQLException {
    PictureState picture = new PictureState();
    UUID a = UUID.randomUUID();
    List.of(layerCreated(1), objectCreated(2, a), objectUpdated(3, a, 2), objectUpdated(4, a, 3)).forEach(picture::apply);
    PictureSnapshot files = picture.snapshot();
    Instant at = Instant.now();

    try (PostgresPictureStore store = store()) {
      store.load();
      assertThat(store.copyIn(files, at, read -> {}).sequenceNo()).isEqualTo(6); // after the snapshot's 4: one layer and one object
      assertThatThrownBy(() -> store.copyIn(files, at, read -> {})).isInstanceOf(IllegalStateException.class).hasMessageContaining("not empty");
    }
    try (PostgresPictureStore store = store()) {
      PictureSnapshot stored = store.load().snapshot();
      assertThat(stored.layers()).isEqualTo(files.layers());
      assertThat(stored.objects()).isEqualTo(files.objects());
      assertThat(stored.objects().getFirst().version()).isEqualTo(3);
      assertThat(stored.sequenceNo()).isEqualTo(6);
    }
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where op = 'C' and meta ? 'copiedIn'")).isEqualTo(2);
  }

  @Test
  void aWriteThatFailsKeepsTheChangesAndWritesThemLater() throws SQLException {
    UUID a = UUID.randomUUID();
    try (PostgresPictureStore store = store()) {
      store.load();
      store.append(objectCreated(1, a));
      store.flush();
      // The connection breaks: the store's session is ended from outside.
      sql("select pg_terminate_backend(" + store.backendPid() + ")"); // this store's session only
      store.append(objectUpdated(2, a, 2));
      store.flush();
      assertThat(store.backlog()).isEqualTo(1);
      for (int i = 0; i < 3 && store.backlog() > 0; i++) {
        store.flush(); // the first pause is one flush
      }
      assertThat(store.backlog()).isZero();
      assertThat(store.takeStats().failedWrites).isEqualTo(1);
    }
    try (PostgresPictureStore store = store()) {
      List<MapObject> objects = new ArrayList<>(store.load().snapshot().objects());
      assertThat(objects).extracting(MapObject::version).containsExactly(2L);
    }
    assertThat(longOf("select count(*) from " + settings.schema() + ".events where move_only")).isEqualTo(1);
  }

  @Test
  void bothCopiesGoOnlyIntoAnEmptyStoreAndLeaveTheSourceAsItWas(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
    Path files = dir.resolve("files");
    UUID a = UUID.randomUUID();
    try (FileStore store = new FileStore(files, JSON)) {
      store.load();
      List.of(layerCreated(1), objectCreated(2, a), objectUpdated(3, a, 2)).forEach(store::append);
    }
    byte[] journal = Files.readAllBytes(files.resolve(FileStore.JOURNAL));

    // In: an empty database gets the file store's picture.
    try (PictureStore store = PictureStores.open(PictureStoreChoice.postgres(settings), files, JSON, Clock.systemUTC())) {
      assertThat(store).isInstanceOf(PostgresPictureStore.class);
      assertThat(store.load().snapshot().objects()).extracting(MapObject::version).containsExactly(2L);
    }
    assertThat(Files.readAllBytes(files.resolve(FileStore.JOURNAL))).isEqualTo(journal);

    // Back: an empty file store gets the database's picture; one that is not empty is left alone.
    Path back = dir.resolve("back");
    try (PictureStore store = PictureStores.open(PictureStoreChoice.filesCopiedBackFrom(settings), back, JSON, Clock.systemUTC())) {
      assertThat(store.load().snapshot().objects()).extracting(MapObject::version).containsExactly(2L);
    }
    try (PictureStore store = PictureStores.open(PictureStoreChoice.filesCopiedBackFrom(settings), files, JSON, Clock.systemUTC())) {
      store.load();
    }
    assertThat(Files.readAllBytes(files.resolve(FileStore.JOURNAL))).isEqualTo(journal);
    assertThat(longOf("select count(*) from " + settings.schema() + ".events")).isEqualTo(2); // the copy in's creates only
  }

  /** C3 (F11): the copy in is compared before its commit, so a mismatch leaves the database empty. */
  @Test
  void aCopyInThatDoesNotMatchLeavesTheDatabaseEmpty() throws SQLException {
    PictureState picture = new PictureState();
    UUID a = UUID.randomUUID();
    Instant at = Instant.now().plus(java.time.Duration.ofDays(3)); // a partition that the rollback must undo too
    List.of(layerCreated(1), objectCreated(2, a)).forEach(picture::apply);
    PictureSnapshot files = picture.snapshot();

    try (PostgresPictureStore store = store()) {
      store.load();
      assertThatThrownBy(() -> store.copyIn(files, at, read -> {
        assertThat(read.objects()).hasSize(1); // the check sees the copy, inside its transaction
        throw new IllegalStateException("does not match");
      })).hasMessage("does not match");
      assertThat(store.isEmpty()).isTrue();
      // The same store copies again once the check passes, the rolled-back partition made anew.
      assertThat(store.copyIn(files, at, read -> {}).objects()).hasSize(1);
    }
    assertThat(longOf("select count(*) from " + settings.schema() + ".events")).isEqualTo(2);
  }

  /** C3: a copy back that does not match leaves no picture in the file store. */
  @Test
  void aCopyBackThatDoesNotMatchLeavesNoFiles(@org.junit.jupiter.api.io.TempDir Path dir) throws SQLException {
    try (PostgresPictureStore store = store()) {
      store.load();
      store.append(layerCreated(1));
      store.flush();
    }
    Path back = dir.resolve("back");
    assertThatThrownBy(() -> PictureStores.copyBack(settings, back, JSON, Clock.systemUTC(), (database, copied) -> {
      assertThat(copied.layers()).hasSize(1);
      throw new IllegalStateException("does not match");
    })).hasMessage("does not match");
    assertThat(back.resolve(FileStore.SNAPSHOT)).doesNotExist();
    assertThat(back.resolve(FileStore.JOURNAL)).doesNotExist();
  }

  /** Spike S8: one batch of thousands of rows stalled the driver; they are sent in chunks. */
  @Test
  void aLargeBurstIsWrittenInOneFlush() throws SQLException {
    int count = 12_000;
    try (PostgresPictureStore store = store()) {
      store.load();
      for (int i = 1; i <= count; i++) {
        store.append(objectCreated(i, UUID.randomUUID()));
      }
      store.flush();
      assertThat(store.backlog()).isZero();
    }
    assertThat(longOf("select count(*) from " + settings.schema() + ".objects")).isEqualTo(count);
    assertThat(longOf("select count(*) from " + settings.schema() + ".events")).isEqualTo(count);
  }

  /** The review's F1: a stop during the pause after a failed write still writes what waits. */
  @Test
  void theStopWritesTheBacklogAtOnceAfterAFailedWrite() throws SQLException {
    UUID a = UUID.randomUUID();
    PostgresPictureStore store = store();
    store.load();
    store.append(objectCreated(1, a));
    store.flush();
    sql("select pg_terminate_backend(" + store.backendPid() + ")"); // this store's session only
    store.append(objectUpdated(2, a, 2));
    store.flush(); // fails: the next try waits a flush
    assertThat(store.backlog()).isEqualTo(1);

    store.close();

    assertThat(longOf("select version from " + settings.schema() + ".objects")).isEqualTo(2);
  }

  /** The review's F7: an object made and changed in one batch keeps its place in the picture. */
  @Test
  void anEntityMadeAndChangedInOneBatchKeepsItsPlace() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    try (PostgresPictureStore store = store()) {
      store.load();
      List.of(objectCreated(1, first), objectCreated(2, second), objectUpdated(3, first, 2)).forEach(store::append);
      store.flush();
    }
    try (PostgresPictureStore store = store()) {
      assertThat(store.load().snapshot().objects()).extracting(MapObject::id).containsExactly(first, second);
    }
  }

  @Test
  void aNewerSchemaIsRefused() throws SQLException {
    try (PostgresPictureStore store = store()) {
      store.load();
    }
    sql("update " + settings.schema() + ".store_state set schema_version = " + (PostgresPictureStore.SCHEMA_VERSION + 1));
    try (PostgresPictureStore store = store()) {
      assertThatThrownBy(store::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("newer than this server");
    }
  }

  @Test
  void theLayersComeBackInTheirOrder() {
    List<ChangeEvent> events = List.of(layerCreated(1, "b"), layerCreated(2, "a"), layerCreated(3, "c"));
    try (PostgresPictureStore store = store()) {
      store.load();
      events.forEach(store::append);
      store.flush();
    }
    try (PostgresPictureStore store = store()) {
      assertThat(store.load().snapshot().layers()).extracting(Layer::id)
          .containsExactlyElementsOf(events.stream().map(ChangeEvent::entityId).toList());
    }
  }

  // ---- ADR-0076 point 3 (M12 C6): the numbered schema steps -----------------------------------------

  private static final PostgresPictureStore.SchemaStep STEP_2 = new PostgresPictureStore.SchemaStep(2, "a test table",
      s -> List.of("create table " + s + ".step_two (id int primary key)", "insert into " + s + ".step_two values (2)"));

  private PostgresPictureStore store(List<PostgresPictureStore.SchemaStep> steps) {
    return new PostgresPictureStore(settings, JSON, Clock.systemUTC(), steps, List.of());
  }

  @Test
  void aNumberedStepRunsOnceOnAnOlderDatabaseAndSetsItsVersion() throws SQLException {
    UUID a = UUID.randomUUID();
    try (PostgresPictureStore store = store(List.of())) { // a release without the step: version 1
      store.load();
      List.of(layerCreated(1), objectCreated(2, a)).forEach(store::append);
      store.flush();
    }
    try (PostgresPictureStore store = store(List.of(STEP_2))) {
      assertThat(store.load().snapshot().objects()).extracting(o -> o.id()).containsExactly(a);
    }
    assertThat(longOf("select schema_version from " + settings.schema() + ".store_state")).isEqualTo(2);
    assertThat(longOf("select count(*) from " + settings.schema() + ".step_two")).isEqualTo(1);
    try (PostgresPictureStore store = store(List.of(STEP_2))) {
      store.load(); // done already: skipped, so no second row (nor a failed create)
    }
    assertThat(longOf("select count(*) from " + settings.schema() + ".step_two")).isEqualTo(1);
    try (PostgresPictureStore store = store(List.of())) { // the way back without the backup: refused
      assertThatThrownBy(store::load).isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("schema version 2, newer than this server's 1");
    }
  }

  @Test
  void theUpgradesCheckReadsTheDatabaseReadOnlyAndNamesTheStepsToCome() throws SQLException {
    assertThat(store().checkReadOnly()).isEqualTo(new PostgresPictureStore.Checked(false, 0, List.of(), 0, 0, 0, 0));
    assertThat(longOf("select count(*) from information_schema.schemata where schema_name = '" + settings.schema() + "'"))
        .isZero(); // not even the schema is made
    UUID a = UUID.randomUUID();
    try (PostgresPictureStore store = store(List.of())) { // a release without a step: version 1
      store.load();
      List.of(layerCreated(1), objectCreated(2, a)).forEach(store::append);
      store.flush();
    }

    assertThat(store(List.of()).checkReadOnly()).isEqualTo(new PostgresPictureStore.Checked(true, 1, List.of(), 1, 1, 0, 0));
    assertThat(store(List.of(STEP_2)).checkReadOnly().pendingSteps()).containsExactly("2 (a test table)");
    assertThat(longOf("select schema_version from " + settings.schema() + ".store_state")).isEqualTo(1); // no step ran
    assertThat(longOf("select count(*) from information_schema.tables where table_name = 'step_two' and table_schema = '"
        + settings.schema() + "'")).isZero();
  }

  @Test
  void aStepThatFailsLeavesTheVersionAndItsOwnChangesAsTheyWereAndTheStartIsRefused() throws SQLException {
    PostgresPictureStore.SchemaStep broken = new PostgresPictureStore.SchemaStep(3, "a broken step",
        s -> List.of("create table " + s + ".step_three (id int)", "select no_such_function()"));
    try (PostgresPictureStore store = store(List.of(STEP_2, broken))) {
      assertThatThrownBy(store::load).isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("schema step 3 (a broken step) failed").hasMessageContaining("stay at schema version 2");
    }
    assertThat(longOf("select schema_version from " + settings.schema() + ".store_state")).isEqualTo(2);
    assertThat(longOf("select count(*) from " + settings.schema() + ".step_two")).isEqualTo(1);
    assertThat(longOf("select count(*) from pg_tables where schemaname = '" + settings.schema() + "' and tablename = 'step_three'"))
        .isZero();
  }

  @Test
  void anUnnumberedAdditionRunsAtEveryStartWithoutChangingTheVersion() throws SQLException {
    List<java.util.function.Function<String, List<String>>> unnumbered =
        List.of(s -> List.of("create table if not exists " + s + ".side_table (id int)"));
    for (int start = 0; start < 2; start++) {
      try (PostgresPictureStore store = new PostgresPictureStore(settings, JSON, Clock.systemUTC(), List.of(), unnumbered)) {
        store.load();
      }
    }
    assertThat(longOf("select schema_version from " + settings.schema() + ".store_state")).isEqualTo(1);
    assertThat(longOf("select count(*) from pg_tables where schemaname = '" + settings.schema() + "' and tablename = 'side_table'"))
        .isEqualTo(1);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private Connection connect() throws SQLException {
    Properties p = new Properties();
    p.setProperty("user", settings.user());
    p.setProperty("password", settings.password());
    p.setProperty("ApplicationName", "emcc-test");
    return new org.postgresql.Driver().connect(settings.url(), p);
  }

  private void sql(String statement) throws SQLException {
    try (Connection c = connect(); Statement st = c.createStatement()) {
      st.execute(statement);
    }
  }

  private long longOf(String query) throws SQLException {
    try (Connection c = connect(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(query)) {
      rs.next();
      return rs.getLong(1);
    }
  }
}
