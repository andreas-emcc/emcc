# Export and import

**Export and import** saves what an administrator has set in emcc to a file, and applies such a file in the same emcc or in another. Use it to set up a second installation like the first one, for example a test installation and the one that people use, to keep a copy before a big change, or to put the settings back after a new release has been installed. The page is in Settings, under **General**, after Labeling, and it needs the permission to administer settings, as all of Settings does.

![Export and import in Settings](images/settings-export-import.png "Export and import in Settings, after an import: ten settings were applied and none skipped.")

## What the file holds

The file, `emcc-settings-<date>.json`, holds what an administrator has set in Settings, as it is stored:

- the settings of each plugin, with the plugin's version. A plugin that has stored settings but is not installed is in the file without a version;
- the default look (see [General](05-01-general.md));
- the default Display settings (see [Display](05-02-display.md));
- the behaviour of each data type (see [Data types](05-03-data-types.md));
- the premade security labels (see [Labeling](05-22-labeling.md)).

It also says the name and the build of the release that made it. **The file holds no secret.**

## What you move by hand

Four things are not in the file. Copy them yourself:

| Not in the file | What to do |
|---|---|
| **The layers** and the objects in them | They are data, not settings. A setting that picks a layer by its identity gets a warning when this installation has no layer with that identity (see below). Make the layers first, or choose them again |
| **The compute threads** of the plugins | They are the server's own limits. See [Compute threads](../admin/02-05-compute-threads.md) |
| **`settings/emcc.properties`** | The login, the port, the certificate and the other settings of the server. See [Settings files](../admin/03-00-settings-files.md) |
| **`settings/credentials/`** | The secrets, for example the TLS credentials of links. Copy the files, with the folder's permissions kept. See [Settings files](../admin/03-00-settings-files.md) and [TLS credentials](../admin/05-02-tls-credentials.md) |

## Export

Click **Export**. The browser saves the file under the name `emcc-settings-` and the date, with `.json`. Nothing changes in emcc.

## Import

1. Click **Import…** and choose the file. emcc asks *Import the settings in the file? The settings it holds replace this installation's; the ones that cannot be applied are skipped and listed.*
2. Click **Import**. emcc applies the file, and the page shows an **Import report**.

Import is refused while any page in Settings, or any panel of a plugin, has changes that are not saved: *Save or discard the unsaved changes first.*

Each setting of a plugin, the default look, the display defaults, each data type and the premade labels are applied **whole, or skipped whole**, and the same checks are made as when you save in the page. What is applied is stored together, and then each plugin that got a setting is given its complete settings once. The open pages show the new values at once, as after a save. A changed default look reaches the users who keep the default when they next load the page.

### The report

The report says *Applied: N settings. Skipped: M settings.* Each skipped setting has a line with its place, its name, the reason and a detail:

| Reason | What it means | Example of the detail |
|---|---|---|
| Not installed | The plugin of the setting is not installed here | *the plugin nosuch is not installed here* |
| Unknown | The installed version of the plugin has no such setting | *the installed version has no such setting* |
| Invalid | The value is not allowed by the plugin. The detail says why | The reason that the plugin's check gives |
| Refused | A premade label that the check of labels does not accept | The reason of the check |

Below the lines are the **warnings**. They do not stop a setting from being applied, but they say what to look at:

- a setting names a **TLS credential** that is not in `settings/credentials/` here: copy the credential;
- a setting picks a **layer** whose identity this installation does not have. The warning says whether a layer with the same name is here;
- a plugin has another **version** than the one that made the file, for example *plugin terrain: the file is from version 0.0.1, this installation has 0.1.0*.

The server's log has the report too, with the name of the administrator who imported.

### A file that is refused

The whole file is refused, and nothing is applied, when it is not JSON, when it does not say the format `emcc-settings/1` (or says a newer one), or when it is nested too deeply. emcc lists the problems. A file larger than 1 MiB is refused too.
