# The Windows service

With `start.bat`, emcc runs in a command window, and stops when you close it. As a **Windows service** it starts when the computer starts, runs with no one logged in, starts again after a failure, and stops in order when Windows shuts down.

## What the service is

- It is named `emcc`.
- The release has two scripts in its top folder, `service-install.bat` and `service-uninstall.bat`. Run them as administrator.
- It starts automatically, a little after Windows has started (a delayed start).
- It runs the **same Java and the same settings** as `start.bat` without arguments. Its working directory is the emcc folder, so `%emcc%/` in the settings means the same folder. The service has no command line and no `-standalone`: `settings/emcc.properties` must name the login. See [Starting the server](02-02-starting.md).
- **No secret is in its definition.** It reads its secrets from `settings/credentials/`. See [The credentials folder](03-02-credentials.md).
- It uses **procrun**, version 1.6.1, a program of Apache Commons Daemon (Apache License 2.0), which the release carries as `service/prunsrv.exe`, and its licence notice names. procrun runs the Java **inside its own process** (its `jvm` mode), so there is no second process. It starts and stops the server through a small class in `emcc-service.jar`, which lies next to `emc2-app.jar`. The class starts the same server as `start.bat` does.
- **`service-install.bat` is the definition of the service.** It is a readable file with a comment on every step. To change the service, for example to use another Java, remove it with `service-uninstall.bat` and install it again.
- `start.bat` stays: you can still run emcc in a window, but not at the same time as the service, because both use the same port.
- **A new release has its own service.** The upgrade tool moves the service to the new folder when you run it as administrator: see [Upgrading to a new release](02-09-upgrading.md).

## Installing it

1. Stop emcc if it runs in a window.
2. Make sure that `settings/emcc.properties` names the login: `emc2.login.oidc.issuer-uri`, or `emc2.login.mode=none` for no login on this computer only. With an identity system, the client secret must be in `settings/credentials/login.properties`. The install script stops and says so if one of them is missing, because the service cannot read your environment variables.
3. If you want a Java of your own, set `EMCC_JAVA_HOME` in the command window before the next step. See [Java and ffmpeg](02-04-java-ffmpeg.md).
4. Open a command window **as administrator**, in the emcc folder.
5. Run `service-install.bat`. It takes no arguments: the port and HTTPS are in the settings.
6. The script starts the service. It says *The service emcc is installed and starting*. When the server is ready, `logs/emcc.log` has the line `emcc ready at <address>`: open that address in a browser.

The script checks first that you are administrator, that the release is unpacked, and that no service `emcc` exists. If one of the later steps fails, it removes the service again and says that it was not installed.

To remove the service, run `service-uninstall.bat` as administrator. It stops the service, waits for the orderly shutdown (at most 60 seconds), takes back the account's rights to the folder and removes the service. The `settings`, `data` and `logs` folders stay, and `settings/credentials` stays readable by administrators only.

The whole procedure was tried on a Windows 11: install, start, the ready line, stop, restart and remove. The line `emcc ready at` came about ten seconds after the script had ended, and the process ran as `NT SERVICE\emcc`.

## The account

By default the service runs as a **virtual service account**, `NT SERVICE\emcc`. It has no password, and no rights beyond what it needs. The install script gives it:

- read access to the emcc folder;
- change access to `data/` and `logs/`;
- change access to `settings/credentials/`, which the script limits to this account, the administrators and SYSTEM. The account **writes** there when an administrator imports a certificate in Settings (see [Certificates in Settings](05-03-settings-certificates.md)); it never needs to write there otherwise.

You may choose another account, for example a domain account that your organisation uses for services. The install script does not take an account: it installs the service with the virtual account. Change the account afterwards in the **Services** console, and give the new account the same access with `icacls`, as the install script does. The command for `settings/credentials` is in [emcc.properties](03-01-emcc-properties.md).

## Stopping and restarting

A stop of the service is the **orderly shutdown**, as Ctrl+C is in a window. procrun asks `emcc-service.jar` to stop, and the Java then ends with exit code 0 through its normal shutdown: the web server finishes the requests it is working on, and then ECore closes the plugins and the sessions, and the object store and the persistence manager write everything. In a test the stop took less than a second, and the log ended with the line `ECore stopped`: when that line is the last one, the stop was orderly. The service waits for that for up to **60 seconds**, and only then ends the process. The 60 seconds are `--StopTimeout=60` in `service-install.bat`: change it there, and install the service again.

If the process ends by itself, for example because it was killed or the Java runtime failed, Windows **starts the service again**: after 10 seconds, after 30 seconds, and then after 60 seconds each time. The count starts again after a day without a failure. A server that **cannot start**, for example because its port is taken or the identity system cannot be reached, ends the Java with exit code 1, so the same rule applies: the service starts again and fails again until you correct the cause.

| To | Do |
|---|---|
| Stop | `net stop emcc`, or `sc stop emcc` |
| Start | `net start emcc`, or `sc start emcc` |
| See its state | `sc query emcc` |
| Restart after you changed a file in `settings/` | `net stop emcc`, then `net start emcc` |

## The log

emcc's log is `logs/emcc.log` as before. procrun has a log of its own, also in `logs/`: `procrun.<date>.log`, with the date in its name. When the service does not start, read procrun's log first: it says whether Java was found and started. Then read `logs/emcc.log`.

## HTTPS and the service

The account must be able to read `settings/credentials/https.properties` and the certificate files. The install script limits the folder to the account, so a file that you put there later has the folder's permissions. If the service does not start after you turned HTTPS on, look in the log for a message about the certificate, and check the account's access. See [HTTPS](05-01-https.md).

## Linux

On Linux emcc runs as a **systemd service** with the same name, `emcc`. The Linux release has two scripts in its `service/` folder, `service-install.sh` and `service-uninstall.sh`. Run them as root, with `sudo`, from any folder.

- **Where to unpack.** The service's account must be able to read the whole emcc folder, so unpack the zip where others may read, for example `/opt/emcc`, not in a home folder that only you can open. The path must have no space. Do the settings below first: they are read at every start.
- **The login.** The script stops with a message unless `settings/emcc.properties` sets one: `emc2.login.oidc.issuer-uri` (with `emc2.login.oidc.client-secret` in `settings/credentials/login.properties`: the service does not see environment variables), or `emc2.login.mode=none` for no login, on this computer only. See [How login works](04-01-how-login-works.md) and [Running without login](04-06-no-login.md).
- **Install:** `sudo service/service-install.sh`. It makes the system account `emcc` if there is none (no home, no login shell), lets it change only `data/`, `logs/` and `settings/credentials/`, labels the folder for SELinux when SELinux is on, writes `/etc/systemd/system/emcc.service`, and enables and starts it. `settings/emcc.properties` stays root's. A port below 1024 gets `CAP_NET_BIND_SERVICE`, and nothing more.
- **What the service does.** It runs the same Java and the same settings as `./start.sh` (the `runtime` folder, or the `EMCC_JAVA_HOME` that the install script sees). It starts at boot, starts again 10 seconds after a failure, and stops in order on `systemctl stop emcc` (SIGTERM, as Ctrl+C is), and is killed only after 60 seconds. The unit is closed in many ways (`ProtectSystem=strict`, no new privileges, a private `/tmp`); read it in `/etc/systemd/system/emcc.service`.
- **Where to look.** `logs/emcc.log` as always. The journal, `journalctl -u emcc`, holds the same log, with systemd's own start and stop lines and any failure from before `logs/emcc.log` is open (journald keeps its own size limits). Start, stop and look with `sudo systemctl start|stop|restart|status emcc`.
- **To change the service** (another folder, another Java), remove it and install it again. **Remove:** `sudo service/service-uninstall.sh`. It stops the service in order and removes the unit. `data/`, `logs/` and `settings/` stay, and so does the account `emcc`, which owns `data/`, `logs/` and `settings/credentials/`. To start emcc in a terminal again, take them back first: `sudo chown -R $USER data logs settings/credentials`.
- **Cisco's library.** The converter needs it on Linux: see [Java and ffmpeg](02-04-java-ffmpeg.md#on-linux-cisco-s-openh264). It can be installed after the service. Run `install-openh264.sh` as root in the service's folder, then `sudo systemctl restart emcc`.

The install script's answers when something is wrong:

| The script says | What to do |
|---|---|
| *Run this as root* | Run it with `sudo` |
| *The service emcc is installed already* | Remove it first with `service/service-uninstall.sh` |
| *The folder's path has a space* | Move the folder, for example to `/opt/emcc` |
| *settings/emcc.properties sets no login* or *No client secret* | Set the login and its secret as above, then install again |
| *The account emcc cannot read …* | A folder above emcc's folder is closed to others. Unpack where others may read |
| *Installed, but it did not start* | `journalctl -u emcc` and `logs/emcc.log` say why. The usual causes are those of the Windows service below: a port that is taken, an unreadable file in `settings/credentials/`, an identity system that cannot be reached |

*Tried on Rocky Linux 10.3 (SELinux enforcing), with the Linux release of a development build of M12 unpacked in `/opt/emcc`, `emc2.login.mode=none` and a port above 1024:* `sudo service/service-install.sh` labelled the folder, installed the unit and started it; `systemctl is-active emcc` said `active`, and the log said `emcc ready at` about ten seconds later. `sudo systemctl restart emcc` brought it back. `sudo service/service-uninstall.sh` stopped it and removed the unit, and the three folders stayed owned by `emcc`. The folder was renamed and the service installed again from the new place, and it ran. Cisco's library installed after the service worked as written above. *Not tried:* the creation of the account (`emcc` was on the host already), a port below 1024, the start at boot, the restart after a failure, a login with Keycloak, HTTPS, and `EMCC_JAVA_HOME`.

## When something is wrong

| What you see | What to do |
|---|---|
| The install script says *Run this as administrator* | Open the command window **as administrator**: right-click the script and choose Run as administrator |
| The install script says that `settings\emcc.properties` sets no login, or that there is no client secret | Set the login in the settings and the secret in `settings/credentials/login.properties`, and install again. The service does not see environment variables |
| The install script says that the service is installed already | Remove it first with `service-uninstall.bat` |
| The install script says *There is no ... jvm.dll* | `EMCC_JAVA_HOME` must name a Java 25 or later, or be unset, to use the `runtime` folder |
| The service starts and stops at once, and starts again after 10 and 30 seconds | Read procrun's log and `logs/emcc.log`. The usual causes are a port that is taken, an unreadable file in `settings/credentials/`, and an identity system that cannot be reached when the server starts |
| The server does not reach the identity system when the computer starts | The service starts delayed, and after the network software of Windows, but it cannot know when your identity system is up. The restart after 10 and 30 seconds may be enough, or start it again, or make the identity system start first. In a test with no login the service was running about two minutes after the computer had started, before anyone logged in to Windows |
| The service does not stop within the minute | Something holds the shutdown. The service then ends the process. Look at the end of `emcc.log` |
| The settings that you made in a command window are not used by the service | The service reads the same files, but its environment variables are its own, and `EMCC_JAVA_HOME` counts only when you install it. Use the files |
