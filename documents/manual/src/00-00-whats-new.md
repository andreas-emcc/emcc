# What's new

This chapter tells what is new in the release that this manual describes, so that you know what to expect. For each new feature it says what it is, what it is for and where to find it, and it links to the chapter that has the details. The newest release comes first. Features that only an administrator meets (the Linux release, the upgrade from the release before, and the like) are in the Administrators Manual's [What's new](../admin/00-00-whats-new.md), and each section below that touches them points there.

## New in M12

### A wall of videos

The FMV plugin has a **wall**: a window of the browser that shows several of the incoming videos at once. It is for a second screen, where you want to see more than the one video of the floating window. Open it with the **Wall** button at the top of the FMV panel; you need the permission **Watch FMV**, as for watching a video. The list **Videos** has a check box for every stream, and you tick the ones the wall is to show. A wall shows at most four videos by default, because each playing video holds one of the few connections that a browser keeps to emcc; the administrator can lower that.

**Grid** gives every video a tile of the same size, in a layout that you can leave on **Auto** or set to a number of columns and rows. **Teams** shows one video large, the focus, and the others as small pictures in a strip at the side; a click on a small picture makes it the large one. **Pop out**, on a tile or in a floating video window, opens that one stream in a window of the browser of its own, for another screen. The videos you chose, the mode, the layout and the focus are kept for you on the server, so the next wall that you open is as you left it. The details are in [Windows of their own, and the wall](03-19-fmv.md#windows-of-their-own-and-the-wall).

![The wall in Grid](images/fmv-wall-videos.png "The wall in Grid, with four streams and the list of videos open.")

### Video from a vehicle's camera, with nothing to set up

A UAV that a ground control station flies through [MAVLink](05-26-mavlink.md) can have a camera, and its video is sent to a port on the server's own computer. Until now an administrator had to make an FMV output link for that video. In M12 the link is made for the vehicle by itself, as soon as its camera is on and its video address names a port on this computer. It stops again when the camera goes off, and after a restart of the server it is made again within seconds. In the FMV panel the group **Vehicle video**, below the streams, has a row for each such vehicle with its address and port and a state: *Rendering*, *Waiting for a pose*, *Refused* or *Stopped*, and the row says why when it is not rendering. The panel shows the group only while at least one link is set up in the FMV settings, for example the input link that lets you watch the video, and the group goes away when the last link is taken out. With no link the panel shows no vehicle video, and the vehicle's link is still made: the FMV plugin's status and the Monitor show it. The group lists what is sent; it is not a stream to watch. To watch the video in emcc as well, an administrator adds an input link on the same port. See [Vehicle video](03-19-fmv.md#vehicle-video).

### Saving and loading a whole layer

A layer, with all its objects, can now be saved to a file and loaded into this emcc or into another one. It is for taking a layer to a second installation, for keeping a copy before a big change, and for working on a layer apart from the shared picture. In the Layers panel of the View workspace, the three dots at the end of a layer's row open **Export layer…**, and **Import layer…** is the button after **New layer**. Everyone who can see a layer can export it, and the box tells the highest classification of what is in the file. The file also holds what the plugins have written on the objects, also what this emcc has no use for, so another emcc that has those plugins gets it back.

An import checks the whole file first and changes nothing if it is not good, and then shows what is in it, with warnings about plugins and versions that differ. You choose each time between **a copy**, a new layer with new ids, and **the ids kept**, so that importing the same file again brings the layer into line with it. With the ids kept the box says how many objects are new, changed, unchanged and removed before you click **Import**. An administrator sets the limits. See [Saving a layer to a file](03-14-layers.md#saving-a-layer-to-a-file) and [Importing a layer from a file](03-14-layers.md#importing-a-layer-from-a-file).

![Importing a layer](images/layers-import-preview.png "The box before an import: what the file holds, its warnings, and the two ways to import it.")

### A field for positions in Settings

Where a plugin's setting is a position, Settings now has a field made for it. emcc has two: **Start centre** of the 2D map view, and **Home** of each MAVLink vehicle. You can type or paste the position in any format that **Go to** reads: decimal degrees, degrees, minutes and seconds, UTM or MGRS. The box shows it again in the format that you chose in Coordinates, and under it a line says the position that is stored. Three buttons take a position from the map: **Map centre**, **Selected object** and **Pick on map**, which takes you to the map and back to Settings with what you had not yet saved still in the form. A position with a height, such as **Home**, also has a **Height** and a box **Height from the terrain**, which fills it in from the Terrain plugin's height data.

Take care with two numbers that have no letters: they are read **latitude first**, as in Go to. Write `62.39 N 17.31 E`, or read the line under the box, which says what was understood. See [Fields for a position](05-00-settings.md#fields-for-a-position).

![The field of the start centre](images/settings-position-field.png "The Start centre of the 2D map view: the box in the user's own format, the stored position, and the three buttons.")

### Terrain heights from a WMS

The Terrain tools, the viewshed and the height map, took their heights from files: DTED and GeoTIFF. An administrator can now also set up a **WMS server** with a layer of heights as a third source. You use the tools as before and need do nothing. A point on the ground takes its height from the finest source that has one there. The server's heights are fetched in squares, and emcc keeps what it has fetched, so a viewshed over ground that was fetched before needs no server. When some squares do not come in time, the viewshed's panel says **Partly without WMS heights**, and that ground took its height from the next source. See [Terrain](03-13-terrain.md) and, for the set-up, the Administrators Manual's [What's new](../admin/00-00-whats-new.md#terrain-heights-from-a-wms).

### 3D models on the ground in the camera's picture

A simulated camera can draw the other tracks as 3D models. In M12 the camera takes its ground from the Terrain plugin, whether that has DTED files, GeoTIFF files or a WMS, and there is no height setting in FMV any more. A model of a ground track now stands on the ground that the picture shows, and leans with the slope: a tank on a hillside is turned to the hillside, keeps its heading, and its shadow falls on the ground. Where there is no height at some of the points under a model, it stands level as before. A track in the air is drawn as before. The terrain still does not hide a model, so a tank behind a hill is seen through the hill. The camera aims at the height that you give it, not at the ground's, so for a tank on a hill set **Target's height where it has none** to the ground's height. See [3D models](04-06-camera.md#3d-models).

### Why a graphic cannot be placed

In the Graphics panel, a graphic that needs an amplifier, for example the distance of a range fan, could not be placed while it was empty, and only a hint on the button said so. The panel now says it in a line of text under **Place graphic** and in the foot of the panel. **Place graphic** stays pressable, and when you press it the panel marks every empty required field in red and places nothing. A field that you have only just reached is not marked, so a graphic that you have chosen does not look wrong. See [When a graphic cannot be placed yet](03-12-graphics.md#when-a-graphic-cannot-be-placed-yet).

### FMV says why the converter cannot be used

An MPEG-2 video is converted to H.264 by the server before you see it. When the server cannot do that, the FMV panel's row said only that there is no converter. It now says **Converter unavailable:** followed by the server's reason, for example *Converter unavailable: no converter: tools\ffmpeg\ffmpeg.exe is not there* when the release's converter has been taken away, or, on Linux, that Cisco's OpenH264 library is not installed. The reason is the same one that the Monitor's card **Converter** shows to an administrator. The stream's state is **Not playable** and an H.264 stream is not affected. A simulated camera that cannot make video still says *No encoder installed*, with its reason. See [When it does not work](03-19-fmv.md#when-it-does-not-work).

### Smaller changes

- **Notices.** The list of notifications is at most 40 % of the window high and scrolls beyond that, so a notice and its **Dismiss** button no longer end up above the window. A new notice is scrolled into view, and the list keeps the last 20.
- **GMTI replays.** A link whose time is `as-received` now sets its offset afresh when a recording begins again, so that its detections do not stay in the past. See [GMTI](05-14-gmti.md).
- **MAVLink.** A vehicle that you take back on the ground leaves its mission, so that a later arm no longer starts it. See [MAVLink](05-26-mavlink.md).
- **The simulated camera.** **Track an object** follows its target evenly, also up and down slopes and through turns; in a sharp turn the target can be off the middle for up to a second. See [Start and stop](04-06-camera.md#start-and-stop).

### For administrators

The Linux release with its systemd service, Cisco's OpenH264 for H.264 video on Linux, the upgrade from M11, thinning out old history in PostgreSQL, the settings and limits of the new features, and the new cards of the Monitor are in the Administrators Manual's [What's new](../admin/00-00-whats-new.md).
