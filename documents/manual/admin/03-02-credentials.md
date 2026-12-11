# The credentials folder

A secret does not go in `emcc.properties`, because that file may be read by more people than the secrets should be. Each secret has **a file of its own** in `settings/credentials/`, so that each can have its own permissions.

| File | What it holds | See |
|---|---|---|
| `login.properties` | The client secret for the login | [Login and rights](04-00-login-rights.md) |
| `https.properties` | The place and the password of the HTTPS certificate | [HTTPS](05-01-https.md) |
| `tls-<name>.properties` | One TLS credential for connections to other systems, for example a TAK Server | [TLS credentials](05-02-tls-credentials.md) |
| `http-<name>.properties` | The access token that a link sends to another system, for example to an NVG service. The link names it in its **Access token** | [NVG](../src/05-23-nvg.md) |
| `postgresql.properties` | The password of the database user, when the picture is kept in PostgreSQL | [The picture in PostgreSQL](02-07-postgresql.md) |
| `key-<name>.properties` | A signing key of 32 bytes, as 64 hexadecimal digits, that a link signs its messages with, for example a MAVLink link. The link names it in its **Signing key**. The plugin never sees the key | [MAVLink](../src/05-26-mavlink.md#signing) |

The key stores and trust stores that these files name are kept in the same folder, with the same permissions.

**You need not make `https.properties`, `tls-<name>.properties` or the stores by hand.** **Import…** in [Settings › Certificates](05-03-settings-certificates.md) makes them: it writes the stores under names of its own, writes the properties file last with the passwords in it, gives every file the narrow permissions below, and keeps the replaced files once as `.previous`. For that, the account that emcc runs as must be able to **write** in this folder (below). Files that you made by hand keep working, and one that you change by hand applies at the next start.

**The release ships templates**, not the files themselves: `login.properties`, `postgresql.properties`, `https-example.properties`, `tls-example.properties`, `http-example.properties` and `key-example.properties`. Each has only comments: a comment on every key, with its default or an example path, and **no value**. The server reads them like the other files, and the log names each one (`Settings read from settings/credentials/login.properties`), but they give it no setting, and they are not checked for who may read them (below). To fill one in:

1. For HTTPS, TLS, tokens and signing keys, **copy** the template to the name in the table: `https.properties`, `tls-<name>.properties`, `http-<name>.properties` or `key-<name>.properties`. The templates are named `-example` so that they are never taken for the real file. The login's file and the PostgreSQL file are there already under their own names, `login.properties` and `postgresql.properties`: change them in place.
2. In your copy, remove the `#` from the lines that you need, and write the values. Put the key store, trust store or certificate files that the lines name in the same folder.
3. Give the folder its permissions (below), and **restart the server**. The files are read when it starts, except that a renewed HTTPS certificate is picked up without a restart ([HTTPS](05-01-https.md)).
4. Read `logs/emcc.log`: it names the files that were read, and it warns about a file that other users can read.

There is no list to keep up to date: a file that you add to the folder is read at the next start.

**No secret goes on the command line**, in `start.bat` or in the definition of the service. The service reads its secrets from this folder only.

### Who may read the folder

`settings/credentials/` must be readable only by the account that emcc runs as and by administrators. The service's install script sets that. **A release that you have just unpacked does not have it**: the folder has the permissions of the folder that you unpacked it in, so you set them yourself, with the command below, if you run emcc with `start.bat`.

When the server starts it **checks the files that hold something to protect**: every `.properties` file that has at least one setting in it, and every key store, trust store and certificate file. **A `.properties` file with only comments and blank lines is not checked**, and the templates of the release are such files: a release that you have just unpacked gives no warning for them. The first setting that you write in a file makes it count. If other users could read a file that is checked, for example if Everyone, Users or Authenticated Users have read access, the server writes a **warning to the log** for each such file:

```
settings/credentials/http-demo.properties can be read by other users of this computer: give read access only to the account emcc runs as and to administrators (server/README.md, "Settings files")
```

The line ends with a pointer to a document of the project that is not in the release; the rest says what to do.

There is no entry in the Monitor: keeping the folder private is your task, so read the log after the first start.

To make the warning a refusal to start, put this in `emcc.properties`:

```
emc2.credentials.require-private=true
```

The default is `false`. A file that holds no setting does not count for this either. The check recognises the names Everyone, Users and Authenticated Users as Windows gives them, so on a Windows in another language it stays silent. A file whose permissions cannot be checked counts as readable by others. With `emc2.credentials.require-private=true` the server stops instead, and says: `emc2.credentials.require-private is true and other users can read settings/credentials/<the file>`.

To take the permissions of the folder from the users yourself, run this in a command window as administrator in the emcc folder, **after you have installed the service**: the account `NT SERVICE\emcc` exists only then. Before that, give the administrators alone access, and add the service's account later. It removes what the folder inherits, gives **change** access to the account that emcc runs as and full control to the administrators and to SYSTEM (`*S-1-5-32-544` and `*S-1-5-18` are their fixed ids, the same on every language of Windows). Use the account's name instead of `NT SERVICE\emcc` if you run emcc under another account, and if you run it with `start.bat`, use the account that you start it with. The account needs to **change** the folder, not only read it, because it writes the stores and their `.properties` files when an administrator imports a certificate in Settings ([Certificates in Settings](05-03-settings-certificates.md)). A service that you installed from an earlier release has read access only: give it change access with the command above, as administrator. The command was run as it stands on a copy of the emcc folder, with the account that started the server in place of `NT SERVICE\emcc`: the folder then listed that account with change access and the administrators and SYSTEM with full control and nothing inherited, the server started without the warning that others can read the files, and an import in Settings wrote its files. *Not tried:* the Windows service itself and its account `NT SERVICE\emcc`, which need administrator rights to install.

```
icacls settings\credentials /inheritance:r /grant:r "NT SERVICE\emcc:(OI)(CI)M" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-18:(OI)(CI)F"
```

The command says *Successfully processed 1 files*. Start the service again (`net stop emcc`, then `net start emcc`) and the log has no warning. That was tried with the account `NT SERVICE\emcc`, after `service-install.bat` had run.
