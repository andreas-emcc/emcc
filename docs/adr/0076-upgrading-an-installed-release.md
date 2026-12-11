# ADR-0076: Upgrading an installed release: the new release beside the old one, a tool that checks and copies, and plugin settings carried across

- Status: Proposed (ACA, 2026-12-11), for M12. After the owner's request (2026-12-11) and the answers UQ1 to UQ6 and A1 to A11 (2026-12-11, in the ACA's session; the MCA numbers them). The facts and the answers are in `docs/architecture/upgrade.md`.
- Date: 2026-12-11
- Deciders: Owner (advised by the ACA)
- Extends: ADR-0049 (the declared folders), ADR-0060 (the settings and credentials files), ADR-0063 (the Windows service), ADR-0068 (the database's schema "versioned by ECore's own scripts, applied at start"). Carries out YY C (2026-11-16: upgrading an installed release, moved to M10 and not built).

## Context
An admin who runs M11 must be able to move to M12 without losing the picture, the settings, the credentials, the users' documents or the service, and must be able to go back if M12 fails. Today (`upgrade.md`, Part A):
- **all state is inside the unpacked folder** (`data/`, `settings/` with `credentials/` and the declared folders, `logs/`, added plugins), and the Windows service is registered with absolute paths into it;
- **nothing records which release last ran** on a data folder or a database, and **no format has a step that upgrades it**. Each refuses what is newer;
- **a plugin's stored settings that fail the new manifest are replaced by all its defaults** at start, with only an error logged. Only the values are stored, and the SDK has no hook to change them;
- the shell drops a saved layout that lacks a known pane;
- the manual has no upgrade text, and the one release test copies `data/` only.

## Decision
1. **Beside, not over** (UQ1 A). A new release is unpacked into a new folder next to the old one. Its **upgrade tool** carries the state across. **The old folder is never changed**, so it stays the way back.
2. **The tool** ships in every release from M12, as `upgrade.bat` and `upgrade.sh`, running Java code in the release:
   - **paths:** from the previous release and its point releases only (UQ3 A); M12's from M11 and M11.x. Older installations upgrade one release at a time;
   - **checks before anything is written:** the old release's `version.properties`; the old emcc stopped (from M12, ECore's lock file in `data/`; for M11, the service's state and the port, and on Linux the port only); the new folder freshly unpacked (a shipped demo `data/` is kept aside as `data-shipped/`);
   - **a dry run**, also on its own as `upgrade --check`: the new release's code reads the old picture, the settings (through point 4's hook and the new manifests) and the users' documents. Any refusal, or any plugin whose settings would fall back to defaults, **stops the upgrade before anything is written**;
   - **the copies:** `data/` without `cache/`; `settings/credentials/` with its permissions set again; the declared folders as hard links on the same drive, else copied (ECore never writes there, ADR-0049). A linked file edited in place changes in both folders, so the manual says to replace such a file, never edit it; plugins the admin added, checked against the new SDK's range. `logs/` are not copied;
   - **`settings/emcc.properties`:** the admin's file is kept, and the new template's keys it lacks are added at its end as commented lines with their defaults, in a block marked with the new release's name (ADR-0060 point 2: the file lists every key emcc reads, set ones and commented defaults);
   - **the service** (UQ2 A): run as administrator, the tool stops it, runs the old folder's `service-uninstall.bat` and the new folder's `service-install.bat`, and starts it. It has no procrun logic of its own (ADR-0063). Without administrator rights it prints the exact commands. Linux has no service step until the `systemd` unit exists;
   - **a report** in the new folder's `logs/`.
3. **The release marker and ECore's start-up steps:**
   - ECore writes `data/release.json` (this release, its date, the previous release) when the release differs from the last one that ran;
   - **the database's steps are numbered by `store_state.schema_version`.** Each runs in one transaction, sets the version and is logged, and a step already done is skipped. A table that the older release ignores is added without a new number, so that release can still read the database; a change it cannot read takes the next number;
   - **the database's way back** (UQ5 A): before a numbered step, the tool asks the admin to confirm a backup made with PostgreSQL's own `pg_dump`. emcc ships no PostgreSQL tools. M12 has no numbered step; M13's thinning (ADR-0073) is the first user.
4. **Plugin settings are carried across** (UQ4 B):
   - **the rule** (the plugin design pattern): a release keeps the previous release's stored settings valid. It adds only optional keys with defaults and never tightens a stored shape;
   - **the hook,** in the server SDK 1.14.0 through a PDA CR: ECore keeps each plugin's version beside its stored settings. When the version differs at start, ECore calls the plugin's settings hook with the stored values and the stored version **before** checking them against the manifest, and stores what it returns. A plugin without the hook keeps today's behaviour. The hook is a pure function of the stored values and the stored version: no I/O, no threads, no locks. ECore calls it once, on the plugin's own worker (overview 4.2), and the tool's dry run calls it through the same ECore path. The PDA shapes the hook, its failures and the test kit's support in the CR;
   - **the test:** the template's test loads the previous release's settings; the ITA's upgrade test covers every bundled plugin.
5. **The browser:** the shell's layout reader puts a missing pane in its default place and ignores an unknown one. New browser-kept state (ADR-0072's window positions first) carries a version from the start.
6. **The way back:** stop the new release and start the old folder, or reinstall its service from it. Changes made after the upgrade do not go back, and after a numbered database step the backup is restored first. There is no other downgrade.

## Alternatives considered
- **A state folder apart from the release** (UQ1 B): every release points at one instance folder (`settings/`, `data/`, `logs/`). Cleaner for the long run and for Linux packages, but it changes the folder layout, the service's permissions, the manual, the demo build and the ITA's helpers in M12. It stays possible later: the tool's copy step then becomes a check.
- **Unpacking over the old folder** (UQ1 C): least work, but no way back, files removed from the release linger (an old plugin's jar), and the admin's `emcc.properties` is overwritten.
- **The admin moves the service by hand** (UQ2 B): a simpler tool, but the step most likely to be missed.
- **Every release since M9** (UQ3 C), or M10 too (UQ3 B): more paths to build and test each release.
- **The rule and the dry run without a hook** (UQ4 A): no contract change, but a plugin could never reshape its settings without losing them.
- **The tool runs `pg_dump`** (UQ5 B): depends on the admin's PostgreSQL install and version. **A copy of the schema per release** (UQ5 C): too slow and too big with the event table's history.
- **A migration library** (e.g. Flyway): not chosen in ADR-0068, and not needed for numbered steps in one schema.

## Consequences
- **Easier:** an admin upgrades with one command, sees what would break before anything changes, and keeps the old folder as the way back. Plugins can change their settings' shape across releases.
- **Harder:** every release needs its tool's path from the previous release tested, the hook's call kept by ECore, and the rule kept by every plugin. Data copied rather than moved needs the space twice (the declared folders, the largest, are linked, so a linked file must be replaced, not edited in place, to keep the old folder unchanged).
- **PDA:** the hook in server SDK 1.14.0 through a CR (and the test kit's support); the rule and the test in the design pattern and the template.
- **CDA:** ECore's marker, lock file, numbered database steps and the hook's call; the shell's layout reader; the tool with its dry run.
- **MCA:** `upgrade.bat` and `upgrade.sh` in the release; the previous release's zip kept for the tests.
- **ITA:** an upgrade test from the M11 release with settings, credentials, login, the file store and PostgreSQL; the dry run's stop; the way back. The owner checks the service's move by hand, as it needs administrator rights.
- **SRA:** the tool, which runs as administrator and copies credentials.
- **UDA:** the Administrators Manual's upgrade chapter (open since YY C).
