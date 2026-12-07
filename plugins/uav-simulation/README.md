# uav-simulation

A simulated camera on a simulated track, as a UAV's sensor (ADR-0059; brief `docs/plugins/briefs/uav-simulation.md`). Owner: PCA-uav-simulation.

**State: V1 phase 3, built against SDK 1.11.0** (`^1.11.0`, from M10's 3D models). Cameras can be made, stored, pointed, started and stopped. Each running camera computes one pose per frame and sends it to the output it chose: an `fmv` output link, as an item of the channel kind `fmv.camera-pose` that `fmv` declares (brief section 4; CR-0048 point 4). `GET /cameras` also shows each camera's latest pose (owner Q4 A). From M9.2 a camera can sway, and can ask `fmv` to burn its data into the video (below). M10's V1 adds "New camera" in the panel, "Select on map" and the Save fix for a deleted target (brief section 10, functions 15 to 17); V4 draws each running camera's field of view on the Simulation map (function 18); V5 exports and imports the cameras as a file of their own (function 19); V6 follows the platforms and targets by id with SDK 1.10.0's `ObjectQuery.ids` (function 20). With SDK 1.11.0 a camera can send the simulated tracks in its view, which `fmv` draws as 3D models (brief section 11, functions 21 to 24; CR-0059 part 3).

## What it does

- **Cameras** are the plugin's own records, never map objects. Each is kept as one plugin document, `camera.<uuid>`, plus an index document `cameras` listing the ids (owner Q2 A; document keys allow no `/`, and documents cannot be listed).
  - **At most 50** (U1). **One per track** (U2): "New camera" on a track that has one opens it.
  - **After a restart** every camera comes back stopped, with its settings and its platform's last known name.
- **Platforms and targets, by id** (M10's V6; brief function 20, CR-0056 part 4, G27): the worker subscribes itself to exactly its cameras' platforms and targets in the Simulation workspace (`simulator.simulation`), `ObjectQuery.all().inWorkspaces("simulator.simulation").ids(…)`: at most 100 ids for U1's 50 cameras (`MAX_IDS` is 500). For each it keeps a small record (owner Q3 A): its position, `direction`, `speed`, name, label and the time its update arrived. So other tracks' updates never reach it: at 1 000 moving tracks it gets only its cameras'.
  - **When the set changes** (a camera added, removed, given another platform or target, or imported) it subscribes anew and ends the old subscription; the new snapshot replaces what it held, and the old one's late updates are ignored (each subscription has a generation). **With no camera it holds no subscription.** ECore ends the subscription when the plugin stops.
  - **A track it does not follow yet** ("New camera", a change to another platform or target) is checked first with one query by id in Simulation (with the time left to the request's `deadline()`, less 250 ms for the answer: SDK 1.11.0, CR-0059 part 7; an answer handled later than that is taken as none and nothing is done); the request then goes on, and a track not there, or not in Simulation, is refused as before (404 at `platform`, 400 at `target`). The track found is held at once, so Start works before the new subscription's snapshot arrives.
  - **The import's search** is one query of Simulation's objects (at most 10 000; more refuses the import with 409, nothing added); its `core.symbol`s are searched by id, then by name. A query without an answer in time refuses the request with 503.
- **The pose geometry** (`pose/`):
  - the platform is extrapolated along its direction at its speed for at most 1.5 s after an update, then held (U4);
  - the line of sight runs through WGS84 ECEF to the camera's local north, east and down;
  - the four pointing modes: Track a point, Track an object, Fixed angles and Sweep (a triangle wave clockwise from the start, crossing north when the end is below the start);
  - the vertical field of view comes from the frame.
- **The micro sway** (M9.2's V3; brief function 14, ADR-0066 point 3; owner AEY A), per camera, **off by default** (the checkbox Micro sway, `sway`, which keeps the values while it is off; owner AFQ, refining AFM, instead of the brief's amplitude and jolt strength 0 as the off state): small irregular offsets to the camera's azimuth (yaw), depression (pitch) and roll, added to every pose before it is sent.
  - **The waves:** on each axis three sine waves with frequencies drawn from the lowest to the highest frequency and random phases; their amplitudes add up to the Sway amplitude, so the waves never go further than it.
  - **The jolts:** at random times, on average the Jolts a minute (a Poisson process), a step of the Jolt strength in a direction drawn evenly over the sphere of yaw, pitch and roll, which dies away exponentially: down to 1/e after the Jolt decay. A jolt is dropped after ten decays (below 1/20 000 of its step), and at most 64 ring at once.
  - **The seed:** every draw follows from the Sway seed alone, so the same settings and seed give the same sway at the same time since the start, on any camera (criterion 23). A new camera gets a seed of its own, drawn from its random id, unless its request gives one.
  - **Where it goes:** the azimuth wraps to 0 to below 360, the depression is held at −90 and 90, the camera's roll wraps to −180 to 180; the platform's heading, pitch and roll stay. `fmv` writes ST 0601's sensor angles from the pose, so the KLV carries the sway (owner AEY A). Track an object's kept aim (U7) is the aim without the sway, so it does not wander.
  - **Changes** apply from the next pose while the camera runs; the sway's time counts from the camera's start, and it runs on while the simulation is paused (criterion 25).
- **The overlay** (M9.2's V2; CR-0055, owner ADC A), per camera, **off by default**: the checkbox "Burn the camera's data into the video", `overlay`. Every pose carries it, `true` or `false` (CR-0055 point 2), and `fmv` draws the camera's data into the frames while it is `true` (its function 27). A change reaches the next pose, also while the camera runs, without a restart. A camera stored before M9.2 reads as without it.
- **The 3D models** (brief section 11, functions 21 to 24; CR-0059 part 3, owner AIK A and AIL A), per camera, **off by default**: the checkbox "Show the simulated tracks as 3D models", `models`, beside the overlay's and the sway's. Off for a new camera, a camera stored before it and one imported from a file without it. **Off, a pose has no `objects` member** (not an empty list), so `fmv` draws no models. **On, every pose has `objects`**, an empty list when no track is kept. A change reaches the next pose without a restart.
  - **The tracks' record** (function 21): while at least one camera with the checkbox on runs, the worker holds a second subscription, on all of Simulation, and keeps each `core.symbol` whose symbol has a model (`context.models().forSymbol`): its symbol, position, `direction`, `speed`, label, the update's time and its model's id and length. Every other object is dropped at once. A track `fmv`'s schema would refuse is not kept either (an SIDC that is not 20 or 30 digits, an air track's height outside −1 000 to 20 000 m, a policy name above 64 characters), since ECore refuses the whole pose. When the last such camera stops, or its checkbox is switched off, the subscription ends and the record goes.
  - **Which tracks** (function 22): first, **once a second per camera**, the record's tracks within **20 km** of the camera on the ground (the geodesic distance); then, **per frame**, each of those extrapolated to the frame's time as the platform is (at most 1.5 s, the height and heading held), and kept when in view: the direction from the camera within both half-angles of the field of view from the pose's full pointing, the sway included, each widened by `atan(length / distance)`; a track nearer than its model's length is in view. **An air track** (the helicopter or the fighter with an altitude) is tested at its height; **a ground track** (the tank or the truck, or a track without an altitude) along the vertical at its position from 0 m HAE to the camera's height. **Never the camera's own platform.** Nearest first by the straight-line distance (a ground track at 0 m), **at most 32**; the rest are counted as over the cap.
    - **The near list is made once a second per camera, not on each track's update** (the brief's words): a track that sends no updates (one standing still) and the camera's own movement would otherwise never bring a track into the list. The cost is the same: about one test per track and camera a second.
  - **Each item** (function 23): `id`, `symbol` (`standard`, `sidc`), `position` (`[lon, lat]` for a ground track, `[lon, lat, height]` for an air track), `heading` (the track's `direction`, 0 without one) and `label` (`{policy, classification}`). The item's label stays the platform's; `fmv` applies the link's release limit to each track. 32 tracks are about 7 KB.
  - **The model softness** (brief function 25, criterion 45; owner AKT A, AKU A; M10's RC3): "Model softness", `modelSoftness`, per camera: Off, Light, Medium or Strong (0 to 3), how many pixels at 1280 × 720 `fmv` blurs the models' layer by before it blends it in. **Light by default**, and for a camera stored or exported before it. The select shows right after the 3D models' checkbox and only while it is on; the value is kept while the models are off. It goes in the pose **beside `objects` and only with it**, so a pose without models has no `modelSoftness` either; a change reaches the next pose without a restart.
- **The field of view on the map** (M10's V4; brief function 18, ADR-0066 point 4, owner Q8 A): for each running camera, its footprint and its line of sight, as this web part's own map overlay (SDK 1.4.0's `area` and `line`), in Simulation only. It is never an object: never stored, sent or seen in View.
  - **The geometry** (`pose/Footprint`): from the camera's latest pose, sway included. The four corner rays and the centre ray are aimed as `fmv` aims them: the platform's heading, pitch and roll, then the camera's azimuth, elevation (−depression) and roll. Each ray meets **flat ground at 0 m HAE** on the WGS84 ellipsoid, in closed form through ECEF: that is `fmv`'s ground without height data, so over high ground the footprint differs from the picture (accepted, ADR-0066 point 4).
  - **Cut at 20 km:** a ray at or above the horizon, or one meeting the ground more than 20 km from the camera's ground point, ends 20 km out along its direction on the ground and is marked cut. A camera at or below 0 m HAE sees no ground, so all its rays are cut.
  - **Drawn** (the UXA's U1, owner 2026-11-24; `docs/architecture/looks.md`, "Fixed in every look and theme"): in a **fixed violet `#9b00e8` on a white halo**, the same in every look and theme, never the look's accent (which nearly vanished on light maps). The footprint's fill, violet at 15 %; its four edges, 2 px violet over a 4 px white line at 90 %, both dashed where one of its corners was cut; the line of sight from the camera's position to the centre's point, 1 px violet over a 3 px white line at 90 %, both dashed when cut. Bottom to top: the fills, every edge's halo, every edge, every sight's halo, every sight, so a halo never covers another camera's line.
  - **How often:** while "Show fields of view" is on and Simulation is shown, the web part keeps the cameras read (every 2 s, also with the panel closed) and, while one of them runs, reads `GET /footprints` twice a second. Otherwise it reads nothing and draws nothing.
  - **"Show fields of view"** in the Cameras panel, for every user, on by default, kept per user in this plugin's share of the setup (`{"showFieldsOfView": false}`).
- **The cameras' file** (M10's V5; brief function 19, owner Q12 A): the panel's Export and Import, for `edit`. Cameras are plugin documents, not settings, so they do not ride on the settings export.
  - **The file**, `uav-simulation-cameras.json`: `kind` `"uav-simulation.cameras"`, `formatVersion` 1, `pluginVersion`, `exported` (the time), and `cameras`, each with `platform`, `target` and `output` as `{id, name}` (or null) and `settings`: every setting of section 5, the sway's and the overlay's included, without the target and the output. A camera has no credential, so nothing in it is secret. A camera with "Platform missing" is written with its last known name and no id.
  - **Import** reads the file in the browser (at most 1 MiB, JSON) and posts it. The server checks it **whole** before it adds anything: another kind, a newer format version, no cameras, a value outside section 5's limits (named with its camera, e.g. "Camera 2 (on Eagle 2): height: 10 to 20 000 m") or more than 50 cameras with those here (U1) refuse the whole file.
  - **Each camera is added**, stopped, with a new id; none is replaced. Its platform is found by id in Simulation, else by name when exactly one `core.symbol` there has it; else it is kept with **"Platform missing"**, stopped, and cannot start. A track that already has a camera (U2), also one taken earlier in the same file, takes none, and the camera is kept with "Platform missing". Its target the same way, else kept by its id (Target gone, U7). Its output by id: kept, also while it is not on offer (Output missing, C4, with the file's name), unless another camera has chosen it (U10), then none.
  - **"Platform missing"** is a state like "Platform gone": in the list, the status and the form. The camera's form then has a Platform field with **"Use selection"**: one Simulation track selected, it becomes the platform when Save is chosen, by function 2's rules (U2 included).
  - **The report:** one line per camera, e.g. "Owl 3: added (Platform missing: no track in Simulation has its id, or alone its name)", in the panel until Close.
  - **The plugin's version** in the file is `context.pluginVersion()`, the manifest's `version` (SDK 1.11.0, CR-0059 part 6).
- **Running:** one ECore timer per running camera at `1 / rate`, in whole milliseconds (rounded). Each tick computes one pose at the tick's time and sends it (below). The timer is fixed-delay, so a late tick is never caught up.
  - A new frame rate restarts the timer. Other changes apply from the next pose. The sweep's phase keeps counting from the start (B2).
  - **Stops by itself** when its platform is deleted or leaves Simulation ("Platform gone").
  - **Track an object** without its target keeps its last angles and says "Target gone" (U7). A target never seen gives 0° and 30° (A1).
  - **Saving with the target gone** (M10's V1, function 17; ACW A finding 1): a change that keeps the gone target's id is accepted, so the camera keeps holding its angles; a new target must be a symbol in Simulation; another mode is accepted.
- **The output** (function 9): the plugin watches the output channels and offers those that take `fmv.camera-pose` (`ChannelInfo.takesDeclared`).
  - **Kept by its id** (`plugin/link`), also while it is missing (C1). **One camera per output** (U10): an output another camera has chosen, running or not, is refused (C2).
  - **Each pose** goes as a `DeclaredItem`: the kind `fmv.camera-pose`, the camera's id (so `fmv` keeps the newest per camera), the platform's security label as stored, and the payload of brief section 4, with `overlay` always and `objects` and `modelSoftness` while the 3D models are on. ECore checks the payload against `fmv`'s schema and its size (64 KiB) at the send.
  - **Without an output** a camera runs and computes its poses, and sends nothing (C3).
  - **Output missing** (C4): a running camera whose output is not on offer, or whose send answered `CLOSED`, sends nothing, and the status is DEGRADED. It sends again when the same output comes back.
  - **The height guard** (C5): `fmv`'s schema takes platform heights from −1 000 to 20 000 m HAE. A pose outside that is not sent, not clamped; it is counted, and the panel says why. The Height setting (10 to 20 000 m) never trips it; only a platform's own altitude can.
  - **A pose ECore refuses** (C6) is a bug here: it is counted, logged once per start and shown, the status is DEGRADED until a later send is accepted, and the camera keeps running.
  - **What the link says back** (part U, `ChannelInfo.state` and `stateDetail`): Ready, Degraded or Not sending, with `fmv`'s detail, e.g. "No destination". The camera sends in every state: the link takes items in each, and `fmv` needs poses to try again. The panel shows it; the status counts it in its text only and stays OK, since `fmv`'s own status reports the fault (owner, 2026-11-17).
    - **A ready link's detail too** (M10; `fmv`'s brief, function 33): e.g. "WMS: unknown layer ortho_2024" while the camera still renders, grey where it has no imagery. The form shows it as information ("The output says: …"), Not sending and Degraded as warnings; the row's output text gives the same line on hover. A ready link without a detail shows nothing.
- **The panel** (web part), in Simulation only:
  - the list of cameras by their platform's name, with state, mode, output (marked "(not sending)" or "(degraded)" by what its link says back), and Start or Stop for `run`;
  - the open camera's form, showing only the chosen mode's fields, the checkbox "Burn the camera's data into the video", the Micro sway checkbox with its fields while it is on, and the Output: None, the outputs on offer, each marked by its link's state (one another camera chose is shown as used by it), and the camera's own missing one; a warning with the link's detail while the chosen output is not sending or degraded, and its detail as information while it is ready and says something; read only without `edit`;
  - why the latest pose was not sent, if it was not;
  - Save; Remove, which asks first and names the camera;
  - the server's message shown at the field it names when the form shows that field, else at the top of the form, or at the panel's top for another camera or New camera; a refusal is never silent (M10's V1, function 17);
  - **"Select on map"** beside Track a point's latitude (M10's V1, function 16): one click on the map through `map.pickPoint()` fills the longitude and latitude (6 decimals), unsaved until Save; Escape or a right-click leaves them. Not shown without a map view or without `edit`;
  - "Show fields of view" (M10's V4, above);
  - Export and Import at the list's head for `edit`, the import's report, and the Platform field with "Use selection" for a camera with "Platform missing" (M10's V5, above);
  - it reads `GET /cameras` every 2 s while it is mounted (B5).
- **"New camera":** an object action on one `core.symbol` in Simulation, for `edit`. "Use selection" sets Track an object's target from the map's selection.
  - **In the panel too** (M10's V1, function 15; as the simulator's "New sensor"): a button at the list's head for `edit`. It is on when the map's selection is one `core.symbol` in a Simulation layer, found with `ctx.objects.get` by id and a live subscription without objects (`objects: false`, Simulation only) for the layers; otherwise it is off and says "Select one track in Simulation first". On a track that has a camera it opens that one (U2). A refusal is shown at the panel's top.

## Endpoints

Under `/api/plugins/uav-simulation/`. Every one names its permission, which ECore checks. **Every one also needs the Simulation workspace's `plugin.simulator.view`**, which the worker checks and refuses with 403: the cameras show and name Simulation's objects (brief section 6).

| Endpoint | Permission | What |
|---|---|---|
| `GET /cameras` | `view` | The cameras: id, platform, its name and its last reported position (`platformPosition`, `[lon, lat]`, null while it is gone; the form fills Track a point's empty point with it when the mode is chosen), Track an object's target's name, state (`running`, `stopped`, `platformGone`, `platformMissing`, `targetGone`, `outputMissing`; `platform` is null with `platformMissing`), settings, the output, its name, whether it is missing, and what its link says back (`outputState`: `ready`, `degraded`, `notSending`, or null without an output or while it is missing; `outputDetail`), poses made and sent, why the latest was not sent, the latest pose (without its `objects`, so the list stays small) and its classification, and `poseTracks`, how many tracks the latest pose carried (null while the 3D models are off). And `outputs`: the outputs on offer, each with the camera that chose it and its link's `state` and `detail` |
| `GET /footprints` | `view` | M10's V4: for each running camera with a pose, `camera` (its id), `position` (`[lon, lat]`), `corners` (the picture's top left, top right, bottom right and bottom left, each `[lon, lat]` on flat ground at 0 m HAE), `cut` (four booleans), `centre` (`[lon, lat]`) and `centreCut`. From the worker's last pose of each camera; computed on request |
| `GET /cameras/export` | `edit` | M10's V5: the cameras' file (above) |
| `POST /cameras/import` | `edit` | M10's V5: a cameras' file, at most 1 MiB. 400 for a file refused whole (its `error` says why, naming the camera), 409 above 50 cameras with those here; else `report`: per camera `camera` (the new id), `name`, `missing` (`platform`, `target`, `output`) and `text` |
| `POST /cameras` | `edit` | `{platform, …settings}`: a new camera. 404 for a platform that is not a symbol in Simulation, 409 (naming the existing `camera`) for a track that has one, 409 above 50. 404 at `output` for an output not on offer, 409 at `output` (naming the `camera`) for one another camera chose |
| `POST /cameras/{id}` | `edit` | Any settings, and `platform` (B7) |
| `POST /cameras/{id}/remove` | `edit` | Removes the camera |
| `POST /cameras/{id}/start`, `/stop` | `run` | Starts or stops it. Start needs the platform, and Track an object needs its target (B4) |

A refusal answers `{error, field}`; the panel shows it at the field.

**A camera's settings** (brief section 5; the server refuses a value outside its limits):

| Setting | JSON name |
|---|---|
| Pointing mode | `mode`: `trackPoint`, `trackObject`, `fixed` or `sweep` |
| Point and its height | `point` `[lon, lat]` (default: the platform's position when Track a point is chosen, filled in by the form, and by the server when a save gives none), `pointHeight` |
| Target | `target`, an object's id |
| Azimuth, depression | `azimuth`, `depression` |
| Sweep | `sectorStart`, `sectorEnd`, `sweepRate` |
| Field of view, frame, height, Mission | `horizontalFov`, `frameSize` (`1280x720` etc.), `frameRate`, `height`, `mission` |
| Output | `output`: `plugin/link`, e.g. `fmv/out-<link id>`, or `null` for none |
| Overlay (M9.2, CR-0055) | `overlay` (`false`): `true` asks `fmv` to burn the camera's data into the video |
| 3D models (CR-0059) | `models` (`false`): `true` sends the simulated tracks in view in each pose's `objects` |
| Model softness (function 25) | `modelSoftness` (`1`, Light): a whole number, 0 Off, 1 Light, 2 Medium, 3 Strong; sent beside `objects` |
| Micro sway (M9.2) | `sway` (`false`), `swayAmplitude` (0 to 5°, 0.3), `swayMinFrequency` and `swayMaxFrequency` (0.1 to 10 Hz, 0.5 and 3; the highest not below the lowest, equal for one frequency), `swayJoltsPerMinute` (0 to 60, 2), `swayJoltStrength` (0 to 10°, 0.5), `swayJoltDecay` (0.05 to 5 s, 0.5), `swaySeed` (a whole number, 0 to 2 147 483 647; a new camera's own). The values are kept while the sway is off. A camera stored before M9.2 reads as without the sway |

## Settings, permissions and internet

- **Admin settings:** none in M9.
- **Permissions:** `plugin.uav-simulation.view`, `.edit` and `.run`. The panel and every endpoint also need the workspace's `plugin.simulator.view`, checked on the server.
- **No internet, no connections and no compute threads.** It reads the model library (`context.models()`, no permission) to know which tracks have a model. It writes no objects. It declares no channel kind: `fmv.camera-pose` is `fmv`'s, and the manifest names nothing of `fmv`'s.

## Messages and services

- **Server worker `cameras`** (`CameraMsg`):
  - the store's updates (of its own subscription by id, and of the tracks' record's while a camera with the 3D models runs), the answers to its queries, the list of output channels, the frame ticks, a status tick once a minute, document answers and the endpoints' requests;
  - mailbox 10 000, `dropNewest`.
- **Sends:** `fmv.camera-pose` items to the output each running camera chose (above).
- **Web:**
  - the panel `cameras`, default pane right;
  - the object action `new-camera`;
  - it uses the map view (`emc2.map-view`) for the selection only.

## Status

The monitor shows:
- the cameras, how many are running, and those whose platform is gone or missing, whose target is gone or whose output is missing;
- the running cameras whose output link says it is not sending or degraded (text only; the status stays OK);
- in the last minute: the poses made and sent; those dropped, closed, not sent (C5) and refused (C6), when there are any; and the extrapolations held;
- how many tracks it follows (function 20), and the new snapshots received after a subscription's first;
- while a camera with the 3D models runs, or in a minute when one ran: the tracks in the record, the tracks sent per pose (mean over the last minute) and the tracks over the cap in the last minute.

The status turns DEGRADED when a document cannot be read (until a restart) or written (until a later write succeeds), while a running camera's output is missing, and while a running camera's poses are refused by ECore.

## Known limits

- **No video yet:** `fmv`'s output link renders and encodes with part U and the CDA's C10. Criterion 18, end to end, waits for that and for `fmv`'s output link on integration.
- **The test kit's payload check** covers part of JSON Schema (no `prefixItems`, `anyOf` or `format`); the tests check the height bound, the frame sizes, the camera's id and the time themselves, and ECore checks the whole schema. The tests' copy of `fmv`'s schema is compared with `fmv`'s manifest (criterion 21), and it has `overlay` and `objects`.
- **A layer moved out of Simulation is not seen:** the store sends a subscriber no event for a layer that stops matching, so a platform in such a layer stays "present" until it changes. Objects themselves cannot leave their workspace.
- **A platform that is gone** cannot be swapped for another in the panel: the server takes `platform` in a change (B7), but the form offers its Platform field only for a missing one (function 19). Use "New camera" on the new track.
- The point's and the target's heights are values, not looked up in terrain (U5).
