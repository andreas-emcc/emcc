# The picture in PostgreSQL

By default emcc keeps the live picture, the layers and the objects in them, in two files in the `data` folder, `snapshot.json` and `journal.jsonl`. That needs nothing from you and nothing else on the computer. If your organisation wants the picture in a database, emcc can keep it in **PostgreSQL with PostGIS** instead. This chapter says what you need, how to set it up, what happens at the first start, what to back up and how to go back to files. The release's own `readme.md`, at the top of the folder, has the same in a short form, in its part *The picture in PostgreSQL (optional)*, and points here.

**emcc runs without a database, and does so by default.** Nothing else in emcc needs one. With the files chosen, emcc does not even load the database driver.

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
2. makes its schema and its tables, if they are not there. **PostGIS must already be in the database.** The log says: *Made the picture's tables in emcc@127.0.0.1:15434/emcc (schema emcc), schema version 1*;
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
| `events` | The history: one row for each saved change, partitioned by day (`events_YYYYMMDD`, made when needed) |
| `store_state` | One row: the version of the schema, of the data model and the last sequence number. A database written by a **newer** schema or data model than the server's is refused |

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

Every saved change adds a row, whole, with its indexes: about **1 200 bytes** each. At the heaviest load emcc was measured with, **1 000 saved changes a second** all day, that is about 100 GB a day. A real installation is far below that, because most moves of simulated tracks are not saved. The history is **kept with no limit**: no function thins it out in this release.

So **you keep the database's drive from filling**. Check its free space, and know how fast it falls: the history only grows in this release, and a full drive stops the database. A later release is planned to thin the old rows out. Plan the drive for the history before you choose PostgreSQL for a busy installation.

A database that you set up for a large load wants more than PostgreSQL's defaults, for example a larger `shared_buffers` and a larger `max_wal_size`. They are yours to set.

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

*Tried in the final release, with the test database stopped and started by the service's own commands.* A server where **nothing waits to be written does not notice** that the database is away: for 35 seconds after the stop the card still said *PostgreSQL*, and it said Degraded at the first change that was saved. With the time limit set to 60 seconds, the card said Unavailable 63 seconds after the first failed write, and a new layer was refused with the message above. While it was Unavailable the simulation went on: its moves, which are not saved, were still submitted and none was refused. With the backlog limit set to 3, the fourth change that waited gave Unavailable and the next layer was refused; after the database was started again the card was back at *PostgreSQL* in about 7 seconds and nothing waited any more. *Not reached:* the default backlog limit of 100 000, which would need that many changes.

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
| The picture is not the one in the files after a change to PostgreSQL | The database already held a picture, so the files were not copied, and nothing is said | Look at what the database holds. To start over from the files, use an empty database or schema |

The first three rows were provoked in a release, with the test database. *Not provoked:* the row for PostGIS and the row for a copy that differs. The test database has PostGIS and its user may not remove it, and the copies were equal. Their texts are the server's own description.
