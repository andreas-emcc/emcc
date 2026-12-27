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
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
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

  /** The schema version the tables are made in; the numbered steps go on from it (ADR-0076 point 3). */
  static final int FIRST_VERSION = 1;

  /**
   * ADR-0076 point 3 (M12 C6): a numbered schema step, for a change an older release cannot read. Its statements (given
   * the schema's name) run in one transaction with the version set to {@code version}; a step already done is skipped.
   * Each release's steps go on from the last one, without gaps.
   */
  record SchemaStep(int version, String name, Function<String, List<String>> statements) {
    SchemaStep {
      Objects.requireNonNull(name, "name");
      Objects.requireNonNull(statements, "statements");
    }
  }

  /**
   * The numbered steps after schema version 1, in order. M12 has one (owner AUZ B, 2026-12-13): step 2 makes the event
   * table's day partitions UTC days ({@link UtcDayPartitions}). Thinning's table takes no number (ADR-0073 point 9).
   */
  static final List<SchemaStep> STEPS = List.of(new SchemaStep(2, UtcDayPartitions.NAME, UtcDayPartitions::step));
  /**
   * The longest a numbered step may run before its connection gives up: step 2 reads every day of an M11 database once.
   * The store's ordinary 60 s is set again after the step.
   */
  static final int STEP_TIMEOUT_MILLIS = 6 * 60 * 60 * 1000;
  /**
   * Additions an older release ignores (a table it never reads), without a number, so that release still reads the
   * database: each statement must be harmless when run again ({@code if not exists}), as they run at every start.
   *
   * <p>M12: {@code history_thinning}, the record of thinning out old history (ADR-0073 point 9): one row per day and band
   * applied. M11 ignores it, and reads a thinned day as any other.
   */
  static final List<Function<String, List<String>>> UNNUMBERED = List.of(PostgresPictureStore::historyThinning);
  /** The schema version this code writes and reads: 1 and its numbered steps. */
  public static final int SCHEMA_VERSION = schemaVersion(STEPS);
  /** The longest pause between tries after a failed write, in flushes. */
  static final int MAX_PAUSE_FLUSHES = 40;

  private static final Logger LOG = LoggerFactory.getLogger(PostgresPictureStore.class);

  private final PostgresSettings settings;
  private final ModelJson json;
  private final Clock clock;
  private final String s;
  private final List<SchemaStep> steps;
  private final List<Function<String, List<String>>> unnumbered;
  private final int schemaVersion;
  private @Nullable Connection connection;
  private final List<ChangeEvent> buffer = new ArrayList<>();
  /** Each object's content without its move (ADR-0041 point 1), to mark an update as a move only. */
  private final Map<UUID, List<@Nullable Object>> unmoved = new HashMap<>();
  private final Set<LocalDate> partitions = new HashSet<>();
  /** Partitions made in the open transaction. */
  private final Set<LocalDate> madeNow = new HashSet<>();
  private long sequenceNo;
  private long daysMadeInWrites;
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
    this(settings, json, clock, maxBacklog, maxAway, STEPS, UNNUMBERED);
  }

  /** For tests (M12 C6): other schema steps than this release's. */
  PostgresPictureStore(PostgresSettings settings, ModelJson json, Clock clock, List<SchemaStep> steps,
      List<Function<String, List<String>>> unnumbered) {
    this(settings, json, clock, PictureHealth.DEFAULT_MAX_BACKLOG, PictureHealth.DEFAULT_MAX_AWAY, steps, unnumbered);
  }

  private PostgresPictureStore(PostgresSettings settings, ModelJson json, Clock clock, int maxBacklog, Duration maxAway,
      List<SchemaStep> steps, List<Function<String, List<String>>> unnumbered) {
    this.steps = List.copyOf(steps);
    this.unnumbered = List.copyOf(unnumbered);
    this.schemaVersion = schemaVersion(this.steps);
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

  /**
   * What the upgrade tool's dry run found in the database (ADR-0076 point 2): whether the picture's tables are there, their
   * schema version, the numbered steps this release would run on them (the tool then asks for a backup with {@code pg_dump},
   * point 3), the picture's size, and what step 2 would repair: {@code localDays}, the event table's day partitions that
   * are not the UTC day of their name, and {@code defaultRows}, the events in its default partition (both 0 from schema
   * version 2 on).
   */
  public record Checked(boolean tables, int schemaVersion, List<String> pendingSteps, int layers, int objects, int localDays,
      long defaultRows) {}

  /**
   * The upgrade tool's dry run: reads the picture in a read-only transaction, with the same checks as {@link #load}, and
   * changes nothing: no schema, no table, no step. Without the picture's tables the database is reported as empty.
   *
   * @throws IllegalStateException with what refuses the database, or why it cannot be read
   */
  public Checked checkReadOnly() {
    try {
      Connection c = connection();
      c.setReadOnly(true);
      try (Statement st = c.createStatement();
          ResultSet rs = st.executeQuery("select to_regclass('" + s + ".store_state') is not null")) {
        rs.next();
        if (!rs.getBoolean(1)) {
          c.rollback();
          return new Checked(false, 0, List.of(), 0, 0, 0, 0);
        }
      }
      int version;
      try (Statement st = c.createStatement()) {
        version = storedVersion(st);
      }
      PictureSnapshot read = read(c);
      UtcDayPartitions.Found days = UtcDayPartitions.find(c, s);
      c.rollback();
      List<String> pending = steps.stream().filter(step -> step.version() > version)
          .map(step -> step.version() + " (" + step.name() + ")").toList();
      return new Checked(true, version, pending, read.layers().size(), read.objects().size(), days.localDays(),
          days.defaultRows());
    } catch (SQLException | RuntimeException e) {
      throw new IllegalStateException("The picture's database " + settings + " cannot be read: " + e.getMessage(), e);
    } finally {
      dropConnection();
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

  /**
   * How many days after today have their partition made ahead (the external review's ARK-7; owner AVB, 2026-12-13): at the
   * start, and each night by the history worker on its own connection, so that a write does not make one.
   */
  public static final int DAYS_AHEAD = 7;

  /**
   * The statement that makes a day's partition of the event table: the UTC day, with its bounds written as UTC instants. A
   * date alone would be read in the session's time zone, which is the server's: that made local days up to M11 (schema
   * step 2 repairs them, {@link UtcDayPartitions}).
   */
  static String dayPartitionSql(String schema, LocalDate day) {
    return "create table if not exists " + schema + ".events_" + day.toString().replace("-", "") + " partition of " + schema
        + ".events for values from ('" + day + "T00:00:00Z') to ('" + day.plusDays(1) + "T00:00:00Z')";
  }

  private static boolean dayExists(Statement st, String schema, LocalDate day) throws SQLException {
    try (ResultSet rs = st.executeQuery("select to_regclass('" + schema + ".events_" + day.toString().replace("-", "")
        + "') is not null")) {
      rs.next();
      return rs.getBoolean(1);
    }
  }

  /**
   * Makes the partitions of {@code today} and of the {@link #DAYS_AHEAD} days after it that are missing, in {@code c}'s
   * transaction, which is never a write's: the start's, or the history worker's at night. Returns how many it made.
   */
  public static int makeDaysAhead(Connection c, String schema, LocalDate today) throws SQLException {
    int made = 0;
    try (Statement st = c.createStatement()) {
      for (int ahead = 0; ahead <= DAYS_AHEAD; ahead++) {
        LocalDate day = today.plusDays(ahead);
        if (!dayExists(st, schema, day)) {
          st.execute(dayPartitionSql(schema, day));
          made++;
        }
      }
    }
    return made;
  }

  /**
   * The day's partition for a write. It is there already, made ahead (ARK-7): the write only looks it up, once a day. Only
   * a day nobody made, an old one written late or after more than {@link #DAYS_AHEAD} nights without the history worker's
   * run, is made here, inside the write's transaction, and the log says so.
   */
  private void partition(Connection c, Instant at) throws SQLException {
    LocalDate day = LocalDate.ofInstant(at, ZoneOffset.UTC);
    if (partitions.contains(day) || madeNow.contains(day)) {
      return;
    }
    try (Statement st = c.createStatement()) {
      if (dayExists(st, s, day)) {
        partitions.add(day); // made ahead by the history worker, and committed: no other transaction's could be seen
        return;
      }
      st.execute(dayPartitionSql(s, day));
    }
    daysMadeInWrites++;
    LOG.info("The event table's day {} was not made ahead: it is made with the write of its first change", day);
    madeNow.add(day); // known only once committed: a rolled-back one is made again
  }

  /** How many days' partitions were made inside a write, since this store was opened: for tests. */
  long daysMadeInWrites() {
    return daysMadeInWrites;
  }

  // ---- The connection and the schema -----------------------------------------------------------

  private Connection connection() throws SQLException {
    if (connection != null) {
      return connection;
    }
    Connection c = connect(settings, "emcc");
    c.setAutoCommit(false);
    connection = c;
    return c;
  }

  /**
   * A new connection to the picture's database. The picture's writer has one; the history worker has the second, for old
   * partitions only (ADR-0068 point 8, amended by ADR-0073 point 7). There is no pool. The JDBC driver is loaded here only.
   *
   * @param applicationName what the database shows for the session
   */
  public static Connection connect(PostgresSettings settings, String applicationName) throws SQLException {
    Properties properties = new Properties();
    properties.setProperty("user", settings.user());
    properties.setProperty("password", settings.password());
    properties.setProperty("reWriteBatchedInserts", "true");
    properties.setProperty("ApplicationName", applicationName);
    properties.setProperty("connectTimeout", "10");
    properties.setProperty("socketTimeout", "60");
    properties.setProperty("tcpKeepAlive", "true");
    // The driver itself, not DriverManager: no other driver on the class path is asked (ADR-0068 point 3).
    Connection c = new org.postgresql.Driver().connect(settings.url(), properties);
    if (c == null) {
      throw new SQLException("the JDBC driver did not accept " + settings.url());
    }
    return c;
  }

  /**
   * The cause of a failed write without the statement: a batch's message holds its SQL and data,
   * which the log must not (the picture's content and its labels).
   */
  public static String shortly(Exception e) {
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

  /**
   * ECore's own scripts (point 4): makes schema version 1, or checks the one that is there; then, ADR-0076 point 3 (M12
   * C6), runs each numbered step above the stored version in its own transaction, which also sets the version, and
   * then the steps without a number.
   */
  private void prepareSchema(Connection c) throws SQLException {
    if (prepared) {
      return;
    }
    int stored = checkSchema(c);
    commit(c);
    for (SchemaStep step : steps) {
      if (step.version() > stored) {
        runStep(c, step);
        stored = step.version();
      }
    }
    try (Statement st = c.createStatement()) {
      for (Function<String, List<String>> unnumbered : this.unnumbered) {
        for (String statement : unnumbered.apply(s)) {
          st.execute(statement);
        }
      }
    }
    commit(c);
    try (Statement st = c.createStatement()) {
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
    // ARK-7: today's day and the days ahead, here at the start, in a transaction of their own
    LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    makeDaysAhead(c, s, today);
    commit(c);
    for (int ahead = 0; ahead <= DAYS_AHEAD; ahead++) {
      partitions.add(today.plusDays(ahead));
    }
  }

  /** ADR-0076 point 3: one numbered step and its version, in one transaction; a failure leaves the version as it was. */
  private void runStep(Connection c, SchemaStep step) throws SQLException {
    long started = System.nanoTime();
    LOG.info("Schema step {} ({}) starts in {}; the start goes on when it is done", step.version(), step.name(), settings);
    int timeout = c.getNetworkTimeout();
    c.setNetworkTimeout(Runnable::run, STEP_TIMEOUT_MILLIS); // a step may read a whole history; a flush may not
    try (Statement st = c.createStatement()) {
      for (String statement : step.statements().apply(s)) {
        st.execute(statement);
        for (java.sql.SQLWarning said = st.getWarnings(); said != null; said = said.getNextWarning()) {
          LOG.info("Schema step {} ({}): {}", step.version(), step.name(), said.getMessage());
        }
        st.clearWarnings();
      }
      st.executeUpdate("update " + s + ".store_state set schema_version = " + step.version());
      commit(c);
      c.setNetworkTimeout(Runnable::run, timeout);
    } catch (SQLException e) {
      try {
        c.rollback();
      } catch (SQLException ignored) {
        // the connection is dropped by the caller
      }
      throw new SQLException("schema step " + step.version() + " (" + step.name() + ") failed, so the picture's tables "
          + "stay at schema version " + (step.version() - 1) + ": " + e.getMessage(), e);
    }
    LOG.info("Schema step {} ({}) done in {}: the picture's tables are now of schema version {}, in {} ms", step.version(),
        step.name(), settings, step.version(), (System.nanoTime() - started) / 1_000_000);
  }

  /** Makes schema version 1 if there are no tables; returns the stored version, refusing one newer than this code's. */
  private int checkSchema(Connection c) throws SQLException {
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
        LOG.info("Made the picture's tables in {}, schema version {}", settings, FIRST_VERSION);
      }
      return storedVersion(st);
    }
  }

  /** The stored schema version, refusing one newer than this code's, or a newer data model. */
  private int storedVersion(Statement st) throws SQLException {
    try (ResultSet rs = st.executeQuery("select schema_version, data_model from " + s + ".store_state")) {
      rs.next();
      int version = rs.getInt(1);
      String dataModel = rs.getString(2);
      if (version > schemaVersion) {
        throw new SQLException("the picture's tables are of schema version " + version + ", newer than this server's "
            + schemaVersion + "; use a newer server");
      }
      if (major(dataModel) > major(ModelJson.DATA_MODEL)) {
        throw new SQLException("the stored picture is of data model " + dataModel + ", newer than this server's "
            + ModelJson.DATA_MODEL + "; use a newer server");
      }
      return version;
    }
  }

  private List<String> schemaV1() {
    return List.of(
        "create table " + s + ".store_state (schema_version int not null, data_model text not null, sequence_no bigint not null)",
        "insert into " + s + ".store_state values (" + FIRST_VERSION + ", '" + ModelJson.DATA_MODEL + "', 0)",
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

  /**
   * ADR-0073 point 9 (M12 C2): the record of thinning, one row per day and band applied: the day, the interval, when, the
   * run it was part of, and the rows and bytes before and after. Added at any start, without a schema number.
   */
  static List<String> historyThinning(String schema) {
    return List.of("create table if not exists " + schema + ".history_thinning (day date not null, "
        + "interval_seconds integer not null, applied_at timestamptz not null, run_started timestamptz not null, "
        + "rows_before bigint not null, rows_after bigint not null, bytes_before bigint not null, bytes_after bigint not null, "
        + "primary key (day, interval_seconds))");
  }

  /** The version the steps lead to; they must go on from 1 without a gap. */
  static int schemaVersion(List<SchemaStep> steps) {
    int version = FIRST_VERSION;
    for (SchemaStep step : steps) {
      if (step.version() != version + 1) {
        throw new IllegalArgumentException("schema step " + step.version() + " does not follow version " + version);
      }
      version = step.version();
    }
    return version;
  }

  private static int major(String version) {
    return Integer.parseInt(version.substring(0, version.indexOf('.')));
  }
}
