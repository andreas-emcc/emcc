package dev.emcc.ecore.history;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import dev.emcc.ecore.persistence.PostgresSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import tools.jackson.databind.JsonNode;

/**
 * A schema of its own in a real PostgreSQL for one test, dropped when the test closes it. The test
 * is skipped unless {@code -Demc2.test.postgres=<file>} names a credentials file with {@code host},
 * {@code port}, {@code database}, {@code user} and {@code password} (the ESA's {@code
 * postgres.json}), as for {@code PostgresPictureStoreTest}.
 */
final class TestDatabase implements AutoCloseable {

  static final ModelJson JSON = new ModelJson();

  final PostgresSettings settings;
  /** The schema's name, for statements. */
  final String s;

  private TestDatabase(PostgresSettings settings) {
    this.settings = settings;
    this.s = settings.schema();
  }

  static TestDatabase open() throws Exception {
    String file = System.getProperty("emc2.test.postgres");
    Assumptions.assumeTrue(file != null && !file.isBlank(), "no -Demc2.test.postgres: no database to test against");
    JsonNode c = JSON.parse(Files.readString(Path.of(file)));
    return new TestDatabase(new PostgresSettings(c.get("host").asString(), c.get("port").asInt(), c.get("database").asString(),
        c.get("user").asString(), c.get("password").asString(),
        "t_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toLowerCase(Locale.ROOT)));
  }

  /** A connection of the test's own, in autocommit, with UTC as its time zone. */
  Connection connect() throws SQLException {
    Connection c = PostgresPictureStore.connect(settings, "emcc-test");
    try (Statement st = c.createStatement()) {
      st.execute("set time zone 'UTC'");
    }
    return c;
  }

  void sql(String... statements) throws SQLException {
    try (Connection c = connect(); Statement st = c.createStatement()) {
      for (String statement : statements) {
        st.execute(statement);
      }
    }
  }

  long longOf(String query) throws SQLException {
    try (Connection c = connect(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(query)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  /** The first column of every row, as text. */
  List<String> texts(String query) throws SQLException {
    List<String> out = new ArrayList<>();
    try (Connection c = connect(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(query)) {
      while (rs.next()) {
        out.add(rs.getString(1));
      }
    }
    return out;
  }

  @Override
  public void close() throws SQLException {
    sql("drop schema if exists " + s + " cascade");
  }
}
