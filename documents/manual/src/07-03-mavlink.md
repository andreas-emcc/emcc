# Setting up MAVLink and flying a mission

In this guide you connect **QGroundControl** to emcc, fly a UAV of the Simulation workspace from it, plan a **mission** in it, and fly the mission. You start with an emcc that has no MAVLink link, and end with a vehicle that has flown its plan, drawn on the map as it went, and a vehicle that you have taken back.

The guide is for two people. An **administrator** makes the signing key and the link. An **operator** hands the vehicle over and watches it. The person at QGroundControl flies it. Often they are the same person.

## What you get

- A **link** in emcc to one ground control station, with a **signing key**, and a **vehicle**, a track in Simulation that QGroundControl sees as a PX4 UAV.
- A vehicle that you **hand over** to the station, which then arms it, takes it off, sends it to a point, holds it, brings it home and lands it.
- A **mission** that you plan in QGroundControl, upload to the vehicle and start, and that you see on the map as a dashed magenta line, and in the **Vehicles panel** as *Mission 3 / 7*.
- The vehicle **taken back** from the station, in the air.
- Optionally, the vehicle's **camera**: the gimbal and the zoom from the station, and its video.

![The mission on the map](images/mavlink-mission-overlay.png "Simulation with the Vehicles panel: Hawk 1's mission as a dashed magenta line with numbered points, and the vehicle on its way to point 5, which has the arrow. The first item of the plan, the camera mode, has no place and is not drawn.")

## What you need

- The permissions. The administrator needs **Settings: administer**. The operator needs **Simulation: view**, and **MAVLink: view** and **MAVLink: control** to see the Vehicles panel and to hand a vehicle over. For the camera the operator also needs **Cameras: view**, **edit** and **run**, and **FMV: watch**. See [Users and permissions](01-03-permissions.md). Without a login everyone has them all.
- An emcc that runs, as in [Running emcc](01-02-running.md), and its **Simulation** workspace.
- **QGroundControl 5.1.5** on the computer where emcc runs. A link that is not on that computer's own address needs more: see [MAVLink](05-26-mavlink.md).
- Two free UDP ports on the computer. The guide uses **14550**, which QGroundControl listens on, and **14560** for the link.
- Access to the folder `settings/credentials` of the emcc folder, and to PowerShell, for the key in step 1.
- For the camera, a **UAV simulation** that works, as in [Setting up the UAV simulation](07-02-uav-simulation.md): its output link for the video, and the photographs and the height data if you want a picture of the ground. Without them the camera works, and the ground is grey. The camera is step 8, and you can leave it out.

The values are examples that work together. Change them when you know why. The place in the guide is Sundsvall, longitude 17.31 and latitude 62.39. Use the coordinates of a place that you know instead.

## 1. Make a signing key

This guide signs its link, as a link should be: a station that has not got the key cannot fly the vehicle. A link must be signed unless it is on **loopback**, 127.0.0.1, as this one is. If you only want to try, you may leave the key out: go to step 2 and leave **Signing key** empty, and skip step 3's first point.

1. In PowerShell make 32 random bytes as 64 hexadecimal digits, and copy the line that it writes:

```powershell
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); ($b | ForEach-Object { $_.ToString('x2') }) -join ''
```

2. In `settings/credentials` of the emcc folder, copy `key-example.properties` to `key-uav-1.properties`. Remove the `#` from the last line and write the name and the digits: `emc2.keys.uav-1.secret=<the 64 digits>`.
3. **Restart the server.** It reads the key files when it starts.

The key is never shown in Settings, in the Monitor or in the log. Keep the 64 digits: step 3 gives them to QGroundControl. The server reads the keys when it starts, so a key's file that you delete or change later takes effect after a restart.

## 2. Make the link

1. Open **Settings**, and the category **MAVLink** under Simulation.
2. Click **Add link**. In the form write the name `qgc-1`, choose **udp**, write the **Own address** `127.0.0.1` with the port `14560`, and the **Controller port** `14550`. The Controller address stays `127.0.0.1`.
3. Write `uav-1` in **Signing key**, or leave it empty for an unsigned link.

![The form of a link](images/mavlink-settings-link.png "The form of a link in Settings: its connection, signing, classification and the start of its vehicles.")

4. In the group **Vehicles** click **Add**, open the entry and write the name `Hawk 1`, the **System id** `1`, the kind **multirotor**, and in **Home** the position `62.39 N 17.31 E`, which is read when you press Enter, and then the height `12`. Write the position first: where the Terrain plugin has height data, **Height from the terrain** is ticked and fills the height itself when a position is read, and a height that you write after it replaces that one and turns the box off (see [Fields for a position](05-00-settings.md#fields-for-a-position)). Leave **Has a camera** on if you want step 8.
5. Click **Save link**.

The link starts, and a vehicle is made in a locked layer named `qgc-1` in Simulation. Open the **Monitor**: the link's state says **Waiting for the controller**.

If it says **Signing key not usable (signingKey)**, the key is not in the folder, is not named as the link says, or does not hold 64 hexadecimal digits: correct it and restart the server.

## 3. Connect QGroundControl

QGroundControl listens on UDP port 14550, which is the link's controller port, and shows a vehicle when one speaks there. Start it.

1. For a **signed** link, open QGroundControl's menu (the **Q** at the top left), **Settings**, **Telemetry**, and under **MAVLink 2 Signing** choose **Add Key**. Give the key a name of your own, choose **Raw Key (hex)**, write the 64 digits and press **Ok**. Do not choose **Passphrase**: QGroundControl turns a passphrase into another key. You do not need its button **Enable**: when the vehicle's signed messages come in, the page says **Active Key** with the key's name.
2. QGroundControl shows the vehicle **Hawk 1**, a PX4 vehicle at its home with a full battery and a GPS fix, in the flight mode **Ready**. It may say *Configuration tasks remain before this vehicle is ready to fly*: that is its own setup check, and it stops nothing.

*What was seen.* QGroundControl was not run on the final M11 release. The names above and the steps that follow are from a test of an earlier release candidate with QGroundControl 5.1.5 on one Windows computer. QGroundControl needed nothing set but the key and one more thing: its setting **Automatically open a connection over UDP** (**Settings**, **Comm Links**, **AutoConnect**) must be on, or it does not listen and meets no vehicle. Its distances and speeds are in feet and miles an hour until you change them in **Settings**, **General**, **Units** (it then asks for a restart).

## 4. See the vehicle in emcc

1. Open the **Simulation** workspace. The vehicle is a symbol at its home on the map. It does not move by itself: the station flies it.
2. In the right pane open the panel **Vehicles**.

![The Vehicles panel](images/mavlink-vehicles-panel.png "The Vehicles panel: the link qgc-1 with its station heard and its messages not signed, Hawk 1 handed over and on its mission, and Falcon 2 not handed over.")

The panel's block for the link says its state, **Controller heard**, and **Signed** (or **Unsigned**). Under it the row of **Hawk 1** says **Not handed over**, **Disarmed**, the flight mode **Ready** and **On the ground**.

## 5. Hand the vehicle over

A vehicle starts **not handed over**: the station sees it, but every command that flies it or points its camera is refused, and QGroundControl says so. A user hands it over, and can always take it back.

1. In the **Vehicles panel**, click **Hand over** in the row of Hawk 1.
2. The row says **Handed over**, and the button is now **Take back**.

If the buttons are off and a hint says why, the user has no **MAVLink: control** permission.

## 6. Arm, take off and fly

In QGroundControl's **Fly** view every action is a **press-and-hold button**, not a slider: *Takeoff*, *Land*, *Return*, *Pause*, *Start Mission*, *Continue Mission* and *Go to location*. You press the icon (or the menu item on the map), and a button appears at the top centre of the window; you keep the mouse button pressed on it, for about three seconds, until it has filled. A short click does nothing.

1. Use **Takeoff** (the icon at the left), and confirm by holding the button. QGroundControl's own take-off height is 3 m. The vehicle arms and climbs. The row in the panel says **Armed**, the flight mode **Take off** and the height, and the symbol on the map leaves its home.
2. Click a point on the map, choose **Go to location** in the small menu that opens, and confirm by holding the button. The vehicle flies there at 10 m/s, and its symbol moves on the map.
3. Use **Pause** (an icon at the left while the vehicle flies): the vehicle **holds** where it is, the flight mode is **Hold**.
4. Use **Return**: the vehicle climbs to at least 30 m (it did, from 3 m), flies home and lands. Or use **Land** to land where it is. A vehicle on the ground that is armed **disarms itself** after 5 seconds.

These buttons and what they did were seen in the same test with QGroundControl 5.1.5. The same commands were sent to the final M11 release with a test program that sends what the station sends, and the vehicle did the same: it took off at 5 m/s, went to a point at 10 m/s, held, climbed to 30 m on the return and landed, and a vehicle that was armed on the ground disarmed itself after 5 seconds.

## 7. Plan a mission and upload it

In QGroundControl's **Plan** view (its menu, **Plan**) you make the mission. emcc has no editor for one.

1. Click the map once where the vehicle stands: that is the plan's home, and the tools at the left stay grey until you do. Then use **Takeoff**, then **Waypoint** and click three or four points around the home, a few hundred metres from it, and last **Return**. Use a height of about 40 m (QGroundControl suggests 50 m). The list at the right says **Takeoff**, **Waypoint**, **Waypoint**, **Waypoint**, **Return To Launch**.
2. Use **Upload** in the bar at the top. QGroundControl asks the vehicle for the plan, and the vehicle answers each item. An upload needs no hand-over, because the vehicle flies nothing while it takes the plan. A plan was uploaded to the final M11 release, with the test program, to a vehicle that was not handed over, and it was taken.
3. In emcc the row of Hawk 1 in the Vehicles panel now says **Mission 1 / 5**, the first item of five. In the test with QGroundControl the five were the take-off, the three waypoints and the return, and QGroundControl numbered them the same way, from 1 (the take-off is 1, the first waypoint 2). QGroundControl sometimes puts a camera mode item first in a plan, as the plugin's developers saw (the row then said **Mission 1 / 6**), and then the vehicle counts it, so the number can be one more. What makes it add the item was not found out. The map shows the mission as a **dashed magenta line** through its points, each with its number. An item that has no place, such as the camera mode, is not drawn.

The check box **Show missions on the map** at the top of the panel switches the line off and on.

The vehicle takes the items that [MAVLink](05-26-mavlink.md) lists: take-off, waypoint, loiter, land, return, change speed, the camera's gimbal and zoom, and a point to look at. A plan with another item, for example a survey, is refused as *unsupported*, and a plan of more than 100 items is refused for lack of room.

The pictures of the Plan view and the numbers of the items are from the same test with QGroundControl 5.1.5 on an earlier release candidate; QGroundControl was not run on the final M11 release.

## 8. The camera (optional)

The vehicle's camera is a camera of the **Cameras** panel on the vehicle's track, in the mode **Controlled**: the station points and zooms it.

1. Open the link's form in **Settings**, **MAVLink**. In the entry of Hawk 1 make sure **Has a camera** is on, and write the **Video address** `5600`. QGroundControl listens on that UDP port for the video. Click **Save link**.
2. **You make no output link.** With QGroundControl on this computer, emcc makes the vehicle's own video link to `127.0.0.1:5600` as soon as the camera is on and the Video address is saved. To see it, first add an input link in **Settings › FMV** on port `5600` (see [Setting up a link](03-19-fmv.md#setting-up-a-link)) (it lets you watch the video in emcc as well), then open the **FMV** panel in the View workspace: the group **Vehicle video** has a row **Hawk 1**, with *Waiting for a pose*. The panel shows the group only while a link is set up in the FMV settings; without one, the Monitor's line for FMV shows the vehicle's link. (For a station on another computer you make an output link yourself: see [MAVLink](05-26-mavlink.md#the-video). Do not make an output link to `5600` on this computer: it takes the port, and the vehicle's link is refused.)
3. Right-click the vehicle on the map and choose **New camera**. In the **Cameras** panel set **Pointing mode** to **Controlled**, choose **Hawk 1 (vehicle)** in **Output**, click **Save** and then **Start**. The row in the FMV panel changes to *Rendering*. The camera's row in the Cameras panel says **Controlled (no commands yet)** until the vehicle is handed over, and the video goes before that.
4. In QGroundControl use the **gimbal panel** (Tilt, Yaw, Center) and the **zoom slider**: the camera turns and zooms, and the video plays in QGroundControl's video window and in the FMV panel of emcc.

Without the camera, or with **Has a camera** off, the station shows none and the camera's commands are refused as *unsupported*; the vehicle still flies. The camera's pointing and the video are in [MAVLink](05-26-mavlink.md), The camera.

*Tried* on a development build of M12, without a login: the vehicle's link, the output **Hawk 1 (vehicle)**, the camera and the row *Rendering*, with an input link on the port to see that the video arrived. *Not tried* for this page: the camera and the video with QGroundControl. They were not tried in the test of the release candidate either. The plugin's developers saw the gimbal turn, the zoom change and the video play with QGroundControl 5.1.5. The camera's pointing and zoom were tried with a test program, and the video of a simulated camera in a browser (not through the station), as [MAVLink](05-26-mavlink.md) and [Setting up the UAV simulation](07-02-uav-simulation.md) say.

## 9. Start the mission

1. If you flew in step 6, bring the vehicle down and let it disarm, so that it stands on the ground.
2. In QGroundControl's **Fly** view use **Start Mission** (press and hold the button, as in step 6). The station sets the flight mode **Mission** first, and arms the vehicle after.
3. A vehicle that is **not armed** takes the start and **waits in Mission mode until it is armed**. The row in the panel says **Disarmed** and **Mission** and the vehicle stays on the ground; when the station arms it, the vehicle takes off with the plan's first item. If it does not start, arm it from the station.

On the ground the first item that the vehicle flies to has to be a **take-off**: another is refused (*denied*). The station's *start from this item* is not offered.

## 10. Watch it fly

- On the map the vehicle moves along the dashed line. The point that it flies to is marked with an arrow, **▶ 5** in the picture above, and the number is the one in the panel: *Mission 5 / 7*.
- The row in the panel says the height and the speed. A multirotor flies at 10 m/s and **cuts the corners** of the line, up to 10 m before a point.
- A waypoint with a hold time makes the vehicle wait there. At the end of the plan the vehicle holds at the last point, unless the plan landed or returned it.

The panel reads the vehicle once a second, and the line on the map follows only while the Vehicles panel is shown in Simulation.

## 11. Stop it, and take the vehicle back

- Anything that flies the vehicle another way **stops** the mission: **Pause**, a **Go to location**, a **Land** or a **Return** from the Fly view. The vehicle holds or does what the command said, the mission stays at its item, and QGroundControl shows it paused. After **Pause** the top button of the Fly view says **Continue Mission**: press and hold it, and the vehicle goes on from the item it was at (the row says **Mission** again). That is the same as setting the mode **Mission**, which a station may also do. After a Go to location, a Land or a Return, whether QGroundControl offers **Continue Mission** was not seen; the test program set the mode **Mission** and the vehicle went on from the same item.
- **Take back** in the Vehicles panel takes the vehicle back from the station. A vehicle that is taken back in the air **holds where it is**, with its mission paused. The station's commands are refused again. To fly it again, hand it over and set the mode **Mission**.
- When you are done, land the vehicle and take it back. To stop the link, switch **Enabled** off in the link's form in Settings and save: the vehicles stay where they are.

## Where it goes wrong

| What you see | Why, and what to do |
|---|---|
| The link says **Signing key not usable (signingKey)** | The key file is not in `settings/credentials`, is not named as the link says, or does not hold 64 hexadecimal digits. The log has a warning with the link's name and the key's name. Correct it, and restart the server |
| The link says **Signing key required** | The link is not on loopback and has no key. Give it one, as in step 1 |
| The link says **Waiting for the controller**, and QGroundControl shows no vehicle | The station is not running, or does not listen on the link's **Controller port**, or the station has no key, or another one: the Monitor's counters *dropped: unsigned* and *dropped: bad signature* grow. Put the same key in the station as a raw key |
| QGroundControl shows no vehicle, and *dropped: above classification* grows | The vehicle's label is above the link's **Highest classification** |
| QGroundControl shows the vehicle and it does not obey | The vehicle is not handed over. Click **Hand over** |
| The firewall asks whether QGroundControl may use the network, or the station on another computer hears nothing | Windows blocks UDP that comes in from the network. A link on loopback needs no rule, and none was asked for when this was tried, on loopback only. *Not tried:* a link off loopback, which needs a signing key. |
| The upload of a plan is refused | The plan has an item that the vehicle does not take (a survey's camera trigger, for example), a position in another frame, or more than 100 items. QGroundControl says which. Take the item out |
| *Start Mission* does nothing, and QGroundControl says *Vehicle not changing to Mission flight mode* | The vehicle is not handed over, it has no mission, or it is on the ground and the plan's first item to fly to is not a take-off. Hand it over, upload the plan again, or put a take-off first |
| The vehicle waits in Mission mode on the ground | It is not armed. Arm it from the station |
| There is no line on the map | **Show missions on the map** is off, the Vehicles panel is not shown, the vehicle has no mission, or the link does not run |
| The station shows no camera, or the camera does not turn | **Has a camera** is off, the camera of the vehicle's track is not in the mode **Controlled**, it has no output, or the vehicle is not handed over |
| The station shows a camera and no video | The vehicle has no **Video address**, or the camera's **Output** says None or is not **Hawk 1 (vehicle)**, or the camera is not started. The group **Vehicle video** in the FMV panel (when a link is set up in the FMV settings; otherwise the Monitor's line for FMV) says *Waiting for a pose*, *Refused* (an output link of an administrator sends to the same port) or *Stopped* with the reason. A station on another computer needs an output link of your own |

More in [MAVLink: flying UAVs from a ground control station](05-26-mavlink.md), which has every field, the commands that the vehicle takes, the permissions and the Monitor's counters, and in [MAVLink in the standards](../admin/07-00-standards.md) of the Administrators Manual.

**What happened when this was tried.** On the M11 release candidate, with a small test program that sends what QGroundControl sends in place of the station (QGroundControl itself was not run): a signed link with a key made as in step 1 was *Controller heard* and *Signed* in the panel; an unsigned link on loopback the same; a link that named a key that was not in the folder was *Signing key not usable (signingKey)* and the log had the warning. Hawk 1 was handed over with the panel's button, took off by the station's command, was sent to a point, held and flew on; a plan of a camera mode, a take-off to 40 m, four waypoints and a return was uploaded, and the row said *Mission 1 / 7*; the mode *Mission* was set while the vehicle was disarmed on the ground, and it waited there until it was armed, and then took off and flew the plan, with the dashed line and the arrow on the map; a take-back in the air held it with the mission paused, and after a new hand-over the mode *Mission* went on from the same item. A fixed-wing vehicle flew a plan of its own to the end and landed.

## Things to try

- Make a second vehicle, `Falcon 2`, of the kind **fixed-wing**, with the system id 2, and fly it. It flies 15 to 35 m/s and circles when it holds.
- Stop the mission with **Pause**, then press and hold **Continue Mission** and watch it go on from the same item.
- Switch **Show missions on the map** off, and on again.
