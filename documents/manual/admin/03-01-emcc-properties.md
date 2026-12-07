# emcc.properties

The file is a list of lines `name=value`. It lists **every** setting that emcc reads from files, in groups with a heading in a comment: Server, Login, Credentials, Folders, Logging, The live picture, Security labels, Plugins' limits, Video streams and conversions, and Monitor. Each setting has comment lines: what it does, its unit, its default and an example. A setting that you have not set is in the file as a comment with its default, so that you can see all of them:

```
# The HTTP port, or the HTTPS port once a certificate is set. The start script sets it on its command line, which
# wins over this line.
# server.port=8080
```

A few lines in the release are already set, without a `#`: the login's client id, the claim with the groups and the permissions of the demo realm (see [Login and rights](04-00-login-rights.md)), the release's folders for `data`, `plugins` and `web`, and the log's file and size.

To change a setting, remove the `#` in front of its line and write the value. The server reads the file when it starts, so **restart the server** after a change.

The file replaces the files `application.properties` and `application-login.properties` of earlier releases.

## Every setting

These are all the settings of the file, in the file's own groups, with the default of each and the file's own comment. A setting that the release sets is marked. The table is made from the file that the release ships, so it is the same as the file in your `settings/` folder.

%%settings-reference%%
## How the settings are read

### The order the files are read

The server reads these files when it starts, before it starts to serve, in this order:

1. `application-local.properties`, the old file, **deprecated**;
2. `settings/emcc.properties`;
3. every `.properties` file in `settings/credentials/`, by name.

**A later file wins over an earlier one.** So the new files win over the deprecated one. Environment variables and the command line win over all of them, and all of them win over the settings that come bundled with the server. The log names the files that were read, and the settings of `application-local.properties` that a later file also sets. It never writes the values.

The files are read as Java reads a `.properties` file: in Latin-1, with other characters written as `\uXXXX`. The settings `spring.profiles.active` and `spring.config.import` have no effect in them.

### Paths

A value in these files that starts with `%emcc%/` is a path below the emcc folder, wherever you unpacked it, so that the files can move with the folder. For example `%emcc%/settings/credentials/emcc.p12`. It works in every setting that holds a path: the key stores and trust stores, `emc2.conversions.ffmpeg`, `emc2.labeling.definitions` and `logging.file.name`.

### Files with comments

A file that you edit by hand and that is not a `.properties` file, for example the file with the premade security labels, may have comments: `//` to the end of the line, and `/* ... */`. You name that file in `emc2.labeling.definitions`, for example `%emcc%/settings/labeling-definitions.json`. Without the setting, emcc uses `labeling-definitions.local.json` in the emcc folder if it is there, and otherwise its own definitions. The release has no such file: you make it. See [Labeling](../src/05-22-labeling.md).

### Environment variables

Every setting can also be given as an environment variable, with Spring's names: the upper-case name with dots and hyphens made into underscores, for example `EMC2_LOGIN_OIDC_CLIENT_SECRET` for `emc2.login.oidc.client-secret`. Use them where a container or a secret store sets them for you. An environment variable wins over the files, the credentials files too.


## When something is wrong with the settings

| What you see | What to do |
|---|---|
| A setting that you changed has no effect | You did not restart the server, or the line is still a comment, or the setting is one of the Settings workspace and not of the file |
| The server logs a warning that names a file in `settings/credentials/` | Other users can read it. Tighten the folder's permissions as above |
| The server does not start and the log names a file in `settings/credentials/` | `emc2.credentials.require-private` is `true` and the file can be read by others, or the file's content is not valid |
| The server logs that `application-local.properties` is deprecated | Move its settings, as above |
| A file you made in Notepad is not read | Windows hides the ending of known file types. Check that its name does not end in `.txt` |
