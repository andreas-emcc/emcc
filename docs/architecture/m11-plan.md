# M11 plan: PostgreSQL/PostGIS persistence, simulated UAVs flown over MAVLink, and what is left from M10

- **Status:** **decided.** The owner answered Q1 to Q20 on 2026-12-06 in the MCA's session (ANC to ANV; the board, `main` `6e8a27b9`). The ACA reworked the plan to the answers on 2026-12-07. The rework raised one question, Q21 (the simulator's outputs and `mavlink`'s vehicles), which the owner answered in the ACA's session the same day: ANW, B, as recommended. No question is open.
  - **Fifteen answers follow the recommendation.**
  - **Five differ from it:**
    - **AND B:** the picture alone moves, and emcc must still run without any database;
    - **ANE C:** the event table is kept with no retention limit, and M12 thins out old history;
    - **ANG B:** a copy back from the database to files;
    - **ANI:** the ESA's PostgreSQL is a portable package that moves in a zip;
    - **ANJ B:** MAVLink lives in a new plugin, `mavlink`.
  - Section 5 keeps the questions as asked, with the answers in its last column. The ADRs and the CR the answers lead to are in section 6.
- **The list** is the board's "Milestone M11 – planned" (`docs/status.md`, `main` `1b265554`).
  - **The owner's priorities (2026-12-02):**
    1. **PostgreSQL/PostGIS persistence** (ADR-0024; M9's L2), with spike S8 and the event table question;
    2. **MAVLink:** external MAVLink controllers (ground control stations) fly emcc's simulated UAVs. The board named `uav-simulation` (ADR-0059); the owner's ANJ B puts the flying in a new plugin, `mavlink`.
  - **After these two:**
    - Linux (L1) (to M12, ANS A);
    - the WMS cache's size as a setting;
    - the WMS tile cache and pre-cached packages (to M12, ANS A);
    - `fmv`'s faster WMS fetch and EPSG:3857, both moved from M10.
  - **M10's carry-overs** (the board's rows of 2026-11-30 to 2026-12-02):
    - ALR A: ECore drops a hidden field's value;
    - ALF C: the owner's service checklist, and the manual's three [CHECK] marks;
    - `fmv`'s "no imagery" count;
    - `release/sdk-kit` with no 1.11.0 kit;
    - the favicon 404;
    - `Conversions.START_TIMEOUT`;
    - the PDA's M11 notes (`docs/handover/pda.md`, entry 116).
  - **Added on 2026-12-06** (the board's, `main` `616f8564`):
    - **the owner's ANB A, the PDA's proposal (point 22):** a UUID v7 generator in the Java SDK's API, which brings SDK 1.12.0;
    - after the MCA's import test of the same day (points 19 to 21):
      - progress while a scenario is imported;
      - a scenario that carries the UAV cameras;
      - a camera moved to another platform in its settings.
  - **Added on 2026-12-07** (the owner's, through the MCA):
    - **CR-0062** (APP A, APQ A, APR A): a plugin's own cache, so that `fmv`'s WMS cache can have no upper limit (the owner's APK B), and a button's accessible name; SDK 1.13.0 (points 25 and 26);
    - **APS A:** "Scenario" becomes "Simulation" in every visible text (point 27);
    - **APW:** an admin's 3D models folder, as ADR-0067 says (AHH), with a mapping from symbols to models (point 28; the folder, the table, the key and the timing: the owner, in the ACA's session).
  - **Added on 2026-12-08** (the owner's, through the MCA): **AQI and AQJ A,** certificates in Settings: an import, through CR-0064 (point 29), and a read-only Certificates panel (point 30).
- **The theme:** emcc's picture in a real database, while emcc still runs without one; simulated UAVs flown by any MAVLink ground station, through a plugin of their own; and M10's loose ends.
- **The contracts:** **SDK and data model 1.12.0** (points 17 and 22; section 4), with the Java UUID generator, three small SDK additions, one new rejection code and a keyed hash for MAVLink's signing (CR-0061, approved by the owner: AOQ A to AOS A). No object or layer schema changes.
  - **PostgreSQL** needs only the rejection code: it sits behind the persistence manager, which plugins already use through the SDK.
  - **MAVLink** needs one addition, the keyed hash `TaskContext.keyedSha256` (CR-0061 part 5, owner AOS A): its signing key stays in `settings/credentials/`, which plugins cannot read, so ECore hashes with it (point 17). The SDK's connection tasks, declared channel kinds and declared fields carry the rest as they are.
  - **Then SDK and data model 1.13.0** (CR-0062, approved by the owner: APP A to APR A): a plugin's own cache and a button's accessible name (points 25 and 26; section 4). No schema changes.
- **The integration branch:** `integration/sdk-v1.12` from `main`. Every M11 branch merges there, and `main` gets it at M11's end (the MCA's procedure). SDK 1.13.0 is built on `integration/sdk-v1.13`, branched from it after `contracts-1.12.0`.

## 1. Decisions this plan makes

Each row is decided by the owner's answer named in its last column. The ADRs follow in section 6.

### PostgreSQL/PostGIS

| # | Point | The decision | Question |
|---|---|---|---|
| 1 | **Spike S8's part in M11** | **S8 as written** (overview section 7) asks whether a local LLM can query an event log at AIS volumes. That is the data platform, which is "Later" ([`data-platform.md`](data-platform.md)). **M11 takes only the half that persistence needs** (section 7): 1 000 changes a second through write-behind into PostgreSQL, start-up time with 100 000 objects, the event table's growth and a thinning trial, and both copies between the stores. The LLM, MobilityDB and row-level-security parts stay with the data platform. The CDA runs it | Q1: A (ANC) |
| 2 | **Which stores move** | **The picture only** (owner AND B): objects and layers, in place of today's `PictureStore` snapshot and journal. **These stay files:** plugin documents and users' documents (ADR-0027); the settings emcc writes itself (`data/ecore-config.json`); the admin's files (`settings/emcc.properties`, `settings/credentials/`, ADR-0060); the declared folders (ADR-0049), the logs and the release's own files. **emcc must still run without any database** (the owner's condition, so it stays portable and slim): the file store stays complete and the default (point 5); nothing else in emcc needs a database; ECore loads the JDBC driver only when an admin chooses PostgreSQL. A backup of an installation on PostgreSQL is the database plus the data folder | Q2: B (AND) |
| 3 | **The event table** (ADR-0005's history path; [`data-platform.md`](data-platform.md) section 8) | **An append-only table of change events, with the current state as tables beside it**, written in the same transaction. **It is kept with no retention limit** (owner ANE C). Unsaved moves (ADR-0041) are not stored, as today. **No history function in M11:** no audit view, no playback, no query API. **In M12, a function thins out old events** (the board's M12 list): it removes some moves between others, so old history is less detailed and smaller. **M11's tables leave room for that, with no data migration then:** **each row holds the whole state after its change:** the object's or layer's content, not a difference. Removing a row between two others leaves every other row meaning what it meant; **each row says whether its change was a move only:** nothing changed but `geometry`, `time`, `direction` and `speed`, the test of ADR-0041 point 1. Thinning drops such rows and keeps every create, delete and other change; **the table is partitioned by the event's time** (PostgreSQL's range partitions; the CDA's design note sets their size). Thinning works on one old partition at a time, never on the one being written; **an index on the object's id and the time.** The sequence numbers stay as written, so a thinned stretch shows as gaps, like the journal's declared gaps (ADR-0041 point 3); **the current-state tables are apart,** so thinning never touches the live picture or the start. S8 measures the table's growth a day and the cost of thinning one partition (section 7) | Q3: C (ANE) |
| 4 | **PostGIS** | **The current state's geometry as a PostGIS `geography` column, with a GiST index,** beside the object's JSON (`jsonb`). It is geodesic, as ADR-0019 requires. **No server query uses it in M11:** the area of interest stays in memory (spike S3). It costs little now and is what later queries need | Q4: A (ANF) |
| 5 | **The default store and the copies** | **The file store stays the default; an admin chooses PostgreSQL by a setting** in `settings/emcc.properties`, with the password in `settings/credentials/` (owner ANG B; this meets AND's condition). **The copy in:** at the first start with PostgreSQL against an empty database: ECore copies the file store's picture into it, checks the counts and logs them; each layer and object goes in as a create event at that moment, so the history starts there; the file store's folder is left untouched. **The copy back:** an admin who returns to the file store chooses it again, with an empty store folder, and names the database to copy from in a one-off setting (the CDA names it). At that start: ECore copies the database's current picture into the files, checks the counts and logs them; it leaves the database untouched; the history stays in the database, since the file store keeps none. Neither copy writes into a store that is not empty. With PostgreSQL chosen and a database that already holds a picture, the database is the store, and the file store's folder is not read | Q5: B (ANG) |
| 6 | **Write-behind** (ADR-0024) and **a database that goes away** | **Write-behind as ADR-0024 says:** a change is done when it is applied in memory, and the persistence worker writes batches, one transaction each, at most every 200 ms. The Monitor shows the backlog and the write time. **At start:** with PostgreSQL chosen, ECore refuses to start if the database cannot be reached, and says why. **While running:** ECore keeps working in memory and retries with backoff, with the Monitor DEGRADED. Past a limit (default 100 000 changes, or 5 minutes), the object store refuses new changes until the database is back. **It refuses them with the new rejection code `STORE_UNAVAILABLE`** (SDK and data model 1.12.0, owner ANR B). So nothing is lost silently, and no memory grows without bound | Q6: A (ANH); Q16: B (ANR) |
| 7 | **The test service** | **The ESA's PostgreSQL with PostGIS** (approved by the owner, ANI), **as a portable package that moves in a zip,** like the ESA's portable Keycloak package. It is PostgreSQL's Windows binaries zip and PostGIS's bundle for that version, in one folder with a data folder of its own, and has start, stop, status and logs commands. It listens on loopback only, with an emcc database and a role that owns only that database. The credentials go in the ESA's credentials folder. **The ESA's sheet** records the exact versions and licences: PostgreSQL's own licence, PostGIS's GPL-2.0, and the libraries in its bundle. **The ESA confirms first** that the package works unpacked and moved to another folder. If PostGIS's bundle needs an installer, the ESA says so before going on, and proposes another way to the owner. Nothing of either is shipped (ADR-0024). On Linux with L1, in M12. **What emcc ships:** only the JDBC driver (BSD-2-Clause), with no connection pool, since one worker writes. The schema is versioned by the CDA's own scripts, with no migration library | Q7: approved, portable (ANI) |
| 8 | **Windows and Linux** | The JDBC driver is pure Java, so the code is the same on both. **M11 tests PostgreSQL on Windows.** Linux moves to M12 with L1 | Q17: A (ANS) |

### MAVLink

Points 23 and 24 came with the rework to ANJ B, and sit here with the other MAVLink points.

| # | Point | The decision | Question |
|---|---|---|---|
| 9 | **Where MAVLink lives** | **In a new plugin, `mavlink` (PCA-mavlink)** (owner ANJ B). It flies vehicles of its own and points `uav-simulation`'s camera through a channel kind that `uav-simulation` declares (point 23). **Its vehicles** are tracks that `mavlink` creates and moves, one layer per link in the Simulation workspace. The layers are locked (ADR-0042), so users draw nothing in them. An admin defines a link's vehicles in its settings: a MAVLink system id, a name, a symbol, a security label, the kind and the home position (the brief sets how many). A vehicle stands disarmed at home until a controller flies it. **Its flight model** is simple: speed, climb and turn-rate limits, and commanded targets. It has two kinds: a multirotor that hovers, and a fixed-wing that circles at its minimum speed; the vehicles fly in real time, whatever the simulator's run, pause or speed. **Its moves are saved,** once a second per flying vehicle. They carry the `direction` and `speed` modifiers that `uav-simulation` extrapolates from (ADR-0059 point 1). `mavlink` marks none of them unsaved, for three reasons: a handful of vehicles costs little; their positions survive a crash; the event table keeps their flights (point 3). So ADR-0041 point 7 is not used, and needs no amendment. After a restart, each vehicle is disarmed and on the ground at its last saved position. **`uav-simulation` and the simulator stay separate** (points 23 and 24): ADR-0059 point 2 holds, since `uav-simulation` still only reads objects | Q8: B (ANJ) |
| 10 | **MAVLink 2 only** | **MAVLink 2**, with message signing (point 15). MAVLink 1 has no signing and no extension fields, and current ground stations speak 2 | Q9: A (ANK) |
| 11 | **What a controller may do** | **Guided flight:** arm and disarm, take off, go to a point, change altitude and speed, loiter, return home and land, by `COMMAND_LONG` and `COMMAND_INT`. **Missions:** upload, start, current item and item reached. `mavlink`'s web part draws the uploaded plan as an overlay in Simulation; it is not an object. **Missions are the first to move to M12** if the lane runs late (owner ANL B). **The camera:** through Gimbal Protocol v2 (pitch and yaw, look at a point, stop), and zoom through the camera protocol, as the pose's field of view. `mavlink` turns these into items for `uav-simulation`'s camera (point 23) | Q10: B (ANL) |
| 12 | **The telemetry emcc sends back** | Enough for QGroundControl to show and fly the vehicle: **at 1 Hz:** `HEARTBEAT`, `SYS_STATUS` (a full simulated battery), `HOME_POSITION` and `EXTENDED_SYS_STATE`; **at 4 Hz:** `GLOBAL_POSITION_INT`, `ATTITUDE`, `VFR_HUD` and `GPS_RAW_INT`, from the flight model. The store gets the vehicle once a second, as point 9 says; **the gimbal and camera:** `GIMBAL_DEVICE_ATTITUDE_STATUS` and `GIMBAL_MANAGER_STATUS`, from the commanded state (point 23), `CAMERA_INFORMATION`, and `VIDEO_STREAM_INFORMATION` with an address the admin sets (normally `fmv`'s output link's); **replies:** `COMMAND_ACK`, the mission replies, and an answer to the parameter protocol with no parameters. Exact rates and fields are the brief's | Q11: A (ANM) |
| 13 | **The transport** | **UDP and TCP, one per link, chosen by the admin.** Both run inside `mavlink`'s connection tasks (ADR-0036). Its manifest declares the connections, whatever host the admin names (ADR-0036 point 7, CR-0052); `mavlink` makes no outbound HTTP calls, so it declares no `internet`. **UDP** sends to the controller's address and port as the admin sets them (QGroundControl listens on 14550), and takes datagrams on its own port, from the same socket, so a ground station's answers to the port it hears from arrive. That port binds to loopback unless the admin chooses otherwise. **It never replies to a datagram's source address,** which would be a host taken from a message (ADR-0030); **TCP** listens for one controller, binding to loopback unless the admin chooses otherwise (`CLAUDE.md` section 4) | Q12: A (ANN) |
| 14 | **The library and its licence** | **A codec of `mavlink`'s own,** written from MAVLink's message definitions (`common.xml`). They are MIT, as mavlink.io and the repository's `COPYING` say (read 2026-12-02), and their notice goes into the third-party notices. **Not mavgen or pymavlink:** the generator is LGPL-3.0, which no rule allows, not even for dev-only tools. The code it generates is MIT, but the plugin needs no generator for about 30 messages; **not dronefleet/mavlink** (MIT): its readme says it is "not actively maintained", and whether it starts threads was not checked | Q13: A (ANO) |
| 15 | **Permissions and labels for a controller that is not a logged-in user** (overview 4.4) | **The link is the trust boundary, like any input link:** an admin creates it (`settings.admin`) and defines its vehicles; a user with `mavlink`'s own permission (the brief names it) hands a vehicle to its controller, and can always take it back. The server checks those endpoints; the controller's commands only fly that link's vehicles and point their cameras, as `mavlink`'s own change requests and channel items; **signing is required on a link that is not on loopback,** with the key in `settings/credentials/` (ADR-0060); ECore hashes with it, so `mavlink` never holds the key (point 17). Unsigned or wrongly signed messages are dropped and counted. **Labels:** the link has a highest classification, as an output link has (ADR-0037 point 8). A vehicle labelled above it is not offered on the link: it gets no telemetry, and its commands are refused | Q14: A (ANP) |
| 16 | **The test controller** | **QGroundControl as the ESA's external test service** (Apache-2.0 and GPL-3.0, its repository says), approved by the owner, for the owner's and the UDA's checks by hand. **The ITA's automatic specs use a small MAVLink controller of the ITA's own,** in Node, written from the same MIT definitions with no MAVLink package. So no GPL or LGPL tool is in the test chain, and the PCA's codec is checked against an independent one. **Both codecs come from the same definitions,** so the hand check also records a few frames from QGroundControl itself. The ITA's specs replay them as a reference that neither codec wrote | Q15: A (ANQ) |
| 23 | **The camera's control channel** | **`uav-simulation` declares a channel kind, `uav-simulation.camera-control`, and offers one channel that takes it** (declared kinds, SDK 1.9.0, CR-0048 point 4). `mavlink` watches the channels and sends to that channel, as `uav-simulation` sends poses to `fmv`. **Each item:** is a `DeclaredItem` whose id is the vehicle's object id, so ECore keeps the newest per vehicle; carries the vehicle's security label; holds the gimbal's whole commanded state, not a step. That is the pointing (angles relative to the vehicle, a point to look at as longitude, latitude and height, or neutral) and the field of view from the zoom; is sent when the controller changes the state, and once a second. **`uav-simulation` gains a fifth pointing mode, "Controlled".** A camera in it follows the newest item for its platform, and holds its last pointing when none come. Items for a platform without such a camera are counted and dropped. **`mavlink` reports the commanded state back to the controller** as the gimbal's (point 12); `uav-simulation`'s sway is not in it. **Without `uav-simulation`'s channel,** `mavlink` still flies its vehicles; it offers no gimbal or camera, and refuses their commands. `uav-simulation`'s manifest holds the kind's schema, and its README documents the interface. No SDK change. **This amends ADR-0059 in place:** point 1 gains the fifth pointing mode; point 6 and the context: `mavlink` sends to `uav-simulation`'s kind, which it finds at run time as a channel, and it works without it | Q8: B (ANJ) |
| 24 | **A flown vehicle and the simulator's routes and objects** | **A vehicle is `mavlink`'s object, never the simulator's.** `mavlink` declares a read-only field on each vehicle (ADR-0038), `vehicle`, which names its link and system id. The simulator knows a vehicle by that field (N1): **the simulator never moves it.** "Put on route" refuses it, and a route skips it; **a scenario leaves the vehicles out.** The export writes neither them nor `mavlink`'s layers, and "As new" deletes neither. A vehicle is defined in `mavlink`'s settings, which the settings export carries (ADR-0065); **a camera on a vehicle** still comes through a scenario (point 20). A camera whose platform is not in the file keeps that platform if the object still exists, so a camera on a vehicle survives "As new" on the same server; elsewhere it is dropped and named. **The simulator's first layer:** `mavlink`'s layers do not count when the simulator checks whether Simulation has no layers, so it still makes "Simulation" for users to draw in. **The simulator's ground-truth outputs carry the vehicles** like any symbol in Simulation, only while the simulation runs (owner ANW, Q21 B). A vehicle flown while the simulation is paused or reset goes stale at the receivers, as the simulator's own tracks do. **Otherwise a vehicle is a track in Simulation like any other:** the simulator's sensors detect it as they detect any visible track, and a camera may sit on it or track it. A flown vehicle follows only its controller: guided commands and its uploaded mission, never a simulator route | Q8: B (ANJ); Q21: B |

### The SDK, the order and the rest

| # | Point | The decision | Question |
|---|---|---|---|
| 17 | **The SDK** | **SDK and data model 1.12.0** (owner ANB A and ANR B), with five items (CR-0061, approved by the owner: AOQ A to AOS A): the Java UUID generator (point 22); `conditionProblem` exported; the `@deprecated` tag on `itemColumns`; the rejection code `STORE_UNAVAILABLE` (point 6); the keyed hash `TaskContext.keyedSha256(key, data)` for MAVLink's signing. It is in `change-rejection.schema.json`, so the data model goes to 1.12.0 with the SDK. **It is frozen early** (owner ANV A, section 4). **The PDA's other M11 notes** need no API change: the temp-folder test fix, and ALR A's note in `reference/settings.md`. **MAVLink needs one SDK addition, the keyed hash** (CR-0061 part 5, owner AOS A; the PDA found it while writing `mavlink`'s brief). ADR-0069 keeps a link's signing key in `settings/credentials/` (ADR-0060), and plugins read no files outside their declared folders (ADR-0049). So ECore hashes the key's 32 bytes followed by the data with SHA-256, and `mavlink` never holds the key; a MAVLink 2 signature is the first 6 bytes of that hash. **ECore's part is the CDA's (C7):** `keyedSha256` in its connection tasks' context, and the keys' credentials file, read and checked as ADR-0060 says. Everything else is there: connection tasks (UDP and TCP), declared channel kinds, declared fields, overlays and `fmv`'s pose kind | Q16: B (ANR); Q20: A (ANV); the keyed hash: CR-0061 CQ3 A (AOS) |
| 18 | **What else comes in M11** | **The two priorities, M10's carry-overs, PCA-fmv's three WMS items** (the faster fetch, EPSG:3857, the cache's size as a setting) **and points 19 to 21.** **To M12** (owner ANS A): Linux (L1); the WMS tile cache and pre-cached packages; the HLA ADR, which waits for spike S11's preconditions (section 6); and, on the board, thinning out old history (point 3) | Q17: A (ANS) |

### The simulator's scenarios and the UAV cameras

Added on 2026-12-06 from the board. The owner's items follow the MCA's import test of the 3D-test scenario in the M10 demo build:
- every object arrived, at about 200 ms each, with nothing shown meanwhile;
- "Import as new" deleted a UAV camera's platform, and the camera showed "Platform gone".

| # | Point | The decision | Question |
|---|---|---|---|
| 19 | **Progress while a scenario is imported** | **In the simulator's web part alone; no SDK change.** The import already runs there (`scenario.ts`, `importScenario`): one change request at a time, each awaited, so the 200 ms per object is mostly round trips. **The Import dialog shows its progress:** a bar and "n of N" over the steps. For "As new" they are the deletions, then the layers, the objects, the locks, the simulator's own part and the cameras. The import cannot be started twice. It ends with "done", or with the refusals listed as today. **It also sends up to 8 requests at a time within a step.** Each step ends before the next begins, which keeps the order the import needs: the layers before the objects; the routes after every other object, since a route must find its tracks; the locks after the objects. PCA-simulator measures a 100-object scenario before and after, and keeps one at a time if the store's answers show a problem | Q18: A (ANT) |
| 20 | **A scenario carries the UAV cameras** | **Through a web service of `uav-simulation`'s own, `uav-simulation.scenario`** (cardinality `one`; a plugin's own keys came with SDK 1.9.0). `uav-simulation` provides it, and the simulator lists it in `uses`. Without `uav-simulation`, a scenario has no cameras and imports as today. **Export:** the simulator asks the service for the cameras' part and writes it in the scenario as `cameras`. The part is today's cameras file: every camera with every setting (pointing mode, target, output, the 3D models, sway), and its platform, target and output by id and name. **Import:** after the objects, the simulator hands the part back with its map of old to new ids (`remap`). `uav-simulation` connects each camera to the new platform and target, as the simulator does with a sensor. A camera whose platform is not in the file keeps that platform if the object still exists, as a `mavlink` vehicle does (point 24). Otherwise it is dropped and named; "As new" first removes the current cameras; "Merge" adds to them, within the cameras' limit. A platform that already has a camera takes none, as the cameras' own import does today. **The scenario's format version goes to 2;** a version 1 file imports as before. `uav-simulation`'s README documents the interface, as the SDK's rule for a plugin's own keys asks. No SDK change. The key needs the simulator's manifest at `^1.9.0` or later, which N4's `^1.12.0` covers. **This amends ADR-0059 in place:** its context says nothing may depend on the camera, and point 4 keeps the cameras out of the simulator's scenarios (section 6). The simulator still works without `uav-simulation`, since it only `uses` the key | Q19: A (ANU) |
| 21 | **A camera moves to another platform** | **In the camera's settings:** the platform is a field like the target, with "Use selection", at any time and not only when the platform is missing. The camera keeps its other settings. A camera whose platform is gone offers this instead of "choose New camera on another track". Plugin-only and web-only: `POST /cameras/{id}` already takes `platform` (`uav-simulation`'s README) | – |

### The Java SDK's UUID generator

Added on 2026-12-06 (the owner's ANB A; the PDA's proposal on `pda/model-readme-uuid`, merged as `e4993ccd`). `model/README.md` asks for UUID version 7 ids, which sort by creation. The web SDK has `uuidv7()`; the Java SDK has none in its API.

| # | Point | The decision | Question |
|---|---|---|---|
| 22 | **A public UUID v7 generator in the Java SDK** | **`uuidV7()` in the Java SDK's API,** for example in a class `dev.emcc.sdk.model.Ids`, as RFC 9562 gives it: a 48-bit millisecond time, the version and variant bits, random bits. `ObjectWriter` uses it instead of its private `newId()`, and the test kit's `FakeStore` makes its layer id with it; **it adds to the API, so it is SDK 1.12.0, with the PDA's CR.** **The server parts that make the store's ids themselves move to it and declare `sdkVersion` `^1.12.0`:** `cot`, whose own `UuidV7` goes; `simulator`, whose `Engine` makes a layer id with `UUID.randomUUID()` (version 4); `nvg`, whose links' layer ids and sync plan's object ids are `UUID.randomUUID()` (version 4). Version-4 ids do not sort by creation, which `queryLayer`'s order expects (the board). **`mavlink`,** new in M11, uses it from the start. **No change for:** the plugins that write through `ObjectWriter` (`ais`, `adsb`, `gmti`, `fmv`), which get version 7 already; the template, which makes no store ids; ids that never reach the store, such as run, job and request ids and `uav-simulation`'s camera ids | Q16: B (ANR); Q20: A (ANV) |

### Added on 2026-12-07: a plugin's own cache, a button's name, "Simulation" and an admin's models

CR-0062 (approved by the owner: APP A, APQ A, APR A) brings SDK and data model 1.13.0. The owner's APS A renames what users see in the Simulation workspace, and APW brings an admin's models folder.

| # | Point | The decision | Answer |
|---|---|---|---|
| 25 | **A plugin's own cache** (CR-0062 part 1) | **`PluginContext.cache()` gives each plugin a cache of binary entries** of at most 4 MiB each, which no other plugin sees. It comes from the owner's APK B: `fmv`'s WMS cache size has no upper limit, and the plugin documents bound it to about 300 to 950 MB. **ECore keeps the entries** under `data/cache/`, through the persistence manager, on a worker of their own, so no plugin's documents wait for a cache. **The plugin sets the size;** ECore removes the least recently used entries down to it, and the SDK sets no other limit. **ECore refuses a new entry while the data folder's drive has less than 1 GiB free** (APQ A); the administrator still keeps the size small enough for the drive. **A cache, not a store:** a plugin works without its entries, ECore may lose them, and the copies between the stores (ADR-0068 point 7) leave them out. **This amends ADR-0024 and ADR-0068 point 1 in place** (A4). `fmv` moves its WMS tiles there (F3). M12's WMS tile cache and pre-cached packages may build on it; nothing here decides their plan | CR-0062 CQ1 A, CQ2 A (APP, APQ) |
| 26 | **A button's accessible name** (CR-0062 part 2) | **`ButtonProps.label`,** the button's `aria-label`, as `IconButton`'s `label`; it starts with the visible text. `uav-simulation`'s two "Use selection" buttons (the platform's and the target's) get names of their own (V4) | CR-0062 CQ3 A (APR) |
| 27 | **"Simulation" for "Scenario" in every visible text** (owner APS A) | **Users see "Simulation" where the Simulation workspace said "Scenario":** the menu and its items, the dialogs, the hints and the messages, for example "Export simulation…". **The file is `<name>.emcc-simulation.json`;** old `<name>.emcc-scenario.json` files still import. **Internal names stay,** so that "scenario" stays free for a later milestone's concept: the file's `format` value, the code, the endpoints, `uav-simulation.scenario`, the briefs, the ADRs and this plan. Today users see the word in the simulator's web part and in its server's messages (N5), and in `uav-simulation`'s server messages when a simulation's cameras are imported (V5); the manual follows (G1) | – (APS A) |
| 28 | **An admin's 3D models folder** (owner APW; CR-0063; ADR-0067 point 10) | **ECore reads the admin's models folder at start,** by default `settings/models/` (a setting in `emcc.properties`, AQD A): the admin's GLB models, and a mapping file, `models.json`, from symbols to models, with a strict schema in the data model (AQE A). **An admin's file with a shipped id replaces that model** (AQA). **The mapping adds to the shipped table and wins over it.** An entry keys on the symbol set and the entity (2, 4 or 6 digits) as `ModelTable` reads them, **optionally with the standard identity,** so that a hostile tank can look other than a friendly one. It names an admin's model or a shipped one; the longest entity wins, then a rule with the identity, then the first in the file. **A change applies at the next start,** so the library's values stay fixed while plugins run. **ECore alone reads the folder,** within the reader's per-file limits: 4 MiB and 16,384 triangles a model, with no count or total for the folder (AQF C); `models.json` at most 256 KiB and 1 024 rules (AQH A). Plugins still ask `ModelLibrary.forSymbol`, so `fmv` and `uav-simulation` need no change. A file or entry that breaks a rule is left out and named on the Monitor, and emcc starts. **This amends ADR-0067 in place** (A5) | APW; CR-0063: APZ, AQA, AQB, AQC, AQD A, AQE A, AQF C, AQH A |

### Added on 2026-12-08: certificates in Settings

The owner's AQI ("Both in M11") and AQJ A, in the MCA's session. Point 29 changes accepted ADRs, so it comes through CR-0064 (the ACA's); point 30 needs no CR.

| # | Point | The decision | Answer |
|---|---|---|---|
| 29 | **A certificate import in Settings** (CR-0064) | **An admin picks the files and types the password:** a TLS credential's trust store and key store, or its PEM certificate, key and CA file (ADR-0062), or the HTTPS certificate (ADR-0061). **ECore copies the files into `settings/credentials/`** and writes the store and password lines into `tls-<name>.properties` or `https.properties`, so the password is stored only in that credentials file. **Over HTTPS only,** or over plain HTTP from loopback, for the first HTTPS certificate: a loopback peer address and no forwarded headers, so a request through a reverse proxy is never loopback. **`settings.admin`,** checked on the server. **Checked before anything is written:** the password against the store, the key against its chain, the dates, the sizes, and no environment variable that would win over the file. **The password is never sent back and is in no log.** New files get the folder's narrow permissions, and emcc's account gets write access to the folder. **Replace** after a confirmation, with the previous files kept once as `.previous`. **No restart:** an imported TLS credential serves every new handshake, also through a factory a plugin already holds, and connected links keep the old one until they reconnect; a replaced HTTPS certificate replaces the bundle in place. **The first HTTPS certificate applies at the next start,** which turns plain HTTP off, and the dialog warns of it. **One log line per import:** who, the name, the subject; never the password. **This amends ADR-0036 point 5, ADR-0060 point 3, ADR-0061 points 3 and 6, ADR-0062 point 5 and ADR-0063 point 5 in place** (A6). No SDK change | AQI, AQJ A; CR-0064 CQ1 to CQ4: A (the owner, in the ACA's session) |
| 30 | **A read-only Certificates panel in Settings** | **It lists every installed certificate:** each TLS credential's chain and its trusted CAs, and the HTTPS certificate. **A selected one shows all its properties:** subject, issuer, serial number, validity, the key's algorithm and size, the signature algorithm, the host names and other extensions, the fingerprints, and where it is used. It edits nothing and shows no password or key. The import of point 29 starts from it. `settings.admin`, checked on the server, as for the rest of Settings. No SDK change, no CR | AQI |

## 2. Tasks

**Task ids:**
- A: the ACA;
- C: the CDA;
- D: the PDA;
- K: PCA-mavlink (new);
- V: PCA-uav-simulation;
- F: PCA-fmv;
- N: the other plugins' PCAs;
- T: the ITA;
- E: the ESA;
- S: the SRA;
- G: the UDA;
- U: the UXA;
- B: the MCA's builds;
- O: the owner.

The MCA gives them T-numbers on the board.

| # | Task | Owner | After |
|---|---|---|---|
| A1 | This plan; the overview's M11 row (this branch) | ACA | – |
| A2 | **ADR-0068, the PostgreSQL store** (points 2 to 7): the picture only, emcc without a database, the event table with room for thinning, PostGIS, the default and both copies, write-behind and `STORE_UNAVAILABLE`. It extends ADR-0024 and changes none of its decisions. The overview's section 4.8 follows it | ACA | – |
| A3 | **ADR-0069, the `mavlink` plugin** (points 9 to 16, 23 and 24): its vehicles, the flight model, the saves, the camera's control channel, MAVLink 2, the commands, the telemetry, the transport, the codec, trust and labels, and the simulator's side. **With it, ADR-0059 amended in place:** its context and point 4, for the scenario's cameras (point 20); points 1 and 6, for the "Controlled" mode and `mavlink`'s channel (point 23) | ACA | – |
| A4 | **ADR-0024 and ADR-0068 point 1 amended in place** for plugin caches (point 25; CR-0062 part 1), and this plan's points 25 to 27 | ACA | – |
| A5 | **ADR-0067 amended in place** for an admin's models folder (point 28: its point 10, and points 1, 2, 3 and 9 where they name it), and this plan's point 28 | ACA | – |
| A6 | **CR-0064** (point 29) and the ADR amendments it brings: ADR-0036 point 5, ADR-0060 point 3, ADR-0061 points 3 and 6, ADR-0062 point 5, ADR-0063 point 5; this plan's points 29 and 30; ADR-0068 point 8's tick (the CDA's C1 review, F12) | ACA | – |
| C1 | **Spike S8, M11's part** (section 7), with the CDA's design note for the store: the tables (the event table as point 3 leaves room for thinning), the transactions, the worker's batches, both copies, the failure rule | CDA | E1 |
| C2 | **The PostgreSQL picture store:** the event table and the current state, behind today's `PictureStore` interface. The file store stays the default, and a start without database settings loads no JDBC driver | CDA | A2, C1 |
| C3 | **The copies:** the copy in at the first start against an empty database, and the copy back into an empty file store (point 5) | CDA | C2 |
| C4 | **The database going away** (point 6): start refused, the backlog, `STORE_UNAVAILABLE` past the limit, the Monitor | CDA | C2, D3 |
| C5 | **ALR A:** ECore drops a hidden field's value at start and save, with `settingsConditionHolds` and the form's rule | CDA | – |
| C6 | **The favicon 404, and `Conversions.START_TIMEOUT`'s first start under load.** The MCA saw that once. A longer first wait or a setting is the CDA's call, with PCA-fmv's note | CDA | – |
| C7 | **The keyed hash for MAVLink's signing** (point 17; CR-0061 part 5): `keyedSha256` in ECore's connection tasks' context; the keys' credentials file in `settings/credentials/`, its name and format the CDA's, with its template and ADR-0060's check; a missing key, or one that is not 32 bytes, fails the task's start | CDA | D3 |
| C8 | **The plugin cache in ECore** (point 25; CR-0062 part 1): the entries under `data/cache/` through the persistence manager, on their own worker; the index rebuilt at the start; removal down to the plugin's limit; the 1 GiB drive reserve; `PluginContext.cache()`; the Monitor's line | CDA | D4 |
| C9 | **The admin's models folder in ECore** (point 28; CR-0063; ADR-0067 point 10): the folder's setting, by default `settings/models/`, read at start; the ids, a shipped id replaced, the per-file limits; `models.json` against the schema, and its order with the identity; the faults left out and named; the Monitor's lines; the tests ADR-0067's consequences list | CDA | A5 |
| C10 | **The Certificates panel** (point 30): the list of every installed certificate and a selected one's properties, read-only, in Settings; the server's read-only endpoint under `settings.admin` | CDA | – |
| C11 | **The certificate import** (point 29; CR-0064): the edge's endpoint (HTTPS or loopback, `settings.admin`, the checks, the writes with the narrow permissions, Replace and `.previous`, the log line); ECore's TLS credentials reloaded for new handshakes; a replaced HTTPS bundle in place, the first at the next start; the import dialog in the panel; the tests CR-0064 lists | CDA | CR-0064's approval, A6, C10 |
| D1 | **The briefs** (section 8): `mavlink`'s first, new | PDA | A3 |
| D2 | **The PDA's M11 notes** (point 17): the temp-folder test, ALR A's note | PDA | C5 for ALR A's note |
| D3 | **SDK and data model 1.12.0** (points 17 and 22). It covers: the CR (CR-0061, approved); `Ids.uuidV7()` with its tests, used by `ObjectWriter` and `FakeStore`; `conditionProblem`'s export and `itemColumns`' `@deprecated` tag; `STORE_UNAVAILABLE` in the schema, the Java `ChangeRejection` and the web SDK's model; `TaskContext.keyedSha256` with the test kit's test keys (CR-0061 part 5); the docs (`objects.md`, `model/README.md`); the version step in `server/pom.xml`; the early freeze and the tag `contracts-1.12.0` | PDA | – |
| D4 | **SDK and data model 1.13.0** (points 25 and 26; CR-0062, approved). It covers: the version step first; `Button`'s `label`; `dev.emcc.sdk.cache` with `PluginContext.cache()` and the test kit's `FakeCache`; the docs; the freeze and the tag `contracts-1.13.0` once ECore gives `cache()` | PDA | D3's freeze |
| D5 | **The CR for an admin's models** (point 28): CR-0063, approved, in SDK 1.13.0 (AQG A): `ModelTable.Rule` and `modelId(rules, symbol)`, `ModelLibrary`'s texts and `ids()`'s order, `FakeModelLibrary.rules`, the schema `model-table.schema.json`. No plugin's call changes | PDA | A5 |
| K1 | **The plugin and the risk gate.** It covers: `plugins/mavlink/` from the template, `^1.12.0`, with its module line in `server/pom.xml`; its manifest's connections (no `internet`) and the data type `mavlink.vehicle`; the codec; the link over UDP and TCP; the vehicles as tracks in its locked layers, with the declared field `vehicle`; heartbeat and telemetry. **QGroundControl sees the vehicle and its mode.** If QGroundControl's fly view needs PX4's or ArduPilot's mode numbers, the brief says which emcc copies | PCA-mavlink | D1, D3, E2 |
| K2 | **Flying:** the flight model, arm, take off, go to, altitude and speed, loiter, return home and land; the saves once a second and the restart; a lat ≠ lon test of the codec's degrees × 10⁷ | PCA-mavlink | K1 |
| K3 | **The camera:** Gimbal Protocol v2 and zoom into `uav-simulation.camera-control` items, the gimbal's and camera's telemetry, `VIDEO_STREAM_INFORMATION`. It is built against the brief's interface; its check end to end needs V1 | PCA-mavlink | K1; V1 to check |
| K4 | **Signing, the link's highest classification, handing a vehicle over and taking it back** (point 15), with the web part's Vehicles panel in Simulation | PCA-mavlink | K2; C7 for signing |
| K5 | **Missions,** with their overlay. **First to move to M12** | PCA-mavlink | K2 |
| V1 | **The camera's control channel** (point 23): the kind `uav-simulation.camera-control` in the manifest, the channel it offers, the "Controlled" pointing mode, the count of dropped items; its README, which says today that it declares no channel kind; a lat ≠ lon test of the look-at point | PCA-uav-simulation | D1 |
| V2 | **The cameras in a scenario, `uav-simulation`'s side** (point 20). It provides `uav-simulation.scenario`, exports the cameras' part and imports it with the id map, for "As new" and "Merge". A platform that still exists is kept. Its README documents the interface | PCA-uav-simulation | D1 |
| V3 | **A camera moves to another platform** in its settings (point 21; the web part only) | PCA-uav-simulation | D1 |
| V4 | **The two "Use selection" buttons named** with `Button`'s `label` (point 26), in place of the interim groups; `sdkVersion` `^1.13.0` | PCA-uav-simulation | D4 |
| V5 | **"Simulation" in `uav-simulation`'s messages** (point 27, APS A): the server part's refusals while a simulation's cameras are imported; internal names, `uav-simulation.scenario` and `cameras/scenario` included, unchanged | PCA-uav-simulation | – |
| N1 | **`mavlink`'s vehicles in the simulator** (point 24): "Put on route" refuses them and a route skips them; a scenario neither exports nor deletes them or their layers; their layers do not count for the first layer; the outputs carry them as any symbol (Q21 B) | PCA-simulator | D1 |
| N2 | **The import's progress, and up to 8 requests at a time** (point 19) | PCA-simulator | D1 |
| N3 | **The cameras in a scenario, the simulator's side** (point 20): it `uses` `uav-simulation.scenario`, writes and reads the `cameras` member, moves the format to version 2 and hands over the id map. The manifest's `^1.12.0` comes with N4, so N3 merges after it | PCA-simulator | D1, N4 |
| N4 | **Store ids by the SDK:** `cot` drops its `UuidV7`; `simulator`'s layer and `nvg`'s layer and object ids use `Ids.uuidV7()`; each declares `^1.12.0` (point 22) | PCA-cot, PCA-simulator, PCA-nvg | D3 |
| N5 | **"Simulation" in the simulator's visible texts** (point 27, APS A): the web part's menu, its items, the dialogs, the hints and the messages, and the server part's messages for an import; the file `<name>.emcc-simulation.json`, with old `.emcc-scenario.json` files still imported (a test keeps one); internal names unchanged | PCA-simulator | – |
| F1 | **The "no imagery" count** (M10's carry-over) | PCA-fmv | – |
| F2 | **The faster WMS fetch, EPSG:3857, the cache's size as a setting** | PCA-fmv | D1 |
| F3 | **`fmv`'s WMS tiles in its plugin cache** (point 25): the block documents become cache entries under the same keys; the index document goes; `wms.cacheMegabytes` sets the cache's limit; at the first start on 1.13.0 the old block documents are deleted and the tiles fetched again; `sdkVersion` `^1.13.0` | PCA-fmv | F2, D4, C8 |
| T1 | **Specs.** They cover: **the PostgreSQL store:** a restart keeps the picture; the copy in and the copy back; the database stopped and back; `STORE_UNAVAILABLE` past the limit; a run with no database at all; **MAVLink:** the ITA's own controller flies a `mavlink` vehicle and points `uav-simulation`'s camera; the link's highest classification; unsigned messages dropped; QGroundControl's recorded frames replayed; a vehicle never put on a route, and kept through "As new"; **the kit:** `release/sdk-kit` with the 1.12.0 kit (M10's carry-over: there was no 1.11.0 kit); **the scenarios:** a camera exported and imported "As new" (on the new platform, aiming at the new target); the import's progress to its end; a camera moved to another platform; a simulation exported as `.emcc-simulation.json`, and an old `.emcc-scenario.json` imported; **the plugin cache:** `fmv`'s tiles past the documents' old bound, a lower limit, the drive's reserve; **the admin's models:** an admin's model in `fmv`'s video in place of the shipped one after a restart, a hostile entry's own model, a file over a limit named on the Monitor while emcc starts; **certificates:** a TLS credential imported in Settings and a link using it without a restart; the HTTPS certificate renewed and a new connection getting it; a wrong password refused; an import over plain HTTP from another host refused; the panel listing them | ITA | C2 to C4, C8 to C11, D3, D4, K1 to K5, V1 to V5, N1 to N5, F3, E1, E2 |
| T2 | **The full run on M11's RC, against PostgreSQL**, and the quick run against the file store | ITA | all above |
| E1 | **PostgreSQL with PostGIS as a portable package** (point 7): confirmed to work unpacked and moved first, then built on Windows | ESA | – |
| E2 | **QGroundControl** as an external test service, ready when K1 starts. Its sheet records the owner's approval (ANQ A), and any listening beyond loopback with its date, addresses and reason, as `agents/esa.md` asks | ESA | – |
| S1 | **Security review.** It covers: PostgreSQL: SQL only through parameters, the database role's rights, the credentials file, the copies; MAVLink: `mavlink`'s codec on malformed frames, signing, the keyed hash's keys file and which plugin may name a key (CR-0061, the MCA's note), the TCP listener's bind, no reply to a source address; a camera-control item from another plugin, checked against `uav-simulation`'s schema and size; the plugin cache: keys to file names, and one plugin's entries kept from another's; the admin's models folder: the reader's limits on hostile files, the folder's paths, the mapping file's parser; the certificate import (CR-0064): the endpoint's checks, the stores parsed from hostile files, the password's path end to end (answers, logs, traces, memory), the new files' permissions, and the loopback exception behind a proxy | SRA | C2 to C4, C7 to C9, C11, K1 to K4, V1 |
| G1 | **The manual.** It covers: PostgreSQL in the admin guide: choosing it, the service, both copies, the failure rule, the kept history, and that emcc runs without it; a chapter for `mavlink`: links, vehicles, flying from a ground station, handing over; the camera's "Controlled" mode, and the camera chapter's move to another platform; the Routes chapter: the import's progress, the cameras in a scenario, the vehicles left out; "Simulation" for "Scenario" in what users see (point 27); the Monitor's cache line and `fmv`'s cache size in MB or GB (point 25); the admin's models folder in the Administrators Manual: the folder, the file convention, the mapping file with an example, the identity, the limits, the restart, the Monitor's lines (point 28); certificates in Settings in the Administrators Manual: the panel, the import, the rights it needs, Replace and `.previous`, and links that keep the old credential until they reconnect (points 29 and 30); the [CHECK] marks after O1 | UDA | each task; O1 |
| U1 | **The look:** `mavlink`'s link settings and Vehicles panel, the "Controlled" state in the Cameras panel, the mission overlay, the import's progress, the Certificates panel and the import dialog | UXA | each task |
| B1 | **The release:** the new plugin `mavlink`; the JDBC driver's and MAVLink's definitions' notices; the readme's PostgreSQL part, which says emcc runs without it | MCA | C2, K1 |
| B2 | **The SDK's version step for 1.12.0** (`CLAUDE.md` section 3): the `@emc2/plugin-sdk` pin in every web part's `package.json`, and the lock file | MCA | D3 |
| B3 | **The SDK's version step for 1.13.0:** the pins and the lock file; the tag `contracts-1.13.0` and the SDK kit at the freeze | MCA | D4 |
| B4 | **The service account's write access to `settings/credentials/`** in `tools/procrun.mjs`, and the release's readme (CR-0064) | MCA | CR-0064's approval |
| O1 | **The service checklist** on an M11 RC (ALF C), so the UDA can remove the three [CHECK] marks | owner | an RC |

## 3. The lanes and the longest path

- **PCA-mavlink's lane is about 6 days:** K1 (1.5, with the risk gate), K2 (1.5), K3 (1), K4 (1), K5 (1).
  - The path: the answers → A3 and D1's `mavlink` brief on day 1, with D3's API and the ESA's E2 ready → K1 → K2 → K3 and K4 → K5 → T1 → T2 → the RC.
  - **E2 must be ready when K1 starts,** since K1's risk gate is QGroundControl seeing the vehicle; the ESA builds E1 and E2 on the first days.
  - K4's signing needs the CDA's C7; K1 to K3 do not.
  - If it runs late, K5 (missions) moves to M12 first (owner ANL B), which brings it to about 5 days.
  - **A new plugin costs half a day more** than the same work in `uav-simulation`: the template, the manifest and the module line.
- **The CDA's lane is the longest, about 10.5 days:** C1 (1 day), C2 (1.5), C3 (1), C4 (1), then C5 and C6 (0.5), C7 (0.5), which must be in before K4, C8 (about 1, the PDA's estimate in CR-0062), C9 (about 1), C10 (about 1) and C11 (about 2), the last three the ACA's estimates. The CDA's own estimates replace them.
  - C8 needs D4's API; F3 needs C8.
  - **C9** needs only A5 and no SDK change, and only T1, S1 and G1 wait for it. Its estimate assumes C9 uses the shipped models' reader and coarse version as they are.
  - **C10, then C11:** the panel first, since the import starts from it and needs no CR; C11 waits for CR-0064's approval. Only T1, S1, G1 and U1 wait for them.
  - **With C9 to C11 the CDA's lane is about 4.5 days longer than `mavlink`'s,** so it sets M11's length. C11's estimate assumes the HTTPS bundle can be replaced in place through Spring Boot's bundle registry; where it cannot, CR-0064 lets the new certificate apply at the next start.
  - The path: E1 → C1 → A2 → C2 → C3 and C4 → T1.
  - **E1 must be ready on day 1,** so the ESA confirms the portable package first.
  - C4 needs `STORE_UNAVAILABLE`, which the early freeze brings in the first days (Q20 A).
  - The owner's AND B dropped the other stores, which saves about a day against the plan as proposed; the copy back (ANG B) adds half of it again.
- **PCA-uav-simulation's lane is about 2 days:** V1 (1) first, since K3's check needs it; then V2 and V3 (half a day each).
- **Off the path:**
  - PCA-simulator: N1 (half a day), N2 and N3 (a day). N3 is built against the interface in the brief, so it need not wait for V2;
  - PCA-fmv: F1 and F2, then F3 (half a day) after C8;
  - the PDA: the notes (D2), SDK 1.12.0 (D3, about a day, at the start), SDK 1.13.0 (D4) and the models' CR (D5, an hour or two);
  - PCA-uav-simulation's V4 and V5 and PCA-simulator's N5: an hour or two each;
  - the three PCAs' N4: an hour or two each, after D3;
  - the CDA's C5, C6 and C7.
- **C8 and F3 came with CR-0062** (APP A), C9 with APW, and C10, C11 and B4 with AQI, after the lanes were first set.
- **Why no MAVLink spike:** K1 is the spike. Its first day shows whether QGroundControl accepts the vehicle, before anything else is built on it.

## 4. SDK and data model

- **SDK and data model 1.12.0** (points 17 and 22; owner ANB A and ANR B). The PDA's CR-0061 (approved by the owner: AOQ A to AOS A) holds:
  - `Ids.uuidV7()`;
  - `conditionProblem`'s export;
  - `itemColumns`' `@deprecated` tag;
  - the rejection code `STORE_UNAVAILABLE`. It is in `change-rejection.schema.json`, the Java `ChangeRejection` and the web SDK's model, so the data model goes to 1.12.0 with the SDK. The CR says what a plugin that reads the codes sees;
  - `TaskContext.keyedSha256(key, data)`, for MAVLink's signing (part 5, owner AOS A). ECore hashes with a key from `settings/credentials/`, so the plugin never holds it. It is the secret-prefix SHA-256 that MAVLink 2's signing defines, not HMAC. ECore's side is the CDA's C7. The method is abstract, as frozen in 1.12.0 (tag `contracts-1.12.0`): every task context gives it, ECore's and the test kit's.
- **It is frozen early** (owner ANV A): the PDA puts the API on `integration/sdk-v1.12` on day 1, and freezes it once the five items are in. That is before the PCAs' N4 and the CDA's C4, and well before T2.
- **The plugins that move to it:**
  - `cot`, `simulator` and `nvg` declare `^1.12.0` (N4);
  - the new `mavlink` is built on it.

  Every other plugin keeps its `sdkVersion` and builds against 1.12.0 through the version step (B2 and D3), as `CLAUDE.md` section 3 says.
- **SDK and data model 1.13.0** (points 25 and 26; CR-0062, approved by the owner: APP A to APR A), on `integration/sdk-v1.13`:
  - a plugin's own cache: `dev.emcc.sdk.cache` (`PluginCache`, `CacheResult`), `PluginContext.cache()` and the test kit's `FakeCache`;
  - `ButtonProps.label`, a button's accessible name.

  No schema changes: the data model's version moves with the SDK's. `PluginContext.cache()` throws until ECore gives it (C8), and is abstract from the freeze. `fmv` and `uav-simulation` declare `^1.13.0` (F3, V4); every other plugin builds against it through the version step (B3 and D4).
- **Points 29 and 30 need no SDK change:** `TaskContext.tls` and `sslContext` keep their signatures, and the TLS credential field (SDK 1.9.0) lists the names ECore has, imported ones included.
- **Point 28 needs no new call:** plugins ask `ModelLibrary.forSymbol` as today. CR-0063 (D5, approved; in 1.13.0, AQG A) adds the admin's rules as SDK code, `ModelTable.Rule` and `modelId(rules, symbol)`, the test kit's `FakeModelLibrary.rules`, and the schema `model-table.schema.json` to the data model.
- **Points 19 to 21, 23, 24 and 27 need nothing new:**
  - a plugin's own web service keys and declared channel kinds came with SDK 1.9.0;
  - declared fields came with data model 1.2.0 (ADR-0038);
  - the scenario's format is the simulator's own.
- **No object or layer schema changes:** the event table and the current-state tables are the store's own, not the data model.

## 5. Questions for the owner

The owner answered Q1 to Q20 on 2026-12-06, in the MCA's session (the board, `main` `6e8a27b9`), and Q21, which the rework raised, on 2026-12-07 in the ACA's session (ANW). The table keeps them as asked.

| # | Question | Options | The ACA recommended | The owner's answer |
|---|---|---|---|---|
| Q1 | **Spike S8 in M11**? | **A** M11's half (section 7): persistence at 1 000 changes a second, start-up time, the event table's cost, the migration. The LLM part stays with the data platform. **B** S8 as written, the local LLM included. **C** no spike: the CDA builds and measures as it goes | **A**: B is the data platform, several milestones of work; C risks finding the cost after the design is set | **A** (ANC) |
| Q2 | **Which stores move to PostgreSQL**? | **A** all four of ECore's stores: the picture, plugin documents, users' documents and ECore's configuration. The admin's settings files and credentials stay files. **B** the picture only | **A**: one backup holds everything, and later nodes share one database. A is cut to B first if the CDA's lane runs late | **B** (AND); emcc must still run without any database, to stay portable and slim |
| Q3 | **The event table**? | **A** an append-only event table beside the current state, kept for an admin's retention period (default 7 days), with no history function in M11. **B** the current state only, as the file store compacts. **C** A with no retention limit | **A**: history later without a data migration, at a bounded size. C grows without limit at AIS volumes | **C** (ANE); in M12 a function thins out old data |
| Q4 | **PostGIS in M11**? | **A** the geometry as an indexed `geography` column now, unused by queries in M11. **B** JSON only; PostGIS when the first server query needs it | **A**: geodesic (ADR-0019), cheap now, and later queries need it | **A** (ANF) |
| Q5 | **The default store and the migration**? | **A** the file store stays the default; PostgreSQL by a setting; a one-way copy at the first start against an empty database, with the files left untouched. **B** A, plus a copy back to files. **C** PostgreSQL the default, with the database a requirement of every installation | **A**: the release keeps working without a database. Going back is choosing the file store again | **B** (ANG) |
| Q6 | **When the database goes away**? | **A** start refused if it cannot be reached; while running, work in memory and retry; past a limit (default 100 000 changes or 5 minutes), new changes are refused (`INTERNAL_ERROR`, "storage unavailable") until it is back. **B** keep working and drop what cannot be written, with a warning. **C** stop the server | **A**: nothing lost silently and no unbounded memory; reading and the live picture go on | **A** (ANH); with `STORE_UNAVAILABLE` (ANR B) |
| Q7 | **The ESA's PostgreSQL/PostGIS service**? | **A** approved: PostgreSQL and PostGIS on Windows now, loopback only, versions and licences in the ESA's sheet; on Linux with L1. **B** not yet: M11's store waits | **A**: C1 needs it on day 1 | **Approved** (ANI), as a portable package that moves in a zip, like the portable Keycloak; the ESA confirms it works |
| Q8 | **Where MAVLink lives**? | **A** in `uav-simulation`, which then moves a flown platform, amending ADR-0059 point 2 and ADR-0041 point 7. **A is also the owner's approval that `uav-simulation` marks its moves unsaved** (ADR-0041 point 7). **B** a new plugin `mavlink` that flies its vehicles and points `uav-simulation`'s camera through a channel kind `uav-simulation` declares. **C** the simulator flies, steered by a new `mavlink` plugin over a channel, and `uav-simulation` points the camera | **A**: one plugin knows the vehicle and its gimbal, with no new contract between plugins. B and C split one vehicle over two or three plugins | **B** (ANJ) |
| Q9 | **MAVLink version**? | **A** MAVLink 2 only, with signing. **B** 1 and 2 | **A** | **A** (ANK) |
| Q10 | **What a controller may do**? | **A** guided flight (arm, take off, go to, altitude and speed, loiter, return, land) and the camera (Gimbal v2, zoom). **B** A plus missions (upload and fly a plan). **C** B plus offboard steering by a stream of set points (`SET_POSITION_TARGET_GLOBAL_INT`) | **B**, with missions the first to move to M12. C adds little for a simulated UAV | **B** (ANL) |
| Q11 | **The telemetry**? | **A** what QGroundControl needs to show and fly it: heartbeat, status, position, attitude, speeds, home, gimbal and camera status, and the video stream's address (point 12). **B** A without the video stream's address | **A**: the ground station then shows emcc's video from `fmv` with no setup of its own | **A** (ANM) |
| Q12 | **The transport**? | **A** UDP to an address and port the admin sets, and TCP listening on loopback by default; one per link. **B** A, but UDP replies to the address the controller sent from, as MAVLink usually does; that needs an amendment of ADR-0030. **C** UDP only | **A**: ADR-0030 stands, and QGroundControl works with both | **A** (ANN) |
| Q13 | **The MAVLink library**? | **A** `uav-simulation`'s own codec from the MIT definitions; no dependency. **B** dronefleet/mavlink (MIT, unmaintained; its threads not checked). **C** code generated by mavgen: a CR to allow the LGPL-3.0 generator as a dev-only tool | **A**: about 30 messages, and no licence or thread question | **A** (ANO), now `mavlink`'s own codec |
| Q14 | **Permissions and labels** for a controller? | **A** the link is the trust boundary (point 15): the admin binds vehicles to a link, a user with `run` hands one over and takes it back, signing is required off loopback, and the link has a highest classification. **B** each controller maps to an emcc user by its signing key, and that user's permissions are checked per command | **A**: B needs users for machines and a key-to-user registry; A matches how input links are trusted | **A** (ANP) |
| Q15 | **The test controller**? | **A** QGroundControl as the ESA's service for hand checks, and the ITA's own small Node controller for the specs. **B** QGroundControl only, checked by hand. **C** MAVSDK (BSD-3-Clause) for the specs, run as a separate server program | **A**: automatic specs with no GPL or LGPL tool, and an independent codec | **A** (ANQ) |
| Q16 | **What goes into SDK 1.12.0** besides the UUID generator (point 22, which needs the release)? | **A** the generator only; `conditionProblem` waits; an unavailable store refuses with `INTERNAL_ERROR` and a message. **B** the generator, `conditionProblem`'s export, the `@deprecated` tag and a rejection code `STORE_UNAVAILABLE` | **B**: the release comes anyway, each is a small addition, and `STORE_UNAVAILABLE` lets a plugin tell a database that is away from a fault | **B** (ANR) |
| Q17 | **What else is in M11, and what moves to M12**? | **A** the two priorities, M10's carry-overs, PCA-fmv's three WMS items and points 19 to 21. To M12: Linux, the WMS tile cache and packages, the HLA ADR. **B** A plus Linux, with Linux cut first. **C** everything on the board, with a cut-line | **A**: the CDA is on both PostgreSQL and Linux, and the tile cache still needs its plan | **A** (ANS) |
| Q18 | **The import's progress** (point 19)? | **A** a progress bar and "n of N" in the Import dialog, and up to 8 requests at a time within a step, measured before and after. **B** the progress only, one request at a time as today. **C** an SDK way for a plugin to report progress to the shell | **A**: the bar tells the user it runs; sending several at once shortens the wait itself, in the simulator alone. C is not needed, since the import runs in the web part | **A** (ANT) |
| Q19 | **How a scenario carries the cameras** (point 20)? | **A** `uav-simulation` provides a service key of its own, `uav-simulation.scenario`, and the simulator uses it; format version 2; ADR-0059 amended in place. **B** an SDK key, e.g. `emc2.scenario-part` (cardinality many), that any plugin may provide, so other plugins' state can ride in a scenario too; an addition to SDK 1.12.0, with its CR. **C** the cameras stay in their own file, and its import finds the platforms by name | **A**: no SDK addition, and the two plugins agree through the brief. B is the general form, for when a second plugin needs it. C breaks on equal names and leaves the user two files | **A** (ANU) |
| Q20 | **When SDK 1.12.0 is frozen**? | **A** early: the PDA puts the API on `integration/sdk-v1.12` on day 1, and freezes it once Q16's items are in, before the PCAs' N4 and well before T2. **B** at M11's end, with N4 after the freeze | **A**: the API is one small class; frozen early, the three PCAs switch inside M11 and every test kit run already makes version-7 ids | **A** (ANV) |
| Q21 | **Do the simulator's ground-truth outputs carry `mavlink`'s vehicles** (point 24; raised by the rework)? | **A** no: the simulator leaves them out, so in M11 a flown vehicle reaches no output link. **B** yes, like any symbol in Simulation, only while the simulation runs; a vehicle flown during a pause goes stale at the receivers. **C** `mavlink` chooses ground-truth outputs of its own and sends its vehicles once a second whenever they fly; the simulator leaves them out; about half a day more on the longest lane | **B**: no extra work, and the vehicle goes out on the same outputs as the simulated picture it flies in. C can follow when a flight without a running simulation must be seen outside | **B** (ANW) |

## 6. The ADRs and CRs it needs

| What | Kind | Owner | After |
|---|---|---|---|
| **ADR-0068:** the PostgreSQL store: the picture only, emcc without a database, the event table kept with room for thinning, PostGIS, the default and both copies, write-behind and the failure rule with `STORE_UNAVAILABLE`. It extends ADR-0024; the overview's section 4.8 follows | new ADR | ACA | – (A2) |
| **ADR-0069:** the `mavlink` plugin: its vehicles and flight, its saved moves, the camera's control channel, MAVLink 2, the commands, the telemetry, the transport, the codec, trust and labels, and how its vehicles stand to the simulator's routes and scenarios | new ADR | ACA | – (A3) |
| **ADR-0059, amended in place:** its context and point 4 ("nothing else may depend on it"; cameras "not in the simulator's scenarios"): a scenario carries the cameras through `uav-simulation.scenario`, which the simulator only uses (point 20); point 1: the fifth pointing mode, "Controlled"; and a `mavlink` vehicle keeps flying while the simulation is paused, so a camera on it follows its updates as usual; point 6: `mavlink` sends to `uav-simulation.camera-control`, found at run time, and works without it (point 23). Point 2 stands: `uav-simulation` still only reads objects | amendment | ACA | with A3 |
| **SDK and data model 1.12.0:** `Ids.uuidV7()`, `conditionProblem`'s export, `itemColumns`' tag, `STORE_UNAVAILABLE`, `TaskContext.keyedSha256`. CR-0061, approved by the owner (AOQ A to AOS A) | CR | PDA | – (D3) |
| **SDK and data model 1.13.0:** a plugin's own cache, `Button`'s `label`. CR-0062, approved by the owner (APP A to APR A) | CR | PDA | – (D4) |
| **ADR-0024 and ADR-0068 point 1, amended in place:** plugin caches in what the persistence manager keeps, and in what stays files with PostgreSQL; a cache, not a store (CR-0062 part 1) | amendment | ACA | – (A4) |
| **ADR-0067, amended in place:** an admin's models folder, `settings/models/`, with its mapping file (its point 10; points 1, 2, 3 and 9 where they name it; owner APW) | amendment | ACA | – (A5) |
| **CR-0063, an admin's models folder** (point 28): the rules as SDK code, the test kit's fake, the schema; approved (APZ, AQA, AQB, AQC, AQD A to AQH A) | CR | PDA | A5 (D5) |
| **CR-0064, the certificate import in Settings** (point 29), with **ADR-0036 point 5, ADR-0060 point 3, ADR-0061 points 3 and 6, ADR-0062 point 5 and ADR-0063 point 5 amended in place** | CR and amendments | ACA | – (A6) |
| **The HLA ADR,** when S11's preconditions are met: a second RTI or MAK 5.0.1, the RPR FOM through a SISO account, and the owner's decision on the IEEE grant for shipped code | ADR for M12 | ACA | those |

**Not needed after the answers:**
- ADR-0041 point 7: `mavlink` saves its moves (point 9), and `uav-simulation` moves nothing;
- ADR-0030: no reply to a source address (Q12 A);
- a dev-only licence for mavgen: the codec is `mavlink`'s own (Q13 A).

## 7. Spike S8, M11's part

- **Goal:** whether the PostgreSQL store of points 2 to 6 carries emcc's load on one node, and at what cost, before the design is set.
- **The agent:** the CDA, against the ESA's portable service (E1). Its code ships only if it becomes C2.
- **Pass marks:**
  1. 1 000 changes a second for 10 minutes through write-behind, with the backlog under 1 s and the live picture unaffected. The load is spike S6's simulator load, saved instead of unsaved.
  2. A start with 100 000 objects and 100 layers in under 30 s.
  3. **The event table kept with no limit** (owner ANE C):
     - its size and write time per day at that load, and so the growth a month;
     - a thinning trial on one partition: every second move of an hour deleted, and what it costs. M12's function starts from these figures.
  4. **Both copies:** a file store with M10's demo data copied in and back into an empty file store. The counts are equal, and every object is equal after a restart.
  5. **The database away:** stopped for 1 minute and back, with no change lost and the Monitor DEGRADED meanwhile; and `STORE_UNAVAILABLE` past the limit.
  6. A point where latitude ≠ longitude, stored and read back through the `geography` column unchanged.
  7. The JDBC driver's version, licence and notices checked.
  8. A start with the file store and no database settings, with no JDBC driver loaded.
- **Time box:** one day. At its end the CDA's design note records what was measured.
- **Not in it:** the local LLM, MobilityDB, row-level security and the read-only copy, which stay with the data platform's S8.

## 8. The briefs the PDA writes (D1)

| Brief | What changes |
|---|---|
| `mavlink` (new) | K1 to K5. The brief covers: **the links and their settings:** the transport, the addresses (one UDP socket that sends and receives; the manifest's connections, and no `internet`), the vehicles (system id, name, symbol, label, kind, home), the signing key's name, the highest classification, the video address; **its layers and objects:** the locked layers, the data type `mavlink.vehicle`, the declared field `vehicle`; **the protocol:** the codec's messages; the commands and missions; the telemetry and its rates; **flying:** the flight model and its two kinds; the saves and the restart; **the camera:** the camera-control items it sends; **its web part and permissions:** handing a vehicle over and taking it back, the Vehicles panel, the mission overlay, its permissions; **the Monitor's counts.** It also gets the risk gate's mode numbers once K1 reports them |
| `uav-simulation` | V1: the kind `uav-simulation.camera-control` and its payload schema, the channel it offers, the "Controlled" pointing mode, and the README's line that it declares no channel kind. V2 and V3: the `uav-simulation.scenario` interface (export; import with the id map, "As new" and "Merge", a platform that still exists kept) and the camera's platform field. V4: `label` on the two "Use selection" buttons (function 34). V5: "Simulation" in the import's messages |
| `simulator` | N1: `mavlink`'s vehicles (by its field `vehicle`) are never put on a route or moved by one, and a scenario neither exports nor deletes them or their layers; their layers do not count for the first layer; the ground-truth outputs carry them as any symbol in Simulation (Q21 B). N2: the import's progress and its requests at a time. N3: the `cameras` member, format version 2, the id map handed over (function 32 changes). N4: its layer id by `Ids.uuidV7()`, `^1.12.0`. N5: "Simulation" in the visible texts, the new file name, old files still imported |
| `cot`, `nvg` | N4: store ids by `Ids.uuidV7()`, `^1.12.0` |
| `fmv` | F1 and F2: the "no imagery" count, the faster fetch, EPSG:3857 (tested with a point where latitude ≠ longitude), the cache's size as a setting. F3: the tiles in the plugin cache (CR-0062; the brief's section 13) |

## 9. The first prompt for each lane

The owner has answered section 5; the MCA relays them. Each lane works from `integration/sdk-v1.12`, writes its handover last, and reports to the MCA. The ACA's A2 and A3 come first, on day 1.

```
[MCA → PDA] M11 (docs/architecture/m11-plan.md, sections 4 and 8): D3 first, the CR for SDK and
data model 1.12.0 with its four items (Ids.uuidV7(), conditionProblem's export, itemColumns'
@deprecated tag, STORE_UNAVAILABLE); after its approval, the code on integration/sdk-v1.12 from
day 1, frozen as soon as the four are in (owner ANV A), with the version step in server/pom.xml.
Beside it D1: the new mavlink brief first (after ADR-0069), then uav-simulation's (the
camera-control kind and "Controlled" first), simulator's, cot's, nvg's and fmv's. Then D2.
```

```
[MCA → CDA] M11 (docs/architecture/m11-plan.md, sections 1, 2 and 7): C1 first, spike S8's
persistence half against the ESA's portable PostgreSQL (E1), with your design note: the tables (the
event table kept forever, with room for M12's thinning as point 3 says), the transactions, the
batches, both copies, the failure rule. Then C2 (ADR-0068; the picture only, and emcc still runs
with no database), C3 (the copy in and the copy back) and C4 (the database going away, with
STORE_UNAVAILABLE from SDK 1.12.0). C5 (ALR A) and C6 (the favicon, START_TIMEOUT) fit between.
```

```
[MCA → PCA-mavlink] You are PCA-mavlink, a new role for a new plugin. Read CLAUDE.md, agents/pca.md,
ADR-0069 and your brief docs/plugins/briefs/mavlink.md (the PDA's, D1). Make plugins/mavlink/ from
plugins/_template (sdkVersion ^1.12.0, once D3's API is on integration/sdk-v1.12; the manifest's
connections (no internet) and the data type mavlink.vehicle; add your one module line to server/pom.xml). K1 first, the
risk gate: the codec from MAVLink's MIT common.xml (no mavgen, no MAVLink package), the link over
UDP and TCP inside connection tasks, your vehicles as tracks in your locked layers with the declared
field "vehicle", heartbeat and telemetry, until the ESA's QGroundControl sees a vehicle and its mode;
report the mode numbers it needs. Then K2, K3 (against uav-simulation.camera-control), K4, and K5
last (missions, the first to move to M12 if the lane runs late).
```

```
[MCA → PCA-uav-simulation] M11 (docs/architecture/m11-plan.md, points 20, 21 and 23): V1 first,
since PCA-mavlink's K3 needs it: declare the channel kind uav-simulation.camera-control, offer one
channel that takes it, and add the "Controlled" pointing mode, as your brief says (D1); test the
look-at point with latitude ≠ longitude. Then V2, the cameras in a scenario through
uav-simulation.scenario (a platform that still exists is kept), and V3, a camera moved to another
platform.
```

```
[MCA → PCA-simulator] M11 (docs/architecture/m11-plan.md, points 19, 20, 22 and 24): N4 first, once
SDK 1.12.0's Ids.uuidV7() is on integration/sdk-v1.12 (your layer id; ^1.12.0). Then N1 (mavlink's
vehicles: "Put on route" refuses them, a route skips them, a scenario neither exports nor deletes
them or their layers, their layers do not count for the first layer, the outputs carry them as any
symbol, Q21 B), N2 (the import's progress, up to 8 requests at a time within a step,
measured on a 100-object scenario before and after) and N3 (the cameras member through
uav-simulation.scenario, format version 2), after N4.
```

```
[MCA → PCA-cot, PCA-nvg] M11, N4: once SDK 1.12.0's Ids.uuidV7() is on integration/sdk-v1.12, make
the store's ids with it (cot: drop your own UuidV7; nvg: the links' layer ids and the sync plan's
object ids) and declare ^1.12.0. Your brief's line is the PDA's.
```

```
[MCA → PCA-fmv] M11: F1, the "no imagery" count, now. F2 (the faster WMS fetch, EPSG:3857 tested
with a point where latitude ≠ longitude, the WMS cache's size as a setting) after your brief's M11
part (D1).
```

```
[MCA → ESA] M11, E1 (owner ANI; docs/architecture/m11-plan.md, point 7): PostgreSQL with PostGIS as
a portable package that moves in a zip, like your portable Keycloak: PostgreSQL's Windows binaries
zip and PostGIS's bundle for that version, a data folder of its own, start, stop, status and logs
commands, loopback only, an emcc database and a role that owns only it, the credentials in your
credentials folder, the exact versions and licences in the sheet. Confirm first that it works
unpacked and moved to another folder; if PostGIS needs an installer, say so before going on. The
CDA needs it on day 1. E2, QGroundControl (owner ANQ A), must be ready when PCA-mavlink starts K1,
so build it beside E1; record in its sheet the owner's approval and any listening beyond loopback.
```

```
[MCA → ITA] M11 (docs/architecture/m11-plan.md, T1 and T2): T1's specs as their tasks merge. The
PostgreSQL store, a run with no database included. Your own small MAVLink controller in Node,
written from MAVLink's MIT definitions with no MAVLink package, flying a mavlink vehicle and
pointing uav-simulation's camera, with the frames the hand check records from QGroundControl
replayed. The 1.12.0 kit in release/sdk-kit. The scenarios' cameras and progress. T2 on M11's RC,
against PostgreSQL, and the quick run against the file store.
```

```
[MCA → UDA, UXA] M11: G1 and U1 follow each task as it merges (docs/architecture/m11-plan.md,
section 2). UDA: PostgreSQL in the admin guide, a chapter for mavlink, the camera's "Controlled"
mode, the Routes chapter's progress and cameras; the [CHECK] marks after the owner's O1. UXA:
mavlink's link settings and Vehicles panel, the "Controlled" state, the mission overlay, the
import's progress.
```

The SRA's S1 is asked for when its tasks are merged. The MCA's B2 follows D3's version step, and the owner's O1 needs an M11 RC.
