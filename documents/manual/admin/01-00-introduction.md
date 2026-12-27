# Introduction

This book is for the person who installs emcc on an organisation's own computers, sets it up and keeps it running. It is not for the people who use emcc on the map: that is the [User Manual](../src/01-00-product.md). The two books do not repeat each other. The User Manual says what each screen does and how to work with it; this book says how to install emcc, how to let people log in, which rights they need, how to secure the connections, how to read the Monitor and what every settings file holds.

emcc is a web-based command and control system. A server, which you run, keeps one live picture of the map that all users share. The users reach it with a browser. The server is made of a core, ECore, and of **plugins**: each plugin is a part of emcc that does one job, for example showing a map, exchanging objects with a TAK Server, or receiving radar reports. A plugin may have a part on the server and a part in the browser. See [Plugins](../src/01-01-plugins.md) in the User Manual for what the plugins that come with emcc do, and [Plugins from others](02-06-plugins.md) for how to add one.

## What is in this book

| Part | What it is about |
|---|---|
| [What's new](00-00-whats-new.md) | What the newest release adds for an administrator: the Linux release, Cisco's OpenH264, the upgrade, thinning, and the settings and limits of the new features |
| [Installation](02-00-installation.md) | The folders of a release, how to start the server and what each `.bat` file does, the Windows service, Java and ffmpeg, the threads of the plugins, plugins from others, keeping the picture in PostgreSQL instead of files, your own 3D models, heights from a WMS server, and upgrading to a new release |
| [Settings files](03-00-settings-files.md) | Every file that an administrator edits by hand: where it is and what it holds |
| [Login and rights](04-00-login-rights.md) | How users log in through Keycloak (OpenID Connect), how groups give rights, step by step in Keycloak, every right of every part of emcc, and what another OpenID Connect system must give emcc |
| [Certificates](05-00-certificates.md) | TLS for the HTTPS server, and the client certificates for connecting to a TAK Server |
| [The Monitor](../src/06-00-monitor.md) | The Monitor workspace in detail, with examples of the errors that can show there, and the OpenTelemetry export |
| [Supported standards](07-00-standards.md) | Every standard that emcc reads or writes: its name and version, and what is and is not implemented |
| [Deviations](08-00-deviations.md) | The places where emcc knowingly does something other than a standard says, one entry for each |

## What this book assumes

- **Windows or Linux on the server.** There is a release for Windows x64 and one for Linux x64, tried on Rocky Linux 10.3 (compatible with RHEL 10). The book says where the two differ: the start script, the service, and H.264 video, which needs Cisco's OpenH264 on Linux. See [What's new](00-00-whats-new.md).
- **Administrator rights** on that computer, for certificates, folder permissions and the service.
- **A new release.** To upgrade an installed release to the next one, you unpack the new release beside the old one and run its upgrade tool: see [Upgrading to a new release](02-09-upgrading.md). What you have set in Settings can also be saved to a file and applied again: see [Export and import](../src/05-25-export-import.md). After an upgrade the users need **only to reload the page** in the ordinary way: the server tells the browser when a file has changed, so no forced reload (Ctrl+F5) and no clearing of the browser's cache is needed.
- **The users** need only a browser and the address of the server.
- **Your own infrastructure.** emcc runs on what you already have: your own Java if you prefer, your own ffmpeg, Keycloak or another OpenID Connect identity system, and the TAK Server you run. See [Java and ffmpeg](02-04-java-ffmpeg.md) and [Login and rights](04-00-login-rights.md).

## The order of the work

A first installation goes in this order. Each step can be tested before the next one.

1. **Unpack the release** in a folder of its own, with a short path, for example a folder directly under the root of a drive. Start it with `start.bat -standalone` and open the address in the line `emcc ready at ...` that it prints. This is the no-login mode on this computer only. If it works, the installation is sound. See [Starting the server](02-02-starting.md).
2. **Look through `settings/emcc.properties`.** Set the address the server listens on and the names that users will use for it. See [emcc.properties](03-01-emcc-properties.md).
3. **Serve over HTTPS.** Make or get a certificate, and put it in `settings/credentials/`. See [HTTPS](05-01-https.md).
4. **Let your identity system log users in.** Make the client, map its groups to rights, and keep the client secret in the credentials folder. See [Keycloak, step by step](04-02-keycloak.md) and [The rights](04-04-rights.md).
5. **Connect to the systems you exchange objects with.** For a TAK Server over TLS, set up a TLS credential. See [TLS credentials and TAK Server](05-02-tls-credentials.md).
6. **Install the service**, so that emcc starts with the computer. See [The Windows service](02-03-service.md).
7. **Add the plugins** you need, and map their rights to groups. See [Plugins from others](02-06-plugins.md).
8. **Open the Monitor** and look at what it says about the certificates (Settings › Certificates shows each one whole: [Certificates in Settings](05-03-settings-certificates.md)) and the plugins, and **read the log** for warnings about the credentials files. See [Reading the Monitor](06-01-reading.md).

## Before you let users in

- The server is reached over HTTPS, and plain HTTP is off.
- Login is on, and the no-login mode is not. In the no-login mode everyone who reaches the server has every right.
- The files in `settings/credentials/` can be read only by the account that runs emcc and by administrators. The log shows no warning about them at the start.
- Only the people who administer emcc are in the group that has the right **Settings: administer**.
- Every plugin in `plugins/` is one you chose to run. A plugin is trusted code. See [Plugins from others](02-06-plugins.md).
- You have tried a stop and a start of the service, and a restart of the computer.

## Which release is running

When you report a problem, or before you replace a release with a newer one, you need to know which release runs. There are two ways to read it.

- **The help menu.** Click the `?` button at the right end of the top bar. The line at the bottom of the menu names the release, for example `emcc M12 · 2026-12-26 · bd8371491`: the name, the build day and the build number. See [The user interface](../src/02-00-ui-overview.md). Every user has it.
- **The address `/api/health`.** Open `/api/health` on the server's address in a browser, or ask for it with any tool that fetches a web page. It needs no login, so it works also when the login is down or you do not have an account. The answer is one line of JSON. For a release it looks like this, here laid out over several lines:

```
{
  "status": "UP",
  "ecore": "RUNNING",
  "version": {
    "name": "M12",
    "date": "2026-12-26",
    "commit": "bd8371491",
    "dirty": false,
    "sdk": "1.14.0"
  },
  "manual": true,
  "adminManual": true,
  "licences": true
}
```

| Field | What it says |
|---|---|
| `status` | `UP` when the server runs, `DOWN` when it does not |
| `ecore` | The state of the core of the server. `RUNNING` is the normal state |
| `version.name` | The name of the release, as it is in the release's zip file |
| `version.date` | The day the release was built |
| `version.commit` | The build number: the short form of the project's commit that the release was built from. It tells exactly which source it is |
| `version.dirty` | `true` when the release was built from source files that were changed after they were saved in the project's history. A release you were given is `false` |
| `version.sdk` | The version of the plugin SDK that this release implements. A plugin made for another SDK version is refused. See [Plugins from others](02-06-plugins.md) |
| `manual` | `true` when the release has the User Manual in `manual/`, and the help menu can open it |
| `adminManual` | `true` when the release has this book in `manual/admin/`, and the help menu can open it |
| `licences` | `true` when the release has its third-party notices, `THIRD-PARTY-NOTICES.txt`, and the help menu can open them at `/licences` |

The server reads `version.properties` once, when it starts. If you replace the files of a release, restart the server before you read the version, or you read the one that started. A server without the file, such as a developer's run, answers `"name": "dev"` and only the SDK version, and one that cannot read the file answers `"name": "unknown"` and says so in `logs/emcc.log`. In a report, give the name, the date and the build number, and the log, `logs/emcc.log`.
