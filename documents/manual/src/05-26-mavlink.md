# MAVLink: flying UAVs from a ground control station

The MAVLink plugin lets a **ground control station**, such as QGroundControl, see and fly the UAVs of the Simulation workspace. Each UAV is a track in Simulation that the station sees as a vehicle. The station can take it off, send it to a point, change its height, bring it home and land it, and it can fly a **mission** that you have planned in it. It can also point the vehicle's camera, zoom it and watch the video. The simulation never moves such a vehicle: the station flies it.

This page is for administrators. The permissions are at the end. It was tried on a development release with a small test program that sends what a station sends (its heartbeat, gimbal and zoom commands, and a mission's upload), and from the plugin's own description. QGroundControl itself was not run for this page. What only the plugin's developers saw with QGroundControl 5.1.5, and what nobody has seen, is said where it stands.

**What this release has, and what it has not.** It has links, vehicles, telemetry, flying, handing a vehicle over (with a panel in Simulation), the camera with its gimbal, **message signing**, a **highest classification** for each link, and **missions** with an overlay on the map. Everything that the plugin was planned to do is in this release.

## How it fits

- A **link** is the connection to one ground control station. There are at most 8 links.
- A **vehicle** belongs to one link. A link has at most 8 vehicles. Each vehicle is a symbol in a layer of Simulation that the plugin makes for the link and locks, named like the link. Its data source is the link's name.
- A vehicle that a link flies is never put on a [route](04-02-routes.md), and **Export** and the simulation file leave it out.
- The camera of a vehicle is a camera of the [Cameras panel](04-06-camera.md) in the mode **Controlled**. The video goes out of the vehicle's own video link, which emcc makes for it, or of an [FMV output link](05-24-fmv-output.md) for a station on another computer: see [The video](#the-video).

Simulation must be there for a link to run: without the Simulation workspace the link says *No Simulation workspace* and tries again every 30 seconds.

## Making a link

Open **Settings** and the category **MAVLink**, under the heading Simulation. A link is a row of the table, with a form beside it, as in [Lists of links](05-00-settings.md#lists-of-links). The table shows the name, the transport and the address.

![The form of a link](images/mavlink-settings-link.png "The form of a link in Settings: its connection, signing, classification and the start of its vehicles.")

| Field | What it is | Default | Limit |
|---|---|---|---|
| Name | The link's name. It names the layer, the connection in the Monitor and the data source of the vehicles | | Lowercase words joined by hyphens, for example `qgc-1`, at most 64 characters, unique |
| Enabled | Whether the plugin runs the link. The vehicles of a link that is off stay where they are | On | |
| Transport | **udp**: the link sends to the station's address and port, from its own port, and receives on it. **tcp**: the link listens, and one station connects | udp | udp, tcp |
| Own address | The link's own address and port. UDP: the port the station hears and answers. TCP: where the link listens | 127.0.0.1, no port | Port 1 to 65535, given by you, never chosen by the system |
| Controller address | UDP only: where the link sends | 127.0.0.1 | |
| Controller port | UDP only: the station's port. QGroundControl listens on 14550 | 14550 | 1 to 65535 |
| Signing key | The name of a signing key in the credentials folder: see [Signing](#signing). With a key, every message is signed and every message received must be. Required on a link that is not on loopback | Empty: no signing | At most 64 characters |
| Signing link id | The link id that the link puts in its signatures | 0 | 0 to 255 |
| Highest classification | The link's layer gets this as its label. A vehicle labelled above it is not offered to the station: see [The highest classification](#the-highest-classification) | The classification of the server's default label | |
| Geoid height | The height of the geoid above the ellipsoid where the vehicles fly, in metres (about 20 to 35 in Sweden). The station's heights above mean sea level are the heights above the ellipsoid less this | 0 | −150 to 150 |

- **Own port.** The port stays the same across restarts, so that a station keeps hearing its vehicles. A station keeps to the first port that a vehicle spoke from, so after you **change a link's port, restart the station**. That QGroundControl behaves so is its own doing, as the developers describe it. It was not tried: a link's port was not changed while QGroundControl ran.
- **Where it listens and sends.** A link stays on **loopback** (127.0.0.1): the station must run on the computer of the server. A link with another address, on its own side or on the station's, **does not start without a signing key**: its state says *Signing key required*. With a key it runs on that address. Datagrams from any other host than the station's are dropped and counted.
- **UDP sends only to the Controller address and port** that you give, never to the address that a datagram came from.
- **TCP** takes one station. A second one is closed at once. **A station that sends nothing for 5 seconds is closed** too (the reason is *nothing heard from the controller for 5 s*): QGroundControl sends a heartbeat every second, so a connection that a station left half open, for example after a lost radio or Wi-Fi link, frees the place for its reconnection within 5 seconds. The connection also has TCP keep-alive. *Tried:* a connection that sent nothing was closed by the link after 5.0 seconds, and the link went back to *Waiting for the controller*; the log did not say why. A station that connects again is taken.
- A change of a link's settings restarts the link, and the vehicles go on flying as they were told. A TCP station is disconnected and connects again.

## The vehicles

Each link's form ends with the group **Vehicles**: a plain list, not a table. Each entry is a line with an arrow, which opens the vehicle's fields. **Up**, **Down** and **Remove** move and remove an entry, and **Add** adds one. The vehicles are saved with the link, with **Save link**.

| Field | What it is | Default | Limit |
|---|---|---|---|
| Id | The vehicle's own id, which emcc fills in when the link is saved. It is the `<id>` of the requests in [Handing a vehicle over](#handing-a-vehicle-over). **Leave it as it is.** The box is not locked, and an id that you write over it is saved. *Tried: an id written over a saved vehicle's was saved and shown again. What the vehicle does then was not tried* | | |
| Name | The name on the map and in the station's list | | 1 to 64 characters |
| System id | The vehicle's MAVLink system id | | 1 to 250, unique in the link. 255 is the usual number of the station |
| Kind | **multirotor** hovers when it holds. **fixed-wing** circles | multirotor | |
| Symbol | The 20-digit APP-6D code of the vehicle's symbol | A friendly UAV | |
| Security label | The vehicle's label | The server's default label | |
| Home | Where the vehicle stands until it flies, and returns to: a position, and its height above the ellipsoid in metres. The ground is flat at this height. It is a field for a position: see [Fields for a position](05-00-settings.md#fields-for-a-position) | Height 0 | Height −1000 to 10 000 m |
| Camera | See [The camera](#the-camera) | | |

**Home** is written in any format that the Coordinates box reads, `62.39 N 17.31 E` for example, or taken from the map, and its **Height** can come from the Terrain plugin's height data: the page [Fields for a position](05-00-settings.md#fields-for-a-position) says how. The position is required. A vehicle with no height stands at height 0. A vehicle's **Security label** and the link's **Highest classification** are set with a button, **Set Security label** and **Set Highest classification**, as for other settings.

The plugin also adds a field `vehicle` to every vehicle that it makes: its link id and system id, in the form `<link id>/<system id>`. Other plugins know a vehicle by it. It is shown at the foot of the page, under **Declared fields**.

A vehicle is made on the map when the link starts. A layer or a vehicle that has been deleted is made again when the link starts. A vehicle removed from the list is deleted. After a restart of emcc each vehicle stands **disarmed on the ground** below where it was saved, and is **not handed over**.

## Signing

MAVLink 2 can **sign** its messages. A link that has a signing key does this:

- It **signs every message it sends**.
- It **accepts only signed messages**. It drops, and counts, a message that is unsigned, one that is signed with another key, one that is **old** and one that is **repeated**. A message is old when its time stamp is not newer than the last one from the same sender (the system, the component and the link id), or is more than a minute behind the newest.

So a station that does not have the key cannot fly the vehicles, and a message that somebody recorded cannot be sent again. Without a key, which is allowed only on loopback, nothing is signed or checked.

**Making a key and a link that uses it:**

1. A key is **32 random bytes written as 64 hexadecimal digits**. In PowerShell:

   ```powershell
   $b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); ($b | ForEach-Object { $_.ToString('x2') }) -join ''
   ```

2. In `settings/credentials/`, copy `key-example.properties` to `key-<name>.properties`, for example `key-uav-1.properties`. Remove the `#` from its last line and write the name and the digits: `emc2.keys.uav-1.secret=<the 64 digits>`. Give the file the folder's permissions, and restart the server: see [The credentials folder](../admin/03-02-credentials.md).
3. In the link, write the name, `uav-1`, in **Signing key**. The key itself is never shown in Settings, in the Monitor or in the log.
4. Put **the same key in the station**.

**In QGroundControl** add the key as a **raw key** with its 64 digits: Application Settings › Telemetry › Signing Key. Do not give it as a passphrase: QGroundControl turns a passphrase into another key and it would not match. QGroundControl then finds the key by itself when it hears the vehicle's signed heartbeats, and signs what it sends. Its button **Enable** is not needed. Seen with QGroundControl 5.1.5 in a test of an earlier release candidate: with the key added as a raw key the page said **Active Key** and the vehicle obeyed; with another key in QGroundControl the vehicle was shown, nothing that QGroundControl sent was obeyed, and the Monitor counted *dropped: bad signature*; with no key it counted *dropped: unsigned*. QGroundControl was not run on the final M11 release, and a station on another computer was not tried.

**What you see.**

- The link's connection in the Monitor says *signed* or *unsigned* in its address line, and counts the messages it drops: *dropped: unsigned*, *dropped: bad signature*, *dropped: old timestamp* and *dropped: key not usable*. The [Vehicles panel](#the-vehicles-panel) says *Signed* or *Unsigned* for the link.
- A key that is missing, or is not 64 digits, makes the link **Degraded** with *Signing key not usable (signingKey)*: no socket is opened, so the link never runs unsigned. The server's log has a warning too, for example *mavlink: link qgc-1 names the signing key nokey, which the credentials folder does not hold as 64 hex digits; the link does not start*: it names the link and the key's name, never the key. A link off loopback with no key says *Signing key required*.
- **The keys are read when the server starts.** A key's file that you delete or change while the server runs changes nothing until you restart it: the link goes on signing and checking with the key it had. After a restart without the key, the link does not start: the Vehicles panel says *Signing key not usable (signingKey)* for it, and the log has the warning above.
- A station that has no key, or another one, gets no answer to what it sends, and the *dropped* counters grow. A station with the right key is heard as before.

**What is not checked.** The newest time stamp of each sender is kept in the running link. When a link restarts, or a new TCP station connects, the check starts afresh, so a message that was recorded before can be accepted once more after that.

*How it was tried.* In a development release, a link with a key in the credentials folder and a small test station that signs, with the same key: it was heard (the vehicle's messages carried signatures) and a command was answered (denied, the vehicle was not handed over). The same signed command sent twice was answered once; a command stamped three minutes back, a command signed with another key and an unsigned command were not answered, and the counters *old timestamp* 2, *bad signature* 1 and *unsigned* grew. A station without a key was not answered. A key that was not in the folder gave *Signing key not usable (signingKey)*. A link on the computer's own network address with no key gave *Signing key required*; with the key it ran and the test station, on that address, was answered. In the M11 release candidate the same, and the warning for a key that is not in the folder was in the log with the link's and the key's name; the link was Degraded with the state above, and the panel said *Signed* for it. A key file that was deleted while the server ran changed nothing: two minutes later a signed station was still answered. The plugin's developers confirm that the server reads the keys once, at the start. A TCP link with a key was tried in the final M11 release: the link waited for its station, a test station connected, the vehicle's messages came in signed, a signed command was answered (denied, the vehicle was not handed over) and an unsigned command was not answered.

## The highest classification

A vehicle has a security label, the one in its entry in Settings (empty: the server's default label). A link has a **Highest classification**. A vehicle whose label is **above** it is still on the map and moves in Simulation, but the link **sends nothing about it** and **drops what the station sends to it, without an answer**: the station does not see it. The drops are counted as *dropped: above classification*. A link whose highest classification is not known to the label's policy offers **no** vehicle: its state says *…; nothing offered, unknown classification NATO FOO* and it is **Degraded**.

The limit holds on the link only. The camera's state that goes to UAV simulation inside emcc is not filtered by it.

*How it was tried.* A link with Highest classification UNCLASSIFIED, one vehicle labelled RESTRICTED and one with no label: the test station heard only the second one, and a command to the first one got no answer and was counted. With the classification NATO FOO the station heard nothing and the state said so.

## Connecting QGroundControl

With the settings of a new link, which are those of QGroundControl's usual link, nothing needs to be set in the station: QGroundControl listens on UDP port 14550 and shows a vehicle when one speaks there. QGroundControl needs its setting **Automatically open a connection over UDP** (Settings, Comm Links, AutoConnect) to be on. With it on, QGroundControl listened on 14550 and showed the vehicle without a comm link of its own, in a test of an earlier release candidate. Whether the setting is on in a QGroundControl that has just been installed was not looked at.

A link with a **signing key** needs the same key in the station: see [Signing](#signing).

Once connected, the vehicle is a PX4 vehicle at its home with a full battery, GPS fix and 12 satellites, flight mode **Ready**. The plugin answers as PX4 1.15.0. It has four read-only parameters, the fewest that QGroundControl needs to load a vehicle. QGroundControl may say once that *Configuration tasks remain before this vehicle is ready to fly*: it is its own setup check for a PX4 vehicle, and it stops nothing.

## Handing a vehicle over

A vehicle starts **not handed over**. The station sees it, but every command that flies it or points its camera is **refused** (MAVLink's `DENIED`), and the station says so. A user hands the vehicle over to the station, and can always take it back. **A vehicle taken back in the air holds where it is. A vehicle taken back on the ground leaves its mission:** its mode goes to Ready, the mission is **kept** but no longer running, so that arming it after a later hand-over starts nothing until the station starts the mission again. *Not tried:* this is from the plugin's own documentation.

### The Vehicles panel

In the **Simulation** workspace the right pane has the panel **Vehicles**. It is there for users with the permission **MAVLink: view**, and it needs Simulation's view as well.

![The Vehicles panel](images/mavlink-vehicles-panel.png "The Vehicles panel: the link qgc-1 with its station heard and its messages not signed, Hawk 1 handed over and on its mission, and Falcon 2 not handed over.")

The panel has a block for each link. It says the link's **state** (the same text as the Monitor's, so it says whether the station is heard: *Waiting for the controller* or *Controller heard*) and, after it, whether the link is **Signed** or **Unsigned**. Under it each vehicle has a row:

| Line | What it says |
|---|---|
| 1 | The vehicle's name, whether it is a multirotor or a fixed-wing, and its system id |
| 2 | **Handed over** or **Not handed over**, **Armed** or **Disarmed**, and the flight mode (for example Ready, Takeoff, Loiter, RTL, Land) |
| 3 | **On the ground**, or the height above home, the speed, and the place in the vehicle's mission: *Mission 3 / 12* is the third of twelve items. A dash means that it has no mission |

A click on a row **selects the vehicle on the map**, and a selected vehicle on the map is the selected row. The check box **Show missions on the map** at the top of the panel shows or hides the [missions' overlay](#the-missions-overlay). It is on at first, and it is kept with the rest of your set-up of the workspace. The button **Hand over** gives the vehicle to its station, and **Take back** takes it back. A user who has no MAVLink control permission sees the buttons off, with a hint, and a note that says so. A link that does not run has no vehicles: the block says so. The panel reads the state once a second while it is shown. A hand-over that the server refuses is said in a message with the vehicle's name, for example that its link is not running. *Tried in the final M11 release, with a login* (Keycloak, three users of its demo realm): a user with the view permission and not the control permission saw the panel with the note *You can see the vehicles. Handing them over and taking them back needs the MAVLink control permission.*, and the button **Hand over** was off, with the hint *Handing a vehicle over needs the MAVLink control permission*. A user with both permissions handed a vehicle over and took it back. A user with neither saw no Vehicles panel.

### By a request

The panel's buttons send a request to the server, and a script can send the same request. A user needs the permission **MAVLink: control** (and Simulation's view permission). In the no-login mode, from the computer of the server, in PowerShell:

```powershell
Invoke-RestMethod -Method Post -ContentType 'application/json' -Body '{}' -Uri http://127.0.0.1:8080/api/plugins/mavlink/vehicles/<id>/hand-over
```

| Request | What it does |
|---|---|
| `POST /api/plugins/mavlink/vehicles/<id>/hand-over` | Hands the vehicle over to its station |
| `POST /api/plugins/mavlink/vehicles/<id>/take-back` | Takes it back. A vehicle taken back in the air holds where it is; one taken back on the ground leaves its mission (mode Ready, the mission kept, not running) |
| `GET /api/plugins/mavlink/vehicles/<id>/mission` | Reads the vehicle's mission: see [Reading a mission](#reading-a-mission). It needs MAVLink: view, not control |

- **`<id>`** is the vehicle's **Id** in its entry in Settings (the read only field), not the object id of its symbol.
- **The body** is `{}` and the type is `application/json`. Another type is refused with 415.
- **The answer** is 200 and says `{"vehicle":"<id>","handedOver":true}` (`false` for a take-back). It is 403 without the permission (*You may not see the Simulation workspace* when Simulation's view is missing), 404 *No such vehicle*, and 409 *The vehicle's link is not running*.

*Tried with a login:* the requests above come from the signed-in user's own session. Without MAVLink: view the list and the mission answered 403, *this needs the permission plugin.mavlink.view*. With view and without control the list and the mission answered 200 and the hand-over 403, *this needs the permission plugin.mavlink.control*. With both, the hand-over and the take-back answered 200. *Not tried:* the 403 that says *You may not see the Simulation workspace*.

A hand-over is not kept across a restart of the server.

### Reading a mission

`GET /api/plugins/mavlink/vehicles/<id>/mission` gives the vehicle's mission, the same as the overlay reads. A user needs **MAVLink: view** and Simulation's view. In the no-login mode, from the computer of the server:

```powershell
Invoke-RestMethod -Uri http://127.0.0.1:8080/api/plugins/mavlink/vehicles/<id>/mission
```

The answer has `vehicle`, `version` (a number that grows with each upload and each clear), `current` (the sequence number of the current item, from 0, or null without a mission) and `items`. Each item has `seq`, `command` (the MAVLink number: 16 is a waypoint, 22 a take-off, 21 a land, 20 a return), `position` as `[longitude, latitude]` or null for an item with no place, and `height` in metres above the ellipsoid or null. The answers 403, 404 and 409 are those of the hand-over. The list of the vehicles, `GET /api/plugins/mavlink/vehicles`, says for each vehicle `mission` with `count`, `current` and `version`.

## Flying

From QGroundControl, a handed-over vehicle takes off, goes to a point, changes its height, holds, returns home and lands, in the way that QGroundControl sends them to a PX4 vehicle. Its track on the Simulation map moves as the station says.

- **Take off** on the ground arms the vehicle first, as PX4 does. Disarming in the air is refused.
- **Modes.** The vehicle has PX4's AUTO modes Ready, Takeoff, Loiter (hold), RTL (return) and Land. Other modes are refused. A station may set a mode with the command or with the older message; both work.
- **Positions** in a command have to be in the frames of the standard that mean altitude above mean sea level, or above home. A command in another frame is refused. A position sent as a short number loses about half a metre; one sent as an integer is exact.
- **Speed and height.** A multirotor cruises at 10 m/s, at most 15, climbs 5 m/s and descends 3, and 1 m/s for the last 5 m. A fixed-wing flies 15 to 35 m/s, cruises 22 and banks 30°; to hold or land it circles at 15 m/s with a radius of 80 m. A multirotor that returns climbs to at least 30 m above home first.
- **The ground** is flat, at the height of home. A vehicle on the ground that is armed disarms itself after 5 seconds.
- **Saved.** A flying vehicle is saved once a second. After a restart it stands on the ground, as above.
- **Missions** are in [their own section](#missions). Every command that the plugin does not name is refused with *unsupported*, and so is a station's *start from item* (it is refused as *denied* until the vehicle is handed over, and as *unsupported* after).

*How it was tried.* In the final M11 release, with a small test station that sends what QGroundControl sends; QGroundControl itself was not run. A **take-off** on the ground armed the vehicle and it climbed at 5 m/s; **disarming in the air** was answered *denied*. The modes **AUTO.LOITER** and **AUTO.RTL** were set both with the command and with the older message; a manual mode was refused, and so was **AUTO.MISSION** while the vehicle had no mission. A **go to** at the default speed flew at **10 m/s**; a go-to that asked for 20 m/s flew at **15**; one that asked for 5 flew at 5, and **the vehicle then kept 5 m/s** for the legs after it until another speed was asked. It descended at 3 m/s and was at 1 m/s by 3.5 m. A **return** from 10 m climbed to **30 m** first, then flew home at the speed it had; a **land** came down on the spot. A position in the frames *global*, *global relative altitude* and their integer forms was taken, and one in a local or a terrain frame was answered *denied*. A position sent as an integer was reached exactly; the same position sent as a number with a fraction was reached within 0.1 m. A command that the plugin does not name (a capture) was answered *unsupported*. A vehicle that was armed on the ground **disarmed itself after 5 seconds**. After a restart of the server a vehicle that had been flying at 25 m stood **disarmed on the ground and not handed over**. *Not tried:* a fixed-wing vehicle's bank and its circles of 80 m (its cruise speed of 22 m/s was seen), and a station that really is QGroundControl.

## Missions

A **mission** is a plan of items that the station sends to a vehicle and that the vehicle then flies by itself. In QGroundControl you make it in the **Plan** view and send it with **Upload**; you start it in the **Fly** view with **Start Mission**. emcc has no editor for a mission: it is made in the station.

### Sending a plan

- **An upload needs no hand-over**, because the vehicle flies nothing while it takes the plan. Starting the mission does need one.
- **At most 100 items.** A longer plan is refused, and the station says the vehicle has no room.
- **The plan is replaced only when every item has arrived.** An item that does not come is asked for again after 1.5 seconds, at most five times, and then the upload is cancelled and the vehicle keeps the plan it had. A new upload cancels one that is going on. A mission that is **running** when a new plan comes stops where the vehicle is, and the new plan waits to be started.
- **Download and clear** work as the station asks: QGroundControl's **Download** gives back what was uploaded, and **Clear** empties the plan. Only the mission itself is kept. A station that asks for a geofence or rally points is told that there are none, and an upload of one is refused as *unsupported*.
- **The whole upload is refused** if one item is a command that the table below does not name, or has a position in another frame than the ones for height above mean sea level and above home. The station then says *unsupported*, or *unsupported frame*.

| Item in the plan | What the vehicle does |
|---|---|
| **Take-off** | Climbs, where it stands, to the item's height (20 m above the ground if the item gives none, or one under 1 m above it) |
| **Waypoint** | Flies to the point and, when it has reached it, **holds** there for the item's hold time. It has reached it within the item's acceptance radius, 10 m if the radius is 0 |
| **Loiter**, unlimited or for a time | Flies to the point and stays: for ever, or for the time of the item. At an unlimited loiter the mission stays until a command comes that stops it |
| **Land** | Lands at the item's point, or where it is. The mission ends with it |
| **Return** | Returns home as the **return** command does. The mission ends with it |
| **Change speed** | Sets the speed that the vehicle flies at |
| **Gimbal pitch and yaw**, a **point to look at**, **no point to look at**, a **zoom** | Point and zoom the vehicle's camera as the same commands do from the station's gimbal panel and zoom slider, see [The camera](#the-camera). A vehicle with no camera takes them and does nothing |
| **Camera mode** | Taken, and changes nothing: the camera always streams video. See [Deviations](../admin/08-00-deviations.md#3-mavlink-the-camera-mode-of-a-mission-changes-nothing) |
| **A plan's gimbal setting** | See the next section |

An item's **height** is read in its own frame: above mean sea level, less the link's **Geoid height**, or above home. An item with no height keeps the height that the vehicle flies at.

### The gimbal setting of a plan

In QGroundControl's plan a vehicle with a camera gets a **gimbal** item. QGroundControl 5.1.5 sends it as the **older command** *Mount control*, not as the gimbal manager's command. emcc takes it as **pitch and yaw in degrees, relative to the vehicle**: the item's first number is the pitch and its third is the yaw. Its roll, height and position are not used. A pitch of −45 and a yaw of 0 turns the camera 45° down, straight ahead of the vehicle.

QGroundControl sometimes puts a **camera mode** item first in a plan for a vehicle with a camera. It does nothing, as the table says. (In a test of an earlier release candidate with QGroundControl, with the camera left as the plugin sets it, the plan that was uploaded had no such item: the vehicle counted five items, for a take-off, three waypoints and a return.)

### Flying a mission

A mission is flown by a vehicle that is **handed over**: see [Handing a vehicle over](#handing-a-vehicle-over). Start it with **Start Mission**, with the command *Mission start* (which names the item to start from, 0 for the first), or by setting the mode **Mission** (PX4's *AUTO.MISSION*), which goes on from the **current item**, or from the first once the mission has run to its end.

- **On the ground** the first item that the vehicle is to fly to has to be a **take-off**. Another is refused. A vehicle that is **not armed** takes the start and waits in Mission mode **until it is armed**. This is what QGroundControl does: *Start Mission* sets the mode, and then arms the vehicle.
- **In the air** the vehicle has to be armed.
- **Each item that has a place to reach** is reported to the station when it is reached: a take-off when the vehicle is at its height, a waypoint or loiter when it has reached the point, and a land or a return as it starts. The station also gets the **current item** once a second, and at every change.
- **A multirotor** has reached a waypoint when it is within its radius and 2 m of its height, so it turns for the next point up to 10 m before the point: it **cuts corners**, as PX4 does. **A fixed-wing** flies straight at the point, and has reached it within the radius, or once it has passed it by less than 160 m, so it does not circle round a 10 m radius.
- **At the end** the vehicle holds at the last point, unless the mission landed or returned it.
- **What stops it.** A command that flies the vehicle another way (go to, take off, land, return), a hold or pause, and a take-back all stop the mission: the vehicle holds where it is, or does what the command said. The mode **Mission** goes on from the current item. The station's *start from this item* is not offered: it is answered *unsupported* once the vehicle is handed over, and *denied* before. In the station's view a stopped mission is **paused**, and it stays so until the mode **Mission** is set again.

### Kept across a restart

A vehicle's mission is **kept** with its other data. After a restart of emcc the mission is there, **not running**: the vehicle stands on the ground, disarmed. It is gone when you remove the vehicle from the link's list, or remove the link.

### The missions' overlay

![Missions on the map](images/mavlink-mission-overlay.png "Simulation with the Vehicles panel: Hawk 1's mission as a dashed magenta line with numbered points, and the vehicle on its way to point 5, which has the arrow. The first item of the plan, the camera mode, has no place and is not drawn."

In **Simulation** each vehicle's mission is drawn on the map for everybody who has the Vehicles panel: a **dashed magenta line** through its places, each with its **number**, 1 for the first item of the plan (an item with no place, such as the camera mode, is not drawn, so the picture starts at 2). The item the vehicle flies to is marked with an arrow, **▶ 5** in the picture, and it is the same number as the panel's *Mission 5 / 7*. The overlay is the plugin's own: it is not an object, it is not saved, and it is not in an export.

- **Show missions on the map** at the top of the Vehicles panel turns it off and on. It is kept with the rest of your set-up of the workspace.
- **It follows the vehicle only while the Vehicles panel is shown**, because it reads the vehicles through the panel. If you close the panel, the map keeps what it last drew.
- Only the items that have a place are in the line: a speed or a camera item has none. A point to look at is not a part of the line either.

*How it was tried.* In a development release, with the small test station of the other sections (it sends what QGroundControl sends for a plan, one item at a time; QGroundControl itself was not run). A plan of eight items (a camera mode, a take-off to 40 m, a gimbal setting, three waypoints, a zoom and a return) was uploaded and answered *accepted*; the download gave the eight items back, and the vehicle's row said *Mission 1 / 8*. With the vehicle handed over, *Mission start* was accepted on the ground; the vehicle **stayed in Mission mode, disarmed, and did not move for two and a half minutes**, and after an *arm* command it took off to 40 m, flew the waypoints at 10 m/s, and returned and landed. The station was told the items reached (the take-off, the waypoints, the return) and the current item once a second, and the row said *Mission 4 / 8* on the way to the first waypoint (the fourth item). A pause (*hold*) sent during the flight was accepted and the vehicle held where it was, with the mission *paused* at the same item. After a restart of the server the plan was there (eight items, read through the request above), not running, and the vehicle stood on the ground, disarmed and not handed over. Refused: an item of another command (*unsupported*), a position in a local frame (*unsupported frame*), 101 items (*no space*); an upload whose second item never came was asked for six times, in all, and cancelled, and the plan before it was kept; a fence upload (*unsupported*); a fence download gave 0; *Mission start* without a mission, and on the ground with a waypoint first, were *denied*; the *start from this item* command was *unsupported*; the camera mode on its own was *unsupported*. The overlay was seen in a browser as in the picture above.

*Tried in the release candidate (M11 RC1), with the same kind of test station.* A **fixed-wing** vehicle flew a plan of a take-off to 80 m, three waypoints and a land: the station got the five items as reached, in order, at 22 m/s, the vehicle went into Land at the end and stood on the ground. A mission **started in the air**, after a take-off command to 59 m, was taken: the vehicle came down towards the plan's heights and flew on to the first waypoint at 40 m. A **go-to** during a mission took the vehicle to the point in the mode Hold, the mission stayed at its current item and the station saw it paused; the mode **Mission** then went on with the same item. A **hold** paused it the same way. A **land** command landed the vehicle with the mission paused at its item; on the ground, **Mission** was then *denied*, because the current item was a waypoint and not a take-off. A **take-back** held the vehicle in Hold with the mission paused, and after a new hand-over the mode **Mission** went on from its item.

*With QGroundControl*, in a test of an earlier release candidate: a plan of a take-off, three waypoints and a return was uploaded, drawn in the overlay and started with **Start Mission**; the vehicle took off to the plan's height, flew the legs at 10 m/s, cutting the corners, and after **Pause** and **Continue Mission** it went on from the same item, and at the end it came home and landed. QGroundControl numbered the items from 1, the take-off being 1, as the overlay and the panel do. QGroundControl was not run on the final M11 release. *With the test station*, in the final M11 release: a plan with a camera mode, a mount control and a zoom item among its places was accepted, and the vehicle flew all the places in order. *Not tried:* a camera turning at those items, which needs a camera in the mode Controlled on the vehicle's track (none was set up). For a user who has the Simulation view and not MAVLink: view, the list and the mission answered 403 and the Vehicles panel was not shown; the overlay reads the same list, so it draws nothing for that user, but that user's map was not looked at.

## The camera

A vehicle can offer its station a camera and a gimbal. The station's **gimbal panel** points the camera, its **zoom slider** changes the field of view, and its **video window** shows the picture.

![A vehicle's camera form](images/mavlink-vehicle-camera.png "The end of a vehicle's entry: its Home and the Camera group, with the Video address 5600.")

The camera needs, all together:

1. **UAV simulation** and the **Camera control** channel that it offers. The plugin finds it by itself.
2. The vehicle's **Has a camera** on (it is on at first).
3. A camera of the [Cameras panel](04-06-camera.md) **on the vehicle's track**, in the mode **Controlled**. Make it as for any track: right-click the vehicle on the map, **New camera**, and choose Controlled in its form. Give it an **Output** and start it. The output is the vehicle's own, named after it, for example **Hawk 1 (vehicle)** (see *The video* below). The camera is still made by hand.
4. For the video: the vehicle's **Video address** (below), a port on the computer where emcc runs.

Without the channel, with **Has a camera** off, or with a narrowest field of view that is wider than the widest, the vehicle has no camera: the station shows none, the camera's commands are refused as *unsupported*, and the vehicle still flies. The last case is said in the link's state in the Monitor.

| Field of the vehicle | What it is | Default | Limit |
|---|---|---|---|
| Has a camera | Whether the vehicle offers a camera and a gimbal | On | |
| Widest field of view | The horizontal field of view at zoom 0 %, in degrees | 60 | 0.1 to 120 |
| Narrowest field of view | The horizontal field of view at zoom 100 %, in degrees | 3 | 0.1 to 120, not above the widest |
| Video address | The address of the video that the station is told. **For QGroundControl: the UDP port that it listens on**, for example `5600`. emcc's own video link for the vehicle sends there, see [The video](#the-video). `mpegts://0.0.0.0:5600` means the same. Empty: no video stream | Empty | At most 160 characters |

**The video address is a port.** QGroundControl 5.1.5 turns `5600` into `mpegts://0.0.0.0:5600` and plays what arrives there. An address such as `udp://127.0.0.1:5600` is not played.

### The video

**With the station on the computer where emcc runs, you set up no output link.** A vehicle whose camera is on and whose Video address names a port on this computer is announced to the FMV plugin, which makes a **video link** for the vehicle, sending to `127.0.0.1` and that port. The address names a port on this computer when it is a bare port such as `5600`, or `host:port` with the host `0.0.0.0`, `127.0.0.1` or `localhost` (with or without a scheme such as `udp://`), and the port is 1024 to 65535. The camera's **Output** list then has the vehicle's own output, **Hawk 1 (vehicle)**: choose it, save and start the camera. The camera sends its pictures there, and the station, which listens on that port, plays them. The FMV panel shows the link in its group **Vehicle video** while at least one link is set up in the FMV settings, and the Monitor's line for FMV shows it always, see [FMV: full motion video](03-19-fmv.md#vehicle-video). The vehicle does not have to be handed over for the video to go.

- **The link follows the camera.** It is made when the vehicle's camera is on and its address fits, and it goes when the camera is turned off, the address no longer names a port here, or the vehicle or its link is removed or disabled. It is made again after a restart of the server, and is not part of any settings.
- **An output link of your own sends first.** If an enabled output link of an administrator sends to the same port on this computer (no address, `127.0.0.1` or `localhost`), the vehicle's link is **refused** and the panel says so: *port 5600 in use by …*. FMV is then **Degraded** until the other link goes or sends to another port. An output link that you made for this video before M12 is such a link: take it out, or leave it and choose it as the camera's output.
- **A station on another computer still needs an output link of your own.** The vehicle's link sends only to `127.0.0.1`. Make an FMV output link that sends to the station's address and port, as in [FMV output links, imagery and terrain](05-24-fmv-output.md), choose **it** as the camera's Output, and keep the Video address as the port that the station listens on. The vehicle's own link then waits for a pose and sends nothing. A Video address with another computer's name is not announced at all: the vehicle's detail in the Monitor says *not announced (another host: …)*.
- **Limits:** at most 8 vehicle links at once, and at most 64 vehicles are kept in the FMV plugin, see [FMV output links, imagery and terrain](05-24-fmv-output.md#vehicle-video).

*Tried* on a development build of M12, with an ffmpeg that has the encoder and an input link on the same port, no login: the vehicle's link was made with the camera, the output **Hawk 1 (vehicle)** was offered, a Controlled camera on the track that used it rendered and the input link received H.264 and said Live, with the vehicle not handed over. *Not tried:* QGroundControl playing it, a station on another computer, and a login.

### What the station does

| In QGroundControl | What happens |
|---|---|
| The **gimbal panel**: Tilt, Yaw, Yaw Lock, Center | The camera turns. Pitch goes from 90° down to 30° up, yaw from −180° to 180°, relative to the vehicle, or to north with Yaw Lock. Center, and the station's neutral and retract, point straight ahead and level. A click on the video sends nothing |
| A **point to look at** (region of interest) | The camera keeps the point in the middle of the picture. Clearing it keeps the angles of that moment, relative to the vehicle |
| The **zoom slider** or buttons | The field of view goes from the widest at 0 % to the narrowest at 100 % by equal steps of ratio. A step changes the zoom 10 %, and a held button 20 % a second |
| A **gimbal setting in a plan** | Is taken by the vehicle when the mission reaches it, as pitch and yaw relative to the vehicle: see [The gimbal setting of a plan](#the-gimbal-setting-of-a-plan) |
| The **video window** | Shows the video of the camera's output link, with its overlay if the camera has it on |

The camera's row in the [Cameras panel](04-06-camera.md) says **Controlled (no commands yet)** until the vehicle is handed over, and **Controlled** after that. At the hand-over the plugin sends the vehicle's camera state at once, **level ahead with the widest field of view**, so the camera turns from the angles of its form to that. The commanded pointing is in the camera's pose; the camera's sway, if it is on, is added to it. Tried with the test program: a pitch of −45° and a yaw of 90° gave Azimuth 90° and Depression 45°; a pitch of −90° gave Depression 90°; a zoom by range of 0, 50 and 100 % gave a field of view of 60°, 13.4° and 3° (widest 60°, narrowest 3°); a zoom held for 2 seconds narrowed it by about 40 % of the range, and a step by 10 %. A capture command was answered *unsupported*, and a command to a vehicle that was not handed over *denied*. *Not tried* for this page: QGroundControl's gimbal panel and zoom slider. The plugin's developers saw them work with QGroundControl 5.1.5: Tilt 90 and Center turned the video, and the slider took the field of view from 60° to 11.6°.

What the vehicle tells its station about the camera is MAVLink's Camera and Gimbal protocols. It does not say the range of the field of view, and the frame size of its video stream is not stated. This is described in [Deviations](../admin/08-00-deviations.md#2-mavlink-the-frame-size-of-the-video-stream-is-not-stated).

## The Monitor

The plugin's status has one entry for each link, `name: state`, for example `qgc-1: Waiting for the controller`. The state is one of these:

| State | What it means |
|---|---|
| Disabled | The link is off |
| No Simulation workspace | The plugin waits for Simulation, and tries again every 30 seconds |
| Signing key required | The link is not on loopback and has no signing key. It does not start |
| Signing key not usable (signingKey) | The link names a key that is not in the credentials folder, or that is not 64 hexadecimal digits. No socket is opened, so the link never runs unsigned. See [Signing](#signing) |
| Cannot listen on … | The address or the port is in use or not allowed. The reason follows |
| Duplicate system id 1 | Two vehicles of a link have the same system id, here 1. The link does not start |
| Waiting for the controller | The link runs and no station has been heard |
| Controller heard | A station talks to the link: it has sent its heartbeat (QGroundControl sends one every second) |

A link that cannot run makes the plugin **Degraded**. A vehicle whose narrowest field of view is above its widest makes the link's state end with *camera off, narrowest field of view above the widest*, followed by the vehicle's name, and also **Degraded**. So does a highest classification that the label's policy does not know: the state ends with *nothing offered, unknown classification* and the policy and the classification, for example *NATO FOO*, and the station sees no vehicle. Cannot listen on … is not seen: the other states are.

Each link has a row among the connections, with its addresses and counters: frames and bytes in and out; frames dropped (MAVLink 1, bad CRC, unknown message, malformed, from another host, second controller refused, not for a vehicle, unsigned, bad signature, key not usable, old timestamp, above classification, worker busy); commands accepted, denied and unsupported; **missions uploaded**; camera items sent and refused; writes refused.

## What you may do

| Permission | What it lets you do |
|---|---|
| MAVLink: view | See the Vehicles panel in Simulation, the missions on the map, and read the vehicles and their missions from the server |
| MAVLink: control | Hand a vehicle over and take it back, with the panel's buttons |
| Settings: administer | Change the links and the vehicles |

A user also needs **Simulation: view**. See [Users and permissions](01-03-permissions.md).

## When it does not work

| What you see | Why, and what to do |
|---|---|
| The station shows no vehicle | The link is not running: read its state in the Monitor. Check that the station listens on the **Controller port** and that the vehicle's system id is not the station's own |
| The station shows the vehicle, and it does not obey | The vehicle is not handed over. Hand it over |
| The station shows no vehicle, and the connection's counters *dropped: unsigned* or *bad signature* grow | The link has a signing key and the station has none, or another one. Give the station the same key: see [Signing](#signing) |
| The station shows no vehicle and the counter *dropped: above classification* grows | The vehicle's label is above the link's highest classification. Raise the link's Highest classification, or lower the vehicle's label |
| The link says *Signing key not usable (signingKey)* | The key file is missing, is not named as the link says, or does not hold 64 hexadecimal digits. The log's warning names the link and the key's name. Correct it and restart the server |
| A key file was deleted or changed, and nothing happened | The server reads the keys when it starts. Restart it. If the key is missing then, the link says *Signing key not usable (signingKey)* |
| The station lost the vehicle after you changed the link's port | Restart the station |
| The station shows no camera | The vehicle's **Has a camera** is off, UAV simulation does not run, or the field of view range is wrong (the link's state says so) |
| The camera does not turn | The camera of the vehicle's track is not in the mode **Controlled**, it has no output, or the vehicle is not handed over |
| The station shows a camera and no video | The vehicle has no **Video address**, or the camera's **Output** is not the vehicle's own output (or, for a station on another computer, not your output link to it), or the camera is not running. Look at the group **Vehicle video** in the FMV panel (it is there only while a link is set up in the FMV settings; otherwise look at the Monitor's line for FMV): *Waiting for a pose* means no camera sends, *Refused* and *Stopped* say why. QGroundControl may need a restart the first time it plays the video (the plugin's developers saw this once) |
| QGroundControl says *Vehicle not changing to Mission flight mode*, or the mission does not start | The vehicle is not handed over, or it has no mission, or it is on the ground and the first item to fly to is not a take-off. Hand it over, upload the plan again, or put a take-off first |
| The upload of a plan is refused | The plan has an item that the table in [Missions](#missions) does not name (for example a survey's camera trigger), a position in another frame, or more than 100 items. The station says which |
| The vehicle waits in Mission mode on the ground | It is not armed. The station's **Start Mission** arms it after it has set the mode; arm it from the station |
| There is no mission on the map | The panel's **Show missions on the map** is off, the Vehicles panel is not shown, the vehicle has no mission, or its link does not run |
| *Configuration tasks remain before this vehicle is ready to fly* | QGroundControl's own setup check. It stops nothing |
