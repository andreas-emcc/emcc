# ADR-0067: 3D models of simulated tracks in the simulated camera, from a model library in ECore

- Status: Accepted (owner, AHK A, 2026-11-24; proposed by the ACA the same day after spike S12, and reworked after the owner's answers: Q1 A, AGY; Q2 A, AGZ; Q4 A, AHB; Q5 B, AHC; Q6 A, AHD; Q3's question, AHA; then AHF, AHG, AHH and AHI). **Amended in place** for an admin's models folder in M11: point 10, and points 1, 2, 3 and 9 where they name it (owner APW, 2026-12-07); point 10 brought in line with **CR-0063** as approved (owner, 2026-12-07 and 2026-12-08: APZ, AQA, AQB, AQC, AQD A, AQE A, AQF C, AQH A), after the UDA found the two apart (2026-12-09)
- Date: 2026-11-24
- Deciders: Owner (advised by the ACA)
- Extends: ADR-0058 point 5 (what the video shows) and point 2 (ST 0102 from the camera track's label: point 6 raises it with the tracks drawn), ADR-0059 points 1 and 7 (`uav-simulation`'s poses, `fmv`'s rendering), ADR-0066 point 1 (the degraded camera), ADR-0037 point 8 (the release limit)

## Context
The simulated camera's video shows a static scene: the orthophoto draped over the terrain, with no moving objects. ADR-0058 point 5 says "Both may come later".
- **The owner's wish** (2026-11-24): "I want to be able to see the simulated tracks in the FMV". The simulator's objects should be drawn into the video as 3D models, at the right place.
- **Spike S12** (`spikes/s12-fmv-models/README.md`, the ACA, 2026-11-24; the owner, AGW A and AGX A) drew CC0 models into `fmv`'s own rendered picture, over the WGS84 ellipsoid: a tank, a truck and a helicopter.
  - **The place:** every model lands on the ground point it stands on within 0.36 px (0.32 m at 0.87 m a pixel). The KLV frame centre agrees with the exact point to 1 mm.
  - **The depth and the near plane:** models hide each other in the right order, and the near plane clips cleanly.
  - **The look:** the models take the ground's haze and the degraded camera's look.
  - **The cost:** about 2 ms a 720p frame for a few models at a few kilometres. The worst case, one model filling the frame, costs about a third of the ground's time.

**The owner's answers to the spike's questions** (2026-11-24):
- **Q1 A (AGY):** the simulated tracks in Simulation, except the camera's own platform, each mapped to a model, in view and within 20 km;
- **Q2 A (AGZ):** a fixed table from the symbol set and the entity;
- **Q4 A (AHB):** `uav-simulation` picks the tracks and puts them in the pose, and `fmv` maps and draws them;
- **Q5 B (AHC):** every track is drawn, and the frame's label (ST 0102) is raised to the highest label drawn;
- **Q6 A (AHD):** `fmv` writes ST 0601's corner tags 26 to 33 with this feature;
- **Q3, the owner's question instead of an answer (AHA):** "We eventually will have a 3d-view in the map that will use the same models. Where are the models best placed so they can be shared?"

**And the owner's answers after them** (2026-11-24, in the ACA's session):
- **the release limit (AHF):** a track above the link's limit is left out, so the frame's label never passes the limit;
- **the SDK step (AHG):** the model library comes as SDK 1.11.0, within M10, after 1.10.0's freeze;
- **the library's contents (AHH):** shipped models only for now, plus a fixed-wing fighter for diversity. An admin's models folder, and the mechanisms around it, come in M11;
- **the fighter (AHI):** no CC0 fighter was found as GLB or OBJ, so the fighter is our own model, released as CC0 (the spike's `make_fighter.py`).

**And after M10-RC1** (2026-11-29): the owner saw the models in the video with jagged edges, flickering as they or the camera moved, and floating with no shadow. The owner decided:
- **AKF A:** smooth edges, less flicker, and a fixed soft shadow under ground models, in M10;
- **AKG A:** the models are lit by a light fixed relative to the camera, the same light as the shadow's, instead of a fixed sun.

What the system already has:
- **`uav-simulation`** keeps a record of every `core.symbol` in the Simulation workspace: its position, `direction`, `speed`, name and label. It extrapolates its platform and target to each frame's time with the SDK's geodesy (its brief, functions 3 and 5).
- **The pose** is the kind `fmv.camera-pose`, which `fmv` declares (CR-0048 point 4, CR-0049). It is not an SDK type.
- **`fmv`** renders on its compute tasks (ADR-0064). It writes ST 0102 from the camera track's label, and its output link has a highest classification (ADR-0037 point 8).
- **Plugins depend only on the SDKs** (ADR-0002), so a model that two plugins share cannot live inside either of them.

## Decision
1. **A model library in ECore, read through the Java SDK** (Q3, AHA; SDK 1.11.0):
   - **ECore holds the models and answers for the table:**
     - the shipped 3D models; the shipped table from symbols to models is the SDK's `ModelTable`, which ECore's library uses (point 3, CR-0059);
     - the shipped models are in ECore's own resources, and an admin's come from a folder that ECore alone reads (point 10), so there is no file I/O by a plugin;
     - **one convention for every file:** glTF 2.0 binary (GLB), Y up, the front towards +Z, metres, standing on y = 0 and centred on the footprint. The CDA converts the downloaded files to it once, with a script beside the library, and records the originals' hashes;
   - **the Java SDK's call:** a plugin's server part asks the library:
     - for the model of a SIDC, if any;
     - for a model's mesh: flat triangles in metres, a colour per triangle (linear RGB), and a coarse version for when it is small;
     - for the GLB file itself, read-only, for a later web part.

     So the GLB reader is ECore's alone, and no plugin parses model files. The PDA names the calls in the CR;
   - **no permission:** the models and the table are not sensitive, and reading them changes nothing;
   - **later, with the map's 3D view:**
     - the emcc server serves the same files and table to the browser, offline (ADR-0030), with a web SDK call. They are already in ECore, so nothing moves;
     - that comes with the 3D view's own CR, not in 1.11.0.
2. **The shipped models** (AHH, AHI):

   | Model | Author | Licence |
   |---|---|---|
   | Tank | Quaternius (via poly.pizza) | CC0 |
   | Truck (a delivery truck) | Quaternius (via poly.pizza) | CC0 |
   | Helicopter | kazuma (via poly.pizza) | CC0 |
   | Fighter (a generic delta-wing jet) | emcc's own, the spike's `make_fighter.py` | CC0 1.0 |

   - **The licences:** each is checked on its author's own page where there is one, for example Quaternius's site, before it ships. That page and the file's hash go into the third-party notices. CC0 is allowed for shipped code (`CLAUDE.md` section 4).
     - **As found (2026-11-28, owner AJN A; the spike's README has each source and date):** Quaternius's site gives a licence per kit, CC0 or the new QAL (2026-08-28). The tank's Animated Tanks Pack (2019) and the truck's Zombie Apocalypse Kit (2024) show CC0, and did so in archived copies: the tank's in 2021, the truck's in 2024. Kazuma has no page of their own, so the helicopter rests on poly.pizza alone: its page, kazuma's upload, has said CC0 since 2022. **The owner keeps all three** as CC0 (2026-11-28, in the ACA's session): the tank and the truck on their kit pages, and the helicopter on kazuma's poly.pizza upload. The third-party notices name those pages, the archived copies and the files' hashes.
   - **The size:** about 1.33 MB in all.
   - **An admin's models folder comes in M11** (AHH; APW): point 10. Until then the library holds the shipped models only.
3. **One table, the SDK's code, used by the library** (Q2 A, AGZ, with the fighter; CR-0059), so that the camera and a later 3D map view draw the same model for the same symbol:
   - armour and tanks (land units and land equipment) to the tank;
   - wheeled vehicles and trucks to the truck;
   - rotary-wing aircraft to the helicopter;
   - fixed-wing fighters to the fighter;
   - any other symbol gets no model.

   **The shipped table is the SDK's own code** (`ModelTable`, CR-0059, owner AHQ A), which ECore's library uses, so the library and the test kit cannot disagree. An admin's rules sit on top of it and win over it (point 10); their order is the SDK's code too (`ModelTable.Rule`, CR-0063 part 2). CR-0059 fixes its entries by symbol set and entity.
4. **`uav-simulation` puts the tracks in the pose** (Q1 A, Q4 A):
   - **the member:** a new optional `objects` member of `fmv.camera-pose`. For each track it gives the object's id, its SIDC, its position and height (m HAE; none for a ground track), its heading (its `direction`) and its label;
   - **which tracks:**
     - the `core.symbol` objects in Simulation, except the camera's own platform;
     - each has a model in the library's table, lies **in the camera's field of view, widened by the angle its model's length subtends** (owner U12 A, AHZ, 2026-11-24: not the ground footprint, so that an aircraft in the picture is kept; for a ground track on flat ground the two are the same test), and lies within 20 km of the camera;
     - nearest first, at most 32;
   - **when:** each track is extrapolated to the frame's time, as the platform is, so that a model moves smoothly between the simulator's ticks;
   - **no SDK change for the pose.** The kind's schema is `fmv`'s, in its manifest. A pose without `objects` draws as today.
5. **`fmv` draws the models**, in its compute task, from the same pose and geometry as the ground:
   - **the order:** after the ground, the ground tracks' shadows, then the models, and before the overlay, the bit errors and the encoder. For the degraded camera the shadows and the models go into its half-size picture before the contrast and colour cut, so that they degrade as the ground does;
   - **the geometry:**
     - each model stands at its track's position and heading, in the local frame at the track;
     - an air track flies at its height;
     - a ground track stands at the terrain's height at its position, `fmv`'s own look-up, else at 0 m HAE (O5);
   - **the light** (AKG A, 2026-11-29): one direction, fixed relative to the camera, so that it looks the same however the camera turns. It shines from above, from the right of the model and from its far side, away from the camera, as the camera sees it, so that a model's shadow falls to its left and towards the camera. The brief fixes its angles. It lights the models' faces and casts the shadows, so the lit side and the shadow always agree;
   - **the shadow** (AKF A, 2026-11-29), for **ground tracks only**:
     - the model's **coarse version** projected flat along the light onto the ground at the track: the horizontal plane at the track's ground height. **A small model's shadow is its box's** instead; the brief fixes the size below which that holds (AKO, 2026-11-29: a shadow is soft and dark, so the coarse version's outline is enough, and it keeps the cost of 32 models within the frame period);
     - the ground darkened there, with a soft edge. The brief fixes how dark and how soft;
     - drawn after the ground and before the models, and **not depth-tested against the terrain**, as the terrain does not hide a model either (point 9). Models are drawn over shadows;
     - an air track casts no shadow;
   - **the drawing:**
     - a near plane 0.5 m in front of the lens, and a depth buffer between the models;
     - one colour per triangle, lit by the light above, then the ground's haze at the triangle's distance;
     - **smooth edges** (AKF A): several samples per pixel at a model's edges, and an edge pixel blended with what lies behind it (the ground, its shadow or a farther model) by the share of its samples that the model covers. The brief fixes the number of samples;
     - **the models' softness** (AKT A, 2026-11-30): the models' layer, their colour and their cover, is blurred before it is blended into the picture, so that the models are no sharper than the video around them. The strength is a camera's setting in `uav-simulation`, sent in the pose (`fmv`'s pose kind, no SDK change) and scaled with the frame's width; a pose without it draws as before, with no blur. It applies to the models only: the shadows keep their own soft edge. The brief fixes the field and its values;
     - the library's coarse version when a model is under 64 px long, **with a margin either side of 64 px** (AKF A): a model drawn coarse changes to the full version only above 64 px plus the margin, and back only below 64 px less it, so that a model near 64 px does not toggle between them. The task keeps each track's last version by the object's id, as data it owns (ADR-0064 point 3). The brief fixes the margin;
   - **the collision rule:** no model is drawn whose box holds the camera;
   - **the limits:** at most 32 models a frame. The Monitor counts the models drawn, the tracks left out by the release limit or the classification order (point 6), and the drawing's time per frame, next to the ground's.
6. **The label: every track is drawn, and the frame's label rises with them** (Q5 B, AHC; the release limit, AHF):
   - **the release limit first:** a track whose classification is above the output link's highest classification (ADR-0037 point 8) is **left out of the picture** and counted. So a frame's label never passes the link's limit, and the video keeps flowing. A camera whose own track is above the limit is still not sent, as today;
   - **the frame's ST 0102 classification** is the highest of the camera track's and the drawn tracks' classifications, by the order of classifications in configuration (ADR-0031). It can change from frame to frame, as a track enters or leaves the picture;
   - **what is not combined:** only the classification is raised. The classifying country and the other ST 0102 items stay the camera track's, since labels have no order beyond their classification (ADR-0020's alternatives);
   - **a track that cannot be placed in that order** (another policy, or a classification the order lacks) is left out and counted, as above the limit.
7. **ST 0601's corner tags** (Q6 A, AHD): `fmv` writes the four corners where the frame's corner rays meet the ground. It uses the same search as the frame centre: on the ellipsoid in the spike, which agreed to under 1 cm, and on the terrain where there is one.
   - **The tags:** by default tags 26 to 33, the offset corner latitudes and longitudes, relative to the frame centre (tags 23 and 24); the full corners 82 to 89 beyond their range, below.
   - **A corner off the earth,** above the horizon, is sent as the item's "N/A (Off-Earth)" value, as ST 0601 requires (CR-0059, TQ2, owner AHS A).
   - **The range:** the offset tags 26 to 33 when all four corners fit their ±0.075°, else the full corners, tags 82 to 89, instead (CR-0059, TQ1, owner AHR A). A corner off the earth does not count as out of the range; with the frame centre off the earth the corners on the ground go in 82 to 89, as the offsets then have no base (CR-0059 part 5).
8. **The order of the work, within M10** (AHG):
   - **the PDA's CR for SDK 1.11.0:** the library's calls and the test kit's fake library, the table's entries, and `objects` in `fmv`'s pose kind (`fmv`'s manifest, the PDA's brief);
   - **the CDA:** ECore's library, the converted files, the mesh and the coarse versions;
   - **then the PCAs:** PCA-uav-simulation sends `objects`, and PCA-fmv draws them, raises the label and writes the corner tags.

   1.10.0 freezes first, as planned.
9. **Not in this version:**
   - an admin's models folder (M11: point 10);
   - the browser serving and a web SDK call (they come with the 3D view);
   - terrain hiding a model (the ground's own occlusion is not handled either, ADR-0058 point 5);
   - moving parts and lights;
   - a shadow for an air track, and a shadow that follows the terrain's relief or is hidden by it (point 5's shadow lies on a flat plane at the track);
   - real (non-simulated) tracks.

10. **An admin's models folder** (M11; owner APW, 2026-12-07, as AHH said; **CR-0063**, approved by the owner: APZ, AQA, AQB, AQC, AQD A, AQE A, AQF C, AQH A):
   - **The folder** (AQD A, APZ): one folder whose path the admin sets in `settings/emcc.properties` (the key is the CDA's), by default `settings/models/` in the installation, beside the admin's other files.
     - **After ADR-0049 point 4's rules, by analogy** (they are written for a plugin's declared folder): the path comes only from the admin's settings, never from a request, a message or an object; ECore only reads it, and only the `*.glb` files and `models.json` directly in it, no subfolders; every path is resolved, symbolic links included, and checked to lie in the folder before it is opened;
     - **ECore alone reads it** (point 1): no plugin sees the folder or the rules. A plugin asks `ModelLibrary.forSymbol`, as today, and gets the admin's models without a change;
     - **no folder, or an empty one,** gives the shipped models and table only, with no error;
     - **not in the settings export** (ADR-0065), which holds what ECore stores. The admin copies the folder, as `settings/emcc.properties`.
   - **A model is one GLB file, `<id>.glb`:**
     - **the id** follows `Model3d`'s rule: lower-case words joined by `-`, at most 32 characters. A file whose name is not a valid id is refused;
     - **an admin's file with a shipped id replaces that shipped model** (AQA, CR-0063 CQ2 A), for example `tank.glb`;
     - **point 1's convention:** Y up, the front towards +Z, metres, standing on y = 0, centred on the footprint. ECore does not scale or turn a file; the Monitor shows each model's length, width and height, so a wrong scale shows at once, and the Administrators Manual says how to export such a file;
     - ECore makes the full and coarse versions as for the shipped files. `glb(id)` gives the admin's file as it is; `ids()` gives the shipped ids in their order, then the admin's new ids by name, and a file with a shipped id keeps that id's place.
   - **The mapping file is `models.json` in the folder,** with a strict schema in the data model, `model/schemas/model-table.schema.json` (AQE A), so a misspelt member is an error. It has a `version` (1; a newer one is refused whole) and 0 to 1 024 rules in `symbols`. Each rule has:
     - `symbolSet`: digits 5 and 6 of an APP-6D or APP-6E symbol, as `ModelTable` reads them;
     - `entity`: 2, 4 or 6 digits, a prefix of digits 11 to 16 (the entity, then its type, then its subtype), as `ModelTable`'s own entries do;
     - **`identity`, optionally** (AQB, CR-0063 CQ3 C): 1 to 7 distinct standard identities, each digit 4's `0` to `6`, so that, for example, suspect and hostile armour can have a model of its own. A rule without it matches every identity;
     - `model`: a model id, the admin's or a shipped one;
     - `comment`, optionally, for the admin.

     APP-6B symbols get no model, as in `ModelTable`.
   - **Which rule wins** (AQA, CR-0063 CQ2 A: the admin's rules on top of the shipped table, winning on a conflict):
     - the admin's rules first; the shipped table (point 3) only for a symbol that no admin rule matches;
     - among the admin's rules, the longest `entity` first; at the same length, a rule with `identity` before one without; then the first in the file;
     - the order is the SDK's code, `ModelTable.Rule` and `ModelTable.modelId(rules, symbol)`, which ECore and the test kit's `FakeModelLibrary` both use (CR-0063 parts 2 and 3);
     - **no `models.json`:** the table is the shipped one, so the admin's models are used only where they replace a shipped id.
   - **The limits** (AQF C, AQH A): **each file by the reader's per-file limits**, the same as for the shipped files: 4 MiB, read with that cap; 16,384 triangles (`Mesh.MAX_TRIANGLES`); the reader's limits on the JSON, the items, the nodes and the textures; every buffer and image inside the GLB. **No count and no total for the folder:** the number of models does not slow a frame, only the models in view do, and the admin keeps the folder within the server's memory, which the Monitor's line shows. `models.json` keeps a limit of its own, 256 KiB and 1 024 rules. The SRA checks the per-file limits (AHH).
   - **A fault leaves emcc running:**
     - a GLB file that is refused (a limit, malformed, a bad name, outside the folder) is left out; if its id is a shipped one, the shipped model stays;
     - a rule that names a model the library does not have is left out, and the others stay;
     - a `models.json` that is not JSON, over its limit, against the schema or of a newer version is refused whole: the shipped table only, and the admin's models stay in the library;
     - a missing or unreadable folder gives the shipped library only.

     Each is logged and shown on the Monitor, and emcc starts.
   - **At restart** (AQC, CR-0063 CQ4 A): ECore reads the folder once at start, before any plugin starts, as it reads the shipped models. A change applies at the next start. So the SDK's promise stays: every call is a look-up in memory of fixed values (point 1).
   - **The Monitor's "3D models" line:** how many shipped and admin's models and rules the library holds, their files' bytes together, each model's size, each refused file or rule with its reason, the folder's path and the time it was read.
   - **No permission** for reading, as point 1 says. Writing the folder is the admin's, on the server's file system.
   - **Not emcc's to ship:** the admin's models are not shipped, so they go in no third-party notice.
   - **`fmv` and `uav-simulation` see only `forSymbol`'s answers,** so neither changes. A model at the reader's limits may cost `fmv` more than the shipped ones, which point 5's cost was measured with; the Monitor's drawing time per frame shows it, and the coarse version still applies below 64 px.

## Alternatives considered
- **The models inside `fmv`** (Q3 A as first proposed): the simplest for M10, but a later 3D map view could not use them. Plugins depend only on the SDKs, so the models would have to move.
- **`fmv` now, the library in M11** (AHG's other option): the feature sooner, but built twice. The owner chose the library in M10.
- **The models in the SDK's jars** (the Java SDK and the web SDK, each with a copy): no ECore change, but two copies of every model in every plugin that uses them, and no place for an admin's folder in M11.
- **A plugin that holds the models, over a channel:** plugin-to-plugin traffic for large binary files, and a dependency on a plugin being installed.
- **`fmv` subscribes to the objects itself** (Q4 B): a second plugin reading Simulation, and `fmv`, a protocol plugin, would learn the store.
- **Every object of a mapped kind, real tracks included** (Q1 B): the video would show live objects, as no real sensor does from a simulated platform.
- **A track drawn only when the frame's label dominates it** (Q5 A, the ACA's first recommendation): a fixed label for the video, but a higher track would never show. The owner chose B.
- **A frame raised above the link's limit is not sent** (AHF's other option): the video would stop whenever such a track is in view.
- **Combining whole labels** (country, categories): labels have no order beyond their classification, so the result would not always be defined (ADR-0020).

- **A fixed folder `settings/models/`, or one under `data/`** (CR-0063 CQ1's other options): a fixed folder cannot be shared by several servers, and `data/` holds what emcc writes itself. The owner chose a path set in `settings/emcc.properties`, by default `settings/models/` (AQD A).
- **The admin's file replacing the shipped table, or the shipped table winning over it:** the first loses the shipped mapping whenever a file exists, and the second never lets an admin change it. The owner chose a file that adds and wins.
- **A key without the identity** (CR-0063 CQ3 A), or the full SIDC with wildcards (CQ3 B): the first gives the same model for friend and hostile, the second makes long rules and a key unlike the shipped table's. The owner chose the shipped key with an optional identity (AQB).
- **A change applied at once, by a reload action or a watched folder:** the library's fixed values would change while plugins run, with more work for the CDA and the PDA. The owner chose a restart.
- **A count and a total for the folder** (64 models and 64 MiB, CR-0063 CQ6 A): a bound on the heap, but the number of models does not slow a frame. The owner chose only the reader's per-file limits (AQF C).
- **Shipped ids reserved,** so that a shipped id means the same model on every server: the owner chose that an admin's file with a shipped id replaces it (AQA).

## Consequences
- **PDA:**
  - the CR for SDK 1.11.0 (point 8): the library's calls, the test kit's fake library, and the table's entries;
  - the briefs:
    - **`fmv`:** `objects` in the pose kind, the drawing (with the light's angles, the shadow's darkness and softness, the edge samples and the coarse version's margin, AKF A and AKG A; the size below which a shadow is the box's, and the drawing's other savings, AKO; the models' softness, AKT A), the label rule, the corner tags and the Monitor's counts;
    - **`uav-simulation`:** picking and extrapolating the tracks, and the camera's model softness in the pose (AKT A);
  - how `fmv`'s input side and emcc's FMV window treat an ST 0102 classification that changes between frames.
- **CDA:** the library in ECore: the four files in one convention, the GLB reader, the meshes and the coarse versions, and its answer for a symbol through the SDK's `ModelTable` (whose own tests are the PDA's, CR-0059). Tests:
  - every shipped model loads;
  - the library's answer for a symbol is `ModelTable`'s;
  - the reader refuses a file that breaks its limits.
- **PCA-uav-simulation:** the `objects` member, with its filter, its order, its cap and the extrapolation. A test that latitude ≠ longitude survives it.
- **PCA-fmv:** the drawing, the label rule, the corner tags and the counts. Tests:
  - a model at a track's position lands on that ground point within 1 px;
  - the depth order;
  - the near plane and the collision rule;
  - a ground track's shadow falls to the model's left and towards the camera, on the side opposite its lit faces, whatever the camera's heading; an air track has none;
  - an edge pixel half covered by a model is a blend of the model and the ground;
  - a model whose length moves back and forth across 64 px by less than the margin keeps its version;
  - a track above the link's limit is left out;
  - the frame's classification is the highest drawn;
  - the corners against an exact ray–ellipsoid point;
  - the cost with the cap's 32 models, with their shadows and smooth edges.
- **ITA:** live, a simulator track in View and its model in emcc's FMV window at the same place, with the camera tracking that object: the model at the frame's centre, where the KLV's frame centre is. And a higher track entering the view raises the frame's classification, and a ground model shows its shadow.
- **MCA:** the four models in the third-party notices, with the licence pages and hashes.
- **SRA:** the label rule and the release limit, and the library's reader.
- **UDA:** the manual's camera section.
- **M11, the admin's models folder (point 10; CR-0063):**
  - **PDA:** CR-0063's SDK and data model parts in 1.13.0 (AQG A): `ModelTable.Rule` and `modelId(rules, symbol)`, `ModelLibrary`'s texts and `ids()`'s order, `FakeModelLibrary.rules`, and the schema `model-table.schema.json`. No plugin's call changes;
  - **CDA:** the folder in ECore's library: the setting, the ids and shipped-id replacement, the per-file limits, `models.json` against the schema, the faults, the Monitor's line. Tests:
    - an admin's model loads and is given for its symbol over the shipped table;
    - a file with a shipped id replaces that model, and a refused one leaves the shipped model in place;
    - a rule with an identity wins over one without at the same length, and a longer entity over a shorter;
    - a file over a limit, a bad name, a path outside the folder and a `models.json` against the schema are refused, and emcc still starts;
    - with no folder, every answer is `ModelTable`'s;
  - **SRA:** the reader's limits on hostile files, the folder's paths and the mapping file's parser;
  - **UDA:** the Administrators Manual: the folder and its setting, the convention, replacing a shipped model, the mapping file with an example, the identity, the limits, the restart and the Monitor's line;
  - **ITA:** an admin's model mapped to a symbol shows in `fmv`'s video in place of the shipped one after a restart; a hostile entry gives a hostile track its own model; a file over a limit is named on the Monitor, and emcc still starts.
