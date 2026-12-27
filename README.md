# emcc - Extensible Modular Command and Control

**A proof-of-concept command and control (and simulation) system.** Website: [www.emcc.dev](https://www.emcc.dev)

emcc is a web-based proof of concept of a military command and control (C2) system. It shows units, tactical graphics and tracks on a map that every user shares live, and it exchanges objects with other systems. Humans as architects set the goals and requirements. AI agents write almost all of the code, the tests and the documentation.

> **emcc is a proof of concept.** It is not an operational system, it does not protect classified information, and it is not certified for any use. It is not affiliated with or endorsed by NATO, any armed force or any company.

![The emcc View workspace with a fictional exercise on Gotland: friendly and hostile units, a boundary, phase lines, axes of advance, an objective and a minefield](marketing/assets/screenshots/view-light.jpg)

*The real user interface of the M9.1 release, with a made-up exercise on Gotland, on OpenStreetMap's online map (map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright)). Every unit, name and position is fictional.*

## What it does

- **A shared live picture.** A change made by one user reaches every other user's map at once. The server holds the master copy and checks every change against the user's permissions.
- **Symbols and tactical graphics.** APP-6 unit symbols, and tactical graphics such as boundaries, phase lines, axes of advance, objectives and minefields.
- **Layers with security labels.** Every layer and object carries a security label modelled on STANAG 4774 Edition 1 (ADatP-4774 Edition A). A whole layer can be saved to a file, and loaded into the same emcc or another one.
- **Links to other systems.** Cursor on Target (CoT) in and out, AIS, ADS-B, GMTI (STANAG 4607), NATO Vector Graphics (NVG), full motion video (STANAG 4609, in and out) and MAVLink, each as a plugin. Over MAVLink, a ground control station such as QGroundControl flies the simulated UAVs, with missions and the camera. Up to four videos can be watched at once on a wall, in a browser window of its own.
- **A simulator** with routes, convoys, formations, sensors and events, sending its tracks out through the same links, and simulated cameras on its tracks, as on a UAV, whose video emcc draws from orthophotos and height data that you add, and sends as STANAG 4609. A full motion video stream has the possibility to view 3D objects based on other units in the simulation.
- **Polar maps and military grids:** Web Mercator, Arctic and Antarctic projections; DMS, decimal degrees, UTM/UPS and MGRS.
- **Terrain:** range and bearing, viewsheds and height maps from height data that you add: DTED or GeoTIFF files, or a WMS server that gives heights.
- **The picture in files or in a database.** By default the map's layers and objects are kept in files; PostgreSQL with PostGIS is an option. emcc needs no database.
- **Works without internet.** The browser talks only to the emcc server, and Natural Earth maps ship with the server.

The server is Java 25 with a plain-Java core and a thin Spring Boot edge; the web client is TypeScript with OpenLayers. Everything beyond the core is a plugin, built on a Java and a TypeScript plugin SDK.

## Installation

emcc runs on 64-bit Windows and, from M12, on 64-bit Linux (x64). There is one zip for each, and there is nothing to install: everything emcc needs is in it, a Java runtime included. On Linux, H.264 video needs one more file, which you download from Cisco ([below](#on-linux)).

### On Windows

1. Download the emcc zip for Windows from the [Releases](https://github.com/andreas-emcc/emcc/releases) page, and check it against the SHA-256 list there: in PowerShell, `Get-FileHash <the zip>` prints its SHA-256, which must be the one the list gives for that zip.
2. Unpack the whole zip into a folder of its own, with a short path near the root of a drive. Windows refuses paths that are too deep, and a script started from inside the zip finds nothing.
3. Start emcc with one of the four scripts in that folder:

   | Script | What it does |
   |---|---|
   | `start_standalone.bat` | Starts emcc without login, for this computer only. Double-click it to try emcc |
   | `start.bat` | Starts emcc as `settings/emcc.properties` says, which must name the login. `start.bat -standalone` starts it without login, and a port may follow: `start.bat -standalone 9090` |
   | `service-install.bat` | Installs and starts emcc as the Windows service `emcc`, which follows the settings as `start.bat` does: they must name the login. Run it as administrator |
   | `service-uninstall.bat` | Stops and removes the service. The `data`, `logs` and `settings` folders stay. Run it as administrator |

4. When the server is ready, it prints the line `emcc ready at <address>` (the service writes it to `logs/emcc.log`). Open that address in a browser.

### On Linux

The Linux release has been tested on Rocky Linux 10.3, with SELinux on. Other distributions have not been tried.

1. Download the emcc zip for Linux from the [Releases](https://github.com/andreas-emcc/emcc/releases) page, and check it against the SHA-256 list there: `sha256sum <the zip>`.
2. Unpack it into a folder of its own, in a path without spaces.
3. In that folder, start emcc:

   | Command | What it does |
   |---|---|
   | `./start.sh -standalone` | Starts emcc without login, for this computer only. Use it to try emcc |
   | `./start.sh` | Starts emcc as `settings/emcc.properties` says, which must name the login |
   | `sudo service/service-install.sh` | Installs and starts emcc as the systemd service `emcc`. Unpack emcc where other accounts may read it, such as `/opt/emcc`, and set the login first |
   | `sudo service/service-uninstall.sh` | Stops and removes the service. The `data`, `logs` and `settings` folders stay |

4. When the server is ready, it prints the line `emcc ready at <address>` (the service writes it to `logs/emcc.log`). Open that address in a browser.

**H.264 video on Linux needs Cisco's OpenH264**, which is not in the release. Run `./install-openh264.sh` in the emcc folder: it shows the address of Cisco's licence, asks you to accept that licence and downloads the library from Cisco. Then restart emcc. Without it, a simulated camera's video and the conversion of received MPEG-2 video are unavailable; everything else works. OpenH264 Video Codec provided by Cisco Systems, Inc.

### Upgrading from M11

The upgrade tool in the new release carries your settings, credentials and data across. It only reads the old folder, so that one stays as the way back.

1. Unpack the new release into a new folder next to the old one. Do not start it yet.
2. In the new folder, run `upgrade.bat --check <the old folder>`. It checks everything and writes nothing but its report.
3. Stop the old emcc, and run `upgrade.bat <the old folder>`. If you keep the picture in PostgreSQL, back up the database with `pg_dump` first, and then run `upgrade.bat --backup-done <the old folder>`.
4. Start emcc in the new folder.

M12 upgrades from M11 only. From an older release, upgrade one release at a time. M12 is the first release for Linux, so there is nothing to upgrade from there yet. The details are in [Upgrading to a new release](https://www.emcc.dev/manual/admin/02-09-upgrading.html).

### More about the installation

The [Administrators Manual](https://www.emcc.dev/manual/admin/) has the details: [Installation](https://www.emcc.dev/manual/admin/02-00-installation.html), [Starting the server](https://www.emcc.dev/manual/admin/02-02-starting.html), [The service on Windows and Linux](https://www.emcc.dev/manual/admin/02-03-service.html), and [Java and ffmpeg](https://www.emcc.dev/manual/admin/02-04-java-ffmpeg.html).

## Known issues

**Windows blocks the bundled ffmpeg.** On a new Windows 11, Smart App Control is on by default. It blocks the release's `tools\ffmpeg\ffmpeg.exe`, because that file is not signed ("An Application Control policy has blocked this file"), and there is no *Unblock* box to tick. emcc then shows "No encoder installed (Windows blocked tools\ffmpeg\ffmpeg.exe …)" in the Monitor, on the FMV page in Settings and in the UAV simulation panel.

Only two things need ffmpeg: the video of a simulated camera, and the conversion of received MPEG-2 video. Everything else works. To use them on that computer, there are two ways:

1. **Allow it.** Smart App Control cannot allow a single file. It can only be turned off (Windows Security › App & browser control › Smart App Control settings), and Windows cannot turn it on again without a reset of the computer. That is a decision for the computer's owner. Under another application control policy, such as a company's, its admin can allow the file.
2. **Use your own ffmpeg.** Set `emc2.conversions.ffmpeg` in `settings\emcc.properties` to the full path of your `ffmpeg.exe` (a path that starts with `%emcc%/` is below the emcc folder) and restart the server, or replace `tools\ffmpeg\ffmpeg.exe`. It must be a self-contained (static) build with the `h264_mf` encoder, the `mpeg2video` decoder and the `mpegts` format; a build that has only `libx264` is not enough.
   - ffmpeg.org publishes no Windows programs itself; its [download page](https://ffmpeg.org/download.html) links to builds by others. The "win64-lgpl" build from [FFmpeg-Builds](https://github.com/FFmpeg-Builds/FFmpeg-Builds/releases) (formerly BtbN) has all three; its `bin\ffmpeg.exe` is the file to use.
   - Those builds are not signed either, so Smart App Control may block them too, unless Microsoft already knows the file. That has not been tested.
   - A build you download comes under that build's licence: the one checked for emcc was LGPL 3.0 or later. The release's own ffmpeg is LGPL-2.1-or-later.

The Administrators Manual has the details: [Windows blocks ffmpeg](https://www.emcc.dev/manual/admin/02-04-java-ffmpeg.html#windows-blocks-ffmpeg).

## Login

emcc keeps no users or passwords of its own. For use by more than one person, it needs an identity system that speaks OpenID Connect, which logs the users in and tells emcc their groups. emcc has been tested with Keycloak 26.8.0 only.

The no-login mode (`start_standalone.bat` or `start.bat -standalone`, on Linux `./start.sh -standalone`) is for trying emcc on one computer, never for real work: everyone who reaches it works as one local user with every right. How to set up the login is in [Login and rights](https://www.emcc.dev/manual/admin/04-00-login-rights.html), in the Administrators Manual.

## Problems and ideas

Report a problem or suggest an idea in the [issues](https://github.com/andreas-emcc/emcc/issues/new/choose): there is a form for a bug report and one for a feature request. **Issues are public:** put no classified or sensitive data in them, no real positions, units or names, no passwords, keys, tokens or certificates, and no personal data. Report a security vulnerability by email, as [SECURITY.md](SECURITY.md) says, never in an issue.

## How it was built

emcc is a proof of concept: a passion project run with AI agents as the team. Each agent is a long-lived Claude Code session with one role (architect, plugin designer, core developer, one coder per plugin, integration tester, manager, reviewers, external services, user experience, writers and so on), its own written instructions and its own git worktree.

- Agents never talk to each other. Everything goes through files in git: handover notes, the status board and change requests.
- Every folder has ONE owner. A change in someone else's part needs a change request, and the owner decides.
- The owner approves every merge into `main`.

Where to read more:

| | |
|---|---|
| What the system must do | [requirements.md](requirements.md) |
| How it is built | [docs/architecture/overview.md](docs/architecture/overview.md) and the decision records in [docs/adr/](docs/adr/) |
| The User Manual: the workspaces, the map, the simulator, the settings | [www.emcc.dev/manual](https://www.emcc.dev/manual/), from the sources in [documents/manual/src/](documents/manual/src/01-00-product.md) |
| The Administrators Manual: installation, login, settings, HTTPS | [www.emcc.dev/manual/admin](https://www.emcc.dev/manual/admin/), from the sources in [documents/manual/admin/](documents/manual/admin/README.md) |
| Writing plugins | The [cookbook](docs/plugins/cookbook/README.md), with five recipes (an input link, an output link, a panel, settings, a stream), and the [reference](docs/plugins/reference/README.md). The SDK kit is on the [Releases](https://github.com/andreas-emcc/emcc/releases) page: the `emcc-sdk-<version>` zip, with the cookbook in HTML in its `docs/cookbook/` |
| Building and testing | [tools/README.md](tools/README.md) |

The agents' setup and the project's working records are not in this repository. A later release adds the agents that another developer needs for plugin development.

## Status

emcc is developed using short sprints (1-2 weeks). The pace is high, and it is still common that new functionality requires rewriting of plugins that should be unrelated. The goal is to have a fixed SDK/API for plugins that is rarely changed, but right now new functionality may impose new requirements for plugins.

## Licence

emcc is licensed under the [Apache License 2.0](LICENSE). The third-party software and data in a release, with their licence texts, are listed in its `THIRD-PARTY-NOTICES.txt`. Map data: Made with Natural Earth (public domain), the map that ships with emcc. The screenshots of Gotland and Sundsvall in `marketing/` show OpenStreetMap's online map, which emcc can show: map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

Security: see [SECURITY.md](SECURITY.md).

## Future work

I have lots of ideas that are piled up in my own backlog. These are a few of them that will be implemented in future milestones.

- Visualization of weather based on GRIB files
- A scenario engine that will extend the simulation functionality by introducing the concept of injects and follow-ups of the scenario progress
- Implementation of JISR specifications from AEDP-17 and 18
- HLA implementation to be able to participate in a simulation federation
- WFS support
- Synchronization of data between emcc servers, aka clustering
- Storing and analysing historical data
- Load testing functionality (a ramp-up generation mechanism for creating simulated data to send to external systems)
- ORBAT handling
- Holdings for units (nominal and actual)
- Built-in XMPP chat supporting STANAG 4774 and 4778
- 3D view (mostly for the wow effect in demos...)
- Support for using a local LLM to control emcc and analyse data stored
- Support for forms-based creation of XML messages
- An interface that will allow external tools to control emcc as if they were operators, to be able to create large-scale scenarios
- And more...

## Q and A

- Q: This looks really cool. Why should I pay for a real C2 system when this is free?
- A: Well, looks are not everything. emcc is still miles away from being fully functional and most of all it lacks validation. While verification is possible to do quite well with AI agents controlled by humans with domain knowledge, validation is lacking. So still, the C2 applications from the big suppliers have more functions and are more tested.

- Q: You know, extensible and modular are basically the same thing... So why call it Extensible Modular Command and Control?
- A: Well, it is really really extensible... and modular... The aim is to make it so that plugins can be 100% developed by third parties and that they can add functionality way beyond what is included in the base package.

- Q: You seem to have put quite some work into this and it is released as open source. Are you expecting to make some money from this?
- A: Money was never the driver. It started as a passion project used as a vessel to learn more about how to use agentic coding.

- Q: I have an idea for a really good function that would suit emcc. How do I get that function into emcc?
- A: You basically have 3 options. 1. Do it yourself. The source code is open and there is a plugin framework that is well suited for adding new functionality. 2. Send the idea to me. If it is something I feel would benefit emcc, I may implement it. 3. If you send me the idea and I think it is not beneficial for emcc in a broader context, it will not be a prioritized task. In that case, a business deal can be made to have it implemented. Either only for you, or as a part of emcc on GitHub. Look, there is a small chance for me to make money from this.

- Q: If I send you some non-public NATO specifications, can you implement a plugin only for me?
- A: DO NOT send me any documents or specifications that are classified in any way. That also includes documents with a classification that is NATO Unclassified. I work only with unmarked or public documents for legal reasons.

- Q: We have some classified NATO specifications we want to have implemented in emcc, how do we do that?
- A: The only way is for you to do it yourself as your own plugin. Take a look at the plugin documentation and have a go at it.

## Sources

No classified STANAGs or specifications were used to make emcc, and no document marked NATO UNCLASSIFIED: only unmarked or public documents. Most of them were downloaded from NATO's NSDD, the NATO Standardization Document Database, or from other publicly available sources.
