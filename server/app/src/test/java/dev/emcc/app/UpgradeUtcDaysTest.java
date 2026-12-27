package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.FileStore;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import dev.emcc.ecore.persistence.PostgresSettings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The upgrade from M11 with the picture in PostgreSQL meets schema step 2, "day partitions are UTC days" (owner AUZ B,
 * 2026-12-13): the dry run reports what the step will repair, the upgrade asks for the backup with {@code pg_dump}, and
 * the tool itself changes nothing in the database. Against a real PostgreSQL ({@code -Demc2.test.postgres}), with a
 * database shaped as M11 left it on a server in Sweden.
 */
class UpgradeUtcDaysTest {

  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T10:15:30Z"), ZoneOffset.UTC);
  private static final ModelJson JSON = new ModelJson();

  @TempDir
  Path root;
  private Path old;
  private Path now;
  private final TimeZone zoneBefore = TimeZone.getDefault();
  private PostgresSettings database;
  private String password;
  private final ByteArrayOutputStream printed = new ByteArrayOutputStream();

  @BeforeEach
  void anM11InstallationInSweden() throws Exception {
    String file = System.getProperty("emc2.test.postgres");
    Assumptions.assumeTrue(file != null && !file.isBlank(), "no -Demc2.test.postgres: no database to test against");
    var c = JSON.parse(Files.readString(Path.of(file)));
    password = c.get("password").asString();
    database = new PostgresSettings(c.get("host").asString(), c.get("port").asInt(), c.get("database").asString(),
        c.get("user").asString(), password, "u_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Stockholm"));
    String s = database.schema();
    // The tables, then M11's shape: schema version 1, its two days as days of the server's zone (M11's own statement,
    // read in the session's zone), and a change of the hour before UTC midnight, which found no day
    try (PostgresPictureStore store = new PostgresPictureStore(database, JSON, Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"),
        ZoneOffset.UTC))) {
      store.load();
    }
    for (int day = 10; day <= 10 + PostgresPictureStore.DAYS_AHEAD; day++) { // this release's days ahead: M11 made two, its way
      sql("drop table " + s + ".events_202612" + day);
    }
    sql("update " + s + ".store_state set schema_version = 1",
        "create table " + s + ".events_20261210 partition of " + s + ".events for values from ('2026-12-10') to ('2026-12-11')",
        "create table " + s + ".events_20261211 partition of " + s + ".events for values from ('2026-12-11') to ('2026-12-12')",
        "insert into " + s + ".events (seq, at, entity, op, id, version, move_only, meta, state) values (1, '2026-12-11T23:30:00Z', "
            + "'O', 'C', gen_random_uuid(), 1, false, '{}', '{}')");
    assertThat(longOf("select count(*) from " + s + ".events_default")).isEqualTo(1);

    old = root.resolve("emcc-M11");
    now = root.resolve("emcc-M12");
    String plugin = "{\"id\": \"p1\", \"name\": \"Test plugin\", \"version\": \"0.1.0\", \"sdkVersion\": \"^1.0.0\", \"kind\": \"general\", "
        + "\"server\": {\"entryClass\": \"test.Plugin\"}}";
    write(old.resolve("version.properties"), "emcc.version=M11\nemcc.build.date=2026-12-01\n");
    write(old.resolve("settings/emcc.properties"), "emc2.picture.store=postgresql\n"
        + "emc2.picture.postgresql.host=" + database.host() + "\n" + "emc2.picture.postgresql.port=" + database.port() + "\n"
        + "emc2.picture.postgresql.database=" + database.database() + "\n" + "emc2.picture.postgresql.user=" + database.user() + "\n"
        + "emc2.picture.postgresql.schema=" + s + "\n");
    new FileStore(old.resolve("data"), JSON).load();
    write(old.resolve("plugins/p1/plugin.json"), plugin);
    write(now.resolve("version.properties"), "emcc.version=M12\nemcc.build.date=2026-12-20\n");
    write(now.resolve("settings/emcc.properties"), "# The HTTP port.\n# server.port=8080\n");
    write(now.resolve("plugins/p1/plugin.json"), plugin);
  }

  @AfterEach
  void dropTheSchema() throws SQLException {
    if (database != null) {
      sql("drop schema if exists " + database.schema() + " cascade");
    }
    TimeZone.setDefault(zoneBefore);
  }

  private int upgrade(boolean check, boolean backupDone) {
    printed.reset();
    return new Upgrade(new UpgradeTest.FakeSystem(), CLOCK, Map.of("EMC2_PICTURE_POSTGRESQL_PASSWORD", password),
        new PrintStream(printed, true, StandardCharsets.UTF_8)).run(new Upgrade.Options(old, now, check, backupDone));
  }

  private String printed() {
    return printed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
  }

  @Test
  void theDryRunReportsTheDaysTheStepWillRepairAndThatABackupWillBeAsked() throws SQLException {
    int code = upgrade(true, false);

    assertThat(code).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(printed()).contains("schema version 1").contains("Its event table has 2 day partitions made as a day of this server's "
        + "time zone, not as the UTC day of its name, and 1 event outside every day (in events_default).")
        .contains("brings every day to its UTC day").contains("(schema step 2)")
        .contains("steps 2 (day partitions are UTC days)): the upgrade asks for a backup with pg_dump.").doesNotContain(password);
    assertTheDatabaseIsAsM11LeftIt();
  }

  @Test
  void withoutTheBackupTheUpgradeStopsBeforeAnythingIsWrittenAndWithItGoesOn() throws SQLException {
    int refused = upgrade(false, false);

    assertThat(refused).as(printed()).isNotEqualTo(Upgrade.OK);
    assertThat(printed()).contains("back the database up with pg_dump first").contains("--backup-done");
    assertThat(now.resolve("data")).doesNotExist();
    assertTheDatabaseIsAsM11LeftIt();

    int done = upgrade(false, true);

    assertThat(done).as(printed()).isEqualTo(Upgrade.OK);
    assertThat(printed()).contains("The database's backup with pg_dump is confirmed (steps 2 (day partitions are UTC days) run at the "
        + "new release's first start).");
    assertTheDatabaseIsAsM11LeftIt(); // the tool changes nothing in it: the step is the first start's
  }

  private void assertTheDatabaseIsAsM11LeftIt() throws SQLException {
    String s = database.schema();
    assertThat(longOf("select schema_version from " + s + ".store_state")).isEqualTo(1);
    assertThat(longOf("select count(*) from " + s + ".events_default")).isEqualTo(1);
    assertThat(longOf("select count(*) from pg_inherits where inhparent = '" + s + ".events'::regclass")).isEqualTo(3);
    assertThat(longOf("select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + s
        + "' and c.relname like 'events\\_step2%'")).isZero();
  }

  private void sql(String... statements) throws SQLException {
    try (Connection c = PostgresPictureStore.connect(database, "emcc-test"); Statement st = c.createStatement()) {
      for (String statement : statements) {
        st.execute(statement);
      }
    }
  }

  private long longOf(String query) throws SQLException {
    try (Connection c = PostgresPictureStore.connect(database, "emcc-test"); Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(query)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
