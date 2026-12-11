# Certificates in Settings

**Settings › Certificates** shows every certificate that is installed on the server, with all its properties and what uses it, and it is where you **import** a certificate or **replace** one. It is the place to look when you ask *which certificate is this, when does it expire, and which link would stop working if it did?*, and the place to go when it is time to renew. You can still put the files in `settings/credentials/` yourself, as [HTTPS](05-01-https.md) and [TLS credentials and TAK Server](05-02-tls-credentials.md) say; both ways make the same files.

The page is in Settings, under **General**, after Export and import. It needs the permission **Settings: administer** (`settings.admin`) as all of Settings does, and the server checks it on every call, for the list and for the import. With no login (`emc2.login.mode=none`) everyone has it. The [Monitor](06-01-reading.md) shows the same certificates in short, with their expiry; this page has the whole certificate.

**Never a path or a password comes back.** The page shows what a certificate says about itself. It does not show where the file is, what the credential's file names, or any password, and neither does any answer that the browser gets from the server.

![The list of certificates](images/admin-settings-certificates.png "A server with HTTPS and three TLS credentials: one fine, one with an expired certificate and one whose key store cannot be read.")

## The list

Each row is one certificate **where it is installed**, so the same certificate authority appears once for each place that holds it.

| Column | What it says |
|---|---|
| **Certificate** | The certificate's common name. Click it to see all its properties. A row that has no certificate shows why instead, in red |
| **Installed for** | **HTTPS server**, or the name of the TLS credential (`tak-north` for `tls-tak-north.properties`) |
| **Place** | **Server certificate**: the HTTPS server's own. **CA in the server's chain (2 of 2)**: a certificate authority's certificate that the key store holds after it. **Client certificate**: the certificate that proves who emcc is to the other system. **CA in the client chain**: the same for a credential. **Trusted CA**: a certificate in the credential's trust store, one that emcc accepts from the other end |
| **Valid until** | The date |
| **State** | **valid**; **expires soon**, within 30 days; **expired**; or **not yet valid**, when the start date is still to come (seen on a credential whose key store held a certificate that starts in 2028). **cannot be read** is for a row without a certificate |

The list is in the order: the HTTPS server first, then the credentials by name. Choose a certificate again to close its details.

**When there is nothing to show**, the page says *No certificates: the server runs over plain HTTP and has no TLS credentials.*

### A credential that cannot be read

A credential whose files cannot be read has one row, with *Cannot be read* as its place, the state **cannot be read** and the reason in red, in the server's words, for example:

```
emc2.tls.broken-one.key-store cannot be read: the password is wrong
```

The server logs a warning with the same reason when it starts (*TLS credential broken-one cannot be used: …*), and it keeps running: the links that use the credential fail, and say why. Correct the file, or import the credential again (below).

## The details of one certificate

![The details of a client certificate](images/admin-settings-certificate-details.png "The client certificate of tak-north, and the two links that use it.")

| Line | What it says |
|---|---|
| **Subject**, **Issuer** | Who the certificate is for, and who issued it. A certificate whose issuer is its own subject is self-signed |
| **Serial number** | In hexadecimal. Your certificate authority can find the certificate by it |
| **Valid from**, **Valid until** | In UTC, and the state of the certificate beside the second |
| **Host names** | The subject alternative names: `DNS:…`, `IP:…`, `email:…`, `URI:…`. *none* when the certificate has none. An HTTPS certificate must name the host that the users type, and a certificate that emcc trusts for a TAK Server must name the host that the link connects to ([Certificates](05-00-certificates.md)) |
| **Key usage**, **Extended key usage** | What the certificate may be used for, for example `digitalSignature` and `clientAuth` for a client certificate or `serverAuth` for a server's. *none* when the certificate says nothing |
| **Certificate authority** | *yes* for a certificate that may issue others |
| **Signature algorithm**, **Key** | For example `SHA256withRSA` and *RSA, 2048 bits* |
| **SHA-256 fingerprint** | What you compare with the fingerprint that the issuer gave you, to be sure that it is the certificate you were sent |
| **Place** | What the list says: the place, and where it is installed |
| **Used by** | The places in the plugins' settings that name this credential, as *plugin: link name (the place in its settings)*, for example *Cursor on Target: tak-reserve (/links/1/tlsCredential)*. A link whose **TLS credential** field is **empty** uses the credential of its own name, and is listed too, with *empty: the link's name* after the place. *no link names this credential* when no link does. For the HTTPS server it says that the server's HTTPS uses it |

**Replace…** is under the details. It opens the import with the credential's name, or for the HTTPS certificate, already filled in.

## Importing a certificate

**Import…**, below the list, opens a form. It imports **a TLS credential**, which a link uses to connect to another system, or **the HTTPS certificate** of this server. Importing does what you would do by hand: it puts the files in `settings/credentials/` and writes the lines that name them. You do not write any lines, and you do not set any file permissions.

![The import form, checked, for the replacement of a credential](images/admin-cert-import-replace.png "A TLS credential that exists, checked: the certificate, what it applies to, and the warning that Replace keeps the old files once.")

### Where you can import from

- **Over HTTPS**: the server's own HTTPS, or a reverse proxy that ends TLS and sends the `X-Forwarded-` headers ([HTTPS](05-01-https.md)). **Behind a proxy it works over HTTPS only.**
- **Over plain HTTP from a browser on the server itself**, so that the **first** HTTPS certificate can be imported on a server that has none. The connection must come from the computer itself, with no proxy headers: a request that came through a proxy is never taken as local, even when the proxy runs on the same computer.

Any other request is refused, and the form says why: *a certificate is imported over HTTPS only, or over plain HTTP from a browser on the server itself: this request came through a proxy.* The server refused a request that carried a proxy header with exactly this text. *Not tried:* how the form shows it, a request from another computer, and a real proxy. The reason is that the form sends the stores' passwords to the server.

The account that emcc runs as must be able to **write** in `settings/credentials/`. The Windows service's account can ([The Windows service](02-03-service.md)); with `start.bat` it is the account you start it with. Without write access the import is refused, and says so: with the account's write access to the folder taken away, both Check and Import answered *the account emcc runs as may not write settings/credentials/: give it write access there*. Files that you have made by hand keep working either way.

### What you give it

| Field | What to give |
|---|---|
| **What** | **A TLS credential, for links**, or **The HTTPS certificate of this server** |
| **Name** | For a TLS credential: 1 to 64 lower-case letters, digits and hyphens. A link names the credential by it. The field says what is wrong when the name is not allowed |
| **Trust store** (a TLS credential) | The CA certificates of the other system: a **PKCS #12** or a **JKS** store and its password, or a **PEM** file of CA certificates, which has no password. It must hold at least one certificate |
| **Client certificate and key** | For a TLS credential, **None** where the other system asks for no client certificate, otherwise as for HTTPS. For HTTPS, always: a **PKCS #12** or a **JKS** key store and its password, with the **alias** of the key where the store holds more than one; or **PEM**: the certificate chain, with this end's certificate first, and the private key, with the key's password if it is encrypted |

A file may be up to 1 MiB, and a trust store may hold up to 256 certificates. The files are read with Java's own key store code and nothing else.

### Check, then Import

1. **Check** sends the files and the passwords to the server. The server opens them, runs every check and **writes nothing**. The form then shows the certificate (its subject, issuer, end date, host names and the length of its chain), the trusted CAs, **what the import applies to** (below) and every warning.
2. **Import** is available only after a Check. It sends the files again, and the server runs the same checks again, then writes. When the name already exists, or for the HTTPS certificate when the server has one, the button says **Replace**.

**A change in the form voids the check**: change a file, a password or the name, and Check again. The passwords are only in the form's password fields and in the requests' bodies; closing the form clears them.

What Check refuses, and says so with *Not imported: …*:

| Refused | Text |
|---|---|
| A password that does not open the store or the PEM key | *the trust store cannot be read: the password is wrong*, and the same for the key store |
| A certificate that has expired | *the certificate (CN=old-gateway,O=Test Org) expired on 2025-12-03* |
| A certificate that is not yet valid | The same, with its start date |
| A key that does not belong to the first certificate of its chain, or no private key in a key store | A refusal that names the check |
| A trust store with no certificate, a file over 1 MiB, more than 256 certificates | A refusal that names the check |
| A name that another settings file already defines, or a key that the command line or an environment variable already sets | The refusal names the file or the key, since the import would have no effect |

*Tried against the release*, each refused as the table says: a wrong password; an expired certificate; one that starts in 2028 (*is not valid before 2028-01-15*); a PEM chain with the key of another certificate (*the private key does not belong to the first certificate in the certificate file*); a key store with no private key (*it has no private key with a certificate*); a trust store with no certificate; a file over 1 MiB (*larger than 1 MiB*, status 413); a trust store of 257 certificates (*holds more than 256 certificates*; 256 were taken); and a name that `emcc.properties` already defines (*emc2.tls.… is also set in settings/emcc.properties: remove it there, or edit that file by hand*). *Not tried:* a key that the command line or an environment variable already sets.

An identity certificate that **expires within 30 days** gets a warning, and the box *Import it although it expires on …* must be ticked before Import is available. For HTTPS the form warns when none of the certificate's host names is the one that your browser used, and it repeats the warning about HSTS ([HTTPS](05-01-https.md)).

![Importing the first HTTPS certificate](images/admin-cert-import-https.png "The first HTTPS certificate, checked over plain HTTP on the server itself: it applies at the next start, and plain HTTP stops then.")

### What it writes

Everything goes in `settings/credentials/`. The names come from the credential's name and the time, never from the names of your files:

| For | Files |
|---|---|
| A TLS credential | `tls-<name>-trust-<time>.p12`, `.jks` or `.pem`; `tls-<name>-key-<time>.p12` or `.jks`, or `tls-<name>-cert-<time>.pem` with `tls-<name>-key-<time>.key`; and `tls-<name>.properties` |
| The HTTPS certificate | `https-key-<time>.p12` or `.jks`, or `https-cert-<time>.pem` with `https-key-<time>.key`; and `https.properties` |

`<time>` is the UTC time of the import, such as `20261208T145055Z`. A key store that holds several keys is written as a PKCS #12 store with the key you chose, and nothing else. The properties file has a comment at the top that says emcc wrote it, and the **passwords are in it and nowhere else**; lines that you had added to it are kept.

- **The files are private** from the moment they are made, before they get any content: on Windows only the account that emcc runs as and the administrators can read them, with nothing inherited from the folder; the check of the credentials folder at the start finds nothing in them ([The credentials folder](03-02-credentials.md)). On Linux they have mode `0600` (*not tried:* the release was run on Windows only).
- **The properties file is written last.** The new stores come first, under new names, so nothing, not even the watch that the HTTPS certificate has on its files, sees a new store with an old password.
- **A refused or failed import writes nothing**, or puts back what it wrote.

### Replace, and `.previous`

An existing name, or the HTTPS certificate, is replaced only when you press **Replace**, after a Check that said it exists. **The old files are kept once**: the old properties file as `<file>.properties.previous`, and each old store as `<file>.previous` where no other settings file names it. The next Replace overwrites them, and they are not read: emcc reads only `*.properties` files. To go back, put them back by hand and restart the server. A credential that you made by hand is replaced the same way: in a test, `old-client.p12` became `old-client.p12.previous` and the credential's new files were written beside it. A store that another credential still names stays where it is.

### When it applies

The form says it in *Applies*, and again when the import is done:

| What | When |
|---|---|
| **A TLS credential** | **At once, without a restart.** Every new connection uses it, also through a connection factory that a plugin already holds. **A link that is connected keeps the old credential until it connects again**: switch the link off and on to use the new one at once (*not tried:* no link was connected through a TLS credential here) |
| **A replaced HTTPS certificate** | **At once** for every new connection. In a test, the certificate that the server answered with changed without a restart |
| **The first HTTPS certificate** | **At the next start**, because the server turns HTTPS on only when it starts. **Plain HTTP then stops** ([HTTPS](05-01-https.md)), and the form says so before you import, with the `https://` address that users will need and the setting `emc2.https.redirect-port`, which can keep a plain HTTP port that only redirects. After the restart in the test the old `http://` address answered with an error, not with the page |

The list and the names in the link's **TLS credential** field follow at once, and the Monitor's TLS section too. A credential that you **change by hand** in the folder still applies only at the next start.

If the server cannot use the new files, the import puts the old ones back, keeps the old credential in use, and tells you why.

### The log

One line in `logs/emcc.log` for every import, whether it was done or refused: who (the user id, `local` with no login), what (the credential's name, or the HTTPS certificate), *new* or *replaced*, and the identity's subject, issuer, serial number and end date and the number of certificates in the trust store, or the reason for a refusal:

```
Certificate import by local: TLS credential tak-north, replaced; identity CN=emcc-north,O=Test Org,C=SE, issuer CN=Test Root CA,O=Test Org,C=SE, serial 6C07…B4955DC18044, expires 2027-12-08T14:46:45Z; trust store of 1 certificates
```

**Never a password, a key or a file's content.**

## Reading again

The page reads the server when you open it, and says when: *Read 2026-12-08 14:55 UTC.* **Read again** asks once more, and the page reads again by itself after an import. A TLS credential that you changed by hand in `settings/credentials/` shows here only after a restart. The **HTTPS rows are the exception**: a certificate that you renew by hand, with the same file replaced, appeared on this page and on the Monitor's HTTPS card ([HTTPS](05-01-https.md)) within about 10 seconds, without a restart (tried with a key store that was replaced by another key pair).

## Problems

| What you see | What it is, and what to do |
|---|---|
| A credential has one red row and *cannot be read* | Its key store, trust store or PEM files cannot be read: the text says why (a wrong password, a file that is not there, a broken PEM). Import the credential again, or correct `tls-<name>.properties` and restart the server. See [TLS credentials and TAK Server](05-02-tls-credentials.md) |
| *expired* on a client certificate | Links that use this credential are refused. Get a new certificate from the issuer and **Replace** the credential. The reason is also in the log |
| *Not imported: …* | A check refused it, and says which: see the table above. Nothing was written |
| Import… is refused over plain HTTP | The request did not come from a browser on the server itself, or it came through a proxy. Open the page over HTTPS |
| The link still uses the old certificate | A connected link keeps its credential until it connects again. Switch it off and on |
| You cannot reach the server after the first HTTPS certificate | Plain HTTP stopped at the restart. Open the `https://` address, which the form gave |
| The page shows a red message in place of the list | The server did not give the list. Look at the [log](06-02-errors.md), and press **Read again** (*not provoked:* the server gave the list every time) |
| You do not see **Certificates** in Settings | You do not have the permission to administer settings. See [Rights](04-04-rights.md) |
