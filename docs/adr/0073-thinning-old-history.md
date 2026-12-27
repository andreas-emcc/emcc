# ADR-0073: Thinning out old history: age bands of moves per object, copied and swapped per day

- Status: **Accepted** (owner, AST A, 2026-12-10; proposed by the ACA the same day), **for M12**: the owner moved thinning to M13 (ASV B, 2026-12-10), then **back to M12** (AUR C, 2026-12-12, through the MCA), built by a second session of the CDA. **Point 9 amended in place** (AUR C, the ACA's answer to the MCA's question): `history_thinning` takes no schema number. **Point 8 amended in place** (owner, 2026-12-12, in the ACA's session): an upgrade from M11 leaves thinning off. **Points 3 and 7 amended in place** (owner AUW and AUY, 2026-12-13, in `CDA-history`'s session): a day whose copy has begun is always finished, `max-duration` only stops new days from starting; the window is in the server's time zone and a server started inside it runs that night; users' moves are kept on top of the one per interval. **The Context and points 7, 8 and 9 amended in place** (owner AVJ to AVL, 2026-12-13, in `CDA-history`'s session; ARK-7, owner AVB): the day partitions are UTC days as built, M11's repaired by M12's numbered step 2, so the upgrade from M11 asks for a `pg_dump` and that backup is the way back to M11; the history worker's second connection also makes the days ahead each night, and the worker runs whenever the picture is in PostgreSQL, also with thinning off. After the owner's answers ASJ A with a note, ASK A and ASL A (2026-12-10, in the ACA's session). The options are in `docs/architecture/m12-wall-history-layers.md`, Part B.
- Date: 2026-12-10
- Deciders: Owner (advised by the ACA). ANE C (2026-12-06): the event table is kept with no limit, and M12 thins out old history; ASV B (2026-12-10) moved thinning to M13; AUR C (2026-12-12) brought it back to M12.
- Extends: ADR-0068 (the picture in PostgreSQL; point 5's room for thinning), ADR-0004 (workers and timers), ADR-0041 (the move test). **Amends ADR-0068 point 8** in place, from M12 (AUR C; from M13 under ASV B): a second connection, for the history worker only (point 7 below).

## Context
With PostgreSQL chosen, every saved change is a row in `events`:
- the table is partitioned by time, one partition per UTC day (as built from M12: M11 made days of the server's time zone, and M12's numbered step 2 repairs them, AVJ and AVK, ADR-0076 point 3);
- each row holds the whole state after the change, who made it (`by`), and `move_only`.

It grows by about 1 160 bytes an event, about 100 GB a day at 1 000 saved changes a second (spike S8). ADR-0068 point 5 left room for M12 (M13 under ASV B, M12 again under AUR C) to thin it out with no data migration.

The CDA's trial in M11 (`server/docs/picture-in-postgresql.md` on `integration/sdk-v1.13`, section 7) settled how:
- deleting half an hour's moves took 11 minutes, and freed nothing until a `VACUUM FULL`;
- copying the rows to keep into a new table costs about as much as writing them once, and needs no vacuum.

Nothing reads the table yet: no playback, no audit view. The file store keeps no history, since its journal is emptied at each compaction, so there is nothing to thin there.

## Decision
1. **Only with PostgreSQL.** With the file store, the settings are ignored and the Monitor says "no history kept".
2. **What is removed:** rows with `move_only` whose `by` names no user.
   - **Always kept:** creates, deletes and every other change;
   - **every move a user made** (ASL A): they are few, and they are the audit trail;
   - each object's first and last move in the partition.
3. **The rule:** within a band, at most one move per object per interval, the first in each interval counted from midnight UTC.
   - **Amended (AUY, 2026-12-13):** the rule thins only the moves point 2 lets go. Users' moves and each object's first and last move in the partition are kept on top of the one per interval.
4. **The bands** (ASJ A, with the owner's note): a list of age and interval pairs, all the admin's.
   - **Defaults:** 1 day: 10 s; 7 days: 1 min; 30 days: 10 min. E.g. "365 days: 1 h" suits really old AIS data.
   - **Limits:** at most 8 bands, with ages and intervals both rising; an age from 1 day; an interval from 1 s to 1 day. A list that breaks these stops the start.
5. **Per partition, as it ages:**
   - a day is thinned when its newest hour is older than a band's age, and again with each coarser band it enters;
   - today's partition and the pre-made one for tomorrow are never touched;
   - so the live picture, the start and the writes are never affected.
6. **Copy and swap, never delete in place:**
   - the kept rows are copied into a new table in slices, each well within a worker's budget;
   - then, in one short transaction, the old partition is detached, the new one attached for the same day, and the old one dropped;
   - a stop or a crash before the swap leaves the old partition in place, and the next run drops the half-made table;
   - **the swap must not stall the writes:** it runs with a short `lock_timeout` and is tried again later if it cannot get its locks. The new table gets the day's range as a `CHECK` constraint before it is attached, so attaching does not scan it. The CDA may use `DETACH PARTITION … CONCURRENTLY`; its design note settles the statements.
7. **The history worker:**
   - ECore's own worker and timer (ADR-0004);
   - it runs in a nightly window that opens at `emc2.history.thinning.at` (02:00 by default, in the server's time zone) and lasts `max-duration` (2 h by default). At most one run starts in a window, and a server started inside the window runs that night (AUY, 2026-12-13);
   - **amended (owner AUW, 2026-12-13): a day whose copy has begun is always finished.** `max-duration` only stops new days from starting: the worker checks the window before each day, so a run may end after the window closes. The days not started wait for the next night;
   - **it has a second database connection, for old partitions and the days ahead,** so the persistence worker's batches go on meanwhile. ADR-0068 point 8 says "one worker writes, so there is no connection pool". It is amended in place to "one worker writes the picture's changes; the history worker (ADR-0073) has a second connection for old partitions and the days ahead". There is still no pool;
   - **amended (ARK-7, owner AVB, 2026-12-13): the days ahead.** Each night's run first makes the missing partitions of today and the seven days after it, so the persistence worker does not make one inside a write at UTC midnight. The worker therefore runs whenever the picture is in PostgreSQL, also with thinning off; then the days ahead are all it does, and the Monitor's line says off;
   - a database that goes away stops the run, and the next night resumes it.
8. **It is on by default** (ASK A): `emc2.history.thinning.enabled=true`. Its settings are ECore's, in `settings/emcc.properties`: `enabled`, `bands`, `at` and `max-duration`. The CDA spells the keys.
   - **Amended (owner, 2026-12-12, in the ACA's session): off after an upgrade from M11.** Thinning removes moves for good, so it waits for the admin's backup (when this was decided, M12 had no numbered step and the upgrade would not have asked for one). The upgrade tool therefore writes `enabled` as `false`, not as a commented default, in the new release's block of the admin's `emcc.properties` (ADR-0076 point 3), and its report says why. The admin turns it on after a `pg_dump`. A new install keeps it on. Since M12's numbered step 2 (AVJ, 2026-12-13; ADR-0076 point 3) the upgrade from M11 with PostgreSQL asks for that backup anyway; thinning stays off after it all the same.
9. **The record:** a table `history_thinning`, with one row per partition and band applied: the day, the interval, when, and the rows and bytes before and after.
   - **Amended (AUR C, 2026-12-12): no schema number.** It is a table that M11 ignores, and thinned partitions keep the shape M11 reads, so ECore adds it if it is missing, at any start, without a number (ADR-0076 point 3). The table alone would not make the upgrade ask for a `pg_dump`; M12's step 2, the repair of M11's day partitions, does (AVJ, 2026-12-13).
   - **After an upgrade from M11,** thinning is off until the admin turns it on (point 8). Thinning alone would not stop M11 reading a day, but M11 refuses a database at schema version 2, so going back to M11 is through the `pg_dump` taken before the upgrade (AVJ). The Administrators Manual says so.
10. **What views show afterwards** (for the playback and audit views to come):
    - every kept row is still a whole state;
    - between two kept moves a track is drawn straight;
    - a view says "thinned to one move a minute" from `history_thinning`;
    - the sequence numbers stay, so a thinned stretch shows as gaps, as unsaved moves already do.
11. **The Monitor:** a "History" line in the picture's tile:
    - off, idle, running or failed;
    - the last run, the partitions thinned, the rows removed and the bytes freed;
    - the oldest day not yet at its band;
    - the next run.

No SDK or data model change.

## Alternatives considered
- **One band, or one interval** (ASJ B, C): simpler, but old AIS data and last week's tracks need different detail.
- **Off by default** (ASK B): the table would grow without bound until an admin acts.
- **Thinning users' moves too** (ASL B): saves little, and loses the audit trail of who moved what.
- **`DELETE` in place:** 673 s for an hour in S8, and no space back without `VACUUM FULL`, which locks the partition.
- **A retention period** (dropping whole old days): the owner chose thinning (ANE C).
- **Thinning on the persistence worker:** a long copy would hold up the writes.
- **Keeping the last move before each other change:** more rows, and the kept moves already bound each interval.

## Consequences
- **CDA:**
  - the history worker: the bands, the slices, the copy and swap, the recovery and the record table;
  - the second connection;
  - the settings and their checks;
  - the Monitor's line and its OTLP gauges;
  - tests on the ESA's PostgreSQL with days made old;
  - the upgrade tool's `enabled=false` after an upgrade from M11 (point 8);
  - **in M12, by a second CDA session, `CDA-history`** (AUR C; `CLAUDE.md` section 6), after the main session's C1.
- **ACA:** ADR-0068 point 8 amended in place (2026-12-10), from M13, and from M12 since AUR C.
- **ITA:** a spec on the ESA's PostgreSQL. A day of moves made old is thinned to its band, and checked:
  - creates, other changes and users' moves stay;
  - the first and last moves stay;
  - the picture and the writes go on meanwhile;
  - a run stopped halfway leaves the day whole.
- **UDA:** the Administrators Manual: the bands with the owner's yearly example, the free space a copy needs, the Monitor's line, and turning it on after an upgrade from M11, with a `pg_dump` first.
