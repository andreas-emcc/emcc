# ADR-0024: Persistence manager with file store, and PostgreSQL/PostGIS from M2

- Status: Accepted (owner, 2026-10-10). **Amended in place by CR-0062 part 1** (owner, APP A, 2026-12-07): plugin caches; brought up to date with ECore's cache as built (the CDA's C8, 2026-12-08)
- Date: 2026-10-10
- Deciders: Owner (advised by the ACA)
- Supersedes: ADR-0011 (persistence manager with file store and PostgreSQL/PostGIS)

## Context
ADR-0011 put all storage behind a persistence manager, with a file store for the internal demo (M0) and PostgreSQL with PostGIS from the first demo (M1).

While planning M1, the owner moved PostgreSQL/PostGIS to M2 (2026-10-10), so that M1 concentrates on login, CoT and the polar map. The file store from M0 is enough for the M1 demo: one server, with the whole picture in memory.

Everything else in ADR-0011 is unchanged and is restated here, so that this ADR stands on its own.

## Decision
- The **persistence manager** in ECore is the only path to persistent storage, for core and plugins. Plugins access it through the SDK.
- It stores objects and layers (fed by change events), plugin documents (a namespaced key mapping to JSON) and settings. Later also an append-only event log.
- **Plugin caches** (amended, CR-0062 part 1, SDK 1.13.0): each plugin's own binary entries, which no other plugin sees, on ECore's worker for caches, not the documents' worker.
  - **The files:** one file per entry of at most 4 MiB, `data/cache/p-<plugin-id>/e-<key>.bin`, and the plugin's limit in `data/cache/p-<plugin-id>/limit` (owner, in the CDA's session, 2026-12-08), so the limit is kept across restarts.
  - **The size:** the plugin's limit, 256 MiB until it sets its own, is the only one. After a put, and at once after a lower limit, the least recently used entries go until the cache is within it.
  - **The drive's reserve** (APQ A): a put is refused while the data folder's drive has less than 1 GiB free. That is checked first, and nothing is removed for it; then a put larger than the limit is refused. A refused put changes nothing.
  - **A cache, not a store:** a plugin works without its entries, and ECore may lose them. An entry that cannot be read is removed. An admin may empty `data/cache/` while emcc is stopped, which also sets each limit back to 256 MiB until its plugin sets its own; copies and backups may leave it out.
  - **The Monitor** shows each plugin's cache: its entries, its bytes of the limit, and whether its last put was refused at the reserve.
- Two implementations, selected by configuration:
  - **File store** (JSON files): M0 and M1.
  - **PostgreSQL with PostGIS:** from **M2**. Geometries use geodesic semantics, for example the `geography` type (ADR-0019).
- Writes are **write-behind**: a change is done when applied in memory, and persistence follows asynchronously.

## Alternatives considered
- **PostgreSQL in M1, as ADR-0011 planned:** more work in M1, and a database to install on every test and demo machine before the login and CoT work is done.
- **SQLite:** a single file and simple, but weaker for concurrent writers and for scaling to several servers.
- **A document database (e.g. MongoDB):** flexible, but weaker spatial queries than PostGIS and a less familiar choice for self-hosted, disconnected sites.
- **Write-through:** no data lost on a crash, but every change waits for the database.

## Consequences
- **M1 keeps the file store.** The data model's major version 1.0.0 needs a migration of stored M0 data in the file store (ADR-0023: `dataType` and `dataSource`).
- **Area-of-interest queries in M1** (spike S3) run on the in-memory picture, not in a database.
- The second implementation, which proves that the abstraction is real, arrives in M2.
- **PostgreSQL/PostGIS runs as a separate local service.** It is not shipped with emc2: PostGIS is GPL-2.0, and the PostgreSQL licence is not on the list in `CLAUDE.md` section 4. The JDBC driver is BSD-2-Clause.
- A crash can lose the last moments of changes. This is acceptable now, and write-through can be added later per data type.
- ADR-0011 is superseded. ADR-0019's "PostGIS from M1" now reads M2. Its rule (geodesic semantics in storage and queries) is unchanged.
