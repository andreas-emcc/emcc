package dev.emcc.ecore.history;

import dev.emcc.ecore.history.ThinningPlan.Partition;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import dev.emcc.ecore.persistence.PostgresSettings;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The history worker's database connection and its statements (ADR-0073 points 6, 7 and 9): the
 * second connection, for old partitions only. It reads the event table's day partitions with their
 * real bounds, copies a day's rows to keep into a new table in slices, swaps that table for the
 * day's partition in one short transaction, and keeps the record in {@code history_thinning}.
 *
 * <p>Every statement has a timeout ({@link #STATEMENT_SECONDS}), and a statement that waits for a
 * lock gives up after {@link #LOCK_SECONDS}, so that the swap never stalls the writes. Each method
 * is one transaction; a failed one is rolled back before the exception leaves.
 *
 * <p>Used by one thread at a time, but for {@link #cancelInFlight()}, which reads the connection from the stopping thread:
 * the field is volatile for it.
 */
final class HistoryDatabase implements AutoCloseable {

  /** SQLSTATE lock_not_available: a statement gave up waiting for a lock. */
  static final String LOCK_NOT_AVAILABLE = "55P03";
  /** SQLSTATE query_canceled: the statement timeout, or {@link #cancelInFlight()}. */
  static final String QUERY_CANCELED = "57014";
  /** The longest one statement runs: a slice is sized far below it. */
  static final int STATEMENT_SECONDS = 25;
  /** The longest a statement waits for a lock (point 6: the swap must not stall the writes). */
  static final int LOCK_SECONDS = 2;

  private static final String COLUMNS = "seq, at, entity, op, id, version, move_only, meta, state";

  private final PostgresSettings settings;
  private final String s;
  private volatile @Nullable Connection connection;

  /**
   * What one slice did.
   *
   * @param done whether the day's last row has been read
   * @param last the last object id of the slice; the next slice starts after it
   * @param read the old partition's rows in the slice
   * @param kept the rows of them copied
   */
  record Slice(boolean done, @Nullable UUID last, long read, long kept) {}

  /** The newest run in the record: for the Monitor after a restart. */
  record LastRun(Instant started, Instant ended, int partitions, long rowsRemoved, long bytesFreed) {}

  /** One row of the record: a day brought to a band. */
  record Applied(LocalDate day, int intervalSeconds, Instant at, Instant runStarted, long rowsBefore, long rowsAfter, long bytesBefore,
      long bytesAfter) {}

  HistoryDatabase(PostgresSettings settings) {
    this.settings = settings;
    this.s = settings.schema();
  }

  /** The database, without its password. */
  String settingsText() {
    return settings.toString();
  }

  // ---- Reading ---------------------------------------------------------------------------------

  /**
   * The event table's day partitions, with the bounds the database has for them. A partition whose
   * bounds are not two instants (none of ECore's) is left out, and so never thinned.
   */
  List<Partition> partitions() throws SQLException {
    return inTransaction(c -> {
      List<Partition> found = new ArrayList<>();
      try (PreparedStatement ps = c.prepareStatement("select c.relname, (b.m)[1]::timestamptz, (b.m)[2]::timestamptz "
          + "from pg_inherits i join pg_class c on c.oid = i.inhrelid join pg_class p on p.oid = i.inhparent "
          + "join pg_namespace n on n.oid = c.relnamespace and n.oid = p.relnamespace "
          + "cross join lateral (select regexp_match(pg_get_expr(c.relpartbound, c.oid), "
          + "'^FOR VALUES FROM \\(''([^'']+)''\\) TO \\(''([^'']+)''\\)$') as m) b "
          + "where n.nspname = ? and p.relname = 'events' and c.relname ~ '^events_[0-9]{8}$' and b.m is not null")) {
        ps.setString(1, s);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            String day = rs.getString(1).substring("events_".length());
            found.add(new Partition(LocalDate.of(Integer.parseInt(day.substring(0, 4)), Integer.parseInt(day.substring(4, 6)),
                Integer.parseInt(day.substring(6))), rs.getObject(2, OffsetDateTime.class).toInstant(),
                rs.getObject(3, OffsetDateTime.class).toInstant()));
          }
        }
      }
      return found;
    });
  }

  /** The coarsest interval each day has been thinned to, in seconds. */
  Map<LocalDate, Integer> applied() throws SQLException {
    return inTransaction(c -> {
      Map<LocalDate, Integer> applied = new HashMap<>();
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("select day, max(interval_seconds) from " + s + ".history_thinning group by day")) {
        while (rs.next()) {
          applied.put(rs.getObject(1, LocalDate.class), rs.getInt(2));
        }
      }
      return applied;
    });
  }

  /** The newest run in the record, or null when nothing has been thinned yet. */
  @Nullable LastRun lastRun() throws SQLException {
    return inTransaction(c -> {
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("select run_started, max(applied_at), count(*), sum(rows_before - rows_after), "
              + "sum(bytes_before - bytes_after) from " + s + ".history_thinning "
              + "where run_started = (select max(run_started) from " + s + ".history_thinning) group by run_started")) {
        return rs.next()
            ? new LastRun(rs.getObject(1, OffsetDateTime.class).toInstant(), rs.getObject(2, OffsetDateTime.class).toInstant(),
                rs.getInt(3), rs.getLong(4), rs.getLong(5))
            : null;
      }
    });
  }

  /**
   * The external review's ARK-7 (owner AVB): makes the partitions of {@code today} and the days ahead that are missing, on
   * this connection and in a transaction of its own, so that a write does not make one. Returns how many it made.
   */
  int makeDaysAhead(LocalDate today) throws SQLException {
    return inTransaction(c -> PostgresPictureStore.makeDaysAhead(c, s, today));
  }

  // ---- The copy --------------------------------------------------------------------------------

  /**
   * Drops every half-made copy a stopped run left (point 6): the tables named {@code
   * events_YYYYMMDD_thin}. Returns their names.
   */
  List<String> dropHalfMade() throws SQLException {
    return inTransaction(c -> {
      List<String> names = new ArrayList<>();
      try (PreparedStatement ps = c.prepareStatement("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace "
          + "where n.nspname = ? and c.relkind = 'r' and c.relname ~ '^events_[0-9]{8}_thin$' order by 1")) {
        ps.setString(1, s);
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            names.add(rs.getString(1));
          }
        }
      }
      try (Statement st = c.createStatement()) {
        for (String name : names) {
          st.execute("drop table " + s + "." + name);
        }
      }
      return names;
    });
  }

  /**
   * Makes the empty table a day is copied into, shaped as the event table, with the day's range as
   * a {@code CHECK} (so that attaching it later scans nothing) and the event table's index. Returns
   * the old partition's size in bytes, with its index.
   */
  long begin(Partition p) throws SQLException {
    String copy = p.table() + "_thin";
    return inTransaction(c -> {
      try (Statement st = c.createStatement()) {
        st.execute("drop table if exists " + s + "." + copy);
        st.execute("create table " + s + "." + copy + " (like " + s + ".events, constraint " + copy + "_day check (at >= '"
            + p.from() + "' and at < '" + p.to() + "'))");
        st.execute("create index " + copy + "_id_at_idx on " + s + "." + copy + " (id, at)");
        try (ResultSet rs = st.executeQuery("select pg_total_relation_size('" + s + "." + p.table() + "'::regclass)")) {
          rs.next();
          return rs.getLong(1);
        }
      }
    });
  }

  /**
   * Copies one slice: the rows of the objects that follow {@code after} in the order of their ids,
   * about {@code rows} of them, always every row of an object. Of an object's moves that no user
   * made, the first in each interval is kept, counted from midnight UTC, and the object's first and
   * last move of the day; every other row is kept (ADR-0073 points 2 and 3).
   *
   * @param after the last object id of the slice before; null for the first slice
   */
  Slice copySlice(Partition p, @Nullable UUID after, int rows, int intervalSeconds) throws SQLException {
    String old = s + "." + p.table();
    return inTransaction(c -> {
      UUID upTo = null;
      long read = 0;
      try (PreparedStatement ps = c.prepareStatement("select b.id, (select count(*) from " + old + " o where "
          + (after == null ? "" : "o.id > ? and ") + "o.id <= b.id) from (select id from " + old
          + (after == null ? "" : " where id > ?") + " order by id offset ? limit 1) b")) {
        int i = 1;
        if (after != null) {
          ps.setObject(i++, after);
          ps.setObject(i++, after);
        }
        ps.setInt(i, rows - 1);
        try (ResultSet rs = ps.executeQuery()) {
          if (rs.next()) {
            upTo = rs.getObject(1, UUID.class);
            read = rs.getLong(2);
          }
        }
      }
      if (upTo == null) { // fewer than a slice's rows are left: the day's last slice
        try (PreparedStatement ps = c.prepareStatement("select count(*) from " + old + (after == null ? "" : " where id > ?"))) {
          if (after != null) {
            ps.setObject(1, after);
          }
          try (ResultSet rs = ps.executeQuery()) {
            rs.next();
            read = rs.getLong(1);
          }
        }
        if (read == 0) {
          return new Slice(true, after, 0, 0);
        }
      }
      String range = after == null ? (upTo == null ? "" : " where o.id <= ?") : " where o.id > ?" + (upTo == null ? "" : " and o.id <= ?");
      long kept;
      try (PreparedStatement ps = c.prepareStatement("insert into " + s + "." + p.table() + "_thin (" + COLUMNS + ") "
          + "select " + COLUMNS + " from (select e.*, "
          + "row_number() over (partition by id, thin, day_no, bucket order by at, seq) as nth, "
          + "row_number() over (partition by id, move_only order by at, seq) as from_first, "
          + "row_number() over (partition by id, move_only order by at desc, seq desc) as from_last "
          + "from (select o.*, (o.move_only and (o.meta -> 'by' ->> 'user') is null) as thin, "
          + "floor(extract(epoch from o.at) / 86400) as day_no, floor(mod(extract(epoch from o.at), 86400) / ?) as bucket "
          + "from " + old + " o" + range + ") e) w where not thin or nth = 1 or from_first = 1 or from_last = 1")) {
        int i = 1;
        ps.setInt(i++, intervalSeconds);
        if (after != null) {
          ps.setObject(i++, after);
        }
        if (upTo != null) {
          ps.setObject(i, upTo);
        }
        kept = ps.executeLargeUpdate();
      }
      return new Slice(upTo == null, upTo == null ? after : upTo, read, kept);
    });
  }

  /** The copy's size in bytes, with its index. */
  long copySize(Partition p) throws SQLException {
    return inTransaction(c -> {
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("select pg_total_relation_size('" + s + "." + p.table() + "_thin'::regclass)")) {
        rs.next();
        return rs.getLong(1);
      }
    });
  }

  /**
   * The swap (point 6), in one transaction: the old partition is detached and dropped, the copy
   * takes its name and its place, and the record gets its row. Returns false, with nothing changed,
   * when the locks were not free within {@link #LOCK_SECONDS}: the caller tries again later.
   *
   * <p>{@code DETACH PARTITION … CONCURRENTLY} is not used: PostgreSQL refuses it for a table with
   * a default partition, which the event table has.
   */
  boolean swap(Partition p, Applied row) throws SQLException {
    String table = p.table();
    String copy = table + "_thin";
    try {
      return inTransaction(c -> {
        try (Statement st = c.createStatement()) {
          st.execute("lock table " + s + ".events in access exclusive mode");
          st.execute("alter table " + s + ".events detach partition " + s + "." + table);
          st.execute("drop table " + s + "." + table);
          st.execute("alter table " + s + "." + copy + " rename to " + table);
          st.execute("alter index " + s + "." + copy + "_id_at_idx rename to " + table + "_id_at_idx");
          st.execute("alter table " + s + ".events attach partition " + s + "." + table + " for values from ('" + p.from()
              + "') to ('" + p.to() + "')");
          st.execute("alter table " + s + "." + table + " drop constraint " + copy + "_day");
        }
        record(c, row);
        return true;
      });
    } catch (SQLException e) {
      if (LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
        return false;
      }
      throw e;
    }
  }

  /** A day from which nothing is removed: the copy is dropped, the day stays as it is, and the record says it is at its band. */
  void keepAsItIs(Partition p, Applied row) throws SQLException {
    inTransaction(c -> {
      try (Statement st = c.createStatement()) {
        st.execute("drop table if exists " + s + "." + p.table() + "_thin");
      }
      record(c, row);
      return true;
    });
  }

  /** Drops a day's copy: the swap was given up for this night. */
  void dropCopy(Partition p) throws SQLException {
    inTransaction(c -> {
      try (Statement st = c.createStatement()) {
        st.execute("drop table if exists " + s + "." + p.table() + "_thin");
      }
      return true;
    });
  }

  private void record(Connection c, Applied row) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement("insert into " + s + ".history_thinning (day, interval_seconds, applied_at, "
        + "run_started, rows_before, rows_after, bytes_before, bytes_after) values (?, ?, ?, ?, ?, ?, ?, ?)")) {
      ps.setObject(1, row.day());
      ps.setInt(2, row.intervalSeconds());
      ps.setTimestamp(3, Timestamp.from(row.at()));
      ps.setTimestamp(4, Timestamp.from(row.runStarted()));
      ps.setLong(5, row.rowsBefore());
      ps.setLong(6, row.rowsAfter());
      ps.setLong(7, row.bytesBefore());
      ps.setLong(8, row.bytesAfter());
      ps.executeUpdate();
    }
  }

  // ---- The connection --------------------------------------------------------------------------

  /**
   * Cancels the statement in flight on this connection, whichever it is: for a stop, from any thread. That statement then
   * fails with {@link #QUERY_CANCELED}. The driver sends the request over a connection of its own; with no statement in
   * flight it does nothing.
   */
  void cancelInFlight() {
    Connection c = connection;
    if (c != null) {
      try {
        c.unwrap(org.postgresql.PGConnection.class).cancelQuery();
      } catch (SQLException ignored) {
        // already done, or the connection is gone
      }
    }
  }

  /** The server process of this connection's session, for tests that end it from outside. */
  int backendPid() throws SQLException {
    return inTransaction(c -> {
      try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("select pg_backend_pid()")) {
        rs.next();
        return rs.getInt(1);
      }
    });
  }

  private interface Work<T> {
    T in(Connection c) throws SQLException;
  }

  /** One transaction; a failure rolls it back, and drops the connection when the roll back fails too. */
  private <T> T inTransaction(Work<T> work) throws SQLException {
    Connection c = connection();
    try {
      T result = work.in(c);
      c.commit();
      return result;
    } catch (SQLException | RuntimeException e) {
      try {
        c.rollback();
      } catch (SQLException r) {
        e.addSuppressed(r);
        close();
      }
      throw e;
    }
  }

  private Connection connection() throws SQLException {
    Connection c = connection;
    if (c != null) {
      return c;
    }
    c = PostgresPictureStore.connect(settings, "emcc-history");
    try (Statement st = c.createStatement()) {
      c.setAutoCommit(false);
      // UTC, so that the partitions' bounds read and written here are the same instants whatever the server's zone
      st.execute("set time zone 'UTC'");
      st.execute("set statement_timeout = '" + STATEMENT_SECONDS + "s'");
      st.execute("set lock_timeout = '" + LOCK_SECONDS + "s'");
      st.execute("set work_mem = '64MB'"); // a slice's rows are sorted three ways
      c.commit();
    } catch (SQLException e) {
      try {
        c.close();
      } catch (SQLException ignored) {
        // already gone
      }
      throw e;
    }
    connection = c;
    return c;
  }

  /** Drops the connection; the next call connects again. An open transaction is rolled back by the database. */
  @Override
  public void close() {
    Connection c = connection;
    connection = null;
    if (c != null) {
      try {
        c.close();
      } catch (SQLException ignored) {
        // already gone
      }
    }
  }
}
