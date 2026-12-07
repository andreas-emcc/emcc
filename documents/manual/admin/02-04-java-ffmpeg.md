# Java and ffmpeg

emcc runs on infrastructure that you already have. This chapter says what you may bring of your own, and what emcc needs from it: your own Java and your own ffmpeg. The identity system for the login (Keycloak) is in [Login and rights](04-00-login-rights.md), and the TAK Server in [TLS credentials and TAK Server](05-02-tls-credentials.md).

## Java

The release comes with a Java runtime in `runtime/`, so that nothing needs to be installed. If your organisation wants to run emcc on a Java that it provides and patches itself, that is possible.

- It must be **Java 25 or later**. The server is built for Java 25 and does not start on an older one. Any vendor's Java will do.
- It must have the Java modules that the server needs. These are the modules of the release's runtime, and a full JDK has them all: `java.base`, `java.compiler`, `java.datatransfer`, `java.desktop`, `java.instrument`, `java.logging`, `java.management`, `java.naming`, `java.net.http`, `java.prefs`, `java.scripting`, `java.security.jgss`, `java.security.sasl`, `java.sql`, `java.transaction.xa`, `java.xml`, `jdk.charsets`, `jdk.crypto.ec`, `jdk.jfr`, `jdk.localedata`, `jdk.management`, `jdk.naming.dns`, `jdk.net`, `jdk.unsupported` and `jdk.zipfs`. The command `runtime\bin\java --list-modules` shows the release's own.
- **Tell the start script and the service which Java to use with the environment variable `EMCC_JAVA_HOME`**: the home folder of the Java, the one with `bin` in it. Without it they use the `runtime` folder next to them. `start.bat` prints `Java: ... (EMCC_JAVA_HOME)` when it uses yours, and stops with a message if there is no `bin\java.exe` in it. For the service, set the variable in the window where you run `service-install.bat`: the install script takes the Java from it, and the service keeps to that Java until you remove it and install it again. See [The Windows service](02-03-service.md).

When the server starts, the log has a line that names the Java that runs it: its version, its vendor and its folder. Look there when you are not sure which Java the start script or the service picked.

The release's own runtime is made from the Eclipse Temurin JDK. Its licence is in the `runtime/legal/` folder.

## ffmpeg

emcc uses ffmpeg for two things: to turn MPEG-2 video from a camera into H.264, which a browser can play (see [FMV: full motion video](../src/03-19-fmv.md)), and to make the H.264 video that a simulated camera sends (see [A simulated camera](../src/04-06-camera.md)). Everything else in emcc works without it. The release has a small ffmpeg in `tools/ffmpeg/`, built for this one job, under the LGPL. emcc starts it as a program of its own and talks to it through pipes.

You may use an ffmpeg of your own: set `emc2.conversions.ffmpeg` in `emcc.properties` to the path of its `ffmpeg.exe`. A path that starts with `%emcc%/` is below the emcc folder. Left empty, the setting means the release's. The ffmpeg you bring needs three things, and emcc asks for each **by name**:

- the `h264_mf` encoder, which is Windows' own H.264 encoder. An ffmpeg with another H.264 encoder, such as `libx264`, is not enough;
- the `mpeg2video` decoder;
- the `mpegts` format, both to read it and to write it.

### The check at the start

emcc checks the converter **once, when the server starts**. It runs it with `-version`, `-encoders`, `-decoders` and `-formats`, with no environment variables at all, in a folder of its own, and waits at most 10 seconds for each answer. A converter that hangs therefore delays the start by 40 seconds at the most. The result is in `logs/emcc.log`. When the converter cannot be used, the Monitor says so in the row of FMV, as *No converter installed* or *No encoder installed*.

| In the log | It means |
|---|---|
| `Converter <path>: ffmpeg version ...` | The converter is there and has all three. Nothing to do |
| `No converter at <path>: every conversion fails as unavailable` | There is no file at the path. Check `emc2.conversions.ffmpeg`, or that the release's `tools/ffmpeg/` is there |
| `Conversions unavailable: the converter <path> has no ...` | It lists what is missing: the encoder, the decoder, or the demuxer or muxer of `mpegts`. Use an ffmpeg that has them |
| `Conversions unavailable: the converter <path> did not answer ...` | It did not run, did not answer in 10 seconds, or is not ffmpeg |

Because the converter gets **no environment variables**, an ffmpeg that needs `PATH` or `LD_LIBRARY_PATH` to find its libraries does not run, and the check says that it did not answer. Use a build that carries its libraries, such as a static build. Each conversion later runs the same way, and in a working folder of its own, named `emcc-conversion-` and a number, in the system's temporary folder. emcc removes the folder when the conversion ends.

### On Linux

`h264_mf` is part of Windows. An ffmpeg on Linux has no such encoder, so **every conversion is unavailable on Linux**, whatever ffmpeg you bring, until a Linux release chooses its own encoder. Cameras that send H.264 are not affected. The converter runs under `/usr/bin/nice`, which must be there.

### What goes wrong

If ffmpeg is not there or does not work, only the conversion fails: the FMV panel says "No converter installed", for every reason in the table above, and nothing else stops. The log tells which reason it is. The ffmpeg in the release has no GPL parts, and its licence ships with it. An ffmpeg that you bring has the licence you chose when you got or built it. You may replace the release's `tools/ffmpeg/ffmpeg.exe` with your own build of it, or leave it and point `emc2.conversions.ffmpeg` at yours, as above; the release's `README.txt` names the build and says the same. The exact source of the release's ffmpeg is in the zip next to the release, the one with `-ffmpeg-source` in its name.

### Windows blocks ffmpeg

On a new Windows 11, **Smart App Control** is on by default, and it needs no policy from a domain. It does not let a program run that has no signature that Microsoft trusts, and the `ffmpeg.exe` in the release has none. Windows then says *An Application Control policy has blocked this file*. The files of the zip show no *Unblock* box to tick, because the cause is not that they came from the internet.

emcc names the cause. The log has **one warning**, and the same text is shown where people look: in the status of the FMV plugin, in the row of FMV in the [Monitor](../src/06-00-monitor.md), in the panel of the UAV simulation, and at the top of the FMV page in Settings:

*No encoder installed (Windows blocked tools\ffmpeg\ffmpeg.exe (Smart App Control or another application control policy); see the readme)*

The text at the top of the FMV page is the plugin's state, as the Monitor shows it. Every plugin's page in Settings shows its state in that way: see [Settings](../src/05-00-settings.md).

**What still works.** Everything in emcc but two things: the **video of a simulated camera** and the **conversion of received MPEG-2 video**. They need ffmpeg.

**What you can do.** There are two ways, and the release's `readme.md` says the same under *When it does not start*:

1. **Turn Smart App Control off.** Open Windows Security, then *App & browser control*, then *Smart App Control settings*. Windows cannot turn it on again without a reset of the computer, so it is a decision for the owner of the computer.
2. **Use an ffmpeg that the computer allows.** Set `emc2.conversions.ffmpeg` in `settings/emcc.properties` to the path of an `ffmpeg.exe` that is signed, or is allowed by your policy, and restart the server. It must have the `h264_mf` encoder, the `mpeg2video` decoder and the `mpegts` format, as the list above says.

The `ffmpeg.exe` of the release is not signed in this release.

### The settings for conversions

These are in `emcc.properties`. Restart the server after a change.

| Setting | Default | What it does |
|---|---|---|
| `emc2.conversions.max` | 2 | How many conversions run at once, 1 to 64. The others wait their turn, first come, first served across the plugins |
| `emc2.conversions.input-queue-bytes` | 2 097 152 | The most input that waits for a conversion's process, 64 KiB to 64 MiB |
| `emc2.conversions.max-pixels` | 8 294 400 | The largest picture, in pixels. 8 294 400 is 3840 × 2160. Allowed: 307 200 to 35 000 000 |
| `emc2.conversions.restart-seconds` | 10 | The least time, in seconds, between two starts of the converter for one plugin's stream. 1 to 600 |

A start of a conversion that comes inside the restart time **waits**, and the input that arrives meanwhile is dropped. Other streams are not held up. The conversion then starts when the time is over. The time limits how often a stream that keeps failing can start the converter again.
