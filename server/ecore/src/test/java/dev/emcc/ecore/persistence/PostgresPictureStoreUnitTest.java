package dev.emcc.ecore.persistence;

import static dev.emcc.ecore.persistence.Events.object;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Position;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The parts of the PostgreSQL store that need no database: they run in every build. */
class PostgresPictureStoreUnitTest {

  @Test
  void aMoveLeavesTheComparedFieldsAsTheyWereAndAnythingElseChangesThem() {
    UUID id = UUID.randomUUID();
    MapObjectContent before = object(id, 1).content();
    MapObjectContent moved = object(id, 2).content(); // another place and altitude only

    assertThat(PostgresPictureStore.withoutMove(moved)).isEqualTo(PostgresPictureStore.withoutMove(before));
    MapObjectContent renamed = new MapObjectContent(before.type(), before.dataType(), "another-source", before.time(),
        before.layerId(), before.geometry(), before.symbol(), before.style(), before.properties(), before.label(),
        before.extensions());
    assertThat(PostgresPictureStore.withoutMove(renamed)).isNotEqualTo(PostgresPictureStore.withoutMove(before));
  }

  @Test
  void everyGeometryTypeCanBeCompared() {
    // Spike S8: a stand-in point made the model refuse a multipoint; the comparison builds no content.
    MapObjectContent multipoint = new MapObjectContent("core.multipoint", MapObjectContent.GENERAL, MapObjectContent.MANUAL,
        null, Events.OBJECT_LAYER, new Geometry.MultiPoint(List.of(Position.of(15, 60), Position.of(16, 61))),
        object(UUID.randomUUID(), 1).content().symbol(), null, null, Events.LABEL, dev.emcc.sdk.model.Extensions.empty());

    assertThat(PostgresPictureStore.withoutMove(multipoint)).isNotNull();
  }

  @Test
  void aFailedBatchIsLoggedWithoutItsStatement() {
    BatchUpdateException batch = new BatchUpdateException("Batch entry 0 insert into s.events values ('{\"secret\":1}') was aborted",
        new int[0]);
    batch.setNextException(new SQLException("ERROR: the database is shutting down\n  Where: somewhere"));

    String text = PostgresPictureStore.shortly(batch);

    assertThat(text).isEqualTo("SQLException: ERROR: the database is shutting down").doesNotContain("secret");
  }

  @Test
  void onlyPlainNamesGoIntoTheUrlAndTheSql() {
    PostgresSettings ok = new PostgresSettings("127.0.0.1", 15434, "emcc", "emcc", "not-shown-pw", "emcc");
    assertThat(ok.url()).isEqualTo("jdbc:postgresql://127.0.0.1:15434/emcc");
    assertThat(new PostgresSettings("::1", 5432, "emcc", "emcc", "x", "emcc").url()).isEqualTo("jdbc:postgresql://[::1]:5432/emcc");

    assertThatThrownBy(() -> new PostgresSettings("127.0.0.1", 5432, "emcc?sslmode=disable", "emcc", "x", "emcc"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PostgresSettings("db/evil", 5432, "emcc", "emcc", "x", "emcc"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new PostgresSettings("127.0.0.1", 5432, "emcc", "emcc", "x", "Emcc; drop"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThat(ok.toString()).doesNotContain("not-shown-pw").contains("emcc@127.0.0.1:15434/emcc");
  }

  /** ADR-0068 point 3: with PostgreSQL chosen, a database that cannot be reached refuses the start and says why. */
  @Test
  void aDatabaseThatCannotBeReachedRefusesTheStart(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
    int closed;
    try (java.net.ServerSocket s = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
      closed = s.getLocalPort(); // free again once closed: nothing listens there
    }
    PostgresSettings away = new PostgresSettings("127.0.0.1", closed, "emcc", "emcc", "not-shown-pw", "emcc");
    PictureStoreChoice choice = PictureStoreChoice.postgres(away);
    dev.emcc.ecore.json.ModelJson json = new dev.emcc.ecore.json.ModelJson();
    java.time.Clock clock = java.time.Clock.systemUTC();

    assertThatThrownBy(() -> PictureStores.open(choice, dir, json, clock)) // the copy in's check comes first
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("emcc@127.0.0.1:" + closed + "/emcc (schema emcc) cannot be read: Connection to 127.0.0.1:" + closed + " refused")
        .message().doesNotContain("not-shown-pw");
    try (PictureStore store = new PostgresPictureStore(away, json, clock)) { // the start's load
      assertThatThrownBy(store::load).isInstanceOf(IllegalStateException.class).hasMessageContaining("cannot be read");
    }
  }

  @Test
  void theNumberedStepsGoOnFromVersionOneWithoutAGap() {
    PostgresPictureStore.SchemaStep two = new PostgresPictureStore.SchemaStep(2, "two", s -> List.of());
    PostgresPictureStore.SchemaStep three = new PostgresPictureStore.SchemaStep(3, "three", s -> List.of());
    assertThat(PostgresPictureStore.schemaVersion(List.of())).isEqualTo(1);
    assertThat(PostgresPictureStore.schemaVersion(List.of(two, three))).isEqualTo(3);
    assertThatThrownBy(() -> PostgresPictureStore.schemaVersion(List.of(three))).hasMessageContaining("does not follow version 1");
    assertThatThrownBy(() -> PostgresPictureStore.schemaVersion(List.of(two, two))).hasMessageContaining("does not follow version 2");
    assertThat(PostgresPictureStore.SCHEMA_VERSION).as("M12 has one numbered step: day partitions are UTC days").isEqualTo(2);
  }
}
