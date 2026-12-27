# The picture in PostgreSQL

By default emcc keeps the live picture, the layers and the objects in them, in two files in the `data` folder, `snapshot.json` and `journal.jsonl`. That needs nothing from you and nothing else on the computer. If your organisation wants the picture in a database, emcc can keep it in **PostgreSQL with PostGIS** instead. This chapter says what you need, how to set it up, what happens at the first start, what to back up and how to go back to files. The release's own `readme.md`, at the top of the folder, has the same in a short form, in its part *The picture in PostgreSQL (optional)*, and points here.

**emcc runs without a database, and does so by default.** Nothing else in emcc needs one. With the files chosen, emcc does not even load the database driver.

> **From M11 to M12.** M11's PostgreSQL store had a fault on a server whose time zone is **east of UTC**, for example in Sweden: from the second night a saved change could make the later writes fail, and emcc then refused to start. M12 mends it, and **brings an M11 database right at its first start**: see [From M11: the days of the history](#from-m11-the-days-of-the-history). Do not use M11's PostgreSQL store on such a server.

## What moves, and what does not

Only the **picture** moves: the layers and the objects. These stay in files, whichever store you choose:

- the settings that emcc writes itself, `data/ecore-config.json`, and the documents of the plugins and of each user;
- the plugins' caches in `data/cache/`;
- your own files: `settings/emcc.properties` and `settings/credentials/`;
- the folders that plugins read (terrain, imagery), the logs and the release itself.

So a **backup** of an installation that keeps its picture in PostgreSQL is **the database plus the `settings/` and `data/` folders**. See [What to back up](#what-to-back-up).

Besides the layers and objects, the database keeps **a history**: one row for each saved change, with the whole object as it was after the change. Nothing in emcc reads the history yet. It is kept, with no limit, for a later release that can thin it out: see [The history grows](#the-history-grows).

## What you need

| You need | Notes |
|---|---|
| **PostgreSQL** | emcc was tested with **PostgreSQL 17.12** on Windows. Another version may work; it has not been tried |
| **PostGIS**, in the database's `public` schema | emcc was tested with **PostGIS 3.7.0**. emcc stores each object's position as a PostGIS `geography` too, with an index, and **refuses to start without PostGIS**, naming it |
| **A database and a user for emcc** | The user needs to be able to create schemas and tables in the database. It needs **no** other right: no superuser, no right to create databases or roles |
| **A way to reach the database from the emcc server** | The host and the port of the database. emcc connects only to the host that you name here |

You set up and look after the database yourself: the installation, the drive, the backups of the database, and its tuning. emcc does not install it, and the release does not contain it.

### Make the database and the user

An administrator of PostgreSQL does this once, with `psql` or another client, as the database's superuser. The names `emcc` are only examples. *Not run for this chapter:* these are the standard commands. The test database was made with scripts of its own, as a user that owns its database with PostGIS in it and nothing more, which is what the commands make, and emcc ran against it in every test here; but the test database's user may not create users or databases, so the commands themselves were not run.

```sql
CREATE ROLE emcc LOGIN PASSWORD 'a-long-password';
CREATE DATABASE emcc OWNER emcc;
\c emcc
CREATE EXTENSION postgis;
```

`CREATE EXTENSION postgis` is run **in the database that emcc will use, by the superuser**, and it puts PostGIS in the database's `public` schema. emcc itself never creates the extension: its user has no right to.

emcc makes its tables in **one schema** of the database, which it makes if it is missing (the setting `emc2.picture.postgresql.schema`, `emcc` by default). That is why its user needs to be able to create a schema. If you do not want that, make the schema yourself and give the user all rights on it.

## Settings

In `settings/emcc.properties`, in the group **The picture in PostgreSQL (optional)**. All its lines are comments in the release, with their defaults. Remove the `#` from the ones you set.

| Setting | What it does | Default |
|---|---|---|
| `emc2.picture.store` | Where the picture is kept: `files` or `postgresql` | `files` |
| `emc2.picture.postgresql.host` | The database's host name or address. A plain name or address only | `127.0.0.1` |
| `emc2.picture.postgresql.port` | Its port | `5432` |
| `emc2.picture.postgresql.database` | The name of the database. A plain name | `emcc` |
| `emc2.picture.postgresql.user` | The user emcc logs in as | `emcc` |
| `emc2.picture.postgresql.schema` | The schema of emcc's tables. Lower-case letters, digits and `_` only. Made if it is missing | `emcc` |
| `emc2.picture.postgresql.max-backlog` | How many saved changes may wait in memory while the database cannot be written, before emcc refuses new ones: see [When the database goes away](#when-the-database-goes-away) | `100000` |
| `emc2.picture.postgresql.max-away` | How long writes may fail before emcc refuses new changes. A number with a unit, for example `5m` or `90s` | `5m` |
| `emc2.picture.copy-back` | Copying the picture back into files, once: see [Back to files](#back-to-files) | `false` |

**The password** is not in that file. It goes in `settings/credentials/postgresql.properties`, which the release has as a template with only comments:

```
emc2.picture.postgresql.password=the-password
```

The file is read like the other files in that folder, and the same rules hold: only the account that emcc runs as and administrators may read it. See [The credentials folder](03-02-credentials.md). No password goes on the command line or in `emcc.properties`.

**Restart the server** after you have changed any of these.

## The first start

At the first start with PostgreSQL chosen emcc:

1. checks the settings, and connects. It **does not start** if a value is wrong, or if the database cannot be reached or does not let it in: the log says why (see [Problems](#problems)). A server whose database is away does not run on files instead;
2. makes its schema and its tables, if they are not there. **PostGIS must already be in the database.** The log says: *Made the picture's tables in emcc@127.0.0.1:15434/emcc (schema emcc), schema version 2*. A database that M11 made is brought to version 2 here: see [From M11](#from-m11-the-days-of-the-history). It also makes the event table's days for today and the seven days after it, and every night after: see [What the database holds](#what-the-database-holds);
3. looks at the database. **If it holds no picture and the `data` folder holds one** (`snapshot.json` or `journal.jsonl`), emcc **copies the files' picture into the database**, one create for each layer and object, each with its version kept, in one transaction. It then **reads the copy back and compares it** with what it copied, layer by layer and object by object, and **stops if anything differs**. The files are left as they were. The log says, with the numbers of the picture:

```
Copied the picture into emcc@127.0.0.1:15434/emcc (schema emcc): 7 layers and 18 objects, in 135 ms; the file store in data is left as it was
```

That is the demo picture of the release. The copy of a large picture takes longer, and so does the start.

A database that **already holds a picture** is the store: the files are not read, and nothing is copied. emcc never writes into a database that holds a picture, and never writes over files that hold one.

**After the first start** the picture is read from the database, and the files in `data` are not used: with the files moved aside, the next start has the same layers and objects, and no new `snapshot.json` or `journal.jsonl` is made. Whether the files are there makes no difference once the database holds a picture. Keep them as a copy from the time of the change, or move them away.

## What the database holds

| Table | What it holds |
|---|---|
| `layers`, `objects` | The current picture: one row for each layer and object, with its whole content as JSON. An object's geometry is also in a `geography` column with an index |
| `events` | The history: one row for each saved change, partitioned by **UTC day** (`events_YYYYMMDD`, named by the UTC date, which is also its range). emcc makes today's and the next seven days' partitions at the start, and again every night, so that no write has to make one |
| `history_thinning` | M12: one row for each day that the nightly thinning has thinned, and to which interval: see [Thinning out old history](#thinning-out-old-history). M11 ignores it |
| `store_state` | One row: the version of the schema, of the data model and the last sequence number. A database written by a **newer** schema or data model than the server's is refused. M12 writes schema version **2**; M11 reads only version 1 |

Do not change these tables. emcc makes them with its own statements, and has no migration tool. A **move that is not saved** (a simulated track on its way, which is not part of the picture's history) is not written; the object's next saved change writes the position it has reached.

## What to back up

- **The database.** Use PostgreSQL's own tools, `pg_dump` or a file-level backup. emcc does not back it up.
- **`settings/` and `data/`**, as before: see [What to back up](03-00-settings-files.md#what-to-back-up). The `data` folder holds the settings made in the Settings workspace. It no longer holds the picture. `data/cache/` need not be in the backup.

A restore of the database and of the folders **to the same moment** is the safest. The history and the picture are in the same database and are written together.

## Back to files

To return to the files:

1. Stop the server.
2. In `emcc.properties` set `emc2.picture.store=files` and `emc2.picture.copy-back=true`.
3. The `data` folder must hold **neither `snapshot.json` nor `journal.jsonl`**. Move them aside if they are there. A `data` folder that holds a picture is left as it is: emcc says so in the log and does not copy.
4. Start the server. emcc writes the database's **current picture** into a new `snapshot.json`, reads it back and compares it, and **stops if anything differs**. The log says: *Copied the picture back from emcc@127.0.0.1:15434/emcc (schema emcc) into the file store in data: 8 layers and 18 objects, in 318 ms; the database is left as it was. Remove the copy-back setting*. **The history stays in the database**: the files keep none.
5. Take `emc2.picture.copy-back` out, or set it to `false`. If it is left on, the next start only warns: *The picture is not copied back from emcc@127.0.0.1:15434/emcc (schema emcc): the file store in data is not empty. Remove the copy-back setting*, and the files are used as they are.

A picture that you change while it is kept in PostgreSQL is in the copy: after a layer had been added the copy had 8 layers where the first copy in had 7.

## The history grows

Every saved change adds a row, whole, with its indexes: about **1 200 bytes** each. At the heaviest load emcc was measured with, **1 000 saved changes a second** all day, that is about 100 GB a day. A real installation is far below that, because most moves of simulated tracks are not saved.

From M12 emcc can **thin out the old days**, and that is the way to keep the history from growing without a limit: see [Thinning out old history](#thinning-out-old-history). Thinning is **on** in a new installation. After an upgrade from M11 it is **off** until you turn it on. With it off, or between the nights, **you keep the database's drive from filling**: check its free space and know how fast it falls, because a full drive stops the database. Plan the drive for the history before you choose PostgreSQL for a busy installation.

A database that you set up for a large load wants more than PostgreSQL's defaults, for example a larger `shared_buffers` and a larger `max_wal_size`. They are yours to set.

## Thinning out old history

The history keeps every saved change. Most of them, on a busy installation, are **moves**: a track that moved, saved again and again. After a day nobody asks for each second of a track. Each night emcc **thins** the old days: of the moves that **no user made**, an object keeps **one in each interval**, and its **first and last move of the day**.

**What is kept, always:** every change that is not a move (a create, a delete, an edit, a layer's change), and **every move that a user made**. A user's move is kept on top of the one per interval. **What is removed is removed for good**: the thinned day does not come back. Only the history is thinned. The picture, the layers and the objects as they are now, is never touched.

The settings are in `settings/emcc.properties`, in the group **Thinning out old history**:

| Setting | What it does | Default |
|---|---|---|
| `emc2.history.thinning.enabled` | `true` thins, `false` does not. With the picture in files it has no effect: the file store keeps no history | `true`; after an upgrade from M11 `false` |
| `emc2.history.thinning.bands` | Pairs `age:interval`, separated by commas: a day **older than the age** is thinned to **one move in the interval**, and again, coarser, with each further band it enters. At most 8 pairs, ages and intervals **both rising**, an age from 1 day (`d`), an interval from 1 second to 1 day (`s`, `m`, `h`, `d`). For years of history add a pair such as `365d:1h` | `1d:10s,7d:1m,30d:10m` |
| `emc2.history.thinning.at` | When the night's run starts, `HH:mm`, **in the server's time zone** | `02:00` |
| `emc2.history.thinning.max-duration` | How long after that a **new day** may still be started, from `1m` to `1d` | `2h` |

**With the default bands** a day is thinned to one move in 10 seconds when it is a day old, to one a minute at 7 days and to one in 10 minutes at 30 days. Today's day and tomorrow's are never thinned. The intervals are counted from **midnight UTC**, as the days are.

**When it runs.** Once a night, when the clock of the **server's time zone** passes `at`: *02:00 is the server's time, not UTC*. A server that is started inside the window from `at` to `at` plus `max-duration` runs that night. It takes the due days **oldest first**. **A day that has begun is always finished**, also when `max-duration` has passed: the time only stops new days from being started. A run that is stopped halfway (the server is stopped) leaves the day as it was, and the next night's run starts by clearing away what it left.

**What the server needs.** A day is **copied** into a new table, with only the rows that are kept, and the old table is dropped when the copy is done. So the database needs **free room for the largest day's kept rows and for their write-ahead log**. The swap takes the event table's lock for a moment, at most two seconds; writes that come in that moment wait. If the lock is not free the swap is tried again, ten times a minute apart, and then the day waits for the next night.

**Take a backup before you turn it on** for a database that has not been thinned: what it removes cannot be got back except from a backup. Use `pg_dump`, as in [What to back up](#what-to-back-up). An upgrade from M11 sets `emc2.history.thinning.enabled=false` for that reason, as a line that is **not** commented out, with a note above it. To turn it on, take the backup, change the line to `true` and restart emcc.

**Back to M11.** M11 reads a thinned day as any other, with fewer moves. M11 cannot read an M12 database at all (see [From M11](#from-m11-the-days-of-the-history)).

### The Monitor

The card **Picture store** has a section **History**, in the order: the state (*thinning off*, *thinning idle*, *thinning runs* or *thinning failed*, with the first sentence of the error), the last run (*last run 16:24*, or *since* while it runs), *2 days thinned*, *23280 events removed*, *4.2 MiB freed*, the oldest day that is not yet at its band, and the next run. With the picture in files it says *no history kept*; with thinning off it says *thinning off* and names the setting.

![The History section of the Picture store card](images/admin-monitor-history.png "The card after a run that thinned two days: the state, the last run, the days thinned, the events removed, the space freed and the next run. The times are the browser's.")

A run that fails (the database goes away, or any other error) stops for the night: the card says *thinning failed* with the reason, and the next night's run starts again. Nothing is tried again the same night.

### What is not guarded

- **A write into a day while it is copied can be lost from the history.** The picture's writer writes into an old day only when changes waited in memory for more than a day while the database was away. If such a write lands after its object's slice was copied and before the swap, its events are not in the thinned day. The current picture is never affected. This is a known limit.
- **An object with very many rows in one day** is copied in one piece. If that cannot be done within 25 seconds even alone, the run fails every night, and the card says so.
- **The old table is read in index order.** On a disk that reads slowly in random places a large day takes much longer than its size suggests.
- **A day that keeps everything** (nothing to remove at that interval) is copied once for each band before it is found to need no swap, and the card says 0 freed.

### What was tried

On a development build of M12, against a PostgreSQL 17.12, two days of 12 000 events each (20 objects, a move a second for ten minutes, 120 of them by a user) were made old and put into the event table. With the setting on and `at` two minutes ahead, the run started at that minute, took under a second, and **thinned both days to one move a minute**: 360 events kept in each of the 12 000, **all 120 user moves kept**. The card said *2 days thinned*, *23280 events removed*, *4.2 MiB freed*, and *next run* the next day at the same time; the record `history_thinning` had a row for each day with the interval of 60 seconds. A band that does not rise (`7d:1m,1d:10s`) and a `max-duration` of `30s` each stopped the start and named their setting: *emc2.history.thinning.bands: the bands' ages and intervals must both rise: 1d:10s follows 7d:1m* and *emc2.history.thinning.max-duration: the longest run must be from 1 minute to 1 day: 30s*.

**Not tried here:** a day of real size. The project's own measurement, on one computer with an untuned PostgreSQL and days written just before (so mostly in memory), thinned a day of 2.7 million events (3.1 GiB) to a tenth in **62 seconds**, and a day where nothing could be removed took 81 seconds; a day at the heaviest load, 86 million events, is **estimated** at about 35 minutes to an hour and a half, and has not been measured. Also not tried: a run that fails, a run stopped halfway, the lock that is not free, the second, third and later bands one after the other, and a server whose time zone is not Stockholm's.

## From M11: the days of the history

M11 made the event table's day partitions as days of **the server's own time zone**, but named them by the UTC date. On a server **east of UTC** (Sweden is one hour east) a saved change between local midnight and UTC midnight then belonged to the next day's range. The first night worked; from the second night that day's partition did not exist, the change went into a default partition, and when emcc went on to make the partition at UTC midnight the database **refused**. Every later write failed, the picture went *Unavailable*, and **a restart was refused too**. West of UTC the writes went on but the days were shifted; in UTC there was no fault.

M12 makes **UTC days**, and brings an M11 database to them at its **first start**, in one step, **schema step 2** (the schema's version becomes 2):

1. each day that is not the UTC day of its name is taken apart, and the events in the default partition with it;
2. each such day keeps the events of the UTC day that **most of it covers**, and the events of its other hours go to the day they belong to, a new partition made if it is missing;
3. no event is changed, added or lost: only the table that holds a row changes.

The log says what it did: *Schema step 2 (day partitions are UTC days) starts in emcc@127.0.0.1:15434/emcc (schema emcc); the start goes on when it is done*, then *the event table's days are UTC days: 2 brought to their UTC day, 1100 events moved to their days*, then *done … the picture's tables are now of schema version 2, in 77 ms*. A database that already has UTC days, and a new one, pass through with nothing to do.

**What it means for you:**

- **The upgrade asks for a backup.** The step changes the database's tables, so [the upgrade tool](02-09-upgrading.md) stops until you have made a `pg_dump` and say so with `--backup-done`. Do the same if you start M12 on an M11 database by hand: **back up first**.
- **M11 refuses the database afterwards**: *the picture's tables are of schema version 2, newer than this server's 1; use a newer server*. **The way back to M11 is the backup**, restored into the database. Starting M11 on the repaired database is not a way back.
- **The first start can take long on a large history.** It reads each repaired day once, and moves the events of the other hours: one in 24 in Sweden, up to half of them far from UTC. The step may wait up to **six hours**, where the store otherwise waits a minute. The project's measurement, on one computer, was **13.5 seconds for 2 million events** in two days; by that rate a day of 100 GB takes about ten minutes, and expect longer because such a day is not in memory. It was not measured at that size.
- **A start is refused after 30 seconds if the event table is held**, for example by a `pg_dump` that is still running: the step takes the table's lock first and gives up after 30 seconds with a message that says so. Nothing has been changed. Wait for the dump to end and start again.
- **The database needs room** for the moved events and their write-ahead log, and the step is one transaction: a failure leaves M11's layout as it was.
- **A table named like a day** (`events_YYYYMMDD`) that is not a day of the event table, where a day must be made, stops the step with a message that names it.

**What was tried.** An M11 database made by the final M11 on this computer (one hour east of UTC), with its two day partitions of the server's time zone: the upgrade tool's check said *2 day partitions made as a day of this server's time zone … and 0 events outside every day*; without `--backup-done` the upgrade **stopped** before writing anything (*STOP: The new release changes the database's tables (steps 2 (day partitions are UTC days)): back the database up with pg_dump first … then run the upgrade again with --backup-done*); with it the upgrade went through, and the first start of M12 ran the step (2 days brought, 0 events moved, 66 ms), made today and the seven days after it, and read the picture (7 layers, 18 objects). M11 then refused the database with the message above. A second database, with 1 602 events put in by hand across the two midnights (500 before UTC midnight on the 12th, 1 002 on the 13th, and 100 in the default partition, which is the state the fault leaves), was repaired by the first start: **1 100 events moved**, 3 days of UTC, 500, 1 002 and 100 events, the total 1 602 as before. **Not tried:** the fault itself in M11 (it needs a second night), a `pg_dump` (emcc ships none, and the test database's own tools are not for others to run), a start refused for the lock, a failed step, a server west of UTC, and a large history.

## When the database goes away

While emcc runs, a failed write does **not** lose the change. The picture lives in memory, users go on working and the live picture goes on. emcc keeps what it could not write, drops the connection and **tries again after a growing pause, up to 10 seconds**. When the database is back, what waited is written in order. A stop of the server with the database still away loses what had not been written, and the log says how many changes: in a try, a stop with Ctrl+C while two changes waited gave the error *2 changes could not be written to the picture's database … before the stop; they are lost*, and after the start those two layers were not there.

There are three steps, and the Monitor's card **Picture store** shows which one you are in.

| Step | When | What happens | The card says |
|---|---|---|---|
| **Working** | Writes succeed | Nothing waits | *PostgreSQL*, *0 waiting* and when the last write was and how long it took |
| **Degraded** | A write has failed | Users go on working. Every change that is saved waits in memory, and emcc tries again | *Degraded*, the mark *changes wait in memory*, since when the writes fail, how many changes wait, the database's error and the two limits |
| **Unavailable** | More than **100 000** changes wait (`emc2.picture.postgresql.max-backlog`), or writes have failed for **5 minutes** (`emc2.picture.postgresql.max-away`) | emcc **refuses every change that would be saved**, with the code `STORE_UNAVAILABLE` | *Unavailable*, the mark *saved changes refused*, and the same details |

![The card, working](images/admin-monitor-picture-ok.png "The card Picture store while the database is written: PostgreSQL, nothing waiting, and when it was last written.")

![The card, degraded](images/admin-monitor-picture-degraded.png "The card after the database was stopped and one change was saved: Degraded, one change waiting, and why. The mark is wider than the card, as in the Monitor.")

![The card, unavailable](images/admin-monitor-picture-unavailable.png "The same, 40 seconds after the first failed write, which was the limit set for the test: Unavailable.")

The first limit is how many changes may wait in memory, the second how long writes may fail. Whichever is reached first moves emcc to Unavailable. Both are in `emcc.properties` (see [Settings](#settings)); the time takes a unit, for example `90s` or `10m`. The defaults are for a busy installation. **Restart the server** after you have changed them.

**What is refused, and what is not.** While Unavailable, a user who makes, changes or deletes an object or a layer is refused, and so is every change that emcc itself would make and save, such as its own deletes of expired objects. The user sees a message, for example *Could not create layer "Refused 1": the picture cannot be saved now: its database is away; try again later (STORE_UNAVAILABLE)*. A **move that is not saved**, for example the simulated tracks, still goes on: it is not part of the history, so it never counts as waiting. Reading is not affected: the map, the lists and the Monitor work as before. Nothing is lost by the refusal: the change was not made, and the user makes it again when the card is back to *PostgreSQL*.

**When the database is back,** the first write that succeeds writes everything that waited, in order, and ends the refusals. emcc keeps trying every 10 seconds at the most, so that is at most about 10 seconds after the database answers again. The log says *The picture's database is written again after 12 failed tries; 1 changes were waiting* and *The picture's store is written again: saved changes are taken again*.

**In the log** a failed write gives a warning, *The picture's database … could not be written (…); 1 changes wait, trying again*, and then one at each longest pause, about every 10 seconds. The step Unavailable gives an error once: *The picture's store is unavailable: 1 changes wait, the last write failed: …*.

**The files do not do this.** With the files chosen, the card says *Files* with *snapshot and journal in the data folder*, and is never Degraded or Unavailable.

**How it was tried.** In a development release of this version, with the test database reached through a small relay program that could be stopped and started, and `emc2.picture.postgresql.max-away=40s`: a layer was made (the card said *0 waiting*, *last written … in 10 ms*), the relay was stopped, and a layer was made. The card said Degraded, with one change waiting, and the database's error. 40 seconds after the first failed write it said Unavailable, and making another layer was refused with the message above, in the browser's message box at the foot of the window. The relay was started again: about 9 seconds later the card was back at *PostgreSQL*, a layer could be made, and after a restart of the server the layers made while the database was away were there, and the refused one was not. The same was done twice.

*Tried in the final M11 release, with the test database stopped and started by the service's own commands.* A server where **nothing waits to be written does not notice** that the database is away: for 35 seconds after the stop the card still said *PostgreSQL*, and it said Degraded at the first change that was saved. With the time limit set to 60 seconds, the card said Unavailable 63 seconds after the first failed write, and a new layer was refused with the message above. While it was Unavailable the simulation went on: its moves, which are not saved, were still submitted and none was refused. With the backlog limit set to 3, the fourth change that waited gave Unavailable and the next layer was refused; after the database was started again the card was back at *PostgreSQL* in about 7 seconds and nothing waited any more. *Not reached:* the default backlog limit of 100 000, which would need that many changes.

## Problems

| You see | What it is | What to do |
|---|---|---|
| The server does not start; the log says *emc2.picture.postgresql.\*: the schema must be lower-case letters, digits and _, starting with a letter: Bad-Schema* | A value is not valid: here a schema with other characters than lower-case letters, digits and `_`, or one that does not start with a letter. The same holds for a host or a database that is not a plain name | Correct the setting that the message names |
| The server does not start; the log says *The picture's database emcc@127.0.0.1:15999/emcc (schema emcc) cannot be read: Connection to 127.0.0.1:15999 refused. Check that the hostname and port are correct and that the postmaster is accepting TCP/IP connections.* | The host or the port is wrong, the database is stopped, or a firewall is in the way | Try the same login with `psql` from the emcc computer |
| The same, but ending *FATAL: password authentication failed for user "emcc"* | The user or the password is wrong | Correct `emc2.picture.postgresql.user`, or the password in `settings/credentials/postgresql.properties`. Both are read at the start only |
| The server does not start; the log names PostGIS | PostGIS is not in the database's `public` schema (the log's exact words were not seen) | As the superuser, in that database: `CREATE EXTENSION postgis;` |
| The server does not start; the log says a copy differs | The copy in or back was read back and was not equal | Do not go on. Report it with the log. The files, or the database, that you copied from, are as they were |
| The card **Picture store** says *Degraded* | The database cannot be written. The changes that users save wait in memory, and emcc tries again | Look at the error on the card and in the log: the database is stopped or unreachable, the user or the password was changed, or the drive is full. When writes succeed again, what waited is written. See [When the database goes away](#when-the-database-goes-away) |
| The card says *Unavailable*, and users see *the picture cannot be saved now: its database is away; try again later (STORE_UNAVAILABLE)* | The database has been away longer than `emc2.picture.postgresql.max-away` (5 minutes), or more changes wait than `emc2.picture.postgresql.max-backlog` (100 000). emcc refuses every change that would be saved | Get the database back. The refusals end at the first write that succeeds, at most about 10 seconds after. Tell the users that they must make the refused changes again |
| The server does not start; the log says *emc2.history.thinning.bands: the bands' ages and intervals must both rise: …*, or another *emc2.history.thinning.…* | A value of the thinning settings is not valid. The log names the setting and says what is wrong | Correct it in `emcc.properties`: see [Thinning out old history](#thinning-out-old-history) |
| The server does not start; the log says *the picture's tables are of schema version 2, newer than this server's 1; use a newer server* | M11 was started on a database that M12 has brought to version 2 | Use M12, or restore the backup that you made before the upgrade |
| The card says *thinning failed*, with a reason | The night's run failed: the database went away, or the free room or a lock was missing | Read the reason; the next night's run starts again by itself. See [Thinning out old history](#thinning-out-old-history) |
| The picture is not the one in the files after a change to PostgreSQL | The database already held a picture, so the files were not copied, and nothing is said | Look at what the database holds. To start over from the files, use an empty database or schema |

The first three rows were provoked in a release, with the test database. *Not provoked:* the row for PostGIS and the row for a copy that differs. The test database has PostGIS and its user may not remove it, and the copies were equal. Their texts are the server's own description.
