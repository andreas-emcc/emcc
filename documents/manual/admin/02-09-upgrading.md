# Upgrading to a new release

You upgrade emcc by unpacking the new release **beside** the old one and running a tool that carries your settings, credentials and data across. The old folder is **only read**, so it stays complete: if the new release does not suit you, you start the old one again. This chapter is written for the step from M11 to M12, and holds for each release and the release before it.

- **From the previous release only**, or one of its point releases: M12 upgrades from M11 and M11.x. From an older release, upgrade one release at a time. The tool stops on any other, and says so (see [When the tool stops](#when-the-tool-stops)).
- **Nothing is changed in the old folder.** After a real upgrade, a comparison of every file of the old folder, before and after, found no difference.
- The tool is in the new release: `upgrade.bat` in its top folder (`upgrade.sh` on Linux). It runs with the release's own Java and needs nothing else.

## What is carried across

| In the old folder | What the tool does |
|---|---|
| `data/` | Copied, without `cache/` (it is made again) and without `emcc.lock`. It holds the picture when it is kept in files, the settings that were made in the Settings workspace (`ecore-config.json`), and the documents of the plugins and of each user |
| `settings/credentials/` | Copied, with the **permissions** of the old folder and of each file set again on the new ones |
| `settings/emcc.properties` | Kept **as you wrote it**. A setting that the new release reads and your file does not name is added at the end, commented out (see [The settings file](#the-settings-file)) |
| `settings/terrain/`, `imagery/`, `models/` | **Linked** when both folders are on the same drive, otherwise copied. emcc never writes there. A file that the new release has itself (the `readme.txt`) stays as it is. A linked file is **in both folders**: to change one, replace the file, never edit it in place, or you change the old folder too |
| `plugins/` | The plugins that you added there and that the new release does not carry, each checked against the new release's SDK |
| `application-local.properties` | Copied, if there is one (it is deprecated: see [Moving from application-local.properties](03-03-moving-settings.md)) |
| `logs/` | **Not** copied |
| The picture in **PostgreSQL** | **Not touched.** The tool only reads the database, in a read-only transaction. But the **new release's first start changes the tables** of an M11 database (the days of its history, schema step 2), so the upgrade asks for a backup first: see [With the picture in PostgreSQL](#with-the-picture-in-postgresql) |

If the new folder already holds a `data/` (the release with demonstration data does), the tool keeps it aside as `data-shipped/` and puts yours in its place.

## Before you start

1. **Make a backup.** The tool does not change the old folder, but a backup is a backup: copy the old folder, or at least its `settings/` and `data/`. See [What to back up](03-00-settings-files.md#what-to-back-up).
2. **With the picture in PostgreSQL, back up the database** with PostgreSQL's own `pg_dump`, for example `pg_dump --format=custom --file=emcc.dump --host=<host> --port=<port> --username=<user> <database>`. emcc ships no PostgreSQL tools. **From M11 the tool insists on it**: see [With the picture in PostgreSQL](#with-the-picture-in-postgresql).
3. **Unpack the new release into a new folder next to the old one**, in a short path as for a first installation (see [The folders of a release](02-01-folders.md)). Do not start it. Use a freshly unpacked folder, and run the tool once.
4. **Check.** Open a command window in the new folder and run:

```
upgrade.bat --check C:\emcc\M11
```

`--check` writes nothing but its report, and the old emcc **may still run** while you check. It reads the old folder with the new release's own code, as the new release would at its start, and lists what would stop the upgrade:

```
emcc upgrade check, 2026-12-12T19:59:54
  from C:\emcc\M11
  to   C:\emcc\M12
Releases: M11 to M12.

The dry run, with M12's code:
  The picture (files): 8 layers, 19 objects. OK.
  ECore's configuration (ecore-config.json): OK.
  Plugins: 22 of 22 OK.
  The users' documents: 0 of 0 users. OK.

The check found nothing that stops the upgrade. Nothing was written.
The report: C:\emcc\M12\logs\upgrade-20261212-195955.log
```

If the old emcc runs, the check adds the line *Note: the old emcc runs, so the check read its data while it changed.*, and the figures are those of that moment.

The check reads: the picture (the files, or the database in a read-only transaction), `ecore-config.json`, every plugin of the new release and each one you added, with the same test of its **settings** that the start makes, the users' documents, and that this account can read every file in `settings/credentials/`. **Any finding stops the upgrade before anything is written.** A finding is also reported when you run the real upgrade, so the check is for looking first.

## The upgrade

1. **Stop the old emcc.** In a window: Ctrl+C in it, and wait for the line `ECore stopped` in its log. As a Windows service, see [The service](#the-service).
2. In the new folder, run:

```
upgrade.bat C:\emcc\M11
```

It does the same checks as `--check` and then the copies:

```
The copies:
  data/: 6 copied (not cache/, which is made again).
  settings/credentials/: 7 copied, with the old folder's permissions.
  settings/terrain/: 0 copied, 1 kept as the new release has them.
  settings/imagery/: 0 copied, 1 kept as the new release has them.
  settings/models/: 0 copied, 1 linked, 1 kept as the new release has them. A linked file is in both folders: replace it, never edit it in place, so the old folder stays unchanged.
  settings/emcc.properties: the old folder's, unchanged.

Done. There is no service emcc: start the new release with start.bat in C:\emcc\M12.
```

3. **Start the new release** in its own folder, as you started the old one (see [Starting the server](02-02-starting.md)). In the log, the first start on the copied data says so: *emcc M12 starts on this data folder for the first time (release.json)*. The users need only **reload the page** in the ordinary way.
4. **Open the Monitor** and look at the plugins, the certificates and the links, as after an installation (see [Reading the Monitor](06-01-reading.md)).

**The old emcc must not run, and the tool does not always see that it does.** It knows an old emcc by the lock file `data/emcc.lock`, which releases from M12 on write, and, for M11, by the **port in `settings/emcc.properties`**. An M11 that was started with a port on the command line (`start.bat 9090`, `start.bat -standalone 9090`) is **not seen**: in the test, the upgrade went on and copied the data of an M11 that was running (`start.bat -standalone 18110`), so stop the old emcc yourself first. With the port in the settings, the tool stopped with *The old emcc runs: stop it (Ctrl+C in its window), then run the upgrade again.* and wrote nothing.

If a run was cut short, unpack the zip again into an empty folder and start over. A second run into a folder that an earlier run had filled did not stop: the tool took the earlier `data/` for the release's own, kept it aside as `data-shipped/`, and copied again.

### The report

The tool prints its report and keeps it in the new folder, as `logs/upgrade-<date>-<time>.log` (for example `upgrade-20261212-200240.log`). A check, a real upgrade and a run that stopped each write one, so a refused run leaves its reason there. Keep the report with your notes of the upgrade.

The **exit code** is 0 when the upgrade is done, or the check found nothing; 1 when a finding or a refusal stopped it (and nothing was written), or the service step failed after the copies; 2 for a wrong command line (the tool then prints its usage).

## With the picture in PostgreSQL

M12's first start **changes the tables of an M11 database**: it brings the days of the event table to UTC days (schema step 2, see [From M11: the days of the history](02-07-postgresql.md#from-m11-the-days-of-the-history)). The upgrade tool therefore does not go on until you have made a backup with `pg_dump` and say so:

1. **Make the backup** with `pg_dump`, as in [Before you start](#before-you-start). The tool cannot do it for you.
2. **Run the check**, `upgrade.bat --check <old folder>`. With the picture in PostgreSQL it reports how many of the event table's day partitions are days of the server's time zone and how many events are outside every day, says that the new release's first start repairs them, and says that **the upgrade asks for a backup**. It changes nothing in the database, and runs while the old emcc runs.
3. **Run the upgrade** with `--backup-done`: `upgrade.bat --backup-done <old folder>`. Without it the tool **stops** before it writes anything, with the finding *STOP: The new release changes the database's tables (steps 2 (day partitions are UTC days)): back the database up with pg_dump first … then run the upgrade again with --backup-done*, and exit code 1. With it the report says *The database's backup with pg_dump is confirmed*. The option is only your word: the tool does not look for the dump.
4. **Start the new release.** Its **first start** runs the step, and **may take long for a large history**: it reads each repaired day once. The log says *Schema step 2 … starts … the start goes on when it is done*, and then what it did. **A `pg_dump` that is still running when M12 starts holds the event table: the start is then refused after 30 seconds** with a message that says so, and nothing is changed. Wait for the dump to end and start again.
5. **After it, M11 refuses the database**: *the picture's tables are of schema version 2, newer than this server's 1; use a newer server*. **The way back is the backup**, restored into the database. Starting the old emcc is not a way back for a database that M12 has started on.

**Thinning is off after the upgrade.** The tool adds `emc2.history.thinning.enabled=false` to your `emcc.properties`, as a line that is not commented out, with a note above it: thinning removes old moves for good, and M11 did not. Turn it on when you have a backup: see [Thinning out old history](02-07-postgresql.md#thinning-out-old-history).

**What was tried:** a PostgreSQL 17.12 with an M11 database made by the final M11 (two day partitions of a server one hour east of UTC, 7 layers and 18 objects): the check with the old emcc running and stopped; the upgrade without `--backup-done` (stopped, nothing written, exit 1); the upgrade with it (done, exit 0); the new release's first start (step 2 in 66 ms, the picture read, thinning off with the line in `emcc.properties`); and the final M11 started on that database (refused, with the message above). **Not tried:** a `pg_dump` running when M12 starts, and a large history.

## The settings file

`settings/emcc.properties` is **kept as you wrote it**, byte for byte. When the new release reads a setting that your file does not name, neither set nor commented, the tool adds it **at the end**, under its own comment and with its default, **commented out**, in a block that names the new release:

```
# ---------------------------------------------------------------------------------------------------------------------
# Added by the upgrade to M12 (2026-12-12): the settings M12 reads that this file did not name,
# with their defaults and comments from M12's own settings/emcc.properties. Each is commented out, so nothing
# changed: remove the # in front of one and change its value to set it.
# ---------------------------------------------------------------------------------------------------------------------

# The Monitor's allocation line: false switches off the sampling of emcc's own share (the total stays).
# emc2.monitor.allocation=true
```

So an upgrade never changes how emcc behaves through a setting. Read the block after each upgrade: it is the list of what is new. A setting that the new release's template sets (for example the rights of a new plugin) is added commented too, and the report names it. A setting that you removed from the old file is not restored by anything else: that is what the block is for.

**`emc2.data.directory`.** The tool carries only the folder's own `data/`. When this setting names another folder, the tool stops and says so: move the data folder into the emcc folder and remove the setting, or carry it across by hand.

### The plugins' settings

The settings that the plugins keep in `data/ecore-config.json` (for example MAVLink's links) are tested against the new release's plugins, in the check and again at the start. A plugin whose stored settings do not fit its new description **falls back to its defaults at the start** and logs an error; the stored values stay in the file. The tool therefore treats such a plugin as a **finding** and stops, naming the plugin, the place in its settings and what is wrong:

```
  STOP: The settings of plugin mavlink would fall back to its defaults: /links/0/vehicles/0/kind: does not have a value in the enumeration ["multirotor", "fixed-wing"]. Mend them in the old release's Settings, or note them and set them again after the upgrade.
  Plugins: 21 of 22 OK.
```

Mend the setting in the old release (it must run for that), or write the values down and set them again in the new one after the upgrade.

#### A plugin that carries its settings across itself

A plugin whose maker has changed the shape of its settings between two releases can bring the stored values across itself: its Java part has a **settings hook**, a function that gets the stored values and the version of the plugin that stored them, and gives the values for the new release. From M12 emcc keeps, with each plugin's stored settings in `ecore-config.json`, the version of the plugin that stored them. For settings stored before M12 there is no version, and the hook is told so.

**No plugin of the M12 release has a hook.** The 22 plugins of the release keep their settings valid by only adding settings that have a default, so for them the text above is all there is. A hook is for a plugin from others: its documentation says if it has one, see [Plugins from others](02-06-plugins.md).

- **When it is called.** At the start of the server, before the plugin starts, if the plugin has stored settings and the version that stored them is not the plugin's own version now (or is missing). It has **5 seconds**. A plugin that has no hook only gets its version stored.
- **In the check.** `upgrade.bat --check` calls the hook of the new release's plugin as the start would, on a thread of its own, and writes nothing. A hook that works is a line in the report: *Plugin x: its settings hook brings its settings from 1.0.0 to 2.0.0 at the first start* (*from the earlier release* when no version was stored). A hook that does not work stops the upgrade, with a finding that names the plugin and why: *The settings hook of plugin x failed: it threw …* (or *it returned null*, *it ran past its 5.0 s budget*, *its result does not match the settings schema: …*). *The new release would start it with its stored (or default) settings; ask its maker for a release whose hook works, or note its settings and set them again after the upgrade.* The settings that the hook brings across are checked against the new schema, and the finding *would fall back to its defaults*, above, applies to what comes out.
- **At the start.** When the hook works, the log says *settings of x upgraded from 1.0.0 to 2.0.0* and the new values are stored with the new version. When it does not, the log has an error, *settings hook of x failed: …*, and the plugin starts with its **stored** settings if they fit its new description, and with its **defaults** if not. Its state in the Monitor is **DEGRADED**, and the detail says *settings hook failed: …; started with its stored settings* (or *default*), until an administrator saves the plugin's settings in Settings. The stored values and their old version stay in the file, so the hook is called again at the next start, and a later release of the plugin that works can bring the settings across.
- **A hook that never returns** holds the plugin's start past its budget, and the start of **that plugin** fails: its state is FAILED with the reason, and the other plugins start as usual. It does not stop the server.

**What was seen.** The hook was tried in a real upgrade from the M11 release, on 19 December 2026. The test plugin is only a hook, and it was installed twice. What each copy had stored decided whether its hook worked, threw or gave values that the settings description refuses.

- **In the check,** a hook that threw stopped the upgrade (exit code 1) with the finding *The settings hook of plugin x failed: it threw …*. So did a hook whose values the settings description refuses: *its result does not match the settings schema: …*. Only the report was written. The report named the plugin whose hook worked.
- **At the first start** the log said *settings of x upgraded from an earlier release to 1.0.0*, the values were the hook's, the version was stored, and the plugin was OK.
- **At the next start** the plugin whose hook threw was **DEGRADED**, with *settings hook failed: it threw …; started with its stored settings*. Its stored values stayed in the file, with no version, and the other plugin's hook was not called again. An administrator's save of its settings in Settings made it OK and stored the version.
- **At a third start,** with the other plugin at version 1.1.0, its hook was called once more (*upgraded from 1.0.0 to 1.1.0*), and the saved plugin's settings were not touched.

*Not tried by anyone: a hook that runs past its budget or returns nothing (only the plugin's own unit tests), the fall back to the defaults after a hook that failed (the stored values were valid in the test), a hook that never returns, and the hook of a real plugin, since none of the 22 has one. Linux was not tried.*

## The service

*Not tried: the move of a Windows service needs administrator rights, which the computer of this chapter's test did not give; the text is from the tool's own messages and from the install and uninstall scripts of [The Windows service](02-03-service.md).*

- **Run the upgrade as administrator** (right-click a command window, Run as administrator) when emcc runs as a service from the old folder. The tool then stops the service, does the copies, runs the **old** folder's `service-uninstall.bat`, then the **new** folder's `service-install.bat`, which starts the service. It has no service code of its own: the two scripts do the work, as when you run them by hand. If the dry run finds something, it starts the old service again.
- **Without administrator rights**, with the service running from the old folder, the upgrade stops: *The old folder runs as the service emcc: run the upgrade as administrator, so it can move the service, or stop the service first (sc stop emcc).* After you stop the service yourself, the tool does the copies and prints the two commands for you to run as administrator: the old folder's `service-uninstall.bat` and the new folder's `service-install.bat`.
- A service `emcc` that runs **another folder** is left as it is. The tool says so, and you start the new release with `start.bat`.
- **Credentials** that this account cannot read stop the check with *cannot be read by this account: run the upgrade as administrator*: the service's account and the administrators are the ones the folder is limited to.
- On **Linux** emcc has no service yet: the tool only copies.

## Going back

The old folder is whole. To go back:

1. **Stop the new release**, in its window with Ctrl+C. As a service: run the new folder's `service-uninstall.bat` and then the old folder's `service-install.bat`, as administrator (the tool's own advice when the new service does not install; not tried).
2. **Start the old folder** as before.

What was tried: after the new release had run and a layer had been added in it, the old folder started with its own picture, 8 layers and 19 objects, and not the new layer. **What was made after the upgrade does not go back.** The new release's own folder keeps it.

**With the picture in PostgreSQL**, both folders use the same database, and **M12 has changed it** (schema version 2) at its first start. **The old release cannot use it any more**: it refuses it. The way back is the backup that you made before the upgrade, restored into the database; the changes made in M12 are not in it. Never start both releases on the same database at the same time: they would write into the same picture.

## When the tool stops

Each of these wrote nothing except the report.

| The tool says | Because | Do |
|---|---|---|
| `STOP: The old emcc runs: stop it (Ctrl+C in its window), then run the upgrade again.` | The old emcc runs (its lock file, or its port in the settings) | Stop it |
| `STOP: M12 upgrades from M11 and its point releases only, not from M10: upgrade one release at a time.` | The old folder holds another release, or the same one | Upgrade through the releases between, one step at a time |
| `STOP: There is no folder C:\...` | The old folder's path is wrong | Give the old emcc folder, the one with `version.properties` |
| `STOP: The settings of plugin ... would fall back to its defaults: ...` | A plugin's stored settings do not fit the new release | See [The plugins' settings](#the-plugins-settings) |
| `STOP: The new release changes the database's tables (steps 2 (day partitions are UTC days)): back the database up with pg_dump first …` | The picture is in an M11 PostgreSQL database, and you have not said that the backup is made | Make it, and run again with `--backup-done`: see [With the picture in PostgreSQL](#with-the-picture-in-postgresql) |
| `Usage: upgrade [--check] [--backup-done] <old emcc folder>` (exit code 2) | No folder, or more than one | Give one folder |
| `emc2.data.directory names ...` | The data folder is not the old folder's own `data/` | Move it into the emcc folder, or carry it across by hand |
| `The old folder runs as the service emcc: ...` | See [The service](#the-service) | Run as administrator, or stop the service |
| `... cannot be read by this account: run the upgrade as administrator.` | A credentials file that this account may not read | Run as administrator |

The first six rows were provoked and are the tool's own words. The last three were not provoked: they are from the tool's code.

## What was tried, and what was not

The upgrade was tried from the final M11 release to a development build of M12, on Windows 11, with no administrator rights, in no-login mode:

- the check with the old emcc running and stopped, the upgrade, the start of the new release with the carried picture (8 layers, 19 objects), a link in MAVLink's settings and a key credential, a model file in `settings/models/` (linked), and the old folder compared file by file before and after (no difference);
- the picture in PostgreSQL (PostgreSQL 17.12 with PostGIS, in a schema of its own): the check with the old emcc running and stopped, the upgrade, the start of the new release on the same database, and the old release started on it again;
- the way back to the old folder, with a layer added in the new release;
- an old emcc started with a port on the command line: not seen, the upgrade went on;
- the stops in the table above, except the last three; a `settings/emcc.properties` with one setting removed by hand, since M12's template names no setting that M11's does not;
- **not tried:** the Windows service, in any form; Linux and `upgrade.sh`; a plugin that you added to `plugins/`; a `pg_dump` that is still running when M12 starts; a database on another computer; two folders on different drives (the copy instead of the link); the users' documents (the test had none).
