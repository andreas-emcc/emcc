# When the login does not work

Look in `logs/emcc.log` first: the server says what it could not do. These are the problems that are known, with what to do.

## The server does not start

| What the log or the script says | What it means, and what to do |
|---|---|
| `Note: settings/emcc.properties sets no login ... the server will stop and say why`, then: `Login with OpenID Connect (emc2.login.mode=oidc, the default) is missing emc2.login.oidc.issuer-uri, emc2.login.oidc.client-secret: ...` | The settings name no identity system, or no client secret. Set `emc2.login.oidc.issuer-uri` in `settings/emcc.properties` and the secret in `settings/credentials/login.properties`. The message lists what is missing. For no login on this computer only, start with `-standalone` |
| `Login with OpenID Connect: cannot read the IAM's configuration from <the issuer> (I/O error ...). The server does not start without its IAM` | The server cannot reach the identity system, or the realm does not exist, or the address is wrong. Open `<the issuer>/.well-known/openid-configuration` in a browser on the server's computer. It must answer. Start the identity system first |
| `emc2.login.oidc.permissions: 'x' is no permission name (e.g. objects.edit or plugin.cot-in.streams); write it in brackets` | A line gives a right a name that is not written like one. Write `emc2.login.oidc.permissions[objects.edit]=...` |
| `Give the realm after the Keycloak`, or `No client secret` (the script) | `start.bat` with a Keycloak needs the realm, and the secret in `settings/credentials/login.properties` or in `EMC2_LOGIN_OIDC_CLIENT_SECRET` |

## The login page shows an error

| What you see | What it means, and what to do |
|---|---|
| Keycloak says "Invalid parameter: redirect_uri" | The client does not allow the address that you opened. Add `<that address>/login/oauth2/code/emc2` to the client's **Valid redirect URIs**, with `https://` when HTTPS is on, the right host name and the right port |
| After logging in, an error page and a 401 in the log: `invalid_token_response` | The client secret in `settings/credentials/login.properties` is not the secret of the client in that realm. Copy it again from the client's **Credentials** tab and restart the server |
| The login fails, or the server does not start, and the address in `emc2.login.oidc.issuer-uri` is not written exactly as the identity system names its issuer | Use the issuer's text exactly, as the identity system's configuration at `<issuer>/.well-known/openid-configuration` gives it: the same host name (`localhost` is not `127.0.0.1`) and no trailing slash |
| The browser, or a request, is answered with 403 Forbidden | The name that the user typed is not one that the server answers to. Add it to `emc2.allowed-hosts` |

## The user logs in, but has too few rights

| What you see | What it means, and what to do |
|---|---|
| The user sees the map but not the Settings tab, and is in the admin group | The groups are not in the login. Check the mapper at the client ([Keycloak, step by step](04-02-keycloak.md), step 4): its **Token Claim Name** must be what `emc2.login.oidc.roles-claim` names, and **Add to ID token** must be on. A client scope that is not given to the client has no effect |
| The groups are in the login, but have a slash in front, `/admins` | **Full group path** is on in the mapper. Switch it off, or write the groups with the slash in `emcc.properties` |
| The user was put in a group, and nothing changed | The rights are read **when the user logs in**. Ask the user to log out and in again |
| A right is given in `emcc.properties`, and nobody has it | The server was not restarted, or the right's name is spelled differently from the name in [The rights](04-04-rights.md): a well-formed name that nothing uses has no effect and no warning |
| The user is out of a group, and still has the right | The same: it ends at the next login, or when the identity system refuses to renew the login |

## The login ends too soon, or not at all

| What you see | What it means, and what to do |
|---|---|
| Users are logged out after a while without doing anything | The session timeout, 30 minutes by default, is `server.servlet.session.timeout`. An open page keeps the session alive |
| A user who has logged out in another application is still logged in in emcc | Back-channel logout does not arrive. Check the client's **Backchannel logout URL**, `<server>/logout/connect/back-channel/emc2`, that Keycloak can reach it, and, behind a proxy, `emc2.login.oidc.back-channel-logout-uri` |
| The identity system is down, and nobody is logged out | That is intended: an outage of the identity system ends no session. Users who are logged in keep working; no one can log in until it is back |
