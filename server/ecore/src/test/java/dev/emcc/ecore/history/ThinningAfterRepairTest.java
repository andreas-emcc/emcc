package dev.emcc.ecore.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.persistence.M11Database;
import dev.emcc.ecore.persistence.PostgresPictureStore;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Thinning on a database that M11 made west of UTC and that schema step 2 brought to UTC days (owner AUZ B, 2026-12-13):
 * the repaired days are thinned as any other, and stay the UTC days they are. Against a real PostgreSQL ({@code
 * -Demc2.test.postgres}).
 */
class ThinningAfterRepairTest {

  private final TimeZone zoneBefore = TimeZone.getDefault();
  private M11Database db;

  @AfterEach
  void close() throws SQLException {
    TimeZone.setDefault(zoneBefore);
    if (db != null) {
      db.close();
    }
  }

  @Test
  void repairedDaysAreThinnedAndStayUtcDays() throws Exception {
    TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
    db = M11Database.open();
    // four days of moves, one every half hour over three objects: each object moves every 90 minutes
    assertThat(db.run(Instant.parse("2026-12-10T02:00:00Z"), Duration.ofDays(4))).isEqualTo(192);
    Instant now = Instant.parse("2026-12-20T02:00:10Z");
    try (PostgresPictureStore store = new PostgresPictureStore(db.settings, M11Database.JSON, Clock.fixed(now, ZoneOffset.UTC))) {
      store.load(); // M12's first start: step 2
    }
    List<String> days = db.partitions();
    assertThat(days).contains("events_20261210 FOR VALUES FROM ('2026-12-10 00:00:00+00') TO ('2026-12-11 00:00:00+00')");

    HistoryBoard board = new HistoryBoard(HistoryStatus.TURNED_OFF);
    HistoryDatabase connection = new HistoryDatabase(db.settings);
    try {
      Thinner thinner = new Thinner(new ThinningSettings(true, ThinningSettings.parseBands("1d:6h"), LocalTime.of(2, 0),
          Duration.ofHours(2), ZoneOffset.UTC), connection, Clock.fixed(now, ZoneOffset.UTC), board, () -> false);
      assertThat(thinner.tick()).isTrue();
      int steps = 0;
      while (thinner.step()) {
        assertThat(steps++).isLessThan(10_000);
      }
    } finally {
      connection.close();
    }

    assertThat(board.current().lastError()).isNull();
    assertThat(board.current().rowsRemoved()).isPositive();
    assertThat(db.partitions()).as("the days are the UTC days they were").isEqualTo(days);
    assertThat(db.texts("select day::text from " + db.s + ".history_thinning where rows_before > 0 order by 1"))
        .containsExactly("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-13", "2026-12-14");
    // of an object's moves in six hours of a UTC day, the first is kept, and the day's last one
    assertThat(db.longOf("select coalesce(max(n), 0) from (select count(*) as n from " + db.s + ".events group by id, "
        + "floor(extract(epoch from at) / 21600)) x")).isLessThanOrEqualTo(2);
    assertThat(db.longOf("select count(*) from " + db.s + ".events")).isEqualTo(192 - board.current().rowsRemoved());
    assertThat(db.longOf("select count(*) from " + db.s + ".events_default")).isZero();
  }
}
