# How the login works

emcc is a **confidential client** of the identity system. It logs users in with the OpenID Connect **authorization code flow with PKCE** (method `S256`), and it presents its client secret to the identity system with HTTP Basic authentication (`client_secret_basic`).

## What happens when a user logs in

1. The user opens the address of the server. Without a login the browser is sent to the identity system's login page. emcc never sees the user's password.
2. The user logs in. The identity system sends the browser back to `<the server>/login/oauth2/code/emc2` with a code.
3. The server exchanges the code for the tokens, with its client secret, and checks the ID token: its signature (RS256, with the identity system's published keys), its times, its issuer, its audience and its nonce.
4. From the ID token the server reads three things:
   - the user's **id**, the claim `sub`. It is stable and is never the display name;
   - the user's **name**, the claim `preferred_username`, or `name` when there is none. It is the name that the server writes in its log for what the user does, for example an import of settings;
   - the user's **groups**, or roles, from the claim that `emc2.login.oidc.roles-claim` names (`groups` by default).
5. The server works out the user's rights from the groups ([How groups give rights](04-03-groups.md)) and keeps them for the login session.

The tokens are kept in the server's session. They never reach the browser. The server asks for the scopes `openid` and `profile`; `openid` is always added. `emc2.login.oidc.scopes` changes the list.

**The rights are read once, when the user logs in.** A group that you give a user, or take away, at the identity system counts from the user's next login. To make a change count at once, ask the user to log out and in again.

## How long a login lasts

A login ends when:

- the user logs out. emcc also ends the user's session at the identity system (RP-initiated logout), so that the next visit asks for a password again. The post-logout address is `<the server>/`;
- the identity system sends a **back-channel logout** for the user's session to `<the server>/logout/connect/back-channel/emc2`. The user's live map connection is closed at once;
- the identity system **refuses to renew** the user's access token, for example because you disabled the user or ended the session in the identity system. The server renews the access token with the refresh token shortly before it expires, and asks again at the first request after it expired. Within one access-token lifetime of a change at the identity system, the user is out. The user's live map connection is closed (with the code 4401);
- the user does nothing for the session timeout, 30 minutes by default (`server.servlet.session.timeout`). An open page keeps the session alive.

**An outage of the identity system logs nobody out.** When the identity system cannot be reached or fails, the session goes on, and the server asks again later, not for every request. A user who is logged in keeps working; a user who is not, cannot log in until the identity system is back.

The server must reach the identity system **when it starts**: it reads the identity system's discovery document then. If it cannot, the server does not start, and the log says why. It never goes on without login by itself.

## What the log says about logins

Every login and logout is a line in `logs/emcc.log`, so that you can see who was in and when. There are four lines, all at level INFO, from the logger `dev.emcc.app.LoginLog`. They need no setting.

| Line | When |
|---|---|
| `Login: user 6ef2228d-0a9c-…, session b64b1caeb80f, from 0:0:0:0:0:0:0:1` | A user has logged in |
| `Logout: user 6ef2228d-0a9c-…, session b64b1caeb80f, from 0:0:0:0:0:0:0:1` | The user logs out. A second line, `Logout: user -, session -, from 127.0.0.1`, follows it: the identity system's call that ends its own session |
| `A login did not succeed: <why>; session …, from …` | The identity system answered the login with an error, or the answer was refused. The text *why* is the identity system's or the server's own |
| `Ending a login session: <why>; user …, session …, from …` | The server ends a session that it can no longer keep: *the identity system refused to renew the login (invalid_grant)*, *the login expired and cannot be renewed*, and two others about a session that has no tokens or has ended already |

- **The user is the user's id**, the claim `sub` of the login (a long number with hyphens in Keycloak), and **never the name** that the user types. To find who it is, look the id up at the identity system. A name appears in the server's log only where the server writes what a user does (an import of settings, for example).
- **The session is a short code, not the session's id.** It is the first 12 characters of a hash of the id, enough to match a login with its logout and with the other lines of the same session. The id itself is the cookie that carries the login, so it is never written in a log.
- **The address is the browser's** as the server sees it. Behind a reverse proxy it is the browser's address only when the proxy is a trusted one: see [A proxy that ends TLS](05-01-https.md#a-proxy-that-ends-tls). Otherwise it is the proxy's.
- **A login that did not succeed** is written when the identity system and the server disagree,, for example because the client secret is not the one of the client in that realm ([When the login does not work](04-07-problems.md)). A wrong password at the identity system's own page is the identity system's to log: emcc never sees it.
- Without a login (the no-login mode) there are no such lines.

*Tried* with a login on a development build of M12, against Keycloak: three users logged in and out through the form, and the log had the first two lines for each, as shown above (the id and the session are those of one of them). *Not tried:* a failed login, a session that the server ended, a login behind a proxy, and PostgreSQL or other providers.

## What the identity system must be able to do

This is what emcc uses of OpenID Connect. Keycloak does all of it. For another system, see [Another OpenID Connect system](04-05-other-providers.md).

| emcc uses | Detail |
|---|---|
| The discovery document | `<issuer-uri>/.well-known/openid-configuration`, read at the start |
| The authorization code flow | With PKCE, method `S256`. A confidential client with a client secret |
| Client authentication at the token endpoint | `client_secret_basic` |
| ID tokens signed with | RS256, with keys published at the `jwks_uri` |
| A claim with the user's groups or roles | A list of strings in the ID token. A single string is split at commas and spaces. A dotted name such as `realm_access.roles` reaches into objects |
| Refresh tokens | To keep the login while the user works |
| The user info endpoint | Asked at login, to complete the user's claims |
| RP-initiated logout | The `end_session_endpoint` of the discovery document, with the post-logout address `<the server>/` |
| Back-channel logout | Optional but wanted: without it a logout at the identity system, in another application, does not end the session in emcc before the session timeout |
