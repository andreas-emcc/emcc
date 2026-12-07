# ADR-0069: The `mavlink` plugin: simulated UAVs flown from MAVLink ground stations

- Status: Accepted (owner, ANZ A, 2026-12-07, through the MCA; proposed by the ACA the same day; M11 plan points 9 to 16, 23 and 24, after the owner's answers ANJ B, ANK A, ANL B, ANM A, ANN A, ANO A, ANP A, ANQ A and ANW B, with ANU A for ADR-0059's amendment)
- Date: 2026-12-07
- Deciders: Owner (advised by the ACA)
- Amends in place: ADR-0059's context and points 1, 4 and 6 (below, "ADR-0059")
- Extends: ADR-0059 (`uav-simulation`)
- Builds on: ADR-0036 (connection tasks), ADR-0037 (links and output channels), ADR-0038 (declared fields), ADR-0039 (workspaces), ADR-0040 (the simulator), ADR-0041 (unsaved moves), ADR-0042 (layer lock), ADR-0030 (hosts from settings), ADR-0060 (credentials), ADR-0065 (settings export), ADR-0068 (the picture in PostgreSQL, accepted 2026-12-07)

## Context
The owner made MAVLink one of M11's two priorities (2026-12-02): external MAVLink controllers, that is ground control stations such as QGroundControl, fly emcc's simulated UAVs and point their cameras. The camera is `uav-simulation`'s (ADR-0059). The simulator moves its own tracks along routes (ADR-0040).

The M11 plan (`docs/architecture/m11-plan.md`) proposed MAVLink inside `uav-simulation`. **The owner chose a new plugin, `mavlink`** (ANJ B, 2026-12-06), which flies vehicles of its own and points `uav-simulation`'s camera through a channel kind that `uav-simulation` declares. The owner also chose:
- MAVLink 2 only (ANK A);
- guided flight, missions and the camera, with missions the first to move to M12 (ANL B);
- the telemetry QGroundControl needs, with the video's address (ANM A);
- UDP to an admin's address and TCP on loopback, with no reply to a source address (ANN A);
- a codec of the plugin's own (ANO A);
- the link as the trust boundary (ANP A);
- QGroundControl for checks by hand and an ITA controller of its own for the specs (ANQ A);
- and, raised by the plan's rework, that the simulator's ground-truth outputs carry the vehicles like any symbol in Simulation (ANW B).

The plan's points 23 and 24 say how `mavlink` stands to `uav-simulation` and to the simulator. This ADR records them.

## Decision
1. **A new plugin, `mavlink` (PCA-mavlink),** from the template. It depends on the SDKs only and is built on SDK 1.12.0 (`^1.12.0`), making its ids with `Ids.uuidV7()`. It knows `uav-simulation` and the simulator only through the channel kind of point 9, the field of point 3 and the simulator's workspace, Simulation, where its layers are (point 3). Each plugin's README documents what it offers.
2. **Links.** An admin (`settings.admin`) creates `mavlink`'s links in its settings. Each link serves one controller, and holds:
   - the transport (point 7) and its addresses;
   - its vehicles (point 3);
   - the signing key's name, the key itself in `settings/credentials/` (ADR-0060);
   - the highest classification (point 10);
   - the video stream's address it tells the controller, normally an `fmv` output link's.
3. **Vehicles are `mavlink`'s own tracks:**
   - an admin defines a link's vehicles in its settings: a MAVLink system id, a name, a symbol, a security label, the kind (point 4) and the home position. The brief sets how many;
   - `mavlink` creates and moves them, with the data type `mavlink.vehicle` and the link's name as their `dataSource` (ADR-0023), in **one layer per link in the Simulation workspace** (`simulator.simulation`, ADR-0039), so a `uav-simulation` camera may sit on one (ADR-0059 point 2). **The layers are locked** (ADR-0042) when `mavlink` makes them, so users do not draw in them by mistake; each takes the link's highest classification as its label. A user with Simulation's edit permission may still unlock one, as any layer, and `mavlink` leaves that choice alone. A layer that is gone is made again when its link starts. The brief fixes the details. Without the simulator, Simulation does not exist, and `mavlink`'s links do not start; its Monitor entry says why. This follows from the vehicles' place in Simulation (ANJ B, the plan's point 9);
   - **each vehicle carries a declared field of `mavlink`'s, `vehicle`,** read-only for other plugins (ADR-0038), which names its link and system id. Other plugins know a vehicle by it (point 11);
   - a vehicle stands disarmed at home until a controller flies it.
4. **The flight model** is simple: speed, climb and turn-rate limits, and commanded targets. Two kinds: a multirotor that hovers, and a fixed-wing that circles at its minimum speed. **The vehicles fly in real time,** whatever the simulator's run, pause or speed.
5. **The moves are saved.** A flying vehicle is written once a second as an ordinary saved update, with its altitude and the symbol's `direction` and `speed`, which `uav-simulation` extrapolates from (ADR-0059 point 1). `mavlink` marks no move unsaved:
   - a handful of vehicles costs little;
   - their positions survive a crash;
   - the event table keeps their flights (ADR-0068).

   So ADR-0041 point 7 is not used. **After a restart,** each vehicle is disarmed and on the ground at its last saved position.
6. **MAVLink 2 only, with a codec of `mavlink`'s own:**
   - written from MAVLink's message definitions (`common.xml`), which are MIT; their notice goes into the third-party notices;
   - about 30 messages. No generator (mavgen and pymavlink are LGPL-3.0, which no rule allows) and no library;
   - MAVLink 1 is not spoken: it has no signing and no extension fields.
7. **The transport: UDP or TCP, one per link, chosen by the admin,** inside `mavlink`'s connection tasks (ADR-0036). The manifest declares the connections (ADR-0036 point 7), whatever host an admin names (CR-0052). `mavlink` makes no outbound HTTP calls, so it declares no `internet`.
   - **UDP** sends to the controller's address and port as the admin sets them (QGroundControl listens on 14550), and receives on its own port **from the same socket,** so the controller's answers arrive. That port binds to loopback unless the admin chooses otherwise. **It never replies to a datagram's source address,** which would be a host taken from a message (ADR-0030).
   - **TCP** listens for one controller, binding to loopback unless the admin chooses otherwise (`CLAUDE.md` section 4).
8. **What a controller may do, and what it hears:**
   - **guided flight:** arm and disarm, take off, go to a point, change altitude and speed, loiter, return home and land, by `COMMAND_LONG` and `COMMAND_INT`;
   - **missions:** upload, start, current item and item reached. `mavlink`'s web part draws the uploaded plan as an overlay in Simulation; it is not an object. Missions are the first to move to M12 if the work runs late (ANL B);
   - **the camera:** Gimbal Protocol v2 (pitch and yaw, look at a point, stop), and zoom through the camera protocol, turned into the items of point 9;
   - **the telemetry:** at 1 Hz `HEARTBEAT`, `SYS_STATUS` (a full simulated battery), `HOME_POSITION` and `EXTENDED_SYS_STATE`; at 4 Hz `GLOBAL_POSITION_INT`, `ATTITUDE`, `VFR_HUD` and `GPS_RAW_INT`, from the flight model; the gimbal's and camera's status (point 9), `CAMERA_INFORMATION` and `VIDEO_STREAM_INFORMATION` with the link's video address; `COMMAND_ACK`, the mission replies, and an answer to the parameter protocol with no parameters.

   The brief fixes the exact messages, fields, rates and mode numbers. Positions are WGS84; MAVLink's latitude-first degrees × 10⁷ are converted at the codec, tested with a point where latitude ≠ longitude.
9. **The camera's control channel** (amends ADR-0059 points 1 and 6):
   - **`uav-simulation` declares a channel kind, `uav-simulation.camera-control`, and offers one channel that takes it** (declared kinds, SDK 1.9.0, CR-0048 point 4). Its manifest holds the payload's schema, and ECore checks each item's size and schema at `send`. The channel belongs to no output link and sends nothing out of emcc, so ADR-0037 point 8's limit does not apply to it; the PDA's brief confirms how `uav-simulation` offers it;
   - **`mavlink` watches the channels and sends to that channel,** as `uav-simulation` sends poses to `fmv`. Each item is a `DeclaredItem` whose id is the vehicle's object id, so ECore keeps the newest per vehicle. It carries the vehicle's security label;
   - **an item holds the gimbal's whole commanded state,** not a step: the pointing (angles relative to the vehicle, a point to look at as longitude, latitude and height, or neutral) and the field of view from the zoom. It is sent when the controller changes the state, and once a second;
   - **`uav-simulation`'s fifth pointing mode, "Controlled":** a camera in it follows the newest item for its platform, and holds its last pointing when none come. Items for a platform without such a camera are counted and dropped;
   - **`mavlink` reports the commanded state back** as the gimbal's status; `uav-simulation`'s sway is not in it;
   - **without `uav-simulation`'s channel,** `mavlink` still flies its vehicles; it offers the controller no gimbal or camera, and refuses their commands.
10. **Trust and labels: the link is the trust boundary,** like any input link (overview 4.4):
    - an admin creates the link and defines its vehicles;
    - a user with `mavlink`'s own permission (the brief names it) hands a vehicle to its controller, and can always take it back. The server checks those endpoints;
    - the controller's commands only fly that link's vehicles and point their cameras, as `mavlink`'s own change requests and channel items;
    - **signing is required on a link that is not on loopback.** Unsigned or wrongly signed messages are dropped and counted;
    - **the link has a highest classification,** as an output link has (ADR-0037 point 8), by default that of the server's default label. A vehicle labelled above it is not offered on the link: it gets no telemetry, and its commands are refused.
11. **The vehicles and the simulator.** A vehicle is `mavlink`'s object, never the simulator's. The simulator knows it by its field `vehicle`:
    - **the simulator never moves it:** "Put on route" refuses it, and a route skips it. A flown vehicle follows only its controller: guided commands and its uploaded mission;
    - **a scenario leaves the vehicles out:** the export writes neither them nor `mavlink`'s layers, and "As new" deletes neither. A vehicle is defined in `mavlink`'s settings, which the settings export carries (ADR-0065);
    - **a camera on a vehicle** comes through a scenario with the other cameras (ADR-0059 point 4). It keeps its platform if that object still exists, so it survives "As new" on the same server;
    - **the simulator's first layer:** `mavlink`'s layers do not count when the simulator checks whether Simulation has no layers;
    - **the simulator's ground-truth outputs carry the vehicles** like any symbol in Simulation, only while the simulation runs (ANW B). A vehicle flown while the simulation is paused or reset goes stale at the receivers, as the simulator's own tracks do;
    - otherwise a vehicle is a track in Simulation like any other: the simulator's sensors detect it, and a camera may sit on it or track it.
12. **The web part:** a Vehicles panel in Simulation (each vehicle's state, the link's state, handing over and taking back) and the mission overlay. Its Monitor entry counts the links' frames, the dropped and refused messages, and the items sent.
13. **Tests:** QGroundControl is the ESA's external test service, for checks by hand (ANQ A); it is never shipped or linked. The ITA's automatic specs use a small MAVLink controller of the ITA's own, in Node, written from the same MIT definitions with no MAVLink package. The hand check records a few frames from QGroundControl itself, which the specs replay as a reference that neither codec wrote.

## Alternatives considered
- **MAVLink inside `uav-simulation`** (the plan's Q8 A): one plugin would know the vehicle and its gimbal, but `uav-simulation` would move tracks, against ADR-0059 point 2, and mark them unsaved, which ADR-0041 point 7 leaves to the owner. The owner chose a plugin of its own.
- **The simulator flies, steered by `mavlink`** (Q8 C): one vehicle over three plugins, and a running simulation's pace and pause would govern a vehicle a controller flies in real time.
- **Binding existing Simulation tracks as vehicles** instead of tracks of `mavlink`'s own: a scenario's "As new" gives every object a new id, so the binding would break, and two plugins would move one track.
- **Unsaved moves:** less writing, but they need the owner's approval (ADR-0041 point 7) and lose a crash's flight, for a handful of vehicles.
- **MAVLink 1 and 2** (Q9 B): no signing in 1.
- **Replying to a datagram's source address** (Q12 B): MAVLink's usual way, but a host taken from a message; it would amend ADR-0030.
- **mavgen or pymavlink** (LGPL-3.0, Q13 C) and **dronefleet/mavlink** (MIT, unmaintained, threads unchecked, Q13 B).
- **Each controller an emcc user by its signing key** (Q14 B): users for machines and a key-to-user registry.
- **The vehicles in scenarios:** their definitions are `mavlink`'s settings, and two copies would compete.
- **The simulator's outputs leave the vehicles out** (Q21 A): a flown vehicle would reach no output link. **`mavlink` sends them to outputs of its own** (Q21 C): seen whenever they fly, for about half a day more; it can follow if needed.
- **MAVSDK** (BSD-3-Clause) for the specs (Q15 C): a separate server program, and not an independent codec.

## Consequences
- **PDA:** the new brief `docs/plugins/briefs/mavlink.md` (links, vehicles, the field and data type, the flight model, the protocol, the camera items, trust and labels, the web part, the Monitor); `uav-simulation`'s brief (the channel kind and its schema, "Controlled"); the simulator's brief (point 11).
- **PCA-mavlink (new):** the plugin (K1 to K5), its module line in `server/pom.xml`.
- **PCA-uav-simulation:** the channel kind, its offered channel and "Controlled" (V1); its README's line that it declares no channel kind changes.
- **MCA:** ADR-0068 merges before or with this ADR, which cites it.
- **PCA-simulator:** point 11's rules (N1).
- **CDA:** nothing beyond what the SDK has.
- **ESA:** QGroundControl as a test service (E2); its sheet records the owner's approval and any listening beyond loopback.
- **ITA:** its own MAVLink controller and the specs (T1).
- **SRA:** the codec on malformed frames, signing, the listeners' binds, no reply to a source address, and a camera-control item checked against its schema and size.
- **UDA, UXA:** a chapter for `mavlink`, the "Controlled" mode, and their look.
- **MCA:** the MAVLink definitions' notice, and the new plugin in the release.
- **ADR-0059:** its context and points 1, 4 and 6 amended in place, in force since this ADR's acceptance (ANZ A, 2026-12-07).
