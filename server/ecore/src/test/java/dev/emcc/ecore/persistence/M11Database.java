package dev.emcc.ecore.persistence;

import dev.emcc.ecore.json.ModelJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Assumptions;
import tools.jackson.databind.JsonNode;

/**
 * A picture database as M11 made and wrote it, in a schema of its own in a real PostgreSQL, for the tests of schema step 2
 * ({@link UtcDayPartitions}). M11's tables are schema version 1; its day partitions are made with M11's own statement, a
 * day's bounds as date strings, on a connection whose time zone is the JVM's at {@link #open()}, as the JDBC driver sets
 * it: so they are days of that zone. A write does what M11's store did: the partition of the event's UTC date first, then
 * the row, which PostgreSQL puts where its time belongs.
 *
 * <p>Skipped unless {@code -Demc2.test.postgres=<file>} names a credentials file (the ESA's {@code postgres.json}).
 */
public final class M11Database implements AutoCloseable {

  public static final ModelJson JSON = new ModelJson();
  private static final UUID[] OBJECTS = {UUID.fromString("0199b2c4-1111-7000-8000-000000000001"),
      UUID.fromString("0199b2c4-1111-7000-8000-000000000002"), UUID.fromString("0199b2c4-1111-7000-8000-000000000003")};

  public final PostgresSettings settings;
  /** The schema's name, for statements. */
  public final String s;
  private final Connection server;
  private final Connection utc;
  /** The days M11's store knows it has made, as its own set. */
  private final Set<LocalDate> made = new HashSet<>();
  private long seq;
  private @Nullable String refusal;
  /** M11's buffer holds a change whose partition was refused: it is tried again for ever, and nothing after it is written. */
  private boolean stuck;

  private M11Database(PostgresSettings settings) throws SQLException {
    this.settings = settings;
    this.s = settings.schema();
    // M11's tables: schema version 1, no step and no addition. The store makes its clock's today and the days ahead, which
    // M11 would have made its own way, two of them: they are dropped, and start() makes M11's.
    try (PostgresPictureStore store = new PostgresPictureStore(settings, JSON, Clock.fixed(Instant.parse("2020-01-01T12:00:00Z"),
        ZoneOffset.UTC), List.of(), List.of())) {
      store.load();
    }
    server = PostgresPictureStore.connect(settings, "emcc-test-m11");
    utc = PostgresPictureStore.connect(settings, "emcc-test");
    try (Statement st = utc.createStatement()) {
      st.execute("set time zone 'UTC'");
      for (int day = 1; day <= 1 + PostgresPictureStore.DAYS_AHEAD; day++) {
        st.execute("drop table " + s + ".events_2020010" + day);
      }
    }
  }

  /** A new M11 database; its partitions will be days of the JVM's time zone as it is now. */
  public static M11Database open() throws Exception {
    String file = System.getProperty("emc2.test.postgres");
    Assumptions.assumeTrue(file != null && !file.isBlank(), "no -Demc2.test.postgres: no database to test against");
    JsonNode c = JSON.parse(Files.readString(Path.of(file)));
    return new M11Database(new PostgresSettings(c.get("host").asString(), c.get("port").asInt(), c.get("database").asString(),
        c.get("user").asString(), c.get("password").asString(),
        "t_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toLowerCase(Locale.ROOT)));
  }

  /** M11's start at {@code now}: today's partition and tomorrow's. False when it was refused, as M11's start then was. */
  public boolean start(Instant now) throws SQLException {
    LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
    boolean started = partition(today) && partition(today.plusDays(1));
    stuck = !started; // a stop loses the buffer, so a start that works writes again
    return started;
  }

  /**
   * M11's write of one saved change at {@code at}: the partition of its UTC date, then the row. False when the partition
   * was refused: M11's write failed then, the change stayed in its buffer, and every later write failed with it.
   */
  public boolean write(Instant at) throws SQLException {
    if (stuck || !partition(LocalDate.ofInstant(at, ZoneOffset.UTC))) {
      stuck = true;
      return false;
    }
    try (PreparedStatement ps = server.prepareStatement("insert into " + s + ".events (seq, at, entity, op, id, version, move_only, "
        + "meta, state) values (?, ?, 'O', 'U', ?, ?, true, '{\"by\": {\"plugin\": \"simulator\"}}'::jsonb, jsonb_build_object('seq', ?))")) {
      seq++;
      ps.setLong(1, seq);
      ps.setTimestamp(2, Timestamp.from(at));
      ps.setObject(3, OBJECTS[(int) (seq % OBJECTS.length)]);
      ps.setLong(4, seq + 1);
      ps.setLong(5, seq);
      ps.executeUpdate();
    }
    return true;
  }

  /**
   * A change every half hour from {@code from} for {@code duration}, after M11's start at {@code from}. Returns how many
   * were written; the rest were refused.
   */
  public int run(Instant from, Duration duration) throws SQLException {
    start(from);
    int written = 0;
    for (Instant at = from; at.isBefore(from.plus(duration)); at = at.plus(Duration.ofMinutes(30))) {
      if (write(at)) {
        written++;
      }
    }
    return written;
  }

  /** M11's own statement for a day's partition: the bounds as date strings, read in the session's time zone. */
  private boolean partition(LocalDate day) throws SQLException {
    if (made.contains(day)) {
      return true;
    }
    try (Statement st = server.createStatement()) {
      st.execute("create table if not exists " + s + ".events_" + day.toString().replace("-", "") + " partition of " + s
          + ".events for values from ('" + day + "') to ('" + day.plusDays(1) + "')");
      made.add(day);
      return true;
    } catch (SQLException e) {
      refusal = e.getSQLState();
      return false;
    }
  }

  /** The SQLSTATE of the last refused partition, or null when none was. */
  public @Nullable String refusal() {
    return refusal;
  }

  /** How many changes were written. */
  public long written() {
    return seq;
  }

  public void sql(String... statements) throws SQLException {
    try (Statement st = utc.createStatement()) {
      for (String statement : statements) {
        st.execute(statement);
      }
    }
  }

  public long longOf(String query) throws SQLException {
    try (Statement st = utc.createStatement(); ResultSet rs = st.executeQuery(query)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  /** The first column of every row, as text, read with UTC as the session's time zone. */
  public List<String> texts(String query) throws SQLException {
    List<String> out = new ArrayList<>();
    try (Statement st = utc.createStatement(); ResultSet rs = st.executeQuery(query)) {
      while (rs.next()) {
        out.add(rs.getString(1));
      }
    }
    return out;
  }

  /** Every event as "seq digest", in order: the same before and after a repair. */
  public List<String> events() throws SQLException {
    return texts("select e.seq || ' ' || md5(row(e.seq, e.at, e.entity, e.op, e.id, e.version, e.move_only, e.meta, e.state)::text) "
        + "from " + s + ".events e order by e.seq");
  }

  /** Every partition of the event table as "name bounds", in the order of their names. */
  public List<String> partitions() throws SQLException {
    return texts("select c.relname || ' ' || pg_get_expr(c.relpartbound, c.oid) from pg_inherits i join pg_class c on c.oid = i.inhrelid "
        + "where i.inhparent = '" + s + ".events'::regclass order by 1");
  }

  @Override
  public void close() throws SQLException {
    try (Statement st = utc.createStatement()) {
      st.execute("drop schema if exists " + s + " cascade");
    } finally {
      server.close();
      utc.close();
    }
  }
}
