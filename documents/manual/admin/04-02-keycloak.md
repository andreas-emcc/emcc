# Keycloak, step by step

This chapter makes, in Keycloak, everything that emcc needs for the login: a realm, a client, the groups, a mapper that puts the groups into the login, and the users. It is written for **Keycloak 26.8.0**, the version that emcc has been tested with, and uses the names of its admin console. Other versions of Keycloak may name things a little differently; the settings are the same.

If you only want to try the login, the project's **demo realm** has all of this made: see "The demo realm" at the end of this chapter.

You need a running Keycloak that the emcc server can reach, and its admin console. Keycloak's own documentation says how to install and run it.

## 1. The realm

A realm is a separate set of users, groups and clients in Keycloak. Use one for emcc, or an existing realm that holds your organisation's users.

1. Log in to the admin console.
2. In the left menu, the current realm is shown as a title with the tag **Current realm**. In the master realm it has **Manage realms**; open it and click **Create realm**.
3. Give the **Realm name**, for example `emcc`, and click **Create**.

The realm's **issuer** is `<Keycloak's address>/realms/<the realm name>`, for example `https://keycloak.example.org/realms/emcc`. It is what you give emcc in `emc2.login.oidc.issuer-uri`. The server must be able to reach this address, and the users' browsers too. The address that the realm's discovery document names as its issuer must be the same text as the one in the setting: see [When the login does not work](04-07-problems.md).

## 2. The client

The client is emcc's registration in the realm.

1. In the realm, open **Clients** and click **Create client**.
2. **General settings:** Client type **OpenID Connect**. **Client ID** `emc2`. If you use another name, set `emc2.login.oidc.client-id` to it. Click **Next**.
3. **Capability config:**
   - **Client authentication: On.** emcc is a confidential client.
   - **Authorization:** Off.
   - **Authentication flow:** keep **Standard flow** on, and switch **Direct access grants** off. Implicit flow and service accounts stay off.
   - **Require PKCE: On**, and **PKCE Method: S256** (it is preselected). emcc always sends PKCE with `S256`.
   - The other switches of this step (Standard Token Exchange, JWT Authorization Grant, OAuth 2.0 Device Authorization Grant and OIDC CIBA Grant) stay Off.
   - Click **Next**.
4. **Login settings**, with the address that the users type for emcc, with `https://` when HTTPS is on (see [HTTPS](05-01-https.md)):
   - **Root URL:** `<server>`, for example `https://emcc.example.org:8080`;
   - **Valid redirect URIs:** `<server>/login/oauth2/code/emc2`;
   - **Valid post logout redirect URIs:** `<server>/`;
   - **Web origins:** leave empty.

   Click **Save**. If users reach emcc under more than one address, add each address's redirect URI and post-logout URI.
5. Open the client's **Settings** tab, scroll to **Logout settings**, and set:
   - **Front channel logout:** Off. It is On by default, and the two fields below show only when it is Off;
   - **Backchannel logout URL:** `<server>/logout/connect/back-channel/emc2`;
   - **Backchannel logout session required:** On.

   Save. The back-channel logout address is **one** address. It must be an address at which Keycloak can reach the emcc server, which is not always the address the users use: see `emc2.login.oidc.back-channel-logout-uri` in [emcc.properties](03-01-emcc-properties.md) for a server behind a proxy.
6. Open the **Credentials** tab. **Client Authenticator** is **Client Id and Secret**. Copy the **Client Secret**. It goes in `settings/credentials/login.properties` and nowhere else:

   ```
   emc2.login.oidc.client-secret=<the secret>
   ```

   You can also set the environment variable `EMC2_LOGIN_OIDC_CLIENT_SECRET`. Never put the secret on a command line or in `emcc.properties`.

## 3. The groups

The groups give the rights. Make one group for each set of users who may do the same things: see [How groups give rights](04-03-groups.md) for how to choose them.

1. In the realm, open **Groups** and click **Create group**.
2. In the dialog **Create a group**, give the **Name**, for example `editors`, and click **Create**.
3. Repeat for each group.

Use short names without spaces. The name is what you write in `emcc.properties`. The mapper below sends each group's own name, without its path, so keep the names unique: a group `editors` under two different parents would be taken for one.

## 4. The mapper that puts the groups into the login

Keycloak does not put the user's groups into the ID token by itself. A mapper on the client does.

1. Open the client, then its **Client scopes** tab, and click `emc2-dedicated`.
2. Click **Configure a new mapper** (or **Add mapper**, **By configuration**), and choose **Group Membership**.
3. Set:
   - **Name:** `groups`;
   - **Token Claim Name:** `groups`;
   - **Full group path: Off**, so that the claim has `editors` and not `/editors`;
   - **Add to ID token: On**. This one is the one emcc reads;
   - **Add to access token** and **Add to userinfo:** On, as you like. The mapper has three more switches (Add to access token response, Add to lightweight access token and Add to token introspection); emcc does not use them.
4. Click **Save**.

If you want to use the realm's **roles** instead of groups, add a mapper that puts the roles into the ID token, and set `emc2.login.oidc.roles-claim` to the claim it makes, for example `realm_access.roles` (a dotted name reaches into an object). The project has tried the groups only. See [How groups give rights](04-03-groups.md).

## 5. The users

1. Open **Users** and click **Add user**. A realm with no users shows **Create new user** instead.
2. Give the **Username**, and, for emcc's own purposes, an email address and a name are optional. emcc shows the `preferred_username`. Click **Create**.
3. Open the **Credentials** tab and click **Set password**. In the dialog, give the **Password** and the **Password confirmation**, and switch **Temporary** off if the user should not be asked to change it at once.
4. Open the **Groups** tab and click **Join Group**. Choose the user's groups.

Users are better kept in your organisation's own directory, which Keycloak can read through **User federation**; that is Keycloak's own business and not described here.

## 6. emcc's side

In `settings/emcc.properties`:

```
emc2.login.mode=oidc
emc2.login.oidc.issuer-uri=https://keycloak.example.org/realms/emcc
emc2.login.oidc.client-id=emc2
emc2.login.oidc.roles-claim=groups
emc2.login.oidc.permissions[objects.edit]=editors,admins
emc2.login.oidc.permissions[layers.edit]=editors,admins
emc2.login.oidc.permissions[settings.admin]=admins
```

The login mode `oidc` is the default, so its line is not needed. The release's `emcc.properties` has the lines for `client-id`, `roles-claim` and the rights, with the groups of the demo realm: **replace the group names with your own**. The brackets in a right's name are needed, because the names contain dots.

Then restart the server and test it:

1. Start it with the settings. With `start.bat` without arguments it follows the settings; a start for a try can give the Keycloak and the realm on the command line instead: `start.bat 8080 https://keycloak.example.org emcc` (see [Starting the server](02-02-starting.md)).
2. The log says `Login with OpenID Connect at <the realm's address> as client emc2`.
3. Open the server's address in a browser. It goes to Keycloak's login page, and back to emcc.
4. Log in as a user in the group `admins`: the Settings and Monitor tabs are there. Log in as a user without a group: only the map is.

## The demo realm

The project has a **demo realm**, `emc2-demo`, in a portable Keycloak 26.8.0 for Windows. It is a **demo and test package**: it listens on this computer only (`http://localhost:8180`), every copy has the same logins, and it is never for anything real. Its readme lists the logins.

The realm has:

- the client `emc2`, made as above, for an emcc at `http://localhost:8080`; the package changes the client's addresses to another emcc address when you start it with that address;
- the groups `everyone` (a default group that every user is in; no right uses it), `drawers`, `editors`, `admins`, `sim-viewers`, `sim-editors` and `sim-runners`;
- the mapper `groups`, as in step 4;
- five users that show what each set of rights sees:

| User | Groups | Can |
|---|---|---|
| `viewer` | `everyone` | See the map and the objects, and watch FMV video. Changes nothing |
| `drawer` | `everyone`, `drawers` | Draw and edit objects |
| `editor` | `everyone`, `editors`, `sim-viewers` | Edit objects and layers. Sees the simulation |
| `operator` | `everyone`, `editors`, `sim-viewers`, `sim-editors`, `sim-runners` | As the editor, and edits and runs the simulation |
| `admin` | `everyone`, `admins`, `sim-viewers`, `sim-editors`, `sim-runners` | Everything, including Settings and the Monitor |

The release's `settings/emcc.properties` already maps these groups to rights, so with the demo realm you set only the issuer and the client secret: start emcc with `start.bat 8080 8180 emc2-demo`, with the client's secret, which the package's readme gives, in `settings/credentials/login.properties`.
