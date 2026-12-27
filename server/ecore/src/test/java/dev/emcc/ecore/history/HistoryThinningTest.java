package dev.emcc.ecore.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.ECore;
import dev.emcc.ecore.ECoreConfig;
import dev.emcc.ecore.monitor.MonitorSnapshot;
import dev.emcc.ecore.persistence.PictureHealth;
import dev.emcc.ecore.persistence.PictureStoreChoice;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import dev.emcc.ecore.persistence.PostgresSettings;
import dev.emcc.ecore.runtime.ManualTime;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The history worker in a worker runtime, and thinning as ECore starts and stops it (ADR-0073 points
 * 1, 5, 7 and 11): days are thinned while the picture is written, a stop during a copy is prompt and
 * leaves the day whole, and the Monitor has thinning's state. The tests with a database are skipped
 * without {@code -Demc2.test.postgres} (see {@link TestDatabase}).
 *
 * <p>The clock is the real one, since the picture's writer writes today's partition: the old days are
 * days before today, and the night's window is set to have just begun.
 */
class HistoryThinningTest {

  private final ManualTime time = new ManualTime();
  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults().time(time));
  private final AtomicLong seq = new AtomicLong();
  private TestDatabase db;

  @AfterEach
  void close() throws SQLException {
    runtime.close();
    if (db != null) {
      db.close();
    }
  }

  /** On, one band of one move per 10 s after a day, with a window that began a minute ago. */
  private static ThinningSettings startingNow() {
    LocalTime aMinuteAgo = LocalTime.ofInstant(Instant.now().minusSeconds(60), ZoneOffset.UTC).withSecond(0).withNano(0);
    return new ThinningSettings(true, ThinningSettings.parseBands("1d:10s"), aMinuteAgo, Duration.ofHours(2), ZoneOffset.UTC);
  }

  private static String name(LocalDate day) {
    return "events_" + day.toString().replace("-", "");
  }

  /**
   * A day made old: {@code objects} objects, each with a move a second for {@code seconds} seconds from 10:00 UTC, by a
   * plugin's link. With one move per 10 s, an object keeps a move of every 10 s and its last one.
   */
  private void aDayOfMoves(LocalDate day, int objects, int seconds) throws SQLException {
    Track first = new Track(seq); // through the store, so that the day has its partition
    try (PostgresPictureStore store = new PostgresPictureStore(db.settings, TestDatabase.JSON, Clock.systemUTC())) {
      store.load();
      store.append(first.create(day.atTime(9, 0).toInstant(ZoneOffset.UTC)));
      store.flush();
      assertThat(store.backlog()).isZero();
    }
    db.sql("insert into " + db.s + ".events (seq, at, entity, op, id, version, move_only, meta, state) "
        + "select 1000000000 + o * 100000 + n, '" + day + "T10:00:00Z'::timestamptz + n * interval '1 second', 'O', 'U', "
        + "('00000000-0000-4000-8000-' || lpad(o::text, 12, '0'))::uuid, n + 2, true, "
        + "'{\"by\": {\"plugin\": \"simulator\", \"system\": \"sim\"}}'::jsonb, jsonb_build_object('n', n, 'pad', repeat('x', 300)) "
        + "from generate_series(1, " + objects + ") o, generate_series(0, " + (seconds - 1) + ") n");
  }

  private static long kept(int objects, int seconds) {
    return 1 + (long) objects * ((seconds + 9) / 10 + (seconds % 10 == 1 ? 0 : 1));
  }

  /** The history worker's sessions in the database whose last statement was in this test's schema; a closed one may show for a moment. */
  private long historySessions() throws SQLException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    long sessions;
    do {
      sessions = db.longOf("select count(*) from pg_stat_activity where application_name = 'emcc-history' and query like '%"
          + db.s + ".events%' and pid <> pg_backend_pid()");
      if (sessions > 0) {
        LockSupport.parkNanos(20_000_000);
      }
    } while (sessions > 0 && System.nanoTime() < deadline);
    return sessions;
  }

  @Test
  void turnedOffItThinsNothingAndADatabaseThatCannotBeReachedStaysQuiet() {
    // nothing listens on this port: the night's connection fails
    PostgresSettings nowhere = new PostgresSettings("127.0.0.1", 1, "emcc", "emcc", "none", "emcc");

    HistoryThinning thinning = HistoryThinning.start(runtime, startingNow().enabled(false), nowhere, Clock.systemUTC());
    time.advanceSettled(HistoryThinning.TICK, runtime); // the night's run: only the days ahead, which cannot be made
    time.advanceSettled(HistoryThinning.TICK, runtime);

    assertThat(thinning.status()).isEqualTo(HistoryStatus.TURNED_OFF);
    assertThat(runtime.owner(HistoryThinning.OWNER).workers()).hasSize(1); // the worker runs for the days ahead (ARK-7)
    thinning.stop();
  }

  /** The external review's ARK-7 (owner AVB): the days ahead are the worker's each night, whether it thins or not. */
  @Test
  void turnedOffTheWorkerStillMakesTheDaysAheadAndThinsNothing() throws Exception {
    db = TestDatabase.open();
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    aDayOfMoves(today.minusDays(5), 20, 100);
    long old = db.longOf("select count(*) from " + db.s + "." + name(today.minusDays(5)));
    // as after some nights: the start made today's day and seven ahead; the last three are not there yet
    db.sql("drop table " + db.s + "." + name(today.plusDays(5)) + ", " + db.s + "." + name(today.plusDays(6)) + ", " + db.s + "."
        + name(today.plusDays(7)));
    HistoryThinning thinning = HistoryThinning.start(runtime, startingNow().enabled(false), db.settings, Clock.systemUTC());

    time.advanceSettled(HistoryThinning.TICK, runtime);

    assertThat(thinning.status()).isEqualTo(HistoryStatus.TURNED_OFF);
    for (int ahead = 0; ahead <= 7; ahead++) {
      assertThat(db.longOf("select count(*) from pg_inherits where inhrelid = to_regclass('" + db.s + "." + name(today.plusDays(ahead))
          + "') and inhparent = '" + db.s + ".events'::regclass")).as("the day %s ahead", ahead).isEqualTo(1);
    }
    assertThat(db.longOf("select count(*) from " + db.s + "." + name(today.minusDays(5)))).as("nothing is thinned").isEqualTo(old);
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isZero();
    thinning.stop();
  }

  @Test
  void aDatabaseThatCannotBeReachedShowsAsFailedAndTheWorkerGoesOn() {
    PostgresSettings nowhere = new PostgresSettings("127.0.0.1", 1, "emcc", "emcc", "pw-never-shown", "emcc");
    HistoryThinning thinning = HistoryThinning.start(runtime, startingNow(), nowhere, Clock.systemUTC());

    time.advanceSettled(HistoryThinning.TICK, runtime);

    assertThat(thinning.status().state()).isEqualTo(HistoryStatus.FAILED);
    assertThat(thinning.status().lastError()).isNotBlank().doesNotContain("pw-never-shown");
    time.advanceSettled(HistoryThinning.TICK, runtime); // the worker still takes its ticks
    assertThat(thinning.status().state()).isEqualTo(HistoryStatus.FAILED);
    thinning.stop();
  }

  @Test
  void theWorkerThinsOldDaysWhileThePictureIsWritten() throws Exception {
    db = TestDatabase.open();
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    List<LocalDate> days = List.of(today.minusDays(6), today.minusDays(5), today.minusDays(4));
    for (LocalDate day : days) {
      aDayOfMoves(day, 100, 300);
    }
    // The picture's writer, as the persistence worker: a change and a flush, over and over, into today's partition
    AtomicBoolean done = new AtomicBoolean();
    AtomicLong written = new AtomicLong();
    AtomicReference<Throwable> writerFailed = new AtomicReference<>();
    AtomicReference<PictureHealth> health = new AtomicReference<>();
    AtomicLong failedWrites = new AtomicLong();
    Thread writer = new Thread(() -> {
      try (PostgresPictureStore store = new PostgresPictureStore(db.settings, TestDatabase.JSON, Clock.systemUTC())) {
        store.load();
        Track track = new Track(seq);
        store.append(track.create(Instant.now()));
        written.incrementAndGet();
        while (!done.get()) {
          for (int i = 0; i < 20; i++) {
            store.append(track.move(Instant.now()));
            written.incrementAndGet();
          }
          store.flush();
          failedWrites.addAndGet(store.takeStats().failedWrites);
        }
        store.flushNow();
        health.set(store.health());
      } catch (Throwable t) {
        writerFailed.set(t);
      }
    }, "test-picture-writer");
    writer.start();
    try {
      HistoryThinning thinning = HistoryThinning.start(runtime, startingNow(), db.settings, Clock.systemUTC());

      time.advanceSettled(HistoryThinning.TICK, runtime); // the tick starts the run; settled when the run has ended

      HistoryStatus status = thinning.status();
      assertThat(status.lastError()).isNull();
      assertThat(status.state()).isEqualTo(HistoryStatus.IDLE);
      assertThat(status.partitionsThinned()).isEqualTo(3);
      assertThat(status.rowsRemoved()).isEqualTo(3 * (1 + 100 * 300 - kept(100, 300)));
      assertThat(status.bytesFreed()).isPositive();
      assertThat(status.oldestDayNotAtBand()).isNull();
      thinning.stop();
    } finally {
      done.set(true);
      writer.join(60_000);
    }
    assertThat(writerFailed.get()).isNull();
    assertThat(writer.isAlive()).isFalse();
    for (LocalDate day : days) {
      assertThat(db.longOf("select count(*) from " + db.s + "." + name(day))).as("%s", day).isEqualTo(kept(100, 300));
    }
    // the writes went on: none failed, none waits, and every one is in today's partition
    assertThat(failedWrites.get()).isZero();
    assertThat(health.get().state()).isEqualTo(PictureHealth.OK);
    assertThat(health.get().backlog()).isZero();
    assertThat(written.get()).isGreaterThan(100);
    assertThat(db.longOf("select count(*) from " + db.s + ".events where seq < 1000000000 and at > now() - interval '1 hour'"))
        .isEqualTo(written.get());
    assertThat(db.longOf("select count(*) from " + db.s + ".events_default")).isZero();
  }

  @Test
  void aStopDuringACopyIsPromptAndLeavesTheDayWholeForTheNextRun() throws Exception {
    db = TestDatabase.open();
    LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(5);
    aDayOfMoves(day, 400, 300);
    long rows = db.longOf("select count(*) from " + db.s + "." + name(day));
    long table = db.longOf("select '" + db.s + "." + name(day) + "'::regclass::oid");
    HistoryThinning thinning = HistoryThinning.start(runtime, startingNow(), db.settings, Clock.systemUTC());

    time.advance(HistoryThinning.TICK); // the run starts and goes on by itself
    long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
    while (thinning.status().thinningDay() == null && System.nanoTime() < deadline) {
      LockSupport.parkNanos(1_000_000);
    }
    assertThat(thinning.status().thinningDay()).as("the copy is under way").isEqualTo(day.toString());
    assertThat(db.longOf("select count(*) from pg_stat_activity where application_name = 'emcc-history' and query like '%"
        + db.s + ".events%' and pid <> pg_backend_pid()")).as("the worker's own connection").isEqualTo(1);
    long started = System.nanoTime();
    thinning.stop();
    Duration stopTook = Duration.ofNanos(System.nanoTime() - started);

    assertThat(stopTook).isLessThan(Duration.ofSeconds(10));
    assertThat(runtime.owner(HistoryThinning.OWNER).isStopped()).isTrue();
    assertThat(db.longOf("select '" + db.s + "." + name(day) + "'::regclass::oid")).isEqualTo(table);
    assertThat(db.longOf("select count(*) from " + db.s + "." + name(day))).isEqualTo(rows);
    assertThat(db.longOf("select count(*) from " + db.s + ".history_thinning")).isZero();
    assertThat(historySessions()).as("the second connection is closed").isZero();

    // The next start: its run drops what was left and thins the day
    ManualTime nextTime = new ManualTime();
    try (WorkerRuntime next = WorkerRuntime.start(RuntimeConfig.defaults().time(nextTime))) {
      HistoryThinning again = HistoryThinning.start(next, startingNow(), db.settings, Clock.systemUTC());
      nextTime.advanceSettled(HistoryThinning.TICK, next);
      assertThat(again.status().lastError()).isNull();
      assertThat(again.status().partitionsThinned()).isEqualTo(1);
      again.stop();
    }
    assertThat(db.longOf("select count(*) from " + db.s + "." + name(day))).isEqualTo(kept(400, 300));
    assertThat(db.texts("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + db.s
        + "' and c.relname like 'events\\_%\\_thin%'")).isEmpty();
  }

  @Test
  void withTheFileStoreTheMonitorSaysNoHistoryIsKept() {
    try (ECore core = new ECore()) {
      core.start();

      MonitorSnapshot snapshot = core.monitor().snapshot();

      assertThat(snapshot.core().history()).isEqualTo(HistoryStatus.NO_HISTORY);
      assertThat(snapshot.coreWorkers()).noneMatch(w -> w.owner().equals(HistoryThinning.OWNER));
    }
  }

  @Test
  void withPostgresqlECoreStartsThinningAndTheMonitorHasItsState() throws Exception {
    db = TestDatabase.open();
    ECoreConfig config = ECoreConfig.defaults().picture(PictureStoreChoice.postgres(db.settings));
    try (ECore core = new ECore(config)) {
      core.start();

      MonitorSnapshot snapshot = core.monitor().snapshot();

      assertThat(snapshot.core().history().state()).isEqualTo(HistoryStatus.IDLE);
      assertThat(snapshot.core().history().nextRunMillis()).isGreaterThan(snapshot.atMillis());
      assertThat(snapshot.coreWorkers()).anyMatch(w -> w.owner().equals(HistoryThinning.OWNER) && w.name().equals("history"));
    }
    try (ECore core = new ECore(config.thinning(config.thinning().enabled(false)))) {
      core.start();

      MonitorSnapshot snapshot = core.monitor().snapshot();

      assertThat(snapshot.core().history()).isEqualTo(HistoryStatus.TURNED_OFF);
      // the worker runs all the same: each night it makes the event table's days ahead (ARK-7)
      assertThat(snapshot.coreWorkers()).anyMatch(w -> w.owner().equals(HistoryThinning.OWNER));
    }
  }
}
