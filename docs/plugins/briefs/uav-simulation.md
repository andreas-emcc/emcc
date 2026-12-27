# Brief: uav-simulation

- Status: **Approved by the owner (2026-11-16, YR A), with assumptions U1 to U10.** Functional part complete. **Section 4, the pose's shape and its channel kind, written with D8 on 2026-11-16** (CR-0048 point 4: a kind `fmv` declares, `fmv.camera-pose`; for the owner's approval with the CR; owner GQ2 A). Milestone: M9, the UAV track (may be cut to M10, owner XQ A) · Task: D6u (brief), V1 (plugin) · Agent: PCA-uav-simulation (new; browser-check port **18107**)
- **The owner's decisions:**
  - XQ A (2026-11-16): the camera is **a plugin of its own**, `uav-simulation`. It reads the simulator's track objects and sends camera poses to `fmv`'s output link. Nothing depends on it, and it touches no other plugin;
  - Q6 A: **a track that carries the simulator's radar may also carry a camera**;
  - Q7 A: **a camera's platform is an object in the Simulation workspace** in M9;
  - Q8: **an export and import of cameras is M10** (the M9 plan's L6);
  - GQ2 A: the pose is **a channel kind that `fmv` declares**, if the PDA's CR finds that one fits (ADR-0059 point 3);
  - ADR-0058 point 1 (owner, 2026-11-15): **the four pointing modes** in the first version (track a point, track an object, fixed angles, sweep), the field of view, the frame size and rate, and a height of the camera's own where the route gives none.
  - ABP A (2026-11-17): **an output link that is not sending or degraded keeps the plugin's status OK**; the status text only counts it, and the camera keeps sending (functions 9 and 10).
- **Assumptions U1 to U18** (end of this brief) are the PDA's, for the owner's approval; **U11 and U12 (M10, section 11) approved by the owner** (AHY A, AHZ A, 2026-11-24); **U13 to U17 (M11, section 12) approved by the owner** (APG A, 2026-12-07); U4 as changed by the owner's BEJ A.
- **Updated 2026-11-23 for M9.2 (CR-0055, approved by the owner ADC A, 2026-11-19; pulled ahead from M10, owner AFH A and AFI, 2026-11-23): the camera's Overlay setting and the pose's `overlay`** (functions 4, 11 and 13, sections 4 and 5, criteria 20 to 22). A checkbox per camera, off by default, asks `fmv` to burn the camera's data into the video (`fmv`'s brief, 10.5 function 27). **As built** (V2: `pca-uav-simulation/m9.2-overlay` `c1909617`, in `main` with `integration/m9.2-overlay` `8975c672`; owner AGC A): the checkbox "Burn the camera's data into the video", `overlay`; a camera stored before M9.2 reads as without it; a change reaches the next pose without a restart.
- **Updated 2026-11-23 for M9.2 (V3; ADR-0066 point 3, accepted by the owner, AFL A; M10's plan point 8; owner Q7 A, AEY: per camera; pulled ahead, AFH A and AFI): micro sway** (function 14, sections 4 and 5, criteria 23 to 26), **off by default for every camera**: the checkbox Micro sway, `sway` (owner AFQ, in PCA-uav-simulation's session, refining AFM). Small irregular offsets to the camera's angles in every pose, so the KLV, the picture and the overlay move with them. The settings, defaults and limits below are as PCA-uav-simulation built them (`pca-uav-simulation/m9.2-camera` `c058452a`); the formula is in its README.
- **Updated 2026-11-24 for M10 (D3; M10's plan, approved by the owner, AFJ A): section 10**, V1, V4, V5 and V6: "New camera" in the Cameras panel, "Select on map" for Track a point, the Save fix for a deleted target (ACW A, finding 1); the field of view as an overlay in Simulation (ADR-0066 point 4, Q8 A); the cameras' file (Q12 A); the platform and the target followed by id (SDK 1.10.0's `ObjectQuery.ids`, CR-0056 part 4). V2 and V3 came with M9.2 and are recorded as built. Sections 3 to 9 change only where section 10 says so (function 3, section 9).
- **Updated 2026-11-24 for M10 (ADR-0067, accepted by the owner, AHK A; CR-0059 part 3, approved, AHQ A, with TQ3 AHT A): section 11**, the tracks in the pose for `fmv`'s 3D models: a record of Simulation's modelled tracks while a camera with its 3D models checkbox on runs (U11), the tracks within 20 km and in the field of view (U12), extrapolated, nearest first, at most 32, in the pose's `objects` (section 4) with each track's policy and classification; functions 21 to 24, criteria 37 to 44. **The camera's 3D models checkbox** (function 24; owner AIK A and AIL A, 2026-11-24), off by default and for an older camera or file: off, the poses carry no `objects`. On SDK 1.11.0, after 1.10.0's freeze.
- **Updated 2026-12-07 for M11 (D1; M11's plan points 20, 21 and 23, owner ANJ B and ANU A; ADR-0069 point 9, accepted, ANZ A, which amends ADR-0059 in place): section 12**, V1 to V3: the channel kind `uav-simulation.camera-control` and the channel this plugin offers for it, the fifth pointing mode "Controlled", the service `uav-simulation.scenario` that carries the cameras in the simulator's scenarios, and a camera moved to another platform in its form (functions 26 to 34, section 12.2, criteria 46 to 55). **Approved by the owner (2026-12-07, APG A)**, with assumptions U13 to U17. No SDK change.
- **Updated 2026-12-07 after PCA-uav-simulation's V1 to V3 (merged into `integration/sdk-v1.12` as `364a9c78` to `08e3532f`): function 30's counts are in the plugin's status, as built,** since the SDK gives a worker no details of its own; **function 34's two "Use selection" buttons get names of their own,** from SDK 1.13.0 by `Button`'s `label` (CR-0062 part 2, for the owner), until then by a group per field.
- **Updated 2026-12-07 for the owner's APS A: function 35, criterion 56.** The simulator's "Scenario" becomes "Simulation" in every text a user sees (its function 57); this plugin's own texts follow. `uav-simulation.scenario` and `/cameras/scenario` stay.
- **Updated 2026-12-26 for M12's RC4 (owner BEJ A): the camera's aim follows a moving target smoothly.** The target's and the platform's height go on at their climb rate between updates, and what an update still moves the aim is spread over the following frames (functions 3, 5, 6 and 22; U4 and U18; criteria 9 and 11, and 57 to 61). In RC3 the background jumped once a second: 30 to 48 pixels on a climb of 2 m/s at about 500 m and 7° wide. The pose's payload, `fmv` and the SDK are unchanged.
- **Updated 2026-11-30 for M10's RC3 (owner AKT A and AKU A): the models' softness**, a per-camera choice Off, Light, Medium or Strong, Light by default and for older cameras, sent in the pose as `modelSoftness` 0 to 3 (section 11 function 25, criterion 45; `fmv`'s brief, section 12 functions 39 and 41). The same day `fmv`'s steps were made stronger (AKZ A, ALA): Off and the default stay.
- **Read first:** ADR-0059 (the plugin; accepted, YK A), ADR-0058 (the simulated camera; points 1, 2, 5 and 6 as ADR-0059 leaves them), ADR-0064 (compute tasks: `fmv`'s, not this plugin's), spike S10 (`spikes/s10-uav-fmv/README.md`: the camera, its gimbal and its ST 0601 angles), the `simulator` brief (functions 1 to 3, 14, 16, 18, 27 to 29: the workspace, the tracks, their moves, the outputs and the radar this plugin sits beside), the `fmv` brief (the input link that brings the camera back into View).
- **Read also:** ADR-0024 (persistence), ADR-0037 (output channels), ADR-0039 (workspaces), ADR-0041 (pause and saving), ADR-0019 (geodesy).
- **Built against SDK 1.9.0 part P** (`sdkVersion` `^1.9.0`; **from M10 SDK 1.10.0**, `^1.10.0`, section 10): a declared channel kind (D8, CR-0048 point 4: `DeclaredItem`, `Channels.send` with it, `ChannelInfo.takesDeclared`). Everything else is SDK 1.8.0: workers, timers, the store's subscriptions and queries with `inWorkspaces`, plugin documents, `channels().watch` and `send`, endpoints, `Geodesy`, status.
  - **Until D8 is frozen:** the pose geometry (functions 4 to 7) is plain Java with tests (the M9 plan's V1 phase 1), with no manifest channel.

## 1. Purpose

Simulates **a camera on a simulated track**, as a UAV's sensor, so that emcc can make full motion video of its own.
- A user with the right puts a camera on a track in Simulation, points it in one of four ways, and starts it.
- While it runs, `uav-simulation` sends **one pose per frame**: where the camera is, where it looks, and how wide.
- **`fmv`'s output link** turns the poses into STANAG 4609 over UDP (ADR-0058 point 2, ADR-0059 point 7). The video comes back into View through an ordinary `fmv` input link, as a real UAV's would.
- **`uav-simulation` knows no video format**, renders nothing and opens no socket.

## 2. Kind and parts

- Kind: **general.** It reads objects and sends to another plugin's channel. It has no connection of its own: no `connections`, no `internet`, no `compute` in its manifest.
- **Server part:** the cameras, the pointing, the poses, the timers, the endpoints, the storage.
- **Web part:** the Cameras panel in the Simulation workspace, and the object action "New camera".
- **It depends on the SDKs only** (ADR-0059 point 6). It finds the simulator's workspace by its id and `fmv`'s link as a channel at run time, with no compile-time tie. Without the simulator, there is no Simulation workspace, so no panel and no platform; without `fmv`, there is no output (function 9).

## 3. Functions

### Cameras

1. **A camera** is `uav-simulation`'s own record, never a map object (ADR-0059 point 4): its platform, its settings (section 5), its output and whether it runs.
   - **Kept in the plugin's documents** through the persistence manager (ADR-0024), one document per camera, keyed **`camera.<id>`** (the id a UUID made by the server part), so a camera's change writes one small document, and **an index document `cameras`** that lists the ids, since documents cannot be listed (owner Q2 A in PCA-uav-simulation's phase 2; a key holds only lowercase words, digits, `-` and `.`, so the brief's earlier `camera/<id>` could not be one). A create writes the camera, then the index; a remove writes the index, then deletes the camera; at start the plugin reads the index, then each camera.
   - **At most 50 cameras** (U1). A 51st is refused with a message.
   - **After a server restart** every camera comes back **stopped** (as the simulator comes back paused, ADR-0041), with its settings and its output.
2. **Its platform** (ADR-0059 point 2; Q6 A, Q7 A): a `core.symbol` object in a layer of the Simulation workspace (`simulator.simulation`), normally a track the simulator moves.
   - **Chosen from the selection:** the object action **"New camera"** on exactly one such object (in Simulation only) opens the Cameras panel with a new camera on it.
   - **A track with the simulator's radar may also carry a camera** (Q6 A). The radar is the simulator's and the camera this plugin's; neither sees the other.
   - **A track carries at most one camera** (U2). "New camera" on a track that has one opens that camera instead.
   - The server part refuses a platform that is not a `core.symbol` in the Simulation workspace, or that does not exist.
3. **What it reads** (ADR-0059 point 2): one store subscription with `inWorkspaces("simulator.simulation")`, **keeping a small record of every `core.symbol` there** (its position, `direction`, `speed`, name and label) and dropping all else at once (owner Q3 A in phase 2): the store has no query by object id (SDK 1.9.0), so a platform or target chosen later is found in that record. **From M10 the platform and the target are followed by id** (section 10 function 20). Neither a layer nor an object ever changes its workspace (the data model, ADR-0039 R1 and R2; ECore and the test kit refuse it), so a platform or target leaves Simulation only by a delete, of itself or of its layer, which the subscription delivers. It **never writes** an object, and never the simulator's namespace or documents.
   - From each: the position (`Point`, longitude and latitude, and the altitude when the geometry has one, metres HAE), the modifiers `direction` and `speed` (model rules: degrees from true north, metres per second), the name (`properties.name`) and the security label.
   - **A new snapshot replaces what it holds** (the store's `MAX_PENDING_UPDATES`, as the simulator brief's function 17 says): at 1 000 moving tracks the subscription carries about 1 000 updates a second, and the worker drops the ones it does not need at once.
   - **Its height** (ADR-0058 point 1): the platform's altitude where it has one; otherwise the camera's **Height** setting (section 5). A route point with an empty altitude leaves the object's own altitude (the simulator brief, function 5), so "where the route gives none" is "where the object has none". Between updates an altitude goes on at its climb rate (function 5); the Height setting stays as it is.

### The pose

4. **What a pose describes** (ADR-0058 point 1, ADR-0059 point 3), for one frame time:
   - **the camera's position:** the platform's position, extrapolated to the frame time (function 5), and its height (function 3); the camera sits at the platform's point, with no offset (U3);
   - **the platform's attitude:** its heading, the track's `direction` (0 when it has none, as the simulator's radar takes it), and pitch and roll 0, since the simulator flies level;
   - **the pointing:** the camera's azimuth relative to the platform's heading (0° to 360°, clockwise) and its depression below the horizontal (−90° to 90°, positive down), from its pointing mode (function 6), and a camera roll of 0;
   - **the field of view:** horizontal, as set; the **vertical follows from the frame** (ADR-0058 point 1): `2 · atan(tan(h / 2) · height / width)`;
   - **the frame:** its size and rate, and the frame's time (UTC, ECore's clock);
   - **the names and the label:** the platform's name (ST 0601's platform designation, `fmv`'s), the camera's Mission (section 5) and the platform's security label (ST 0102 and the release limit, `fmv`'s; ADR-0058 point 2);
   - **the camera's id**, so that `fmv` keeps the newest pose per camera (`COALESCE_BY_KEY`, ADR-0059 point 7);
   - **the overlay switch** (CR-0055): the camera's Overlay setting (section 5), so that `fmv` burns the camera's data into the frames when it is on.
   - The pose's field names, types and JSON are section 4's.
5. **Poses between the platform's updates** (ADR-0059 point 1): the simulator moves a track once a second; the camera needs a pose per frame. **`uav-simulation` extrapolates the platform** from its last update: along its `direction` at its `speed`, by the SDK's geodesy (`Geodesy`, the direct problem on WGS84, ADR-0019), for the time since that update.
   - **The update's time** is when it reached the worker, on ECore's clock. The object's own `time.observed`, which the simulator sets on every move, **the plugin does not use**: an object drawn by hand has none, and the two differ by a few milliseconds of delivery (PCA-uav-simulation's finding 3 and A2, 2026-11-16).
   - **It follows the updates, not the wall clock:** it extrapolates **at most 1.5 s** (about one update interval and a late tick, U4), then holds that position. So a **paused simulation gives a still platform** (ADR-0041), a stopped route too, and a faster simulation gives larger steps between updates.
   - **A new update replaces the extrapolation at once** (U4): a route's turn shows as a small step of the platform at the next update. Only a camera's aim at a moving target is eased (function 6).
   - **The height goes on at the last climb rate** (from M12's RC4, owner BEJ A; held before), for the same time as the position, at most 1.5 s:
     - **the climb rate** is the difference of the last two updates' altitudes over the time between them, each at the time it reached the worker;
     - **it is 0,** and the height is held, after the first update, when either of the two has no altitude, when they are more than 1.5 s apart, when the object was moved far (below), and when it has just stopped: its `speed` is 0 or absent and was above 0 in the update before, as at a route's end or a pause. The last two give 0 however close the updates are; else two updates less than 0.5 s apart keep the rate from before: a late one and the next can come almost together, and would give a rate many times too high;
     - an update that leaves the position, the altitude, `direction` and `speed` as they were is no move: it neither starts the extrapolation again nor changes the rate;
     - **a climb without a horizontal movement** (`speed` 0 or none), such as a multirotor's takeoff or landing in `mavlink`, may end without an update that says so. So 1.5 s after the last move the height of such an object is its altitude again, not held;
     - an extrapolated height stays within −1 000 to 20 000 m HAE, `fmv`'s schema, for the platform and for each track in `objects`: ECore refuses a whole pose for one height outside. A stored altitude outside is treated as before RC4;
     - **a new snapshot** (another camera added or changed, function 20, or the record's, function 21) is taken per object as an update is: one with the same values is no move and keeps its rate and its time.
   - **Moved far:** an update that puts the object further from its extrapolated position than a limit, along the ground or in height, for instance when it is dragged on the map or a route point changes its altitude at once by much. It gives no climb rate, and no easing of an aim at it (function 6). The PCA proposes the limits and writes them in its README. The one along the ground is above what a track can be off by turning or stopping at the `speed` it had before the update, for 1.5 s, so that a turn is always eased, with a least value in metres for a track without `speed`.
   - **The heading is held** between updates.
   - A platform without `speed`, or with speed 0, keeps its position between updates; its height still goes on at its climb rate.
6. **The four pointing modes** (ADR-0058 point 1; owner, 2026-11-15; **from M11 a fifth, "Controlled"**, section 12 function 28). Each gives the pose's azimuth and depression at the frame time:
   - **Track a point:** a fixed ground point stays in the centre. The camera's settings give its longitude and latitude, and its height (metres HAE, default 0, U5). The azimuth and depression are those of the straight line from the camera to the point in the camera's local level frame (WGS84 ECEF to local north, east, down: no flat Earth), the azimuth taken relative to the heading. A point straight below gives a depression of 90° (its azimuth then 0).
   - **Track an object:** a moving object stays in the centre (ADR-0058 point 1). The target is an object in the Simulation workspace (U6), chosen in the panel from the selection ("Use selection"), read and extrapolated as the platform is (function 5, the height too); its height is its altitude, else the point's height setting (U5). **Its aim is eased** (below). **When the target is gone** (deleted, or no longer in Simulation), the camera keeps its last angles relative to the platform and the panel says "Target gone" (U7); it does not stop.
     - **The easing** (from M12's RC4, owner BEJ A): an update moves the target from where the extrapolation had it, by up to 0.5 m at 5 m/s when it is 0.1 s late, and by some metres in a turn. The camera does not follow that in one frame: **the point it aims at goes over to the target's extrapolated position in the frames of the next second.**
       - **What is eased is the point aimed at, not the angles** (U18). At each frame the angles are those of the line from the camera's position to that point, relative to the heading, so a step of the platform's own position or heading does not move the target in the picture.
       - **It starts with the position and the speed the point has, and ends with the target's:** no jump, and no jolt when it begins or ends. A difference spread evenly over the frames is not enough: in a sharp turn at 15 frames a second the picture then jolts by about 20 pixels, twice what criterion 60 allows. A cubic (Hermite) curve over 1 s does it.
       - **An update during an easing** starts a new one from where the point is, at the speed it has. An update that puts the target where the extrapolation has it, within 0.05 m, as fast and in the same direction as the extrapolation has it (within 0.05 m/s), starts none and lets one under way go on. The height's return at the end of a climb without a horizontal movement (function 5) is eased as an update is.
       - **Not eased,** the camera aims at the target at once: the camera's first frame after its start, a change of its target, its pointing mode or its platform, and a target **moved far** (function 5).
       - **The pose carries the eased angles,** so the picture, ST 0601 and the overlay agree. The sway (function 14) is added to them. The camera's position and the platform's heading, and the tracks in `objects`, are never eased (ADR-0059 point 1).
       - **While it lasts, the target is off the centre:** by about 10 pixels for a late update, and by up to about 150 in a 90° turn at 5 m/s, 500 m away and 7° wide.
       - **Paused:** no update comes, the easing under way ends within its second, and the picture is still 1.5 s after the last update, as before.
       - A target that is gone during an easing leaves the camera with the eased angles of the last frame, without the sway (U7, function 14).
   - **Fixed angles:** an azimuth relative to the platform's heading and a depression, as set. The camera turns with the platform.
   - **Sweep:** the camera pans back and forth over a sector at a set rate.
     - The sector: a start and an end azimuth relative to the heading, clockwise, **an end below the start wraps across north** (e.g. 315° to 45°, as the simulator's radar bearings do); equal ones are refused (U8). The depression is fixed, as set.
     - **The motion:** from the start towards the end at the rate (degrees a second), then back, and so on: a triangle wave, its phase counted from the camera's start, so that a test sees the same angles.
7. **The frame times** (ADR-0059 point 3): **one ECore timer per running camera** (`timers().every`), at the frame period (`1 / rate`, whole milliseconds; `Timers.MIN_PERIOD` is 10 ms). Each tick computes one pose at the tick's time and sends it (function 9).
   - **A late tick is never caught up:** its pose takes the tick's own time, so a slow server sends fewer poses, never old ones. `fmv` counts the frames it misses (ADR-0059 point 7).
   - The cost is small: at 25 frames a second, 25 extrapolations and sends per camera.

**From M9.2** (numbered after function 13, placed here):

14. **Micro sway** (M9.2, V3; ADR-0066 point 3): small irregular offsets to the camera's angles, added in the step that makes each pose (function 7), before it is sent:
    - **yaw** to `pointing.azimuth`, modulo 360°; **pitch** to `pointing.depression`, kept within −90° to 90°; **roll** to `pointing.roll`, kept within −180° to 180°. So `fmv`'s ST 0601 tags 18 to 20, the frame centre, the picture and the overlay (CR-0055) include the sway, with no change in `fmv` and none to the pose's shape (owner: the KLV with the sway).
    - **The motion,** per axis: three sine waves with random frequencies within the camera's range (a single frequency when the lowest equals the highest) and random phases, together at most the amplitude; and **jolts** at random times (a Poisson process), on average the set number a minute, each a step of the set strength in a direction drawn evenly over yaw, pitch and roll, that dies away with the set decay (to 1/e after it). Track an object's kept aim (U7) is the aim without the sway.
    - **Repeatable:** from the camera's seed and the time since the camera started (as the sweep's phase, function 6), so the same seed after the same start gives the same sway. Computed in the worker's per-frame step, with no thread of its own (ADR-0004).
    - **It runs on while the simulation is paused:** the camera does not know the simulator's state (U9), and a hovering camera sways too.
    - **Off by default for every camera:** the checkbox Micro sway (`sway`, default off; owner AFQ, refining AFM), which keeps the sway's values while it is off; **a camera stored before M9.2 has no sway** either (ADR-0066 point 3). A user turns it on per camera in its form.
    - **The exact formula** (the waves, the jolts' times and directions, how many ring at once) is PCA-uav-simulation's, in its README.

### Running

8. **Start and stop** (ADR-0059 point 5): each camera starts and stops by its own control in the panel, with `plugin.uav-simulation.run`, checked by the server on the command's endpoint.
   - **A camera runs whatever the simulation does** (U9): `uav-simulation` reads objects only and does not know the simulator's state. A camera on a paused simulation sends still poses (function 5), so its video shows a still picture.
   - **It stops by itself**, and the panel says why, when:
     - **its platform is gone:** deleted, or no longer in the Simulation workspace ("Platform gone"). It keeps its settings and stays stopped; a user picks another platform;
     - **it is removed.**
   - **When its output goes** (function 9), it stays running but sends nothing ("Output missing"), and sends again when the output comes back.
   - Changing a running camera's settings applies from its next pose; a new frame rate restarts its timer.
9. **The output** (ADR-0059 point 3, ADR-0037): **each camera names one output link**, chosen in the panel from the output channels that take the pose kind (section 4), found with `context.channels().watch`, as the simulator's outputs are found.
   - **Kept by `ChannelId`** (plugin and link). **A chosen channel that disappears,** because its link was renamed, removed or disabled, is **shown as missing, not dropped**, and used again if the same id comes back (the simulator brief, function 18).
   - **One camera per link** (U10): `fmv` renders one camera per output link (ADR-0059 point 7, one compute task per link). The panel shows a link another camera uses as taken, and the server part refuses it.
   - **Sending:** `send` never blocks; `DROPPED` and `CLOSED` are counted, and `CLOSED` marks the output missing. Each pose goes as it is; the release limit is the link's (ADR-0058 point 2), and `uav-simulation` adds none.
   - **What the link says back** (its state for its senders, ADR-0059 point 5, e.g. above its release limit or no render slot; SDK 1.9.0 part U, `ChannelInfo.state()` and `stateDetail()`): the panel marks a camera's output, and each output in the Output list, "(not sending)" or "(degraded)", and the camera's form warns with the link's detail, e.g. "The output sends nothing: No destination". **The camera keeps sending in every state:** the link takes items in each, and `fmv` needs the poses to start sending again.
10. **Status** (monitor view): the cameras, running and stopped, each with its state (Running, Stopped, Platform gone, Target gone, Output missing; **from M10** Platform missing, function 19); the poses sent, `DROPPED` and `CLOSED`, per minute; extrapolations held at the 1.5 s limit, per minute; new snapshots received. **DEGRADED** while a running camera's output is missing. **An output link that is not sending or degraded keeps the status OK** (owner ABP A, 2026-11-17): the status text only counts it, e.g. "1 output not sending", while the camera keeps sending (function 9).

### The web part

11. **The Cameras panel** (ADR-0059 point 4), in the Simulation workspace only (`workspaces: ["simulator.simulation"]`), default pane right, the SDK's `Video` icon. It needs `plugin.uav-simulation.view`, beside the workspace's own view permission (`plugin.simulator.view`).
    - **The list:** one row per camera, named by its platform's name ("(no name)" without one), with its state, its pointing mode and its output, and a Start or Stop button for users with `run`.
    - **The form** (users with `plugin.uav-simulation.edit`; read only for the others): the platform (from "New camera"), the pointing mode with its fields (only those of the chosen mode, as `visibleWhen` does in a settings form), the field of view, the frame size and rate, the Height, the Mission, the output, the checkbox **"Burn the camera's data into the video"** (the Overlay setting, CR-0055) and **the sway's settings** (function 14). **Save** and **Remove** (with a confirmation that names the camera).
    - **Units:** heights in metres, angles in degrees, the rate in degrees a second. The simulator's units are its own user setting (its function 8), which other plugins do not read.
    - **Live:** the panel reads the cameras from the GET endpoint and refreshes on its plugin topic, or every 2 s (the PCA chooses, and says so in its README).
12. **"New camera"**, an object action on one `core.symbol` in Simulation, for users with `edit` (function 2).
13. **Endpoints**, each checked on the server (overview 4.4):
    - `GET` the cameras and the outputs on offer: `plugin.uav-simulation.view`;
    - `POST` create, change, remove: `plugin.uav-simulation.edit`; every value checked against section 5's limits, and the platform and the output against functions 2 and 9;
    - `POST` start, stop: `plugin.uav-simulation.run`.
    - **The Overlay setting** (CR-0055): `GET /cameras` gives it in `settings.overlay`, and `POST /cameras/{id}` takes it.
    - **The latest pose** (from M9): `GET /cameras` gives each camera's latest pose. **From M10 it leaves out the pose's `objects`** (up to 32 tracks, about 7 KB a camera, function 23), and gives **`poseTracks`**, how many tracks that pose carried. Both are null while the camera does not run, and `poseTracks` also while its 3D models checkbox is off (function 24).
    - A refused request answers with a message the panel shows at the field or at the top.

## 4. The pose and its channel kind (with D8)

**A declared channel kind fits the pose** (CR-0048 point 4, approved by the owner 2026-11-16, ZB A; the PDA's SDK 1.9.0 CR, part P, D8; owner GQ2 A; ADR-0059 point 3), so **the pose is not an SDK type**. Written 2026-11-16 with the CR, approved with it; `fmv`'s brief (section 10.1) declares it. Until the CR is built, the pose geometry is plain Java with tests (the header's "Until D8 is frozen"), and the content is function 4's either way.
- **The kind is `fmv`'s:** `fmv`'s manifest declares it in `channelKinds` as **`camera-pose`**, so its id is **`fmv.camera-pose`**, with the payload's JSON Schema. **`fmv`'s brief owns the shape** (its output link, D6u); the fields below are the PDA's proposal for that declaration, from function 4, and `fmv`'s brief and this section change together. `uav-simulation`'s manifest names nothing of `fmv`'s.
- **Each pose is a `DeclaredItem`** sent with `channels().send(channel, item)`:
  - `kind`: `fmv.camera-pose`;
  - `id`: the camera's id, so that ECore's channel inbox and `fmv`'s compute task keep the newest pose per camera;
  - `label`: the platform's security label as stored (criterion 13), not in the payload;
  - `payload`: the JSON below, about 300 bytes. ECore checks it against `fmv`'s schema at `send` (CR-0048 point 4.4); a wrong pose is a bug in this plugin, never sent.
- **The outputs on offer** (function 9) are the channels whose `ChannelInfo.takesDeclared("fmv.camera-pose")` is true.

**The payload** (all numbers JSON numbers; angles in degrees, lengths in metres, times UTC):

| Field | Type, unit and limits | From |
|---|---|---|
| `camera` | string, the camera's id (a UUID), the same as the item's `id` | function 1 |
| `time` | string, ISO 8601 UTC with milliseconds (e.g. `2026-11-16T10:15:30.040Z`): the frame time | function 7 |
| `platform.position` | `[longitude, latitude, height]`: −180 to 180, −90 to 90, metres HAE (WGS84, ADR-0007) | functions 3 and 5 |
| `platform.heading` | at least 0 and below 360, from true north | function 4 |
| `platform.pitch`, `platform.roll` | −90 to 90 and −180 to 180; 0 from this plugin | function 4 |
| `platform.name` | string, 1 to 256 characters (`properties.name`'s limit); absent without one | function 3 |
| `pointing.azimuth` | at least 0 and below 360, relative to the heading, clockwise | functions 6 and 14 (the sway) |
| `pointing.depression` | −90 to 90, **positive down** (ST 0601's tag 19 is positive up: `fmv` writes −`depression`, its brief's 10.1; PCA-uav-simulation's finding 7) | functions 6 and 14 (the sway) |
| `pointing.roll` | −180 to 180; 0 from this plugin, plus the sway | functions 4 and 14 |
| `fieldOfView.horizontal`, `fieldOfView.vertical` | 0.1 to 120 and above 0 to 120; the vertical from the frame (function 4) | functions 4 and 5 (settings) |
| `frame.width`, `frame.height`, `frame.rate` | integers: 640 × 360, 1280 × 720 or 1920 × 1080; 1 to 30 frames a second | section 5 |
| `mission` | string, 1 to 64 characters; absent when empty | section 5 |
| `overlay` | boolean; **this plugin sends it in every pose**, `true` or `false`. Optional in `fmv`'s schema, absent meaning `false` (CR-0055 point 2) | section 5 (Overlay) |
| `objects` | array, 0 to 32 tracks: `id`, `symbol`, `position`, `heading`, `label` (CR-0059 part 3). **From M10, in every pose of a camera whose 3D models checkbox is on**, and **absent** while it is off (function 24); optional in `fmv`'s schema, absent drawing as before | section 11 functions 21 to 24 |
| `modelSoftness` | integer 0 to 3, the camera's Model softness (Off, Light, Medium, Strong; AKT A). **In every pose that carries `objects`**, and absent while they are absent; optional in `fmv`'s schema, absent meaning 0 | section 11 function 25 |

```json
{
  "camera": "0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b57",
  "time": "2026-11-16T10:15:30.040Z",
  "platform": { "position": [17.3, 62.4, 1000], "heading": 45, "pitch": 0, "roll": 0, "name": "Hawk 1" },
  "pointing": { "azimuth": 90, "depression": 30, "roll": 0 },
  "fieldOfView": { "horizontal": 20, "vertical": 11.33 },
  "frame": { "width": 1280, "height": 720, "rate": 25 },
  "mission": "RECCE NORTH",
  "overlay": false
}
```

**`overlay` came with CR-0055** (M9.2), a compatible change (an optional member): **`fmv`'s manifest gains it first**, since ECore refuses a pose with an unknown member at `send` (CR-0048 point 4.4); this plugin sends it after `fmv`, or in the same set.

**What the link says back** to its senders (function 9) is the link's channel state (SDK 1.9.0 part U, `ChannelRef.state`), not this kind.

## 5. Settings

**A camera's settings** (in the panel, stored with the camera; the server refuses a value out of its limits):

| Setting | Default | Limits |
|---|---|---|
| Pointing mode | Fixed angles | Track a point, Track an object, Fixed angles, Sweep; **from M11** Controlled (section 12 function 28) |
| Point (Track a point) | the platform's position when the mode is chosen | longitude −180 to 180, latitude −90 to 90 |
| Point's height (Track a point; Track an object when the target has no altitude) | 0 m (U5) | −1 000 to 10 000 m HAE |
| Target (Track an object) | none (the mode needs one before it starts) | an object in Simulation, not the platform |
| Azimuth (Fixed angles) | 0° (ahead) | 0° to 360°, relative to the heading, clockwise |
| Depression (Fixed angles, Sweep) | 30° | −90° to 90°, positive down |
| Sector (Sweep) | 315° to 45° | 0° to 360° each, relative to the heading; an end below the start wraps across north; not equal (U8) |
| Sweep rate | 10°/s | 0.5 to 90°/s |
| Horizontal field of view | 20° | 0.1° to 120° |
| Frame size | 1280 × 720 | 640 × 360, 1280 × 720, 1920 × 1080 |
| Frame rate | 25 frames a second | 1 to 30 |
| Height (where the platform has no altitude) | 1 000 m | 10 to 20 000 m HAE |
| Mission | empty (none) | 0 to 64 characters, any letters, as the simulator's radar (CR-0034); `fmv` fits it to ST 0601 |
| Output | none (a camera sends nothing until one is chosen) | an output channel that takes the pose kind (function 9) |
| Overlay: "Burn the camera's data into the video", `overlay` (CR-0055) | off; also for a camera stored before M9.2 | on or off; a change reaches the next pose, also while the camera runs, without a restart |
| Micro sway, `sway` (function 14) | off (owner AFQ); also for a camera stored before M9.2 | on or off; the values below are kept while it is off |
| 3D models, `models` (M10, section 11 function 24; owner AIK A, AIL A) | off; also for a camera stored before it and for one imported from an older file | on or off; a change reaches the next pose, also while the camera runs, without a restart |
| Model softness, `modelSoftness` (M10 RC3, section 11 function 25; owner AKT A, AKU A) | Light (1); also for a camera stored before it and for one imported from an older file | Off, Light, Medium, Strong: 0 to 3; shown only while 3D models is on, kept while it is off; a change reaches the next pose without a restart |
| Sway amplitude, `swayAmplitude` | 0.3° | 0° to 5° |
| Sway frequencies, `swayMinFrequency` and `swayMaxFrequency` | 0.5 to 3 Hz | 0.1 to 10 Hz each; the highest not below the lowest, equal for one frequency |
| Jolts a minute, `swayJoltsPerMinute` | 2 | 0 to 60 |
| Jolt strength, `swayJoltStrength` | 0.5° | 0° to 10° |
| Jolt decay, `swayJoltDecay` | 0.5 s | 0.05 to 5 s |
| Sway seed, `swaySeed` | a camera's own, drawn from its id, unless the request gives one | 0 to 2 147 483 647 |

**The sway's settings are as built** (`pca-uav-simulation/m9.2-camera` `c058452a`). They change from the next pose, like the others; the cameras' export (M10's plan point 13) carries them.

**Admin settings:** none in M9. How many cameras render at once is `fmv`'s compute threads (ADR-0059 point 7, ADR-0064), and the conversion slots ECore's (`emc2.conversions.max`).

## 6. Permissions

| Permission | For |
|---|---|
| `plugin.uav-simulation.view` | The Cameras panel and the GET endpoint |
| `plugin.uav-simulation.edit` | Creating, changing and removing cameras, and "New camera" |
| `plugin.uav-simulation.run` | Starting and stopping a camera |

The panel shows only in Simulation, so it also needs the workspace's `plugin.simulator.view`. **The demo realms' roles** get them as they have the simulator's three (the ESA's Keycloak sheet; the MCA asks the ESA): the role with `plugin.simulator.view` also `view`, the one with `edit` also `edit`, the one with `run` also `run`.

## 7. Interfaces

| Direction | What |
|---|---|
| Provides | Camera poses to the output channel each camera chooses (section 4). The Cameras panel and the object action "New camera" in Simulation. **From M11** (section 12): the channel kind `uav-simulation.camera-control` and one channel that takes it, which `mavlink` sends to; the web service `uav-simulation.scenario`, which the simulator uses |
| Requires (server) | SDK 1.9.0 part P: the declared channel kind (D8, CR-0048 point 4; section 4). SDK 1.8.0: a worker, timers, the store (a subscription with `inWorkspaces`), plugin documents, `channels().watch` and `send`, GET and POST endpoints, `Geodesy`, status. `sdkVersion` `^1.9.0` |
| Requires (web) | Web SDK 1.8.0: a panel and an object action with `workspaces`, the shared components and look, the plugin's endpoints |
| Uses (other plugins) | The `simulator`'s workspace and tracks (read only), and `fmv`'s output link. Both found at run time; missing ones are shown as such |
| Objects | Reads `core.symbol` objects in the Simulation workspace. **Writes none** |

**Dependencies:** none beyond the SDKs. **Internet access:** none. **Connections:** none. **Compute threads:** none.

## 8. Acceptance criteria

Criteria 1 to 13 and 19 run with the Java and web test kits (`FakePluginContext`, `FakeStore`, the fake channels and timers); 14 to 17 in the browser on port 18107; 18 end to end with `fmv`'s output link (F1). CR-0055's 20 and 21 run with the test kits, 22 in the browser. M9.2's 23 to 25 with the test kits, 26 in the browser.

1. **The manifest:** id `uav-simulation`, the three permissions, the panel with `workspaces: ["simulator.simulation"]`, the object action, `sdkVersion` `^1.9.0`; no `connections`, `internet`, `compute`, data types or channels of its own. **From M10** `sdkVersion` is `^1.10.0` (criterion 27).
2. **New camera:** on one `core.symbol` in a Simulation layer it makes a camera on it; on an object in View, on a layer that is not Simulation's, or on two objects it is refused. A second "New camera" on the same track opens the first camera (U2). A track with a simulator radar takes a camera (Q6 A).
3. **Limits:** each setting just outside section 5's limits is refused by the server with a message, and just inside it is kept; equal sweep bearings are refused; a 51st camera is refused (U1).
4. **Permissions:** without `view` the GET answers 403; without `edit` create, change and remove answer 403; without `run` start and stop answer 403; each checked on the server, not only hidden. Every endpoint declares the permission it needs (overview 4.4); none is without one.
5. **Stored:** after a restart of the test kit's context (`FakeDocuments` kept), every camera is back with its settings, stopped.
6. **Height:** a platform at `[17.3, 62.4, 500]` gives poses at 500 m; one at `[17.3, 62.4]` gives the Height setting (1 000 m by default).
7. **Fixed angles:** azimuth 90°, depression 30° on a platform with `direction` 45° give poses with azimuth 90° and depression 30° (relative); `direction` absent gives heading 0; pitch and roll 0; the vertical field of view of 20° at 1280 × 720 is 11.33° (±0.01°).
8. **Track a point:** a camera at `[17.30, 62.40]`, 1 000 m, heading 0, and a point at `[17.30, 62.41]`, height 0 (latitude ≠ longitude): azimuth 0° and depression within 0.05° of the ECEF line's (about 41.9°); a point straight below: depression 90°; a point due east: azimuth 90°; with heading 90°, the same point: azimuth 0°.
9. **Track an object:** a target moving east at 20 m/s under a still platform: each pose's azimuth and depression are those of the target's extrapolated position at the frame time (±0.05°), with updates that agree with the extrapolation (function 6's easing). After the target is deleted the angles stay the last ones, the state is "Target gone", and the poses go on.
10. **Sweep:** sector 315° to 45°, 10°/s: the azimuth is 315° at the start, 0° at 4.5 s, 45° at 9 s, 0° at 13.5 s and 315° at 18 s (±0.01°), across north and not the long way round.
11. **Between updates:** a platform at speed 50 m/s, `direction` 90°: 0.5 s after an update the pose lies 25 m east of it (±0.1 m, `Geodesy`), at 1.5 s 75 m, and at 3 s still 75 m (held); a new update moves the pose to it at once. Speed 0 or absent: no movement. The height: criterion 57.
12. **Frames:** at 25 frames a second, the fake timers give one pose every 40 ms, each with its tick's time; at 30, every 33 ms. A late tick sends one pose with its own time, not the missed ones.
13. **Running and output:** a stopped camera sends nothing; started, it sends to its chosen channel; the channel's link removed (`watch`) gives "Output missing", no sends and DEGRADED; the same `ChannelId` back resumes sending. A link chosen by one camera is refused for a second. A deleted platform stops the camera with "Platform gone". `CLOSED` marks the output missing; `DROPPED` is counted. The plugin submits no change request at any time (the fake store records none from it). **The label:** each pose carries its platform's security label as stored; a platform whose label changes sends the new one from the next pose.
14. **In the browser, the panel:** in Simulation only, not in View; a user without `edit` sees the cameras read only, one without `run` no Start; the form shows only the chosen mode's fields; values outside the limits show the server's message at the field.
15. **In the browser, "New camera":** on a track in Simulation, the panel opens with the new camera; not offered in View.
16. **In the browser, the state:** stopping the simulator's route, the camera keeps "Running" and its poses stay at one position after 1.5 s (the status's held count grows); deleting the platform shows "Platform gone".
17. **The status:** the monitor view lists the cameras and their states, and the poses sent per minute.
18. **End to end (with F1; the ITA's T2):** a camera on a track flying a route over the Sundsvall data, fixed angles, through `fmv`'s output link to an `fmv` input link on loopback: View shows the camera symbol moving with the track and its field of view arc in the pose's direction, and the FMV window plays. Stopping the camera stops the video; stopping the link shows "Output missing".
19. **The pose on the channel** (section 4; CR-0048 point 4): with `fmv`'s `camera-pose` schema declared to the fake channels, every sent item is a `DeclaredItem` of kind `fmv.camera-pose` with the camera's id as its `id` and the platform's label, and its payload passes the schema; criterion 7's camera gives `platform.heading` 45, `pointing.azimuth` 90, `pointing.depression` 30 and `fieldOfView.vertical` 11.33 (±0.01); an empty Mission leaves `mission` out. Only channels whose `takesDeclared("fmv.camera-pose")` is true are offered as outputs.
20. **The Overlay setting** (CR-0055): a new camera has `overlay` `false`; a `POST` with `true` keeps it and the `GET` gives it in `settings.overlay`; a value that is not a boolean is refused; without `edit` the `POST` answers 403.
21. **The overlay in the pose:** every pose carries `overlay`, `true` or `false`, as the camera's setting; a change while the camera runs reaches the next pose, and the camera does not restart; the tests' copy of `fmv`'s `camera-pose` schema (criterion 19) equals `fmv`'s manifest's.
22. **In the browser:** the checkbox "Burn the camera's data into the video" is off for a new camera, saves the setting, and is read only without `edit`; switched while the camera runs, `fmv`'s window shows the overlay come and go (with `fmv`'s criterion 42; the ITA's check, as the MCA relayed it: about 1.8 s after Save).
23. **The sway, repeatable** (V3): two cameras with the same seed and settings, started at the same time on the same platform, give the same pointing frame by frame; another seed gives another; a new camera, a camera stored before M9.2, and any camera with `sway` off send every pose as without sway; turning it off and on keeps the values.
24. **The sway's size and limits:** with no jolts, over 60 s every offset is at most the amplitude; with jolts, their number over 10 minutes is near the rate (±50 %), and each falls to 1/e of its step after the decay; a depression of 89° stays within 90° and an azimuth near 0° wraps; every pose passes `fmv`'s schema; each setting just outside its limits is refused.
25. **Paused:** with the platform held still (function 5), the pointing still sways.
26. **In the browser and the video:** the sway's fields in the camera's form, read only without `edit`; through `fmv`, the picture and ST 0601's tags 18 and 19 move with the sway.

**From M12's RC4** (owner BEJ A; numbered after criterion 56, placed here), with the test kit. **A frame's step** in 58 to 60 is the movement in the picture, in pixels, of the point that lay in its centre in the frame before, computed from the two poses: the point on that frame's centre ray, as far from the camera as the target's extrapolated position was; its difference from the next frame's step is the length of the difference of the two.

57. **The height between updates:** a platform at speed 10 m/s and 500 m, then 1 s later at 502 m: its poses are at 502 m at that update, 503 m 0.5 s after it, 505 m 1.5 s after it and still 505 m at 3 s; after the next update at 504 m they start from 504 m. Held: after the first update, after an update 2 s after the one before, when the update before had no altitude, and after one with speed 0 that follows one with speed 10 m/s. Two updates 0.1 s apart keep the climb rate from before. A platform without `speed` that climbs keeps its position while its height goes on; from 1.5 s after its last move its poses are at the stored altitude, whether or not updates with the same values come. A new snapshot with the same values changes nothing. From 500 to 1 500 m in one update, beyond the limit for "far": 1 500 m, held. A track in `objects` that climbs at 19 999 m goes as 20 000 m, and the pose passes the schema. A Track an object's target the same way, and an air track in `objects` too.
58. **On a slope, smooth:** Track an object from a still platform, the target at 5 m/s up a 22° slope, about 500 m away, 7° wide, 1280 × 720, at 15 and at 25 frames a second, updates each second and each up to 0.1 s late: no frame's step differs from its neighbours' by more than 3 pixels.
59. **The platform's own updates do not show at the target:** as 58, with the platform flying at 10 m/s and its updates late in the same way.
60. **A sharp turn:** as 58 on level ground, with a 90° turn anywhere between two updates: no difference above 10 pixels. One second after the update that shows the turn, the angles are those of the target's extrapolated position (±0.05°) if no other update has moved it.
61. **Not eased:** the first pose after the start, and the first after another target, another mode or another platform, aim at the target's extrapolated position at once (±0.05°); so does the first after a target moved beyond a limit for "far". With the updates stopped, all poses of a Track an object camera without the sway have the same position and pointing from 1.5 s after the last one, or from 2.5 s when the target or the platform was climbing without a horizontal movement. Fixed angles and Sweep give the same angles as before RC4, and Track a point and Controlled's look-at point too while the platform's height does not change. Every pose passes `fmv`'s schema, unchanged.

## 9. Out of scope (M9)

- **An export and import of cameras** (Q8; M10, L6: section 10 function 19). A scenario imported as new gives its tracks new ids, so the cameras on the old ones show "Platform gone".
- A platform in View, such as a real ship (Q7 A: Simulation only in M9).
- Drawing the camera's view in Simulation: View shows it through the `fmv` input link (ADR-0059 point 4). **M10 draws the field of view** (section 10 function 18).
- Gimbal limits and slew rates, zoom while running, a camera's offset from its platform's point, platform pitch and roll. (A climb rate between updates came with M12's RC4, function 5.)
- Aiming with the terrain: the point's and the target's height are values, not looked up (U5).
- What the video shows, the rendering, the encoding and the imagery: `fmv`'s and ECore's (ADR-0058 point 5, ADR-0059 points 7 and 8).

## Assumptions U1 to U18 (the PDA's; U11 and U12 approved, AHY A and AHZ A; U13 to U17 approved, APG A)

- **U1, at most 50 cameras:** a bound on the stored documents and the panel; far above what `fmv`'s compute threads render at once (about 1.5 cores per 720p camera, ADR-0059 point 7).
- **U2, one camera per track:** a track may have a radar and a camera (Q6 A), but not two cameras. Two cameras on one UAV are two tracks flown together, as ADR-0058 had it for the radar.
- **U3, the camera at the platform's point:** no lever arm; at a UAV's size it is invisible in the video.
- **U4, 1.5 s, and no smoothing of positions:** the simulator ticks once a second and a late tick comes up to about 0.1 s late; 1.5 s covers that and still stops a paused platform within 1.5 s. A route's turn then shows as one small step a second of the platform; smoothing it would put the camera where the track never was. **Changed by the owner (BEJ A, 2026-12-26):** the height goes on at its climb rate (function 5), and the aim at a moving target is eased (function 6): an aim is not a position, and a real gimbal does not jump either.
- **U5, heights given, not looked up:** `uav-simulation` has no terrain data (the terrain is `fmv`'s, ADR-0059 point 8), so a point's or a target's height is a value (default 0 m HAE). The centre then misses a point on a hill by about its height over the tangent of the depression. **With D8** the pose could carry the point instead of the angles for the two tracking modes, so that `fmv` aims with its terrain; the PDA weighs it there.
- **U6, the target in Simulation:** Q7 A puts the platform in Simulation; the target too, since the plugin reads that workspace only.
- **U7, a lost target holds the angles:** the video stays useful, and the panel says why; stopping would end a stream another system may be recording.
- **U8, equal sweep bearings refused:** a sweep all round would need a direction of its own (always clockwise); not asked for.
- **U9, cameras run apart from the simulation:** `uav-simulation` reads objects only (ADR-0059 point 2) and has no view of the simulator's state; a still picture shows a paused simulation.
- **U10, one camera per link:** `fmv` renders one camera per output link (ADR-0059 point 7); two cameras need two links.
- **U11, the tracks' record only while a camera with its 3D models checkbox on runs** (M10, section 11 function 21; **approved by the owner, AHY A, 2026-11-24**): the tracks in the pose need every modelled track of Simulation, which function 20's subscription by id no longer gives, so a second subscription of Simulation comes back, as M9's function 3 had it. It exists only while a camera runs (from function 24, a camera with its 3D models checkbox on), and keeps only the tracks with a model, so a Simulation without a running camera costs what V6 made it cost. A subscription by area round the cameras (`ObjectQuery.within`) would carry less, but must be made again as the cameras move.
- **U12, "in view" means in the camera's field of view, not on its ground footprint** (M10, section 11 function 22; **approved by the owner, AHZ A, 2026-11-24**): a track is in view when it lies **in the camera's field of view, widened by the angle its model's length subtends**, as **ADR-0067 point 4 now says** (amended by the ACA, owner AIE A, `4d8858cc`). A test on the ground footprint would leave out an aircraft in the picture whose ground point lies outside it; for a ground track on flat ground the two are the same test. CR-0059 part 3 point 3 kept the ADR's earlier words, "within the view's footprint with a margin of one model length"; the ADR and this brief rule.
- **U13, Controlled follows the item whole** (M11, section 12 function 28): the item's field of view replaces the camera's setting, and `north` is turned into the heading's frame at each frame; the plan says the item holds "the field of view from the zoom", so the zoom is the controller's.
- **U14, before and after the items** (function 28): Fixed angles' pointing until the first item; the last state held with no time-out, a look-at point too, as the plan's "holds its last pointing when none come".
- **U15, any platform may be Controlled, and the channel is always offered** (functions 27 and 28): `uav-simulation` cannot tell a `mavlink` vehicle from another track without reading `mavlink`'s field, and needs not; a sender finds the channel before any camera is set to it.
- **U16, a stopped Controlled camera keeps its newest item** (function 29), so it starts where the controller pointed it; a camera in another mode drops them.
- **U17, the scenario's cameras** (functions 31 to 34): the interface and report shapes, `POST /cameras/scenario` with function 19's limits (1 MiB, 50 cameras, 409), the export through `GET /cameras/export` (`edit`, so a user without it exports no cameras), and the new platform refused when it is the camera's own target (as Track an object refuses the platform as its target).
- **U18, the point aimed at is eased, not the angles** (M12's RC4, function 6): with eased angles, an update of the platform that comes 0.1 s late at 40 m/s would move the camera 4 m under an unchanged direction, and the picture by about 80 pixels at 500 m and 7° wide. With the point eased, the target stays where it was in the picture.

## 10. M10: the panel's buttons, the field of view, the cameras' file and following by id

M10's plan V1 and V4 to V6 (owner AFJ A; ADR-0066 point 4). Built against **SDK 1.10.0** (`sdkVersion` `^1.10.0` with function 20, which uses `ObjectQuery.ids`; criterion 27), from `integration/sdk-v1.10`. The names and values below are starting values; PCA-uav-simulation's build records what it chose in its README, and the PDA records it here after the build.

### 10.1 Functions

**The panel (V1):**

15. **"New camera" in the Cameras panel** (as the simulator's Sensors panel has "New sensor"): a button at the list's head for users with `edit`. With exactly one `core.symbol` of Simulation selected, it makes a camera on it, as the object action does (function 2, with its refusals and U2); otherwise it says "Select one track in Simulation first". The object action stays.
16. **"Select on map" for Track a point:** a button beside the point's longitude and latitude. It calls the map view's `map.pickPoint()` (SDK 1.1.0) and puts the clicked position into the two fields (longitude first, ADR-0007), unsaved until Save. Escape or a right-click cancels and leaves the fields as they were. Without a map view in Simulation the button is not shown.
17. **Save with a deleted target** (ACW A, finding 1): a camera whose target is gone (`Target gone`, U7) **can be saved**. The server accepts a change that keeps the gone target's id, so the camera keeps holding its angles, and one that names a new target or another mode. **A refused Save always says why** at the field or at the top (function 13); it is never silent.

**The field of view on the map (V4; ADR-0066 point 4, Q8 A):**

18. **An overlay in Simulation**, drawn by the web part with SDK 1.4.0's overlay items `area` and `line` (`map.createOverlay()`), as the simulator draws its coverage; never an object, never stored or sent to an output, never in View:
   - **for each running camera,** from its latest pose with the sway: **the footprint** (drawn only; which tracks go in the pose is the field of view's test, function 22 and U12), the polygon where the frame's four corner rays meet the ground, and **the line of sight**, from the camera to where the centre ray meets it;
   - **the ground is flat at 0 m HAE** (ADR-0066 point 4; `fmv`'s ground without height data, O5 of its brief), on the WGS84 ellipsoid, the rays from the camera's position and height with the pose's heading, pointing and field of view, as `fmv` aims them;
   - **a ray at or above the horizon,** or meeting the ground beyond **20 km**, is cut at 20 km along its direction on the ground; such a corner is drawn with a dashed edge, so the footprint is plainly not a ground point there; a line of sight that meets no ground is drawn dashed to 20 km;
   - **how often:** the web part reads `GET /footprints` **twice a second** (while the overlay is shown, Simulation is the workspace and a camera runs; none otherwise); the server part answers from the last pose of each camera, kept by its worker;
   - **who sees it:** `GET /footprints` needs `plugin.uav-simulation.view`, and the Simulation workspace's view permission (`plugin.simulator.view`) as the cameras' list does (ADR-0059 point 5). **In M10 that is what "the user can read the platform" (ADR-0066 point 4) means**: the platform is in Simulation, whose view permission is the read access (ADR-0039). Access by label comes later (ADR-0022 point 8; the data model's README, "Security label"); then this endpoint filters by the platform's label as the store does;
   - **the answer:** per camera its id, the camera's position, the footprint's four corners and the centre's ground point, each `[longitude, latitude]`, and which were cut;
   - **the look:** the UXA's (M10's plan U1), from the theme's tokens; the footprint's outline and a light fill, the line of sight thinner;
   - **a switch** in the Cameras panel, "Show fields of view" (on by default), kept per user in the panel's own setup share.

**The cameras' file (V5; Q12 A):**

19. **Export and Import** in the Cameras panel, for users with `edit`:
   - **Export** downloads `uav-simulation-cameras.json`: a format version (1), the plugin's version, the time, and every camera with its settings (the sway's and the overlay's included), its output link by id and name, and **its platform and target by id and name**. Nothing secret is in it (a camera has no credential). `GET /cameras/export`, `plugin.uav-simulation.edit`;
   - **Import** reads such a file in the browser and posts it (`POST /cameras/import`, `edit`, at most 1 MiB; the server checks every value against section 5's limits and U1's 50 cameras). **A newer format version is refused whole.** Each camera is **added**, stopped, never replacing one:
     - its platform is found **by id** in Simulation, else **by name** when exactly one `core.symbol` there has it; else the camera is kept with **"Platform missing"** (Q12 A), stopped, and cannot start. This is the one case of a camera without a platform (function 2 refuses one otherwise). **"Platform missing"** is a state like "Platform gone" (function 10), shown in the list and the status; the camera's form then has **"Use selection"** at the platform, as Track an object has for its target: one Simulation track selected, it becomes the platform, by function 2's rules (U2 included), saved with Save;
     - its target the same way, else `Target gone` (U7);
     - its output by the link's id, else `Output missing`;
     - a track that already has a camera (U2) takes none, and the imported one is kept with "Platform missing";
   - **the report** after an import: one line per camera, added or kept with what is missing, shown in the panel.

**Following by id (V6; CR-0056 part 4, G27):**

20. **The platform and the target by id** (replaces function 3's record of every `core.symbol`): the worker subscribes with `ObjectQuery.all().inWorkspaces("simulator.simulation").ids(<the platforms' and targets' ids>)`, at most `ObjectQuery.MAX_IDS` (500; U1's 50 cameras need at most 100):
   - **when the set changes** (a camera added, removed, given a new platform or target), it subscribes anew and ends the old subscription; the new snapshot replaces what it held;
   - **with no camera**, it holds no subscription (`ids` refuses an empty set);
   - **"New camera"** and **Import** still need a `core.symbol` of Simulation that the record no longer holds: the server part checks it with one `store().query(ObjectQuery.all().inWorkspaces("simulator.simulation").ids(Set.of(id)))` before it accepts it, and Import's search by name with one query of Simulation's objects (`inWorkspaces("simulator.simulation")`, at most 10 000), keeping its `core.symbol`s of that name (`ObjectQuery` has no filter by type);
   - so at 1 000 moving tracks the worker gets only its cameras' updates, not 1 000 a second, **while no camera runs**; from M10's section 11, a running camera with its 3D models checkbox on adds the tracks' record (function 21, U11).
   - **Until ECore has C5**, the test kit's `FakeStore` follows ids already; ECore's store answers by id from C5.

### 10.2 Acceptance criteria (M10)

Criteria 27, 29 and 31 to 35 run with the test kits; 28, 30 and 36 in the browser.

27. **"New camera" in the panel, and the manifest:** `sdkVersion` `^1.10.0`; with one Simulation track selected it makes a camera; with none, two, or a View object it says why; a track with a camera opens that camera.
28. **Select on map (browser):** the button fills the point's longitude and latitude from a click (a point where latitude ≠ longitude lands in the right fields); Escape leaves them.
29. **Save with a deleted target:** after the target is deleted, a change of the Mission saves, the state stays `Target gone`, the angles hold; a new target saves and tracks it; every refused Save has a message.
30. **The field of view (browser):** a running camera over the Sundsvall data shows its footprint and line of sight in Simulation, moving with the platform and the sway, and none in View; with depression 0 the far corners are cut at 20 km and dashed; switching "Show fields of view" off hides it.
31. **The footprint's geometry:** a camera at `[17.30, 62.40]`, 1 000 m, heading 0, depression 90 (straight down), horizontal field of view 30°, vertical 17°: the footprint's corners lie about ±268 m east and ±149 m north of the camera's point on the ground (±1 m, from `tan` of half the field of view at 1 000 m), longitude before latitude; with depression 30° the centre lies about 1 732 m north (±2 m); `GET /footprints` without `view` answers 403.
32. **The export:** every camera is in the file with its settings, sway and overlay included, its platform's, target's and output's ids and names; without `edit` the export answers 403.
33. **The import:** a file of three cameras into a Simulation whose platforms have new ids but the same names finds them by name; one with no match is kept "Platform missing", stopped, cannot start, and takes a platform by "Use selection" and Save; a newer format version is refused whole; a value outside section 5's limits is refused with its camera named; a 51st camera is refused.
34. **By id:** with two cameras, the worker's subscription names their two platforms and one target; adding a camera subscribes anew; while no camera runs, updates of other tracks never reach the worker (the fake store's deliveries; a running camera with its 3D models checkbox on adds function 21's record); removing the last camera ends the subscription.
35. **New camera without the record:** "New camera" on a Simulation track the worker does not follow is checked by a query by id and accepted; on an id that is not there it is refused.
36. **Live (the PCA's browser check, then the ITA's T1):** at 1 000 simulated tracks the plugin's worker load stays near what one camera costs, and the field of view follows the camera. **From section 11**, that holds while no camera with its 3D models checkbox on runs (function 24, off by default); with such a camera running, the tracks' record (function 21) costs about what M9's record did.

## 11. M10: the tracks in the pose, for `fmv`'s 3D models (ADR-0067, CR-0059)

ADR-0067 points 4 and 6 (accepted, owner AHK A) and CR-0059 part 3 (approved, AHQ A; TQ3 AHT A: each track's label as its policy and classification only; TQ4 AHU A and TQ5 AHV A: the table). Built against **SDK 1.11.0** (`sdkVersion` `^1.11.0`: `context.models()`, CR-0059 parts 1 and 2), from `integration/sdk-v1.11`, **which opens after 1.10.0's freeze** (owner AHG): until then nothing of this section is built. **`fmv`'s manifest gains `objects` first** (its brief, section 12 function 39), since ECore refuses a pose with an unknown member at `send`. The values below are starting values; PCA-uav-simulation's build records what it chose in its README, and the PDA records it here after the build.

### 11.1 Functions

21. **The tracks' record** (U11): **while at least one camera with the 3D models checkbox on runs** (function 24), the worker holds a second subscription, `ObjectQuery.all().inWorkspaces("simulator.simulation")`, besides function 20's by id, and keeps a small record of **each `core.symbol` there whose symbol has a model** (`context.models().forSymbol`, CR-0059 part 2), dropping every other object at once:
    - per track: its id, its symbol's standard and SIDC, its position (longitude, latitude, and the altitude when the geometry has one), its `direction` and `speed`, its label's policy and classification, the update's time (on ECore's clock, as function 5), from M12's RC4 its climb rate (function 5), and its model's id and length;
    - **a new snapshot replaces the record**, as in M9's function 3; **a delete** takes the track out, and **an update** replaces its entry, or takes it out when its symbol now has no model, or it is no longer a `core.symbol`;
    - **when the last such camera stops** or its checkbox is switched off, the subscription ends and the record is dropped; the first such camera to start, or to have it switched on, subscribes again.
22. **Which tracks a pose carries** (ADR-0067 point 4), at each frame time (function 7):
    - **not the camera's own platform**; every other track of the record may be in, the camera's target too;
    - **the distance first, once a second per camera:** on a one-second timer, the worker makes for each running camera the list of the record's tracks that lie within **20 km** of the position of **the camera's last pose**, on the ground (the geodesic distance, `Geodesy`), from each track's last position. So each frame looks only at that shorter list. **Not once per track update** (the MCA, 2026-11-28, from PCA-uav-simulation's build): a track that stands still sends no updates, so the camera's own flight would never bring it into the list. The cost is the same, about one test per track and camera a second (CR-0059 part 3 point 6);
    - **then, per frame:** each such track is **extrapolated** to the frame time as the platform is (function 5: along its `direction` at its `speed`, at most 1.5 s, the height at its climb rate from M12's RC4, the heading held; without `speed`, or with 0, only the height), and kept if it is **in view** (U12):
      - the direction from the camera to it, in the camera's frame from **the pose's full pointing** (heading, azimuth, depression and roll, the sway included), lies within **both half-angles** of the field of view, horizontal and vertical, each widened by the angle the model's length subtends at its distance (`atan(length / distance)`);
      - **a track nearer than its model's length** counts as in view;
      - **an air track** is tested at its height. **A ground track** is tested along the vertical at its position from 0 m HAE to the camera's height, any point of it in view counting, since its ground height is `fmv`'s terrain and not known here;
    - **nearest first**, by the straight-line distance from the camera's position to the track's (a ground track at 0 m HAE), **at most 32**; the rest are counted (`tracks over the cap`).
23. **The `objects` member** (CR-0059 part 3 point 1), in every pose of a camera whose 3D models checkbox is on (function 24), an empty array when none is kept:
    - `id`, `symbol` (`standard`, `sidc`), `position`, `heading` (the track's `direction`, 0 without one) and `label` (`{ "policy", "classification" }`, the track's stored label's policy name and classification);
    - **ground or air** (CR-0059 part 3 point 2): a track whose model is the tank or the truck, or that has no altitude, goes as a ground track, `[longitude, latitude]`, whatever altitude it has; the helicopter or the fighter with an altitude goes as an air track, `[longitude, latitude, height]`;
    - **the item's label stays the platform's** (section 4); each track carries its own label, and `fmv` applies the link's release limit to each (its brief, section 12 function 40). `uav-simulation` adds no limit of its own, as for the pose (function 9);
    - **its size:** 32 tracks are about 7 KB, within `DeclaredItem.MAX_PAYLOAD_BYTES` (64 KiB).

24. **The 3D models checkbox** (CR-0059 part 3 point 7; owner AIK A and AIL A, 2026-11-24: "so we can turn it off if it just looks bad"):
    - **in the camera's form**, beside "Burn the camera's data into the video" (the Overlay setting) and Micro sway: the checkbox **"Show the simulated tracks as 3D models"**, the setting `models` (section 5), for users with `edit`, read only for the others;
    - **off for a new camera**, and **off for a camera stored before it** and **for one imported from an older file** (function 19's Import: an entry without `models` is off), as the sway and the overlay are (AIL A);
    - **in the cameras' file:** the export writes `models` with the camera's other settings, and the import takes it back;
    - **in the endpoints** (function 13): `GET /cameras` gives it in `settings.models`, and `POST /cameras/{id}` takes it, a boolean, with `edit`;
    - **off, the camera's poses carry no `objects`**: the member is absent, not an empty list. So `fmv` draws no models and its frame's classification stays the camera's (`fmv`'s brief, section 12 function 39). **`fmv` has no switch of its own.**
    - **a change reaches the next pose**, also while the camera runs, without a restart, as the Overlay setting does.

25. **The models' softness** (owner AKT A and AKU A, 2026-11-30, in M10 as RC3; ADR-0067 point 5 as the ACA amends it on `aca/adr-0067-softness`):
    - **in the camera's form**, next to "Show the simulated tracks as 3D models" and **shown only while that checkbox is on**: the choice **"Model softness"**, Off, Light, Medium or Strong, the setting `modelSoftness` 0, 1, 2 or 3 (section 5), for users with `edit`, read only for the others. Hidden, it keeps its value;
    - **Light for a new camera**, and **Light for a camera stored before it and for one imported from an older file** (an entry without `modelSoftness`): the PDA's choice, as the owner's default, and the same rule as the overlay's, the sway's and `models`' (an old camera takes the new setting's default). Such a camera has `models` off unless it was switched on in RC1 or RC2, and then it gets the look the owner chose;
    - **in the cameras' file:** the export writes `modelSoftness` with the camera's other settings, and the import takes it back;
    - **in the endpoints** (function 13): `GET /cameras` gives it in `settings.modelSoftness`, and `POST /cameras/{id}` takes it, an integer 0 to 3, with `edit`;
    - **in the pose:** `modelSoftness` in every pose that carries `objects` (function 24's checkbox on), 0 included, and absent, as `objects` is, while the checkbox is off. `fmv` blurs the models' layer by a box 3, 3.5 and 5 px wide at 1280 × 720 for Light, Medium and Strong (AKZ A, ALA), scaled with the frame's width, and not at all at Off (0) (its brief, section 12 function 41). **`fmv`'s manifest gains it first** (its function 39), as for `objects`;
    - **a change reaches the next pose**, also while the camera runs, without a restart.

    **Status** (function 10): the tracks in the record, the tracks sent per pose (mean over a minute) and `tracks over the cap`, per minute.

### 11.2 Acceptance criteria (tracks)

Criteria 37 to 40, 42, 43 and 45 (except its form and live parts) run with the test kit (`FakePluginContext` with its `FakeModelLibrary`, `FakeChannels.declare("fmv.camera-pose", <fmv's schema>)`, `FakeStore`); 41 and 44 live or in the browser.

37. **The record and the manifest** (criteria 37 to 41 start with the camera's `models` `true`; 42 and 43 test it off): `sdkVersion` `^1.11.0`; with no camera running whose 3D models checkbox is on there is no second subscription; the first such camera to start subscribes, and stopping the last ends it; a track whose symbol has no model (a bomber, `110103`) is not kept.
38. **The choice:** the camera's own platform is never in `objects`; a track in view 19 km away is in, one 21 km away is not; a track that never updates comes in within a second once the camera has come within 20 km of it; a track behind the camera is not; an air track at 1 000 m in the field of view but above the ground footprint is in; a ground track whose 0 m point is just below the frame but whose vertical reaches into it is in; of 40 tracks in view the 32 nearest go, and 8 are counted.
39. **The fields:** a track at a point where latitude ≠ longitude, `direction` 90 and `speed` 10 m/s, 400 ms after its update, goes about 4 m east of its stored point, longitude first; a tank with an altitude goes as `[longitude, latitude]`; a helicopter at 500 m as `[longitude, latitude, 500]`; its label as `{ "policy": "NATO", "classification": "RESTRICTED" }`.
40. **The schema and the size:** every pose passes `fmv`'s `camera-pose` schema with `objects`; with 32 tracks its payload stays under 64 KiB; `GET /cameras` gives that camera's latest pose without `objects`, and `poseTracks` 32.
41. **Live (with `fmv`; the PCA's browser check, then the ITA's):** a simulator track in View, in the camera's view, shows its model in emcc's FMV window at its symbol's place; a track leaving the view, or moving beyond 20 km, leaves the video.
42. **The checkbox, off:** a new camera has `models` `false`, and so has a camera stored before it and one imported from a file without `models`; its poses have no `objects` member at all (not an empty list), with tracks in view; no second subscription is made for it; `GET /cameras` gives `settings.models` `false`.
43. **The checkbox, on and switched:** a `POST` with `models` `true` keeps it and the next pose carries `objects` (an empty list when no track is kept), without a restart; switched off again, the next pose has none; a value that is not a boolean is refused; without `edit` the `POST` answers 403; the export writes `models` and the import takes it back.
44. **In the browser:** the checkbox "Show the simulated tracks as 3D models" is off for a new camera, beside the overlay's and the sway's, saves the setting, and is read only without `edit`; switched while the camera runs, `fmv`'s window shows the models come and go.
45. **The models' softness** (function 25; with the test kit, the form in the browser): a new camera has `modelSoftness` 1, and so has a camera stored before it and one imported from a file without it; a pose with `objects` carries it (0 included), a pose without `objects` does not; a `POST` with 0 to 3 keeps it and the next pose carries it without a restart; 4, −1, 1.5 or `"light"` are refused; without `edit` the `POST` answers 403; the export writes it and the import takes it back; in the form the choice "Model softness" shows Light for a new camera, is shown only while the 3D models checkbox is on, keeps its value while hidden, and is read only without `edit`; live, Strong makes the models' edges in `fmv`'s window visibly softer than Off.

## 12. M11: the camera's control channel, the cameras in a scenario, a camera's new platform

M11's plan V1 to V3 (points 20, 21 and 23; owner ANJ B, ANU A; ADR-0069 point 9, which amends ADR-0059's context and points 1, 4 and 6 in place). **Approved by the owner (2026-12-07, APG A), with U13 to U17.** Built on the SDK this plugin already declares: declared channel kinds came with SDK 1.9.0 (CR-0048 point 4), a plugin's own service keys too. **No SDK change.** The `mavlink` brief is the sender's side.

### 12.1 Functions

**The control channel (V1; ADR-0069 point 9):**

26. **`uav-simulation` declares the channel kind `camera-control`** in its manifest's `channelKinds`, so its id is **`uav-simulation.camera-control`**, with the payload's JSON Schema of section 12.2. **This plugin owns the shape;** `mavlink` sends it. Its README documents the interface, in place of its line that it declares no channel kind.
27. **It offers one channel that takes it**, while the plugin runs, whether or not a camera is in "Controlled":
   - `ChannelSpec.of("camera-control", "Camera control", "uav-simulation").declaredKinds(Set.of("uav-simulation.camera-control")).kinds(Set.of())`, offered with `offer(spec, worker, toMessage, toDeclared)` as `channels.md` shows it: `toMessage` for the SDK's items, which this channel never takes, and `toDeclared` for the control items, to the cameras' worker;
   - **it belongs to no output link and sends nothing out of emcc,** so it has no highest classification (ADR-0037 point 8 does not apply; ADR-0069 point 9). Its state stays `READY`;
   - **ECore checks each item** against the schema and `DeclaredItem.MAX_PAYLOAD_BYTES` at `send`, so the worker gets only valid ones.
28. **The fifth pointing mode, "Controlled"** (ADR-0069 point 9; amends ADR-0059 point 1):
   - **the camera follows the newest item for its platform**: the item's `id` is the platform's object id (a `mavlink` vehicle), and ECore keeps the newest per id;
   - **angles** (`pointing`): the azimuth and depression as sent; with `relativeTo` `north`, the azimuth relative to the heading is the sent azimuth minus the platform's heading at the frame time, modulo 360°;
   - **a point to look at** (`lookAt`): aimed as Track a point (function 6) with the item's longitude, latitude and height, each frame from the platform's extrapolated position;
   - **the field of view:** the item's `fieldOfView.horizontal` replaces the camera's setting while the camera is Controlled; the vertical follows from the frame, as function 4 has it;
   - **until the first item,** the camera points as Fixed angles' settings say (azimuth and depression); **when items stop,** it holds the last state it was given (angles, or the point it looks at), with no time-out;
   - **the micro sway** (function 14) is added as in the other modes; `mavlink` reports the commanded state without it (ADR-0069 point 9);
   - **a camera on a platform that is not a `mavlink` vehicle** may be Controlled too: it then holds Fixed angles' pointing until an item for that platform comes.
29. **Items for a platform without a Controlled camera** are counted (`camera-control dropped`, one per item: a handed-over vehicle without such a camera adds about one a second, as intended, so the count shows a controller pointing at nothing) and dropped; **items for a Controlled camera that is stopped** are kept as its newest, so it starts where the controller pointed it.
30. **The Cameras panel and the status:** "Controlled" in the pointing mode's list, with no fields of its own (Fixed angles' azimuth and depression shown greyed, as the start); the row's mode says `Controlled` or `Controlled (no commands yet)`. **The plugin's status** (function 10) counts the items for the last minute, as it counts the poses: `camera-control <n> received, <m> dropped`, shown while a camera is Controlled or either count is above 0. *(Drafted as "the worker's details"; the SDK gives a worker none, so the counts are in the status, as PCA-uav-simulation built them in V1. No SDK change: the status is where the Monitor shows a plugin's counts.)*

**The cameras in a scenario (V2; point 20, owner ANU A; amends ADR-0059 point 4):**

31. **A web service of this plugin's own, `uav-simulation.scenario`** (cardinality `one`, in `provides`); the simulator lists it in `uses` (the M11 plan's N3; the simulator's brief changes separately) and works without it. Its interface, which the README documents (the SDK's rule for a plugin's own keys) and which the simulator copies as its own type (plugins share no code):
    ```ts
    interface UavSimulationScenario {
      /** The cameras' part: today's cameras file (function 19), format version 1. */
      exportCameras(): Promise<unknown>;
      /** After the scenario's objects: the part back, with the scenario's old-to-new ids. */
      importCameras(part: unknown, remap: Readonly<Record<string, string>>, mode: 'as-new' | 'merge'): Promise<CamerasImportReport>;
    }
    interface CamerasImportReport { readonly lines: readonly { camera: string; name: string; outcome: 'added' | 'dropped'; missing?: readonly ('platform' | 'target' | 'output')[] }[] }
    ```
    Both reject with an `Error` whose message says why (a permission, a file refused whole); the simulator names it in its import's list and goes on.
32. **Export:** `exportCameras()` calls `GET /cameras/export` (function 19; `plugin.uav-simulation.edit`). The part is the cameras file as it is: every camera with every setting, its platform, target and output by id and name. A user without `edit` exports a scenario without cameras, and the simulator says so.
33. **Import:** `importCameras` posts `{ part, remap, mode }` to **`POST /cameras/scenario`** (`plugin.uav-simulation.edit`, at most 1 MiB, the same checks as function 19's import; a newer format version refused whole):
    - **`as-new` first removes every camera** (stopping the running ones); `merge` adds to them, within U1's 50 (409 above, nothing added);
    - **the platform:** the id `remap` gives it, else **its own id when that object still exists** in Simulation (a `mavlink` vehicle survives "As new" on the same server, ADR-0069 point 11), else **the camera is dropped and named** (`missing: ['platform']`). Unlike function 19's file, no search by name and no "Platform missing";
    - **a platform that already has a camera takes none** (U2): the camera is dropped and named;
    - **the target** the same way, else kept with `Target gone` (U7); **the output** by the link's id, else `Output missing`;
    - every camera added comes **stopped**; the report has one line per camera.

**A camera's new platform (V3; point 21):**

34. **The platform is a field of the camera's form, like the target,** with **"Use selection"**, at any time and not only when the platform is gone or missing: one `core.symbol` of Simulation selected becomes the platform, by function 2's rules (a symbol in Simulation, U2's one camera per track; not the camera's own target), saved with Save through `POST /cameras/{id}` with `platform`, which the server part already takes. The camera keeps its other settings; a running camera goes on with the next pose from the new platform. A camera whose platform is gone offers this in place of "choose New camera on another track". **The form's two "Use selection" buttons get names of their own** for a screen reader, which start with the visible text (WCAG 2.5.3, label in name): "Use selection as the platform" and "Use selection as the target", from SDK 1.13.0 by `Button`'s `label` (CR-0062 part 2, if the owner approves it). **Until then** they keep the name "Use selection" and are told apart only by their group: each button sits with its field in a group named by the field (`role="group"` with `aria-label` "Platform" or "Target"), which needs no SDK change.
35. **"Simulation" in place of "Scenario"** (owner **APS A**, 2026-12-07; the simulator's function 57): in every text this plugin shows a user, the simulator's file and its export and import are a **simulation**, not a scenario: the import's report lines and its errors (e.g. "the store could not look up the simulation's tracks", "<n> cameras in the simulation; nothing was added"), the README's user-facing text and any tooltip. **The internal names stay:** the web service `uav-simulation.scenario` and its interface's names, the endpoint `POST /cameras/scenario`, the `remap` and the code.

### 12.2 The control item's payload

Each item is a `DeclaredItem` of kind `uav-simulation.camera-control`: `id` the platform's object id, `label` the platform's security label, and this payload (angles in degrees, heights in metres HAE, times UTC). **Required: `time`, `fieldOfView` and exactly one of `pointing` (with all three members) and `lookAt`.** `additionalProperties` false at every level, so a later member is a compatible change made in this manifest first, as `overlay` was for `fmv.camera-pose`.

| Field | Type, unit and limits |
|---|---|
| `time` | string, ISO 8601 UTC with milliseconds: when the sender made the item |
| `pointing.azimuth` | at least 0 and below 360, clockwise |
| `pointing.depression` | −90 to 90, **positive down** (MAVLink's pitch is positive up: `mavlink` sends −pitch) |
| `pointing.relativeTo` | `vehicle` (relative to the platform's heading) or `north` |
| `lookAt` | `[longitude, latitude, height]`: −180 to 180, −90 to 90, −1 000 to 10 000 m HAE (as Track a point, section 5) |
| `fieldOfView.horizontal` | 0.1 to 120 |

```json
{ "time": "2026-12-07T10:15:30.040Z",
  "pointing": { "azimuth": 90, "depression": 30, "relativeTo": "vehicle" },
  "fieldOfView": { "horizontal": 12.5 } }
```
```json
{ "time": "2026-12-07T10:15:31.040Z", "lookAt": [17.31, 62.41, 0], "fieldOfView": { "horizontal": 12.5 } }
```

A neutral gimbal is sent as angles 0° and 0° relative to the vehicle (the `mavlink` brief, function 18).

### 12.3 Acceptance criteria (M11)

Criteria 46 to 53 run with the test kit (`FakeChannels` with the kind's schema declared, `FakeStore`); 54 in the browser; 55 live with `mavlink` and `fmv` (the `mavlink` brief, criterion 33).

46. **The kind:** the manifest declares `camera-control` with section 12.2's schema; both examples pass; a payload with both `pointing` and `lookAt`, with neither, with a depression of 91, a `relativeTo` of `east` or an unknown member does not.
47. **The channel:** the plugin offers `camera-control` taking only `uav-simulation.camera-control`, state `READY`, with no camera at all.
48. **Controlled, angles:** a Controlled camera on a platform heading 45° gets an item azimuth 90°, depression 30°, `vehicle`: its poses have azimuth 90° and depression 30° (without sway); with `north`, azimuth 45°.
49. **Controlled, look at, latitude ≠ longitude:** a platform at `[17.30, 62.40]`, 1 000 m, heading 0, and an item `lookAt` `[17.30, 62.41, 0]`: azimuth 0° and depression within 0.05° of the ECEF line's (about 41.9°), as criterion 8; with `[17.31, 62.40, 0]` the azimuth is about 90°, so the axes are not swapped.
50. **Holding and the start:** before any item the camera points as its Fixed angles settings; after items stop for 60 s it holds the last one; the item's field of view replaces the setting, and the vertical follows from the frame.
51. **Dropped:** an item for a platform with no camera, or with a camera in another mode, is counted `camera-control dropped`; one for a stopped Controlled camera is used when it starts.
52. **The scenario service:** `exportCameras` gives the cameras file; `importCameras` with `as-new` removes the cameras first, maps a platform through `remap`, keeps a platform whose id still exists and is not in `remap`, drops and names one that does neither, and drops a camera whose platform already has one; `merge` keeps the current cameras and refuses above 50 with nothing added; without `edit` both reject with a message.
53. **A new platform:** `POST /cameras/{id}` with another Simulation symbol's id moves the camera and keeps its settings; a platform that has a camera, the camera's own target, or an object outside Simulation is refused with the reason.
54. **In the browser:** "Controlled" in the mode list; the platform field's "Use selection" at any time; the scenario's export and import in Simulation carry the cameras (with the simulator's N3).
55. **Live:** a camera in "Controlled" on a `mavlink` vehicle turns as QGroundControl's gimbal control commands, and its video shows it through `fmv`.
56. **"Simulation" in texts** (function 35, APS A): no error or report text of `POST /cameras/scenario` or of the web part contains "scenario"; the endpoint's path and the service's name are unchanged.
