# The picture in PostgreSQL (M11 C1, spike S8)

The CDA's design note for ADR-0068 ("the CDA's design note fixes their exact form"), with what spike S8's M11 half measured (the M11 plan, section 7). The raw figures and the script are in [`spikes/s8-persistence/`](../../spikes/s8-persistence/README.md). Owner's answers in the CDA's session, 2026-12-08: the driver `org.postgresql:postgresql` 42.7.15; the store's code in ECore, to grow into C2, and the load and measuring scripts in the spike's folder.

## 1. The tables (schema version 1; from M12 version 2, section 8)

ECore makes them with its own statements at the first start (`PostgresPictureStore.schemaV1`), in one schema of the database (`emc2.picture.postgresql.schema`, default `emcc`; made if missing). No migration library. **PostGIS must be installed in the database's `public` schema** (an admin's `create extension postgis`; E1 has it): without it the start is refused, naming PostGIS. The host and the database's name must be plain names or addresses, and the schema lower-case letters, digits and `_`, since they go into the URL and the SQL.

| Table | Columns | For |
|---|---|---|
| `store_state` | `schema_version`, `data_model`, `sequence_no` | One row. A newer schema version or data model major refuses the start |
| `layers` | `id` (key), `version`, `created`, `content jsonb` | The current state, one row per layer |
| `objects` | `id` (key), `layer_id`, `version`, `created`, `content jsonb`, `geog geography` (GiST index) | The current state, one row per object |
| `events` | `seq`, `at`, `entity` (`L`/`O`), `op` (`C`/`U`/`D`), `id`, `version`, `move_only`, `meta jsonb`, `state jsonb` | One row per saved change, appended in the same transaction. Partitioned by `at`, one partition per UTC day (`events_YYYYMMDD`, made when needed; up to M11 a day of the server's time zone, section 8) and a default one; indexed on `(id, at)` |

- **`content` and `state`** are the whole entity as the model's JSON. ECore reads the picture from `content` at a start, ordered by `created`: the sequence number of the entity's create, kept on updates, so the picture comes back in the order it was made, as from the file store.
- **`meta`** holds the event's fields that no column and no state holds: `requestId`, `previousVersion`, `baseVersion`, `by`, and a delete's `label`. With the columns and the state it is the whole event, and nothing is stored twice (point 4).
- **`move_only`** is ADR-0041 point 1's test: an object update that changes nothing but `geometry`, `time` and the symbol's `direction` and `speed`. The store keeps each object's other fields to compare with. M12's thinning drops only these rows (point 5).
- **`geog`**: GeoJSON's own types as they are; a circle, an ellipse and an arc band as their centre point; a corridor as its line (`geography_of`, in SQL). A geometry PostGIS refuses gets no geography rather than failing the write. No query uses it in M11 (point 6).
- **Unsaved moves** are not written, and nothing declares them: the next saved change of an object writes the version it reached (point 4).

## 2. The transactions and the batches

- **One writer, one connection, no pool** (point 8). The persistence worker appends the saved changes to a buffer and writes it at each flush tick (250 ms), one transaction for all: the events, then the current state's upserts and deletes (the last state of each entity in the batch), then `store_state`. Under a steady load of 1 000 moves a second it wrote about one batch a second, since the load ticks once a second.
- **Chunks of 500 statements** per `executeBatch`. One batch of thousands of large rows filled both sides' socket buffers and stalled the driver for two minutes (found by the spike; `aLargeBurstIsWrittenInOneFlush` keeps it fixed).
- **No compaction:** the current state is always up to date. `PictureStore.compacts()` is false, so the worker asks for no snapshot every 10 000 events; it asks only after a gap (a full mailbox), and then the whole current state is written again, with no events for the gap.
- **The driver** is used directly (`new org.postgresql.Driver().connect`), not through `DriverManager`: only `PostgresPictureStore` loads it, so a start with the file store loads none (point 2). At the stop, Tomcat's JDBC leak check (`JdbcLeakPrevention`) asks `DriverManager`, which loads `org.postgresql.Driver` and five more of its classes; nothing connects, and the server is already stopping.

## 3. The copies (point 7)

`PictureStores.open`, at the start:
- **In:** PostgreSQL chosen, the database's schema empty (no layer, object or event), and the data folder holding `snapshot.json` or `journal.jsonl`: the files' picture is written with one create event per layer and object, numbered after the files' sequence number, each keeping its version, in one transaction.
- **Back:** `files` chosen with `emc2.picture.copy-back=true` and a data folder with neither file: the database's current state becomes a new `snapshot.json`.
- **Each copy is read back and compared** with what was copied: the counts, then every layer and object. A mismatch stops the start and leaves the target empty (C3): the copy in is read back and compared inside its own transaction, before the commit, and rolled back on a mismatch (with any partition it made); a copy back that does not match has its `snapshot.json` and `journal.jsonl` removed again. So the next start copies again rather than taking an unchecked copy. Neither copy changes its source or writes into a store that is not empty; a copy back into a data folder that holds a picture is skipped with a warning.

## 4. A database that goes away (point 9)

A failed write keeps the buffer, drops the connection and is tried again after 1 flush, then 2, 4 … up to 40 (10 s); a warning the first time and at each longest pause. Nothing is lost while emcc runs. A drain and the stop try once more at once, whatever the pause; a stop with the database still away loses the buffer and logs how many changes. A partition made in a write that fails is made again by the next one.

**C4 (done):** while writes fail the store is DEGRADED. Past `emc2.picture.postgresql.max-backlog` (100 000) changes waiting, or once writes have failed for `emc2.picture.postgresql.max-away` (5m), it is UNAVAILABLE, and the object store refuses every change that would be saved with `STORE_UNAVAILABLE`; unsaved moves still apply, so they never count toward the backlog. The first successful write writes the backlog in order and ends the refusals; with the pause above, that is at most 10 s after the database is back. The Monitor shows the state, the backlog, the last write's time and length, since when writes fail, the last error and the limits. Checked live with a TCP relay to E1 stopped and started again (`max-away=20s`): 20 changes applied while away, refused after 20 s, all written within a pause of the relay's return, and kept over a restart.

## 5. Tests

`PostgresPictureStoreUnitTest` runs in every build (the move test, the logged error text, the names, a database that cannot be reached refusing the start). `PostgresPictureStoreTest` (14, the copies and their mismatches included) needs a database and runs only with `-Demc2.test.postgres=<the ESA's postgres.json>`: the CDA runs it before each report, and the ITA's T1 runs the whole server against PostgreSQL.

## 6. What S8 measured (2026-12-08)

The machine: the dev computer (12 cores), E1 as the ESA set it up (PostgreSQL 17.12 with PostGIS 3.7.0, untuned: `shared_buffers` 128 MB, `fsync` and `synchronous_commit` on), on the same computer as emcc.

| Pass mark | Result | Measured |
|---|---|---|
| 1. 1 000 changes a second for 10 min through write-behind, backlog under 1 s, the live picture unaffected | **Pass on average; once 1.8 s** | 1 031 saved moves a second for 600 s on 101 000 objects; nothing rejected, skipped or dropped. A batch (about 1 000 events) took 155 ms on average; 1 write of 597 took 1.8 s, every other one under 0.5 s: so the backlog stayed under 1 s but for that one write, when about 2 s of changes waited. The backlog read every 10 s was never above 1 000 (one tick); the store now also logs the largest between two readings (`maxBacklog`), which this run did not have. The object store used 0.4 % of a core; a move's answer took 2.4 ms (median) and 12 ms (p99), against 5.8 ms and 30 ms with the file store at the same load. The persistence worker used 18 % of a core. The start's burst of 101 000 creates was written in 23 s, its largest batch in 17.5 s, with nothing dropped |
| 2. A start with 100 000 objects and 100 layers under 30 s | **Pass** | 101 000 objects and 101 layers: read in 7.3 s, the server up in 10.6 s (twice) |
| 3. The event table kept with no limit: growth, and thinning one partition | **Measured** | About **1 160 bytes an event** with its indexes (a move's row 1 045 bytes: state 809, meta 160), so **about 100 GB a day and 3 TB a month at 1 000 saved changes a second**. Thinning an hour of 3.6 million moves (5.2 GB): deleting every second move took 673 s; a plain `VACUUM` 69 s, leaving the files at 5.2 GB; `VACUUM FULL` 80 s, down to 2.5 GB. (The thinning trial ran before `meta` was trimmed, at 1 432 bytes an event) |
| 4. Both copies with M10's demo data; counts equal, every object equal after a restart | **Pass** | M10's demo picture (11 layers, 48 objects): copied in (223 ms), back into an empty file store (406 ms), each compared object by object, and a restart on the copy |
| 5. The database stopped for 1 min and back: no change lost; DEGRADED; `STORE_UNAVAILABLE` past the limit | **Pass for the first; the rest is C4** | E1 stopped for 60 s under 1 000 saved moves a second: the backlog grew to 68 000, 11 tries failed, and the backlog was written within about 15 s of E1's return (the 10 s pause, then 6 s). 153 101 events, sequence 1 to 153 101 with no gap |
| 6. A point with latitude ≠ longitude through `geography` unchanged | **Pass** | `aPointWhereLatitudeIsNotLongitudeIsKeptAsGeographyUnchanged` (15.01 E, 60.001 N) |
| 7. The driver's version, licence and notices | **Pass** | `org.postgresql:postgresql` 42.7.15 (2026-11-23), BSD-2-Clause, with OnGres's scram and stringprep inside (BSD-2-Clause, their licences in the jar); it brings `org.checkerframework:checker-qual` 3.55.1 (MIT). Both are new in the release: the MCA's notices |
| 8. A start with the file store and no database settings loads no JDBC driver | **Pass** | No driver class while running. At the stop, Tomcat's JDBC leak check loads `org.postgresql.Driver` and five more classes through `DriverManager`, without connecting |

## 7. For M12's thinning

**Built in M12 (C2, ADR-0073):** see [`history-thinning.md`](history-thinning.md). What M11 found, as written then:

- **Copy and swap, not delete.** Deleting half an hour's moves took 11 minutes and left the files their size until a `VACUUM FULL`. Writing the rows to keep into a new table, then detaching the old partition, attaching the new one and dropping the old, costs about as much as writing them once (the hour's 3.6 million rows were written in 206 s), and needs no vacuum. The old partition is not written meanwhile (ADR-0068 point 5).
- **Daily partitions** hold about 100 GB at the full load; at the loads emcc sees today (most moves unsaved, ADR-0041) far less. Hourly partitions would make each step smaller; M12 can change the size for new days without touching old ones.
- **E1 is untuned.** A production database for this load wants more `shared_buffers` and `max_wal_size`, which are the admin's; the UDA's guide can say so.

## 8. Schema version 2: the day partitions are UTC days (M12; owner AUZ B, 2026-12-13)

Built by the CDA's second session; the step is `UtcDayPartitions`.

**The fault in M11.** `partition()` wrote a day's bounds as date strings (`from ('2026-12-10') to ('2026-12-11')`). PostgreSQL reads a date as a time in the session's time zone, and the JDBC driver sets that to the JVM's. So `events_YYYYMMDD`, named by the UTC date, was a day of the server's time zone:

- **East of UTC** (Sweden: one hour): a saved change between local and UTC midnight belongs to the next partition's range. The start makes today's and tomorrow's partitions, so the first night works. From the second night on the next partition does not exist yet, the row goes to `events_default`, and at 00:00 UTC `create table … partition of` is refused with SQLSTATE 23514 (the default partition holds a row of the new range). The change stays in the store's buffer, so every later write fails: DEGRADED, then `STORE_UNAVAILABLE`. A restart that day is refused too.
- **West of UTC** the days are shifted the other way and the writes go on; changes of the first start's early hours are in `events_default`.
- **In UTC** there is no fault.

**The fix.** The bounds are written as UTC instants (`'2026-12-10T00:00:00Z'`), so a day partition is the UTC day it names whatever the server's time zone.

**Step 2, "day partitions are UTC days",** at the first start of M12 on an M11 database, one transaction:

1. every day partition whose bounds are not the UTC day of its name is detached, under a working name;
2. the rows of `events_default` are taken out (a day cannot be attached while the default partition holds rows of it);
3. each detached day keeps the events of the UTC day that most of it covers (the day of its middle; a day of 23 or 25 hours too), the others are taken out, and it is attached again as that day, with UTC bounds and that day's name for the table and its index. When that day's name is taken already, all its events are taken out and the table is dropped;
4. every UTC day of the events taken out gets its partition if it has none, and the events go back in through `events`, each to its day.

No event is changed, added or lost: only the table a row is in changes. A database whose days are UTC days already, and a new one, pass through with nothing to do, and are version 2 as well. The step's summary goes to the log.

**Why a numbered step** (owner, in the CDA-history session, 2026-12-13): M11 cannot use the result. East or west of UTC it would open the database and fail a day later, when its next local-day partition overlaps a UTC day. With the number, M11 refuses the database at once ("schema version 2, newer than this server's 1"), the upgrade from M11 asks for a backup with `pg_dump`, and the way back is that backup (ADR-0076 points 3 and 6). So M12 has one numbered step. That contradicts "M12 has no numbered step" in ADR-0076 point 3, ADR-0073 point 9, `docs/architecture/upgrade.md` and `docs/architecture/m12-plan.md`, which are the ACA's to amend (owner's answer of 2026-12-13, reported through the MCA).

**The upgrade tool's dry run** (`checkReadOnly`): besides the pending step it reports how many day partitions are not UTC days and how many events are in `events_default`; it changes nothing.

**Limits:**
- **The first start reads every repaired day once** (the attach checks its rows against the new bounds) and moves the events of the other hours: 1 in 24 in Sweden, up to half far from UTC. A large history makes that start long; the step's connection waits up to 6 hours (`STEP_TIMEOUT_MILLIS`) instead of the store's 60 s.
- **One transaction:** a failure leaves M11's layout, and the database needs room for the moved events and their WAL.
- **A table named `events_YYYYMMDD` that is not a day of `events`,** where a day must be made, stops the step with a message naming it.
- **The event table must be free:** the step takes its lock first and gives up after 30 s with a message saying so, e.g. while a `pg_dump` still runs; the start is refused and nothing is changed.
- **A day partition with an impossible date in its name** (`events_20261340`, hand-made) stops the step and the dry run.
- **A database that a build of M12 before this fix had thinned** (development only; none was released) keeps its `history_thinning` rows by day name, so a repaired day that took events in from a neighbour is not thinned again for the bands it is recorded for. Nothing is lost.
- **Thinning** never depended on this: it reads each partition's real bounds (`history-thinning.md` section 3).

**Tests** (`UtcDayPartitionsTest`, 20, on a real PostgreSQL with the JVM's time zone set per test; `M11Database` makes a database with M11's own statements): writes across the local and UTC midnights in UTC, Europe/Stockholm, America/New_York, Asia/Kolkata, Pacific/Auckland and UTC-12; M11's fault in Stockholm (two rows in `events_default`, 23514, the restart refused); the repair in six zones with every event compared before and after, and the writes going on; the summer-time days of 23 and 25 hours; a UTC database untouched; the dry run's counts; a repair that fails leaving M11's layout; M11's refusal of version 2; two partitions that share a UTC day; the step giving up after 30 s while another session holds the event table. `ThinningAfterRepairTest`: repaired days are thinned and stay UTC days. `UpgradeUtcDaysTest`: the tool's report and its backup question.

**Mutations** (2026-12-13): each of these fails a test: the bounds as date strings again; the events of a day's other hours deleted and not kept; the default partition's rows left in place; the dry run counting nothing; the tool's report line removed.

**Measured** (`RepairMeasurement`, not a test of the build; 2026-12-13, the dev computer against E1, untuned, the days written just before): an M11 database of a server in Sweden with 2 000 000 events in two days (2.01 GiB, rows of an event's real size) was brought to UTC days in **13.5 s**, 148 000 events a second, with 83 334 events (1 in 24) moved to another day. By that rate a day of 100 GB takes about ten minutes; such a day is not in memory, so expect longer. Not measured.

## 9. The days are made ahead, outside the write (M12; the external review's ARK-7, owner AVB, 2026-12-13)

**What the review found.** The partition of the next day was made inside the write transaction of the first change after UTC midnight: DDL with its locks in the middle of a write, and a failure of it failed the write, which is how section 8's fault stopped every write.

**Now:**
- **At the start** the store makes the partitions of today and the 7 days after it that are missing (`DAYS_AHEAD`), in a transaction of their own, after the schema steps.
- **Each night** the history worker does the same on its own connection, as the first thing of its run (`history-thinning.md` section 6), whether thinning is on or off. So a server that runs for months always has a week of days ahead.
- **A write** looks its day up once and finds it. It makes a day itself, and says so in the log, only when nobody did: a change written late into a day long past, or more than a week without a night run (the database away every night at that time, or its locks never free).

**Limits:** that last case still has DDL inside a write, as before, but can no longer hit section 8's fault, since the days are UTC days. On a night when a day is missing (normally one), the night run needs the event table's lock to make it. Behind a write in flight it waits for at most 2 s (`lock_timeout`), and writes that come meanwhile wait behind it, so a write can be held for up to 2 s; then it gives up, makes none of the days that night and tries again the next. A failure of the days ahead other than that wait ends the night's run, thinning included, and shows as `failed` when thinning is on. Two sessions making the same day at the same instant (the writer's fallback and the night run) can make one of them fail once; the write is tried again and finds the day.

**Tests:** `UtcDayPartitionsTest`: the start's eight days; twelve nights without a restart, a change either side of every UTC midnight, the night's days made ahead on another connection, and no day made by a write; a day nobody made is still made by its write. `ThinnerTest` and `HistoryThinningTest`: the night's run makes the days ahead with thinning on and off, and off stays `off`.

**Mutations** (2026-12-13): each of these fails a test: a write that makes its day without looking it up; a start that makes today's day only; a night's run that makes no days ahead.
