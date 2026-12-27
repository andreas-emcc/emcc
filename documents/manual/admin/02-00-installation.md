# Installation

This part is about getting emcc onto a computer and running: what the release holds, how to start it, how to run it as a Windows service, what you may bring yourself (Java, ffmpeg, plugins), the option of keeping the live picture in PostgreSQL, and your own 3D models for the simulated camera: see [The picture in PostgreSQL](02-07-postgresql.md) and [3D models for the simulated camera](02-08-models.md). The terrain tools can take heights from a WMS server too: [Terrain heights from a WMS](02-10-terrain-wms.md). The limits for layers that users save to files and read in are in [Layer files](02-11-layer-files.md). How to move to a new release is in [Upgrading to a new release](02-09-upgrading.md).

emcc comes as a zip file for Windows x64 and one for Linux x64. You unpack it, and everything that emcc needs is in the folder, including a Java runtime: you install nothing. The release has no installer and writes nothing outside its own folder, except for the Windows service, which you install yourself if you want it.

A release is the zip, `emcc-<name>-<date>-<build>-windows-x64.zip` or `...-linux-x64.zip`, and two files next to it that you need only in some cases: the source of the ffmpeg that the release runs (`...-ffmpeg-source.zip`, see [Java and ffmpeg](02-04-java-ffmpeg.md)) and, where there is one, a demo-data zip with height data for the terrain tools.
