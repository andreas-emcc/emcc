package dev.emcc.ecore.persistence;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Schema step 2 (owner AUZ B, 2026-12-13; ADR-0076 point 3): the event table's day partitions are UTC days.
 *
 * <p><b>The fault it repairs.</b> Up to M11 the store wrote a day's bounds as date strings ({@code '2026-12-10'} to {@code
 * '2026-12-11'}). PostgreSQL reads those in the session's time zone, and the JDBC driver sets that to the server's. So {@code
 * events_YYYYMMDD}, named by the UTC date, was a local day. East of UTC, a saved change between local and UTC midnight
 * belonged to the next partition's range; from the second night on that partition did not exist yet, the row went to {@code
 * events_default}, and making the partition was then refused (SQLSTATE 23514): every later write failed. West of UTC the
 * days were shifted the other way, with rows of the first start's early hours in {@code events_default}.
 *
 * <p><b>The step,</b> one transaction, as every numbered step:
 *
 * <ol>
 *   <li>every day partition whose bounds are not the UTC day of its name is detached;
 *   <li>the rows of {@code events_default} are taken out;
 *   <li>each detached day keeps the events of the UTC day that most of it covers (the day of its middle), the others are
 *       taken out, and it is attached again as that day, with UTC bounds, its name and its index's name;
 *   <li>every UTC day of the events taken out gets its partition if it has none, and the events go back in through the
 *       event table, each to its day.
 * </ol>
 *
 * A database whose days are UTC days already, and a new one, pass through with nothing to do. No event is changed, added
 * or lost: only the table a row is in. The attach reads each repaired day once, to check its rows against the new bounds.
 * The step first locks the event table and gives up after 30 s when another session uses it.
 *
 * <p>M11 cannot use the result: east or west of UTC it would fail at the next day it makes. Hence a numbered step: M11
 * refuses the database, and the upgrade asks for a backup first.
 */
final class UtcDayPartitions {

  static final String NAME = "day partitions are UTC days";

  private UtcDayPartitions() {}

  /**
   * The event table's day partitions with their bounds and the UTC midnight their names say: {@code name}, {@code a},
   * {@code b}, {@code day_start}. {@code {s}} is the schema. A UTC day has {@code a = day_start} and {@code b = day_start +
   * 24 hours}.
   */
  private static final String DAYS = """
      select cls.relname as name, (bnd.m)[1]::timestamptz as a, (bnd.m)[2]::timestamptz as b,
        make_timestamptz(substr(cls.relname, 8, 4)::int, substr(cls.relname, 12, 2)::int, substr(cls.relname, 14, 2)::int,
          0, 0, 0, 'UTC') as day_start
      from pg_inherits inh join pg_class cls on cls.oid = inh.inhrelid join pg_class par on par.oid = inh.inhparent
        join pg_namespace nsp on nsp.oid = cls.relnamespace and nsp.oid = par.relnamespace
        cross join lateral (select regexp_match(pg_get_expr(cls.relpartbound, cls.oid),
          '^FOR VALUES FROM \\(''([^'']+)''\\) TO \\(''([^'']+)''\\)$') as m) bnd
      where nsp.nspname = '{s}' and par.relname = 'events' and cls.relname ~ '^events_[0-9]{8}$' and bnd.m is not null""";

  /** The days that are not the UTC day of their name. */
  private static final String LOCAL_DAYS =
      "select * from (" + DAYS + ") days where days.a <> days.day_start or days.b <> days.day_start + interval '24 hours'";

  private static final String STEP = """
      do $step$
      declare
        p record;
        ix record;
        k date;
        lo timestamptz;
        target text;
        i integer;
        n bigint;
        fixed integer := 0;
        moved bigint := 0;
      begin
        -- Nobody else may use the event table meanwhile. At a start nobody does, but a backup that still runs: say so.
        perform set_config('lock_timeout', '30s', true);
        begin
          lock table {s}.events in access exclusive mode;
        exception when lock_not_available then
          raise exception 'the event table {s}.events is in use by another session (a backup that still runs?): start again when it is done';
        end;
        create table {s}.events_step2_days as {local};
        create table {s}.events_step2_moved (like {s}.events);

        -- 1. Every day that is not its UTC day comes out of the event table, under a working name, its indexes too.
        for p in select * from {s}.events_step2_days order by a loop
          execute format('alter table {s}.events detach partition {s}.%I', p.name);
          i := 0;
          for ix in select ic.relname from pg_index x join pg_class ic on ic.oid = x.indexrelid
              where x.indrelid = format('%I.%I', '{s}', p.name)::regclass order by 1 loop
            i := i + 1;
            execute format('alter index {s}.%I rename to %I', ix.relname, p.name || '_m11_i' || i);
          end loop;
          execute format('alter table {s}.%I rename to %I', p.name, p.name || '_m11');
        end loop;

        -- 2. What no day held comes out too, first: a day cannot come back while the default partition holds rows of it.
        with gone as (delete from {s}.events_default returning *) insert into {s}.events_step2_moved select * from gone;
        get diagnostics n = row_count;
        moved := moved + n;

        -- 3. Each keeps the events of the UTC day that most of it covers, and comes back as that day.
        for p in select * from {s}.events_step2_days order by a loop
          k := ((p.a + (p.b - p.a) / 2) at time zone 'UTC')::date;
          lo := make_timestamptz(extract(year from k)::int, extract(month from k)::int, extract(day from k)::int, 0, 0, 0, 'UTC');
          target := 'events_' || to_char(k, 'YYYYMMDD');
          if to_regclass(format('%I.%I', '{s}', target)) is null then
            execute format('with gone as (delete from {s}.%I where at < %L or at >= %L returning *) '
              || 'insert into {s}.events_step2_moved select * from gone', p.name || '_m11', lo, lo + interval '24 hours');
            get diagnostics n = row_count;
            moved := moved + n;
            execute format('alter table {s}.%I rename to %I', p.name || '_m11', target);
            i := 0;
            for ix in select ic.relname from pg_index x join pg_class ic on ic.oid = x.indexrelid
                where x.indrelid = format('%I.%I', '{s}', target)::regclass order by 1 loop
              i := i + 1;
              execute format('alter index {s}.%I rename to %I', ix.relname,
                target || case when i = 1 then '_id_at_idx' else '_idx' || i end);
            end loop;
            execute format('alter table {s}.events attach partition {s}.%I for values from (%L) to (%L)', target, lo,
              lo + interval '24 hours');
          else
            -- that day has its table already: all of this one's events go to their days one by one
            execute format('insert into {s}.events_step2_moved select * from {s}.%I', p.name || '_m11');
            get diagnostics n = row_count;
            moved := moved + n;
            execute format('drop table {s}.%I', p.name || '_m11');
          end if;
          fixed := fixed + 1;
        end loop;

        -- 4. Every UTC day of the events taken out has its partition, and the events go to their days.
        for p in select distinct (at at time zone 'UTC')::date as day from {s}.events_step2_moved order by 1 loop
          target := 'events_' || to_char(p.day, 'YYYYMMDD');
          if to_regclass(format('%I.%I', '{s}', target)) is null then
            lo := make_timestamptz(extract(year from p.day)::int, extract(month from p.day)::int, extract(day from p.day)::int,
              0, 0, 0, 'UTC');
            execute format('create table {s}.%I partition of {s}.events for values from (%L) to (%L)', target, lo,
              lo + interval '24 hours');
          elsif not exists (select 1 from pg_inherits where inhrelid = to_regclass(format('%I.%I', '{s}', target))
              and inhparent = '{s}.events'::regclass) then
            raise exception '{s}.% exists but is not a day of the event table: remove or rename it, then start again', target;
          end if;
        end loop;
        insert into {s}.events select * from {s}.events_step2_moved;

        drop table {s}.events_step2_moved;
        drop table {s}.events_step2_days;
        raise notice 'the event table''s days are UTC days: % brought to their UTC day, % events moved to their days', fixed, moved;
      end
      $step$""";

  /** The step's statements for {@code schema}. */
  static List<String> step(String schema) {
    return List.of(STEP.replace("{local}", LOCAL_DAYS).replace("{s}", schema));
  }

  /**
   * What the step would repair, read without changing anything: for the upgrade tool's dry run.
   *
   * @param localDays the day partitions that are not the UTC day of their name
   * @param defaultRows the events in {@code events_default}
   */
  record Found(int localDays, long defaultRows) {}

  static Found find(Connection c, String schema) throws SQLException {
    try (Statement st = c.createStatement()) {
      int localDays;
      try (ResultSet rs = st.executeQuery("select count(*) from (" + LOCAL_DAYS.replace("{s}", schema) + ") x")) {
        rs.next();
        localDays = rs.getInt(1);
      }
      try (ResultSet rs = st.executeQuery("select count(*) from " + schema + ".events_default")) {
        rs.next();
        return new Found(localDays, rs.getLong(1));
      }
    }
  }
}
