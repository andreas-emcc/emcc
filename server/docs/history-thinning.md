# Thinning out old history (M12 C2)

The CDA's design note for ADR-0073 ("its design note settles the statements"), built by the CDA's second session, `CDA-history`. The code is `dev.emcc.ecore.history`; the tables it thins are in [`picture-in-postgresql.md`](picture-in-postgresql.md).

**The owner's answers in this session** (2026-12-13; the MCA numbers them):
- **A day whose copy has begun is always finished.** `max-duration` only stops new days from being started. ADR-0073 point 7 says "works for at most `max-duration`": that wording is the ACA's to amend.
- **No guard against a write into a day while it is copied** (section 8, limit 1).

## 1. What is removed

Only with PostgreSQL (point 1). Per day partition of `events`, per object:

- **Thinnable:** a row with `move_only` whose `meta -> 'by' ->> 'user'` is null: a move no user made.
- **Kept of them:** the first in each interval, and the object's first and last move of the day. The intervals are counted from midnight UTC: `floor(mod(epoch(at), 86400) / interval)`, per UTC day.
- **Always kept:** every other row: creates, deletes, other changes, layers' events, and every move a user made. A user's move is kept on top of the one per interval and is not counted in it.

The first and the last move are taken among all the object's moves of the partition, users' moves included.

## 2. The record: `history_thinning`

One row per day and band applied. No schema number (ADR-0073 point 9): it is one of `PostgresPictureStore.UNNUMBERED`'s additions, made with `create table if not exists` at every start, whether thinning is on or off. M11 ignores it.

| Column | |
|---|---|
| `day date`, `interval_seconds integer` | The key: the day in the partition's name, and the interval it was thinned to |
| `applied_at`, `run_started timestamptz` | When the swap was done, and the start of the night's run it was part of |
| `rows_before`, `rows_after bigint` | The partition's rows before, and the rows kept |
| `bytes_before`, `bytes_after bigint` | `pg_total_relation_size` of the old table and of the new one, indexes included |

A day from which nothing would be removed gets its row too, with equal figures, and is not swapped. An empty day likewise.

## 3. Which day is due (`ThinningPlan`)

- **The partitions' real bounds are read from the catalog** (`pg_get_expr(relpartbound)`), never taken from the name. Up to M11 the store made each day as a day of the server's time zone; M12 makes UTC days and repairs M11's at its first start (schema step 2, [`picture-in-postgresql.md`](picture-in-postgresql.md) section 8). Thinning works with either.
- **A day enters a band** when its upper bound plus the band's age has passed. An age is at least a day, so today's partition and tomorrow's are never due. The default partition and any partition without two instants as bounds are never touched.
- **A day is at its band** when the record has a row for it with that interval or a coarser one. So a day goes straight to the coarsest band it has entered, and bands made finer later change nothing for days already thinned.
- **Oldest first.**

## 4. The copy (`HistoryDatabase.begin`, `copySlice`)

For `events_20261201`, in schema `emcc`, with its bounds `B0` and `B1` as read:

```sql
drop table if exists emcc.events_20261201_thin;
create table emcc.events_20261201_thin (like emcc.events,
  constraint events_20261201_thin_day check (at >= 'B0' and at < 'B1'));
create index events_20261201_thin_id_at_idx on emcc.events_20261201_thin (id, at);
```

The `CHECK` lets the later attach skip its scan. The index is made first and kept up during the copy, so no single statement builds an index over a whole day.

**A slice is a run of whole objects in the order of their ids**, about N rows (20 000 at first), found through the `(id, at)` index:

```sql
select b.id, (select count(*) from emcc.events_20261201 o where o.id > :after and o.id <= b.id)
from (select id from emcc.events_20261201 where id > :after order by id offset :N - 1 limit 1) b;

insert into emcc.events_20261201_thin (seq, at, entity, op, id, version, move_only, meta, state)
select seq, at, entity, op, id, version, move_only, meta, state from (
  select e.*,
    row_number() over (partition by id, thin, day_no, bucket order by at, seq) as nth,
    row_number() over (partition by id, move_only order by at, seq) as from_first,
    row_number() over (partition by id, move_only order by at desc, seq desc) as from_last
  from (select o.*, (o.move_only and (o.meta -> 'by' ->> 'user') is null) as thin,
               floor(extract(epoch from o.at) / 86400) as day_no,
               floor(mod(extract(epoch from o.at), 86400) / :interval) as bucket
        from emcc.events_20261201 o where o.id > :after and o.id <= :upTo) e) w
where not thin or nth = 1 or from_first = 1 or from_last = 1;
```

- **Why by object, not by time:** every row of an object is in one slice, so "first in its interval" and "first and last of the day" are exact within one statement, with nothing carried between slices. The price is that the old table is read in index order, not in the order it was written.
- **Each slice is one transaction.** The first statement also counts the slice's rows, for `rows_before`; the insert's count is `rows_after`.
- **The slice follows its own time:** a slice over 8 s is followed by slices half its size (not below 1 000 rows), one under 2 s by slices twice its size (not above 200 000). A slice that hits the statement timeout is taken again at a quarter of its size.

## 5. The swap (`HistoryDatabase.swap`)

One transaction, with `lock_timeout` 2 s:

```sql
lock table emcc.events in access exclusive mode;
alter table emcc.events detach partition emcc.events_20261201;
drop table emcc.events_20261201;
alter table emcc.events_20261201_thin rename to events_20261201;
alter index emcc.events_20261201_thin_id_at_idx rename to events_20261201_id_at_idx;
alter table emcc.events attach partition emcc.events_20261201 for values from ('B0') to ('B1');
alter table emcc.events_20261201 drop constraint events_20261201_thin_day;
insert into emcc.history_thinning (…) values (…);
```

- **Not `DETACH PARTITION … CONCURRENTLY`:** PostgreSQL refuses it for a table with a default partition ("cannot detach partitions concurrently when a default partition exists", tried on E1), and `events` has one.
- **The lock** on `events` is the one a plain detach needs. It waits behind a write in flight for at most 2 s, and while it waits, and then for the few statements above, later writes and any reader of `events` wait too. The statements are short and none scans a day: the attach finds the `CHECK` and the index already there. It does scan the default partition, which is empty.
- **If the lock is not free in 2 s** the transaction is rolled back with nothing changed, and the swap is tried again a minute later, 10 times; then the copy is dropped and the day waits for the next night.
- **The new table has the old one's name,** so the store's own list of partitions and its `create table if not exists` stay right, and M11 reads the day as any other.

## 6. The worker (`HistoryThinning`, `HistoryWorker`, `Thinner`)

- **Owner `core-history`, worker `history`,** not restartable, budget 60 s, with a 30 s timer. Started by `ECore.start` whenever the picture is in PostgreSQL. With thinning turned off it thins nothing and its status stays `off`, but it still runs: each night it makes the event table's days ahead (below), and connects only for that.
- **The days ahead** (the external review's ARK-7; owner AVB, 2026-12-13): every night's run begins by making the partitions of today and the 7 days after it that are missing (`PostgresPictureStore.makeDaysAhead`, on the worker's connection, in a transaction of its own), so that the picture's writer does not make one inside a write at UTC midnight. Making a missing day takes the event table's lock: behind a write in flight it waits at most 2 s, with later writes waiting behind it, then leaves it to the next night. Any other failure of the days ahead ends the night's run, thinning included; with thinning off it is only logged. See [`picture-in-postgresql.md`](picture-in-postgresql.md) section 9.
- **A step's longest time:** a step is one to four statements, each with the 25 s timeout, so in theory a step can pass the 60 s budget and show as hung until it returns; measured, every step stayed under 5 s.
- **One step per message.** The tick starts a run; each step (the plan, a day's start, one slice, one try of a swap) is a message the worker sends itself. So a handler call is one short piece of work, the watchdog sees a statement that hangs, and a stop takes effect between two steps.
- **When a run starts:** when the clock is inside the window from `at` to `at` plus `max-duration`, in the server's time zone, and no run has started in that window. A server started inside the window runs that night.
- **The run:** drops every `events_YYYYMMDD_thin` a stopped run left (their days are whole: the swap is one transaction); reads the partitions and the record; then takes the due days oldest first. Before each new day it checks the window; a day whose copy has begun is finished.
- **The second connection** (ADR-0068 point 8, amended) is the worker's own, opened when first needed through `PostgresPictureStore.connect`, the one place the driver is loaded. Its session: time zone UTC, `statement_timeout` 25 s, `lock_timeout` 2 s, `work_mem` 64 MB, application name `emcc-history`.
- **A failure stops the run:** a database that goes away, or any other error. The status is `failed` with the error's first line (never a statement or data), the connection is dropped, and the next night's run starts with the cleanup. Nothing is tried again the same night.
- **The stop:** `ECore.stop` first sets the worker's stop flag, cancels the statement in flight, whichever it is (`PGConnection.cancelQuery`), stops the owner, which joins the worker, and closes the connection. A test stops it in the middle of a copy and allows it 10 s.
- **Concurrency rules:** no thread, executor or lock of its own. The status goes to the Monitor through `HistoryBoard`, one immutable value in an `AtomicReference`, as `PictureHealthBoard`; the stop flag is an `AtomicBoolean` set once.

## 7. Settings, the Monitor, the upgrade

- **`emc2.history.thinning.*`** (`HistoryProperties`): `enabled` (true), `bands` (`1d:10s,7d:1m,30d:10m`), `at` (`02:00`), `max-duration` (`2h`, from 1 minute to 1 day). The bands are `age:interval` pairs, whole numbers with `s`, `m`, `h` or `d`, checked as ADR-0073 point 4 says. With PostgreSQL a wrong value stops the start and names its key; with the file store they are not checked, and the log says they are ignored when one is set.
- **The Monitor:** `core.history` in the snapshot (`HistoryStatus`): `none` (the file store: "no history kept"), `off`, `idle`, `running` or `failed`; the last run's start and end, days thinned, events removed and bytes freed (a running run's so far); the oldest day not at its band; the next run; the day being copied. After a restart the last run comes from the record. The shell shows it as the last line of the "Picture store" tile (`web/shell/src/ui/monitor/history.ts`).
- **OTLP:** four gauges, with PostgreSQL only ([`otlp-export.md`](otlp-export.md) section 3).
- **The upgrade from M11** (`Upgrade.forcedSettings`, `UpgradeProperties.Forced`): the tool adds `emc2.history.thinning.enabled=false`, set and not commented, with a note above it, when the old release is before M12 and the admin's file does not name the key; its report says why and how to turn it on after a `pg_dump`. Since schema step 2 (owner AUZ B, `picture-in-postgresql.md` section 8) the upgrade from M11 asks for that backup anyway; thinning stays off all the same (the owner's AUU stands).
- **Back to M11:** M11 ignores `history_thinning` and reads a thinned day as any other, with fewer moves. No change here takes a schema number.

## 8. Known limits

1. **A write into a day while it is copied can be lost from the history** (owner, 2026-12-13: no guard). The picture's writer writes an old day only when changes waited in memory for more than a day while the database was away. If that write lands after its object's slice was copied and before the swap, its events are not in the new table. The current state is never affected. A write before the copy or after the swap is safe.
2. **An object with very many rows in one day** is one slice whatever its size. A slice that cannot be copied within 25 s even alone fails the run, every night, and the Monitor says so.
3. **Free space:** a day is copied before the old table is dropped, so the database needs room for the largest day's kept rows, and for their WAL.
4. **The old table is read in index order.** On a disk with slow random reads a large day takes much longer than its sequential size suggests.
5. **`bytes_after` can exceed `bytes_before`** for a tiny day (a new table's first pages); the Monitor shows 0 freed then.
6. **A day that keeps everything** is still copied once per band before it is found to need no swap.
7. **The statement timeout's retry** (a slice taken again at a quarter of its size) has no test: it needs a database slow enough to time out.
8. **A stop can wait for one statement:** the stop cancels the statement in flight and its flag keeps the worker from a further step, but a statement that starts in the instant between the two is not cancelled. It ends by itself, at the latest at the 25 s statement timeout; the stop waits for the worker for at most its 60 s budget.

## 9. Tests and measurements

- **Unit, in every build:** `ThinningSettingsTest` (6), `ThinningPlanTest` (7), `HistoryThinningTest`'s tests without a database (3), `HistoryPropertiesTest` (4), `UpgradeThinningTest` (6), `OtlpHistoryTest` (2); the shell's `history.test.ts` (6) and one in `MonitorView.test.tsx`.
- **Against a real PostgreSQL, with days made old** (`-Demc2.test.postgres=<the ESA's postgres.json>`, each test in a schema of its own, dropped after): `ThinnerTest` (15) and `HistoryThinningTest` (3 more). They cover what a day keeps; the intervals from midnight UTC; each coarser band; a day with nothing to remove; a run stopped halfway and the next run's cleanup; a swap that waits and one that gives up; a database session ended from outside; the window's end; a restart; three days thinned while a store writes today's partition; and a stop during a copy.
- **Mutations** (2026-12-13): each of these, made in the code, fails a test: the last move not kept; users' moves thinned; the intervals not counted from midnight; a stopped run's copies not dropped; the record not read; a new day started after the window; the swap not tried again; a second run the same night after a failure; today's partition due; the upgrade's key not set; the settings checked with the file store. **Not caught:** the stop without its flag. The stop is still prompt in the test, since the cancelled slice ends the worker's call; the flag only closes the gap between two slices, which the test cannot time.

**The measured run** (`ThinningMeasurement`, not a test of the build; `-Demc2.thinning.measure=<objects>x<seconds>x<interval>`), 2026-12-13, on the dev computer (12 cores) against E1 as the ESA set it up (PostgreSQL 17.12, untuned, on the same computer). Rows of an event's real size, 1 242 bytes with the index (spike S8: 1 160), a move a second per object, the day written just before, so mostly in memory:

| Day | Thinned to | Kept | Time | Steps |
|---|---|---|---|---|
| 2 700 001 events, 3.12 GiB (1 000 objects, 45 min) | one move per 10 s | 271 001 (10 %), 0.31 GiB; 2.82 GiB freed | **62 s**: 43 000 events read a second | 24, the longest 4.9 s |
| 1 350 001 events, 1.56 GiB (500 objects, 45 min) | one move per 1 s: nothing to remove | all; not swapped | **81 s**: 16 600 events copied a second | 38, the longest 2.8 s |

- **Against M11's trial** (`picture-in-postgresql.md` section 6): deleting half of an hour's 3.6 million moves took 673 s and freed nothing before a `VACUUM FULL`.
- **A day at the full load** (86 million events, about 100 GB) would take about 35 minutes at these rates when a tenth is kept, and about an hour and a half if everything were kept, the pace of writing it once. That is an extrapolation: such a day is not in memory, and its reads in index order will be slower (limit 4). Not measured.
- **Every step stayed under 5 s,** against the worker's budget of 60 s and the statement timeout of 25 s.
