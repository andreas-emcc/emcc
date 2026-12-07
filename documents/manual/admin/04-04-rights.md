# The rights

A **right** is one thing that a user may do in emcc. emcc has the rights of its core, ECore, and each plugin may declare rights of its own. A right is written as a name with dots: `objects.edit` is one of the core's, and `plugin.terrain.use` is the right to use the Terrain plugin. The name of a plugin's right always starts with `plugin.` and the plugin's id.

This table lists **every right** of the release. It is made when this book is built, from the places where the rights are defined: the core's rights from the plugin SDK, and the plugins' from each plugin's manifest, `plugin.json`. The text of each right is written by hand. The build fails when a right has no text, so a right that a new plugin adds cannot be left out of this table.

The last column shows which groups the release's `settings/emcc.properties` gives each right, for the groups of the demo realm. How to give a right to your own groups is in [How groups give rights](04-03-groups.md).

%%rights-table%%

## Reading the table

- **Everyone who has logged in may see the map**, whatever the groups. That is not one of the rights above.
- **The Settings and Monitor tabs** need **Settings: administer**, and so does every read of the settings and of the Monitor: a user without it who asks for them anyway is answered with 403. A plugin may also ask for this right for one of its own endpoints; in the table a plugin that does is named next to ECore (for example the WMS background maps, whose settings page reads from a map server).
- **A plugin's workspace**, such as Simulation, needs the plugin's own view right. The layers of such a workspace and their objects need the workspace's edit right instead of **Objects: edit** and **Layers: edit**, which belong to the View workspace.
- **A right of a plugin that is not installed** is not in the table. When you add a plugin from others ([Plugins from others](02-06-plugins.md)), its manifest says which rights it declares, and the table in that plugin's documentation says what they allow. Give them to groups with the same setting.
- **In the no-login mode** everyone has every right.

## The plugins and what they connect to

The rights say what a user may do. These two tables say what each plugin is, and what each may connect to. They are made from the manifests too.

%%plugins-table%%

**What each plugin may connect to.** A plugin reaches other computers only through its server part, only through the connections that its manifest declares, and only to the hosts that you name in its links in Settings. No host is taken from a browser's request or from received data. The firewall rules for the server follow from this table.

%%plugin-connections%%
