# ADR-0068: The picture in PostgreSQL/PostGIS, beside the file store

- Status: Accepted (owner, ANY A, 2026-12-07, through the MCA; proposed by the ACA the same day; M11 plan points 2 to 8, after the owner's answers ANC A, AND B, ANE C, ANF A, ANG B, ANH A, ANI, ANR B and ANS A). **Point 1 amended in place by CR-0062 part 1** (owner, APP A, 2026-12-07): plugin caches stay files; brought up to date with ECore's cache as built (the CDA's C8, 2026-12-08). **Point 8 corrected** (2026-12-08, the CDA's C1 review, F12): the worker writes every 250 ms, its flush tick, not 200 ms. **Point 8 amended in place from M13** (ADR-0073 point 7; owner, AST A and ASV B, 2026-12-10): a second connection for the history worker. **From M12 again** (owner AUR C, 2026-12-12): thinning is back in M12, so where this ADR says thinning is M12's, that holds again. **Point 8 amended again in place** (ARK-7, owner AVB, 2026-12-13): the second connection also makes the event table's days ahead, each night, also with thinning off.
- Date: 2026-12-07
- Deciders: Owner (advised by the ACA)
- Extends: ADR-0024 (the persistence manager)
- Builds on: ADR-0041 (unsaved moves), ADR-0005 (the history path), ADR-0019 (geodesic semantics), ADR-0060 (settings and credentials files)

## Context
ADR-0024 put all storage behind ECore's persistence manager, with two implementations chosen by configuration: a file store, and PostgreSQL with PostGIS. Only the file store has been built. The picture lives in memory, and `PictureStore` writes it as a snapshot and a journal of change events.

The owner made PostgreSQL/PostGIS one of M11's two priorities (2026-12-02). The M11 plan (`docs/architecture/m11-plan.md`, points 1 to 8) put the questions, and the owner answered them on 2026-12-06:
- **only the picture moves** (AND B). **emcc must still run without any database,** so that it stays portable and slim;
- **an append-only event table, kept with no limit** (ANE C). In M12 a function thins out old history, and M11's design must leave room for it;
- **PostGIS now**, as an indexed `geography` column that no query uses yet (ANF A);
- **the file store stays the default**, PostgreSQL is chosen by a setting, and the data is copied in at the first start and can be copied back to files (ANG B);
- **a database that goes away** is retried, then new changes are refused with a code of their own (ANH A, ANR B);
- **the test service** is the ESA's, as a portable package (ANI); Linux waits for M12 (ANS A).

Spike S8's persistence half (the plan's section 7, the CDA) measures the design before it is built. Its design note holds the exact tables and figures; this ADR holds the decisions.

## Decision
1. **The picture only.** With PostgreSQL chosen, the objects and layers are kept in the database instead of the snapshot and journal. **These stay files whichever store is chosen:**
   - plugin documents, and each user's own documents (ADR-0027);
   - plugin caches: `data/cache/`, each plugin's entries and its limit file (amended, CR-0062 part 1, SDK 1.13.0; ADR-0024). They are a cache, not a store, so the copies of point 7 leave them out, and a backup may too;
   - the settings emcc writes itself (`data/ecore-config.json`);
   - the admin's files: `settings/emcc.properties` and `settings/credentials/` (ADR-0060);
   - the declared folders (ADR-0049), the logs and the release's own files.

   Plugins see no difference: the SDK's object, layer and document calls are unchanged. A backup of an installation on PostgreSQL is the database plus the data folder.
2. **emcc runs without any database** (the owner's condition):
   - the file store stays complete, and it is the default;
   - nothing else in emcc needs a database;
   - ECore loads the JDBC driver only when an admin chooses PostgreSQL, so a start with the file store is as today.
3. **Choosing PostgreSQL.** An admin chooses the store in `settings/emcc.properties`, with the database's host, port, name and user there; the password goes in `settings/credentials/` (ADR-0060). The keys are ECore's (the CDA names them). ECore connects only to the host the admin sets. **With PostgreSQL chosen, ECore refuses to start if the database cannot be reached,** and says why.
4. **The tables.** The CDA's design note fixes their exact form within these rules:
   - **the current state:** one row per layer and per object, with its version, its content as `jsonb`, and for objects a `geography` column (point 6). ECore loads the picture from these rows at start;
   - **the event table:** one row per saved change, appended in the same transaction as the current state's change. A row holds the sequence number, the time, the kind (create, update, delete), whether it is a layer or an object, its id, and the whole state after the change (none for a delete);
   - **unsaved moves are not written** (ADR-0041). Their sequence numbers and versions are simply absent from the event table, and the next saved change of that object writes the version it has reached. The file store's declared lines (ADR-0041 point 3) are the file store's and have no counterpart here;
   - **the sequence and the versions continue** after the highest stored ones at a restart. As in the file store, numbers that unsaved moves used may be issued again (overview 4.8). The copy in (point 7) keeps each object's and layer's version and gives its create events new sequence numbers;
   - **the schema is versioned by ECore's own scripts,** applied at start. No migration library.
5. **The event table is kept with no limit** (ANE C), and **M11's design leaves room for M12's thinning** without a data migration:
   - **each row holds the whole state after its change,** not a difference. Removing a row between two others leaves every other row meaning what it meant;
   - **each row says whether its change was a move only:** nothing changed but `geometry`, `time`, and the symbol's `direction` and `speed`, the test of ADR-0041 point 1. Thinning drops such rows and keeps every create, delete and other change;
   - **the table is partitioned by the event's time,** with PostgreSQL's range partitions; the design note sets their size. Thinning works on one old partition at a time, never on the one being written;
   - **an index on the id and the time.** The sequence numbers stay as written, so a thinned stretch shows as gaps, like the journal's declared gaps;
   - **the current state is apart,** so thinning never touches the live picture or the start.

   **No history function in M11:** no audit view, playback or query API reads the table. The thinning function and its setting are M12's, decided then. This answers [`data-platform.md`](../architecture/data-platform.md) section 8's choice.
6. **PostGIS.** An object's geometry is also kept as a PostGIS `geography` column with a GiST index. It is geodesic (ADR-0019) and in WGS84, longitude first (ADR-0007). **No query uses it in M11:** the area of interest stays in memory (spike S3). A point where latitude ≠ longitude is stored and read back unchanged (the spike's pass mark 6).
7. **The copies between the stores** (ANG B):
   - **the copy in:** at the first start with PostgreSQL against an empty database, ECore copies the file store's picture into it, checks the counts and logs them. Each layer and object goes in as a create event at that moment, so the history starts there. The file store's folder is left untouched;
   - **the copy back:** an admin who returns to the file store chooses it again with an empty store folder, and names the database to copy from in a one-off setting. At that start ECore copies the database's current picture into the files, checks the counts and logs them, and leaves the database untouched. The history stays in the database, since the file store keeps none;
   - **neither copy writes into a store that is not empty.** With PostgreSQL chosen and a database that already holds a picture, the database is the store, and the file store's folder is not read.
8. **Write-behind,** as ADR-0024 says: a change is done when it is applied in memory. ECore's persistence worker writes the saved changes in batches, one transaction each, at most every 250 ms, the persistence worker's flush tick. One worker writes, so there is no connection pool. **Amended (from M12, ADR-0073 point 7; AUR C):** one worker writes the picture's changes; ECore's history worker has a second connection, for old partitions and, **since ARK-7** (owner AVB, 2026-12-13; ADR-0073 point 7), the days ahead, so it runs whenever the picture is in PostgreSQL. There is still no pool. The Monitor shows the backlog and the write time.
9. **A database that goes away while emcc runs** (ANH A, ANR B):
   - ECore keeps working in memory and retries with backoff, and the Monitor shows DEGRADED. Reading and the live picture go on;
   - past a limit (by default 100 000 changes waiting, or 5 minutes; the CDA names the settings), the object store refuses new changes with the rejection code **`STORE_UNAVAILABLE`** until the database is back. The code is new in SDK and data model 1.12.0 (the PDA's CR);
   - **unsaved moves** (ADR-0041) are neither counted nor refused, since they are never written;
   - when the database is back, the backlog is written in order, and the refusals end.

   So nothing is lost silently, and no memory grows without bound.
10. **What emcc ships:** only the PostgreSQL JDBC driver (BSD-2-Clause), at an exact version, with its notice. **PostgreSQL and PostGIS are never shipped** (ADR-0024): an admin runs them as a separate service. The release's readme says that emcc runs without them.
11. **Platforms and the test service.** The JDBC driver is pure Java, so the code is the same on Windows and Linux. M11 tests on Windows, against the ESA's PostgreSQL with PostGIS as a portable package that moves in a zip, on loopback only (ANI; `external/`). Linux is tested with L1 in M12 (ANS A).

## Alternatives considered
- **All four of ECore's stores in PostgreSQL** (the plan's Q2 A): one backup for everything, and later nodes share one database. The owner chose the picture alone, with the condition that emcc runs without a database.
- **A retention period for the event table** (Q3 A, default 7 days): a bounded size. The owner chose to keep it all, and to thin out old history in M12.
- **The current state only** (Q3 B): smallest, but history would later need a data migration.
- **Differences in the event rows** instead of whole states: smaller rows, but thinning would have to rewrite the rows after each one it removes.
- **One unpartitioned event table:** simpler, but thinning and its vacuum would work on the whole table while it is written.
- **JSON only, PostGIS when a query needs it** (Q4 B): less now, a migration later.
- **A one-way copy only** (Q5 A): going back would leave the database's newer picture behind. **PostgreSQL as the default** (Q5 C): every installation would need a database.
- **Dropping what cannot be written** (Q6 B) loses data silently; **stopping the server** (Q6 C) stops reading and the live picture too.
- **`INTERNAL_ERROR` for the refusals** (Q16 A): no SDK change, but a plugin could not tell a database that is away from a fault.
- **A migration library** (e.g. Flyway) or **a connection pool** (e.g. HikariCP): a dependency each, for one schema and one writer.

## Consequences
- **CDA:** spike S8's persistence half and the design note (C1); the PostgreSQL picture store behind `PictureStore` (C2); the copies (C3); the database going away (C4); the settings' keys; the Monitor's backlog, write time and DEGRADED state.
- **PDA:** `STORE_UNAVAILABLE` in `change-rejection.schema.json`, the Java `ChangeRejection` and the web SDK's model, in SDK and data model 1.12.0 (D3). The CR says what a plugin that reads the codes sees.
- **ESA:** the portable PostgreSQL/PostGIS package (E1), with its versions and licences in its sheet.
- **ITA:** specs for a restart, both copies, the database stopped and back, `STORE_UNAVAILABLE` past the limit, and a run with no database; the full run against PostgreSQL and the quick run against the file store (T1, T2).
- **SRA:** SQL only through parameters, the database role's rights, the credentials file, the copies.
- **UDA:** PostgreSQL in the admin guide: choosing it, the service, both copies, the failure rule, the kept history, and that emcc runs without it.
- **MCA:** the JDBC driver's notice and the readme's PostgreSQL part in the release.
- **ADR-0024:** extended; its second implementation arrives in M11, for the picture. Overview 4.8 says so.
- **M12:** the thinning function, on the board.
