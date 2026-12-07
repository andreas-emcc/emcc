# Administrators Manual – sources

The sources of the emcc Administrators Manual (owner, 2026-12-02): installation, the settings files, login and rights, certificates, the Monitor in detail and the supported standards. It is built by `../src/build.js` together with the User Manual: `npm run build` in `../src` writes `../html/admin/`, which the release ships as `manual/admin/`, so the server serves it at `/manual/admin/`.

**Never edit the output by hand.** The chapters follow the rules in `../src/README.md`: one Markdown file per chapter, `NN-MM-name.md`, plain Markdown, one `#` heading, images in `images/`, and a link to a chapter of the User Manual written `../src/<file>.md`.

## What is made by the build

A line `%%name%%` alone in a chapter is replaced by a table that `../src/generate.js` makes from the project's own files, so that it cannot go out of date:

| Line | The table | Made from |
|---|---|---|
| `%%rights-table%%` | Every right: its name, the part of emcc it belongs to, what it allows and what you see without it, and the groups that the release gives it to | ECore's rights: the SDK's `Permissions` class. The plugins' rights: each `plugins/*/plugin.json`. The text: `rights.json` here. The groups: the release's `emcc.properties` template |
| `%%settings-reference%%` | Every setting of `settings/emcc.properties`, with its default and the file's own comment | `server/app/src/release/settings/emcc.properties` |
| `%%plugins-table%%` | Every plugin: name, id, version, kind, category | each `plugin.json` |
| `%%plugin-connections%%` | What each plugin may connect to, and why | the `connections` and `internet` of each `plugin.json` |

**`rights.json`** holds the text of each right (`title`, `allows`, `without`). The build fails when a right has no entry, or when an entry names no right. A new right of a new plugin must get its entry here.

## The pictures

`shots.mjs` takes the pictures of the Monitor from a running emcc (`node shots.mjs <url> <picture>=<what> ...`; its head says what `<what>` can be). The pictures show errors that were **provoked on purpose** in an unpacked release, as `images/..` and chapter 6.2 say; the chapter's "How it was provoked" lines are the way to make them again. Other pictures are taken from the User Manual's folder (`../src/images/...`).
