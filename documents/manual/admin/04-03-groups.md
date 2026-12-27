# How groups give rights

emcc gives a right to a user when the user is in one of the groups that you have named for that right. The groups come from the login ([How the login works](04-01-how-login-works.md)); the naming is in `settings/emcc.properties`.

## The settings

```
emc2.login.oidc.roles-claim=groups
emc2.login.oidc.permissions[objects.edit]=drawers,editors,admins
emc2.login.oidc.permissions[layers.edit]=editors,admins
emc2.login.oidc.permissions[settings.admin]=admins
emc2.login.oidc.permissions[plugin.fmv.view]=*
```

- **`emc2.login.oidc.roles-claim`** names the claim of the ID token that holds the user's groups or roles, `groups` by default. It may be a dotted name that reaches into an object, such as `realm_access.roles`. The claim should be a list of strings; a single string is split at commas and spaces.
- **`emc2.login.oidc.permissions[<right>]=<group>,<group>`** gives the right to every user who is in at least one of the groups. The right's name goes in brackets, because it contains dots. Separate the groups with commas. The names of the rights are in [The rights](04-04-rights.md).
- **`*`** in the list gives the right to **every user who has logged in**, with or without groups. Other groups on the same line add nothing: `*,admins` is the same as `*`. The star counts only when login is on; in the [no-login mode](04-06-no-login.md) everyone has every right anyway.
- **A right that is not named** is given to nobody. Everyone who has logged in may see the map, whatever the groups: that is not a right that you give.
- The server **does not start** if the name of a right is not written like one, for example `permissions[editors]=...`: it says that the name is no right's name. A well-formed name that no part of emcc uses has no effect and no warning, so check the spelling against [the table of rights](04-04-rights.md).
- The release's file has the lines for the groups of the demo realm. Change the group names to those of your identity system, and **restart the server**. The settings are read at the start.

## What you see without a right

[The table of rights](04-04-rights.md) says for each right what a user without it sees. The principle is the same for all of them: what a user may not use is hidden or switched off, and the server refuses the request anyway. The Settings and Monitor tabs are shown only to users with **Settings: administer**.

## Choosing groups

Make a group for each set of people who do the same work, not for each right. A right then goes to the groups that need it. These examples are starting points: the group names are yours, and every line is a line of `settings/emcc.properties`.

### A small team

Three groups: `viewers`, who may only look; `mappers`, who also work on the map; `admins`, who also run emcc. Everyone who logs in may see the map and watch video, so `viewers` needs no line of its own.

```
emc2.login.oidc.permissions[objects.edit]=mappers,admins
emc2.login.oidc.permissions[layers.edit]=mappers,admins
emc2.login.oidc.permissions[settings.admin]=admins
emc2.login.oidc.permissions[plugin.terrain.use]=mappers,admins
emc2.login.oidc.permissions[plugin.fmv.view]=*
```

### An operations room with watch officers and a few specialists

`watch` keep the picture; `leads` also own the layers; `intel` use the terrain tools and the video, and may place objects, but may not change layers; `sysadmin` run emcc and nothing else on the map.

```
emc2.login.oidc.permissions[objects.edit]=watch,leads,intel
emc2.login.oidc.permissions[layers.edit]=leads
emc2.login.oidc.permissions[plugin.terrain.use]=leads,intel
emc2.login.oidc.permissions[plugin.fmv.view]=leads,intel
emc2.login.oidc.permissions[settings.admin]=sysadmin
```

Here `sysadmin` has the right to administer settings but not to place objects. That works: the rights are separate. A person who both administers and works on the map is in both groups.

### Exercises and training, with the simulation

The simulation has three rights for each of its two parts, the Simulation workspace and the Cameras: view, edit and run. Give them to groups that grow: those who may run the simulation may also edit it and see it.

```
emc2.login.oidc.permissions[plugin.simulator.view]=exercise-viewers,exercise-control,instructors
emc2.login.oidc.permissions[plugin.simulator.edit]=exercise-control,instructors
emc2.login.oidc.permissions[plugin.simulator.run]=instructors
emc2.login.oidc.permissions[plugin.uav-simulation.view]=exercise-viewers,exercise-control,instructors
emc2.login.oidc.permissions[plugin.uav-simulation.edit]=exercise-control,instructors
emc2.login.oidc.permissions[plugin.uav-simulation.run]=instructors
emc2.login.oidc.permissions[plugin.mavlink.view]=exercise-viewers,exercise-control,instructors
emc2.login.oidc.permissions[plugin.mavlink.control]=instructors
```

The Cameras panel is in the Simulation workspace, so a user needs **Simulation: view** as well as **Cameras: view**. A group in `plugin.uav-simulation.*` that is not also in `plugin.simulator.view` sees no Cameras panel.

The Vehicles panel of the MAVLink plugin has two rights of its own, **MAVLink: view** (see the links and their vehicles) and **MAVLink: control** (hand a vehicle over to a ground control station and take it back). It is in the Simulation workspace too, so a group needs **Simulation: view** as well. The release's `emcc.properties` gives them to the demo realm's groups: `plugin.mavlink.view=sim-viewers` and `plugin.mavlink.control=sim-runners`, which is what the lines above do for your own group names. Without **MAVLink: view** the server refuses the panel's requests with 403.

*Tried* with a login on a development build of M12, with the release's lines and the demo realm's users: `viewer` (in no group of those lines) was refused with 403, *this needs the permission plugin.mavlink.view*, for the list of vehicles and *plugin.mavlink.control* for a hand-over; `editor` (in `sim-viewers`) got the list (`{"links":[]}`, there were no links) and 403 for the hand-over; `operator` (in `sim-runners` too) passed the check for the hand-over, and the answer was 404 *No such vehicle*, since there was none. A drive of a real vehicle with these rights was not tried.

### Keep the video to some groups

The release gives **FMV: watch** to everyone who has logged in (`*`). To keep the video windows to some groups, name them instead of the star:

```
emc2.login.oidc.permissions[plugin.fmv.view]=operators,admins
```

### A few rules that keep it safe

- Keep the group that has **Settings: administer** small. Whoever has it can read and change every setting that is not a secret, and see the Monitor.
- Give **Layers: edit** to fewer people than **Objects: edit**. A layer's security label and its deletion are more serious than an object's.
- Do not use the star for a right that changes anything.
- Take away a right by taking the user out of the group at the identity system. It counts from the user's next login; to make it count at once, disable the user's session in the identity system.
