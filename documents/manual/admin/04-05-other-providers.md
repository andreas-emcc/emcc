# Another OpenID Connect system

**Not tested.** The project has tested the login with Keycloak 26.8.0 only. This chapter says what another OpenID Connect system must give emcc, from what the server asks of the system. It is not a promise that a system that gives all of it works, and the project has not tried any such system.

## What emcc asks of the system

- **Discovery.** The system publishes its configuration at `<issuer>/.well-known/openid-configuration`, and the `issuer` in that document is exactly the text that you give in `emc2.login.oidc.issuer-uri`. The server reads the document when it starts and does not start without it.
- **A confidential client** that emcc can register, with the redirect address `<server>/login/oauth2/code/emc2`, and the post-logout redirect address `<server>/`. The client authenticates at the token endpoint with its secret by HTTP Basic (`client_secret_basic`).
- **The authorization code flow with PKCE**, method `S256`.
- **ID tokens signed with RS256**, with keys published at the `jwks_uri`. An ID token that carries the usual claims for issuer, audience, nonce and times.
- **A claim with the user's groups or roles in the ID token**, as a list of strings (or one string with the names separated by commas or spaces). The name of the claim is set in `emc2.login.oidc.roles-claim`; a dotted name reaches into objects. If the system has no such claim, a mapping that puts one in is needed, as the mapper in [Keycloak, step by step](04-02-keycloak.md).
- **The claims `sub` and `preferred_username`.** `sub` identifies the user; `preferred_username`, or else `name`, is the name that is shown.
- **Refresh tokens**, so that the login can be renewed while the user works.
- **The user info endpoint**, which is asked at login.
- **RP-initiated logout**, an `end_session_endpoint` that accepts the post-logout address, so that a logout in emcc also ends the session at the system.
- **Back-channel logout**, with the session id in the logout token, to `<server>/logout/connect/back-channel/emc2`. Without it, a user who logs out elsewhere stays logged in in emcc until the session timeout, 30 minutes without a request, or until the system refuses to renew the login.

## What to set in emcc

The same as for Keycloak: the issuer, the client id, the claim, and which group gives which right ([How groups give rights](04-03-groups.md)), and the client's secret in `settings/credentials/login.properties`.

## What to do if it does not work

Read the log: it says what failed at the start or at a login. The problems that the project has seen are in [When the login does not work](04-07-problems.md). If the system gives the groups in another claim or format than the one that emcc reads, a mapper at the system is the way: emcc does not change what it reads.
