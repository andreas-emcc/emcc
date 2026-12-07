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
