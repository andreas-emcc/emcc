# Users and permissions

What a user may do in emcc depends on the rights the user has. A **right**, also called a permission, is one thing a user may do: change objects, change layers, open Settings, run the simulation. The server checks the rights of every change a user makes. The browser only hides what you may not use, so a button that is missing or switched off means that you do not have the right, and the server would refuse it anyway.

## Without login

In the no-login mode everyone works as one local user, who has every right. A banner at the top of the page says so. See [Running emcc](01-02-running.md).

## With login

When emcc runs with a login, each user logs in, and the user's groups in the identity system give the rights. Everyone who logs in may see the map. An administrator makes the groups and says which group gives which right: that is in the [Administrators Manual](../admin/04-00-login-rights.md), which also has [the table of every right](../admin/04-04-rights.md) and what it allows.

## What you see without a right

The part of emcc that needs the right is hidden or read only:

- Without **Objects: edit**, placing and drawing are switched off, with the hint "You may not edit objects", and Symbol properties and Edit shape are read only.
- Without **Layers: edit**, creating, renaming, reordering, deleting and locking layers are switched off, with the hint "You may not change layers". You can still see the list, switch layers on and off for yourself and choose the active layer.
- Without **Settings: administer**, the Settings and Monitor tabs are not shown.
- Without the rights of a workspace or a panel, such as Simulation or Cameras, the tab or the panel is not shown, or is read only, or its buttons are switched off.

If you need something that you cannot do, ask your administrator for the right. A change in your groups counts from your next login.

## Classification

Every object and layer has a security label with a classification. For now the classification is a mark: it does not yet limit who sees what. See [Layers](05-04-layers.md).

## Logging in and out

The login and logout screens are not yet in this manual.
