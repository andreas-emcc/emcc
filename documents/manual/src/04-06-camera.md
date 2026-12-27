# A simulated camera

A simulated camera is a camera on a track in the simulation, as on a UAV. You point it, start it, and emcc makes **live video** from it: a picture of the ground, seen from the track's position, with the metadata that a real camera sends. The video goes out in the NATO format STANAG 4609 over UDP, so any receiver of that format can show it, and so can emcc itself.

Use it to give an exercise a video feed, or to test a system that receives full motion video, without a real UAV.

![The video of a simulated camera in a window](images/fmv-sim-window.png "The video of a simulated camera, in the video window of the FMV panel. The picture is drawn from an orthophoto laid over the height data.")

## How it works

Two plugins do the work, and you use both.

- **UAV simulation** keeps the cameras. A camera is on a track of the Simulation workspace. For every frame it works out where the camera is and where it looks. You make and start cameras in the **Cameras** panel.
- **FMV** turns that into video. An **output link** that an administrator has set up draws the picture of each frame, adds the metadata and sends it to an address.

The video can go to any receiver of STANAG 4609. To see it in emcc, an administrator adds an **input link** that listens at the address where the output link sends. The video then comes in as video from any camera does: the camera and its field of view are drawn on the map in View, and the stream is in the FMV panel. See [FMV: full motion video](03-19-fmv.md).

The guide [Setting up the UAV simulation](07-02-uav-simulation.md) takes you through all of it, from an emcc with no data to a video that plays. A camera sends nothing by itself. It needs three things, which an administrator sets up: an output link, and the images and the heights that the picture is drawn from. They are in [FMV output links, imagery and terrain](05-24-fmv-output.md). Without them you can still make cameras and start them. The Cameras panel and the Monitor say what is missing.

## Making a camera

A camera is on **one track** of the Simulation workspace: a symbol that moves, usually on a route (see [Routes](04-02-routes.md)). It must be a symbol in a Simulation layer.

1. Put a symbol on a route, or use a track that is there already.
2. Right-click the track on the map and choose **New camera**.

![The menu of a track](images/sim-camera-menu.png "The map's menu for a track, with New camera.")

The **Cameras** panel, in the right pane, opens with a new camera on that track. A track has at most one camera: **New camera** on a track that has one opens its camera. There are at most 50 cameras. New camera needs the permission to edit cameras.

The panel has a **New camera** button at the top too. Select one track of the Simulation workspace on the map, and click it: it does the same as the track's menu. Until a track is selected, the button says *Select one track in Simulation first* when you point at it.

A camera is **not** a map object. It is kept by the Cameras panel and not drawn in Simulation. After a restart of the server every camera is back with its settings, **stopped**.

## The Cameras panel

The panel lists the cameras, each by the name of its track (**(no name)** for a track without one), with its state, its pointing mode, its output, and a **Start** or **Stop** button. Click a camera to open its form.

Above the list are the buttons **New camera**, **Export** and **Import**, and the box **Show fields of view**. They are described below, in [Fields of view on the map](#fields-of-view-on-the-map) and [Cameras in a file](#cameras-in-a-file).

![The Cameras panel with a camera that runs](images/sim-camera-panel.png "The Cameras panel: a camera on the track Route 1-1 that runs and has sent 234 poses, with the buttons and the box above the list.")

The line under the camera's name says how many **poses** it has made and how many it has **sent**. A pose is where the camera is and where it looks for one frame.

The form has these fields. A value outside its limit is refused, and the panel says why at the field, for example *a whole number, 1 to 30 frames a second*. Click **Save** to keep what you changed; a running camera uses it from its next frame.

| Field | What it is | Default | Limit |
|---|---|---|---|
| Platform | The track that carries the camera. Select one other track of Simulation on the map, click **Use selection** and **Save**: the camera moves to that track and keeps its other settings. A running camera goes on with its next pose from the new track. A Controlled camera forgets its command | The track the camera was made on | One camera on a track, and not the camera's own target |
| Pointing mode | How the camera is aimed. See below | Fixed angles | Track a point, Track an object, Fixed angles, Sweep, Controlled |
| Horizontal field of view | How wide the picture is, in degrees. The vertical one follows from the frame size | 20° | 0.1° to 120° |
| Frame size | The size of the picture | 1280 × 720 | 640 × 360, 1280 × 720 or 1920 × 1080 |
| Frame rate | Pictures a second | 25 | 1 to 30 |
| Height where the platform has none | The camera's height above the ellipsoid, in metres, when its track has no altitude | 1000 m | 10 to 20 000 m |
| Mission | A text that goes into the video's metadata | Empty | 0 to 64 characters |
| Output | Which output link carries the video. See below | None | An output link that takes a camera |

The camera sits at its track's point and has the track's **height**: the altitude of the track if it has one, otherwise the field Height. It flies level. Its heading is the track's direction, and 0° if the track has none.

Heights are in metres and angles in degrees, whatever units the simulator uses.

### The five pointing modes

The form shows only the fields of the mode you choose.

| Mode | Fields | What the camera does |
|---|---|---|
| **Track a point** | Longitude, Latitude, **Select on map**, Point's height (default 0 m) | A fixed point on the ground stays in the middle of the picture, as the camera moves. A point straight below the camera is seen at 90° down. Click **Select on map** and then the map: the longitude and the latitude are filled in, and are kept when you click **Save**. Escape or a right-click leaves the choice. The button is shown only when you may edit cameras and the workspace has a map |
| **Track an object** | Target, **Use selection**, Target's height where it has none | A moving object of the Simulation workspace stays in the middle. Select **one** object on the map, not the camera's own track, and click **Use selection**. If the target is deleted, the camera keeps the angles it had and the panel says **Target gone**; it does not stop |
| **Fixed angles** | Azimuth, Depression | The camera looks in one direction **relative to the track's heading**, so it turns with the track. Azimuth is 0° straight ahead and grows clockwise. Depression is the angle below the horizon: 0° is level and 90° is straight down |
| **Sweep** | Sector start, Sector end, Sweep rate (default 10° a second), Depression | The camera pans back and forth between two azimuths, relative to the heading. An end that is smaller than the start crosses north: 315° to 45° is a sector of 90° around straight ahead. The two must differ |
| **Controlled** | None of its own. Azimuth and Depression are shown dimmed: they are where the camera looks until the first command comes | A ground control station aims the camera, and zooms it. See [Controlled](#controlled) |

The height of a point or a target is a value that you give: emcc does not look it up in the height data. A point on a hill is therefore seen a little off the middle of the picture.

### Controlled

![A camera in the mode Controlled](images/sim-camera-controlled.png "The Cameras panel with a camera on the vehicle Hawk 1 in the mode Controlled. Azimuth and Depression are dimmed, and the text under them says what they are for.")

In the mode **Controlled** the camera is not aimed from this panel but by a **ground control station**, such as QGroundControl, that flies the camera's track through the MAVLink plugin. The station's gimbal panel turns the camera, and its zoom slider changes how wide the picture is. [MAVLink: flying UAVs from a ground control station](05-26-mavlink.md) says how to set that up.

- **Where it looks.** The camera follows the newest command for its track. A command is either a pair of angles, relative to the track's heading or to north, or a point on the ground to look at, which the camera keeps in the middle of the picture as in Track a point.
- **How wide.** The command's field of view replaces the camera's **Horizontal field of view** while the camera is Controlled. The setting itself is kept, and is used again when you leave the mode.
- **Before the first command** the camera looks as the dimmed Azimuth and Depression say, and the camera's row in the list says **Controlled (no commands yet)**. The first command comes when the vehicle is handed over to the station: the camera then turns level ahead, with its widest field of view, and the row says **Controlled**.
- **When commands stop** the camera keeps looking where the last one pointed it, with no time limit. A stopped camera keeps it too, and starts where the station left it.
- **A camera that leaves Controlled**, or is given another track, forgets the command. After a restart of the server a Controlled camera begins again from Azimuth and Depression.
- **Any track** may have a Controlled camera. If it is not a vehicle that a station flies, the camera keeps Azimuth and Depression until a command for the track comes.
- **The sway** of the camera, if it is on, is added as in the other modes.

### The output

The **Output** is the output link that sends this camera's video. The list shows the output links that take cameras, each marked by what the link says:

- **(used by Route 1-1)**: another camera has it. **One camera sends on one output link**, so choose another link, or ask the administrator for a second one.
- **(not sending)** or **(degraded)**: the link cannot send now, for example because it has no address yet. The form says why, for example *The output sends nothing: No destination*. The camera goes on making poses, and sends again when the link can.

- **Hawk 1 (vehicle)**: a MAVLink vehicle's own video link, with the vehicle's name. It is in the list while the vehicle's camera is on and its Video address names a port on this computer. It is made by emcc, not by an administrator. See [MAVLink](05-26-mavlink.md#the-video).

A camera with the output **None** makes poses and sends nothing. If the link that a camera uses is renamed, disabled or removed, the output is shown as **missing**, it is not dropped, and the camera uses it again when a link with the same identity comes back.

When the output link is ready but has something to tell, the form says it under the field as information, for example that the WMS server does not know the layer that an administrator named: *The output says: …*. The camera goes on drawing, with grey ground where there is no imagery.

## What a camera adds to the picture

Under the **Output** the form has three boxes, **off** for a new camera. A change reaches the picture with the next frame, also while the camera runs.

![The three boxes and the softness of the models](images/sim-camera-models.png "The end of the camera's form: the data burned into the video is off, the simulated tracks are shown as 3D models with the softness Light, and the micro sway is off.")

| Box | What it does |
|---|---|
| **Burn the camera's data into the video** | Draws the camera's data as text in the picture, like the data that the video of a real UAV often has burned in: the classification at the top in the middle; the time (UTC), the name of the track and the mission at the top left; the camera's position, height and heading at the bottom left; and at the bottom right the azimuth, the depression, the field of view and the distance to the middle of the picture. The text is part of the picture, so every receiver and every player shows it. The video's metadata is the same with or without it |
| **Show the simulated tracks as 3D models** | Draws the simulated tracks that the camera sees as 3D models in the picture. See below. The box **Model softness** appears under it while it is on |
| **Micro sway** | Shakes the camera a little, as the wind and the engine shake a real one. See below |

### 3D models

With the box on, the other tracks of the Simulation workspace are drawn in the video as small 3D models that stand on the ground, **with a soft shadow** under them and lit from the camera's side.

- **Which tracks get a model.** Four models come with emcc: a **tank** (armoured units and vehicles, tanks), a **truck** (utility vehicles), a **helicopter** (rotary wing aircraft) and a **fighter** (fighters and fighter bombers). A symbol is looked up by its code, so the identity and the status do not matter. A track with any other symbol, for example another aircraft, a UAV, a ship or a land unit that is not armour, gets no model and is not drawn. **An administrator can add models of their own**, give them to other symbols, and give a symbol a different model by its identity, for example a hostile tank: see [3D models for the simulated camera](../admin/02-08-models.md) in the Administrators Manual. The models are read when the server starts.
- **Which tracks are drawn.** The camera takes the tracks within 20 km of it, and draws those that are in its picture, at most 32, the nearest first. The list is made once a second, and each track is placed again for every frame. The camera's **own** track is never drawn.
- **Where a model stands.** At its track's position, turned as the track's direction (north when the track has none). A track that has an altitude, such as an aircraft, is drawn at its height. A track on the ground stands on the camera's terrain and **leans with the slope**: the model is turned onto the plane that fits the ground under it, with its heading kept, so a tank on a hillside is not drawn level. Where there is no height data it stands at sea level, and where some of the points under it have none, it stands level.
- **What the camera aims at.** The camera aims at the target's **height**. A track that has none, such as a tank, is aimed at the height in **Target's height where it has none**, 0 m unless you change it, and **Track a point** aims at **Point's height**. **These heights are values that you give: the camera does not look them up in the terrain.** On a hillside 68 m high and 500 m away, a camera that aims at 0 m looks about 7° too low, and a narrow picture shows only the slope below the tank. Set the height to the ground's, which the Terrain panel's height map gives.
- **What it does not do.** The terrain does not hide a model: a tank behind a hill is seen through the hill. The shadow falls on the same plane as the model, so on a slope it lies on the ground; on a ridge a model that sits across the crest can have its sides a little above the ground. The models have no moving parts and no lights.
- **The label.** A track whose security label is above the output link's **Highest classification** is not drawn. The classification of the video is the highest of the camera's own and of the drawn tracks'.

![A tank on level ground and on a slope, with its roll](images/fmv-slope-roll.png "The same tank, turned across the slope, in the camera's video. Left: on level ground. Right: on a hillside of about 14°: the tank is rolled with the slope. The ground is the example imagery's, stretched by the narrow picture.")

![A tank on level ground and on a slope, with its shadow](images/fmv-slope-shadow.png "The same tank, turned up the slope. Left: on level ground. Right: on the hillside: the nose is up with the slope and the shadow lies on the slope, below and to the left of the tank.")

![The video of a camera with a tank and a truck as 3D models](images/fmv-sim-models.png "The video window with the 3D models on: a tank and a truck, lit from the camera's side, with soft edges and a soft shadow. The ground is the example imagery's.")

**Model softness** is **Off**, **Light**, **Medium** or **Strong**, **Light** by default. It makes the edges of the models soft, so that a model does not flicker and its outline is not jagged after the video has been compressed. A stronger setting blurs the models more: about 3, 3½ and 5 pixels at the frame size 1280 × 720, and in proportion at the others. **Off** gives sharp edges. Only the models are softened: the ground and the shadows are not. The select is shown only while the box for the models is on, it keeps its value when you switch the models off, and a change reaches the picture with the next frame, without a restart.

### Micro sway

With **Micro sway** on, small irregular movements are added to where the camera looks: its azimuth, its depression and its roll. They are waves of different speeds, and now and then a jolt that dies away. The video's metadata carries the sway, because it holds the camera's real angles. The aim that **Track an object** keeps for its target does not include the sway, so it does not wander. The sway goes on while the simulation is paused. The settings below the box keep their values while the sway is off:

| Field | What it is | Default | Limit |
|---|---|---|---|
| Sway amplitude | The most that the waves reach, in degrees | 0.3° | 0 to 5° |
| Sway lowest frequency, Sway highest frequency | The waves have frequencies between these two. Give the same value twice for one frequency | 0.5 and 3 Hz | 0.1 to 10 Hz, the highest not below the lowest |
| Jolts a minute | How many jolts there are on average in a minute | 2 | 0 to 60 |
| Jolt strength | The size of a jolt, in degrees | 0.5° | 0 to 10° |
| Jolt decay | How fast a jolt dies away: the time in which it falls to about a third | 0.5 s | 0.05 to 5 s |
| Sway seed | The same seed gives the same sway at the same time after the start, on any camera. A new camera gets a seed of its own | A number | 0 to 2 147 483 647 |

## Start and stop

The **Start** and **Stop** buttons need the permission to run cameras. A camera runs on its own: it does not care whether the simulation runs. A track that stands still, or whose route is paused, gives a still picture, since the camera is where the track is.

Between the track's moves the camera is placed by the track's speed and direction, and its height goes on at the climb rate of the last two moves, for at most one and a half seconds; then it stays, except that a track that was climbing or descending straight up or down is then shown at its own altitude again. The video is therefore smooth while a route runs, also up and down slopes, and still when the route does not run. **Track an object** follows its target evenly too: when a move puts the target elsewhere than expected, as in a turn, the camera goes over to it within a second. In a sharp turn the target can therefore be off the middle of the picture for up to a second.

| State | What it means |
|---|---|
| Running | The camera makes poses and sends them |
| Stopped | The camera has not been started, or the server was restarted |
| Platform gone | Its track was deleted, or is no longer in a Simulation layer. The camera stops by itself and keeps its settings. Make a new camera on another track |
| Platform missing | The camera came in from a file and has no track here. It is stopped and cannot start. See [Cameras in a file](#cameras-in-a-file) |
| Target gone | **Track an object** has lost its target. The camera runs, with the angles it had |
| Output missing | The output link that it uses is renamed, disabled or removed. It sends nothing until the link is back |

## Fields of view on the map

While a camera runs, the Simulation workspace draws what it sees: a **footprint**, the four-cornered area of the ground that the picture covers, and a **line of sight** from the camera to the middle of the picture. They are drawn in **violet with a white edge**, the same in every look, so that they show on every map. They are a help for the person who works in Simulation, not objects: they are not saved, not sent, and not seen in View. (In View, the camera that arrives as video has its own field of view: see below.)

- **Where it lands.** The footprint is worked out from where the camera looks now, the sway included, on flat ground at sea level. Over high ground it therefore differs from the picture, which follows the height data.
- **A long way off.** A corner that is above the horizon, or more than 20 km from the camera, is cut at 20 km. Such a footprint and its line of sight are drawn **dashed**. A camera at or below sea level sees no ground, and its footprint is all dashed.
- **Show fields of view.** The box at the top of the panel switches the drawing on and off for you alone. It is on at first, and emcc remembers your choice in your setup.

## Cameras in a file

**Export**, at the top of the panel, saves all the cameras in a file, `uav-simulation-cameras.json`, in the folder where your browser puts downloads. **Import** adds the cameras of such a file. Both need the permission to edit cameras. Use them to move cameras to another emcc, or to keep the cameras of an exercise. The file holds each camera's settings, with the names of its track, its target and its output link, and no secret.

An import is checked **as a whole** before anything is added. The file may be at most 1 MiB, must be a file that Export made, and must not bring the number of cameras above 50. A value outside its limit refuses the whole file, and the panel says which camera and which value, for example *Camera 2 (on Eagle 2): height: 10 to 20 000 m*. When the file is right, every camera in it is **added, stopped, as a new camera**. None is replaced.

Each camera is tied to the things it uses by what the file knows of them:

- **The track.** It is looked for by its identity in Simulation, and if that finds nothing, by its name, when only one track there has it. Otherwise the camera is added with the state **Platform missing**, and cannot start. A track that already has a camera is not given another: that camera is **Platform missing** too.
- **The target** of Track an object is looked for in the same way. Without it the camera says **Target gone**.
- **The output** is kept by its identity, also when no link has it now (then the camera says **Output missing**), unless another camera has chosen it already. Then the camera has no output.

The panel lists what happened to each camera until you click **Close**, for example *Route 1-1: added (Platform missing: its track already has a camera; no output: Camera out is used by the camera on Route 1-1)*. For a camera that is **Platform missing**, the field **Platform** of its form is the way to give it a track: select one track in Simulation, click **Use selection**, and save. *Not tried:* moving a camera to another track this way and saving. Only the field and the button were seen, and the button is off until exactly one track is selected.

## Seeing the video in emcc

The video of a simulated camera is not drawn in Simulation. It comes in through an input link, as the video of a real camera does, and you see it in **View**:

1. An administrator adds an input link in Settings, in the category FMV, with the same address and port as the output link. Both can be `127.0.0.1` and the same port on one computer. See [FMV output links, imagery and terrain](05-24-fmv-output.md).
2. Start the camera and the route. After a few seconds the camera is on the map in View, with its field of view, and the FMV panel has a row for it.
3. Click **Watch** in the FMV panel to open the video in a window.

![The FMV panel with the stream of a camera](images/fmv-sim-panel.png "The FMV panel with the stream of the simulated camera: H.264, 1280 × 720, live, and the Watch icon.")

![The camera and its field of view in View](images/fmv-sim-map.png "The camera in View, as the track Route 1-1, with its field of view as an open arc towards where the camera looks.")

The camera on the map is named by its track, or by the output link if the track has no name. Its field of view is the arc, and it points where the picture looks. The window and the panel are the ones described in [FMV: full motion video](03-19-fmv.md), and the window needs a browser that plays H.264, as most do.

## What the picture shows

The picture is not a camera's view of the real world. emcc **draws** it from images and heights that the administrator has put in the release:

- The ground comes from **orthophotos**, aerial photographs that are laid over **height data**, so that hills and slopes are seen from the camera's position and angle. The photographs have the age and the colours that they have, for example black and white pictures from 2001.
- The sky is above the horizon, and the air gets hazier with the distance.
- It is a **still scene**: there are no buildings that stand up and nothing hides what lies behind a hill. What does stand on the ground are the simulated tracks, as 3D models with a shadow, when the camera's box for them is on (see [3D models](#3d-models)).
- Where there are no photographs, the ground is plain grey, and where there are no heights, it is flat at sea level.

The video carries what a receiver of STANAG 4609 expects: the position and height of the camera, where it looks and how wide, where the middle of the picture is on the ground, the mission, and the **security label** of the track. A camera whose track has a label above the output link's **highest classification** is not drawn or sent.

## What you may do

The Cameras panel has three permissions of its own, beside the permissions of Simulation. A user needs **Simulation: view** to see the workspace at all.

| Permission | What it lets you do |
|---|---|
| Cameras: view | See the Cameras panel and the cameras in it |
| Cameras: edit | Make a camera with New camera, and change and remove cameras |
| Cameras: run | Start and stop cameras |

Without **edit** the panel is read only, with the hint *You may look at the cameras, not change them*. Without **view** the panel is not shown. The server checks each request as well. Without login everyone has every permission. With login, the permissions come from the groups in `settings/emcc.properties`. The release has the lines for `plugin.uav-simulation.view`, `.edit` and `.run`, and they give the permissions to the groups that hold the same permissions of Simulation: `sim-viewers`, `sim-editors` and `sim-runners` (in the demo realm `editor` sees the panel, and `operator` and `admin` also make and run cameras). To use other groups, change the lines. The video window in the FMV panel needs `plugin.fmv.view` too, which the release gives to everyone who has logged in. See [Users and permissions](01-03-permissions.md) and [Plugins from others](../admin/02-06-plugins.md).

## When it does not work

| What you see | Why, and what to do |
|---|---|
| The panel has no output to choose | No output link takes cameras. An administrator adds an output link in Settings, under FMV, with the direction **out** |
| *The output sends nothing: No destination* | The output link has no port. A new output link sends nothing until it has one. Without an address it sends to this computer |
| The camera runs but the picture is grey | No photograph covers where the camera looks, or the imagery folder is empty. See [FMV output links, imagery and terrain](05-24-fmv-output.md) |
| The camera runs but nothing arrives in View | The input link is missing, or has another port than the output link. Check both in Settings, under FMV |
| *No encoder installed* | The server cannot make video: the folder `tools` of the release is missing, on Linux Cisco's library `libopenh264.so.8` is not installed (see the link below), or Windows has blocked the program. When the text goes on *(Windows blocked tools\ffmpeg\ffmpeg.exe (Smart App Control or another application control policy); see the readme)*, it is the last. See [Java and ffmpeg](../admin/02-04-java-ffmpeg.md) |
| The models are not in the picture | The box *Show the simulated tracks as 3D models* is off; the track's symbol has no model (only tanks, trucks, helicopters and fighters have, unless an administrator has added more); the track is more than 20 km away or outside the picture; or its label is above the output link's highest classification |
| *Waiting for a conversion slot* | The video encoder shares its slots with the conversions of MPEG-2 streams. The camera starts when one is free |
| *No render thread* | The server runs as many compute tasks as it may. See [Compute threads](../admin/02-05-compute-threads.md) |
| The camera shows **Output missing** | The output link is disabled, renamed or removed. Enable it, or choose another output |
| The camera shows **Platform gone** | The track was deleted. Make a camera on another track |
| The picture stutters or lags | The computer cannot draw the pictures fast enough. Lower the frame rate or the frame size, or the number of cameras. See below |

## Limits of this release

- **Time to the first picture.** The video starts a couple of seconds after a camera makes its first pose: the pictures are drawn and encoded first. It plays in the window of the FMV panel after that.
- **The cost.** A camera at 1280 × 720 and 25 frames a second takes about one processor core and one conversion slot. On the project's test computer drawing one picture took about 40 milliseconds, which is the whole time between two frames at 25 a second, so the camera kept up with a little less than the rate that it was given. A camera at a lower rate or frame size keeps up better, and a faster computer too. The Monitor shows the time of a picture ([FMV output links, imagery and terrain](05-24-fmv-output.md)).
- **One camera on each output link**, one on each track, and at most 50 cameras.
- **No gimbal of its own.** The camera turns at once to the angle that it is given, and it sits at the track's point. The track flies level. Only the mode Controlled has a zoom: a ground control station makes the picture wider or narrower, and no other mode does.
- **A simulation file carries the cameras** when you save a simulation with the Simulation button: see [Saving and loading a simulation](04-02-routes.md#saving-and-loading-a-simulation). **Export** and **Import** in the Cameras panel save and load the cameras alone.
- **Only tracks in Simulation** can carry a camera, not objects of View.
