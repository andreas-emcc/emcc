package dev.emcc.ecore.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.persistence.PictureStore;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import dev.emcc.sdk.model.ChangeEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Thinning against a real database with days made old (ADR-0073 points 2 to 9): what a day keeps, the
 * bands as a day ages, the swap and its record, a run stopped halfway, a database that goes away, and
 * the end of the night's window. Skipped without {@code -Demc2.test.postgres} (see {@link TestDatabase}).
 *
 * <p>The clock is the test's: "now" is 2026-12-20 02:00:10 UTC, ten seconds into the night's window.
 */
class ThinnerTest {

  private static final Instant NOW = Instant.parse("2026-12-20T02:00:10Z");

  /** A clock the test moves. */
  private static final class TestClock extends Clock {
    private Instant now = NOW;

    void set(Instant instant) {
      now = instant;
    }

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  private TestDatabase db;
  private final TestClock clock = new TestClock();
  private final AtomicLong seq = new AtomicLong();
  private final HistoryBoard board = new HistoryBoard(HistoryStatus.TURNED_OFF);
  private final AtomicBoolean stopping = new AtomicBoolean();
  private final List<HistoryDatabase> connections = new ArrayList<>();

  @BeforeEach
  void open() throws Exception {
    db = TestDatabase.open();
  }

  @AfterEach
  void close() throws SQLException {
    connections.forEach(HistoryDatabase::close);
    if (db != null) {
      db.close();
    }
  }

  private static Instant at(String day, String time) {
    return Instant.parse(day + "T" + time + "Z");
  }

  private static ThinningSettings settings(String bands) {
    return new ThinningSettings(true, ThinningSettings.parseBands(bands), LocalTime.of(2, 0), Duration.ofHours(2), ZoneOffset.UTC);
  }

  /** Writes events as ECore does, through the picture's store, whose "today" is the test's now. */
  private void write(ChangeEvent... events) {
    try (PostgresPictureStore store = new PostgresPictureStore(db.settings, TestDatabase.JSON, Clock.fixed(NOW, ZoneOffset.UTC))) {
      store.load();
      for (ChangeEvent event : events) {
        store.append(event);
      }
      store.flush();
      assertThat(store.backlog()).as("events not written").isZero();
    }
  }

  private HistoryDatabase connection() {
    HistoryDatabase connection = new HistoryDatabase(db.settings);
    connections.add(connection);
    return connection;
  }

  private Thinner thinner(String bands) {
    return thinner(settings(bands), Thinner.FIRST_SLICE);
  }

  private Thinner thinner(ThinningSettings settings, int firstSlice) {
    return new Thinner(settings, connection(), clock, board, stopping::get, firstSlice);
  }

  /** The night's run from its start to its end. */
  private void run(Thinner thinner) {
    assertThat(thinner.tick()).as("a run is due").isTrue();
    steps(thinner, 100_000);
  }

  /** Takes steps until the run pauses or ends, at most {@code max}; returns how many it took. */
  private static int steps(Thinner thinner, int max) {
    int n = 0;
    while (n < max && thinner.step()) {
      n++;
    }
    return n;
  }

  private List<String> seqs(String table) throws SQLException {
    return db.texts("select seq from " + db.s + "." + table + " order by seq");
  }

  private long count(String table) throws SQLException {
    return db.longOf("select count(*) from " + db.s + "." + table);
  }

  private long oid(String table) throws SQLException {
    return db.longOf("select '" + db.s + "." + table + "'::regclass::oid");
  }

  private String bounds(String table) throws SQLException {
    return db.texts("select pg_get_expr(relpartbound, oid) from pg_class where oid = '" + db.s + "." + table + "'::regclass").get(0);
  }

  private List<String> leftovers() throws SQLException {
    return db.texts("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + db.s
        + "' and c.relname like 'events\\_%\\_thin%' union all select conname from pg_constraint c join pg_namespace n on n.oid = c.connamespace "
        + "where n.nspname = '" + db.s + "' and conname like 'events\\_%\\_thin%'");
  }

  /** The 18 events of 2026-12-17 from 10:00:00 that {@link #aDayKeepsWhatTheRuleSays} thins to 13. */
  private void aDayOfThreeObjects() {
    String d = "2026-12-17";
    Track a = new Track(seq);
    Track b = new Track(seq);
    Track c = new Track(seq);
    write(
        Track.layerCreated(seq, at(d, "10:00:00")), //  1 kept: no move
        a.create(at(d, "10:00:00")), //                  2 kept: no move
        a.move(at(d, "10:00:01")), //                    3 kept: the first move of its 10 s, and of the day
        a.move(at(d, "10:00:02")), //                    4 removed
        a.move(at(d, "10:00:03")), //                    5 removed
        a.userMove(at(d, "10:00:04")), //                6 kept: a user made it
        a.change(at(d, "10:00:05")), //                  7 kept: more than a move
        a.move(at(d, "10:00:06")), //                    8 removed
        a.move(at(d, "10:00:11")), //                    9 kept: the first move of the next 10 s
        a.move(at(d, "10:00:12")), //                   10 removed
        a.move(at(d, "10:00:19")), //                   11 kept: the object's last move of the day
        b.create(at(d, "10:00:00")), //                 12 kept
        b.move(at(d, "10:00:30")), //                   13 kept: its only move
        c.create(at(d, "10:00:00")), //                 14 kept
        c.move(at(d, "10:00:01")), //                   15 kept: first
        c.move(at(d, "10:00:02")), //                   16 removed
        c.move(at(d, "10:00:03")), //                   17 kept: last
        c.delete(at(d, "10:00:04"))); //                18 kept: no move
  }

  private static final List<String> KEPT = List.of("1", "2", "3", "6", "7", "9", "11", "12", "13", "14", "15", "17", "18");

  @Test
  void aDayKeepsWhatTheRuleSays() throws SQLException {
    aDayOfThreeObjects();
    Track young = new Track(seq); // yesterday, by the test's clock: younger than any band
    write(young.create(at("2026-12-19", "10:00:00")), young.move(at("2026-12-19", "10:00:01")), young.move(at("2026-12-19", "10:00:02")),
        young.move(at("2026-12-19", "10:00:03")), young.move(at("2026-12-20", "01:00:01")), young.move(at("2026-12-20", "01:00:02")),
        young.move(at("2026-12-20", "01:00:03")));
    assertThat(db.longOf("select count(*) from " + db.s + ".events_20261217 where move_only")).as("the store marked the moves").isEqualTo(12);
    String boundsBefore = bounds("events_20261217");
    long yesterday = oid("events_20261219");
    long today = oid("events_20261220");
    long tomorrow = oid("events_20261221");
    PictureStore.Stored pictureBefore = load();

    run(thinner("1d:10s"));

    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(db.texts("select day || ' ' || interval_seconds || ' ' || rows_before || ' ' || rows_after || ' ' || (bytes_before > 0) "
        + "|| ' ' || (bytes_after > 0) || ' ' || (run_started <= applied_at) from " + db.s + ".history_thinning"))
        .containsExactly("2026-12-17 10 18 13 true true true");
    // the day is a partition again, with the bounds it had, its index is the event table's, and nothing is left over
    assertThat(bounds("events_20261217")).isEqualTo(boundsBefore);
    assertThat(db.longOf("select count(*) from pg_inherits where inhrelid = '" + db.s + ".events_20261217_id_at_idx'::regclass "
        + "and inhparent = '" + db.s + ".events_id_at'::regclass")).isEqualTo(1);
    assertThat(leftovers()).isEmpty();
    assertThat(db.longOf("select count(*) from " + db.s + ".events where at >= '2026-12-17' and at < '2026-12-18'")).isEqualTo(13);
    // yesterday, today and tomorrow are the tables they were
    assertThat(List.of(oid("events_20261219"), oid("events_20261220"), oid("events_20261221"))).containsExactly(yesterday, today, tomorrow);
    assertThat(count("events_20261219") + count("events_20261220")).isEqualTo(7);
    assertThat(load()).isEqualTo(pictureBefore); // the current state was never touched
    HistoryStatus status = board.current();
    assertThat(status.state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(status.partitionsThinned()).isEqualTo(1);
    assertThat(status.rowsRemoved()).isEqualTo(5);
    assertThat(status.lastRunStartedMillis()).isEqualTo(NOW.toEpochMilli());
    assertThat(status.lastRunEndedMillis()).isEqualTo(NOW.toEpochMilli());
    assertThat(status.oldestDayNotAtBand()).isNull();
    assertThat(status.nextRunMillis()).isEqualTo(Instant.parse("2026-12-21T02:00:00Z").toEpochMilli());
    assertThat(status.lastError()).isNull();
    assertThat(status.thinningDay()).isNull();
  }

  @Test
  void theSameRowsAreKeptWhenEveryObjectIsASliceOfItsOwn() throws SQLException {
    aDayOfThreeObjects();

    run(thinner(settings("1d:10s"), 1));

    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(leftovers()).isEmpty();
  }

  @Test
  void theWriterStillWritesIntoAThinnedDay() throws SQLException {
    aDayOfThreeObjects();
    run(thinner("1d:10s"));

    Track late = new Track(seq);
    write(late.create(at("2026-12-17", "12:00:00")), late.move(at("2026-12-17", "12:00:01")));

    assertThat(count("events_20261217")).isEqualTo(15);
    assertThat(count("events_default")).isZero();
  }

  @Test
  void theIntervalsAreCountedFromMidnightUtc() throws SQLException {
    Track a = new Track(seq);
    write(a.create(at("2026-12-17", "00:00:00")), //    1
        a.move(at("2026-12-17", "00:00:59")), //         2 kept: the first minute's first, and the day's first
        a.move(at("2026-12-17", "00:01:00")), //         3 kept: the second minute's first (counted from 00:00:59 it would go)
        a.move(at("2026-12-17", "00:01:30")), //         4 removed
        a.move(at("2026-12-17", "00:01:59")), //         5 removed
        a.move(at("2026-12-17", "00:02:10")), //         6 kept: the third minute's first
        a.move(at("2026-12-17", "00:02:20"))); //        7 kept: the day's last

    run(thinner("1d:1m"));

    assertThat(seqs("events_20261217")).containsExactly("1", "2", "3", "6", "7");
  }

  @Test
  void aDayIsThinnedAgainWithEachCoarserBandItEnters() throws SQLException {
    Track a = new Track(seq);
    List<ChangeEvent> events = new ArrayList<>(List.of(a.create(at("2026-12-17", "10:00:00"))));
    for (int second = 0; second < 180; second++) { // a move a second for three minutes
      events.add(a.move(at("2026-12-17", "10:00:00").plusSeconds(second)));
    }
    Track old = new Track(seq); // a day already 15 days old when thinning first sees it
    events.add(old.create(at("2026-12-04", "10:00:00")));
    for (int second = 0; second < 180; second++) {
      events.add(old.move(at("2026-12-04", "10:00:00").plusSeconds(second)));
    }
    write(events.toArray(ChangeEvent[]::new));
    String bands = "1d:10s,7d:1m,30d:10m";

    run(thinner(bands));
    // 2026-12-17: one move per 10 s is 18, and the last one; 2026-12-04 goes straight to one a minute: 3 and the last
    assertThat(count("events_20261217")).isEqualTo(1 + 18 + 1);
    assertThat(count("events_20261204")).isEqualTo(1 + 3 + 1);
    assertThat(db.texts("select day || ' ' || interval_seconds || ' ' || rows_before || ' ' || rows_after from " + db.s
        + ".history_thinning order by day")).containsExactly("2026-12-04 60 181 5", "2026-12-17 10 181 20");

    clock.set(Instant.parse("2026-12-21T02:00:10Z")); // the next night: nothing has entered a new band
    Thinner next = thinner(bands);
    run(next);
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isEqualTo(2);
    assertThat(board.current().partitionsThinned()).isZero();
    String written = " where day < '2026-12-20'"; // the store's empty days for the test's today and tomorrow age too

    clock.set(Instant.parse("2026-12-26T02:00:10Z")); // 2026-12-17 ended more than 7 days ago
    run(next);
    assertThat(count("events_20261217")).isEqualTo(1 + 3 + 1);
    assertThat(db.texts("select day || ' ' || interval_seconds || ' ' || rows_before || ' ' || rows_after from " + db.s
        + ".history_thinning" + written + " order by day, interval_seconds")).containsExactly("2026-12-04 60 181 5", "2026-12-17 10 181 20",
        "2026-12-17 60 20 5");

    clock.set(Instant.parse("2027-01-20T02:00:10Z")); // both are older than 30 days: one move per 10 minutes
    run(next);
    assertThat(count("events_20261217")).isEqualTo(1 + 1 + 1);
    assertThat(count("events_20261204")).isEqualTo(1 + 1 + 1);
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning" + written)).isEqualTo(5);
    // an empty day is at its band without a copy
    assertThat(db.texts("select distinct rows_before || ' ' || rows_after from " + db.s + ".history_thinning where day >= '2026-12-20'"))
        .containsExactly("0 0");
  }

  @Test
  void aDayWithNothingToRemoveStaysTheTableItWas() throws SQLException {
    Track a = new Track(seq);
    write(Track.layerCreated(seq, at("2026-12-17", "10:00:00")), a.create(at("2026-12-17", "10:00:00")), a.move(at("2026-12-17", "10:00:05")),
        a.move(at("2026-12-17", "10:00:15")), a.userMove(at("2026-12-17", "10:00:16")));
    long before = oid("events_20261217");

    Thinner thinner = thinner("1d:10s");
    run(thinner);

    assertThat(oid("events_20261217")).isEqualTo(before);
    assertThat(count("events_20261217")).isEqualTo(5);
    assertThat(leftovers()).isEmpty();
    assertThat(db.texts("select day || ' ' || interval_seconds || ' ' || rows_before || ' ' || rows_after || ' ' "
        + "|| (bytes_before = bytes_after) from " + db.s + ".history_thinning")).containsExactly("2026-12-17 10 5 5 true");
    assertThat(board.current().rowsRemoved()).isZero();

    clock.set(Instant.parse("2026-12-21T02:00:10Z"));
    run(thinner); // at its band: not copied again
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isEqualTo(1);
  }

  @Test
  void aRunStoppedHalfwayLeavesTheDayWholeAndTheNextRunDropsTheHalfMadeCopy() throws SQLException {
    aDayOfThreeObjects();
    long before = oid("events_20261217");
    Thinner stopped = thinner(settings("1d:10s"), 1);
    assertThat(stopped.tick()).isTrue();
    assertThat(steps(stopped, 3)).isEqualTo(3); // the plan, the day's start, and the first object's slice
    assertThat(board.current().state()).isEqualTo(HistoryStatus.RUNNING);
    assertThat(board.current().thinningDay()).isEqualTo("2026-12-17");
    connections.forEach(HistoryDatabase::close); // the server stops here, or dies

    assertThat(oid("events_20261217")).isEqualTo(before);
    assertThat(count("events_20261217")).isEqualTo(18);
    assertThat(count("events_20261217_thin")).isBetween(1L, 12L); // one object's rows
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isZero();

    run(thinner("1d:10s")); // the next start's run

    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(leftovers()).isEmpty();
  }

  @Test
  void aRunDropsEveryHalfMadeCopyAlsoOfADayThatIsNotDue() throws SQLException {
    aDayOfThreeObjects();
    run(thinner("1d:10s")); // 2026-12-17 is at its band, and 2026-12-20 is too young for any: neither is copied by the next run
    // as a run stopped halfway would leave them, e.g. before an admin made the bands coarser
    db.sql("create table " + db.s + ".events_20261217_thin (like " + db.s + ".events)",
        "create table " + db.s + ".events_20261220_thin (like " + db.s + ".events)",
        "create table " + db.s + ".events_notes_thin (like " + db.s + ".events)"); // not a day's copy: not thinning's to drop

    clock.set(Instant.parse("2026-12-21T02:00:10Z"));
    run(thinner("1d:10s"));

    assertThat(db.texts("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + db.s
        + "' and c.relkind = 'r' and c.relname like '%\\_thin' order by 1")).containsExactly("events_notes_thin");
    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(board.current().partitionsThinned()).isZero();
  }

  @Test
  void aStoppingServerTakesNoFurtherStep() throws SQLException {
    aDayOfThreeObjects();
    Thinner thinner = thinner(settings("1d:10s"), 1);
    assertThat(thinner.tick()).isTrue();
    assertThat(steps(thinner, 2)).isEqualTo(2);

    stopping.set(true);

    assertThat(thinner.step()).isFalse();
    assertThat(count("events_20261217")).isEqualTo(18);
    assertThat(count("events_20261217_thin")).isZero();
  }

  @Test
  void aSwapThatCannotGetItsLocksIsTriedAgainAMinuteLater() throws SQLException {
    aDayOfThreeObjects();
    Thinner thinner = thinner("1d:10s");
    try (Connection writer = db.connect(); Statement st = writer.createStatement()) {
      writer.setAutoCommit(false);
      st.execute("lock table " + db.s + ".events in row exclusive mode"); // what a write in flight holds

      long started = System.nanoTime();
      assertThat(thinner.tick()).isTrue();
      steps(thinner, 100_000); // the copy goes on beside the writer; the swap gives up
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(HistoryDatabase.LOCK_SECONDS + 15));

      assertThat(board.current().state()).isEqualTo(HistoryStatus.RUNNING);
      assertThat(count("events_20261217")).isEqualTo(18);
      assertThat(count("events_20261217_thin")).isEqualTo(13);
      clock.advance(Duration.ofSeconds(59));
      assertThat(thinner.tick()).as("not before the pause has passed").isFalse();
      writer.rollback(); // the write is done
    }
    clock.advance(Duration.ofSeconds(1));
    assertThat(thinner.tick()).isTrue();
    steps(thinner, 100_000);

    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(leftovers()).isEmpty();
    assertThat(board.current().state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(board.current().partitionsThinned()).isEqualTo(1);
  }

  @Test
  void aSwapThatNeverGetsItsLocksLeavesTheDayForTheNextNight() throws SQLException {
    aDayOfThreeObjects();
    Thinner thinner = thinner("1d:10s");
    try (Connection writer = db.connect(); Statement st = writer.createStatement()) {
      writer.setAutoCommit(false);
      st.execute("lock table " + db.s + ".events in row exclusive mode");
      assertThat(thinner.tick()).isTrue();
      for (int tries = 0; tries < Thinner.MAX_SWAP_TRIES; tries++) {
        assertThat(board.current().state()).isEqualTo(HistoryStatus.RUNNING);
        steps(thinner, 100_000);
        clock.advance(Thinner.SWAP_PAUSE);
        thinner.tick();
      }
      writer.rollback();
    }

    assertThat(board.current().state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(board.current().partitionsThinned()).isZero();
    assertThat(board.current().oldestDayNotAtBand()).isEqualTo("2026-12-17");
    assertThat(count("events_20261217")).isEqualTo(18);
    assertThat(leftovers()).isEmpty();
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isZero();
  }

  @Test
  void aDatabaseThatGoesAwayStopsTheRunAndTheNextNightGoesOn() throws SQLException {
    aDayOfThreeObjects();
    HistoryDatabase connection = connection();
    Thinner thinner = new Thinner(settings("1d:10s"), connection, clock, board, stopping::get, 1);
    assertThat(thinner.tick()).isTrue();
    assertThat(steps(thinner, 3)).isEqualTo(3);

    db.sql("select pg_terminate_backend(" + connection.backendPid() + ")"); // the database ends the session, as when it stops
    assertThat(thinner.step()).isFalse();

    HistoryStatus failed = board.current();
    assertThat(failed.state()).isEqualTo(HistoryStatus.FAILED);
    assertThat(failed.lastError()).isNotBlank().doesNotContain("insert into");
    assertThat(failed.lastRunEndedMillis()).isEqualTo(NOW.toEpochMilli());
    assertThat(count("events_20261217")).isEqualTo(18);
    assertThat(thinner.tick()).as("not again the same night").isFalse();
    clock.advance(Duration.ofHours(3));
    assertThat(thinner.tick()).isFalse();
    assertThat(board.current().state()).isEqualTo(HistoryStatus.FAILED);

    clock.set(Instant.parse("2026-12-21T02:00:00Z"));
    run(thinner);

    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(leftovers()).isEmpty();
    assertThat(board.current().state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(board.current().lastError()).isNull();
  }

  @Test
  void noNewDayIsStartedAfterTheWindowButAStartedDayIsFinished() throws SQLException {
    aDayOfThreeObjects();
    Track older = new Track(seq);
    write(older.create(at("2026-12-15", "10:00:00")), older.move(at("2026-12-15", "10:00:01")), older.move(at("2026-12-15", "10:00:02")),
        older.move(at("2026-12-15", "10:00:03")));
    Thinner thinner = thinner(settings("1d:10s"), 1);
    assertThat(thinner.tick()).isTrue();
    assertThat(steps(thinner, 2)).isEqualTo(2); // the plan, and the older day's start
    assertThat(board.current().thinningDay()).isEqualTo("2026-12-15");

    clock.set(Instant.parse("2026-12-20T04:00:00Z")); // the window has ended
    steps(thinner, 100_000);

    assertThat(count("events_20261215")).as("the started day is finished").isEqualTo(3);
    assertThat(count("events_20261217")).as("the next day is not started").isEqualTo(18);
    HistoryStatus status = board.current();
    assertThat(status.state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(status.partitionsThinned()).isEqualTo(1);
    assertThat(status.oldestDayNotAtBand()).isEqualTo("2026-12-17");
    assertThat(leftovers()).isEmpty();

    clock.set(Instant.parse("2026-12-21T02:00:00Z"));
    run(thinner);
    assertThat(seqs("events_20261217")).isEqualTo(KEPT);
    assertThat(board.current().oldestDayNotAtBand()).isNull();
  }

  @Test
  void aRunStartsOnceANightAlsoWhenTheServerStartsInsideTheWindow() throws SQLException {
    write(Track.layerCreated(seq, NOW)); // the tables
    Thinner thinner = thinner("1d:10s");

    clock.set(Instant.parse("2026-12-20T14:00:00Z")); // started in the afternoon: nothing until the night
    assertThat(thinner.tick()).isFalse();
    assertThat(board.current().state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(board.current().nextRunMillis()).isEqualTo(Instant.parse("2026-12-21T02:00:00Z").toEpochMilli());
    assertThat(board.current().lastRunStartedMillis()).isNull();

    clock.set(Instant.parse("2026-12-21T03:30:00Z")); // as if started at half past three: inside the window
    run(thinner);
    assertThat(board.current().lastRunStartedMillis()).isEqualTo(Instant.parse("2026-12-21T03:30:00Z").toEpochMilli());
    assertThat(thinner.tick()).as("once a night").isFalse();
    clock.set(Instant.parse("2026-12-21T04:00:00Z"));
    assertThat(thinner.tick()).isFalse();
    clock.set(Instant.parse("2026-12-22T01:59:59Z"));
    assertThat(thinner.tick()).isFalse();
    clock.set(Instant.parse("2026-12-22T02:00:00Z"));
    assertThat(thinner.tick()).isTrue();
  }

  /** The external review's ARK-7 (owner AVB): each night's run first makes the days ahead, with thinning on or off. */
  @Test
  void everyNightsRunMakesTheDaysAheadAlsoWithThinningOff() throws SQLException {
    write(Track.layerCreated(seq, NOW)); // the start made 2026-12-20 and seven days ahead
    assertThat(db.longOf("select count(*) from pg_class where oid = to_regclass('" + db.s + ".events_20261228')")).isZero();

    clock.set(Instant.parse("2026-12-25T02:00:10Z"));
    Thinner off = thinner(settings("1d:10s").enabled(false), Thinner.FIRST_SLICE);
    assertThat(off.tick()).isTrue();
    assertThat(steps(off, 100)).as("the days ahead are the whole run").isZero();

    assertThat(db.texts("select c.relname from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = '" + db.s
        + ".events'::regclass and c.relname > 'events_20261227' and c.relname < 'events_d' order by 1"))
        .containsExactly("events_20261228", "events_20261229", "events_20261230", "events_20261231", "events_20270101");
    assertThat(board.current()).as("off stays off").isEqualTo(HistoryStatus.TURNED_OFF);
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isZero();
    assertThat(off.tick()).as("once a night").isFalse();

    clock.set(Instant.parse("2026-12-27T02:00:10Z"));
    run(thinner("1d:10s")); // with thinning on, the same first
    assertThat(db.longOf("select count(*) from pg_inherits where inhrelid = to_regclass('" + db.s + ".events_20270103')")).isEqualTo(1);
  }

  @Test
  void afterARestartTheMonitorHasTheLastRunFromTheRecord() throws SQLException {
    aDayOfThreeObjects();
    run(thinner("1d:10s"));

    clock.set(Instant.parse("2026-12-20T09:00:00Z")); // a new server, in the morning
    Thinner restarted = thinner("1d:10s");
    assertThat(restarted.tick()).isFalse();

    HistoryStatus status = board.current();
    assertThat(status.state()).isEqualTo(HistoryStatus.IDLE);
    assertThat(status.lastRunStartedMillis()).isEqualTo(NOW.toEpochMilli());
    assertThat(status.partitionsThinned()).isEqualTo(1);
    assertThat(status.rowsRemoved()).isEqualTo(5);
  }

  private PictureStore.Stored load() {
    try (PostgresPictureStore store = new PostgresPictureStore(db.settings, TestDatabase.JSON, Clock.fixed(NOW, ZoneOffset.UTC))) {
      return store.load();
    }
  }
}
