# What's new

This chapter tells an administrator what is new in the release that this book describes, so that you know what to expect and where to read more. Each section says what the feature is, what it is for and where to find it, and it links to the chapter that has the details. The newest release comes first. What a user meets on the map is in the User Manual's [What's new](../src/00-00-whats-new.md).

## New in M12

### The Linux release and its service

emcc now comes for Linux as well: a zip named `emcc-<name>-<date>-<build>-linux-x64.zip`, for x64, with its own Java runtime, as the Windows release has. You unpack it and start it with `./start.sh` (`./start.sh -standalone` for a first try without login). It was tried on Rocky Linux 10.3, which is compatible with RHEL 10, with SELinux on. The converter that runs `/usr/bin/nice` needs it to be there. To run emcc as a **systemd service**, unpack it where others may read, for example `/opt/emcc`, set the login in `settings/emcc.properties`, and run `sudo service/service-install.sh`. The service is named `emcc`, starts at boot, starts again 10 seconds after a failure and runs as the system account `emcc`, which may change only `data/`, `logs/` and `settings/credentials/`. `sudo service/service-uninstall.sh` removes it and keeps your data, logs and settings. The journal, `journalctl -u emcc`, holds the same log as `logs/emcc.log`. See [The Windows service](02-03-service.md#linux), the section Linux.

### H.264 on Linux: Cisco's OpenH264

Windows makes H.264 video with its own encoder. Linux has none, so the Linux release's ffmpeg uses **Cisco's OpenH264** library, which is **not in the release**: Cisco allows its use at no cost only when the user downloads it. You install it with `./install-openh264.sh` in the unpacked folder, which shows Cisco's licence, asks you to accept it, downloads the file from Cisco and puts it into `tools/ffmpeg/`; restart emcc afterwards. Without it, MPEG-2 conversion and a simulated camera's video are unavailable and the rest of emcc works. emcc checks the file against the SHA-256 in `tools/ffmpeg/BUILD.txt` when it starts, and the setting `emc2.conversions.openh264=false` turns its use off. Cisco asks for a credit, and emcc shows *OpenH264 Video Codec provided by Cisco Systems, Inc.* on the Monitor's new card **Converter** and in the log line at the start, while the library is used. You may also point `emc2.conversions.ffmpeg` at an ffmpeg of your own. See [Java and ffmpeg](02-04-java-ffmpeg.md#on-linux-cisco-s-openh264).

![The card Converter with Cisco's credit](images/admin-monitor-converter-ok.png "The Monitor's card Converter on Linux when Cisco's library is installed and used.")

### Upgrading from M11

You no longer move an installation by hand. Unpack M12 next to M11 and run its upgrade tool in the new folder, `upgrade.bat` on Windows or `upgrade.sh <the M11 folder>` on Linux. It copies your settings, credentials (with their permissions), data and the documents of the plugins and the users into the new folder, and the M11 folder is only read, so it stays the way back. `upgrade --check` does the same checks and writes nothing, while the old emcc may still run. The tool stops before it writes anything when a check finds a problem, for example a plugin whose settings would fall back to their defaults. With the picture in PostgreSQL it asks for your `pg_dump` first, because M12's first start changes the tables. See [Upgrading to a new release](02-09-upgrading.md). A plugin that changes its settings between releases can carry the old ones across itself: [that is described there too](02-09-upgrading.md#a-plugin-that-carries-its-settings-across-itself).

### Thinning out old history

With the picture in PostgreSQL the history grows with every saved change. From M12 emcc **thins** the old days each night: of the moves that no user made, an object keeps one in each interval, and its first and last move of the day. By default a day older than 1 day keeps one move in 10 seconds, older than 7 days one a minute, and older than 30 days one in 10 minutes. Every other change and every move that a user made is kept, and the current picture is never touched. **What is removed is gone**, so take a backup first. Thinning is on in a new installation. After an upgrade from M11 it is **off** until you turn it on, for that reason. The bands, the time of the run and the limit are settings, and the card **Picture store** in the Monitor has a **History** section. See [Thinning out old history](02-07-postgresql.md#thinning-out-old-history).

### Terrain heights from a WMS

The Terrain plugin can take heights from a **WMS server** as a third source, beside DTED and GeoTIFF files. The setting is off by default and then emcc contacts no server for heights. When it is on, the server fetches 256 by 256 squares from the address you set, in the BIL32 format, and keeps them on disk, so the viewshed and the height map work offline over ground that was fetched. A point on the ground takes its height from the finest source that has one. The chapter says what the server must give and how a GeoServer layer is set up for it. The simulated cameras take their ground from the Terrain plugin too, so FMV's own setting for a height folder is gone. See [Terrain heights from a WMS](02-10-terrain-wms.md).

### Layer files and their limits

A user can save a whole layer to a file and import it into this emcc or another one, in the Layers panel (see the User Manual's [What's new](../src/00-00-whats-new.md#saving-and-loading-a-whole-layer)). A file is checked in full before anything is changed, and you set the limits in `settings/emcc.properties`: the size of a file (64 MB by default), the number of objects (100 000), the number of JSON values (10 million, or less when the server has little memory, because the file is read into memory) and how many checks and imports may run at once (one for each user, two on the server). Each export and import is written to the log with the user. See [Layer files](02-11-layer-files.md).

### The wall, and a vehicle's video

The FMV wall shows at most **4** videos by default, and the setting **Videos on a wall** in Settings lowers it (1 to 4). The reason is that a browser keeps six connections to emcc and each playing video holds one. A wall of four leaves two for the map and a video window. A MAVLink vehicle's camera now gets its FMV link without an output link of yours, to `127.0.0.1` and the port of the vehicle's video address; you still make an output link yourself when the controller is on another computer. See [FMV output links, imagery and terrain](../src/05-24-fmv-output.md#vehicle-video).

### What the Monitor shows now

The Core has twelve cards, among them the new **Converter**. The card **Picture store** has the **History** section, the plugins' table has a **Server services** section with the services that plugins offer each other (for example the Terrain plugin's heights), and Terrain's line shows the WMS heights. The row of FMV in the Monitor carries the converter's reason when a stream cannot be converted, as *Converter unavailable:* and the reason, the same text that the FMV panel shows to users. See [Reading the Monitor](06-01-reading.md).

### Smaller changes

- **Start scripts.** A script that you double-click in Explorer (`start.bat`, `upgrade.bat`, the service scripts) now waits for a key before it closes when it has failed, so that you can read why: the window stays open at *Press any key to continue*. Started from a command prompt, the script ends as it always did.
- **Out of memory.** emcc now ends when it runs out of memory instead of hanging, and Java says *Terminating due to java.lang.OutOfMemoryError: Java heap space* in the window where emcc was started. The Linux service's unit starts emcc again 10 seconds later.
- **MAVLink rights.** The release's `settings/emcc.properties` now gives the two MAVLink rights, **view** and **control**, to the demo realm's groups, and the example in [Groups and rights](04-03-groups.md) names them.
