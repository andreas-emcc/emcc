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

- an H.264 encoder that emcc knows by name. emcc takes the first of these that the ffmpeg lists: `h264_mf` (Windows' own encoder, the Windows release's), `libopenh264` (Cisco's OpenH264, the Linux release's: see [On Linux](#on-linux-cisco-s-openh264)) and `libx264` (which is GPL: it is yours and is never shipped);
- the `mpeg2video` decoder;
- the `mpegts` format, both to read it and to write it.

### The check at the start

emcc checks the converter **once, when the server starts**. It runs it with `-version`, `-encoders`, `-decoders` and `-formats`, with no environment variables at all, in a folder of its own, and waits at most 10 seconds for each answer. A converter that hangs therefore delays the start by 40 seconds at the most. The result is in `logs/emcc.log`. When the converter cannot be used, the Monitor says so in the row of FMV, as *Converter unavailable: …* (the reason follows the colon) or *No encoder installed*.

| In the log | It means |
|---|---|
| `Converter <path>: ffmpeg version ...; H.264 encoder <name>` | The converter is there and has all three, and the line names the encoder that emcc will use. With Cisco's OpenH264 the line ends with its credit in brackets: *(OpenH264 Video Codec provided by Cisco Systems, Inc.)*. Nothing to do |
| `No converter at <path>: every conversion fails as unavailable` | There is no file at the path. Check `emc2.conversions.ffmpeg`, or that the release's `tools/ffmpeg/` is there |
| `Conversions unavailable: the converter <path> has no ...` | It lists what is missing: the encoder, the decoder, or the demuxer or muxer of `mpegts`. Use an ffmpeg that has them |
| `Conversions unavailable: the converter <path> did not answer ...` | It did not run, did not answer in 10 seconds, or is not ffmpeg |
| `Conversions unavailable: the converter <path> cannot start: ...` | On Linux: the system's loader could not start it, and the rest of the line is the loader's own, for example *error while loading shared libraries*. An ffmpeg of your own that needs libraries emcc cannot give it (it has no environment) ends here |
| `Conversions unavailable: Cisco's OpenH264 ...` | On Linux, with the release's converter: Cisco's library is turned off, not installed, or not the file that was expected. The three are in the next section |
| `Encoders unavailable: ...` | The converter can convert MPEG-2, but it lacks something that a simulated camera's encoder needs (the `rawvideo` decoder or demuxer, the `h264` muxer or the `h264_metadata` filter). The camera says *No encoder installed*; the conversion of MPEG-2 still works |

Because the converter gets **no environment variables**, an ffmpeg that needs `PATH` or `LD_LIBRARY_PATH` to find its libraries does not run, and the check says that it did not answer, or, on Linux, that it cannot start. Use a build that carries its libraries, such as a static build. Each conversion later runs the same way, and in a working folder of its own, named `emcc-conversion-` and a number, in the system's temporary folder. emcc removes the folder when the conversion ends.

### On Linux: Cisco's OpenH264

`h264_mf` is part of Windows, so the Linux release makes H.264 with another encoder: ffmpeg's `libopenh264`, which uses **Cisco's OpenH264 binary**. The Linux release's ffmpeg is built to load that library, as `libopenh264.so.8`, from its own folder, `tools/ffmpeg/`. **The library is not in the release.** Cisco allows its binary to be used at no cost only when the user downloads it separately, so you download it from Cisco yourself, with the script `install-openh264.sh` that is in the top folder of the Linux release. Without the file **every conversion is unavailable on Linux**: received MPEG-2 video is not converted, and a simulated camera sends nothing. Cameras that send H.264 are not affected, and nothing else in emcc stops. The converter runs under `/usr/bin/nice`, which must be there.

**To install it**, run the script in the unpacked emcc folder, in a terminal, and restart emcc afterwards:

```
./install-openh264.sh
```

The script says what it will install (Cisco's OpenH264 2.7.0, file `libopenh264-2.7.0-linux64.8.so.bz2`), prints the credit and the address of Cisco's licence, and asks **Do you accept Cisco's licence for the OpenH264 binary? [y/N]**. Only `y` goes on. It then downloads the file from Cisco over https (`https://ciscobinary.openh264.org/`), unpacks it, and puts it into `tools/ffmpeg/` as `libopenh264.so.8`. **Restart emcc afterwards**: the check reads the file once, at the start. These are its options:

| Option | What it does |
|---|---|
| `--accept-cisco-license` | The same, without the question: you have accepted Cisco's licence by giving the option. Without a terminal the script refuses to go on unless you give it |
| `--file <path>` | Installs a copy of `libopenh264-2.7.0-linux64.8.so.bz2` that you downloaded yourself, for a computer that has no internet. Download it from the address above on another computer and bring it |
| `--dest <folder>` | Installs into that folder in place of `tools/ffmpeg/` |

The script needs `bunzip2` (the package `bzip2`) and `curl` or `wget`, except with `--file`. It checks that what it unpacked is a Linux library, and **checks no hash**: you are the one who downloads the file. emcc itself never downloads anything from Cisco.

**What emcc checks when it starts.** The Linux release's `tools/ffmpeg/` has a file `BUILD.txt` that names the library and the SHA-256 that Cisco publishes for it. At the start, **before it runs ffmpeg at all**, emcc looks for `libopenh264.so.8` beside it and compares the file with that SHA-256. It is read once: **after you install, replace or remove the file, or change the setting below, restart emcc.** If the file is there, is the one `BUILD.txt` names, and its use is not turned off, the converter runs and the log says so (the first row of the table above). Otherwise the converter is not run, so that it cannot load some other library by that name, and **every conversion and every simulated camera's encoder is unavailable**, with one of these reasons. The log has it as *Conversions unavailable: ...*, the Monitor's Converter card (below) shows it, and the FMV panel says *Converter unavailable:* followed by the same reason. A simulated camera says *No encoder installed* and adds ECore's reason in brackets:

| The reason says | What it means and what to do |
|---|---|
| *Cisco's OpenH264 is turned off (emc2.conversions.openh264=false), and the converter needs it* | You turned it off: see below. Set it to `true` or remove the line, and restart |
| *Cisco's OpenH264 library ... is not installed: run install-openh264.sh in emcc's folder, then restart emcc* | There is no `libopenh264.so.8` where `BUILD.txt` says. This is the state of a new Linux release. Install it |
| *Cisco's OpenH264 library ... is not the one BUILD.txt names (its SHA-256 differs): install it again with install-openh264.sh* | A file is there, but it is not the one that was expected: another version, a damaged download or a file that was changed. Install it again with the script. The check is the only place a hash is looked at: the script does not |
| *... could not be read* | The file is there but emcc cannot read it. Look at its owner and rights |

![The card Converter, unavailable](images/admin-monitor-converter.png "The Monitor's card Converter on Linux when Cisco's library is not installed.")

**To turn it off**, set `emc2.conversions.openh264=false` in `settings/emcc.properties` (the release has it there as a commented line, `true` being the default), or delete `tools/ffmpeg/libopenh264.so.8`, and restart emcc. Cisco's licence asks that you can do this. Turned off, the release's converter does not run at all, and conversions and encoders are unavailable with the first reason above. The setting also keeps an ffmpeg of your own from using `libopenh264`: it then takes `h264_mf` or `libx264`, if it has one, and the log's *no H.264 encoder* line names the setting if it has neither.

**The credit.** Cisco's licence asks that software that uses its binary shows this text where you control the use of the binary:

> OpenH264 Video Codec provided by Cisco Systems, Inc.

emcc shows it in two places, **only while OpenH264 is the encoder that is used**: at the end of the log's line *Converter ...: H.264 encoder libopenh264 (OpenH264 Video Codec provided by Cisco Systems, Inc.)* when the server starts, and on the Monitor's **Converter** card in the Core, which also shows the encoder, ffmpeg's version and the converter's path (see [Reading the Monitor](06-01-reading.md)). Cisco's licence text is in the last section of this chapter, and in `THIRD-PARTY-NOTICES.txt` of the Linux release.

![The card Converter with Cisco's credit](images/admin-monitor-converter-ok.png "The Monitor's card Converter on Linux when Cisco's library is installed and used.")

**An ffmpeg of your own on Linux** may have `libopenh264` or `libx264` (which is GPL: it is yours and is never shipped). **Its file is not checked for a hash** when the folder it is in has no `BUILD.txt` that names a library, and emcc takes the first encoder in the order above that it lists. If it needs a library that Linux's loader does not find, the log says *cannot start: ...* with the loader's own line. It must carry its libraries, because emcc gives it no environment: see the check above.

*Tried on Rocky Linux 10.3, with the Linux release of a development build of M12, unpacked in a folder of its own and started with `./start.sh -standalone` on its own port:* with no library the log said *Conversions unavailable: Cisco's OpenH264 library … is not installed: run install-openh264.sh in emcc's folder, then restart emcc (see …/BUILD.txt)*, and the Converter card said *Unavailable* with the same text. A file of other content gave *is not the one BUILD.txt names (its SHA-256 differs)*. A file with its rights taken away gave *could not be read: AccessDeniedException*. `emc2.conversions.openh264=false` gave *Cisco's OpenH264 is turned off (emc2.conversions.openh264=false), and the converter needs it*. `./install-openh264.sh` in a session with no terminal refused and said how to accept. With `--accept-cisco-license` it downloaded Cisco's file and put `libopenh264.so.8` into `tools/ffmpeg/`, and the file's SHA-256 was the one `BUILD.txt` names. After a restart the log said *Converter …/tools/ffmpeg/ffmpeg: ffmpeg version 9.0.3 …; H.264 encoder libopenh264 (OpenH264 Video Codec provided by Cisco Systems, Inc.)*, and the card showed `libopenh264` with the credit, ffmpeg's version and the path. The release's ffmpeg then made H.264 from a raw picture through pipes. Another ffmpeg (a copy of the release's, in a folder with no library and no `BUILD.txt`, named by `emc2.conversions.ffmpeg`) gave *the converter … cannot start: …/ffmpeg: error while loading shared libraries: libopenh264.so.8: cannot open shared object file: No such file or directory*. The release was also installed as the systemd service from a copy in `/opt/emcc`, with SELinux enforcing (see [The service](02-03-service.md#linux)). There the log and the card gave the *not installed* reason first. After `sudo ./install-openh264.sh --accept-cisco-license` in that folder and `sudo systemctl restart emcc`, the credit was in the log and on the card, and the converter ran: the new file took the label of its folder, so the install after the service needs nothing more. *Not tried:* the question in a terminal (*Do you accept …? [y/N]*), `--file` and `--dest`, and a computer with no internet.

### What goes wrong

If ffmpeg is not there or does not work, only the conversion fails: the FMV panel says "Converter unavailable:" and the reason, for every reason in the table above, and nothing else stops. The log tells which reason it is. The ffmpeg in the release has no GPL parts, and its licence ships with it. An ffmpeg that you bring has the licence you chose when you got or built it. You may replace the release's `tools/ffmpeg/ffmpeg.exe` with your own build of it, or leave it and point `emc2.conversions.ffmpeg` at yours, as above; the release's `README.txt` names the build and says the same. The exact source of the release's ffmpeg is in the zip next to the release, the one with `-ffmpeg-source` in its name.

### Windows blocks ffmpeg

On a new Windows 11, **Smart App Control** is on by default, and it needs no policy from a domain. It does not let a program run that has no signature that Microsoft trusts, and the `ffmpeg.exe` in the release has none. Windows then says *An Application Control policy has blocked this file*. The files of the zip show no *Unblock* box to tick, because the cause is not that they came from the internet.

emcc names the cause. The log has **one warning**, and the same text is shown where people look: in the status of the FMV plugin, in the row of FMV in the [Monitor](../src/06-00-monitor.md), in the panel of the UAV simulation, and at the top of the FMV page in Settings:

*No encoder installed (Windows blocked tools\ffmpeg\ffmpeg.exe (Smart App Control or another application control policy); see the readme)*

The text at the top of the FMV page is the plugin's state, as the Monitor shows it. Every plugin's page in Settings shows its state in that way: see [Settings](../src/05-00-settings.md).

**What still works.** Everything in emcc but two things: the **video of a simulated camera** and the **conversion of received MPEG-2 video**. They need ffmpeg.

**What you can do.** There are two ways, and the release's `readme.md` says the same under *When it does not start*:

1. **Turn Smart App Control off.** Open Windows Security, then *App & browser control*, then *Smart App Control settings*. Windows cannot turn it on again without a reset of the computer, so it is a decision for the owner of the computer.
2. **Use an ffmpeg that the computer allows.** Set `emc2.conversions.ffmpeg` in `settings/emcc.properties` to the path of an `ffmpeg.exe` that is signed, or is allowed by your policy, and restart the server. It must have an H.264 encoder (`h264_mf`, or `libx264` if it has no other), the `mpeg2video` decoder and the `mpegts` format, as the list above says.

The `ffmpeg.exe` of the release is not signed in this release.

### The settings for conversions

These are in `emcc.properties`. Restart the server after a change.

| Setting | Default | What it does |
|---|---|---|
| `emc2.conversions.max` | 2 | How many conversions run at once, 1 to 64. The others wait their turn, first come, first served across the plugins |
| `emc2.conversions.input-queue-bytes` | 2 097 152 | The most input that waits for a conversion's process, 64 KiB to 64 MiB |
| `emc2.conversions.max-pixels` | 8 294 400 | The largest picture, in pixels. 8 294 400 is 3840 × 2160. Allowed: 307 200 to 35 000 000 |
| `emc2.conversions.restart-seconds` | 10 | The least time, in seconds, between two starts of the converter for one plugin's stream. 1 to 600 |
| `emc2.conversions.openh264` | true | On Linux: whether Cisco's OpenH264 library may be used. `false` turns its use off: the release's converter does not run, and an ffmpeg of your own does not use `libopenh264`. Read once, at the start. See [On Linux: Cisco's OpenH264](#on-linux-cisco-s-openh264) |

A start of a conversion that comes inside the restart time **waits**, and the input that arrives meanwhile is dropped. Other streams are not held up. The conversion then starts when the time is over. The time limits how often a stream that keeps failing can start the converter again.

### Cisco's licence for OpenH264

Cisco's licence asks that its text is reproduced wherever licensing information is shown to the user. This is the text for the binary that `install-openh264.sh` downloads, as it ships in `THIRD-PARTY-NOTICES.txt` of the Linux release. emcc does not ship the binary.

```text
-------------------------------------------------------
About The Cisco-Provided Binary of OpenH264 Video Codec
-------------------------------------------------------

Cisco provides this program under the terms of the BSD license.

Additionally, this binary is licensed under Cisco’s AVC/H.264 Patent Portfolio License from MPEG LA, at no cost to you, provided that the requirements and conditions shown below in the AVC/H.264 Patent Portfolio sections are met.

As with all AVC/H.264 codecs, you may also obtain your own patent license from MPEG LA or from the individual patent owners, or proceed at your own risk.  Your rights from Cisco under the BSD license are not affected by this choice.

For more information on the OpenH264 binary licensing, please see the OpenH264 FAQ found at http://www.openh264.org/faq.html#binary

A corresponding source code to this binary program is available under the same BSD terms, which can be found at http://www.openh264.org

-----------
BSD License
-----------

Copyright © 2014 Cisco Systems, Inc.

All rights reserved.

Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS “AS IS” AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED.  IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

-----------------------------------------
AVC/H.264 Patent Portfolio License Notice
-----------------------------------------

The binary form of this Software is distributed by Cisco under the AVC/H.264 Patent Portfolio License from MPEG LA, and is subject to the following requirements, which may or may not be applicable to your use of this software:

THIS PRODUCT IS LICENSED UNDER THE AVC PATENT PORTFOLIO LICENSE FOR THE PERSONAL USE OF A CONSUMER OR OTHER USES IN WHICH IT DOES NOT RECEIVE REMUNERATION TO (i) ENCODE VIDEO IN COMPLIANCE WITH THE AVC STANDARD (“AVC VIDEO”) AND/OR (ii) DECODE AVC VIDEO THAT WAS ENCODED BY A CONSUMER ENGAGED IN A PERSONAL ACTIVITY AND/OR WAS OBTAINED FROM A VIDEO PROVIDER LICENSED TO PROVIDE AVC VIDEO.  NO LICENSE IS GRANTED OR SHALL BE IMPLIED FOR ANY OTHER USE.  ADDITIONAL INFORMATION MAY BE OBTAINED FROM MPEG LA, L.L.C. SEE HTTP://WWW.MPEGLA.COM

Accordingly, please be advised that content providers and broadcasters using AVC/H.264 in their service may be required to obtain a separate use license from MPEG LA, referred to as "(b) sublicenses" in the SUMMARY OF AVC/H.264 LICENSE TERMS from MPEG LA found at http://www.openh264.org/mpegla

---------------------------------------------
AVC/H.264 Patent Portfolio License Conditions
---------------------------------------------

In addition, the Cisco-provided binary of this Software is licensed under Cisco's license from MPEG LA only if the following conditions are met:

1. The Cisco-provided binary is separately downloaded to an end user’s device, and not integrated into or combined with third party software prior to being downloaded to the end user’s device;

2. The end user must have the ability to control (e.g., to enable, disable, or re-enable) the use of the Cisco-provided binary;

3. Third party software, in the location where end users can control the use of the Cisco-provided binary, must display the following text:

       "OpenH264 Video Codec provided by Cisco Systems, Inc."

4.  Any third-party software that makes use of the Cisco-provided binary must reproduce all of the above text, as well as this last condition, in the EULA and/or in another location where licensing information is to be presented to the end user.



                          v1.0
```
