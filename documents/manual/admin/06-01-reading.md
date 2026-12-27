# Reading the Monitor

The Monitor has these parts, from the top: the **Core** cards, the **TLS credentials**, the section **3D models**, the **Plugins** table, the table **Server services** (when a plugin offers or asks for a service) and the **Core workers** table. The section 3D models is described in [3D models for the simulated camera](02-08-models.md#the-monitor).

## Core

Twelve cards show the state of the server's core.

![The Core cards](images/admin-monitor-tiles.png "The cards of the Core on a Linux server, the card Converter last. Here the picture is kept in files, and no collector is set for OpenTelemetry.")

| Card | What it shows |
|---|---|
| ECore | The state of the server's core, for example Running, and for how long it has been up |
| Live picture | How many objects the server holds, how many layers, and a number that counts every change |
| Browser sessions | How many browsers are connected to the live map |
| Java heap | The memory the server uses, with a bar, and how much it may use |
| Allocation | How fast the server takes memory, for example `1.3 MiB/s`, and ECore's share of it |
| Threads | How many threads the server runs, how many processors it has, and that the workers run on virtual threads |
| Compute threads | How many of the compute threads that the server allows the plugins' compute tasks hold, for example *1 of 11*. The limit is `emc2.compute.max-threads`. See [Compute threads](02-05-compute-threads.md) |
| HTTPS | *Off* with *plain HTTP: no certificate is set (ADR-0061)* (the number names the project's design decision about HTTPS; you need nothing from it), or the state of the certificate: *until* and the date it expires, a mark *expires soon* when it is within 30 days, and *expired* in red. The certificate's subject and issuer are below. See [HTTPS](05-01-https.md) |
| OpenTelemetry | *Off* with *no collector is set*, or the state of the sending of these numbers to a collector: *Waiting*, *Sending* or *Failing*. See [OpenTelemetry](06-03-opentelemetry.md) |
| Picture store | Where the live picture is kept: *Files* with *snapshot and journal in the data folder*, or *PostgreSQL* with how many saved changes wait to be written, when the last write was and how long it took. While the database cannot be written the card says *Degraded* (the changes wait in memory) or *Unavailable* (saved changes are refused), with a mark, since when, the error and the limits. See [When the database goes away](02-07-postgresql.md#when-the-database-goes-away). With PostgreSQL the card also has a section **History**: whether thinning of old history is off, idle, running or failed, the last run (days thinned, events removed, space freed) and the next run; with files it says *no history kept*. See [Thinning out old history](02-07-postgresql.md#thinning-out-old-history). |
| 3D models | How many 3D models the simulated cameras can draw, how many of them come with emcc and how many are yours, how many rules for symbols, and the memory they take. A mark says how many files or rules were refused. Below the cards the section **3D models** lists each model and each refusal. See [3D models for the simulated camera](02-08-models.md) |
| Converter | The ffmpeg that turns received MPEG-2 video into H.264 and encodes a simulated camera's video. The big word is the **H.264 encoder** that emcc uses (`h264_mf`, `libopenh264` or `libx264`), and under it are ffmpeg's version and the path of the file. **While the encoder is Cisco's OpenH264, the card also shows Cisco's credit,** *OpenH264 Video Codec provided by Cisco Systems, Inc.* When the converter cannot be used the card says **Unavailable** with a mark *conversions unavailable* and the reason: no file at the path, something that the converter lacks, or, on Linux, Cisco's library (turned off, not installed, or another file). A mark *encoders unavailable* with a reason means that MPEG-2 can be converted but a simulated camera cannot encode. The card is made once, when the server starts: after you change the converter, its setting or Cisco's file, restart. See [Java and ffmpeg](02-04-java-ffmpeg.md) |

A line under the cards says that allocation is not shown for each plugin, because the plugins' workers share threads, so the server cannot tell their bytes apart. The share of ECore is approximate. `emc2.monitor.allocation=false` switches off the sampling of ECore's own share.

**What to watch:** ECore must say Running, Picture store must not say Degraded or Unavailable, 3D models must not say that files were refused, and Converter must not say *Unavailable* if you use video from cameras or simulated cameras. Java heap should not stay near its limit: a heap that is full all the time means that the server needs more memory, or that something holds on to what it should let go (the Live picture has many more objects than you expect, for example). Browser sessions that grow without users to explain them are worth a look. Compute threads at their limit means that a plugin that needs one waits: see [Compute threads](02-05-compute-threads.md).

## TLS credentials

A section below the cards, shown only when the server has at least one TLS credential for its links (`tls-<name>.properties`). It has a row for each certificate in each credential. The HTTPS certificate is not in this section: it is the card HTTPS.

![The TLS credentials](images/admin-monitor-tls.png "Two credentials: one whose certificates have expired (marked Problem) and one whose certificates expire within 30 days (marked Check).")

| Column | What it shows |
|---|---|
| Credential | The name of the credential: the `<name>` of `tls-<name>.properties` |
| Certificate | **Client**: this end's own certificate, which proves who emcc is. **Trusted**: a certificate in the trust store, one that emcc accepts from the other end |
| Subject, Issuer | Who the certificate is for, and who issued it |
| Expires | The date. A certificate that expires within **30 days** has the tag **Check**. An expired one says *expired* with the date and has the tag **Problem** |

A credential that cannot be read has one row, *Cannot be used*, and the reason. The section says that a credential is read when the server starts, and that a changed one needs a restart. A deprecated setting (`emc2.listeners.credentials`) is named in the server's log, not here. See [TLS credentials and TAK Server](05-02-tls-credentials.md).

## Plugins

A table with one row for each plugin. Above it are two tabs, **All** and **Problems**, each with a number, and a field **Find a plugin**. The field filters the table by a part of the name or of the id of a plugin. **Problems** lists the plugins that need a look, and says "No plugin needs a look" when there are none.

| Column | What it shows |
|---|---|
| Plugin | The plugin's name. Click it to open more about the plugin under its row, and click it again to close that |
| Server | The state of the plugin's part on the server, as a chip, with a short text, for example "no links" or "ready". A chip such as OK, Degraded or Disabled is shown for every plugin |
| Web part here | The state of the plugin's part in your browser. A plugin that has no part in the browser shows a dash |
| Workers | How many workers the plugin runs. A worker is a task inside the server that does the plugin's work |
| Messages/s | How many messages per second the plugin handles |
| Queued | How many messages wait for the plugin |
| Refused | How many messages the plugin refused because it was too busy |
| Connections | The plugin's connections to other systems, for example "2 of 2 running" for the links of GMTI |
| Internet | "declared" if the plugin has declared that it connects to other computers, otherwise a dash. The declaration is made by the plugin's manifest; emcc does not check the hosts |

### The state of a plugin

A plugin's state is a chip:

| Chip | What it means |
|---|---|
| **OK** | The plugin works |
| **Degraded** | The plugin works with limits, and says why. For example a link that cannot connect, a setting that is not valid, a folder that cannot be read |
| **Disabled** | The plugin was refused at the start, and does not run. Its reason is in the row and in the log: see [Plugins from others](02-06-plugins.md) |

A row that needs a look has a coloured bar at its left and the tag **Check** after the name; a plugin that has failed or is disabled has the tag **Problem**. The tab **Problems** lists them. The map view says "drawn without a GPU" when the computer has no graphics card, and is Degraded for it in your browser's column: that is not an error.

![The tab Problems](images/admin-monitor-problems.png "The tab Problems: one plugin that is Degraded because a link cannot connect, and four that are Disabled for four different reasons.")

An error is shown with its reason. The server's log in the `logs` folder says more. [Errors on the Monitor](06-02-errors.md) has examples.

### More about a plugin

Click the name of a plugin and a part opens under its row. It shows:

- how many calls wait for the plugin and how many timers it has, each with its limit;
- the hosts that the plugin may reach, where it has declared any, and what it may connect to;
- the plugin's **workers**: a table with the worker's name, its state (RUNNING, or another state that says what is wrong), how many messages wait, how many per second it handles, the average and the longest time to handle one, and how many times it failed, hung, was restarted and lost messages;
- for a plugin with links, its **connection tasks**: one row for each running link, with its state, for how long it has run, its restarts, the address it listens on or the peer it is connected to, its counters, how many messages wait in its inbox and when it last did anything;
- for a plugin that sends, its **output channels**;
- for the Terrain plugin, its folders and whether they can be read;
- for a plugin that keeps a **cache**, a line "Cache: 0 entries, 0 B of 250 MiB (CR-0062)": how many entries the cache holds and how many bytes of its limit they take. The line is there only when the plugin has used its cache since the server started; at first it says 0. When the plugin's last put was refused because the data folder's drive has less than 1 GiB free, the line adds "its last put was refused: the data folder's drive has less than 1 GiB free". A line with entries was seen after a simulated camera had fetched imagery for its pictures: *Cache: 22 entries, 3.7 MiB of 250 MiB (CR-0062)*. The second sentence was seen with a development setting that makes the drive look nearly full, because a really full drive was not made: *Cache: 0 entries, 0 B of 250 MiB (CR-0062) · its last put was refused: the data folder's drive has less than 1 GiB free*.

![A plugin's cache in the Monitor](images/admin-monitor-cache.png "The opened row of FMV: the last line says Cache: 0 entries, 0 B of 250 MiB (CR-0062).")

A plugin's cache is a place where it keeps what it can fetch again, such as map tiles, so that it need not fetch them twice. emcc sets **no upper limit** on a cache's size: the limit is the plugin's own, and FMV, which keeps its WMS tiles in its cache, has it among its settings as **Cache size** (250 MB by default). **You keep the limit small enough for the drive** that holds the `data` folder: FMV does not check the free space. As a safety net, emcc refuses to add to any cache while that drive has less than **1 GiB free**; it removes nothing for it, and the Monitor says so on the plugin's row, as above. A refused put costs the plugin nothing but a fetch the next time. Free some space on the drive, or lower the plugin's limit, and the caches fill again.

![The opened row of GMTI](../src/images/gmti-monitor-links.png "The row of GMTI, opened: its workers, its two connection tasks and its output channel.")

### What the plugins say

Some plugins say more in the Server column or in the part under the row:

- **Cursor on Target** says "no link configured" before you add a link. Each link is a connection task: a link that receives says that it is listening, and how many events it has read, created and updated, and which layer it writes to; a link that sends says since when it has sent and how many events it has sent. A link that cannot connect says why and when it tries again.
- **GMTI** says in the Server column how each link is doing, for example "sim-in [in udp on 127.0.0.1:47607]: up, 124 packets, 61 dwells, 12 reports a minute, 1 platforms". A link that receives says how many packets, dwells and reports a minute it gets and how many platforms it knows. A link that sends says how many dwells a minute it sends and how many it dropped. A minute means the last 60 seconds. **In the first minute of a link** the numbers are the totals so far, and the line says for how long it has counted: "0 dwells sent in 12 s" for a link that sends, "0 reports in 6 s" for a link that receives. They say "a minute" from then on. A receiving link that has a stored port which it does not use says it: ", Port 47610 is not used". The Connections column says "2 of 2 running". GMTI is Degraded, with the reason, when a fade setting or a colour is not valid. A receiving link with the time *as-received* counts **time re-anchored** each time a recording begins again (a time more than 30 seconds behind the newest): see [GMTI](../src/05-14-gmti.md).
- **Terrain** says "Height data: 6 cells (level 2: 2, level 1: 2, level 0: 2)" when it has found height data (GeoTIFF files are counted in the line too, and so are the files that it skipped; the log says why), "Height data: 0 cells" when the folder is there but empty (a new release), "Height folder not set", or, when the folder cannot be read, "Height folder not readable". When the WMS is set up, the line goes on with *WMS heights: fetching from …*, or says why it does not: see [Terrain heights from a WMS](02-10-terrain-wms.md#the-monitor). The plugin is *Degraded* only while the WMS is on and its server fails.
- **NVG** says "no links" before you add a link. For a link that reads it gives the time of the last call, what it did ("6 items, 6 created, 0 updated, 0 deleted") and the time of the next call. For a link that offers it gives the calls answered, the address and time of the last caller, and the items served.
- **FMV** says "no links" before you add a link. When a link receives a stream, its part also has a table of **streams** (the viewers of each stream, what comes in and goes out, what is dropped and how often a viewer lost frames) and, for MPEG-2, a table of **conversions** (the state of each conversion, what goes in and out, the processor time and details). For an output link it also shows the channel, the folders of imagery and heights, the encoder and the compute task of each camera that sends. The messages *Converter unavailable: …* and *No encoder installed* are in [Java and ffmpeg](02-04-java-ffmpeg.md).
- **UAV simulation** counts its cameras and says how many run, how many poses it made and sent in the last minute, and how many of its outputs do not send. It is Degraded while the output of a running camera is missing.
- **Simulator** counts its routes, tracks, sensors and the items it has sent, in a long line that tells how its simulation is doing: how many routes run, how long the last tick took, and how many moves and outputs were sent or refused.

What the plugins' own lines mean for the user is in the User Manual's chapters on each plugin.

## Server services

From SDK 1.14.0 a plugin can **offer a service** to other plugins, a request with one answer, and a plugin can **ask for** one. The services are declared in the plugins' manifests, and the table **Server services** lists every service that is **installed or asked for**. There is no table, and no heading, while no plugin declares one. In M12 the Terrain plugin offers the service **`terrain.heights`** and the FMV plugin asks for it, so the table has at least that row.

![The Server services table](images/admin-monitor-services.png "The table on a server where a simulated camera runs: terrain.heights, provided by terrain 1.0.0 and up, asked for by fmv about a hundred times a minute, answered in about ten milliseconds in the median.")

| Column | What it shows |
|---|---|
| **Service** | The service's id, `<plugin>.<name>`, and under it the provider's title for it |
| **Provider** | The plugin that offers it, its version of the service, and **up** or **down**. *not installed* when no installed plugin offers it |
| **Askers** | Each plugin that asks for it, with the version range it accepts, the reason its manifest gives, and, where the use is **unmet**, what is wrong: *not installed*, *not running* (the provider is installed, but is not serving: it was left out, did not start or has stopped), or *version … outside the range* |
| **Asks/min** | How many asks were made in the last minute |
| **Failures** | The failures since the server started, by reason (for example `TIMEOUT 3, BUSY 1`), and *late* for answers that came after the asker had given up; *none* before the first |
| **Answer time (median, 95%)** | The median and the 95th percentile of the last 256 answers, in milliseconds; a dash before the first |

**A row with an unmet use has the tag Check.** It is not a problem: a use is **soft**. The asking plugin starts and runs without the service, **its state stays OK**, and its own row in the Plugins table names each unmet use in its status: *Ground: no height service; terrain.heights: not installed* (the FMV plugin's, when the Terrain plugin is not there), or, for a plugin with three unmet uses, *terrain.heights: version 1.0.0 outside ^2.0.0; test-provider.lookup: not running; test-provider.other: not installed*. What the plugin cannot do without the service is in that plugin's chapter.

![An asking plugin's row](images/admin-monitor-services-asker.png "The row of the FMV plugin: OK, and the last part of its line says Ground: from terrain.") A plugin that offers a service is started **before** the plugins that ask for it, and stopped after them.

![The Server services table without the Terrain plugin](images/admin-monitor-services-noterrain.png "The Terrain plugin is not installed. The service has no provider (*not installed*), the row has the tag Check, and fmv's use is unmet.")

**What was tried.** Two test plugins, made from the plugin template for the purpose, were put into the `plugins` folder of a development build of M12: one that declares a service and never serves it, and one that asks for three services (the Terrain plugin's in a version it does not offer, one that the first declares but does not serve, and one that the first does not declare). Both started and were OK, and each row of the Monitor showed its use unmet with the tag *Check*, in the words above; the Terrain plugin's service was *up*. On a later build, the FMV plugin asks for `terrain.heights` while a simulated camera runs: the row above shows the asks, no failures and the answer times, and with the Terrain plugin taken out of the `plugins` folder the row says *not installed*, as the second picture shows. The title of a service is on its own line under its id. **Not tried:** a service that is installed but not running, and a failure or a late answer in the table (the counts were *none*).

## Core workers

A table with one row for each worker of the server's core: for example the one that stores objects, the one that expires objects, one that starts each plugin, and one for each connected browser.

| Column | What it shows |
|---|---|
| Worker | The worker's name |
| State | RUNNING, or another state that says what is wrong |
| Queued | How many messages wait, out of how many fit |
| Messages/s | How many messages per second it handles |
| Average ms, Longest ms | How long it takes to handle a message |
| Failures, Hung, Restarts, Lost | How many times the worker failed, stopped responding, was restarted by the server, and lost messages |

In a healthy system the numbers in the last four columns are 0. A worker that fails or hangs is restarted by the server. A queue that is always nearly full, a *Longest ms* that grows, or numbers in the last four columns that grow, mean that a worker cannot keep up or keeps failing: look in the log for the worker's name, and report it with the log.
