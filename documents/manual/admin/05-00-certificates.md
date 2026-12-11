# Certificates

emcc uses certificates in two places, and they are separate things.

| Where | What for | Chapter |
|---|---|---|
| **The HTTPS server** | emcc proves to the users' browsers who it is, and the traffic between the browsers and the server is encrypted. The certificate belongs to the emcc server | [HTTPS](05-01-https.md) |
| **The connections that emcc opens** | emcc proves to another system, mostly a TAK Server, who it is, with a **client certificate**, and checks that the other system is the one it should be, with the certificate authority that signed its certificate | [TLS credentials and TAK Server](05-02-tls-credentials.md) |

emcc does not make certificates: your organisation, or the TAK Server's administrator, issues them. Every certificate is kept in `settings/credentials/`, with a small `.properties` file that names it and holds its password, and the folder is private to the account that runs emcc and to administrators ([The credentials folder](03-02-credentials.md)). A secret is never put in `emcc.properties`, on a command line or in a link's settings.

The Monitor shows every certificate that emcc uses, with its subject, its issuer and the date it expires, and marks one that expires within 30 days: see [Reading the Monitor](06-01-reading.md). **Settings › Certificates** shows each of them whole, with its properties and the links that use it: see [Certificates in Settings](05-03-settings-certificates.md).

## What a certificate must have

- A certificate for HTTPS must name, as a subject alternative name, the host name that the users type. A certificate for `emcc.example.org` does not serve `https://10.1.2.3/`.
- A certificate that emcc **trusts**, for a TAK Server, must name the host that the link connects to.
- A **client** certificate must be one that the other system accepts: for a TAK Server, one that its administrator issued for emcc, for a user name that the TAK Server knows.
- emcc uses TLS 1.2 and TLS 1.3.

## Renewing

The easiest way is **Replace…** in [Certificates in Settings](05-03-settings-certificates.md). A replaced **HTTPS** certificate applies at once to every new connection, and a replaced **TLS credential for a link** applies at once to every new connection of a link; a link that is connected keeps the old one until it connects again. The first HTTPS certificate applies at the next start.

If you replace the files by hand, a renewed **HTTPS** certificate is picked up without a restart: replace the files, and the server reads them again. A **TLS credential for a link** that you changed by hand is read when the server starts, so it needs a restart of the server.
