# Moving from application-local.properties

Earlier releases kept everything local in `application-local.properties`, secrets too. That file **still works**. The server logs a warning at every start that it is deprecated (*application-local.properties is deprecated (ADR-0060): move its settings to settings/emcc.properties and its secrets to settings/credentials/. The settings files win over it.* The number in the text names the project's design decision about the settings files; you need nothing from it), and a second warning that names the keys of the file that the new files also set, never their values (*application-local.properties: these keys are also in the settings files, whose values count: emc2.login.oidc.client-id*). It is read first, so **the new files win over it**: where `application-local.properties` and `emcc.properties` or a credentials file set the same key, the new file's value is used. The names of the settings did not change. An installation keeps working until you move its settings.

To move them:

1. Copy the settings that are not secrets into `emcc.properties`.
2. Move the client secret into `settings/credentials/login.properties`, the HTTPS certificate's password into `https.properties`, and each TLS credential into a `tls-<name>.properties` of its own. The old keys `emc2.listeners.credentials.<name>.*` are still read, with a warning; where the old and the new file name the same credential, the new file wins.
3. Move each access token (`emc2.http.credentials.<name>.token`) into `http-<name>.properties`.
4. Start the server, and read the log: it names the keys of `application-local.properties` that the new files also set. Remove `application-local.properties` when none is left.

The keys of each file are in its template: `emc2.login.oidc.client-secret` (login), `spring.ssl.bundle.jks.emcc.*` or `spring.ssl.bundle.pem.emcc.*` ([HTTPS](05-01-https.md)), `emc2.tls.<name>.*` ([TLS credentials](05-02-tls-credentials.md)) and `emc2.http.credentials.<name>.token` (a token). An old credential in `application-local.properties` with a trust store and no password for it stops the server, with `emc2.listeners.credentials.<name>.trust-store-password is missing`: move it to a `tls-<name>.properties`.
