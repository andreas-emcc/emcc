# M12 plan: terrain heights from a WMS, server services between plugins, 3D objects on the terrain, the FMV video wall, layer files, and a coordinates field in plugin settings, upgrading from M11, Linux, a vehicle's video link, and thinning out old history

- **Status:**
  - **The first part** (points 1 to 6): approved and merged (owner ASB A, 2026-12-10). ADR-0070 and ADR-0071 are accepted.
  - **The second part** (points 7 to 11): approved and merged (owner AST A, 2026-12-10). ADR-0072 to ADR-0075 are accepted.
  - **Linux** (point 13): back on M12 (owner, 2026-12-12, in the MCA's session; the board's item "Linux (L1), back on M12"). ANS A had moved it to M12 at M11's planning, but this plan lacked it. Decided by the owner's answers of 2026-12-12 in the ACA's session, asked as NQ1 to NQ4 and the assumptions N1 to N6: ATS A, ATT D, ATU D, ATV B and ATW (numbered by the MCA). The encoder needed **CR-0066**, approved (ATY A). Merged (ATX A). The lanes below include it (ACA, 2026-12-12).
  - **A vehicle's video link** (point 14; owner AUH A, 2026-12-12, through the MCA) **and the wall's cap** (point 7; owner AUI B, after PCA-fmv's F4; the default 4 and the top 5 by the owner's answer the same day, in the ACA's session). ADR-0058 point 2 and ADR-0072 point 7 are amended in place. The lanes include the link (ACA, 2026-12-12).
  - **Thinning back in M12** (owner AUR C, 2026-12-12, through the MCA; ASV B had moved it to M13 on 2026-12-10): point 8 and its tasks C2, T2 and U3 are M12's again. C2 is built by **a second session of the CDA, `CDA-history`** (`CLAUDE.md` section 6), from when the main session's C1 is in `integration/sdk-v1.14`. The lanes include it (ACA, 2026-12-12).
  - **The upgrade** (point 12): asked by the owner on 2026-12-11 and decided by the answers ASW to ATB and ATC the same day, in the ACA's session (asked as UQ1 to UQ6 and A1 to A11). Approved and merged (owner ATE A, 2026-12-11); ADR-0076 is accepted. The lanes are recomputed with it (ACA, 2026-12-11).
- **The board's items** (`docs/status.md`, "Milestone M12 – planned"):
  - **The first part:**
    - "Terrain heights from a WMS as BIL32" (owner, 2026-12-09; ARO A, ARP A);
    - "3D objects placed and turned on the terrain" (owner, 2026-12-09; PCA-fmv).
  - **The second part:**
    - "FMV video wall" (owner, 2026-12-02);
    - "Thinning out old history" (owner ANE, 2026-12-06), moved to M13 (ASV B), **back in M12** (AUR C);
    - "Layer export and import" (owner, 2026-12-08; AQR A, AQS A, AQT C, AQU A);
    - "A coordinates field in plugin settings" (owner ASE C, 2026-12-10).
  - **The third part:** "Upgrading an installed release from M11" (owner, 2026-12-11; ASW to ATB, ATC).
  - **Added on 2026-12-12:** "Linux (L1), back on M12"; a vehicle's video link (AUH A); the wall's cap (AUI B).
- **The owner's answers:**
  - **2026-12-10, first part:** ARQ A, ARR B, ARS A, ARU A, ARV and ARW A, and the ESA's test layer ARX A to ARZ A. Two differ from the recommendation:
    - **ARR B:** a general server service between plugins, ADR-0071, not a typed height service;
    - **ARV:** the CRSs are a list of EPSG codes in `terrain`'s settings.
  - **2026-12-10, second part, in the ACA's session:** ASF to ASI, ASJ to ASL, ASM to ASQ, ASR and ASS, all A, numbered by the MCA (asked as VQ1 to VQ4, HQ1 to HQ3, LQ1 to LQ5, PQ1 and PQ2). Then ASU A: `terrain`'s height endpoint needs a login only, as the ACA proposed; and ASV B: thinning moves to M13 (reversed by AUR C, 2026-12-12). Two A answers carry the owner's notes:
    - **ASI:** the wall's grid layout is the user's choice, e.g. 3 × 2 or 2 × 3, and the limit caps only the count;
    - **ASJ:** the number of bands and each band's interval are configurable, e.g. "1 year or older: one move an hour".
- **The papers and the ADRs:**
  - the first part: `wms-heights.md`, with ADR-0070 and ADR-0071 (both accepted);
  - the second part: `m12-wall-history-layers.md`, with ADR-0072 (the plugin windows and the wall), ADR-0073 (thinning), ADR-0074 (layer files) and ADR-0075 (the position field), all accepted (owner AST A, 2026-12-10). ADR-0073 was for M13 (ASV B) and is M12's again (AUR C);
  - the third part: `upgrade.md`, with ADR-0076 (upgrading an installed release), accepted (owner ATE A, 2026-12-11).
- **Not planned:** search in the manuals (AOM A, an idea). It would change the website's rule of no scripts, and it waits until the owner asks for it.
- **The contracts:** **SDK and data model 1.14.0** (opened by CR-0065 part 2, the schema's defaults for absent settings). **Three CRs of the PDA's go into it:**
  - **D1's:** server services between plugins (point 3, ADR-0071). The manifest schema gains `serverServices`;
  - **D4's, a second CR:**
    - the web SDK's window API (point 7, ADR-0072);
    - the data model's `layer-file.schema.json` (point 9, ADR-0074);
    - the web SDK's two calls that open the shell's layer dialogs;
    - the settings form's `position` kind and the service key `emc2.heights` (point 11, ADR-0075);
  - **D9's, a third CR:** the server SDK's settings hook, with the plugin's version kept beside its settings and the test kit's support (point 12, ADR-0076).

  They are separate so that the WMS heights do not wait for the second, and the second, which the PDA may already be writing, does not wait for the third. No object or layer schema change, and no third version. Thinning (point 8), Linux (point 13) and the vehicle's video link (point 14) change no contract: the SDK names no encoder, and the link uses a channel kind `fmv` declares.

## 1. Points

1. **The WMS as `terrain`'s third height source** (ADR-0070 points 1 to 7; ARQ A, ARS A, ARV):
   - `terrain`'s own WMS client, through the SDK's outbound HTTP, with no dependency on `basemap-wms`;
   - the `wms` settings, off by default, with `crsCodes`: EPSG codes in order of preference, default 4326 and 3006. The first that the layer offers and `terrain` converts is used; in M12 that is these two;
   - capabilities: the layer, its CRS, `application/bil32`, and its bounds;
   - square 256-post tiles on a fixed grid, in levels from `metresPerPost`, with the box widened by half a post;
   - the BIL32 decoder: exact length, byte order, no data, range;
   - the tiles in the plugin cache;
   - the order: the finest first, a local file on a tie;
   - viewsheds and height maps wait until 2 s before their timeout;
   - the Monitor's `WMS heights` line.
2. **`terrain` provides `terrain.heights`** (ADR-0070 point 8):
   - declared in its `serverServices.provides`, version 1.0.0, with its request and answer schemas;
   - it answers from its worker, from what it holds;
   - `incomplete` while it fetches;
   - all three sources in the same order as point 1.
3. **Server services between plugins** (ADR-0071; ARR B), in SDK 1.14.0:
   - **The manifests:** the key `serverServices`, with `provides` (id, version, schemas, byte limits) and `uses` (id, version range, reason). Uses are soft, and the shell ignores the key.
   - **The calls:** `serve`, `ask` with its required timeout of up to 60 s, and `watch`.
   - **Typed messages:** JSON checked by ECore against the provider's schemas, plus immutable bytes within the declared sizes.
   - **The failures:** `NO_PROVIDER` and `STOPPED` at once; `TIMEOUT` at the deadline; `BUSY` past 64 outstanding asks or a full mailbox; `INVALID_REQUEST`, `INVALID_ANSWER`, `NOT_DECLARED`, `VERSION` and `REFUSED`.
   - **ECore:** the start order and the cycle check, no lock across a call, and the Monitor's lines per service.
   - **The test kit:** a fake registry and a contract check against a manifest's schemas.
4. **`fmv`'s ground from `terrain`** (ADR-0070 point 9; ARU A):
   - `terrain.heights` in `fmv`'s `serverServices.uses`;
   - 128-post tiles within 2 km of the look, asked for again while incomplete, and a coarse ring of 128-post tiles 80 m apart out to 10 km round the camera (GQ1 B, AUO A; ADR-0070 point 9 amended);
   - flat at 0 m without a provider, and asked again when `watch` says it is up;
   - the `Ground:` status;
   - `terrainFolder` and the DTED reader removed, with ADR-0059 point 8 amended.
5. **3D objects placed and turned on the terrain** (ADR-0070 point 10; ARW A; PCA-fmv, owner 2026-12-09):
   - a ground track's model on the surface the picture is draped over;
   - a plane fitted to 3 × 3 heights over its box, with the pitch and roll from it and the heading kept;
   - level where a point has no data;
   - the shadow on the plane;
   - within 2 px of the drawn ground on a 20° slope and a ridge.

   It needs neither point 3 nor point 4, and works with DTED, GeoTIFF and the WMS alike once point 4 is in.
6. **The test server** (ARP A; ARX A, ARY A, ARZ A):
   - **The layer:** `emc2:terrain-sundsvall`, in EPSG:4326, from Int16 heights with no data −32768, served as BIL32 little endian.
   - **The server:** GeoServer's DDS/BIL community module, tried in a scratch copy first.
   - **The tests:** they compare the WMS heights with DTED at the same points. Big endian is covered by PCA-terrain's unit tests.
7. **The FMV video wall** (ADR-0072; ASF A to ASI A):
   - **The shell's windows:** a page of the shell that shows one view of one plugin, without the map. It has its own live connection and is logged in by the session cookie. The web SDK's window API covers views, opening a window by key, a channel between a plugin's windows, kept sizes and positions, and blocked pop-ups.
   - **The wall:** `fmv`'s view `wall`, opened from its panel, with:
     - the popover that chooses the videos;
     - Grid, with "Auto" or a chosen columns × rows layout;
     - Teams, with the miniatures at the side;
     - each tile's state and classification, and "Pop out" into `fmv`'s view `video`, which replaces today's `captureStream` pop-out.
   - **What is kept:** the choices per user in `fmv`'s user documents; the window positions per browser.
   - **The right:** `plugin.fmv.view` only.
   - **The limit** (ADR-0072 point 7, amended; AUI B): `wallMaxVideos`, **4 by default, from 1 to 4** (the top 5 until AWS B, 2026-12-20: a wall of 5 and a pop-out would take all six connections). F4 found that a browser keeps at most six connections to emcc, shared by all its windows, and each playing video holds one; 4 and 9 videos decoded well, 16 dropped frames in Chrome and Edge. The Administrators Manual sizes the server's viewer limits for walls and explains the six. Lifting the cap is proposed for M13 in `wall-connections.md` (HTTP/2 when emcc serves HTTPS).
8. **Back in M12** (owner AUR C, 2026-12-12; ASV B had moved it to M13). **Thinning out old history** (ADR-0073; ASJ A to ASL A), with PostgreSQL only, since the file store keeps no history:
   - **What is removed:** moves only, made by no user. Creates, deletes, other changes, users' moves, and each object's first and last move of a day are kept.
   - **The rule:** one move per object per interval, in configurable age bands, with users' moves and each object's first and last move kept on top (AUY). The defaults are 1 day: 10 s; 7 days: 1 min; 30 days: 10 min. There are at most 8 bands.
   - **How:** per day partition as it ages, copied and swapped in slices. Today's partition is never touched.
   - **When:** by ECore's history worker with a second connection (ADR-0068 point 8 amended), which also makes the event table's days ahead each night, so it runs whenever the picture is in PostgreSQL (ARK-7, owner AVB); it thins nightly from 02:00 in the server's time zone, starting no new day after 2 h (a day begun is finished, AUW), on by default.
   - **The record:** the table `history_thinning`. **Thinning's table takes no schema number** (ADR-0073 point 9, amended, AUR C): M11 ignores the table and reads thinned days, so ECore adds it at any start and it needs no `pg_dump` of its own (M12's one numbered step, step 2, is the partitions' repair, point 12). **After an upgrade from M11 thinning is off** (owner, 2026-12-12, in the ACA's session; ADR-0073 point 8, ADR-0076 point 3): the tool writes `enabled=false` and says why, and the admin turns it on after a `pg_dump`. Going back to M11 is through the `pg_dump` that step 2 asks for (point 12; AVJ).
   - **Who:** the second CDA session, `CDA-history`, beside the main one (`CLAUDE.md` section 6).
   - **The Monitor:** a "History" line.
9. **Layer files** (ADR-0074; AQR A, AQS A, AQT C, AQU A; ASM A to ASQ A):
   - **The file:** `emcc-layer` format 1, checked by the data model's `layer-file.schema.json`. It holds every namespace, the exporter's plugins, the highest classification, and reserved `annotations`.
   - **Export:** needs the right to see the layer, and is logged.
   - **Import:** a whole-file check with a preview first. Then, as the user chooses each time:
     - a copy, with new ids and the relations inside the file remapped;
     - or the ids kept, where the layer's objects that the file lacks are deleted.
   - **Through ECore's import path:** it alone writes every namespace and accepts undeclared types, kinds and field sets, with warnings. This amends ADR-0007 for that path only; plugins still write only their own namespace.
   - **Labels:** kept as in the file.
   - **The limits:** 64 MiB, 100 000 objects, and one import at a time per user.
   - **The commands:** in the layer panel, with the shell's dialogs.
10. **Not planned: search in the manuals** (AOM A). It is an idea only, and it would change the website's no-scripts rule. It waits until the owner asks.
11. **A coordinates field in plugin settings** (ADR-0075; ASE C, ASR A, ASS A):
    - **The mark:** `x-emc2.kind: "position"`, on an object of `longitude`, `latitude` and an optional `height`, or on an array of two or three numbers. Both shapes are in use, so no stored value changes.
    - **The field** in the shell's settings form:
      - text in any format `emc2.coordinates` reads, shown in the user's chosen format with the stored decimal degrees under it;
      - "Map centre" and "Selected object" from the last workspace's map;
      - "Pick on map", which goes to that map and back with the unsaved form kept (ASR A).
    - **The height:** from the new SDK web service key `emc2.heights`, which `terrain` provides through a new endpoint (login only, at most 64 points). A check box "Height from the terrain" is on by default, and a typed height turns it off. The terrain's height is taken as given, as HAE, as `fmv`'s camera does (ASS A).
    - **The plugins:** `mavlink`'s `home` first, and `map-view-2d`'s `initialCenter`. No other plugin has a position in its settings.
12. **Upgrading an installed release from M11** (ADR-0076; `upgrade.md`; ASW to ATB, ATC, owner 2026-12-11):
    - **Beside, not over:** M12 is unpacked next to M11, and its upgrade tool (`upgrade.bat` or `upgrade.sh <M11 folder>`) carries the state across. The M11 folder is never changed, so it stays the way back.
    - **The tool:**
      - from M11 and M11.x only;
      - checks first: M11 stopped, a fresh M12 folder;
      - a dry run (also `upgrade --check`) that stops on any refusal or any plugin whose settings would fall back to defaults;
      - copies `data/` without caches, the credentials with their permissions, and added plugins; hard-links the declared folders on the same drive;
      - keeps the admin's `emcc.properties` and adds M12's new keys as comments, apart from thinning's `enabled`, which it sets to `false` (point 8);
      - run as administrator, moves the service through the two folders' own scripts;
      - writes a report.
    - **ECore:** the marker `data/release.json`; a lock file in `data/` while running; the database's numbered steps by `store_state.schema_version`, one transaction each, with the admin's `pg_dump` confirmed first (one in M12: step 2, the repair of M11's day partitions into UTC days, by `CDA-history`, owner AVJ to AVL; thinning's table takes no number, point 8); the shell's layout reader tolerant of a missing or unknown pane.
    - **Plugin settings:** the rule (keep the previous release's settings valid), a template test, and a settings hook in the server SDK 1.14.0 (ASZ B), called by ECore before the manifest check when the plugin's version changed.
    - **The plugins changing settings in M12** (`terrain`, `fmv`, `mavlink`, `map-view-2d`) keep their M11 values valid within their own tasks; T6 checks all bundled plugins.
13. **Linux** (the board's L1, M9's name for it, not task L1 below; owner 2026-12-12; NQ1 to NQ4 = ATS A, ATT D, ATU D, ATV B, N1 to N6 = ATW; ADR-0063 point 7, ADR-0068 point 11, CR-0066):
    - **The release:** `emcc-<version>-linux-x64.zip`, x64 only, with Unix permissions, so that `start.sh` keeps its execute bit (today's zip tool writes none). Its own Java runtime made with jlink, `start.sh`, no procrun. **Tested on RHEL 9** (NQ3), on the owner's own machine (NQ2); distributions with the same or a newer glibc are "expected to work" (N2).
    - **The service** (N1, ADR-0063 point 7):
      - `service/service-install.sh` and `service-uninstall.sh`, run as root, and a `systemd` unit `emcc`;
      - a system account `emcc`. The folder is read-only to it; it writes only in `data/`, `logs/` and `settings/credentials/` (files 0600), as on Windows;
      - restart on failure, and systemd's hardening options. A port below 1024 only with `CAP_NET_BIND_SERVICE`;
      - a stop is SIGTERM, which runs the same orderly shutdown as Ctrl+C;
      - the uninstall keeps `data/`, `logs/` and `settings/`. The install refuses when a unit `emcc` exists.
    - **The H.264 encoder: Cisco's OpenH264 binary** (NQ1 A, N3; CR-0066):
      - the Linux ffmpeg is built with its `libopenh264` wrapper against OpenH264's headers (BSD-2-Clause) and Cisco's binary of the same version on the build host, otherwise as CR-0045 says. It loads the library under its soname (`libopenh264.so.<N>`, named in `BUILD.txt`) from its own folder;
      - the binary is never shipped. The admin downloads it from Cisco, by hand or with the release's `install-openh264.sh` (CR-0066 as amended, owner AWW, 2026-12-20); emcc's server never downloads it. The script asks the admin to accept Cisco's licence, takes a copy with `--file` on an offline host, and checks no hash (ECore's check below is unchanged);
      - ECore checks the file's SHA-256 for the version the release was built for. A setting turns it off, and the Monitor shows Cisco's credit (Cisco's conditions);
      - without the file, conversions and encoders report "unavailable", as on a Windows "N" edition;
      - ECore also accepts an admin's own ffmpeg with `libopenh264` or `libx264`, which is never shipped.
    - **PostgreSQL/PostGIS on Linux** (ADR-0068 point 11): from PGDG's packages, at the Windows package's major version, on the test host (N5).
    - **The test host** (NQ2, N4): the owner's own RHEL 9 machine, reached over SSH with keys. It is the MCA's build host and the ITA's test host. The ESA keeps it, with its sheet in `external/` and no keys in git; the owner gives the ESA its name and access.
    - **The tests** (NQ4 B, N5): the full run against the Linux release, with Keycloak and PostgreSQL/PostGIS on the host. The TAK Server and GeoServer specs are skipped on Linux, since those services stay on Windows and listen on loopback. Added: the service, PostgreSQL's specs, and a conversion and the simulated camera, with Cisco's library and without it.
    - **No upgrade on Linux in M12** (N6): M11 had no Linux release, so T6 stays on Windows. The upgrade tool's Linux service step comes with M13.
14. **A vehicle's video link** (ADR-0058 point 2, amended; owner AUH A, 2026-12-12): a `mavlink` vehicle's camera gets its `fmv` output link without an admin making one.
    - **The announcement:** `fmv` declares the channel kind `fmv.vehicle-video` and offers a channel for it. `mavlink` sends one item per vehicle whose camera is on and whose `videoUri` is a port on this machine: the vehicle's settings id, name, port and label. It repeats it at least every 10 s and withdraws it when the camera goes off.
    - **The link:** `fmv` runs an output link to **127.0.0.1** at that port, kept in memory only, with an admin's `udp` link's defaults and the server's default classification as its release limit. It stops on a withdrawal or after 30 s without an announcement. A port already in use on loopback is refused.
    - **Its pose channel** is named from the vehicle's settings id. The `uav-simulation` camera, Controlled, on the vehicle, is still set by hand (AUH A).
    - **Not changed:** ADR-0030 point 2 (no host comes from a message; the destination is fixed at loopback), and no SDK or data model change.
    - **The SRA** checks the kind's items within S2, with no added days.

## 2. Tasks

| Id | Who | What | After | Days |
|---|---|---|---|---|
| A1 | ACA | The paper, ADR-0070, ADR-0071 and this plan reworked to the answers; both ADRs to Accepted, ADR-0059 point 8 amended in place, and the gap analysis' G7 row (**done**, 2026-12-10) | the answers | 0.5 |
| A2 | ACA | Points 7 to 11 (**done**, merged 2026-12-10, AST A; the after-approval steps on `aca/m12-accepted`): the paper `m12-wall-history-layers.md`, ADR-0072 to ADR-0075 and this plan; after their acceptance (done there): ADR-0068 point 8 amended in place from M13 (from M12 since AUR C), ADR-0007 (ECore's import path, ADR-0074) amended in place, and the gap analysis' G21 and G9 rows | the answers | 0.5 |
| A3 | ACA | Point 12 (**done**, merged 2026-12-11, ATE A; ADR-0076 accepted on `aca/m12-upgrade-accepted`): the paper `upgrade.md`, ADR-0076 and this plan | the answers | 0.5 |
| D1 | PDA | The CR for SDK 1.14.0's server services (point 3, ADR-0071): the manifest key and its rules, the API, the failures, the test kit's fake and contract check | A1 | 1.5 |
| D2 | PDA | SDK 1.14.0 (opened by CR-0065 part 2): D1's manifest schema, the Java API and its Javadoc, the test kit, the manifest reference and a page in `docs/plugins/` | D1 approved | 1.5 |
| D3 | PDA | The briefs: `terrain` (points 1 and 2: `terrain.heights`' schemas, `crsCodes`, and its "Internet access: Not allowed" becoming the WMS as an optional server-side source, with the offline way and the `internet` declaration) and `fmv` (points 4 and 5, the dropped `terrainFolder`) | A1 | 1 |
| C1 | CDA | ECore's server services: the load checks, the start order and cycles, the schema and size checks, the deadlines, the immediate failures, `STOPPED` and `watch`, no lock across a call, and the Monitor's lines; the shell ignores `serverServices` | D1's CR approved (ECore's half from the CR; it meets D2 on the integration branch) | 2.5 |
| E1 | ESA | Point 6 in its GeoServer, through its sheet (ARX A to ARZ A) | – | 1 |
| R1 | PCA-terrain | The WMS source (point 1): client, `crsCodes`, tiles, decoder, cache, order, waiting, status, the settings panel's "Get layers" | D3, E1 | 4 |
| R2 | PCA-terrain | The service `terrain.heights` (point 2) | R1, C1 | 1 |
| F1 | PCA-fmv | 3D objects placed and turned (point 5), on its current DTED surface | D3 | 1.5 |
| F2 | PCA-fmv | The ground from `terrain.heights` (point 4); `terrainFolder` and the DTED reader removed | R2, F1 | 2 |
| T1 | ITA | Specs: BIL32 at points where latitude ≠ longitude in 1.1.1 and 1.3.0 on the ESA's layer; the order of the sources; offline from kept tiles; a viewshed "partly without WMS heights"; `fmv`'s ground from `terrain`, flat when `terrain` is stopped, and back when it starts; the models on the slope | E1; R1, F1, F2 | 2 |
| S1 | SRA | `terrain`'s outbound HTTP and capabilities parsing, the decoder's limits; ADR-0071's checks (flooding and `BUSY`, answers checked before delivery, no host, path or user from a request) | R2, C1 | 1 |
| U1 | UDA | Administrators Manual: `terrain`'s WMS settings with `crsCodes`, a GeoServer layer's BIL settings, `fmv`'s ground from `terrain`, and the Monitor's server-service lines; User Manual: "partly without WMS heights" | R2, F2 | 1 |
| D4 | PDA | The second CR for 1.14.0: the web SDK's window API (point 7), `layer-file.schema.json` (point 9), the two layer dialog calls, the `position` kind and `emc2.heights` (point 11) | A2 | 1.25 |
| D5 | PDA | 1.14.0's second part, first: the window API's types and its reference page | D4 approved | 0.5 |
| D7 | PDA | 1.14.0's second part, then: `layer-file.schema.json` with its examples and tests, and the dialog calls | D5 | 1.5 |
| D8 | PDA | 1.14.0's second part, last: the `position` kind and its check, the `emc2.heights` key; the briefs of `mavlink`, `map-view-2d` and `terrain` (point 11) | D7 | 1 |
| D9 | PDA | The third CR for 1.14.0 (point 12, ADR-0076): the server SDK's settings hook, its failures, the plugin's version kept beside its settings, the test kit's support | A3 | 0.5 |
| D10 | PDA | 1.14.0's third part: the hook in the Java API and its Javadoc, the test kit; the rule and the previous-release test in the design pattern and `plugins/_template/` | D9 approved, D8 | 1 |
| D6 | PDA | The briefs: `fmv` (the wall, the video window, `wallMaxVideos`) and `layer-panel` (the two commands) | A2 | 0.5 |
| C3 | CDA | The shell's window page and its side of the window API (point 7): one plugin loaded, its live connection and the log-out, the channel, kept positions, a blocked pop-up | D4 approved | 2.5 |
| C4 | CDA | Layer files (point 9): the export, the two-step import and its job, ECore's import path, the shell's two dialogs, the limits, logs and settings | D7 | 3.5 |
| C5 | CDA | The position field in the shell's settings form (point 11): parsing and formatting, the two map buttons, "Pick on map" to the last workspace and back with the form kept, the height and its check box; unit tests of parse and format round trips at a point where latitude ≠ longitude | D4's CR approved (the shell's half from the CR; it meets D8) | 2 |
| C6 | CDA | ECore's half of point 12, with no contract change: `data/release.json`, the lock file, the numbered database steps (with a test step) and the shell's tolerant layout reader | A3 | 1.5 |
| C7 | CDA | The upgrade tool (point 12): the checks, the dry run and `--check`, the copies and links, `emcc.properties`' added keys, the credentials' permissions, the service's move, the report; ECore's call of the settings hook | C6; D9's CR approved, for the hook's call only (from the CR; it meets D10) | 3.75 |
| F3 | PCA-fmv | The wall and the video window (point 7), in place of `PopOut.tsx` | C3, D5, D6 | 3 |
| F4 | PCA-fmv | The decoding measurement: 4, 9 and 16 streams of 720p H.264 in Chrome, Edge and Firefox on the reference PC, in `fmv`'s README (**done**, 2026-12-12: the six connections found, AUI B; D6 and F3 take the cap of point 7 with no added days) | A2 | 0.5 |
| L1 | PCA-layer-panel | "Export layer…" and "Import layer…" (point 9) | D7, D6 | 0.5 |
| R3 | PCA-terrain | `emc2.heights` from its web part, and its endpoint (point 11) | D8, R2 | 0.5 |
| M1 | PCA-mavlink | `home` marked `position` (point 11) | D8; M11 merged into `main` (`mavlink` is M11's) | 0.25 |
| P1 | PCA-map-view-2d | `initialCenter` marked `position` (point 11) | D8 | 0.25 |
| T3 | ITA | The wall: Grid with a chosen layout and Teams, a pop-out from the wall, the wall with the main window minimised and reloaded, a user without `plugin.fmv.view` | F3 | 1 |
| T4 | ITA | Layer files: two plugins' namespaces through a copy and an ids-kept import into an emcc without one of them, and out again unchanged; re-import removing an object; a point where latitude ≠ longitude | C4, L1 | 1 |
| T5 | ITA | The position field: MGRS, DMS and UTM typed into `mavlink`'s home at a point where latitude ≠ longitude; the map's centre, the selected object and a pick; the height from the Sundsvall DTED, and typed without `terrain` | C5, R3, M1 | 0.75 |
| T6 | ITA | The upgrade from the M11 release: file store and PostgreSQL, with settings, credentials, login and HTTPS; picture, users' and plugins' documents and every plugin's settings compared, none fallen back; the dry run's stop on a broken setting; the way back. The owner checks the service's move by hand (administrator) | C7, B2 | 2 |
| S3 | SRA | The upgrade tool: run as administrator, the credentials' copy and permissions, the paths it takes from its arguments, the links | C7 | 0.5 |
| S2 | SRA | The window page's parameters and channel; the layer import as untrusted input (size, depth, schema, the import path's two exceptions, jobs per user); `terrain`'s height endpoint; `fmv.vehicle-video`'s items (point 14) | C3, C4, R3 | 1 |
| U2 | UDA | User Manual: the wall, layer export and import. Administrators Manual: the viewer limits and `wallMaxVideos`, the layer files' limits, the position field | F3, C4, C5 | 1.25 |
| U4 | UDA | Administrators Manual: the upgrade chapter (open since YY C): before (the backup, `pg_dump`), `--check`, the upgrade, the service, the way back | C7 | 1 |
| B1 | MCA | SDK 1.14.0 opened with CR-0065 part 2, and the version step | D2, D8, D10 | – |
| B2 | MCA | `upgrade.bat` and `upgrade.sh` in the release; the M11 release's zip kept for T6 | C7 | 0.5 |
| A4 | ACA | Point 13 (**done**, merged; ATX A): this plan, CR-0066 and ADR-0063 point 7 (N1); after CR-0066's approval (ATY A), `CLAUDE.md`'s ffmpeg entry (**done**, merged) | the answers | 0.25 |
| E2 | ESA | The Linux test host (point 13): its sheet, SSH access for the MCA and the ITA, PostgreSQL/PostGIS from PGDG, Keycloak with the demo realms | the owner's machine and access | 2 |
| B3 | MCA | The Linux release (point 13): `release.mjs` on Linux (the zip with Unix permissions, the runtime, `start.sh`, the start check), the Linux ffmpeg with OpenH264's wrapper (linked against Cisco's binary on the host, its soname in `BUILD.txt`), the `systemd` unit and its two scripts, the notices with Cisco's text | E2; CR-0066 approved, for ffmpeg | 3 |
| C8 | CDA | ECore on Linux (point 13): the encoder by platform (OpenH264's arguments, keyframes and colour data checked as `h264_mf`'s are), Cisco's library checked (file, SHA-256, the setting) with its credit in the Monitor, an admin's own ffmpeg with `libopenh264` or `libx264`; the credentials' POSIX permissions (CR-0064) and the SIGTERM stop checked; a smoke run of B3's release on the host and its fixes | CR-0066 approved, B3 | 2 |
| T7 | ITA | Linux (point 13): the harness on the host; the full run against the Linux release (TAK Server and GeoServer specs skipped); the service's install, stop, restart and uninstall; PostgreSQL's specs; a conversion and the simulated camera with Cisco's library and without it | C8, B3, E2 | 3.5 |
| S4 | SRA | Linux (point 13): the `systemd` unit and the scripts run as root, the account, permissions and hardening; how Cisco's library is found and checked | B3, C8 | 0.5 |
| U5 | UDA | Administrators Manual (point 13): installing on Linux (the zip, the service, the account and permissions), Cisco's library (the download, the check, the setting, the credit and its terms), PostgreSQL on Linux | B3, C8 | 1 |
| A5 | ACA | Points 14 and 7's cap (**done** on `aca/m12-vehicle-video`): ADR-0058 point 2 and ADR-0072 point 7 amended in place, this plan, and the proposal `wall-connections.md` for M13 | AUH A, AUI B | 0.25 |
| D11 | PDA | The briefs for point 14: `fmv` (the kind's schema, the vehicle links, their limit, status and pose channel) and `mavlink` (the announcement, its repeat and withdrawal) | A5 | 0.5 |
| F5 | PCA-fmv | The vehicle links (point 14): the kind and its channel, the links in memory, the refusals, status, panel and Monitor | D11, F2 | 2 |
| M2 | PCA-mavlink | The announcements (point 14), from each vehicle's camera and `videoUri` | D11 | 1 |
| T8 | ITA | The vehicle link: a camera turned on makes the link to its port and its pose channel; off, or `mavlink` stopped, stops it; a port in use is refused | F5, M2 | 0.5 |
| U6 | UDA | Administrators Manual: a vehicle's video without an admin's output link, and when one is still needed (a controller on another computer) | F5, M2 | 0.5 |
| A6 | ACA | Thinning back (AUR C; **done** on `aca/m12-thinning-back`): the rule for a second session of one role in `CLAUDE.md` and the role files, ADR-0073, ADR-0068 point 8 and ADR-0076 point 3 amended in place, this plan | AUR C | 0.25 |
| C2 | CDA (`CDA-history`) | ECore's history worker (point 8): the bands and their checks, the slices, the copy and swap, the recovery, `history_thinning` (no schema number), the second connection, the settings, the Monitor's line; the upgrade tool's `enabled=false` from M11; tests on the ESA's PostgreSQL with days made old | C1 in `integration/sdk-v1.14` (AUR C) | 3.25 |
| T2 | ITA | Thinning: a day made old is thinned to its band; creates, other changes, users' moves, first and last moves kept; the picture and writes go on; a run stopped halfway leaves the day whole; an upgrade from M11 leaves it off | C2 | 1 |
| U3 | UDA | Administrators Manual: the bands with the yearly example, the free space a copy needs, the History line, and turning it on after an upgrade from M11, with a `pg_dump` first | C2 | 0.25 |

## 3. Order and lanes

**The effort of the second and third parts** (without thinning, Linux and the vehicle's video link, whose efforts are under "With …" below):
- PDA: 6.25 days (D4 to D10);
- CDA: 13.25 days (C3 to C7);
- PCA-fmv: 3.5;
- PCA-terrain: 0.5;
- PCA-layer-panel: 0.5;
- PCA-mavlink: 0.25;
- PCA-map-view-2d: 0.25;
- ITA: 4.75;
- SRA: 1.5;
- UDA: 2.25;
- MCA: 0.5.

**The CDA is the critical lane,** with 17.75 days of work: C1 and C3 to C8. Thinning's C2 is a second CDA session's lane beside it (AUR C).
- **C6 needs no CR,** so it fills the CDA's first 1.5 days while the PDA writes D1's CR. Thinning's C2 runs in the second session after C1, so that the two sessions do not change ECore's wiring and the PostgreSQL store at once while C1 is built.
- **The CDA builds ECore's and the shell's halves from the approved CRs** and meets the PDA's SDK parts on the integration branch, as earlier milestones did:
  - C1 starts once D1's CR is approved;
  - C3 and C5 start once D4's CR is approved;
  - C7's call of the hook waits for D9's CR;
  - C4 waits for D7's schema.
- **C7 and C8 come before C4,** so that the upgrade, which a release cannot ship without, and Linux, which needs the ITA's longest run, are tested first.

**The lanes,** in days from the start, if the owner approves each CR when it is written:

| Lane | Tasks | Days |
|---|---|---|
| PDA | D1 (0 to 1.5); D4 (1.5 to 2.75); D3 (2.75 to 3.75); D2 (3.75 to 5.25); D6 (5.25 to 5.75); D5 (5.75 to 6.25), the window API first; D7 (6.25 to 7.75); D8 (7.75 to 8.75); D9 (8.75 to 9.25); D10 (9.25 to 10.25); D11 (10.25 to 10.75) | 10.75 |
| CDA | C6 (0 to 1.5); C1 (1.5 to 4), from D1's CR; C3 (4 to 6.5), from D4's; C5 (6.5 to 8.75: 2 days of work, finished against D8 at 8.75), from D4's; C7 (8.75 to 12.5), the hook's call last, after D9's CR (8.75 to 9.25); C8 (12.5 to 14.5), after B3; C4 (14.5 to 18), after D7 | 18, 17.75 of work |
| CDA, second session (`CDA-history`) | C2 (4 to 7.25), after C1 is in `integration/sdk-v1.14` | 3.25 |
| PCA-terrain | R1 (3.75 to 7.75), after D3 and E1; R2 (7.75 to 8.75), after C1; R3 (8.75 to 9.25), after D8 | 5.5 |
| PCA-fmv | F1 (3.75 to 5.25); F4 (5.25 to 5.75); F3 (6.5 to 9.5), after C3 and D5; F2 (9.5 to 11.5), after R2; F5 (11.5 to 13.5), after D11 | 9 |
| PCA-layer-panel | L1 (7.75 to 8.25), after D7; checked against C4 when it is in | 0.5 |
| PCA-mavlink, PCA-map-view-2d | M1 and P1 (8.75 to 9), after D8 (M1 also after M11 is in `main`); checked against C5. PCA-mavlink's M2 (10.75 to 11.75), after D11 | 1.25 and 0.25 |
| MCA | B3 (2 to 5), after E2 and CR-0066; B2 (12.5 to 13), after C7 | 3.5 |
| ESA | E2 (0 to 2), from the owner's machine and access | 2 |

- **The end:**
  - **the build lanes** end at about 16 days, plus the waits for the three CRs' approvals (about 12.25 without the upgrade). The owner accepted the longer M12 (ATB A);
  - **the upgrade tool** (C7) ends at about 12.5, **the WMS heights** (F2) at about 11.5.
- **After them:**

  | Lane | Tasks |
  |---|---|
  | ITA | T2 (7.25 to 8.25); T3 (9.5 to 10.5); T5 (10.5 to 11.25); T1 (11.5 to 13.5); T6 (13.5 to 15.5); T8 (15.5 to 16); T7 (16 to 19.5); T4 (19.5 to 20.5) |
  | SRA | S1 (8.75 to 9.75); S3 (12.5 to 13); S4 (14.5 to 15); S2 (18 to 19) |
  | UDA | U3 (7.25 to 7.5); U1 (11.5 to 12.5); U4 (12.5 to 13.5); U6 (13.5 to 14); U5 (14.5 to 15.5); U2 (18 to 19.25) |

  This table includes Linux (point 13), the vehicle's video link (point 14) and thinning (point 8); the next sentence's figures are without them.

  So M12's tests end at about 17.25 days, against about 14.5 without the upgrade. That is less than the 4.5 days the owner was told when asked (ATB), because C6 fills the CDA's idle start and the ITA, the SRA and the UDA take the upgrade while the CDA builds C4.
- **To keep it short:**
  - the owner approves D1's, D4's and D9's CRs as soon as they are written. Each day's wait for D1 moves the CDA's lane and the end by a day;
  - PCA-terrain may build R2 against the test kit's fake registry before C1 is in, and check it against ECore after.
- **To shorten it further:** the position field (C5, with D8, R3, M1, P1 and T5) could still move out, about 2 days off the CDA's lane. The owner kept it (ATB A).
- **Not moved:** `basemap-wms` and `uav-simulation` (ARQ A); the simulator's scenario format (ADR-0074 point 11).
- **With Linux (point 13):** the figures under "The end" are without it; the lanes above include it.
  - **Its effort:** ESA 2 days, MCA 3, CDA 2, ITA 3.5, SRA 0.5, UDA 1 and ACA 0.25.
  - **The build lanes** end at about 18 days (16 without Linux): C8 lengthens the CDA's lane by 2 days.
  - **M12's tests** end at about 20 days (17.25 without Linux): T7, the full run on Linux, is the ITA's longest task. That is 2.75 days more.
  - **Fixes from the Linux run:** C8 ends with a smoke run of B3's release on the host. What T7's full run finds later is fixed by the CDA after C4, from about 18, beside T4; about 1 day is kept for it, which the end above does not show.
  - **Layer files on Linux:** T7 runs before C4 is in, so layer files are tested on Windows only (T4). The release candidate's quick run on the host covers them later.
  - **To keep it short:** the owner gives the ESA the machine and its access at the start, and approves CR-0066 within the first 2 days, so that B3 is done long before C8 needs it.
- **With the vehicle's video link (point 14):**
  - **Its effort:** about 4.75 days: ACA 0.25, PDA 0.5, PCA-fmv 2, PCA-mavlink 1, ITA 0.5, UDA 0.5. The CDA has no part, so the build lanes still end at about 18 days.
  - **M12's tests** end at about 20.5 days (20 without it): T8 adds half a day to the ITA's lane, which has no gap for it.
  - The cap of point 7 adds no days: the `fmv` brief (D6) and the wall (F3) are not written yet and take it.
- **With thinning back (point 8; AUR C):**
  - **Its effort:** about 4.75 days: the second CDA session 3.25 (C2, with the upgrade tool's `enabled=false`), ITA 1 (T2), UDA 0.25 (U3), ACA 0.25 (A6). The main CDA lane does not change, so the build lanes still end at about 18 days.
  - **M12's tests end at about 21.5 days** (20.5 without thinning), as the MCA estimated (AUR C): C1 is only starting (2026-12-12), so T2 is planned to meet the ITA's other tasks and add its day. In the ideal lanes above, where C2 ends at about 7.25, T2 and U3 would fit before the ITA's and the UDA's first other tasks.
  - **Its risks:** the two sessions meet in ECore's wiring, the PostgreSQL store, the settings and the Monitor. `CLAUDE.md` section 6 and `agents/cda.md` say how they keep apart.

## 4. Questions

None open. The first part's answers are in `wms-heights.md` section 9, the second part's in `m12-wall-history-layers.md` Part F, the third part's in `upgrade.md` Part D, Linux's in point 13 and CR-0066, and the vehicle link's and the cap's in points 14 and 7. For M13: lifting the wall's cap (`wall-connections.md` section 4).
