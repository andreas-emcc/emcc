# Errors on the Monitor

This chapter shows what some errors look like on the Monitor, what causes each, and what to do. Every example here was **provoked on purpose** in a running release, so the texts and the pictures are what the Monitor says. Where an error could not be provoked, the chapter says so at the end.

The pictures show the Monitor's own look. The log, `logs/emcc.log`, always says more than the Monitor does: open it beside the Monitor.

## A link cannot connect

![A Cursor on Target link that cannot connect](images/admin-monitor-cot-refused.png "The row of Cursor on Target: Degraded, tagged Check, with the reason in the Server column.")

**What you see.** The plugin is **Degraded**, with the tag **Check**, and the Connections column says *0 of 1 running*. The Server column says:

*tak-down: not connected (java.net.ConnectException: Connection refused: getsockopt), next try 2026-12-02T08:21:40Z, 0 read, 0 created, 0 updated, 0 sent [both tcp 127.0.0.1:1]*

**Cause.** The link names a host and a port where nobody listens, or where a firewall stops the connection. The text in brackets, after the link's name, is the link's mode, the direction and the address. The time is when emcc tries again: a link that cannot connect keeps trying, with longer waits.

**What to do.** Check the address and the port in the link, that the other system runs and listens, and that nothing in between stops the connection. The text after *not connected* is Java's own: *Connection refused* means that the other computer answered that nobody listens; *timed out* means that nothing answered, which is mostly a firewall; *UnknownHostException* means that the name is not known.

*How it was provoked:* a Cursor on Target link with Transport `tcp` to `127.0.0.1`, port 1.

## A link cannot listen

![A GMTI link that cannot listen](images/admin-monitor-gmti-port.png "The row of GMTI: Degraded, with a link that cannot bind its port.")

**What you see.** The plugin is **Degraded**, **Check**, *0 of 1 running*, and the Server column says:

*port-taken [in tcp-server on 127.0.0.1:18170]: down: java.net.BindException: Address already in use: bind (emcc's own port: 18170), 0 packets, 0 dwells, 0 reports in 49 s, 0 platforms*

**Cause.** The link listens on a port that another program, or another link, already holds. A port can be held by only one program at a time. UDP and TCP ports are separate.

Here the port is **emcc's own**: the port of the server's HTTP, of its HTTPS or of its redirect. ECore does not let a plugin's TCP listener use those ports. The text in brackets says *(emcc's own port: 18170)* after Java's message. A plugin that reports the refusal in its own words may say *port 18170 is emcc's own port*. The server starts as usual, and the link tries again with longer waits, up to 60 seconds. A listener on UDP with the same number is not refused.

**What to do.** Choose another port for the link, or stop what holds the port. The Monitor row of the plugin opened shows the link's listening address in the table *connection tasks*. The log, `logs/emcc.log`, has a warning at each try, with the plugin's name and the link's name, for example *Plugin gmti: connection task port-taken cannot bind: Address already in use: bind (emcc's own port: 18170)*.

*How it was provoked:* a GMTI link with Mode `tcp-server`, Direction `in`, listening on the port of the emcc server.

## A folder cannot be read

![The Terrain plugin](images/admin-monitor-terrain.png "The row of Terrain: Degraded, because its height data folder does not exist.")

**What you see.** **Degraded**, **Check**, and in the Server column:

*Height folder not readable: the folder "heights" does not exist or cannot be read*

**Cause.** The setting *Height data folder* in Settings, Terrain, names a folder that does not exist or that the account that runs emcc may not read. The name in the message is the folder's role, not its path.

**What to do.** Correct the folder in Settings, or make it readable by the account that runs emcc. A folder that exists and is empty gives *Height data: 0 cells*, which is not an error. The release's own folder, `settings/terrain`, is read by default.

*How it was provoked:* the setting *Height data folder* set to a path that does not exist.

## A plugin is refused

![Plugins that are Disabled](images/admin-monitor-problems.png "Four plugins from others that were refused at the start, each for another reason, and the Cursor on Target row from the first example.")

**What you see.** The plugin's row has the state **Disabled**, the tag **Problem**, no workers, and a reason in the Server column. The plugins here were made for this example. Their reasons were:

| Reason in the row | What was wrong | What to do |
|---|---|---|
| *invalid plugin.json: Unexpected character ('t' (code 116)): was expecting double-quote to start property name* | The manifest `plugin.json` is not valid JSON | Correct the manifest. A manifest saved with a **byte order mark**, as some editors and some PowerShell commands do, is not valid either: it says *Unexpected character ('﻿' (code 65279 / 0xfeff))*. Save the file as UTF-8 **without** a byte order mark |
| *needs SDK ^2.0.0, but ECore implements 1.11.0* | The plugin was made for another version of the plugin SDK than this release has | Get a version of the plugin for this release. [Which release is running](01-00-introduction.md#which-release-is-running) says the release's SDK version |
| *the folder name differs from the plugin id othername* | The folder in `plugins/` is not named as the plugin's id | Rename the folder to the id that the message names |
| *depends on nosuch, which is not installed* | The plugin needs another plugin that is not in `plugins/` | Install the plugin that it names |

A plugin that was refused is not running. The log has the same reasons, one line for each, at the start: *Plugin brokenjson is disabled: invalid plugin.json: ...*. A plugin marked `required` in its manifest that fails stops the server from starting. See [Plugins from others](02-06-plugins.md).

*How it was provoked:* four folders in `plugins/`, each with a manifest made to be wrong in one way, and a restart.

## A certificate is about to expire, or has expired

![The HTTPS card, certificate expires soon](images/admin-monitor-https-soon.png "The HTTPS card for a certificate that expires within 30 days.")
![The HTTPS card, certificate expired](images/admin-monitor-https-expired.png "The same card after the certificate was replaced by one that has expired.")

**What you see.** On the **HTTPS** card, the date, and a mark: *expires soon* (within 30 days) in amber, or *expired* in red. The card also names the certificate's subject and issuer. For the certificates of the TLS credentials of links, the section **TLS credentials** has the same marks, **Check** and **Problem**, in the column *Expires*: see [Reading the Monitor](06-01-reading.md).

**Cause.** The certificate's end date is near or has passed. A browser that opens an expired HTTPS certificate refuses to open the page without a warning; a link whose TLS credential has expired fails at its start.

**What to do.** Get a new certificate and **Replace…** it in [Settings › Certificates](05-03-settings-certificates.md): the HTTPS certificate and the TLS credentials both apply at once. Or replace the files by hand: a renewed **HTTPS** certificate, the same files replaced, is picked up **without a restart**: the card changed from the first picture to the second only by replacing the key store file. A **TLS credential** for a link is read at the start, so after the new files are in place, restart the server. See [HTTPS](05-01-https.md) and [TLS credentials and TAK Server](05-02-tls-credentials.md).

The log also says it at every start, once for each credential: *TLS credential old: its certificate expired on 2025-10-30T22:00:00Z*, and *TLS credential soon: its certificate expires on 2026-12-09T23:00:00Z*.

*How it was provoked:* two test certificates made with the `keytool` of the release's runtime, one with a start date and validity so that it ends in a week and one that ended last year, as the HTTPS certificate and as TLS credentials.

## The OpenTelemetry export is not sending

![The OpenTelemetry card, failing](images/admin-monitor-otel-failing.png "The OpenTelemetry card: Failing, with the reason and the counts.")

**What you see.** The card **OpenTelemetry** says *Failing*, *not sending*, the reason, the address, the interval and the counts: *ConnectException · nothing sent yet · to http://127.0.0.1:4318/v1/metrics every 30 s · 0 sent, 2 failed*.

**Cause.** The collector does not answer at the address in `emc2.telemetry.otlp.endpoint`: it does not run, the address or port is wrong, or a firewall stops the connection. The reason after *Failing* is Java's: *ConnectException* means that nobody answers at the address.

**What to do.** Start the collector, or correct the address and restart the server. emcc sends again at the next interval and does not keep the numbers that it could not send. See [OpenTelemetry](06-03-opentelemetry.md).

*How it was provoked:* the endpoint set to a port where nothing listens.

## A credentials file can be read by others

**What you see.** Nothing on the Monitor. The log has, at every start, one warning for each file:

*settings/credentials/tls-old.properties can be read by other users of this computer: give read access only to the account emcc runs as and to administrators*

**Why it is not on the Monitor.** Keeping the folder private is the administrator's task, not a state of the running server. Read the log after the first start. See [The credentials folder](03-02-credentials.md), which also says how to make the server refuse to start instead.

*How it was provoked:* a `.properties` file with a setting in it, in a folder that other users may read.

## A converter is missing

**What you see.** The log has one warning at the start:

*No converter at (the path of the file): every conversion fails as unavailable (emc2.conversions.ffmpeg)*

The FMV plugin and the UAV simulation then say *Converter unavailable: …* or *No encoder installed* where a stream or a camera needs it. Everything else works. The Monitor's card **Converter** says *Unavailable* with the same reason. On Linux the reason may be Cisco's library instead of a missing file: *turned off*, *not installed: run install-openh264.sh* or *its SHA-256 differs*. See [Java and ffmpeg](02-04-java-ffmpeg.md).

*How it was provoked:* `emc2.conversions.ffmpeg` set to a file that does not exist. The log's warning was seen; the states of FMV and of a camera were not provoked here, and their texts are those of the User Manual's chapters on FMV and the camera.

## The picture's database is away

![The card Picture store, unavailable](images/admin-monitor-picture-unavailable.png "The card Picture store when the database has been away longer than the limit.")

**What you see.** The card **Picture store** says *Degraded* with the mark *changes wait in memory*, and after the limit *Unavailable* with the mark *saved changes refused*. Under the name it says since when the writes fail, how many changes wait, the database's error, when it was last written, and the limits: *away since 9:47:12 PM · 1 waiting · PSQLException: Connection to 127.0.0.1:15450 refused · last written 9:46:23 PM in 9 ms · refused past 100000 waiting or 40 s away*. Users who make a change in the Unavailable step see *the picture cannot be saved now: its database is away; try again later (STORE_UNAVAILABLE)*.

**Cause.** The database does not answer: it is stopped, a firewall or the network is in the way, or its login was changed. The error on the card is the database driver's.

**What to do.** Get the database back and check the login. Nothing that was saved is lost while the card says Degraded: what waited is written, in order, at the first write that succeeds, and a card that said Unavailable is back at *PostgreSQL* within about 10 seconds after that. Then tell the users to repeat what was refused. Chapter [The picture in PostgreSQL](02-07-postgresql.md#when-the-database-goes-away) says more, and which settings move the limits.

*How it was provoked:* the test database reached through a small relay program on another port, with `emc2.picture.postgresql.max-away=40s`; the relay was stopped, a layer was made, and 40 seconds after the first failed write another layer was refused; then the relay was started.

## What could not be provoked

These states exist, and a row that has them looks like the examples above, but they could not be made to happen on purpose in a healthy release, so there is no example of them here.

- **A worker that fails or hangs.** The table *Core workers*, and the workers of a plugin, have the columns *Failures*, *Hung*, *Restarts* and *Lost*. In a healthy release they stay at 0. If one of them grows, a worker has failed or stopped responding and the server has restarted it: report it with the log.
- **Messages refused because a plugin is too busy.** The column *Refused* counts them. It stays at 0 unless a plugin's queue is full.
- **No compute thread free.** A plugin that needs a compute thread when the server's limit is reached waits: the card *Compute threads* shows the limit reached, and a camera says *No render thread*. See [Compute threads](02-05-compute-threads.md).
- **A cache put that is refused because the drive is nearly full.** The plugin's row says "its last put was refused: the data folder's drive has less than 1 GiB free". It needs a drive with less than 1 GiB free, and a plugin that uses its cache. Free space on the drive: see [More about a plugin](06-01-reading.md#more-about-a-plugin). Seen with a development setting that makes the drive look nearly full; a really full drive was not made.
- **A plugin that fails while it runs**, not at the start.
- **The identity system being down** is not shown on the Monitor: see [When the login does not work](04-07-problems.md).
