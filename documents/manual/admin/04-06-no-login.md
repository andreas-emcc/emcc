# The no-login mode

`emc2.login.mode=none`, or `start.bat -standalone`, means **no login**. Everyone who reaches the server works as one local user, called Local user, who has **every right**. A banner at the top of every page says so: "NO LOGIN: everyone who reaches this server works as Local user, with all permissions." The server writes a warning to the log at every start. There is no logout, and nothing in the groups or in the identity system counts.

## What it is for

- Trying emcc, and the first test of every installation ([Starting the server](02-02-starting.md)).
- Demonstrations, on one computer.
- Work on a computer that nobody else can reach, with data that needs no protection.

## Where the server listens

Without login the server listens on **this computer only** (`127.0.0.1`), so other computers cannot reach it. To let it listen on the network without login you must set **both** `server.address` to an address other than the loopback address, and `emc2.login.no-login.allow-network=true`. Without the second setting the server refuses to start with the first. Then everyone on the network has every right: use it only for a closed test network.

## Not for a product installation

Do not run a product installation without login. Everyone who reaches the server could change and delete every object and layer, change every setting, and read the Monitor. See [Before you let users in](01-00-introduction.md#before-you-let-users-in).

## From the no-login mode to login

Nothing in the data changes. Set the login in `settings/emcc.properties` ([Keycloak, step by step](04-02-keycloak.md)), start the server without `-standalone`, and log in. The objects and layers are the same ones. The server never falls back to no login by itself: a server that cannot read its login settings, or reach the identity system, does not start.
