# Upgrading an installed release: from M11 to M12, and from each release to the next

- **Status:** decided by the owner's answers in the ACA's session (2026-12-11; asked as UQ1 to UQ6 and the assumptions A1 to A11; the MCA numbered them ASW to ATB and ATC). The ADR is ADR-0076, accepted (owner, ATE A, 2026-12-11). The tasks are point 12 of `m12-plan.md`.
- **Why now:** the owner (2026-12-11): "in M12 we need a reliable way to upgrade emcc from M11". Upgrading was moved to M10 in M9 (YY C), and no part of it was built: the Administrators Manual still says it "comes in a later release of this book".
- **Read from:** the `integration/sdk-v1.13` line (M11), by the ACA, 2026-12-11. Paths below are on that line.

## Part A: what an installed emcc keeps today

1. **Everything is inside the unpacked folder** (the "emcc folder"). The start scripts change to it, and `%emcc%/` resolves to it. The manual says emcc "writes nothing outside its own folder, except for the Windows service":
   - `data/`: the picture (file store: `snapshot.json`, `journal.jsonl`), `ecore-config.json` (plugin settings, data types' behaviour, the default look, display defaults, labeling, compute threads), plugin documents `documents/p-<id>/`, plugin caches `cache/p-<id>/`, users' documents `user-documents/u-<hash>/`;
   - `settings/`: `emcc.properties`, `credentials/` (one file per credential, TLS stores beside them, narrowed permissions), and the declared folders `terrain/`, `imagery/`, `models/` (ADR-0049; ECore never writes there);
   - `logs/`, and plugins an admin added to `plugins/`.

   With PostgreSQL (ADR-0068) only the picture is in the database (`store_state`, `layers`, `objects`, `events`); everything else stays in `data/`.
2. **The Windows service is tied to the folder.** `service-install.bat` registers procrun with absolute paths into it (`runtime/`, `app/`, `logs/`) and sets the folder's permissions; it refuses when a service `emcc` already exists. `service-uninstall.bat` keeps `data/`, `logs/` and `settings/`. Linux has `start.sh` only.
3. **No release marker.** `version.properties` names the release, and ECore logs it, but nothing records which release last ran on a data folder or a database.
4. **Version checks per format, none that upgrades:**

   | State | Marker | Older | Newer |
   |---|---|---|---|
   | File store | `emc2-picture/1`, `dataModel` | minor: read as is; major 0.1.0: migrated once, with a copy kept | major: refused; minor: read, but a new field fails the strict check |
   | PostgreSQL | `store_state.schema_version` 1, `data_model` (written once) | no step exists | refused |
   | `ecore-config.json` | `emc2-config/1` | – | refused; unknown members dropped at the next save |
   | Settings export | `emcc-settings/1` | read | refused |
   | `models.json`, setups, bookmarks, `map-view-2d`'s share, scenarios | their own numbers | read | refused or ignored |
5. **Plugin settings fall back silently.** At start ECore checks each plugin's stored values against the new manifest. On a mismatch the plugin gets **all** its defaults; only an error is logged, and the values stay in the file. A new required key, or a tightened nested object, would wipe for example a link list. Only the values are stored, not the plugin's version, and the SDK has no hook to change them.
6. **The shell's layout reader is brittle.** A saved layout that lacks a known pane, or names an unknown one, is dropped for the default layout.
7. **The one test** ("the upgrade from M10", `web-loading.spec.ts`) copies `data/` only and checks the browser's caching (AKH A). It carries no settings, credentials, login, PostgreSQL or service.

## Part B: the design (ASW to ATB; ATC, the assumptions A1 to A11)

1. **Beside, not over (ASW A).** The admin unpacks the new release into a new folder next to the old one and runs its upgrade tool against the old folder. **The old folder is never changed:** it stays a complete way back.
2. **The tool** (`upgrade.bat <old folder>`, `upgrade.sh <old folder>`; Java in the release, so the same on both platforms):
   1. **Checks:**
      - the old folder holds an emcc release whose `version.properties` the tool supports: **the previous release and its point releases only** (ASY A). From M12: M11 and M11.x. Older releases go one release at a time;
      - the old emcc is stopped: from M12 on by ECore's lock file in `data/` (A5); for M11, the service's state and the old port (on Linux, the old port only);
      - the new folder is freshly unpacked (no `data/release.json`). A demo `data/` shipped in the zip is kept aside as `data-shipped/` (A7).
   2. **The dry run** (also `upgrade --check` on its own, A6): with the new release's code, read the old picture (file store, or the database read only), `ecore-config.json` through each plugin's settings hook and the new manifests, and the users' documents. It lists every plugin whose settings would fall back to defaults, and every refusal. **Any finding stops the upgrade before anything is written.**
   3. **PostgreSQL** (ATA A): when the new release has schema steps for the old database, the tool asks the admin to confirm a backup taken with PostgreSQL's own `pg_dump`, and the manual says how. emcc ships no PostgreSQL tools. **M12 has one schema step, step 2** (owner AVJ, 2026-12-13; ADR-0076 point 3): it repairs M11's day partitions, made as days of the server's time zone, into UTC days, every old day's events to their UTC day (AVK). So the upgrade from M11 with PostgreSQL asks for the backup, M11 refuses the database afterwards, and the way back for the database is that backup. The first start of a large M11 history can take long (AVL). Thinning's table takes no number (ADR-0073 point 9).
   4. **Copies:**
      - `data/`, without `cache/` (A1: caches rebuild);
      - `settings/credentials/`, with the permissions set again as `service-install.bat` sets them;
      - `settings/terrain/`, `imagery/` and `models/` as hard links when on the same drive (emcc never writes there), else copied (A2). A linked file edited in place changes in both folders, so the manual says to replace such a file, never edit it, to keep the old folder unchanged;
      - plugins in the old `plugins/` that the new release does not ship, each checked against the new SDK's range;
      - not `logs/` (A8).
   5. **`settings/emcc.properties`:** the admin's file is kept. Keys the new template has and the old file lacks are added at its end as commented lines with their defaults, in a block marked with the new release's name (A3). From M11, `emc2.history.thinning.enabled` is added set to `false`, so that thinning waits for the admin's backup (owner, 2026-12-12, in the ACA's session; ADR-0073 point 8).
   6. **The service** (ASX A): run as administrator, the tool stops the old service, runs the old folder's `service-uninstall.bat` and the new folder's `service-install.bat` (no procrun logic of its own), and starts the service. Without administrator rights it stops after the copy and prints the exact commands. On Linux there is no service step until the `systemd` unit exists (A11).
   7. **A report** in the new `logs/`: what was copied, linked, added and moved, and the dry run's result.
3. **The release marker and the start-up steps** (ECore):
   - ECore writes `data/release.json` (the release, its date and the previous release) at each start whose release differs (A4);
   - **the database's steps go by `store_state.schema_version`.** Each step is numbered, runs in one transaction, sets the version, and is logged; a step that is already done is skipped. A table that an older release ignores is added without a new number, so the older release can still read the database; a change it cannot read takes the next number (ADR-0068 point 4 already says "versioned by ECore's own scripts, applied at start");
   - the file store and `ecore-config.json` keep their formats in M12.
4. **Plugin settings across releases** (ASZ B):
   - **the rule** (PDA, the plugin design pattern and the template): a release keeps the previous release's stored settings valid. It adds only optional keys with defaults, and never tightens a stored shape. A plugin that must change a shape uses the hook;
   - **the hook** (server SDK 1.14.0, through a PDA CR): ECore stores each plugin's version beside its settings in `ecore-config.json`. When it differs at start, ECore gives the plugin's stored values and the stored version to the plugin's settings hook **before** checking them against the manifest, and stores what it returns. The hook is a pure function of the stored values and the stored version: no I/O, no threads, no locks. ECore calls it once, before the plugin's `init`, on the plugin host's thread that calls `init`, within `init`'s 5 s budget (ADR-0076 point 4, amended: CR-0069, QH2 A, AVG A), and the tool's dry run calls it through the same ECore path. The PDA shapes the hook in the CR (A9);
   - **the test:** the template carries a test that loads the previous release's settings; the ITA's upgrade test covers every bundled plugin at once.
5. **The browser:** the shell's layout reader puts a missing pane in its default place and ignores an unknown one; ADR-0072's window positions carry a version from the start. Caching is already right (AKH A).
6. **The way back** (A10): stop the new release, and start the old folder again (or reinstall its service from it). Changes made after the upgrade do not go back. With PostgreSQL after a schema step: restore the backup first. No other downgrade.

## Part C: what it costs

The tasks are in `m12-plan.md` point 12: about 11 days of work, 5.25 of them the CDA's.
- **The CDA's lane** stays M12's longest. ECore's half (the marker, the lock, the start-up steps, the layout reader) has no contract change, so it fills the CDA's first 1.5 days while the PDA writes D1's CR.
- **M12's build** then ends at about 16 days plus the CRs' approvals (12.25 before), **its tests** at about 17.25 (14.5 before). The owner accepted a longer M12 (ATB A).

## Part D: the answers

| Answer (in the ACA's session) | Question | Chosen |
|---|---|---|
| ASW A (asked as UQ1) | The upgrade's shape | A new folder beside the old one, and a copy tool; the old folder is the way back |
| ASX A (asked as UQ2) | The Windows service | The tool moves it when run as administrator, through the two folders' own scripts |
| ASY A (asked as UQ3) | The paths | The previous release and its point releases only |
| ASZ B (asked as UQ4) | Plugin settings | The rule, the test, the dry run, **and** a settings hook in the server SDK 1.14.0 through a PDA CR |
| ATA A (asked as UQ5) | PostgreSQL's way back | The admin's `pg_dump`; the tool asks; each schema step in one transaction |
| ATB A (asked as UQ6) | M12's length | Accept the longer M12; nothing moves out |
| ATC (asked as A1 to A11) | The assumptions in Part B | Accepted as written |
