# Deviations

[Supported standards](07-00-standards.md) says what emcc supports. This chapter lists the places where emcc **knowingly does something other than a standard says**. Each one was chosen, and each one is written here, so that you are not surprised by it, and so that a system that follows the standard to the letter is not blamed for it.

A deviation is not the same as a part that is not implemented. A part that is left out is in the column *Not implemented or only partly* of chapter 7: emcc does not do it. A deviation is a part that emcc **does**, in another way than the standard writes it.

The list grows. It has one entry for each deviation that the project has found and decided to keep, and a new entry is added when another one is found. If you find a place where emcc differs from a standard and it is not here, tell the people who make emcc.

## The deviations

| No. | Standard | What emcc does differently |
|---|---|---|
| 1 | APP-6D | A Linear Target or a Linear Smoke Target with three or more points is drawn by the rule of APP-6E: [APP-6D linear targets](#1-app-6d-linear-targets-with-three-or-more-points) |
| 2 | MAVLink, Camera Protocol | A vehicle's video stream is announced with a frame size, a frame rate and a bit rate of 0, where the standard names no value for "not stated": [MAVLink: the frame size of the video stream is not stated](#2-mavlink-the-frame-size-of-the-video-stream-is-not-stated) |
| 3 | MAVLink, Camera Protocol | A *set camera mode* item in a mission is accepted and changes nothing, because the vehicle's camera always streams video: [MAVLink: the camera mode of a mission changes nothing](#3-mavlink-the-camera-mode-of-a-mission-changes-nothing) |

## 1. APP-6D linear targets with three or more points

| | |
|---|---|
| **Standard** | APP-6D, tactical graphics |
| **The graphics** | Linear Target (`25 240701`) and Linear Smoke Target (`25 240702`) |
| **What the standard says** | In APP-6D these two graphics are a straight line between **two** points, the two ends of the line |
| **What emcc does** | With **two** points, emcc draws what APP-6D says. With **three or more** points, emcc draws them by the rule of **APP-6E**: one line through all the points, so that the line can bend. The graphic is still an APP-6D graphic, with its APP-6D code |
| **Why** | APP-6E, the later edition, draws these two graphics through two or more points, and other systems send them with more than two points. They were first seen in the NVG files of an external system. emcc draws them, instead of showing a marker in their place |
| **What you notice** | A linear target of an APP-6D picture can bend on the map, which APP-6D itself does not draw |

*Seen in the final release:* a Linear Target with two points was drawn as a straight line with a tick at each end; one with four points as one line through all four points, bending, with the ticks; and a Linear Smoke Target with three points the same, bending, with its text *SMOKE*. The graphics with more than two points were brought in with an NVG file, because the map's drawing tool ended these graphics after two points.

The same rule is noted in the row of [APP-6D in chapter 7](07-00-standards.md).

## 2. MAVLink: the frame size of the video stream is not stated

| | |
|---|---|
| **Standard** | MAVLink 2, the Camera Protocol, the message `VIDEO_STREAM_INFORMATION` |
| **The fields** | `resolution_h`, `resolution_v`, `framerate` and `bitrate` |
| **What the standard says** | The fields hold the stream's horizontal and vertical resolution in pixels, its frame rate in hertz and its bit rate in bits a second. The text names no value that means "not known" for these four fields. It names one for the stream's vertical field of view (0), and for the resolution in the camera's own message `CAMERA_INFORMATION` |
| **What emcc does** | The MAVLink plugin sends 0 in all four fields. It sends the stream's type (MPEG-TS), its address, its encoding (H.264) and the horizontal field of view that the camera has at that moment |
| **Why** | The picture's size, rate and bit rate are settings of the simulated camera in UAV simulation and of the FMV output link that sends the video, and the MAVLink plugin knows neither: it is told only the port that the video goes to. The owner decided (AQY, 2026-12-08) to send 0 for what the plugin does not know, instead of a made-up value |
| **What you notice** | A ground control station that shows or uses the stream's size sees 0. QGroundControl 5.1.5 plays the video all the same |

*Not seen:* what QGroundControl shows for a stream of size 0. QGroundControl was not run with the video for this, and the earlier test with it did not use the camera.

The camera's range of field of view is not sent at all, because the message `CAMERA_INFORMATION` has no field for it. That is a part that the standard does not offer, and not a deviation (the owner's AQX). Nor is the owner's AQZ one: a camera whose narrowest field of view is wider than its widest is switched off, and the link says Degraded. That is a check of the plugin's own settings, described in [MAVLink](../src/05-26-mavlink.md).

## 3. MAVLink: the camera mode of a mission changes nothing

| | |
|---|---|
| **Standard** | MAVLink 2, the Camera Protocol, the command `SET_CAMERA_MODE` (530), as an item of a mission |
| **What the standard says** | The command sets a camera's mode: video, still pictures, or an image survey. A camera that cannot take the mode answers that it is not supported |
| **What emcc does** | The MAVLink plugin **accepts** the item when a plan is uploaded, passes it when the mission reaches it, and **does nothing**. The camera stays as it was. The command sent on its own, outside a mission, is answered *unsupported*, as the capture commands are |
| **Why** | A vehicle's camera in emcc always streams video: it has no still-picture mode and no survey mode to set. QGroundControl 5.1.5 sometimes puts this item first in a plan for a vehicle with a camera, so a plan that is uploaded without any change would be refused whole if the plugin refused the item. It was seen in the plugin's developers' check, where it was item 1 of six; in a test of an earlier release candidate with QGroundControl, with a vehicle whose camera was left as the plugin sets it (QGroundControl waited for video on port 5600) and a plan that listed *Initial Camera Settings*, the plan that was uploaded had five items and no camera mode item. What makes QGroundControl add it was not found out. The owner decided (ARG, 2026-12-09) to take it and to change nothing |
| **What you notice** | A plan that asks for the photo or the survey mode is flown, and the camera goes on streaming video. The station may show the mode that it asked for |

The command on its own, outside a mission, was tried on a development release and was answered *unsupported*, both when it was sent to the camera and to the vehicle.

*Not seen:* what QGroundControl shows after the item. In the test of an earlier release candidate with QGroundControl the plan it uploaded had no such item.

The two other camera items that QGroundControl puts in a plan, the gimbal setting (*Mount control*) and the zoom, are done and are not deviations: see [Missions](../src/05-26-mavlink.md#missions).
