# 3D models for the simulated camera

A simulated camera can draw the other tracks of the Simulation workspace as small **3D models** in its video: see [A simulated camera](../src/04-06-camera.md). Four models come with emcc: a tank, a truck, a helicopter and a fighter. This chapter is for the administrator who wants **other models**, or other rules for which symbol gets which model: you put model files and a rules file in a folder, and emcc reads them at the start.

**You need nothing of this to run emcc.** With the folder empty, the camera has the four models and the rules that come with emcc.

## The folder

The folder is **`settings/models/`**, next to `emcc.properties`. The release has it already, empty but for a `readme.txt`. It is part of `settings/`, so a backup of `settings/` has it: see [What to back up](03-00-settings-files.md#what-to-back-up). It is **not** in the settings export of the Settings workspace: it is your files, as `emcc.properties` is.

| Setting in `emcc.properties` | What it does | Default |
|---|---|---|
| `emc2.models.directory` | The folder that holds the models and the rules | Empty: `settings/models` |

- **Read once, at the start.** A change to the files, or to the setting, takes effect at the **next start** of the server. Restart it.
- **Read only.** emcc never writes in the folder. It opens only the files directly in it, no subfolders. A file whose real path, a link followed, lies outside the folder is refused without being opened. Other files, such as the readme, are left alone.
- **The default folder may be missing:** emcc then has only the shipped models and says nothing is wrong. **A folder that you name in the setting must exist.** If it does not, the Monitor says *missing* and shows the reason, and emcc runs with the shipped models.
- **A fault never stops emcc.** A file that cannot be used is left out, and the Monitor and the log say which and why: see [The Monitor](#the-monitor).

## A model file

A model is one file, **`<id>.glb`**: a binary glTF 2.0 file, the format that 3D tools export as *glTF binary*. Its name is its **id**, which the rules use.

- **The id** is lower-case letters and digits, with words joined by a hyphen: `cv90`, `bmp-2`, `uav-small`. It starts with a letter and has at most **32** characters. The extension is `.glb`, in lower case. A file with another name, such as `Bad_Name.glb`, is refused.
- **A file with the id of a shipped model replaces it.** A file `tank.glb` is the tank from then on, for every symbol that gets the tank. The Monitor shows its source as *the admin's folder*. The shipped ids are `tank`, `truck`, `helicopter` and `fighter`.
- **There is no limit** on how many models the folder holds, and none on their total size, only the limits of each file below. The models are held in memory, so keep them small.

**The orientation and the size.** emcc cannot see which way a model is meant to face, so the file must follow one convention:

| | |
|---|---|
| **Up** | The **Y** axis |
| **The front** | Towards **+Z** |
| **The unit** | **Metres**: a 7.5 m truck is 7.5 units long |
| **The ground** | The model **stands on y = 0** |
| **The middle** | **Centred on its footprint**: the middle of the length and the width is at x = 0, z = 0 |

A model is drawn at its track's position, turned as the track's direction.

**What emcc reads from a file.** The default scene's nodes, and its triangles. The colour of each triangle is the material's base colour, times the colour of the corners (`COLOR_0`) and the colour of the base colour **texture** (a PNG or JPEG) where the triangle lies. A model has no lighting of its own: emcc lights it. **Skins and animations are ignored**: a model is drawn in its rest pose. Points and lines are skipped.

**What makes a file refused.**

| Limit | Value |
|---|---|
| The file | At most **4 MiB** (4 194 304 bytes) |
| Triangles | At most **16 384**. The message talks of the accessor's *count*, which is 3 for each triangle: *count is not a whole number from 1 to 49152* |
| The JSON part of the file | At most 1 MiB, nested at most 64 deep |
| Nodes | At most 4 096 of any list, and a node tree at most 32 deep |
| Primitives | At most 1 024 |
| Images | At most 16, each at most 4 096 pixels on a side, and 4 Mi pixels together |
| Everything inside the file | A buffer or an image in **another file** is refused, and so are sparse accessors and any extension that the file says it needs |

**How to check a model against the convention.** After a start, open the Monitor: the row of the model says its **length × width × height** in metres, as emcc read them. The length is along Z (front to back), the width along X and the height along Y. If a 7.5 m truck says `7.5 × 3.9 × 4.1`, the file is as it should be. If the numbers are swapped, the model lies on its side or is turned a quarter turn. The Monitor cannot tell the **front** from the back: look at a camera's video with the models on and check that the model faces the way its track moves. In a try, a model of 8 × 3 × 3 m with a red front half (towards +Z) and a blue back half was drawn in a camera's video, and the Monitor said `8.0 × 3.0 × 3.0`. The model stood on a placed symbol, which does not move, so which way it faces **along a moving track** was not seen.

Make your own models in a 3D tool that exports glTF binary, and set it to export with Y up. Use models that you may use: emcc does not check where a model comes from.

## The rules

Without a rules file a model is used only where its id is a shipped one (it replaces that model). To give a **symbol** a model, write **`models.json`** in the same folder. The release's shipped rules stay behind yours.

```json
{
  "version": 1,
  "symbols": [
    { "symbolSet": "30", "entity": "1201", "model": "corvette", "comment": "surface combatants" },
    { "symbolSet": "10", "entity": "1205", "model": "cv90" },
    { "symbolSet": "10", "entity": "1205", "identity": ["5", "6"], "model": "bmp-2", "comment": "suspect and hostile armour" },
    { "symbolSet": "15", "entity": "14", "model": "truck", "comment": "a shipped model, by its id" }
  ]
}
```

| Field | What it is |
|---|---|
| `version` | Always `1`. A file with a newer version is refused |
| `symbols` | The rules, at most **1 024** |
| `symbolSet` | The **symbol set**: digits 5 and 6 of the symbol's code, for example `10` land unit, `15` land equipment, `01` air, `30` sea surface |
| `entity` | The start of **digits 11 to 16** of the code: 2 digits (the entity), 4 (with its type) or 6 (with its subtype). A rule for `1205` matches every symbol whose entity starts with 1205 |
| `identity` | Optional: the standard identities that the rule matches, as digit 4 of the code: `0` pending, `1` unknown, `2` assumed friend, `3` friend, `4` neutral, `5` suspect, `6` hostile. Without it the rule matches every identity |
| `model` | The id of a model: a file of yours, or a shipped id |
| `comment` | For you, at most 200 characters. It is not read |

- **Which symbols.** Only **APP-6D and APP-6E** symbols are read; the 30-digit form of APP-6E by its first 20 digits. Other symbols, and APP-6B, get no model from a rule. The status, the amplifier and the context (digit 3) are not read.
- **Which rule wins.** Of your rules that match a symbol, the one with the **longest entity**; at the same length, one that has an **identity** before one that has none; then the first in the file. Where none of your rules matches, the **shipped rules** answer.
- **What the shipped rules do.** A symbol of the set `10` with an entity from `1205` gets the tank; of the set `15`, from `1201`, `1202` or `1203` the tank and from `14` the truck; of the set `01`, from `1102` or `1202` the helicopter, and exactly `110104` or `110105` the fighter. Any other symbol gets no model. The names of the digits are those of the symbol catalogue of emcc's symbology plugin: in the set `10`, `1205` is Armour; in the set `15`, `1201` is the armoured vehicles (the armoured fighting vehicle `120101` and the armoured personnel carrier `120103` among them), `1202` is Tank, and `14` is Utility vehicle; in the set `01`, `1102` is Rotary wing, `1202` is Civilian rotary wing, `110104` is Fighter and `110105` is Fighter/bomber. The name of `1203` was not found in that catalogue.
- **A rule that names a model that was not read** is left out, and the Monitor says so, so that its symbols fall to the next rule. A symbol cannot be given *no* model by a rule.
- **A fault in the file refuses all of it.** A `models.json` that is not JSON, is larger than 256 KiB, has a newer version, or does not follow the form above (a field that is not in the table, a wrong digit, an id that is not an id) is refused whole: the shipped rules alone apply, and your models are still read.

## The Monitor

The Core has a card **3D models**, and under the Core cards there is a section **3D models**. See [Reading the Monitor](06-01-reading.md).

- The **card** says how many models there are, how many are the shipped ones and how many are yours, how many rules, and how much memory they take. A mark says how many files or rules were **refused**.
- The **section** says which folder is read, when it was read and that a change takes effect at the next start. Its table has a row for each model, with where it came from (*shipped* or *the admin's folder*), its length × width × height and the size of its file, and then a row for each refusal, tagged **Check**, with its reason.

![The 3D models section, with three refusals](images/admin-monitor-models.png "The section 3D models with a folder of two models of the admin's, one of which replaces the shipped tank, and three refusals: a name that is no id, a file that is not a GLB and a rule that names a model that is not there.")

![The card 3D models](images/admin-monitor-models-tile.png "The card, with 5 models, two of them the admin's, 2 rules and 3 refused.")

The refusals read, for example:

| The row says | What it means |
|---|---|
| *its name is no model id (lower-case words joined by -, at most 32 characters, then .glb)* | The file's name is not an id. Rename it |
| *not a GLB file: 10 bytes* | The file is not a binary glTF file |
| *it is larger than 4194304 bytes* | The file is over 4 MiB |
| *count is not a whole number from 1 to 49152: 60000* | The model has more than 16 384 triangles |
| *no model no-such-model in the library; the rule is left out* | A rule names a model that was not read. `models.json/symbols/1` is the second rule: the numbers start at 0 |
| *not a valid table: /symbols/0: property 'colour' is not defined in the schema …; the shipped table only* | `models.json` does not follow the form. The first problems are named, with their place in the file |
| *the folder does not exist* | The folder that the setting names is not there |

If a model's file is refused and a shipped model has its id, the shipped model stays. The log has the same lines as warnings, `3D models: <file> is refused: <the reason>`, and one line at the start: `3D models: 3 shipped, 2 of the admin's, 2 rules (folder settings\models, READ): [tank, truck, …]`.

![The section when the folder is missing](images/admin-monitor-models-missing.png "The section when the setting names a folder that does not exist: the shipped models and one refusal.")

## How it was tried

On a development release of this version. The first start, with the folder empty, said *READ*, 4 shipped models and nothing refused. Then a box-shaped model was made as a test file (a body and a lower red nose, 8 × 3 × 3 m, with its nose towards +Z), saved as `scout.glb`, and a second one, 10 × 4 × 3 m, as `tank.glb`. The Monitor said their length × width × height as the files were made (`8.0 × 3.0 × 2.1` and `10.0 × 4.0 × 2.1`, the body being 70 % of the height), and that `tank` was now the admin's. The rules above, with the rule for the missing model, a file with a wrong name, a file that was not a GLB, a file of 5 MiB, a model with 20 000 triangles and a table with a field that is not in the form were all refused as the table says, each with the reason that it gives, and the other models were read. A table with rules for the same symbol twice and with overlapping entities was read, 4 rules. A folder of 73 models of its own was read. A setting that names a folder that is not there said *missing*.

**In a video.** In the final M11 release, a test model of 8 × 3 × 3 m, with its front half red and its back half blue, and a second one, all green, were put in the folder, with two rules for the same symbol (hostile and suspect tanks, set `15`, entity `1202`), naming them in that order. A camera that looked at a hostile tank, a placed symbol, drew **the red and blue model**: the first of two equal rules won. The shipped truck beside it was drawn as before.

**Not tried** (see the notes in the text): which way a model faces along a moving track; a `.glb` that is a link to a file outside the folder; a folder that cannot be read; and a start with the folder in a place other than `settings/models`.

## Problems

| You see | What to do |
|---|---|
| A model is not in the camera's picture | Look at the Monitor's section: the file may be refused, or the model may not be read because the server was not restarted. Then check that a rule gives the symbol the model, or that the symbol is APP-6D or APP-6E. Also check the camera's box *Show the simulated tracks as 3D models* |
| A model lies on its side, or faces backwards | The file does not follow the convention. Compare its length × width × height in the Monitor with its real size. Export it again with Y up and the front towards +Z |
| A model is too large or too small | The unit is not the metre. Scale the model in your tool so that its numbers in the Monitor are its real size in metres |
| A model is refused | Read the reason in the Monitor's row, in the table above |
| A change to a file has no effect | The folder is read at the start only. Restart the server |
