package dev.emcc.ecore.persistence;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.ModelSchemas.Document;
import dev.emcc.ecore.store.PictureSnapshot;
import dev.emcc.sdk.model.ChangeEvent;
import dev.emcc.sdk.model.EntityType;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Modifiers;
import dev.emcc.sdk.model.Operation;
import dev.emcc.sdk.model.Symbol;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The picture in PostgreSQL with PostGIS (ADR-0068): the current state as one row per layer and
 * per object, and an append-only event table beside it, written in the same transaction.
 *
 * <ul>
 *   <li>{@code layers} and {@code objects}: the id, the version, the sequence number of its
 *       create (for the order), the whole entity as {@code jsonb}, and for objects the layer and a PostGIS
 *       {@code geography} column with a GiST index (point 6). No query uses that column yet.
 *   <li>{@code events}: one row per saved change, partitioned by the event's day (point 5): the
 *       sequence number, the time, the entity and operation, the id, the version, whether it was a
 *       move only (ADR-0041 point 1's test), the event's other fields (its request, the versions it named, who made it, a delete's label), and the whole state after it
 *       (none for a delete). Indexed on the id and the time.
 *   <li>{@code store_state}: the schema's version, the data model and the last sequence number.
 * </ul>
 *
 * <p>Unsaved moves (ADR-0041) are not written: {@link #appendNotSaved} and {@link
 * #appendNotSavedVersion} do nothing, and the next saved change of an object writes the version it
 * has reached (point 4). The current state is always up to date, so there is no compaction: {@link
 * #compacts()} is false and {@link #replaceWith} is used only when persistence lost events and
 * writes the whole picture again.
 *
 * <p><b>Write-behind (point 8).</b> {@link #append} buffers; {@link #flush} writes the buffer in one
 * transaction. A failed write keeps the buffer, drops the connection and is tried again at the next
 * flush, after a pause that grows to {@link #MAX_PAUSE_FLUSHES} flushes: nothing is lost while
 * ECore runs. Past a limit, {@link #health()} says {@link PictureHealth#UNAVAILABLE}: more than
 * {@code maxBacklog} changes waiting, or writes failing for {@code maxAway} (point 9, C4); the
 * persistence worker then has the object store refuse saved changes until a write succeeds.
 *
 * <p>Used by one thread at a time, like every {@link PictureStore}. The JDBC driver is loaded by
 * this class only, so a start with the file store loads none (point 2).
 */
public final class PostgresPictureStore implements PictureStore {

  /** The schema version this code writes and reads; ECore's own scripts make it (point 4). */
  public static final int SCHEMA_VERSION = 1;
  /** The longest pause between tries after a failed write, in flushes. */
  static final int MAX_PAUSE_FLUSHES = 40;

  private static final Logger LOG = LoggerFactory.getLogger(PostgresPictureStore.class);

  private final PostgresSettings settings;
  private final ModelJson json;
  private final Clock clock;
  private final String s;
  private @Nullable Connection connection;
  private final List<ChangeEvent> buffer = new ArrayList<>();
  /** Each object's content without its move (ADR-0041 point 1), to mark an update as a move only. */
  private final Map<UUID, List<@Nullable Object>> unmoved = new HashMap<>();
  private final Set<LocalDate> partitions = new HashSet<>();
  /** Partitions made in the open transaction. */
  private final Set<LocalDate> madeNow = new HashSet<>();
  private long sequenceNo;
  private int pause;
  private int nextPause = 1;
  private int failures;
  private final Stats stats = new Stats();
  private final int maxBacklog;
  private final Duration maxAway;
  /** When writes began to fail; null while they succeed. */
  private @Nullable Instant awaySince;
  private @Nullable String lastError;
  private @Nullable Instant lastWritten;
  private long lastWriteNanos;

  /** What the store has written since the last {@link #takeStats()}: for the Monitor and spike S8. */
  public static final class Stats {
    public long events;
    public long batches;
    public long writeNanos;
    public long maxWriteNanos;
    public long failedWrites;
    /** The most changes waiting at once. */
    public long maxBacklog;

    Stats copyAndReset() {
      Stats copy = new Stats();
      copy.events = events;
      copy.batches = batches;
      copy.writeNanos = writeNanos;
      copy.maxWriteNanos = maxWriteNanos;
      copy.failedWrites = failedWrites;
      copy.maxBacklog = maxBacklog;
      events = batches = writeNanos = maxWriteNanos = failedWrites = maxBacklog = 0;
      return copy;
    }
  }

  public PostgresPictureStore(PostgresSettings settings, ModelJson json, Clock clock) {
    this(settings, json, clock, PictureHealth.DEFAULT_MAX_BACKLOG, PictureHealth.DEFAULT_MAX_AWAY);
  }

  /**
   * @param maxBacklog the changes that may wait before saved changes are refused (point 9)
   * @param maxAway how long writes may fail before saved changes are refused
   */
  public PostgresPictureStore(PostgresSettings settings, ModelJson json, Clock clock, int maxBacklog, Duration maxAway) {
    if (maxBacklog < 1 || maxAway.isNegative() || maxAway.isZero()) {
      throw new IllegalArgumentException("the picture's limits must be positive: " + maxBacklog + " changes, " + maxAway);
    }
    this.settings = settings;
    this.json = json;
    this.clock = clock;
    this.s = settings.schema();
    this.maxBacklog = maxBacklog;
    this.maxAway = maxAway;
  }

  // ---- Reading ---------------------------------------------------------------------------------

  /**
   * Connects, makes or checks the schema, and reads the current state. Throws when the database
   * cannot be reached, so that ECore refuses to start and says why (point 3).
   */
  @Override
  public Stored load() {
    long started = System.nanoTime();
    try {
      Connection c = connection();
      prepareSchema(c);
      PictureSnapshot read = read(c);
      commit(c);
      sequenceNo = read.sequenceNo();
      read.objects().forEach(o -> unmoved.put(o.id(), withoutMove(o.content())));
      LOG.info("Read the picture from {}: {} layers and {} objects at sequence {}, in {} ms", settings, read.layers().size(),
          read.objects().size(), sequenceNo, (System.nanoTime() - started) / 1_000_000);
      return new Stored(read, List.of());
    } catch (SQLException e) {
      dropConnection();
      throw new IllegalStateException("The picture's database " + settings + " cannot be read: " + e.getMessage(), e);
    }
  }

  /** The current state as {@code c}'s transaction sees it, in the order it was made. */
  private PictureSnapshot read(Connection c) throws SQLException {
    List<Layer> layers = new ArrayList<>();
    List<MapObject> objects = new ArrayList<>();
    long seq;
    try (Statement st = c.createStatement()) {
      st.setFetchSize(1_000);
      try (ResultSet rs = st.executeQuery("select content::text from " + s + ".layers order by created")) {
        while (rs.next()) {
          layers.add((Layer) json.read(Document.LAYER, rs.getString(1)));
        }
      }
      try (ResultSet rs = st.executeQuery("select content::text from " + s + ".objects order by created")) {
        while (rs.next()) {
          objects.add((MapObject) json.read(Document.MAP_OBJECT, rs.getString(1)));
        }
      }
      try (ResultSet rs = st.executeQuery("select sequence_no from " + s + ".store_state")) {
        rs.next();
        seq = rs.getLong(1);
      }
    }
    return new PictureSnapshot(seq, layers, objects);
  }

  /** Whether the database holds no picture yet: no layer, no object and no event (point 7). */
  public boolean isEmpty() {
    try {
      Connection c = connection();
      prepareSchema(c);
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("select (select count(*) from " + s + ".layers) + (select count(*) from " + s
              + ".objects) + (select count(*) from (select 1 from " + s + ".events limit 1) e)")) {
        rs.next();
        boolean empty = rs.getLong(1) == 0;
        commit(c);
        return empty;
      }
    } catch (SQLException e) {
      dropConnection();
      throw new IllegalStateException("The picture's database " + settings + " cannot be read: " + e.getMessage(), e);
    }
  }

  // ---- Writing ---------------------------------------------------------------------------------

  @Override
  public boolean compacts() {
    return false;
  }

  @Override
  public void append(ChangeEvent event) {
    buffer.add(event);
    stats.maxBacklog = Math.max(stats.maxBacklog, buffer.size());
    reported.maxBacklog = Math.max(reported.maxBacklog, buffer.size());
  }

  /** Unsaved moves are not written (point 4): nothing to declare. */
  @Override
  public void appendNotSaved(long from, long to) {}

  /** Unsaved moves are not written (point 4): the next saved change writes the version reached. */
  @Override
  public void appendNotSavedVersion(UUID id, long version, long before) {}

  /** The figures, every {@link #REPORT_EVERY_NANOS}, at DEBUG: for spike S8 until the Monitor shows them (C4). */
  private final Stats reported = new Stats();
  private long reportedAt = System.nanoTime();
  static final long REPORT_EVERY_NANOS = 10_000_000_000L;

  private void report() {
    long now = System.nanoTime();
    if (now - reportedAt < REPORT_EVERY_NANOS || !LOG.isDebugEnabled()) {
      return;
    }
    LOG.debug("s8 figures: seconds={} events={} batches={} meanWriteMs={} maxWriteMs={} backlog={} maxBacklog={} failedWrites={}",
        String.format(java.util.Locale.ROOT, "%.1f", (now - reportedAt) / 1e9), reported.events, reported.batches,
        String.format(java.util.Locale.ROOT, "%.1f", reported.batches == 0 ? 0 : reported.writeNanos / 1e6 / reported.batches),
        String.format(java.util.Locale.ROOT, "%.1f", reported.maxWriteNanos / 1e6), buffer.size(), reported.maxBacklog, reported.failedWrites);
    reportedAt = now;
    reported.copyAndReset();
  }

  /** The database, without its password. */
  public String settingsText() {
    return settings.toString();
  }

  @Override
  public void flushNow() {
    pause = 0;
    flush();
  }

  /** How many saved changes wait to be written. */
  public int backlog() {
    return buffer.size();
  }

  /**
   * DEGRADED while writes fail; UNAVAILABLE past {@code maxBacklog} waiting changes, or once writes
   * have failed for {@code maxAway}, until a write succeeds (point 9).
   */
  @Override
  public PictureHealth health() {
    Instant away = awaySince;
    String state = buffer.size() > maxBacklog || away != null && !clock.instant().isBefore(away.plus(maxAway))
        ? PictureHealth.UNAVAILABLE
        : away != null ? PictureHealth.DEGRADED : PictureHealth.OK;
    Instant written = lastWritten;
    return new PictureHealth("postgresql", state, buffer.size(), written == null ? null : written.toEpochMilli(),
        lastWriteNanos / 1_000_000, away == null ? null : away.toEpochMilli(), lastError, maxBacklog, maxAway.toSeconds());
  }

  /** The figures since the last call, and starts counting again. */
  public Stats takeStats() {
    return stats.copyAndReset();
  }

  /**
   * Writes the buffer in one transaction. A failure keeps the buffer and is tried again at a later
   * flush; it never throws.
   */
  @Override
  public void flush() {
    report();
    if (buffer.isEmpty()) {
      return;
    }
    if (pause > 0) {
      pause--;
      return;
    }
    long started = System.nanoTime();
    try {
      write(buffer);
      long took = System.nanoTime() - started;
      for (Stats figures : List.of(stats, reported)) {
        figures.events += buffer.size();
        figures.batches++;
        figures.writeNanos += took;
        figures.maxWriteNanos = Math.max(figures.maxWriteNanos, took);
      }
      if (failures > 0) {
        LOG.info("The picture's database is written again after {} failed tries; {} changes were waiting", failures, buffer.size());
      }
      buffer.clear();
      failures = 0;
      nextPause = 1;
      awaySince = null;
      lastError = null;
      lastWritten = clock.instant();
      lastWriteNanos = took;
    } catch (SQLException | RuntimeException e) {
      if (awaySince == null) {
        awaySince = clock.instant();
      }
      lastError = shortly(e);
      stats.failedWrites++;
      reported.failedWrites++;
      failures++;
      pause = nextPause;
      nextPause = Math.min(nextPause * 2, MAX_PAUSE_FLUSHES);
      dropConnection();
      if (failures == 1 || pause == MAX_PAUSE_FLUSHES) {
        LOG.warn("The picture's database {} could not be written ({}); {} changes wait, trying again", settings,
            shortly(e), buffer.size());
      }
    }
  }

  /**
   * Replaces the current state with {@code snapshot} in one transaction and writes no events: used
   * when persistence lost events and writes the whole picture again.
   */
  @Override
  public void replaceWith(PictureSnapshot snapshot) {
    try {
      Connection c = connection();
      try (Statement st = c.createStatement()) {
        st.executeUpdate("delete from " + s + ".objects");
        st.executeUpdate("delete from " + s + ".layers");
      }
      upsertLayers(c, places(snapshot.layers()));
      upsertObjects(c, places(snapshot.objects()));
      setSequence(c, snapshot.sequenceNo());
      commit(c);
      buffer.removeIf(e -> e.sequenceNo() <= snapshot.sequenceNo());
      sequenceNo = Math.max(sequenceNo, snapshot.sequenceNo());
      unmoved.clear();
      snapshot.objects().forEach(o -> unmoved.put(o.id(), withoutMove(o.content())));
    } catch (SQLException e) {
      dropConnection();
      throw new UncheckedIOException(new IOException("the picture could not be written to " + settings, e));
    }
  }

  /**
   * The copy in (point 7): writes {@code snapshot} into this empty database with one create event
   * per layer and object at {@code at}, numbered after the snapshot's own sequence number. Each
   * keeps its version. Before the commit, {@code check} gets the picture as the transaction reads
   * it back; if it throws, the transaction is rolled back and the database stays empty (C3).
   * Returns the copied picture as read back.
   */
  public PictureSnapshot copyIn(PictureSnapshot snapshot, Instant at, Consumer<PictureSnapshot> check) {
    if (!isEmpty()) {
      throw new IllegalStateException("The picture's database " + settings + " is not empty; nothing was copied in");
    }
    try {
      Connection c = connection();
      long seq = snapshot.sequenceNo();
      List<EventRow> rows = new ArrayList<>();
      List<Row<Layer>> layers = new ArrayList<>();
      List<Row<MapObject>> objects = new ArrayList<>();
      for (Layer l : snapshot.layers()) {
        rows.add(new EventRow(++seq, at, EntityType.LAYER, Operation.CREATE, l.id(), l.version(), false, COPIED_IN, json.write(l)));
        layers.add(new Row<>(l, seq));
      }
      for (MapObject o : snapshot.objects()) {
        rows.add(new EventRow(++seq, at, EntityType.OBJECT, Operation.CREATE, o.id(), o.version(), false, COPIED_IN, json.write(o)));
        objects.add(new Row<>(o, seq));
      }
      insertEvents(c, rows);
      upsertLayers(c, layers);
      upsertObjects(c, objects);
      setSequence(c, seq);
      PictureSnapshot copied = read(c);
      try {
        check.accept(copied);
      } catch (RuntimeException e) {
        try {
          c.rollback();
        } catch (SQLException r) {
          e.addSuppressed(r); // the mismatch stays the message; the dropped connection rolls back
          dropConnection();
        }
        madeNow.clear();
        throw e;
      }
      commit(c);
      sequenceNo = seq;
      snapshot.objects().forEach(o -> unmoved.put(o.id(), withoutMove(o.content())));
      return copied;
    } catch (SQLException e) {
      dropConnection();
      throw new IllegalStateException("The picture could not be copied into " + settings + ": " + e.getMessage(), e);
    }
  }

  @Override
  public void close() {
    pause = 0; // a stop tries once more at once, whatever pause a failed write left
    flush();
    if (!buffer.isEmpty()) {
      LOG.error("{} changes could not be written to the picture's database {} before the stop; they are lost",
          buffer.size(), settings);
    }
    dropConnection();
  }

  // ---- The transaction -------------------------------------------------------------------------

  private static final String COPIED_IN = "{\"copiedIn\":true}";

  private record EventRow(
      long seq, Instant at, EntityType entity, Operation op, UUID id, long version, boolean moveOnly, String meta,
      @Nullable String state) {}

  private void write(List<ChangeEvent> events) throws SQLException {
    Connection c = connection();
    List<EventRow> rows = new ArrayList<>(events.size());
    Map<UUID, ChangeEvent> last = new LinkedHashMap<>();
    // An entity made and changed in one batch keeps its create's number, for the order of the picture.
    Map<UUID, Long> created = new HashMap<>();
    // The contents compared with, kept apart until the commit: a failed write is tried again from the same state.
    Map<UUID, @Nullable List<@Nullable Object>> seen = new HashMap<>();
    long seq = sequenceNo;
    for (ChangeEvent e : events) {
      ObjectNode meta = json.toTree(e);
      // Only what no column and no state holds: the request, the versions it named, who made it, and a delete's label.
      meta.remove(List.of("state", "sequenceNo", "entityType", "operation", "entityId", "version", "at"));
      if (e.state() != null) {
        meta.remove("label");
      }
      List<String> empty = new ArrayList<>();
      meta.properties().forEach(field -> {
        if (field.getValue().isNull()) {
          empty.add(field.getKey());
        }
      });
      meta.remove(empty);
      String state = e.state() == null ? null : json.write(e.state());
      rows.add(new EventRow(e.sequenceNo(), e.at(), e.entityType(), e.operation(), e.entityId(), e.version(),
          moveOnly(e, seen), meta.toString(), state));
      last.remove(e.entityId());
      last.put(e.entityId(), e);
      if (e.operation() == Operation.CREATE) {
        created.putIfAbsent(e.entityId(), e.sequenceNo());
      }
      seq = Math.max(seq, e.sequenceNo());
    }
    try {
      insertEvents(c, rows);
      List<Row<Layer>> layers = new ArrayList<>();
      List<Row<MapObject>> objects = new ArrayList<>();
      List<UUID> deletedLayers = new ArrayList<>();
      List<UUID> deletedObjects = new ArrayList<>();
      for (ChangeEvent e : last.values()) {
        boolean layer = e.entityType() == EntityType.LAYER;
        if (e.operation() == Operation.DELETE) {
          (layer ? deletedLayers : deletedObjects).add(e.entityId());
        } else if (layer) {
          layers.add(new Row<>((Layer) e.state(), created.getOrDefault(e.entityId(), e.sequenceNo())));
        } else {
          objects.add(new Row<>((MapObject) e.state(), created.getOrDefault(e.entityId(), e.sequenceNo())));
        }
      }
      upsertLayers(c, layers);
      upsertObjects(c, objects);
      delete(c, "objects", deletedObjects);
      delete(c, "layers", deletedLayers);
      setSequence(c, seq);
      commit(c);
    } catch (SQLException | RuntimeException e) {
      try {
        c.rollback();
      } catch (SQLException ignored) {
        // the connection is dropped anyway
      }
      throw e;
    }
    sequenceNo = seq;
    seen.forEach((id, content) -> {
      if (content == null) {
        unmoved.remove(id);
      } else {
        unmoved.put(id, content);
      }
    });
  }

  /**
   * Whether {@code e} changes nothing but an object's move. The content to compare the next change
   * with goes into {@code seen} (null for a delete), which overlays {@link #unmoved}.
   */
  private boolean moveOnly(ChangeEvent e, Map<UUID, @Nullable List<@Nullable Object>> seen) {
    if (e.entityType() != EntityType.OBJECT) {
      return false;
    }
    List<@Nullable Object> before = seen.containsKey(e.entityId()) ? seen.get(e.entityId()) : unmoved.get(e.entityId());
    if (e.operation() == Operation.DELETE) {
      seen.put(e.entityId(), null);
      return false;
    }
    List<@Nullable Object> now = withoutMove(((MapObject) e.state()).content());
    seen.put(e.entityId(), now);
    return e.operation() == Operation.UPDATE && now.equals(before);
  }

  /**
   * ADR-0041 point 1: every field of the content but its geometry, time, and the symbol's direction
   * and speed, as a list to compare. Not a content of its own: the model refuses most types with a
   * stand-in geometry (spike S8 found that with M10's demo data).
   */
  static List<@Nullable Object> withoutMove(MapObjectContent c) {
    Symbol symbol = c.symbol();
    Modifiers m = symbol == null ? null : symbol.modifiers();
    return Arrays.asList(c.type(), c.dataType(), c.dataSource(), c.layerId(),
        symbol == null ? null : symbol.standard(), symbol == null ? null : symbol.sidc(),
        m == null ? null : Arrays.asList(m.texts(), m.distances(), m.azimuths()),
        c.style(), c.properties(), c.label(), c.extensions(), c.fieldSets(), c.relations(), c.text(), c.displayClass());
  }

  private void insertEvents(Connection c, List<EventRow> rows) throws SQLException {
    for (EventRow r : rows) {
      partition(c, r.at());
    }
    try (PreparedStatement ps = c.prepareStatement("insert into " + s + ".events "
        + "(seq, at, entity, op, id, version, move_only, meta, state) values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)")) {
      int n = 0;
      for (EventRow r : rows) {
        ps.setLong(1, r.seq());
        ps.setTimestamp(2, Timestamp.from(r.at()));
        ps.setString(3, r.entity() == EntityType.LAYER ? "L" : "O");
        ps.setString(4, r.op() == Operation.CREATE ? "C" : r.op() == Operation.UPDATE ? "U" : "D");
        ps.setObject(5, r.id());
        ps.setLong(6, r.version());
        ps.setBoolean(7, r.moveOnly());
        ps.setString(8, r.meta());
        ps.setString(9, r.state());
        ps.addBatch();
        if (++n % CHUNK == 0) {
          ps.executeBatch();
        }
      }
      ps.executeBatch();
    }
  }

  /**
   * A layer or object to write, with {@code created}: the sequence number of its create, or its
   * place when the whole picture is written. Kept on later updates, it gives the picture back in
   * the order its entities were made, as the file store does.
   */
  private record Row<T>(T entity, long created) {}

  private static <T> List<Row<T>> places(List<T> entities) {
    List<Row<T>> rows = new ArrayList<>(entities.size());
    for (T entity : entities) {
      rows.add(new Row<>(entity, rows.size() + 1));
    }
    return rows;
  }

  /**
   * The most statements sent before their answers are read. One batch of thousands of large rows
   * fills both sides' socket buffers and stalls (spike S8); chunks keep it moving.
   */
  static final int CHUNK = 500;


  private void upsertLayers(Connection c, List<Row<Layer>> layers) throws SQLException {
    if (layers.isEmpty()) {
      return;
    }
    try (PreparedStatement ps = c.prepareStatement("insert into " + s + ".layers (id, version, created, content) "
        + "values (?, ?, ?, ?::jsonb) on conflict (id) do update "
        + "set version = excluded.version, content = excluded.content")) {
      int n = 0;
      for (Row<Layer> row : layers) {
        Layer l = row.entity();
        ps.setObject(1, l.id());
        ps.setLong(2, l.version());
        ps.setLong(3, row.created());
        ps.setString(4, json.write(l));
        ps.addBatch();
        if (++n % CHUNK == 0) {
          ps.executeBatch();
        }
      }
      ps.executeBatch();
    }
  }

  private void upsertObjects(Connection c, List<Row<MapObject>> objects) throws SQLException {
    if (objects.isEmpty()) {
      return;
    }
    try (PreparedStatement ps = c.prepareStatement("insert into " + s + ".objects (id, layer_id, version, created, content, geog) "
        + "select ?, ?, ?, ?, x.c, " + s + ".geography_of(x.c -> 'geometry') from (select ?::jsonb as c) x "
        + "on conflict (id) do update set layer_id = excluded.layer_id, version = excluded.version, "
        + "content = excluded.content, geog = excluded.geog")) {
      int n = 0;
      for (Row<MapObject> row : objects) {
        MapObject o = row.entity();
        ps.setObject(1, o.id());
        ps.setObject(2, o.content().layerId());
        ps.setLong(3, o.version());
        ps.setLong(4, row.created());
        ps.setString(5, json.write(o));
        ps.addBatch();
        if (++n % CHUNK == 0) {
          ps.executeBatch();
        }
      }
      ps.executeBatch();
    }
  }

  private void delete(Connection c, String table, List<UUID> ids) throws SQLException {
    if (ids.isEmpty()) {
      return;
    }
    try (PreparedStatement ps = c.prepareStatement("delete from " + s + "." + table + " where id = any (?)")) {
      ps.setArray(1, c.createArrayOf("uuid", ids.toArray()));
      ps.executeUpdate();
    }
  }

  private void setSequence(Connection c, long seq) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement("update " + s + ".store_state set sequence_no = greatest(sequence_no, ?)")) {
      ps.setLong(1, seq);
      ps.executeUpdate();
    }
  }

  /** Makes the day's partition of the event table the first time an event of that day is written. */
  private void partition(Connection c, Instant at) throws SQLException {
    LocalDate day = LocalDate.ofInstant(at, ZoneOffset.UTC);
    if (partitions.contains(day) || madeNow.contains(day)) {
      return;
    }
    String name = s + ".events_" + day.toString().replace("-", "");
    try (Statement st = c.createStatement()) {
      st.execute("create table if not exists " + name + " partition of " + s + ".events for values from ('" + day
          + "') to ('" + day.plusDays(1) + "')");
    }
    madeNow.add(day); // known only once committed: a rolled-back one is made again
  }

  // ---- The connection and the schema -----------------------------------------------------------

  private Connection connection() throws SQLException {
    if (connection != null) {
      return connection;
    }
    Properties properties = new Properties();
    properties.setProperty("user", settings.user());
    properties.setProperty("password", settings.password());
    properties.setProperty("reWriteBatchedInserts", "true");
    properties.setProperty("ApplicationName", "emcc");
    properties.setProperty("connectTimeout", "10");
    properties.setProperty("socketTimeout", "60");
    properties.setProperty("tcpKeepAlive", "true");
    // The driver itself, not DriverManager: no other driver on the class path is asked (ADR-0068 point 3).
    Connection c = new org.postgresql.Driver().connect(settings.url(), properties);
    if (c == null) {
      throw new SQLException("the JDBC driver did not accept " + settings.url());
    }
    c.setAutoCommit(false);
    connection = c;
    return c;
  }

  /**
   * The cause of a failed write without the statement: a batch's message holds its SQL and data,
   * which the log must not (the picture's content and its labels).
   */
  static String shortly(Exception e) {
    Throwable cause = e instanceof java.sql.BatchUpdateException b && b.getNextException() != null ? b.getNextException() : e;
    String text = String.valueOf(cause.getMessage());
    int line = text.indexOf('\n');
    text = line < 0 ? text : text.substring(0, line);
    return cause.getClass().getSimpleName() + ": " + (text.length() > 200 ? text.substring(0, 200) + "..." : text);
  }

  /** The server process of this store's session, for tests that end it from outside. */
  int backendPid() throws SQLException {
    try (Statement st = connection().createStatement(); ResultSet rs = st.executeQuery("select pg_backend_pid()")) {
      rs.next();
      int pid = rs.getInt(1);
      commit(connection());
      return pid;
    }
  }

  private void commit(Connection c) throws SQLException {
    c.commit();
    partitions.addAll(madeNow);
    madeNow.clear();
  }

  private void dropConnection() {
    madeNow.clear();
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

  private boolean prepared;

  /** ECore's own scripts (point 4): makes schema version 1, or checks the one that is there. */
  private void prepareSchema(Connection c) throws SQLException {
    if (prepared) {
      return;
    }
    try (Statement st = c.createStatement()) {
      st.execute("create schema if not exists " + s);
      boolean exists;
      try (ResultSet rs = st.executeQuery("select to_regclass('" + s + ".store_state') is not null")) {
        rs.next();
        exists = rs.getBoolean(1);
      }
      try (ResultSet rs = st.executeQuery("select to_regtype('public.geography') is not null")) {
        rs.next();
        if (!rs.getBoolean(1)) {
          throw new SQLException("PostGIS is not installed in the database's public schema: an admin runs "
              + "create extension postgis there (ADR-0068)");
        }
      }
      if (!exists) {
        for (String statement : schemaV1()) {
          st.execute(statement);
        }
        LOG.info("Made the picture's tables in {}, schema version {}", settings, SCHEMA_VERSION);
      }
      try (ResultSet rs = st.executeQuery("select schema_version, data_model from " + s + ".store_state")) {
        rs.next();
        int version = rs.getInt(1);
        String dataModel = rs.getString(2);
        if (version > SCHEMA_VERSION) {
          throw new SQLException("the picture's tables are of schema version " + version + ", newer than this server's "
              + SCHEMA_VERSION + "; use a newer server");
        }
        if (major(dataModel) > major(ModelJson.DATA_MODEL)) {
          throw new SQLException("the stored picture is of data model " + dataModel + ", newer than this server's "
              + ModelJson.DATA_MODEL + "; use a newer server");
        }
      }
      try (ResultSet rs = st.executeQuery("select c.relname from pg_inherits i join pg_class c on c.oid = i.inhrelid "
          + "join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + s + "' and c.relname ~ '^events_[0-9]{8}$'")) {
        while (rs.next()) {
          String day = rs.getString(1).substring("events_".length());
          partitions.add(LocalDate.of(Integer.parseInt(day.substring(0, 4)), Integer.parseInt(day.substring(4, 6)),
              Integer.parseInt(day.substring(6))));
        }
      }
    }
    commit(c);
    prepared = true;
    LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    partition(c, today.atStartOfDay().toInstant(ZoneOffset.UTC));
    partition(c, today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    commit(c);
  }

  private List<String> schemaV1() {
    return List.of(
        "create table " + s + ".store_state (schema_version int not null, data_model text not null, sequence_no bigint not null)",
        "insert into " + s + ".store_state values (" + SCHEMA_VERSION + ", '" + ModelJson.DATA_MODEL + "', 0)",
        "create table " + s + ".layers (id uuid primary key, version bigint not null, created bigint not null, content jsonb not null)",
        "create table " + s + ".objects (id uuid primary key, layer_id uuid not null, version bigint not null, "
            + "created bigint not null, content jsonb not null, geog public.geography)",
        "create index objects_geog on " + s + ".objects using gist (geog)",
        "create table " + s + ".events (seq bigint not null, at timestamptz not null, entity char(1) not null, "
            + "op char(1) not null, id uuid not null, version bigint not null, move_only boolean not null, "
            + "meta jsonb not null, state jsonb) partition by range (at)",
        "create index events_id_at on " + s + ".events (id, at)",
        "create table " + s + ".events_default partition of " + s + ".events default",
        // An object's geometry as PostGIS geography, geodesic and in WGS84 (ADR-0019, ADR-0007). GeoJSON's own
        // types as they are; a circle, an ellipse and an arc band as their centre, a corridor as its line.
        // A geometry PostGIS refuses gives no geography rather than a failed write.
        "create function " + s + ".geography_of(g jsonb) returns geography language plpgsql immutable as $$ "
            + "begin return case g ->> 'type' "
            + "when 'Circle' then public.st_geomfromgeojson(jsonb_build_object('type', 'Point', 'coordinates', g -> 'center')) "
            + "when 'Ellipse' then public.st_geomfromgeojson(jsonb_build_object('type', 'Point', 'coordinates', g -> 'center')) "
            + "when 'ArcBand' then public.st_geomfromgeojson(jsonb_build_object('type', 'Point', 'coordinates', g -> 'center')) "
            + "when 'Corridor' then public.st_geomfromgeojson(jsonb_build_object('type', 'LineString', 'coordinates', g -> 'coordinates')) "
            + "else public.st_geomfromgeojson(g) end::public.geography; "
            + "exception when others then return null; end $$");
  }

  private static int major(String version) {
    return Integer.parseInt(version.substring(0, version.indexOf('.')));
  }
}
