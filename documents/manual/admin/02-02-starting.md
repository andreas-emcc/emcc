# Starting the server

This chapter is about starting emcc in a command window. To start it with the computer, as a service, see [The Windows service](02-03-service.md).

## The .bat files

The release has four scripts, all in the folder that you unpacked. Run them from a command window opened in that folder, or, for the two that need no arguments, with a double-click.

| File | What it does |
|---|---|
| `start.bat` | Starts the server in the command window you opened it in. It first checks the folder, the Java and the settings and says what it found, then runs the server. Stop it with Ctrl+C: the server shuts down in order. Its arguments are in the table below |
| `start_standalone.bat` | The same as `start.bat -standalone`, so that a double-click in Explorer starts emcc without login on this computer. It takes an optional port: `start_standalone.bat 9090` |
| `service-install.bat` | Installs emcc as the Windows service `emcc`, with the Java, the settings and the account described in [The Windows service](02-03-service.md), and starts it. It needs administrator rights, refuses when there is no login in the settings, and removes what it did if a step fails |
| `service-uninstall.bat` | Stops and removes the service `emcc` and the permissions it gave to the service's account on the emcc folder. `data/`, `logs/` and `settings/` stay; `settings/credentials/` stays readable by administrators only. It needs administrator rights |

## start.bat

| Command | Login | Port |
|---|---|---|
| `start.bat -standalone` | none, this computer only | 8080 |
| `start.bat -standalone 9090` | none, this computer only | 9090 |
| `start.bat` | as `settings/emcc.properties` says | as the settings say (8080) |
| `start.bat 9090` | as the settings say | 9090 |
| `start.bat 8080 8180 emc2-demo` | Keycloak on this computer, port 8180, realm `emc2-demo` | 8080 |
| `start.bat 8080 https://kc.example:8443 emc2` | Keycloak at that address, realm `emc2` | 8080 |

The arguments are, in order: `-standalone` or nothing, the port (default 8080), then the Keycloak and the realm, which are given together or not at all. A Keycloak given as a number is a port on this computer; otherwise it is an address. What the command line sets wins over the settings files.

The script checks, in this order, and stops with a message at the first thing that is wrong:

1. that the port, if given, is a number;
2. that the folder is not too deep for Windows (at most 183 characters);
3. that the `app` folder and the Java are there. A message that there is no `app` or `runtime` folder means that the zip was started from inside the zip, which unpacks only the script: unpack the whole zip first, and start the script in the unpacked folder;
4. that `EMCC_JAVA_HOME`, if it is set, names a Java 25 or later (see [Java and ffmpeg](02-04-java-ffmpeg.md));
5. for a start with a Keycloak: that the client secret is in `settings/credentials/login.properties` or in the environment variable `EMC2_LOGIN_OIDC_CLIENT_SECRET`.

It prints which settings file it read, for example `Settings: "<the release folder>\settings\emcc.properties"`, so that you can see that the file you edited is the one that is used, and it warns about a file `settings\emcc.properties.txt`. It then prints `Starting emcc (stop with Ctrl+C)`, and the server prints `emcc ready at <address>` when it is ready: open that address in a browser.

The first start makes the `data` and `logs` folders if they are not there.

## Without login

With `-standalone` the server runs in the no-login mode: everyone who opens it works as one local user with every right. A banner at the top of the page says so: "NO LOGIN: everyone who reaches this server works as Local user, with all permissions." The server then listens on this computer only (127.0.0.1), so open `http://localhost:<port>/`. Other computers cannot reach it. Use this mode to try emcc, to demonstrate it, and for work that is not protected. It is the first test of every installation. See [The no-login mode](04-06-no-login.md).

## With login

Without `-standalone` the server follows the settings, and the settings must name an identity system: `start.bat` without arguments and without a login in `settings/emcc.properties` makes the server stop and say that the login is missing. See [Login and rights](04-00-login-rights.md) for what to set at the identity system and in emcc, and how the start chooses the login.

## Other settings that you will change early

The whole list is in [emcc.properties](03-01-emcc-properties.md). These are the ones that most installations change first:

| Setting | What it does |
|---|---|
| `server.address=0.0.0.0` | Listen on every network interface, so that other computers can reach the server |
| `emc2.allowed-hosts=<name>` | The name other computers use for this one. The server refuses requests for names it does not know |
| `emc2.login.no-login.allow-network=true` | Needed as well to listen on the network without login. Then everyone who reaches the server works as the local user, with every right: use it only on a network you trust |
| `emc2.login.oidc.client-id=<id>` | Another client name than `emc2` (with login) |
| `logging.level.plugin.<id>=DEBUG` | More detail in the log from one plugin, for example `logging.level.plugin.cot=DEBUG` |

With login and other computers, the Keycloak client must also allow `http://<name>:<port>/login/oauth2/code/emc2` (or `https://`), and users open `http://<name>:<port>/`.

## The log and problem reports

The server writes its log to `logs/emcc.log`. The log says what the server and the plugins do, and why a link does not connect or a request is refused. When something goes wrong, send the file `emcc.log` (and the `emcc.log` files of earlier days, if the problem is older) with your report, together with what you did and what you saw, and the release's name, date and build number ([Which release is running](01-00-introduction.md#which-release-is-running)). A log file is rolled at 20 MB, and the older files are kept for 14 days, in all at most 280 MB; the settings are in `emcc.properties`.

## When it does not start

| What you see | What to do |
|---|---|
| "The port must be a number" or a port that is taken | Start with another port, for example `start.bat -standalone 9090` |
| "This folder is too deep for Windows" | Unpack the zip into a short folder, for example `C:\emcc`, and start it there |
| "settings/emcc.properties sets no login" and the server stops | Set the login in the settings, give Keycloak on the command line, or start with `-standalone` |
| "Give the realm after the Keycloak" | The Keycloak and the realm come together |
| "No client secret" | Put the secret in `settings/credentials/login.properties`: see [Keycloak, step by step](04-02-keycloak.md) |
| The server stops at once with login | Keycloak is not running, or not at the address given, or the realm does not exist. The log says which |
| "Invalid parameter: redirect_uri" at Keycloak | The client does not allow the address you opened. See [Keycloak, step by step](04-02-keycloak.md) |
| "invalid_token_response" after you log in at Keycloak: an error page, and a 401 in the log | The client secret does not match the secret of the client in that realm. Copy the secret again from Keycloak (the client `emc2`, Credentials) into `settings/credentials/login.properties`, and start again |
| "There is no app folder (or runtime folder) next to this script" | The script was started from inside the zip. Unpack the whole zip, then start the script in the unpacked folder |
| "EMCC_JAVA_HOME is set, but there is no ..." | It must name a Java's home folder, the one with `bin` in it, 25 or later. Remove the variable to use the release's runtime |
| The file `emcc.properties` seems not to be read | Look at the line `Settings:` that the script prints. It must name the folder where the file is. A file called `emcc.properties.txt` is not read: rename it |
| A camera's video output says "No encoder installed (Windows blocked ...)" | Smart App Control blocks the unsigned `ffmpeg.exe`. See [Java and ffmpeg](02-04-java-ffmpeg.md#windows-blocks-ffmpeg) |

More on problems with using emcc is in [Known limits and troubleshooting](../src/90-02-limits.md) in the User Manual.
