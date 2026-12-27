# The folders of a release

The release is a folder that you unpack. Unpack the whole zip, with Extract All, in a folder **of its own with a short path**, for example a folder directly under the root of a drive. Windows does not find a file whose path is longer than 260 characters, and some of emcc's files have long names: `start.bat` counts the path and refuses to start, and says so, if the folder is too deep. It must be at most 183 characters long.

These are the parts that matter to an administrator.

| Folder or file | What it holds |
|---|---|
| `start.bat` | Starts the server in a command window. See [Starting the server](02-02-starting.md) |
| `start_standalone.bat` | The same as `start.bat -standalone`, for a double-click in Explorer |
| `service-install.bat`, `service-uninstall.bat` | Install and remove the Windows service. See [The Windows service](02-03-service.md) |
| `readme.md`, `README.txt` | The release's own notes. `readme.md` is the short guide to the start command, the settings, the service and what to do when it does not start. `README.txt` says what the release is, what it contains and its licences |
| `LICENSE`, `THIRD-PARTY-NOTICES.txt` | emcc's licence, and the licences and copyright texts of everything the release includes. The server serves the notices at `/licences`, and the help menu opens them |
| `settings/emcc.properties` | The installation's settings, with a comment on every setting. See [emcc.properties](03-01-emcc-properties.md) |
| `settings/credentials/` | One file for each secret: the login's client secret, the HTTPS certificate's password, the TLS credentials. See [The credentials folder](03-02-credentials.md) |
| `settings/terrain/` | Height data for the Terrain plugin, which gives it to the terrain tools and to the simulated cameras. See [Every file](03-00-settings-files.md#every-file) |
| `settings/models/` | 3D models for the simulated cameras, one file for each model, and the rules from symbols to models. Read once at the start. See [3D models for the simulated camera](02-08-models.md) |
| `settings/imagery/` | Photographs for the simulated cameras: one subfolder for each set. See [Every file](03-00-settings-files.md#every-file) |
| `plugins/` | The installed plugins, one folder each. See [Plugins from others](02-06-plugins.md) |
| `data/` | What emcc keeps: the live map (`snapshot.json`, `journal.jsonl`; not there when the picture is kept in PostgreSQL, see [The picture in PostgreSQL](02-07-postgresql.md)), and the settings made in the Settings workspace (`ecore-config.json`). It is made at the first start. **Back it up** |
| `data/cache/` | The plugins' caches: one folder for each plugin that has one, made when the plugin first uses its cache. It holds only what a plugin can fetch again, so it is a cache and not a store: you may empty it **while emcc is stopped**, and a backup may leave it out. The limits then go back to 256 MiB until each plugin sets its own. See [More about a plugin](06-01-reading.md#more-about-a-plugin) |
| `logs/` | `emcc.log`, and procrun's log of the service, `procrun.<date>.log`. A new `emcc.log` is begun at 20 MB; older ones are kept 14 days, at most 280 MB. Made at the first start |
| `app/`, `web/` | The server and the web part of emcc: the release itself |
| `service/` | procrun (Apache Commons Daemon), which runs emcc as a service |
| `tools/ffmpeg/` | The converter that turns MPEG-2 video into H.264, and makes the video of a simulated camera. See [Java and ffmpeg](02-04-java-ffmpeg.md) |
| `runtime/` | The Java runtime that comes with the release. Its licences are in `runtime/legal/` |
| `manual/` | The manuals, as web pages: the User Manual in `manual/`, this book in `manual/admin/`. The server serves them at `/manual/` and `/manual/admin/`, and the help menu opens them. They also open from the folder, without the server, with `manual/index.html` |
| `version.properties` | Names the release: its name, the day it was built, its build number and the version of the plugin SDK. It is written when the release is built. Do not edit it |

**Back up `settings/` and `data/`.** The rest of the folder is the release, and you can unpack it again. The first start makes `data/` and `logs/` if they are not there. Deleting `data/` gives an empty map at the next start; the release's demo scenario returns when you unpack the zip again.

## The demo scenario

At the first start emcc holds a demo scenario of fictitious units, described in [Running emcc](../src/01-02-running.md) in the User Manual. Delete `data/` to remove it before you let users in.
