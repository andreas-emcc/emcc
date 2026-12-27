# Settings files

An emcc installation is set up in two places. **The files in `settings/`** are what you edit by hand: the address the server listens on, the login, the log, the certificates. **The Settings workspace** is what emcc writes itself: the settings of the plugins and the defaults of the map. This part is about the files, and ends with a list of every file that emcc reads or writes, so that you know what to back up and what to leave alone.

| You want to | Do it in |
|---|---|
| Change the port, the address the server listens on, the names it answers to, the login, the log | `settings/emcc.properties` ([emcc.properties](03-01-emcc-properties.md)) |
| Keep a password, a secret or a key | A file in `settings/credentials/` ([The credentials folder](03-02-credentials.md)) |
| Add a link, choose a layer, set a colour, change a plugin's behaviour | The [Settings workspace](../src/05-00-settings.md) |

The Settings workspace keeps its values in `data/ecore-config.json`. Do not edit that file by hand: emcc rewrites it at each change. It holds only what has been set: for a setting that is not in it, a plugin and the browsers get the default that the plugin's description gives the field, and nothing is written to the file for it. What an administrator has set there can be saved to a file and applied in another installation: see [Export and import](../src/05-25-export-import.md). The help for a setting there is the short line under the field and the **i** next to it, which every setting and every group has.

## Every file

| File or folder | Who writes it | What it holds | Read |
|---|---|---|---|
| `settings/emcc.properties` | You | The server's settings, in groups, each with a comment: the port, the address, HTTPS, the login and which group gives which right, the folders, the log, the live picture's limits, the security labels, the plugins' limits, the video streams and conversions, the Monitor and OpenTelemetry. [emcc.properties](03-01-emcc-properties.md) | At every start |
| `settings/credentials/login.properties` | You | The client secret for the login. Delivered as a template with only comments. [The credentials folder](03-02-credentials.md) | At every start |
| `settings/credentials/postgresql.properties` | You | The password of the database user that holds the picture, when the picture is kept in PostgreSQL. Delivered as a template with only comments. [The picture in PostgreSQL](02-07-postgresql.md) | At every start |
| `settings/credentials/https.properties` | You, by copying `https-example.properties`, or emcc, when you import the certificate in Settings | The place and the password of the HTTPS certificate. [HTTPS](05-01-https.md) | At every start; a renewed certificate is picked up without a restart |
| `settings/credentials/tls-<name>.properties` | You, by copying `tls-example.properties`, or emcc, when you import the credential in Settings | One TLS credential for connections to other systems, for example a TAK Server: the certificate authority, and this end's certificate and key. [TLS credentials and TAK Server](05-02-tls-credentials.md) | At every start |
| `settings/credentials/http-<name>.properties` | You, by copying `http-example.properties` | The access token that a link sends to another system, for example to an NVG service | At every start |
| Key stores, trust stores, certificates and private keys in `settings/credentials/` | You, or emcc, when you import them in Settings | The files that the credentials files name: `.p12`, `.jks`, `.pem`, `.crt`, `.cer`, `.key` | When the credentials file that names them is read |
| `settings/labeling-definitions.json` (any name) | You | The premade security labels, the classification sets and the policies, for emcc to use instead of its own. The setting `emc2.labeling.definitions` names it. The release has no such file: you make it. [Labeling](../src/05-22-labeling.md) | At every start |
| `labeling-definitions.local.json` in the emcc folder | You | The same, found by that name when the setting is not set | At every start |
| `settings/terrain/` | You | Height data for the Terrain plugin, which gives it to the terrain tools and to the simulated cameras: DTED files (`.dt0`, `.dt1`, `.dt2`) and GeoTIFF files, in the folder or its subfolders. [Terrain](../src/05-20-terrain.md) | By the Terrain plugin, as Settings says |
| `settings/models/` | You | Your own 3D models for the simulated cameras: `<id>.glb` files (glTF binary), and `models.json`, the rules from symbols to models. The release has the folder empty, with a `readme.txt`. [3D models for the simulated camera](02-08-models.md) | At every start |
| `settings/imagery/<set>/` | You | One folder for each set of photographs for the simulated cameras, with an `imagery.json` and its tiles. [FMV output links, imagery and terrain](../src/05-24-fmv-output.md) | By the FMV plugin, as Settings says |
| `application-local.properties` in the emcc folder | You (earlier releases) | The old file for local settings, secrets too. **Deprecated**, but still read. [Moving from application-local.properties](03-03-moving-settings.md) | At every start, before the new files |
| `data/ecore-config.json` | emcc | Everything that is set in the Settings workspace: the plugins' settings, the default look, the display defaults, the behaviour of the data types, the premade labels. **Do not edit.** Back it up | Written at each change in Settings |
| `data/snapshot.json`, `data/journal.jsonl` | emcc | The live picture: the layers and objects, and the changes since the last snapshot. **Do not edit.** Back them up. With the picture in PostgreSQL they are not used: the database holds the picture ([The picture in PostgreSQL](02-07-postgresql.md)) | At every start; written while the server runs |
| `logs/emcc.log` | emcc | The server's log. A new file is begun at 20 MB; the older ones are kept 14 days, at most 280 MB | Written while the server runs |
| `logs/procrun.<date>.log` | procrun | The service's own log, where there is one | Written by the service |
| `version.properties` | The release build | The release's name, build day, build number and SDK version. Do not edit | At every start |
| `plugins/<id>/` | The release, or you for a plugin from others | The plugin: its manifest `plugin.json`, its server part and its web part. [Plugins from others](02-06-plugins.md) | At every start |
| `emcc-settings-<date>.json` | emcc, in a user's browser | A copy of the settings, made with Export in Settings. It holds no secret. [Export and import](../src/05-25-export-import.md) | When you import it |

What is **not** in any of these files, and therefore not in the export of settings either: the layers and the objects in them, the compute threads of the plugins (see [Compute threads](02-05-compute-threads.md)), and the login's and the certificates' secrets, which stay in `settings/credentials/`.

## What to back up

Back up `settings/` and `data/`. The rest of the folder is the release, and you can unpack it again. If the picture is kept in PostgreSQL, back up the database too: see [The picture in PostgreSQL](02-07-postgresql.md#what-to-back-up). `settings/credentials/` holds secrets: keep its copy as private as the original.
