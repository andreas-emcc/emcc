# Layer files

A user can save a whole layer to a file, **Export layer…**, and read such a file into this or another emcc, **Import layer…**. How a user does it is in the User Manual's chapter [Layers](../src/03-14-layers.md#saving-a-layer-to-a-file). This chapter is for what the administrator decides: how large a file may be, how many imports may run, what it costs the server, and what the server writes in its log.

**You need nothing of this to run emcc.** The limits have defaults, and the lines that name them are in `settings/emcc.properties` as comments.

## The limits

| Setting in `emcc.properties` | What it limits | Default | Allowed |
|---|---|---|---|
| `emc2.layer-files.max-size` | The size of a file that is read | `64MB` | A number with `KB` or `MB` |
| `emc2.layer-files.max-objects` | The number of objects in a file | `100000` | Up to 100 000 |
| `emc2.layer-files.max-depth` | How deep the JSON of a file may be nested | `64` | 16 to 500 |
| `emc2.layer-files.max-values` | How many JSON values a file may hold, counting every value, every name and every bracket. See *A file is also counted before it is read* below | `10000000` | 1000 or more |
| `emc2.layer-files.imports-per-user` | Checks and imports that one user may have running at once | `1` | |
| `emc2.layer-files.imports-on-server` | Checks and imports that may run at once on the whole server | `2` | |

They are in the table of every setting in [emcc.properties](03-01-emcc-properties.md), with their own comment. A change takes effect at the next start. A value that is wrong stops the start, and the log names the setting.

- **Who may check, and how many checks run, is decided before the file is read**. A user who may not import into the workspace, who lacks the right to see it or to edit layers and objects there, is refused with 403 before the server reads one byte of the file. A user who may import takes one of the places that the two limits above count, for the check and again for the import, and gives it back when the check ends. A second check or import of the same user while the first runs, or any check or import while the server has no place left, is refused with 429. A refused request is not read at all, so a large file sent in a loop cannot fill the memory.
- **A file is checked whole before anything is done.** The size is checked from the request's length before the file is read (the answer is 413 and the box says *the file has more than 2048 bytes*, with your number), the number of objects after it is read (*the file has 5 objects; at most 3 are imported*), and the depth when it is parsed (*not a layer file: not JSON, or nested more than 64 deep*). The user sees these in the import box and nothing has been changed. A list of plugins or of highest classifications of more than 1024 items is refused by its size, before the file's own rules are applied.
- **A file is also counted before it is read**. A file of 64 MB can hold 33 million small numbers, and the tree that the server builds from them would be many times the size of the file. So the server first **counts the JSON values** of the file, with a parser that builds nothing, and refuses a file with more than the limit, before the objects are checked: *the file holds more than 4200000 JSON values; at most 4200000 are read* (with your number). A value, a name and a bracket each count. **100 000 ordinary objects are about 7.2 million of them.** The limit that the server uses is the smaller of two numbers: `emc2.layer-files.max-values` (default 10 000 000), and **what half of Java's memory holds** at 64 bytes a value, shared by the imports that may run at once (`imports-on-server`). The log says the limit it uses once, when emcc starts: *Layer files: at most … JSON values a file (emc2.layer-files.max-values …, heap … MB, … imports at once)*. **With 1 GB for Java and two imports at once the limit is about 4.2 million, so 100 000 ordinary objects are refused; with 2 GB they are read.** The release's start script sets no limit for Java's memory, so Java takes a part of the computer's memory, and the log's line tells you what that came to. A layer that is refused for this reason is not made smaller by `max-size` or `max-objects`: give Java more memory, or have the user split the layer. A `max-values` above what Java's memory allows changes nothing, since the smaller number is used.
- **A file is held in memory about three times** while it is checked: as bytes, as text and as a tree. The check and the start of an import each read the file, one after the other. So **`max-size` is also a memory setting**: a file of 64 MB needs room for about 200 MB, and two imports on the server at once need twice that. The release's start script sets no limit for the memory of Java, so Java uses its own default, which is a part of the computer's memory. On a computer with little memory, set `max-size` lower than the default.
- **The number of objects is a limit on the picture store too.** An import makes every object as a change, 200 at a time, one batch at a time, so the others go on working; a layer of 100 000 objects is 500 batches. The server remembers the 32 imports that ended last, so that the box can show the end of one; the list starts empty at each start.
- **A layer is read in one step** when it is exported or checked: the server reads its objects, at most 100 000, in a single message to the picture store. A very large layer can keep the store busy for a moment. That was not measured.
- **A user who starts a second check or import while the first runs, or who starts one when the server already has two, is refused** with a message that says so (*a check or an import of yours is running; try again when it ends*, or *the server runs as many layer checks and imports as it allows; try again when one ends*), and tries again later. When the store, or the part that runs the imports, does not answer in time the message is another: the server is busy or the store is away.

## Who may do what

- **Export** needs a login, and nothing more: every user who sees the layer can export it, also when it is locked. A layer in a workspace that the user may not see is *not found*.
- **Import** needs the right to see the workspace and the rights to edit layers and objects: **Layers: edit** and **Objects: edit** in View. See [The rights](04-04-rights.md). Every object is made as the user, with the same checks as for any change, so a locked layer is not changed.

**The labels are those of the file.** The import does not change an object's classification, and the box shows the highest classification of the file before the user chooses. If an import of labels that you have not decided is a concern for your installation, give the rights to edit layers and objects only to those whom you trust with it.

## What the server writes in its log

Every export and every import is a line in the server's log, with the user:

| Event | The line, with the name of the user (here `local`, without a login), the layer's name and identity, and the figures |
|---|---|
| An export | `Layer export by local: the layer Own forces (4e8f1b34-…), 5 objects, highest classification NATO UNCLASSIFIED` |
| An import starts | `Layer import 480556b2-… by local: the layer Own forces (01a29017-…) as copy, 6 changes` |
| An import ends | `Layer import 480556b2-… by local done: 6 changes (5 created, 0 updated, 0 deleted)` |

**A file that is exported is not protected.** emcc does not encrypt it or limit where it goes, and the user's browser saves it where the user's browser does. The highest classification is written in the file and shown to the user, and the log says who exported what. Where a file may go is for your rules to say.

## When something is wrong

| What the user sees | Why, and what to do |
|---|---|
| *The file has more than … bytes* | The file is larger than `max-size`. Raise it, if the server has the memory for it |
| *The file has … objects; at most … are imported* | More objects than `max-objects`. Raise it up to 100 000, or split the layer |
| A refusal with a list of places and problems | The file is not a good layer file: a hand-made file or one from a newer emcc. The user sees the first 100 problems. If there are more, the list ends with *and more problems: the check stopped here*: the check stops at 100, so a damaged file cannot take the server's time and memory, and the user mends the file and checks again |
| *A check or an import of yours is running; try again when it ends*, or *the server runs as many layer checks and imports as it allows* | The user's own place or the server's places are taken. They are given back when the check or the import ends. Raise `imports-per-user` or `imports-on-server` only if the server has the memory for it ([above](#the-limits)) |
| *The import stopped after … changes* | The picture store refused, for example because it is away. Look at the Monitor's card for the picture store. The user imports the same file again, with the ids kept, and it is completed |
| The import button is switched off with *You may not import layers* | The user lacks Layers: edit or Objects: edit |

## What was tried

On a development build of M12, started without login, on the same computer, with the layer of the demo scenario called Own forces:

- an export, from the menu of the layer's row, of 5 objects, as a 3.5 KB file; the box, the file's name and the log line were as above;
- the same file imported as a copy: a second layer with the same name, 5 objects created, the active layer unchanged; and imported with the ids kept after one object was moved, one taken out of the file and one added to it: the box said 1 new object, 1 changed, 3 unchanged and 1 removed, with the warning, and after the import the layer had what the file had;
- a file with the format version 2, a file that is not JSON and a file with a longitude of 300, each refused with a list and *nothing was changed*; a file that names a plugin that is not installed, one of another version and a data type that no plugin declares, with the three warnings;
- `max-size=2KB`: the 3.5 KB file was refused with 413 and *the file has more than 2048 bytes*; `max-objects=3`: the file with 5 objects was refused with *the file has 5 objects; at most 3 are imported*, and a file with 3 was accepted.

**The refusals by rights, tried on a development build of M12, with a login** (through Keycloak), by sending a check to `POST /api/layers/import/check?workspace=core.view` with a body of `{}`: the user `viewer`, who lacks Layers: edit, was refused with **403** and the text *changing a layer needs the permission layers.edit*, before the server read the body; the user `editor` got **400** and *not a layer file: its format is not emcc-layer*, so the file was read and refused as a file. **Not tried, and written from the developers' notes:** the 429 for a second check or import (it needs two at once), the stop at 100 problems with *and more problems*, and the refusal of lists over 1024 items. They are tried in the automatic tests. In the developers' measurement a file of 3 million bad positions takes 1.3 s and well under 0.5 GB. **Not tried:** a file near 64 MB or with 100 000 objects, and the memory it takes; two imports at once (the refusal for the second); the picture store going away in the middle of an import; PostgreSQL as the picture store; a locked layer with the ids kept; a login, so that the rights could be left out of a user; a wrong value in one of the five settings; and the same on Linux.

**The value limit, tried on a development build of M12, started without login, on a computer whose Java had 16 GB:** with `max-values=1000` the log said *Layer files: at most 1000 JSON values a file (emc2.layer-files.max-values 1000, heap 16512 MB, 2 imports at once)* when the server started. A body of 2002 values (`{"layer":{},"objects":[0,1,2, …]}`) sent to the check was refused with *the file holds more than 1000 JSON values; at most 1000 are read*, as the only problem; a short file that was not a layer file got the usual list (*required property 'formatVersion' not found* and so on). **Not tried:** the number that comes from a small heap (the 4.2 million of 1 GB, from the developers' notes), a real layer file near the limit, the refusal in the import box of the browser (the text is the same as above), and the default of 10 000 000.
