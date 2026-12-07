# Login and rights

This part is about who may use emcc, and what each user may do. emcc does not keep users or passwords of its own. It lets an **identity system** log the users in, and it reads from the login which **groups** each user is in. You tell emcc which group gives which **right**. A right is one thing a user may do, for example to change objects on the map or to open Settings. The server checks the rights of every change and every read of the settings; the browser only hides what a user may not do, so a button that is missing or switched off means that the user lacks the right, and the server would refuse it anyway.

The identity system is Keycloak, an open-source identity and access management system, or another system that speaks OpenID Connect. emcc has been tested with Keycloak 26.8.0 only.

The parts of this book that you need, in the order of the work:

1. [How the login works](04-01-how-login-works.md): what happens when a user logs in, what emcc reads from the login, and when a login ends.
2. [Keycloak, step by step](04-02-keycloak.md): the realm, the client, the groups, the mapper and the users to make, and the demo realm of the project.
3. [How groups give rights](04-03-groups.md): the settings that map groups to rights, and examples of groups for different organisations.
4. [The rights](04-04-rights.md): every right of every part of emcc, in a table made from the plugins' own manifests.
5. [Another OpenID Connect system](04-05-other-providers.md): what such a system must give emcc. Not tested.
6. [The no-login mode](04-06-no-login.md): what it is for, and why not to use it for real.
7. [When the login does not work](04-07-problems.md).

## What an administrator decides

| You decide | Where |
|---|---|
| Which identity system, and which client in it | `emc2.login.oidc.issuer-uri` and `emc2.login.oidc.client-id` in `settings/emcc.properties` |
| The client's secret | `settings/credentials/login.properties`, never in `emcc.properties` |
| Which claim of the login holds the groups | `emc2.login.oidc.roles-claim` |
| Which group gives which right | `emc2.login.oidc.permissions[<right>]=<group>,<group>` |
| Who is in which group | In the identity system, not in emcc |

Everyone who has logged in may see the map. Every other right is given by a group, or to every logged-in user with `*`.
