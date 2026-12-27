package dev.emcc.ecore.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.TimeZone;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Not a test of the build: the measured run of schema step 2 for the design note ({@code
 * server/docs/picture-in-postgresql.md}, section 8). It makes an M11 database of a server in Sweden with large days, rows of
 * an event's real size spread evenly over each local day, and times M12's first start. It runs only with {@code
 * -Demc2.test.postgres=<file>} and {@code -Demc2.repair.measure=<rows a day>x<days>}, e.g. {@code 1000000x2}, prints its
 * figures and drops its schema.
 */
class RepairMeasurement {

  @Test
  void largeDays() throws Exception {
    String size = System.getProperty("emc2.repair.measure");
    Assumptions.assumeTrue(size != null && size.matches("[0-9]+x[0-9]+"), "no -Demc2.repair.measure=<rows a day>x<days>");
    int rows = Integer.parseInt(size.split("x")[0]);
    int days = Integer.parseInt(size.split("x")[1]);
    TimeZone before = TimeZone.getDefault();
    TimeZone.setDefault(TimeZone.getTimeZone("Europe/Stockholm"));
    try (M11Database db = M11Database.open()) {
      LocalDate first = LocalDate.parse("2026-12-01");
      long filling = System.nanoTime();
      for (int d = 0; d <= days; d++) { // M11's days, one more than filled: its "tomorrow"
        db.start(first.plusDays(d).atTime(12, 0).toInstant(ZoneOffset.UTC));
      }
      for (int d = 0; d < days; d++) {
        for (int part = 0; part < 10; part++) { // in parts: each statement well inside the connection's 60 s
          // spread over the local day 2026-12-0x 00:00+01 to 24:00+01, so one row in 24 is in the hour before UTC midnight
          db.sql("insert into " + db.s + ".events (seq, at, entity, op, id, version, move_only, meta, state) "
              + "select " + (d * 100_000_000L + part * 10_000_000L) + " + n, '" + first.plusDays(d) + "T00:00:00+01'::timestamptz + "
              + "(n * 10 + " + part + ") * interval '86400 seconds' / " + rows + ", 'O', 'U', md5('object ' || (n % 1000))::uuid, n, true, "
              + "jsonb_build_object('requestId', gen_random_uuid(), 'by', jsonb_build_object('plugin', 'simulator', 'system', 'measure')), "
              + "jsonb_build_object('n', n, 'content', repeat(md5(n::text), 23)) from generate_series(0, " + (rows / 10 - 1) + ") n");
        }
      }
      long total = db.longOf("select count(*) from " + db.s + ".events");
      long bytes = db.longOf("select sum(pg_total_relation_size(i.inhrelid)) from pg_inherits i where i.inhparent = '" + db.s
          + ".events'::regclass");
      print("filled: %d events in %d days of a server in Sweden, %.2f GiB, in %.0f s", total, days, bytes / 1073741824.0,
          (System.nanoTime() - filling) / 1e9);
      long hourBefore = db.longOf("select count(*) from " + db.s + ".events e where (select relname from pg_class where oid = e.tableoid) "
          + "<> 'events_' || to_char(e.at at time zone 'UTC', 'YYYYMMDD')");

      long started = System.nanoTime();
      try (PostgresPictureStore store = new PostgresPictureStore(db.settings, M11Database.JSON,
          Clock.fixed(Instant.parse("2026-12-20T08:00:00Z"), ZoneOffset.UTC))) {
        store.load();
      }
      double took = (System.nanoTime() - started) / 1e9;

      assertThat(db.longOf("select count(*) from " + db.s + ".events")).isEqualTo(total);
      assertThat(db.longOf("select count(*) from " + db.s + ".events e where (select relname from pg_class where oid = e.tableoid) "
          + "<> 'events_' || to_char(e.at at time zone 'UTC', 'YYYYMMDD')")).isZero();
      print("M12's first start with schema step 2: %.1f s for %d events (%.0f a second), %d of them moved to another day", took, total,
          total / took, hourBefore);
    } finally {
      TimeZone.setDefault(before);
    }
  }

  private static void print(String format, Object... values) {
    System.out.println("[measure] " + String.format(Locale.ROOT, format, values));
  }
}
