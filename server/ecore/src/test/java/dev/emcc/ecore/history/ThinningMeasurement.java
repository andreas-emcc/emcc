package dev.emcc.ecore.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.persistence.PostgresPictureStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Not a test of the build: the measured run for the design note ({@code server/docs/history-thinning.md}, section 9).
 * It makes one large old day with rows of an event's real size and times its thinning. It runs only with {@code
 * -Demc2.test.postgres=<file>} and {@code -Demc2.thinning.measure=<objects>x<seconds>x<interval>}, e.g. {@code
 * 1000x2700x10}: 1 000 objects with a move a second for 2 700 s, thinned to one move per 10 s. It prints its figures
 * and drops its schema.
 */
class ThinningMeasurement {

  @Test
  void aLargeDay() throws Exception {
    String size = System.getProperty("emc2.thinning.measure");
    Assumptions.assumeTrue(size != null && size.matches("[0-9]+x[0-9]+x[0-9]+"), "no -Demc2.thinning.measure=<objects>x<seconds>x<interval>");
    String[] parts = size.split("x");
    int objects = Integer.parseInt(parts[0]);
    int seconds = Integer.parseInt(parts[1]);
    int interval = Integer.parseInt(parts[2]);
    try (TestDatabase db = TestDatabase.open()) {
      LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(5);
      String table = db.s + ".events_" + day.toString().replace("-", "");
      Track first = new Track(new AtomicLong());
      try (PostgresPictureStore store = new PostgresPictureStore(db.settings, TestDatabase.JSON, Clock.systemUTC())) {
        store.load();
        store.append(first.create(day.atTime(9, 0).toInstant(ZoneOffset.UTC)));
        store.flush();
      }
      long filling = System.nanoTime();
      for (int from = 1; from <= objects; from += 50) { // in parts: each statement well inside the connection's 60 s
        int to = Math.min(objects, from + 49);
        // A move's row as spike S8 measured it: about 810 bytes of state and 160 of meta. md5 of a random number: not compressible.
        db.sql("insert into " + db.s + ".events (seq, at, entity, op, id, version, move_only, meta, state) "
            + "select 1000000000 + o::bigint * 100000 + n, '" + day + "T10:00:00Z'::timestamptz + n * interval '1 second', 'O', 'U', "
            + "md5('object ' || o)::uuid, n + 2, true, "
            + "jsonb_build_object('requestId', gen_random_uuid(), 'previousVersion', n + 1, 'by', "
            + "jsonb_build_object('plugin', 'simulator', 'system', 'measurement-run-' || o)), "
            + "jsonb_build_object('id', md5('object ' || o)::uuid, 'version', n + 2, 'content', (select string_agg(md5(random()::text || g || o || n), '') "
            + "from generate_series(1, 23) g)) "
            + "from generate_series(" + from + ", " + to + ") o, generate_series(0, " + (seconds - 1) + ") n");
      }
      db.sql("analyze " + table);
      long rows = db.longOf("select count(*) from " + table);
      long bytes = db.longOf("select pg_total_relation_size('" + table + "'::regclass)");
      print("filled: %d rows, %.2f GiB with the index, %.0f bytes a row, in %.0f s", rows, bytes / 1073741824.0, (double) bytes / rows,
          (System.nanoTime() - filling) / 1e9);

      HistoryBoard board = new HistoryBoard(HistoryStatus.TURNED_OFF);
      LocalTime aMinuteAgo = LocalTime.ofInstant(Instant.now().minusSeconds(60), ZoneOffset.UTC).withSecond(0).withNano(0);
      ThinningSettings settings = new ThinningSettings(true, ThinningSettings.parseBands("1d:" + interval + "s"), aMinuteAgo,
          Duration.ofHours(2), ZoneOffset.UTC);
      HistoryDatabase connection = new HistoryDatabase(db.settings);
      Thinner thinner = new Thinner(settings, connection, Clock.systemUTC(), board, () -> false);
      try {
        assertThat(thinner.tick()).isTrue();
        long started = System.nanoTime();
        int steps = 0;
        long longest = 0;
        boolean more = true;
        while (more) {
          long step = System.nanoTime();
          more = thinner.step();
          longest = Math.max(longest, System.nanoTime() - step);
          steps++;
        }
        double took = (System.nanoTime() - started) / 1e9;
        HistoryStatus status = board.current();
        assertThat(status.lastError()).isNull();
        long after = db.longOf("select count(*) from " + table);
        long bytesAfter = db.longOf("select pg_total_relation_size('" + table + "'::regclass)");
        print("thinned to one move per %d s: %d of %d rows kept, %.2f of %.2f GiB, in %.0f s (%.0f rows read a second), %d steps, the "
            + "longest %.1f s; removed %d, freed %.2f GiB", interval, after, rows, bytesAfter / 1073741824.0, bytes / 1073741824.0, took,
            rows / took, steps, longest / 1e9, status.rowsRemoved(), status.bytesFreed() / 1073741824.0);
      } finally {
        connection.close();
      }
    }
  }

  private static void print(String format, Object... values) {
    System.out.println("[measure] " + String.format(Locale.ROOT, format, values));
  }
}
