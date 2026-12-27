package dev.emcc.ecore.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.model.ChangeEvent;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The event table's day partitions are UTC days (owner AUZ B, 2026-12-13): the store makes them so whatever the server's
 * time zone, and schema step 2 brings a database made by M11 to them ({@link UtcDayPartitions}). Against a real
 * PostgreSQL ({@code -Demc2.test.postgres}); the server's time zone is the JVM's default, which each test sets and the
 * JDBC driver passes to the session, as on a real server.
 */
class UtcDayPartitionsTest {

  private static final Instant START = Instant.parse("2026-12-10T02:00:00Z");

  private final TimeZone zoneBefore = TimeZone.getDefault();
  private M11Database db;

  @AfterEach
  void close() throws SQLException {
    TimeZone.setDefault(zoneBefore);
    if (db != null) {
      db.close();
    }
  }

  private void serverIn(String zone) throws Exception {
    TimeZone.setDefault(TimeZone.getTimeZone(zone));
    db = M11Database.open();
  }

  private PostgresPictureStore m12(Instant now) {
    return new PostgresPictureStore(db.settings, M11Database.JSON, Clock.fixed(now, ZoneOffset.UTC));
  }

  /** M12's start at {@code now}: the steps run, today's and tomorrow's partitions are made. */
  private void startM12(Instant now) {
    try (PostgresPictureStore store = m12(now)) {
      store.load();
    }
  }

  private static ChangeEvent at(long seq, Instant at) {
    ChangeEvent e = Events.objectCreated(seq, UUID.randomUUID());
    return new ChangeEvent(e.sequenceNo(), e.requestId(), e.entityType(), e.operation(), e.entityId(), e.version(), e.previousVersion(),
        e.baseVersion(), e.state(), e.label(), at, e.by());
  }

  /** Every event is in the partition its UTC date names, every day partition is that UTC day with its index, and nothing is left over. */
  private void assertUtcDays() throws SQLException {
    assertThat(db.longOf("select count(*) from " + db.s + ".events e where (select relname from pg_class where oid = e.tableoid) "
        + "<> 'events_' || to_char(e.at at time zone 'UTC', 'YYYYMMDD')")).as("events outside the day their time names").isZero();
    assertThat(db.longOf("select count(*) from " + db.s + ".events_default")).as("events in no day").isZero();
    assertThat(db.partitions()).allSatisfy(partition -> {
      if (!partition.startsWith("events_default")) {
        String day = partition.substring(7, 11) + "-" + partition.substring(11, 13) + "-" + partition.substring(13, 15);
        String next = java.time.LocalDate.parse(day).plusDays(1).toString();
        assertThat(partition).isEqualTo("events_" + day.replace("-", "") + " FOR VALUES FROM ('" + day + " 00:00:00+00') TO ('" + next
            + " 00:00:00+00')");
      }
    });
    assertThat(db.longOf("select count(*) from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = '" + db.s
        + ".events'::regclass and c.relname <> 'events_default' and not exists (select 1 from pg_index x join pg_class ic on "
        + "ic.oid = x.indexrelid join pg_inherits ii on ii.inhrelid = ic.oid where x.indrelid = c.oid and ic.relname = c.relname || "
        + "'_id_at_idx' and ii.inhparent = '" + db.s + ".events_id_at'::regclass)")).as("days without their index").isZero();
    assertThat(db.texts("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + db.s
        + "' and (c.relname like '%\\_m11%' or c.relname like 'events\\_step2%')")).as("left over").isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"UTC", "Europe/Stockholm", "America/New_York", "Asia/Kolkata", "Pacific/Auckland", "Etc/GMT+12"})
  void aDayIsTheUtcDayItNamesWhateverTheServersTimeZone(String zone) throws Exception {
    serverIn(zone);
    db.sql("drop schema " + db.s + " cascade"); // a new installation: M12 makes the tables
    Instant now = Instant.parse("2026-12-10T12:00:00Z");
    List<String> times = List.of("2026-12-09T23:59:59Z", "2026-12-10T00:00:00Z", "2026-12-10T10:59:59Z", "2026-12-10T11:00:00Z",
        "2026-12-10T22:59:59Z", "2026-12-10T23:00:00Z", "2026-12-10T23:30:00Z", "2026-12-10T23:59:59.999Z", "2026-12-11T00:00:00Z",
        "2026-12-11T04:59:59Z", "2026-12-11T05:00:00Z", "2026-12-11T12:00:00Z", "2026-12-11T18:29:59Z", "2026-12-11T18:30:00Z",
        "2026-12-12T00:00:00Z", "2026-12-12T23:00:00Z", "2026-12-13T12:00:00Z");
    try (PostgresPictureStore store = m12(now)) {
      store.load();
      long seq = 0;
      for (String time : times) { // one flush each, as the nights pass
        store.append(at(++seq, Instant.parse(time)));
        store.flush();
        assertThat(store.health().state()).as("the write at %s", time).isEqualTo(PictureHealth.OK);
        assertThat(store.backlog()).isZero();
      }
    }

    assertThat(db.longOf("select count(*) from " + db.s + ".events")).isEqualTo(times.size());
    assertUtcDays();
    // yesterday's, made by its late write; today's and seven days ahead, made at the start
    assertThat(db.partitions()).extracting(p -> p.split(" ")[0]).containsExactly("events_20261209", "events_20261210",
        "events_20261211", "events_20261212", "events_20261213", "events_20261214", "events_20261215", "events_20261216",
        "events_20261217", "events_default");
    assertThat(db.longOf("select schema_version from " + db.s + ".store_state")).isEqualTo(2);
  }

  /** The external review's ARK-7 (owner AVB): the days are made ahead, at the start and each night, never by a write. */
  @Test
  void theDaysAreMadeAheadSoThatNoWriteMakesOne() throws Exception {
    serverIn("Europe/Stockholm");
    db.sql("drop schema " + db.s + " cascade");
    java.time.LocalDate today = java.time.LocalDate.parse("2026-12-10");
    try (PostgresPictureStore store = m12(Instant.parse("2026-12-10T12:00:00Z"));
        java.sql.Connection night = PostgresPictureStore.connect(db.settings, "emcc-test-night")) {
      store.load();
      assertThat(db.partitions()).extracting(p -> p.split(" ")[0]).containsExactly("events_20261210", "events_20261211",
          "events_20261212", "events_20261213", "events_20261214", "events_20261215", "events_20261216", "events_20261217",
          "events_default");
      long seq = 0;
      for (int nights = 1; nights <= 12; nights++) { // twelve nights without a restart
        java.time.LocalDate day = today.plusDays(nights);
        int made = PostgresPictureStore.makeDaysAhead(night, db.s, day.minusDays(1)); // the history worker's night run
        assertThat(made).as("one new day a night").isEqualTo(nights == 1 ? 0 : 1);
        // the last change before UTC midnight and the first after it, in one write
        store.append(at(++seq, day.atStartOfDay().toInstant(ZoneOffset.UTC).minusMillis(1)));
        store.append(at(++seq, day.atStartOfDay().toInstant(ZoneOffset.UTC)));
        store.flush();
        assertThat(store.health().state()).as("the write of night %s", nights).isEqualTo(PictureHealth.OK);
      }
      assertThat(store.daysMadeInWrites()).as("no write made a day").isZero();
    }
    assertThat(db.longOf("select count(*) from " + db.s + ".events")).isEqualTo(24);
    assertUtcDays();
  }

  @Test
  void aDayNobodyMadeAheadIsStillMadeByItsWrite() throws Exception {
    serverIn("Europe/Stockholm");
    db.sql("drop schema " + db.s + " cascade");
    try (PostgresPictureStore store = m12(Instant.parse("2026-12-10T12:00:00Z"))) {
      store.load();
      store.append(at(1, Instant.parse("2026-12-19T23:30:00Z"))); // nine days on, and no night run came
      store.append(at(2, Instant.parse("2026-12-01T10:00:00Z"))); // a change written late into a day long past
      store.append(at(3, Instant.parse("2026-12-19T23:45:00Z")));
      store.flush();

      assertThat(store.health().state()).isEqualTo(PictureHealth.OK);
      assertThat(store.daysMadeInWrites()).isEqualTo(2);
    }
    assertThat(db.longOf("select count(*) from " + db.s + ".events")).isEqualTo(3);
    assertUtcDays();
  }

  /** The fault as M11 has it, with M11's own statements: this is what step 2 finds on a server in Sweden. */
  @Test
  void eastOfUtcM11IsStuckFromItsSecondNight() throws Exception {
    serverIn("Europe/Stockholm");

    int written = db.run(START, Duration.ofDays(4)); // 192 changes, one every half hour

    // the first night's last UTC hour found tomorrow's partition, made at the start; the second night's found none
    assertThat(db.partitions()).containsExactly(
        "events_20261210 FOR VALUES FROM ('2026-12-09 23:00:00+00') TO ('2026-12-10 23:00:00+00')",
        "events_20261211 FOR VALUES FROM ('2026-12-10 23:00:00+00') TO ('2026-12-11 23:00:00+00')", "events_default DEFAULT");
    assertThat(db.texts("select to_char(at at time zone 'UTC', 'YYYY-MM-DD HH24:MI') from " + db.s + ".events_default order by at"))
        .containsExactly("2026-12-11 23:00", "2026-12-11 23:30");
    assertThat(db.refusal()).as("the next day's partition: the default partition holds rows of its range").isEqualTo("23514");
    assertThat(written).as("every change from the second UTC midnight on was refused").isEqualTo(2 * 22 + 2 * 24);
    assertThat(db.start(Instant.parse("2026-12-12T08:00:00Z"))).as("a restart that day is refused too").isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"Europe/Stockholm", "America/New_York", "Asia/Kolkata", "Pacific/Auckland", "Pacific/Kiritimati", "Etc/GMT+12"})
  void stepTwoBringsAnM11DatabaseToUtcDaysAndTheWritesGoOn(String zone) throws Exception {
    serverIn(zone);
    db.run(START, Duration.ofDays(4));
    db.sql("insert into " + db.s + ".events (seq, at, entity, op, id, version, move_only, meta, state) values (900001, "
        + "'2026-12-01T12:00:00Z', 'O', 'C', gen_random_uuid(), 1, false, '{}', '{}')"); // long before any day: in no day
    List<String> before = db.events();
    assertThat(before.size()).isGreaterThan(40);
    UtcDayPartitions.Found found;
    try (PostgresPictureStore store = m12(START)) {
      found = new UtcDayPartitions.Found(store.checkReadOnly().localDays(), store.checkReadOnly().defaultRows());
    }
    assertThat(found.localDays()).as("M11's days in %s are not UTC days", zone).isGreaterThanOrEqualTo(2);
    assertThat(found.defaultRows()).isGreaterThanOrEqualTo(1);

    Instant now = Instant.parse("2026-12-14T08:00:00Z");
    startM12(now);

    assertThat(db.longOf("select schema_version from " + db.s + ".store_state")).isEqualTo(2);
    assertThat(db.events()).as("no event changed, added or lost").isEqualTo(before);
    assertUtcDays();
    List<String> repaired = db.texts("select c.oid::text from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = '"
        + db.s + ".events'::regclass order by 1");

    // The writes go on across the next nights, at every hour that was a seam in some zone
    try (PostgresPictureStore store = m12(now)) {
      store.load();
      long seq = 1_000_000;
      for (String time : List.of("2026-12-14T10:59:00Z", "2026-12-14T11:00:00Z", "2026-12-14T22:59:00Z", "2026-12-14T23:00:00Z",
          "2026-12-14T23:59:59Z", "2026-12-15T00:00:00Z", "2026-12-15T04:59:00Z", "2026-12-15T05:00:00Z", "2026-12-15T23:30:00Z",
          "2026-12-16T00:00:00Z", "2026-12-16T12:00:00Z", "2026-12-12T23:30:00Z")) {
        store.append(at(++seq, Instant.parse(time)));
        store.flush();
        assertThat(store.health().state()).as("the write at %s", time).isEqualTo(PictureHealth.OK);
      }
    }
    assertThat(db.longOf("select count(*) from " + db.s + ".events")).isEqualTo(before.size() + 12);
    assertUtcDays();
    // a later start has nothing to repair: the days it found are the tables they were
    assertThat(db.texts("select c.oid::text from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = '" + db.s
        + ".events'::regclass order by 1")).containsAll(repaired);
  }

  @Test
  void aDatabaseWhoseDaysAreUtcDaysPassesTheStepUntouched() throws Exception {
    serverIn("UTC");
    assertThat(db.run(START, Duration.ofDays(4))).as("in UTC M11 has no fault").isEqualTo(192);
    List<String> partitions = db.partitions();
    List<String> tables = db.texts("select c.oid::text from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = '"
        + db.s + ".events'::regclass order by 1");
    List<String> before = db.events();

    startM12(START.plus(Duration.ofDays(3)));

    assertThat(db.longOf("select schema_version from " + db.s + ".store_state")).isEqualTo(2);
    // every day it had is the table it was; the start only added the days ahead
    assertThat(db.partitions()).containsAll(partitions).hasSize(partitions.size() + 6);
    assertThat(db.texts("select c.oid::text from pg_inherits i join pg_class c on c.oid = i.inhrelid where i.inhparent = '" + db.s
        + ".events'::regclass order by 1")).containsAll(tables);
    assertThat(db.events()).isEqualTo(before);
    assertUtcDays();
  }

  @Test
  void daysOfTwentyThreeAndTwentyFiveHoursAreBroughtToUtcDaysToo() throws Exception {
    serverIn("Europe/Stockholm"); // summer time ends 2026-10-25 (a local day of 25 h) and begins 2027-03-28 (23 h)
    for (String from : List.of("2026-10-23T12:00:00Z", "2027-03-26T12:00:00Z")) {
      Instant start = Instant.parse(from);
      for (int day = 0; day < 5; day++) { // M11's partitions, as if restarted each noon
        db.start(start.plus(Duration.ofDays(day)));
      }
      for (Instant at = start; at.isBefore(start.plus(Duration.ofDays(4))); at = at.plus(Duration.ofMinutes(30))) {
        db.write(at);
      }
    }
    assertThat(db.partitions()).contains(
        "events_20261025 FOR VALUES FROM ('2026-10-24 22:00:00+00') TO ('2026-10-25 23:00:00+00')",
        "events_20270328 FOR VALUES FROM ('2027-03-27 23:00:00+00') TO ('2027-03-28 22:00:00+00')");
    List<String> before = db.events();

    startM12(Instant.parse("2027-04-10T08:00:00Z"));

    assertThat(db.events()).isEqualTo(before);
    assertUtcDays();
  }

  /** Not M11's making, but the step must not stumble on it: two partitions whose middles are in one UTC day. */
  @Test
  void partitionsThatShareAUtcDayBecomeThatOneDay() throws Exception {
    serverIn("UTC");
    db.sql("create table " + db.s + ".events_20261212 partition of " + db.s + ".events for values from ('2026-12-11T00:00:00Z') to "
        + "('2026-12-11T12:00:00Z')", "create table " + db.s + ".events_20261213 partition of " + db.s + ".events for values from "
        + "('2026-12-11T12:00:00Z') to ('2026-12-12T06:00:00Z')");
    for (String time : List.of("2026-12-11T01:00:00Z", "2026-12-11T11:59:59Z", "2026-12-11T12:00:00Z", "2026-12-11T23:00:00Z",
        "2026-12-12T05:00:00Z")) {
      db.sql("insert into " + db.s + ".events (seq, at, entity, op, id, version, move_only, meta, state) values ((select count(*) + 1 "
          + "from " + db.s + ".events), '" + time + "', 'O', 'C', gen_random_uuid(), 1, false, '{}', '{}')");
    }
    List<String> before = db.events();

    startM12(Instant.parse("2026-12-20T08:00:00Z"));

    assertThat(db.events()).isEqualTo(before);
    assertUtcDays();
    assertThat(db.texts("select c.relname || ' ' || (select count(*) from " + db.s + ".events e where e.tableoid = c.oid) from pg_inherits i "
        + "join pg_class c on c.oid = i.inhrelid where i.inhparent = '" + db.s + ".events'::regclass and c.relname < 'events_2026122' "
        + "order by 1")).containsExactly("events_20261211 4", "events_20261212 1");
  }

  @Test
  void theUpgradesDryRunSaysWhatTheStepWillRepairAndChangesNothing() throws Exception {
    serverIn("Europe/Stockholm");
    db.run(START, Duration.ofDays(4));
    List<String> partitions = db.partitions();
    List<String> before = db.events();

    PostgresPictureStore.Checked checked = m12(START).checkReadOnly();

    assertThat(checked.tables()).isTrue();
    assertThat(checked.schemaVersion()).isEqualTo(1);
    assertThat(checked.pendingSteps()).containsExactly("2 (day partitions are UTC days)");
    assertThat(checked.localDays()).isEqualTo(2);
    assertThat(checked.defaultRows()).isEqualTo(2);
    assertThat(db.partitions()).isEqualTo(partitions);
    assertThat(db.events()).isEqualTo(before);
    assertThat(db.longOf("select schema_version from " + db.s + ".store_state")).isEqualTo(1);

    startM12(START.plus(Duration.ofDays(4)));
    PostgresPictureStore.Checked after = m12(START).checkReadOnly();
    assertThat(after.schemaVersion()).isEqualTo(2);
    assertThat(after.pendingSteps()).isEmpty();
    assertThat(after.localDays()).isZero();
    assertThat(after.defaultRows()).isZero();
  }

  @Test
  void aRepairThatFailsLeavesM11sLayoutAndTheStartIsRefused() throws Exception {
    serverIn("America/New_York");
    db.run(START, Duration.ofDays(4));
    db.sql("insert into " + db.s + ".events (seq, at, entity, op, id, version, move_only, meta, state) values (900001, "
        + "'2026-12-20T12:00:00Z', 'O', 'C', gen_random_uuid(), 1, false, '{}', '{}')", // in no day: it needs 2026-12-20's
        "create table " + db.s + ".events_20261220 (note text)"); // but that name is something else's
    List<String> partitions = db.partitions();
    List<String> before = db.events();

    try (PostgresPictureStore store = m12(START.plus(Duration.ofDays(4)))) {
      assertThatThrownBy(store::load).isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("schema step 2 (day partitions are UTC days) failed").hasMessageContaining("stay at schema version 1")
          .hasMessageContaining("events_20261220 exists but is not a day of the event table");
    }

    assertThat(db.longOf("select schema_version from " + db.s + ".store_state")).isEqualTo(1);
    assertThat(db.partitions()).as("every day as M11 left it").isEqualTo(partitions);
    assertThat(db.events()).isEqualTo(before);
    assertThat(db.texts("select c.relname from pg_class c join pg_namespace n on n.oid = c.relnamespace where n.nspname = '" + db.s
        + "' and (c.relname like '%\\_m11%' or c.relname like 'events\\_step2%')")).isEmpty();

    db.sql("drop table " + db.s + ".events_20261220"); // the admin removes it, as the message says
    startM12(START.plus(Duration.ofDays(4)));
    assertThat(db.events()).isEqualTo(before);
    assertUtcDays();
  }

  @Test
  void whileAnotherSessionUsesTheEventTableTheStepGivesUpAndSaysSo() throws Exception {
    serverIn("Europe/Stockholm");
    db.run(START, Duration.ofDays(2));
    List<String> partitions = db.partitions();
    try (java.sql.Connection backup = PostgresPictureStore.connect(db.settings, "emcc-test-backup");
        java.sql.Statement st = backup.createStatement()) {
      backup.setAutoCommit(false);
      st.execute("lock table " + db.s + ".events in access share mode"); // as a pg_dump that still runs

      long started = System.nanoTime();
      try (PostgresPictureStore store = m12(START.plus(Duration.ofDays(2)))) {
        assertThatThrownBy(store::load).isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("schema step 2 (day partitions are UTC days) failed")
            .hasMessageContaining("is in use by another session (a backup that still runs?): start again when it is done");
      }
      assertThat(Duration.ofNanos(System.nanoTime() - started)).isBetween(Duration.ofSeconds(25), Duration.ofSeconds(50));
      backup.rollback();
    }
    assertThat(db.partitions()).isEqualTo(partitions);
    assertThat(db.longOf("select schema_version from " + db.s + ".store_state")).isEqualTo(1);

    startM12(START.plus(Duration.ofDays(2))); // the backup is done
    assertUtcDays();
  }

  @Test
  void m11RefusesADatabaseWhoseDaysWereRepaired() throws Exception {
    serverIn("Europe/Stockholm");
    db.run(START, Duration.ofDays(2));
    startM12(START.plus(Duration.ofDays(2)));

    try (PostgresPictureStore m11 = new PostgresPictureStore(db.settings, M11Database.JSON, Clock.systemUTC(), List.of(), List.of())) {
      assertThatThrownBy(m11::load).isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("schema version 2, newer than this server's 1");
    }
  }
}
