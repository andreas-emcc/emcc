# Running emcc

Users only need a browser and the address of the server. This chapter is for whoever wants to try emcc on a computer of their own. Setting emcc up as a product for others, with login, HTTPS, certificates and a Windows service, is the work of an administrator and is in the [Administrators Manual](../admin/01-00-introduction.md).

emcc comes as a folder (a zip file that you unpack) for Windows or for Linux. Everything it needs is in the folder, including a Java runtime: you install nothing. The users need a modern browser with WebGL, for the map. A graphics card is only needed in the user's computer, not on the server. Without one the map still works, with limits: see [The map](03-02-map.md).

## Trying emcc

1. Unpack the whole zip in a folder of its own with a short path, for example a folder directly under the root of a drive.
2. Open a command window in the folder and run `start.bat -standalone`.
3. Open the address in the line `emcc ready at ...` that it prints, in a browser.
4. Stop the server with Ctrl+C.

`-standalone` starts emcc without login, on this computer only: everyone who opens it works as one local user with every right, and a banner at the top of the page says so. A second browser window or tab on the same computer shares the same live map. Without a login you can try everything, but nobody else can reach it, and it is not for work that needs protection.

The first start makes the `data` folder, where emcc keeps the map, and the `logs` folder, where it writes its log, `logs/emcc.log`. Delete `data` to start with an empty map. Unpack the zip again to get the demo scenario back.

## The demo scenario

At the first start emcc holds a demo scenario: fictitious units around Stockholm, near Gotland, in the Arctic and in Antarctica, each group on its own layer. The Simulation workspace has one empty layer.

## Problem reports

When something goes wrong, send the file `logs/emcc.log` with your report, together with what you did and what you saw, and the release's name, date and build number, which the help menu shows (see [The user interface](02-00-ui-overview.md)).

## More

Everything else about running the server is in the [Administrators Manual](../admin/01-00-introduction.md): [starting the server](../admin/02-02-starting.md) and what each `.bat` file does, [when it does not start](../admin/02-02-starting.md#when-it-does-not-start), [the settings files](../admin/03-00-settings-files.md), [login](../admin/04-00-login-rights.md), [HTTPS and certificates](../admin/05-00-certificates.md) and [the Windows service](../admin/02-03-service.md). More on problems with using emcc is in [Known limits and troubleshooting](90-02-limits.md).
