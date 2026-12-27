# Brief: mavlink

- Status: **Approved by the owner (2026-12-07)**: APE A, assumptions M1 to M15 as drafted (K1 may change M2 and M4; the PCA reports what it finds); APF A, Q1 A: a geoid height per link, default 0, AMSL = HAE − geoid height (function 10). Milestone: M11 · Tasks: D1 (brief), K1 to K5 (plugin) · Agent: PCA-mavlink (new; its browser-check port from the MCA).
- **The owner's decisions** (ADR-0069, accepted by the owner, ANZ A, 2026-12-07; M11 plan points 9 to 16, 23 and 24):
  - ANJ B: **a plugin of its own** that flies vehicles of its own and points `uav-simulation`'s camera through a channel kind `uav-simulation` declares;
  - ANK A: **MAVLink 2 only**; ANO A: **a codec of the plugin's own**, from the MIT message definitions;
  - ANL B: **guided flight, missions and the camera**, with missions the first to move to M12;
  - ANM A: **the telemetry QGroundControl needs**, with the video's address;
  - ANN A: **UDP to an admin's address and TCP on loopback, with no reply to a source address**;
  - ANP A: **the link is the trust boundary**; AOS A (CR-0061 part 5): **signing through ECore's `keyedSha256`**, so the plugin never holds the key;
  - ANQ A: **QGroundControl for checks by hand** (the ESA's E2), an ITA controller of its own for the specs;
  - ANW B: the simulator's ground-truth outputs carry the vehicles like any symbol in Simulation (the simulator's brief, N1).
- **The ESA's K1 finding** (`docs/handover/esa.md`, E2, 2026-12-07): **QGroundControl keeps talking to the first source port it sees for a vehicle** and ignores the same system from another port until it is restarted. So the link's UDP socket keeps its port across restarts (function 3, section 4).
- **Read first:** ADR-0069 (this plugin), ADR-0059 (`uav-simulation`; points 1, 4 and 6 as ADR-0069 amends them), the `uav-simulation` brief (its section 4, the pose; the camera-control kind, V1), `docs/plugins/reference/connections.md` (connection tasks, listening, "A keyed hash for a protocol's signing"), `docs/plugins/reference/channels.md` (declared channel kinds).
- **Read also:** ADR-0036 (connection tasks), ADR-0037 (links and the highest classification), ADR-0038 (declared fields), ADR-0039 (workspaces), ADR-0041 (saving), ADR-0042 (the layer lock), ADR-0030 (hosts only from settings), ADR-0060 (credentials), ADR-0065 (the settings export), ADR-0068 (the event table).
- **Built against SDK 1.12.0** (`sdkVersion` `^1.12.0`): `Ids.uuidV7()` for its ids, `TaskContext.keyedSha256` for signing, `STORE_UNAVAILABLE` handled as any refusal. Everything else is older: workers, timers, connection tasks, the store, plugin documents, declared fields, `channels().watch` and `send` with a `DeclaredItem`, endpoints, the Monitor.
- **MAVLink's numbers in this brief** (message ids, command ids, enum values) are the PDA's reading of MAVLink's `common.xml`. **The PCA takes every id, field, order and value from `common.xml` itself**, the file it writes the codec from; where this brief and `common.xml` differ, `common.xml` wins and the PCA reports it.
- **Updated 2026-12-07 after K1** (`pca-mavlink/k1-link`, merged into `integration/sdk-v1.12` as `cc921fae`; the risk gate passed with QGroundControl 5.1.5; the owner's choices in PCA-mavlink's session, numbered by the MCA): **M2 holds** (PX4, main 4 sub 1 shows "Ready"); **APN: M4 is replaced by four read-only parameters** (function 10's `PARAM_VALUE` row), since QGroundControl does not finish loading a vehicle that answers "no parameters"; **APO: `AUTOPILOT_VERSION` says PX4 1.15.0**, since QGroundControl warns below its newest stable PX4. Function 10's rows, function 12, criterion 36, M2 and M4.
- **Updated 2026-12-07 after K2** (`pca-mavlink/k2-flying`; the owner's choices in PCA-mavlink's session, numbered by the MCA): **APX:** the hand-over endpoints come in K2 (function 22, criterion 28); the Vehicles panel stays in K4. **APY:** `NAV_TAKEOFF` on the ground arms a disarmed vehicle, as PX4 does (function 11; criteria 12 and 16). **`SET_MODE` (11)**, the message QGroundControl sends for Return, Land and Hold, is in the codec and taken as `DO_SET_MODE` with no answer (function 11). Function 14's 5 s disarm also follows an arm without a takeoff, as built.
- **Updated 2026-12-08 after K3** (`pca-mavlink/k3-camera`, merged into `integration/sdk-v1.13` as `e17b0139`; the live check passed with QGroundControl 5.1.5; the owner's choices in PCA-mavlink's session, numbered by the MCA):
  - **`videoUri` is a port:** the UDP port an `fmv` output link sends to, e.g. `5600`. QGroundControl reads a `uri` without a scheme as `mpegts://0.0.0.0:<uri>` (functions 6 and 19, section 4, criterion 25).
  - **Three more requests are answered `UNSUPPORTED`:** QGroundControl also asks for `VIDEO_STREAM_STATUS` (270), `STORAGE_INFORMATION` (261) and `CAMERA_FOV_STATUS` (271). The video plays anyway (function 19, criterion 38).
  - **Each command is answered by the component it was sent to** (function 11, criterion 38).
  - **AQX:** `CAMERA_INFORMATION` has no field-of-view range, since the message has no field for it.
  - **AQY:** `VIDEO_STREAM_INFORMATION`'s frame size is 0, since the frame size is `uav-simulation`'s camera setting.
  - **AQZ:** a narrowest field of view above the widest turns that vehicle's camera off; its link is DEGRADED, and its state names the vehicle (functions 19 and 28, section 4, criterion 37).
- **Updated 2026-12-08 after K4** (`pca-mavlink/k4-signing`, merged into `integration/sdk-v1.13` as `625a3291`; the live check of signing passed with QGroundControl 5.1.5; the plan approved by the owner in PCA-mavlink's session):
  - **QGroundControl's key is a raw key:** QGroundControl 5.1.5 turns a passphrase into a key with PBKDF2 (salt `QGroundControl-MAVLink-Signing-v1`, 600 000 rounds). So an admin enters the key file's 64 hex digits there as a raw key. Its "Enable" (`SETUP_SIGNING`, sent unsigned) is not needed: QGroundControl finds the key from the vehicles' signed heartbeats (function 21, criterion 34).
  - **An unknown highest classification** offers nothing on the link and makes it DEGRADED, its state naming the classification. Camera items to `uav-simulation` are not filtered by it (function 23, the owner at the plan's approval).
  - **A key removed takes effect at the next restart** (corrected 2026-12-10 after `pca-mavlink/key-removal`; this note first said it stopped the running link): ECore reads the keys when it starts, so a running link keeps the key it had. `dropped: key not usable` stays as a guard. **`dropped: worker busy`** counts frames the link's worker could not take (function 29).
  - **`GET vehicles`** gives each link's `id`, `name`, `state`, `degraded`, `heard`, `signed` and its vehicles; a link that is not running has none. The mission fields stay empty until K5. The task's detail says `signed` or `unsigned` (functions 25 and 29, section 6).
  - **The Vehicles panel** is the plugin's first web part, on `^1.13.0` for `Button`'s `label` (function 25, section 6).
- **Updated 2026-12-09 after K5** (`pca-mavlink/k5-missions`, `f1e54053`, merged into `integration/sdk-v1.13`; the live check passed with QGroundControl 5.1.5: a planned mission uploaded, showed in the overlay, flew and landed at home; the owner's choices in PCA-mavlink's session, numbered by the MCA):
  - **ARG: a mission takes QGroundControl's camera items.** QGroundControl 5.1.5 starts every plan for a vehicle with a camera with `SET_CAMERA_MODE` (530), and writes the plan's gimbal setting as `DO_MOUNT_CONTROL` (205). A mission takes both, and `SET_CAMERA_ZOOM` (531) with them (function 15, criterion 39).
  - **ARH: a disarmed vehicle on the ground takes AUTO.MISSION and `MISSION_START`** and waits in Mission mode until it is armed, as PX4 does. QGroundControl's Start Mission sets the mode first and arms after, which function 15's "while armed" refused (functions 11, 12 and 15, criterion 40).
  - **As built:** `DO_SET_MISSION_CURRENT` (224) is `UNSUPPORTED` (`DENIED` while not handed over; function 11); `GET vehicles` gives the mission's count, current item and version, and `GET vehicles/{item id}/mission` each item's `seq`, `command`, `position` and `height` (section 6); the overlay's switch is the panel's checkbox "Show missions on the map" (function 26).

- **Updated 2026-12-13 for M12's D8 (plan point 11; ADR-0075, ASE C, ASR A, ASS A; CR-0068 part 4, approved AUM A): section 9, function 30 and criterion 41.** A vehicle's `home` is marked `x-emc2.kind: "position"`, so the shell's settings form draws it as one coordinates field with "Height from the terrain". `sdkVersion` `^1.14.0`. **For the owner's approval.**
- **Updated 2026-12-13 for M12's D11 (plan point 14; ADR-0058 point 2 amended, the owner's AUH A; extends ADR-0069 point 1): section 10, functions 31 to 33, criteria 42 to 45, assumptions M16 and M17.** Each vehicle whose camera is on and whose `videoUri` is a port on this machine is announced to `fmv`'s channel of the kind `fmv.vehicle-video`, so `fmv` makes the vehicle's video link itself. No SDK change. **For the owner's approval.**
## 1. Purpose

Lets a **MAVLink ground control station**, such as QGroundControl, fly emcc's **simulated UAVs** and point their cameras.
- **An admin** sets up a link to one controller in Settings › MAVLink, with the vehicles it may fly.
- **The vehicles** are tracks in the Simulation workspace. They stand disarmed at home until a user hands one to the controller.
- **The controller** arms, takes off, flies to points, uploads and runs missions, and points the camera. emcc tells it where each vehicle is, how it flies and where its video is.
- **The camera** is a `uav-simulation` camera on the vehicle in the pointing mode "Controlled"; its video comes through an `fmv` output link.

## 2. Kind and parts

- **Kind:** General. **Parts:** server (links, codec, flight model, vehicles, camera items) and web (the Vehicles panel and the mission overlay in Simulation, the settings form).
- **Plugin id** `mavlink`; **name** "MAVLink"; from the template; its module line in `server/pom.xml` (CLAUDE.md section 3).
- **No `internet`:** `mavlink` makes no outbound HTTP calls. Its links are declared connections (section 7).

## 3. Functions

### Links

1. **A link serves one controller** (ADR-0069 point 2). An admin (`settings.admin`) creates it in the settings, with:
   - its **transport**, UDP or TCP (function 3), and its addresses;
   - its **vehicles** (function 6), at most 8;
   - the **signing key's name** (function 21);
   - its **highest classification** (function 23);
   - **at most 8 links** (M1).
2. **The link's tasks:** each enabled link has one connection task for its socket and the codec, and one worker for its vehicles, their flight model and their writes (ADR-0036; no threads of its own). The task decodes, checks signatures and sends the messages to the worker; the worker sends the frames to send to the task. **Signing and checking happen in the task**, as only a connection task has `keyedSha256`.
3. **UDP** (ADR-0069 point 7; ANN A):
   - **one socket that sends and receives:** it binds to the link's `listen` address and port, and sends every frame to the controller's `host` and `port` as the admin set them (QGroundControl listens on 14550);
   - **the listening port is the admin's, never chosen by the system** (`listen.port` required, 1 to 65535). **It stays the same across a restart of the task, of the plugin and of emcc,** so QGroundControl, which keeps the first source port it sees for a vehicle, keeps hearing the vehicle (the ESA's K1 finding). A changed `listen.port` is a new source for QGroundControl: the settings form's description says that QGroundControl must then be restarted;
   - it binds to loopback unless the admin sets another address (`ListenAddress.from(link)`);
   - **it never replies to a datagram's source address** (ADR-0030); a datagram from another host than the controller's `host` is dropped and counted (`from another host`); its port is not checked;
   - a datagram may hold several frames; a frame never spans two datagrams.
4. **TCP** (ADR-0069 point 7): the link listens for one controller, binding to loopback unless the admin sets another address. A second connection while one is open is closed at once and counted (`second controller refused`). The stream is cut into frames at each start marker (function 9).
5. **The controller is "heard"** while a `HEARTBEAT` from it (a MAV_TYPE of `GCS`) arrived within the last 5 s. Telemetry is sent whether or not it is heard: a UDP link sends to its controller's address; a TCP link sends while a controller is connected.

### Vehicles

6. **A link's vehicles** (ADR-0069 point 3), each an item of the link's `vehicles` list, with a stable `id` (`x-emc2` `item.id`):
   - a **MAVLink system id**, 1 to 250 (255 is the usual ground station), unique within the link;
   - a **name**; a **symbol** (an SIDC, by default a friendly UAV, `10030100001103000000`, APP-6D Air, entity 110300, as `symbology`'s catalogue has it); a **security label** (by default the server's default label);
   - its **kind**, `multirotor` or `fixed-wing` (function 13);
   - its **home**: longitude, latitude and height in metres HAE;
   - its **camera** (function 18): whether it has one (default on), its widest and narrowest horizontal field of view (60° and 3°), and the **video stream's address** it tells the controller (empty by default; for QGroundControl the UDP port an `fmv` output link sends to on the controller's computer, e.g. `5600`, function 19);
   - **at most 8 vehicles a link** (M1).
7. **The vehicles are `mavlink`'s own tracks** (ADR-0069 point 3):
   - **one layer per link in the Simulation workspace** (`simulator.simulation`), named like the link, **locked** when `mavlink` makes it (ADR-0042), with the link's highest classification as its label. A user with Simulation's edit permission may unlock it; `mavlink` leaves that alone, and its own writes pass the lock;
   - **the labels:** the layer's label covers the layer, a vehicle's label the vehicle; the store does not relate the two (`permissions-and-labels.md`), so a vehicle may be labelled above its layer. Such a vehicle is still made and moved, but not offered on the link (function 23);
   - **each vehicle a `core.symbol`** with the data type **`mavlink.vehicle`** and the link's name as its `dataSource` at creation (a renamed link's vehicles keep it, model rule 14), its name, symbol and label from the settings, a `Point` `[longitude, latitude, altitude HAE]`, and the symbol's `direction` and `speed`;
   - **the declared field `vehicle`** (`mavlink`'s namespace, read only for other plugins, ADR-0038): `<the link's id>/<the system id>`, e.g. `0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b/1`. Other plugins know a vehicle by it (the simulator's brief, N1);
   - **ids by `Ids.uuidV7()`**. `mavlink` keeps each link's layer id and each vehicle's object id in its plugin documents (`link.<the link's id>`), so a restart finds them again;
   - **a layer or a vehicle that is gone is made again** when its link starts, the vehicle at home.
8. **Without the simulator, and changes to links and vehicles:**
   - **without the simulator** Simulation does not exist: when the store refuses the layer for its workspace, the link does not start, its state is `No Simulation workspace`, and it tries again every 30 s;
   - **A vehicle removed from the settings** is deleted; **a link removed** has its vehicles and its layer deleted (M15);
   - **A disabled link's** vehicles stay where they are, and its socket closes. Enabled again, they stand disarmed on the ground below where they were, as after a restart (function 16; M15).

### The protocol

9. **MAVLink 2 only, with `mavlink`'s own codec** (ADR-0069 point 6; ANK A, ANO A):
   - written from MAVLink's `common.xml` (MIT; its notice goes into the third-party notices, the MCA's), about 30 messages (the tables below); no generator and no MAVLink library;
   - **a frame:** the start marker `0xFD`, the payload length, the incompatibility and compatibility flags, the sequence, the system and component ids, a 3-byte message id, the payload, the CRC-16/MCRF4XX with the message's `CRC_EXTRA`, and the 13-byte signature when the incompatibility flag `0x01` is set. **A payload's trailing zero bytes may be cut**, its first byte never: the decoder fills them in, and the encoder cuts them;
   - **dropped and counted, never fatal:** a MAVLink 1 frame (`0xFE`), a bad CRC, an unknown message id (its CRC cannot be checked), an unknown incompatibility flag, a payload longer than the message allows, a truncated frame. The task goes on with the next frame;
   - **the sender's ids:** each vehicle is a MAVLink system (function 6) with its autopilot as component 1, and, with a camera, the camera as component 100 and the gimbal device as component 154. Each of these sends its own `HEARTBEAT`;
   - **sequence numbers** per vehicle and component, wrapping at 255;
   - **coordinates:** MAVLink's latitude and longitude in degrees × 10⁷, latitude first in its fields, are turned into emcc's `[longitude, latitude]` at the codec and only there, **tested with a point where latitude ≠ longitude**.
10. **What a vehicle sends** (ADR-0069 point 8; ANM A), only to its link, and only while its label is within the link's highest classification (function 23):

| Message (id) | Rate | What it says |
|---|---|---|
| `HEARTBEAT` (0) | 1 Hz from each component | the autopilot: `type` QUADROTOR (2) or FIXED_WING (1), `autopilot` PX4 (12, M2), `base_mode` and `custom_mode` (function 12), `system_status` STANDBY on the ground disarmed and ACTIVE armed; the camera: `type` CAMERA (30); the gimbal device: `type` GIMBAL (26) |
| `SYS_STATUS` (1) | 1 Hz | sensors present, enabled and healthy as a simulated vehicle has them; **a full battery** (100 %, 16 V) |
| `GPS_RAW_INT` (24) | 4 Hz | a 3D fix, 12 satellites, the position, the altitude AMSL (below), the ground speed and course |
| `ATTITUDE` (30) | 4 Hz | roll, pitch and yaw from the flight model (function 13), yaw the heading |
| `GLOBAL_POSITION_INT` (33) | 4 Hz | the position, `alt` in mm AMSL (below), `relative_alt` in mm above home, the velocity north, east and down in cm/s, the heading |
| `VFR_HUD` (74) | 4 Hz | air speed = ground speed (no wind, M3), heading, throttle 0 or 50 %, altitude AMSL (below), climb rate |
| `HOME_POSITION` (242) | 1 Hz and when asked | home's position and altitude AMSL (below) |
| `EXTENDED_SYS_STATE` (245) | 1 Hz | `vtol_state` undefined; `landed_state` ON_GROUND, TAKEOFF, IN_AIR or LANDING |
| `AUTOPILOT_VERSION` (148), `PROTOCOL_VERSION` (300) | when asked | capabilities MISSION_INT, COMMAND_INT and MAVLINK2, and COMPONENT_IMPLEMENTS_GIMBAL_MANAGER with a camera; **`flight_sw_version` PX4 1.15.0** (owner APO, after K1): `0x010F00FF`, the major, minor and patch in the top three bytes and the release type FIRMWARE_VERSION_TYPE_OFFICIAL (255) in the lowest, as PX4 sends it; version 2.0 |
| `COMMAND_ACK` (77) | per command | function 11 |
| `MISSION_COUNT` (44), `MISSION_REQUEST_INT` (51), `MISSION_ITEM_INT` (73), `MISSION_ACK` (47), `MISSION_CURRENT` (42, 1 Hz and on change), `MISSION_ITEM_REACHED` (46) | as the mission protocol asks | function 15 |
| `PARAM_VALUE` (22) | when asked | **four read-only parameters** (M4, owner APN after K1), the fewest with which QGroundControl finishes loading a PX4 vehicle: `SYS_AUTOSTART` INT32 4001 for a multirotor (PX4's generic quadcopter) or 2100 for a fixed-wing (its standard plane); `MIS_TAKEOFF_ALT` REAL32 20; `COM_RC_IN_MODE` INT32 4 (no stick input); `RC_MAP_ROLL` INT32 0 (no RC channel). Integers go **bytewise in the float field**, as PX4 sends them (no PARAM_ENCODE_C_CAST capability). `PARAM_REQUEST_LIST` gives all four (`param_count` 4, `param_index` 0 to 3); `PARAM_REQUEST_READ` by index or, with index −1, by name gives that one, and nothing for an unknown one (e.g. QGroundControl's `_HASH_CHECK`); `PARAM_SET` changes nothing and is answered with the value unchanged |
| camera and gimbal messages | function 19 | function 19 |

   - **Altitudes AMSL** (APF A, Q1 A): MAVLink's altitudes are above mean sea level, emcc's heights above the ellipsoid (HAE). Each link has a geoid height, the setting `geoidHeight` (metres, default 0): the geoid's height above the ellipsoid in the link's area. **Out, AMSL = HAE − `geoidHeight`; in** (commands, mission items, a point to look at), **HAE = AMSL + `geoidHeight`.** Heights above home (`relative_alt`, the RELATIVE_ALT frames) need no conversion. With 0, HAE is sent as AMSL. No geoid model ships.

11. **Commands** by `COMMAND_LONG` (76) and `COMMAND_INT` (75), each answered by one `COMMAND_ACK` with its result (`ACCEPTED`, `TEMPORARILY_REJECTED`, `DENIED`, `UNSUPPORTED`, `FAILED`):

| Command (id) | What the vehicle does | Refused when |
|---|---|---|
| `COMPONENT_ARM_DISARM` (400) | arms or disarms | disarming in the air (`DENIED`, also forced, M5) |
| `NAV_TAKEOFF` (22) | **on the ground and disarmed, it arms first** (owner **APY**, after K2: QGroundControl sends the takeoff to a disarmed vehicle, and PX4 arms on it); then climbs straight up (multirotor) or ahead along its heading (fixed-wing) to `param7`'s altitude, or 20 m above home when it is NaN; then holds (function 13). `DO_SET_MODE` (or `SET_MODE`) to AUTO.TAKEOFF does the same | not on the ground, or a target less than 1 m above the ground (`DENIED`) |
| `NAV_LAND` (21) | lands where it is, or at `param5`/`param6` when given; disarms on the ground | on the ground (`DENIED`) |
| `NAV_RETURN_TO_LAUNCH` (20) | climbs to at least 30 m above home, flies home, lands, disarms | on the ground |
| `DO_REPOSITION` (192) | flies to the point (`param5` to `param7`; NaN keeps that part), at `param1`'s speed when it is above 0; then holds there | on the ground |
| `DO_CHANGE_SPEED` (178) | `param2` as its commanded speed, within its kind's limits | – |
| `DO_CHANGE_ALTITUDE` (186) | climbs or descends to `param1` | on the ground |
| `DO_SET_MODE` (176) | the modes of function 12 | another mode (`DENIED`) |
| *the message* `SET_MODE` (11), not a command | taken as `DO_SET_MODE` with its `custom_mode` (PX4's, e.g. AUTO.RTL `0x05040000`), **with no answer:** MAVLink's old message has no `COMMAND_ACK`. QGroundControl sends it, up to three times, for Return, Land and Hold (K2). In the codec since K2 | another mode, or a vehicle not handed over: ignored and counted (as a denied command) |
| `DO_PAUSE_CONTINUE` (193) | `param1` 0 holds, 1 goes on with the mission or the last guided target | – |
| `MISSION_START` (300) | function 15, from `param1`'s item; **on the ground also disarmed** (owner **ARH**, after K5) | as function 15 |
| `DO_SET_MISSION_CURRENT` (224) | – | `UNSUPPORTED` once handed over, `DENIED` before, as the other flying commands (as built in K5) |
| `REQUEST_MESSAGE` (512) | sends that message once, if it is one this brief names | another message (`UNSUPPORTED`) |
| `REQUEST_PROTOCOL_VERSION` (519), `REQUEST_AUTOPILOT_CAPABILITIES` (520), `REQUEST_CAMERA_INFORMATION` (521), `REQUEST_VIDEO_STREAM_INFORMATION` (2504) | as `REQUEST_MESSAGE` for their message (older controllers) | – |
| `SET_MESSAGE_INTERVAL` (511) | – | always `UNSUPPORTED`: the rates are fixed (M6) |
| `DO_GIMBAL_MANAGER_PITCHYAW` (1000), `DO_GIMBAL_MANAGER_CONFIGURE` (1001), `DO_SET_ROI_LOCATION` (195), `DO_SET_ROI_NONE` (197), `SET_CAMERA_ZOOM` (531) | function 18 | no camera, or no camera-control channel (`UNSUPPORTED`, ADR-0069 point 9) |
| any other | – | `UNSUPPORTED` |

   - **Positions and altitudes:** `COMMAND_LONG`'s altitudes are AMSL (function 10). `COMMAND_INT` follows its `frame`: GLOBAL (0) and GLOBAL_INT (5) AMSL, GLOBAL_RELATIVE_ALT (3) and GLOBAL_RELATIVE_ALT_INT (6) above home; any other frame is `DENIED` (no terrain frames, M7).
   - **The component a command was sent to answers it** (K3): the autopilot (1), the camera (100) or the gimbal device (154). QGroundControl matches the `COMMAND_ACK` by it, and asks some messages of several components, e.g. `GIMBAL_MANAGER_INFORMATION` of 1, 100 and 154.
   - **A vehicle not handed over** (function 22) answers every command that flies it or points its camera with `DENIED`; requests for messages are still answered.
   - **A command for no vehicle of the link** (an unknown target system, or the broadcast 0) is dropped and counted (`not for a vehicle`), with no answer.
12. **Modes** (M2; confirmed by K1's risk gate, 2026-12-07: QGroundControl 5.1.5 shows main 4 sub 1 as "Ready"): the heartbeat's `custom_mode` carries PX4's main mode in bits 16 to 23 and its sub mode in bits 24 to 31; `base_mode` has CUSTOM_MODE_ENABLED, and SAFETY_ARMED while armed. The modes a vehicle is in and takes:
   - **AUTO.READY** (main 4, sub 1) on the ground, and **AUTO.MISSION** there while a disarmed vehicle waits to be armed (owner **ARH**, after K5; function 15);
   - **AUTO.TAKEOFF** (4, 2), **AUTO.LOITER** (4, 3, "Hold", also after a reposition), **AUTO.MISSION** (4, 4), **AUTO.RTL** (4, 5), **AUTO.LAND** (4, 6);
   - **any other mode** (manual, position, altitude, offboard, acro, stabilised) is `DENIED`.

   **K1 found that QGroundControl needs no other numbers:** PX4's, as above. ArduPilot's and a generic autopilot's are not used. (At connect QGroundControl notes "Configuration tasks remain before this vehicle is ready to fly", PX4's setup check; K2 found that it stops nothing: QGroundControl arms and flies the vehicle.)

### Flying

13. **The flight model** (ADR-0069 point 4), run by the link's worker on an ECore timer at **10 Hz** (`timers().every`, 100 ms; `Timers.MIN_PERIOD` is 10 ms), in real time, whatever the simulator's run, pause or speed:
   - **commanded targets:** a point and an altitude (a reposition, a mission item, home), a speed, or a hold. It turns towards its target at its turn rate, flies at its commanded speed, and climbs or descends at its rates; it changes speed by at most its acceleration;
   - **a multirotor:** cruise 10 m/s, at most 15 m/s, climb 5 m/s, descent 3 m/s, turn 90°/s, acceleration 3 m/s²; **it hovers** when it holds; it turns on the spot; its roll and pitch are 0 (M8);
   - **a fixed-wing:** at least 15 m/s, cruise 22 m/s, at most 35 m/s, climb 5 m/s, descent 4 m/s, a bank of at most 30° (its turn rate follows from its speed), acceleration 2 m/s²; **it circles its hold point at 15 m/s** with a radius of 80 m (M9); its roll is its bank, its pitch its climb angle;
   - **the ground is flat at home's height** (M10): a vehicle never goes below it; it lands when it reaches it;
   - **positions** move along the great circle at the speed (the SDK's `Geodesy`).
14. **Taking off and landing:**
   - **a multirotor** takes off straight up and lands straight down at its descent rate, slowing to 1 m/s for the last 5 m;
   - **a fixed-wing** takes off ahead along its heading at its cruise speed and climbs; **it lands by circling the landing point at 15 m/s while it descends** at its descent rate (M11), with no runway;
   - **on the ground** a vehicle disarms itself 5 s after it landed, or 5 s after it was armed without taking off, as PX4 does (as built in K2).
15. **Missions** (ADR-0069 point 8; **the first part to move to M12**, ANL B):
   - **upload:** `MISSION_COUNT` from the controller, then `MISSION_REQUEST_INT` for each item in turn, each asked again after 1.5 s up to 5 times, then `MISSION_ACK`. **At most 100 items** (`NO_SPACE` above). The mission is replaced only when every item has arrived; a new upload during one cancels the old one;
   - **download:** `MISSION_REQUEST_LIST` gives `MISSION_COUNT` (0 without a mission), then the items as asked, as QGroundControl does at each connect;
   - **`mission_type` 0 only:** a fence or rally download gets a count of 0, an upload `MISSION_ACK` `UNSUPPORTED`. `MISSION_CLEAR_ALL` (45) clears the mission;
   - **the items it takes:** `NAV_WAYPOINT` (16; `param1` hold time, `param2` acceptance radius, 10 m when 0), `NAV_LOITER_UNLIM` (17), `NAV_LOITER_TIME` (19), `NAV_RETURN_TO_LAUNCH` (20), `NAV_LAND` (21), `NAV_TAKEOFF` (22), `DO_CHANGE_SPEED` (178), `DO_SET_ROI_LOCATION` (195), `DO_SET_ROI_NONE` (197) and `DO_GIMBAL_MANAGER_PITCHYAW` (1000); **and the three QGroundControl puts in a plan for a vehicle with a camera** (owner **ARG**, after K5): `SET_CAMERA_MODE` (530, first in every such plan; taken, and changes nothing, since the camera always streams video: a deviation for the Administrators Manual), `DO_MOUNT_CONTROL` (205, the plan's gimbal setting, deprecated in `common.xml`: pitch `param1` and yaw `param3` in degrees, relative to the vehicle; the other parameters not used) and `SET_CAMERA_ZOOM` (531, range or step as function 18; another type does nothing). The camera items point the camera only while it is on (function 19); otherwise they are taken and do nothing. **Frames** GLOBAL_INT (5) and GLOBAL_RELATIVE_ALT_INT (6) for items with a position (and 0 and 3), MISSION (2) for the others. An upload with another item or frame is refused whole (`MISSION_ACK` `UNSUPPORTED` or `UNSUPPORTED_FRAME`);
   - **running it:** `MISSION_START`, or the mode AUTO.MISSION, armed, **or disarmed on the ground** (owner **ARH**, after K5: QGroundControl 5.1.5's Start Mission sets AUTO.MISSION first and arms after, as PX4 allows): such a vehicle waits in AUTO.MISSION and starts with its take-off once armed. On the ground the first position item must be a `NAV_TAKEOFF` (`DENIED` otherwise). Each item reached sends `MISSION_ITEM_REACHED`; `MISSION_CURRENT` says the current one. **At the end** the vehicle holds at the last item, unless it was a land or a return;
   - **the mission is kept per vehicle** in the plugin's documents (`mission.<the vehicle's id>`), so a restart keeps it (not running, function 16).
16. **The saves and the restart** (ADR-0069 point 5):
   - **a flying vehicle is written once a second** as an ordinary saved update, with its position, altitude, `direction` and `speed`; a vehicle on the ground is written when its state changes. **Nothing is marked unsaved** (ADR-0041 point 7 is not used);
   - writes go through change requests; a refusal (any code, `STORE_UNAVAILABLE` too) is counted and the next second's write sends the whole state again;
   - **after a restart** of `mavlink` or emcc, each vehicle is **disarmed on the ground at its last saved position** (at home's height, function 13), in AUTO.READY, and **not handed over** (M12).

### The camera

17. **The camera-control channel** (ADR-0069 point 9): `uav-simulation` offers one channel that takes the declared kind **`uav-simulation.camera-control`**, whose schema is in its manifest and in its brief (V1). `mavlink` watches the channels (`channels().watch`) and sends to it. **Without that channel** `mavlink` still flies its vehicles, but sends no camera or gimbal heartbeat and answers camera and gimbal commands `UNSUPPORTED`.
18. **What a controller points, and the item `mavlink` sends:**
   - **Gimbal Protocol v2:** `DO_GIMBAL_MANAGER_PITCHYAW` and `GIMBAL_MANAGER_SET_PITCHYAW` (287): pitch and yaw in degrees, or their rates in degrees a second (integrated by the worker at 10 Hz), relative to the vehicle, or to north with the flag `YAW_LOCK`; NaN keeps an axis. `DO_GIMBAL_MANAGER_CONFIGURE` takes primary control for the controller (accepted, function 22 decides). Pitch −90° to 30°, yaw −180° to 180°; values beyond are clamped;
   - **look at a point:** `DO_SET_ROI_LOCATION` (and the mission item); `DO_SET_ROI_NONE` stops it and keeps the angles of that moment;
   - **neutral and retract** (the gimbal manager's flags) point ahead and level: azimuth 0°, depression 0°;
   - **zoom:** `SET_CAMERA_ZOOM` with `ZOOM_TYPE_RANGE` (0 to 100 %), `ZOOM_TYPE_CONTINUOUS` (−1, 0, 1: 20 % a second) or `ZOOM_TYPE_STEP` (10 % a step); other types `UNSUPPORTED`. The horizontal field of view goes from the widest at 0 % to the narrowest at 100 %, by equal ratios (M13): widest × (narrowest ÷ widest)^(zoom ÷ 100);
   - **the item:** a `DeclaredItem` of kind `uav-simulation.camera-control`, **its id the vehicle's object id** (ECore keeps the newest per vehicle) and **its label the vehicle's label**. Its payload (its schema `uav-simulation`'s, section 12.2 of its brief) is **the gimbal's whole commanded state**, never a step, with the `time` it was made: the pointing, either angles (azimuth 0° to 360° clockwise and depression −90° to 90°, positive down, relative to the vehicle's heading or to north) or a point to look at (`[longitude, latitude, height HAE]`), and the horizontal field of view. MAVLink's pitch is positive up, so depression = −pitch;
   - **sent** when the state changes, at most 10 times a second per vehicle, and **once a second** otherwise, while the vehicle is handed over or holds a commanded state. `send`'s refusal (`IllegalArgumentException`) is counted, never fatal.
19. **The camera and gimbal messages,** from the camera (100), the autopilot as the gimbal manager (1) and the gimbal device (154), only with the channel (function 17) and only for a vehicle whose camera is on. **A narrowest field of view above the widest** (owner **AQZ**, after K3) turns that vehicle's camera off: no camera or gimbal heartbeat, and its commands and messages are `UNSUPPORTED`, as without the channel. The vehicle still flies; its link is DEGRADED and named (function 28).

| Message (id) | Rate | What it says |
|---|---|---|
| `CAMERA_INFORMATION` (259) | when asked | vendor `emcc`, model `Simulated camera`, flags HAS_BASIC_ZOOM and, with a video address, HAS_VIDEO_STREAM; **no field-of-view range** (owner **AQX**, after K3: the message has no field for it) |
| `CAMERA_SETTINGS` (260), `CAMERA_CAPTURE_STATUS` (262) | when asked | video mode, the zoom level in %; nothing being captured |
| `VIDEO_STREAM_INFORMATION` (269) | when asked | one stream: type MPEG-TS, the vehicle's video address as `uri`, **frame size 0** (owner **AQY**, after K3: the frame size is `uav-simulation`'s camera setting, not `mavlink`'s) and the horizontal field of view; none without an address. **QGroundControl 5.1.5 reads a `uri` without a scheme as `mpegts://0.0.0.0:<uri>`** and listens there, so the address is the UDP port an `fmv` output link sends to, e.g. `5600` (or `mpegts://0.0.0.0:5600`); a destination such as `udp://127.0.0.1:5600` does not play (K3) |
| `GIMBAL_MANAGER_INFORMATION` (280) | when asked | the gimbal device 154, its limits (function 18) |
| `GIMBAL_MANAGER_STATUS` (281) | 1 Hz | the flags and the controller with primary control |
| `GIMBAL_DEVICE_ATTITUDE_STATUS` (285) | 4 Hz | **the commanded state** as a quaternion (a point to look at turned into angles from the vehicle's position), relative to the vehicle; `uav-simulation`'s sway is not in it (ADR-0069 point 9) |

   Image and video capture commands are `UNSUPPORTED`. **Asked by QGroundControl and answered `UNSUPPORTED`** (K3): `VIDEO_STREAM_STATUS` (270; QGroundControl stops asking after six tries, and the video plays), `STORAGE_INFORMATION` (261) and `CAMERA_FOV_STATUS` (271), like any message this brief does not name (`REQUEST_MESSAGE`, function 11).

### Trust, signing and labels

20. **The link is the trust boundary** (ADR-0069 point 10; ANP A): an admin creates it and its vehicles; the controller's commands fly only that link's vehicles and point only their cameras, as `mavlink`'s own change requests and channel items.
21. **Signing** (MAVLink 2's message signing; AOS A):
   - **required on a link that is not on loopback:** a UDP link whose `listen.address` or controller `host` is not a loopback address, or a TCP link that listens on another address, **does not start without a `signingKey`**; its state says `Signing key required`;
   - **`signingKey` names the key**, never holds it: the admin puts the 32-byte key under that name in the server's credentials folder (`settings/credentials/key-<name>.properties`, `emc2.keys.<name>.secret`, 64 hex digits; ADR-0060). **The plugin never sees it:** the task calls `task.keyedSha256(name, data)` once before it opens the socket; a name without a usable key gives `IllegalArgumentException`, and the link's state names the setting, `Signing key not usable (signingKey)`, never the key (owner APC: emcc starts, the link fails);
   - **with a key, every frame is signed and every frame must be:** the signature is the link id (the setting `signingLinkId`, 0 to 255, default 0), a 48-bit timestamp in 10 µs units since 2015-01-01 00:00:00 UTC, and **the first 6 bytes of `keyedSha256(name, frame ‖ link id ‖ timestamp)`**, where the frame runs from its start marker through its CRC. It is MAVLink 2's secret-prefix SHA-256, not HMAC (`connections.md`);
   - **a received signature** is compared with `MessageDigest.isEqual`. Dropped and counted: an unsigned frame (`unsigned`), a wrong signature (`bad signature`), and a timestamp not newer than the last one of the same stream (system, component and link id) or more than one minute older than the link's newest (`old timestamp`);
   - **outgoing timestamps** never go back: each is the larger of the clock's and the last one plus one;
   - **a loopback link with a key** signs as any other; one without a key neither signs nor checks;
   - **a key added, changed or removed takes effect at the next restart:** ECore reads the keys when it starts (`connections.md`), so a running link keeps signing and checking with the key it had, also after its file is deleted. A frame whose key `keyedSha256` refuses is dropped and counted (`key not usable`), a guard that today's ECore never triggers after the start (`pca-mavlink/key-removal`, 2026-12-10);
   - **QGroundControl** (5.1.5; K4's live check): it turns a passphrase into a key with PBKDF2 (salt `QGroundControl-MAVLink-Signing-v1`, 600 000 rounds), not with MAVLink's plain SHA-256. So **an admin enters the key file's 64 hex digits in QGroundControl as a raw key** (Application Settings › Telemetry › Signing Key). QGroundControl then finds the key from the vehicles' signed heartbeats and signs what it sends. Its "Enable" sends `SETUP_SIGNING` unsigned and is not needed: it is not in `mavlink`'s codec, so it is dropped and counted, and `mavlink` never takes a key from a frame.
22. **Handing a vehicle over and taking it back** (ADR-0069 point 10; **the endpoints `POST vehicles/{item id}/hand-over` and `take-back` come in K2**, owner **APX**, so a controller can fly from K2; the Vehicles panel's buttons stay in K4):
   - **a vehicle starts not handed over:** it sends its telemetry, and the controller's commands that fly it or point its camera are `DENIED`;
   - **a user with `plugin.mavlink.control` hands it over** in the Vehicles panel, and **can always take it back**. The server checks both endpoints (sections 5 and 6);
   - **taken back,** it stops its mission and holds where it is (a multirotor hovers, a fixed-wing circles), its camera holds its last state, and its commands are `DENIED` again. An armed vehicle on the ground stays armed until its 5 s disarm (function 14);
   - **handing over is not kept across a restart** (M12).
23. **The link's highest classification** (ADR-0069 point 10; ADR-0037 point 8): `highestClassification`, by default the server's default label's classification (`ClassificationLimit.from`). **A vehicle labelled above it is not offered on the link:** it sends nothing, and frames for it are dropped and counted (`above classification`), with no answer, so the controller learns nothing of it. **An unknown classification lets nothing pass:** the link is DEGRADED, and its state ends `; nothing offered, unknown classification <policy> <classification>` (function 28). **The camera items to `uav-simulation`** (function 18) are not filtered by it: they go to a channel in emcc, not to the controller (the owner, at K4's plan).

### The simulator

24. **A vehicle is `mavlink`'s, never the simulator's** (ADR-0069 point 11): the simulator knows it by the field `vehicle`, never moves it, leaves it out of scenarios, and does not count `mavlink`'s layers as Simulation's; its ground-truth outputs carry it while the simulation runs (ANW B). Those rules are the simulator's (its brief, N1). **A vehicle is defined in `mavlink`'s settings**, which the settings export carries (ADR-0065); the signing key stays in the credentials folder.

### The web part

25. **The Vehicles panel** in Simulation (`workspaces: ["simulator.simulation"]`), for users with `plugin.mavlink.view`:
   - **one row per vehicle,** grouped by link: its name, kind and system id; **handed over** or not; armed; its mode in words (Ready, Take off, Hold, Mission, Return, Land); its altitude above home and speed; its mission's current item, `3 / 12`;
   - **each link's line:** its state (section 3's words), whether its controller is heard, and whether it signs;
   - **Hand over** and **Take back** buttons, for users with `plugin.mavlink.control` (read only for the others, with a hint); a click on a row selects the vehicle on the map;
   - it reads `GET vehicles` once a second while it is shown;
   - **it is the plugin's web part** (`@emc2/plugin-mavlink`), on `sdkVersion` `^1.13.0`, for `Button`'s `label` (K4).
26. **The mission overlay** in Simulation (ADR-0069 point 8): each vehicle's uploaded mission as a line through its position items, numbered, the current item marked (the look is the UXA's). It is drawn, not an object, and fetched (`GET vehicles/{id}/mission`) when `GET vehicles` says it changed. A switch in the panel shows or hides it, the checkbox "Show missions on the map" (as built in K5; on by default; kept in the panel's setup share).
27. **The settings form** (the shell's): the links list with Name, Transport and Address as columns; per link the groups Connection (transport, `listen`, controller `host` and `port` for UDP, shown by transport with `visibleWhen`), Signing (`signingKey`, `signingLinkId`), Altitudes (`geoidHeight`), Classification and Vehicles (a list with Name, System id and Kind as columns).

### The Monitor and the status

28. **The plugin's status:** each link's state, `<name>: <state>`, joined by "; ": `Disabled`, `No Simulation workspace`, `Signing key required`, `Signing key not usable (signingKey)`, `Cannot listen on <address>:<port> (<reason>)`, `Duplicate system id <n>`, `Waiting for the controller`, `Controller heard`. **DEGRADED** while an enabled link cannot run, and while a running link (`Waiting for the controller` or `Controller heard`) has a problem, its state then ending with it after "; ": `nothing offered, unknown classification <policy> <classification>` (function 23), then `camera off, narrowest field of view above the widest: <vehicle>, …` (AQZ, function 19).
29. **Each link's connection task** has the detail `status` (its addresses, its state, the controller's system id and when it was last heard, signing on or off) and **the counters** (totals since the link started): frames and bytes in and out; dropped: `MAVLink 1`, `bad CRC`, `unknown message`, `malformed`, `from another host`, `second controller refused`, `unsigned`, `bad signature`, `key not usable` (a guard, function 21), `old timestamp`, `not for a vehicle`, `above classification`, `worker busy` (a frame the link's worker could not take); commands `accepted`, `denied`, `unsupported`; `missions uploaded`; camera `items sent`, `items refused`; `writes refused`.

## 4. Settings

| Setting | Default | Limits, notes |
|---|---|---|
| `links[]` | none | at most 8; `item.id`; columns Name, Transport, Address |
| `links[].name`, `enabled` | –, on | 1 to 64 characters, unique |
| `links[].transport` | `udp` | `udp` or `tcp` |
| `links[].listen` (`address`, `port`) | `127.0.0.1`, required | the UDP socket's own port, or the TCP port to listen on; port 1 to 65535, **never 0** (function 3) |
| `links[].host`, `links[].port` | `127.0.0.1`, 14550 | UDP only (`visibleWhen`): the controller's address |
| `links[].signingKey` | empty | a key's name, 1 to 64 letters, digits, `.`, `_`, `-`; required off loopback (function 21) |
| `links[].signingLinkId` | 0 | 0 to 255 |
| `links[].geoidHeight` | 0 | −120 to 120 m (the PDA's range, wider than any geoid height on Earth, about −106 to +85 m): the geoid's height above the ellipsoid in the link's area (about 20 to 35 m in Sweden); AMSL = HAE − `geoidHeight` (function 10; APF A) |
| `links[].highestClassification` | the server's default label's | as an output link's (ADR-0037 point 8) |
| `links[].vehicles[]` | none | at most 8; `item.id`; columns Name, System id, Kind |
| `…vehicles[].systemId` | – | 1 to 250, unique in the link |
| `…vehicles[].name`, `symbol`, `label` | –, `10030100001103000000`, the server's default label | as function 6 |
| `…vehicles[].kind` | `multirotor` | `multirotor` or `fixed-wing` |
| `…vehicles[].home` | – | longitude −180 to 180, latitude −90 to 90, height −1 000 to 10 000 m HAE, default 0; **from M12 marked `x-emc2.kind: "position"`**, one coordinates field (function 30) |
| `…vehicles[].camera` (`on`, `widestFieldOfView`, `narrowestFieldOfView`, `videoUri`) | on, 60°, 3°, empty | fields of view 0.1° to 120°, the narrowest not above the widest (the plugin checks: that vehicle's camera off, its link DEGRADED and named, AQZ, function 19); `videoUri` 0 to 160 characters (the message's field): for QGroundControl the UDP port an `fmv` output link sends to, e.g. `5600` (function 19) |

Every setting has a title and a description (the texts rule). A change applies without a restart; **a change of transport or address restarts that link's task**, which keeps its port when `listen` did not change.

## 5. Permissions

| Permission | For |
|---|---|
| `plugin.mavlink.view` | The Vehicles panel, the mission overlay and the two GET endpoints |
| `plugin.mavlink.control` | Handing a vehicle over and taking it back |

The panel shows only in Simulation, so it also needs `plugin.simulator.view`. **The four endpoints check it too:** each names its own permission and checks Simulation's view permission itself, since the vehicles are Simulation's data (ADR-0039 point 7), as `uav-simulation`'s `GET /footprints` does. Access by label comes later (ADR-0022 point 8); until then, as for `uav-simulation`, Simulation's view permission is the read access; from then the endpoints filter by the vehicle's label as the store does. **The demo realms' roles** get them as `uav-simulation`'s (the MCA asks the ESA): the role with `plugin.simulator.view` also `view`, the one with `plugin.simulator.run` also `control`.

## 6. Interfaces

| Direction | What |
|---|---|
| Provides | The vehicles as tracks in Simulation, with the declared field `vehicle` and the data type `mavlink.vehicle`. The Vehicles panel and the mission overlay. Endpoints: `GET vehicles` (`plugin.mavlink.view`: per link its id, name, state, whether it is degraded, heard and signed, and its vehicles, none while it is not running; per vehicle its item id, object id, name, system id, kind, handed over, armed, mode, on the ground, altitude above home, speed, the mission's count, current item and a version number), `GET vehicles/{item id}/mission` (`plugin.mavlink.view`: each item's `seq`, `command`, `position` `[longitude, latitude]` and `height` HAE), `POST vehicles/{item id}/hand-over` and `POST vehicles/{item id}/take-back` (`plugin.mavlink.control`) |
| Requires (server) | SDK 1.12.0: `Ids.uuidV7()`, `TaskContext.keyedSha256`. Older: workers and timers, connection tasks (UDP and TCP, `ListenAddress`), the store (layers and objects in a workspace, a layer's lock), plugin documents, declared fields, `channels().watch` and `send` with a `DeclaredItem`, `ClassificationLimit`, `Geodesy`, endpoints, counters and details. `sdkVersion` `^1.12.0` |
| Requires (web) | A panel and a map overlay with `workspaces`, the shared components and look, the selection, the plugin's endpoints |
| Uses (other plugins) | The simulator's workspace (`simulator.simulation`) and `uav-simulation`'s camera-control channel, both found at run time; missing ones are shown as such |
| Objects | Writes its own layers and vehicles only |

- **The manifest:** `dataTypes` `mavlink.vehicle` (`manual` false, no expiry) with the field set `vehicle`; `fields` `vehicle` (text, "MAVLink vehicle", not editable by others); `connections` `[{ "kinds": ["udp", "tcp-server"], "direction": "both", "settings": "/links", "reason": … }]`; **no `internet`**; the two permissions.
- **Dependencies:** none beyond the SDKs. **Compute threads:** none.

## 7. Acceptance criteria

Criteria 1 to 30 and 36 to 40 run with the test kit (`FakePluginContext` with the fake store, `FakeChannels`, connection tasks on real loopback sockets, `Builder.key`; 36 also live, within 31); 31 to 35 live with QGroundControl (the ESA's E2) or the ITA's controller (T1).

**The codec (K1)**
1. **A frame round trip** for every message of section 3's tables: encode, decode, equal; the trailing zeros cut and filled in.
2. **Latitude ≠ longitude:** a vehicle at `[17.30, 62.40]` sends `lat` 624000000 and `lon` 173000000 in `GLOBAL_POSITION_INT`; a `DO_REPOSITION` to latitude 62.41, longitude 17.31 targets `[17.31, 62.41]`.
3. **Recorded frames:** frames that QGroundControl sent (the hand check of ADR-0069 point 13, recorded once) decode to the expected messages; neither codec wrote them.
4. **Malformed input:** each case of function 9 is dropped and counted, and the next good frame decodes; 10 000 random byte strings neither throw out of the task nor stop it.

**The link and the vehicles (K1)**
5. **UDP:** a link listening on `127.0.0.1:<p>` sends its heartbeats to the controller's address from `<p>`; a datagram from another host is dropped and counted; **no frame goes to a source address**.
6. **The port across restarts:** after the task's restart (a reconnect after an error), the plugin's restart and a settings change that keeps `listen`, the heartbeats still come from `<p>`.
7. **TCP:** one controller connects and hears; a second is closed at once and counted.
8. **The layer and the vehicles:** a link with two vehicles gives one locked layer in `simulator.simulation`, labelled with the link's highest classification, and two `mavlink.vehicle` symbols at home with the field `vehicle` `<link id>/<system id>`, `dataSource` the link's name, ids version 7.
9. **Gone and made again:** a deleted layer or vehicle comes back at the link's next start; a removed vehicle's object is deleted, a removed link's layer too.
10. **No Simulation:** with the store refusing the workspace, the link's state is `No Simulation workspace`, and it tries again after 30 s.
11. **The heartbeat:** QUADROTOR or FIXED_WING, PX4, AUTO.READY on the ground, SAFETY_ARMED only while armed; the camera's and gimbal's heartbeats only with the channel.

**Flying (K2)**
12. **Arm and take off:** a handed-over multirotor at home armed and told `NAV_TAKEOFF` to 50 m above home is in the air at 50 m within 12 s (±1 m), in AUTO.LOITER; `landed_state` went TAKEOFF then IN_AIR. **A disarmed multirotor on the ground told `NAV_TAKEOFF` arms itself and climbs the same way** (APY).
13. **Go to:** `DO_REPOSITION` 1 km north at 10 m/s arrives within 110 s and hovers; a fixed-wing circles the point at 80 m (±5 m).
14. **Speed and altitude:** `DO_CHANGE_SPEED` 40 m/s on a fixed-wing gives 35; `DO_CHANGE_ALTITUDE` climbs at 5 m/s.
15. **Return and land:** `NAV_RETURN_TO_LAUNCH` flies home, lands and disarms 5 s after touching; `NAV_LAND` lands where it is.
16. **Refusals:** take off in the air, disarm in the air, an unknown mode, a terrain frame, an unknown command: each its result of function 11. A `SET_MODE` message to AUTO.RTL starts the return with no `COMMAND_ACK`; one to an unknown mode, or to a vehicle not handed over, is ignored and counted.
17. **Saves:** a flying vehicle's object is updated once a second (±0.2 s) with altitude, `direction` and `speed`; none is marked unsaved; on the ground no write without a change; a write refused with `STORE_UNAVAILABLE` is followed by a whole one a second later.
18. **The restart:** a vehicle flying at 100 m, the plugin restarted: it stands disarmed on the ground at its last saved position, in AUTO.READY, not handed over.
19. **Telemetry rates:** over 10 s, 4 Hz ±10 % for the four messages, 1 Hz for the others; `alt` and `relative_alt` as function 10: with `geoidHeight` 25, a vehicle at 125 m HAE with home at 0 m HAE sends `alt` 100 000 mm and `relative_alt` 125 000 mm, and a `NAV_TAKEOFF` to 75 m AMSL climbs to 100 m HAE.

**The camera (K3; end to end with V1)**
20. **The item:** `DO_GIMBAL_MANAGER_PITCHYAW` pitch −30°, yaw 90° gives one `uav-simulation.camera-control` item, id the vehicle's object id, label the vehicle's, azimuth 90°, depression 30°, relative to the vehicle; with `YAW_LOCK`, relative to north.
21. **Rates and repeats:** a yaw rate of 10°/s for 2 s turns the azimuth by 20° (±0.5°), at most 10 items a second; with no change, one a second.
22. **Look at and stop:** `DO_SET_ROI_LOCATION` at latitude 62.41, longitude 17.31 gives a look-at item `[17.31, 62.41, h]`; `DO_SET_ROI_NONE` gives angles; the gimbal status shows the angles to the point.
23. **Zoom:** 0 % gives the widest field of view, 100 % the narrowest, 50 % their geometric mean; continuous zoom moves 20 % a second.
24. **No channel:** without `uav-simulation`'s channel the camera commands are `UNSUPPORTED`, no camera heartbeat is sent, and the vehicle still flies.
25. **The video address:** `VIDEO_STREAM_INFORMATION` carries the vehicle's `videoUri` (e.g. `5600`) as `uri`, type MPEG-TS, frame size 0 (AQY); without one no stream is offered. `CAMERA_INFORMATION` has no field-of-view range (AQX).

**Trust (K4)**
26. **Signing:** with `Builder.key("uav-1", k)` every frame sent is signed, its signature the first 6 bytes of SHA-256(k ‖ frame ‖ link id ‖ timestamp) (checked against the test kit's known vector); unsigned, wrongly signed and replayed frames are dropped and counted; a frame signed with the right key is taken.
27. **Required off loopback:** a link with `listen.address` `0.0.0.0` and no key does not start (`Signing key required`); with a name that has no key, `Signing key not usable (signingKey)`, and no socket opens.
28. **Handing over** (the endpoints in K2, APX; the panel's buttons in K4): before, a takeoff is `DENIED`; after `POST hand-over` it is accepted; after `POST take-back` a flying multirotor hovers in place, a fixed-wing circles, and the next command is `DENIED`. Both endpoints answer 403 without `plugin.mavlink.control`.
29. **The highest classification:** a vehicle labelled above the link's limit sends nothing on the link, and a command for it gets no answer and is counted.

**Missions (K5)**
30. **Upload, download, run:** a 5-item mission (takeoff, three waypoints with latitude ≠ longitude, return) uploads with each item asked once, downloads equal, runs with `MISSION_ITEM_REACHED` 1 to 4, and ends landed at home; a lost item is asked again after 1.5 s; 101 items are `NO_SPACE`; a `GLOBAL_TERRAIN_ALT_INT` item refuses the upload whole; the mission survives a restart, not running.

**Live (K1 to K5)**
31. **The risk gate (K1):** QGroundControl, started with `--udp` (the ESA's sheet), shows the vehicle on its map at the right place, its mode and armed state, with no error about the vehicle; the PCA records which messages and numbers it needed (function 12).
32. **Flying (K2):** from QGroundControl: arm, take off, go to a point on the map, change altitude, return and land; the vehicle moves in emcc's Simulation map as in QGroundControl's.
33. **The camera (K3, with V1 and `fmv`):** QGroundControl's gimbal control turns the `uav-simulation` camera ("Controlled") on the vehicle, its zoom changes the field of view, and its video widget shows `fmv`'s output.
34. **Signing (K4):** QGroundControl with the same key, entered as a raw key (the key file's hex; function 21), flies a signed link without its "Enable"; with another key, or with none, nothing it sends is taken.
35. **Missions (K5):** a mission planned in QGroundControl uploads, shows in the overlay, runs and lands.

**K1's additions (APN, APO)**
36. **Parameters and version:** with the test kit, a multirotor answers `PARAM_REQUEST_LIST` with four `PARAM_VALUE`s, `param_count` 4 and `param_index` 0 to 3, `SYS_AUTOSTART`'s float field holding the bits of the integer 4001 (2100 for a fixed-wing) and `MIS_TAKEOFF_ALT` 20.0; `PARAM_REQUEST_READ` of `COM_RC_IN_MODE` by name gives 4, of index 3 gives `RC_MAP_ROLL` 0, of `_HASH_CHECK` gives nothing; `PARAM_SET` of `MIS_TAKEOFF_ALT` to 50 is answered with 20 and later reads give 20. `AUTOPILOT_VERSION`'s `flight_sw_version` is `0x010F00FF`. Live (criterion 31): QGroundControl loads the parameters without "did not respond" and gives no warning about the PX4 version.

**K3's additions (AQX, AQY, AQZ)**
37. **A wrong field-of-view range:** with the channel and a vehicle whose `narrowestFieldOfView` is above its `widestFieldOfView`, that vehicle sends no camera or gimbal heartbeat and its camera commands are `UNSUPPORTED`. It still flies, and the plugin's status is DEGRADED, its link's state ending `camera off, narrowest field of view above the widest: <vehicle>`.
38. **The answering component:** a `SET_CAMERA_ZOOM` sent to the camera (100) is answered by `COMMAND_ACK` from component 100, and a `DO_GIMBAL_MANAGER_PITCHYAW` sent to the autopilot (1) from component 1. `REQUEST_MESSAGE` for `VIDEO_STREAM_STATUS` (270), `STORAGE_INFORMATION` (261) or `CAMERA_FOV_STATUS` (271) is `UNSUPPORTED`.

**K5's additions (ARG, ARH)**
39. **QGroundControl's camera items:** a mission of `SET_CAMERA_MODE`, `DO_MOUNT_CONTROL` (pitch −79.3°, yaw 25°), `SET_CAMERA_ZOOM` (range, 50 %), a take-off and a waypoint uploads (`MISSION_ACK` `ACCEPTED`); run on a vehicle whose camera is on, it starts (the take-off is its first position item), and the camera holds pitch −79.3° and yaw 25° relative to the vehicle, at zoom 50 %.
40. **The disarmed start:** a disarmed multirotor on the ground, with a mission that starts with a take-off, takes AUTO.MISSION (`ACCEPTED`), and after 10 s it is still on the ground in AUTO.MISSION; armed, it takes off and runs the mission. `MISSION_START` is taken the same way. Without a take-off first on the ground, or not handed over, both stay `DENIED`.

## 8. Out of scope (M11)

- MAVLink 1; ArduPilot's modes (unless K1 needs them); parameters beyond the four read-only ones (M4); fences and rally points; terrain following and terrain frames; wind; failsafes (a lost controller changes nothing: a vehicle keeps doing what it was told, and a user takes it back); a battery that drains.
- `MANUAL_CONTROL` and joysticks, offboard control (`SET_POSITION_TARGET_*`), `SET_MESSAGE_INTERVAL`, MAVLink FTP, logs, firmware.
- Image and video capture, several cameras or streams per vehicle, several controllers per link.
- The vehicles in scenarios (ADR-0069, alternatives); handing over kept across a restart.

## Assumptions M1 to M15 (the PDA's; approved by the owner, APE A)

K1 may change M2 and M4: the PCA reports what QGroundControl needs, and the PDA updates functions 12 and 10. **K1 (2026-12-07): M2 holds; M4 is replaced (APN), and the version is set (APO).**

- **M1:** at most 8 links and 8 vehicles a link (ADR-0069 point 3: "The brief sets how many").
- **M2:** the heartbeat says PX4 (12) with PX4's mode numbers (function 12), since QGroundControl's fly view offers its actions by the autopilot's kind. **Confirmed by K1's risk gate** (2026-12-07).
- **M3:** no wind: air speed equals ground speed.
- **M4 (replaced by the owner's APN after K1):** a vehicle has **four read-only parameters** (function 10's `PARAM_VALUE` row: `SYS_AUTOSTART`, `MIS_TAKEOFF_ALT`, `COM_RC_IN_MODE`, `RC_MAP_ROLL`), and `PARAM_SET` changes nothing. *(Drafted as "no parameters": `param_count` 0. K1 found that QGroundControl asks for the list five times and then reports that the vehicle did not respond.)*
- **M5:** disarming in the air is refused, forced too.
- **M6:** the telemetry rates are fixed; `SET_MESSAGE_INTERVAL` is `UNSUPPORTED`.
- **M7:** no terrain frames: commands and mission items in them are refused.
- **M8:** a multirotor's roll and pitch are 0.
- **M9:** a fixed-wing holds by circling at 15 m/s with a radius of 80 m (QGroundControl's usual loiter radius).
- **M10:** the ground is flat at the vehicle's home height; `mavlink` reads no height data (plugins share no code, and the `terrain` plugin offers no service for it).
- **M11:** a fixed-wing lands by circling down onto the point, with no runway.
- **M12:** after a restart a vehicle is not handed over: a user hands it over again.
- **M13:** zoom maps to the field of view by equal ratios.
- **M14:** the flight model's numbers in function 13 (speeds, rates, accelerations, 10 Hz).
- **M15:** the settings own the vehicles: a vehicle or link removed from them is deleted with its layer; a disabled link leaves its vehicles where they are, and enabled again they stand on the ground there, as after a restart (function 8). ADR-0069 point 3 says only that a gone layer is made again.

## The owner's answers

- **Q1 (answered: A, APF A; function 10): altitudes for MAVLink (AMSL) from emcc's HAE.** MAVLink's `alt` fields are above mean sea level; emcc stores heights above the ellipsoid (model rule: conversion at format boundaries). The geoid's height is about 20 to 35 m in Sweden. **A:** a per-link geoid height in metres, default 0, added at the codec: AMSL = HAE − geoid height (recommended: correct for a local area, no geoid model shipped; with 0 it is option B). **B:** report HAE as AMSL. **C:** ship a geoid model (EGM96 or EGM2008, a CR for its data).

## 9. M12: the home as a position field (D8)

M12's plan point 11 (ADR-0075; ASE C, ASR A, ASS A). Built against **web SDK 1.14.0** (CR-0068 part 4: the `position` kind), `sdkVersion` `^1.14.0`. PCA-mavlink's M1, after D8 and once M11 is in `main`; checked against the CDA's field (C5). **Only the manifest changes:** no code reads the mark, and no stored value changes.

30. **`home` marked `position`** (ADR-0075 points 1 and 6):
    - **The manifest:** `links[].vehicles[].home` gets `"x-emc2": { "kind": "position" }`, its shape unchanged: an object of `longitude` and `latitude` (required) and `height` (default 0), with their ranges and `additionalProperties: false`. The web SDK's `settingsHintsProblem` accepts it (the template's manifest guard runs it), and the texts rule no longer asks for the three inner properties' texts (they keep theirs).
    - **What the admin gets** (the shell's field, C5): the position typed in any format `emc2.coordinates` reads, or "Map centre", "Selected object" or "Pick on map"; the stored decimal degrees under it; and **"Height from the terrain"**, on by default where `emc2.heights` answers (`terrain`, its function 18), which fills `height` with the terrain's height at home, taken as HAE (ASS A), as `fmv`'s camera takes it. So a vehicle stands on the ground the camera draws. A typed height turns it off.
    - **Unchanged:** the ground stays flat at home's height (function 13), `geoidHeight` and the AMSL conversion (function 10), the vehicle's start and the stored values. **M11's settings** stay valid: the mark is an annotation.

41. **(M12) The mark:** the manifest validates (data model 1.14.0); `settingsHintsProblem` and `settingsTextProblem` pass on it; `positionShape` of `home`'s schema is `object`, and `positionOf` reads a stored M11 home `{ "longitude": 17.3069, "latitude": 62.3908, "height": 12 }` as longitude 17.3069, latitude 62.3908, height 12 (latitude ≠ longitude). **Live** (with C5, recorded in the handover; the ITA's T5 covers it): typing the MGRS reference of a point near 17.31 E, 62.39 N fills home there with the height from the Sundsvall DTED; the vehicle starts there on the ground.

## 10. M12: a vehicle's video link announced to `fmv` (D11)

M12's plan point 14 (ADR-0058 point 2, amended; the owner's AUH A; extends ADR-0069 point 1: `mavlink` also knows `fmv`, through this kind only). PCA-mavlink's M2, after D11; `fmv`'s side is its brief's section 16 (F5). **No SDK or settings change**: a declared kind sent as the camera-control items are (function 17), on SDK 1.9.0's channels.

31. **Which vehicles are announced:** each vehicle of an enabled link whose **camera is on** and whose **`videoUri` names a port on this machine**:
    - **a bare port**, e.g. `5600` (section 4's form, which QGroundControl reads as `mpegts://0.0.0.0:5600`);
    - **a URI whose host is `0.0.0.0`, `127.0.0.1` or `localhost`** (any case), with a port, e.g. `udp://127.0.0.1:5600` or `mpegts://0.0.0.0:5600`: the host must be exactly one of the three, and the port the URI's;
    - **the port** 1024 to 65535 (the kind's schema); a port below 1024 is not announced, and the vehicle's status detail says why (`video port <n> below 1024: not announced`);
    - **anything else** (another host, no port, an empty `videoUri`) is not announced: a controller on another computer still needs an output link made by an admin (ADR-0058 point 2).
32. **The announcement** (`fmv.vehicle-video`, the schema in `fmv`'s manifest and its brief, section 16 function 62):
    - **where:** to every channel in `channels().watch`'s list that takes the kind (`takesDeclared("fmv.vehicle-video")`), as function 17 finds `uav-simulation`'s; **without one** `mavlink` announces nothing and flies as before;
    - **the item:** a `DeclaredItem` of that kind, **its id the vehicle's settings id** (the vehicle item's stable id, not its object id: the link is made again from it after a restart), **its label the vehicle's label**, its payload `{ "source": "mavlink", "name": <the vehicle's name>, "port": <the port>, "on": true }`;
    - **when:** at once when a vehicle becomes announceable (its link starts, its camera turns on, its `videoUri` changes to a port here, or the channel appears), when its name or port changes, and **every 5 s** while it stays so (ADR-0058 point 2: at least every 10 s; M16);
    - **the withdrawal:** the same item with `"on": false`, sent once when the camera is turned off, the `videoUri` no longer names a port here, the vehicle or its link is removed or disabled, or `mavlink` stops (its `stop` sends it before the workers go, where the channel is still there). If it is lost, `fmv` stops the link 30 s after the last announcement;
    - **`send`'s refusal** (`IllegalArgumentException`, e.g. a label the schema or ECore refuses) is counted (`video announcement refused`), never fatal.
33. **The status:** a vehicle's detail in its link's connection task names its video announcement: `video: announced to fmv at 127.0.0.1:<port>`, `video: not announced (<why>)` (camera off, no `videoUri`, another host, a port below 1024, no `fmv` channel). The plugin's status does not change for it: a vehicle without its video link still flies (M17).

42. **(M12) Which are announced:** with `FakeChannels`' other channel taking `fmv.vehicle-video` (`addOther`), a vehicle with `videoUri` `5600`, one with `udp://127.0.0.1:5601`, one with `mpegts://0.0.0.0:5602` and one with `LOCALHOST:5603` are each announced once at the link's start, with the item id the vehicle's settings id, its label, and the payload `{ "source": "mavlink", "name", "port", "on": true }` (`sentDeclared`); `udp://10.0.0.7:5600`, `5600x`, `80` and an empty `videoUri` are not, and each vehicle's detail says why.
43. **(M12) Repeated and withdrawn:** with `advance`, the announcement comes again every 5 s; turning the camera off (a settings change) sends `"on": false` once and no more; removing the vehicle does the same; `stop` sends `"on": false` for each announced vehicle.
44. **(M12) No `fmv`:** without a channel that takes the kind nothing is sent and the vehicles fly as before (criteria 1 to 41 unchanged); when the channel appears in `watch`'s list, the announceable vehicles are announced at once.
45. **(M12) Live** (with `fmv` and QGroundControl; recorded in the handover; the ITA's T8 covers it): a vehicle with its camera on and `videoUri` `5600` makes `fmv` list a vehicle link to 127.0.0.1:5600 announced by `mavlink`; turning the camera off in Settings stops it within a second.

### Assumptions M16 and M17 (the PDA's, for the owner's approval)

- **M16:** an announcement every 5 s, half of `fmv`'s 30 s and well inside ADR-0058's "at least every 10 s", so one lost item never stops a link.
- **M17:** a vehicle's video announcement shows in its link's task detail only, not in the plugin's status: a vehicle whose video link is not made still flies, and `fmv`'s status names a refused link.

