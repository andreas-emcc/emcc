# 3D models

**SDK 1.11.0** (CR-0059 parts 1 and 2; [ADR-0067](../../adr/0067-models-in-the-simulated-camera.md)). ECore ships a small library of 3D models, so that a plugin can draw tracks as models: `fmv`'s simulated camera now, and a 3D map view later. A server part reaches the library only through the Java SDK, in the package [`dev.emcc.sdk.model3d`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/model3d/). There is no web SDK call yet: the browser's part comes with the 3D map view's own change request.

## Where to find it

- In a worker: `context.models()`.
- In a compute task: `task.models()` ([workers.md](workers.md)). It is the same library, so a renderer reads its meshes directly.
- No permission, and nothing in the manifest.

**Every call is a look-up in memory.** ECore reads the shipped files once at start, before any plugin starts. A call never reads a file and never blocks, and any worker or compute task may make it. `Model3d` and `Mesh` are immutable, so a worker may post them in a message. `ModelLibrary` itself is a service: it does not travel in messages.

## The library

[`ModelLibrary`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/model3d/ModelLibrary.java):

| Call | What it gives |
|---|---|
| `forSymbol(symbol)` | The model the table gives the symbol, or `null`: the track gets no model |
| `model(id)` | The model with this id, or `null` |
| `ids()` | The ids, in a fixed order: `tank`, `truck`, `helicopter`, `fighter` |
| `glb(id)` | The model's GLB file, converted to one convention (Y up, the front towards +Z, metres), as `Bytes`; `null` for an unknown id |

```java
Model3d model = context.models().forSymbol(track.symbol());   // null: no model
if (model != null) {
  Mesh mesh = lengthInPixels < 64 ? model.coarse() : model.full();
}
```

**Ask the library, not the table.** In M11 an admin will be able to add models, and only the library will know about them.

## A model

[`Model3d`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/model3d/Model3d.java) is a record:
- `id`: lower-case words joined by `-`, 1 to 32 characters.
- `full` and `coarse`: two `Mesh`es. The coarse one has at most `MAX_COARSE_TRIANGLES` (2 048) triangles, and no more than the full one. A plugin chooses which to draw; `fmv` draws the coarse one when a model is under 64 px long.
- `length()`, `width()` and `height()`: from the full mesh's box, in metres.

| id | Length × width × height |
|---|---|
| `tank` | 9.5 × 5.4 × 2.5 m |
| `truck` | 7.5 × 3.9 × 4.1 m |
| `helicopter` | 12.0 × 9.1 × 3.6 m |
| `fighter` | 15.0 × 10.1 × 4.3 m |

## A mesh

[`Mesh`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/model3d/Mesh.java) is an immutable triangle mesh with one colour per triangle.

- **`Mesh.of(positions, colours)`** copies and checks its arrays: 9 floats a triangle (its three corners' x, y and z), 3 floats a triangle (linear RGB, 0 to 1), all finite, 1 to `MAX_TRIANGLES` (16 384) triangles. Anything else throws `IllegalArgumentException`.
- **`triangles()`, `positions()`, `colours()`**: the arrays come as **fresh copies**, up to about 590 KB for a full mesh. Copy once and keep your own: never per frame.
- **`minX()` to `maxZ()`**: the box. Two meshes are equal when their arrays are.

**The frame:** metres, **x to the model's right, y forward, z up** (right-handed). A library model's box is centred on x = 0 and y = 0, and its lowest point is at z = 0. So **at heading 0 the axes are the local east, north and up**. At heading h (clockwise from true north):

- east = x · cos h + y · sin h
- north = −x · sin h + y · cos h
- up = z

**The faces:** each triangle's corners run counter-clockwise seen from outside, which is glTF's front face. `Mesh.of` does not check the centring, so a test may build any mesh.

## The table

[`ModelTable.modelId(symbol)`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/model3d/ModelTable.java) is the shipped table, as the SDK's own code, so that ECore's library and the test kit's fake cannot disagree. It reads APP-6D and APP-6E symbols only (20 digits, or APP-6E's 30-digit form, by its first 20): the **symbol set** (digits 5 and 6) and the **entity** (digits 11 to 16). No other digit is read. "xx" is any subtype:

| Symbol set | Entity | Model |
|---|---|---|
| 10, land unit | `1205xx`: armour | `tank` |
| 15, land equipment | `1201xx` armoured vehicles, `1202xx` tanks, `1203xx` tank recovery vehicles | `tank` |
| 15, land equipment | `14xxxx`: utility vehicles | `truck` |
| 01, air | `1102xx` and `1202xx`: military and civilian rotary wing | `helicopter` |
| 01, air | `110104` fighter, `110105` fighter/bomber | `fighter` |

Any other symbol gets no model: other fixed wing, UAVs, ships, other land units and equipment, APP-6B and vessel symbols. `ModelTable.TANK` to `FIGHTER` and `SHIPPED_IDS` name the four ids.

### An admin's models and table (SDK 1.13.0)

From SDK 1.13.0 (CR-0063) an admin can add models and rules, read by ECore once at its start:
- **models:** `<id>.glb` files in the models folder (`settings/models/` by default). A file with a shipped id replaces that model. `ids()` gives the shipped ids, then the admin's new ones by name;
- **rules:** the folder's `models.json` ([`model-table.schema.json`](../../../model/schemas/model-table.schema.json)), each a `ModelTable.Rule(symbolSet, entity, identities, model)`. `entity` is a 2, 4 or 6-digit prefix, and `identities` the standard identities (digit 4, `0` to `6`), empty for any;
- **which wins:** `ModelTable.modelId(rules, symbol)` reads the admin's rules before the shipped table. The longest `entity` wins; at the same length a rule with identities wins over one without; then the first rule.

**Plugins see no difference:** `forSymbol` answers with the admin's model where a rule gives one. Keep asking the library, never the table or a file. A refused file or rule is simply not in the library; ECore's Monitor shows why.

## Testing

`FakePluginContext.models()` gives a [`FakeModelLibrary`](../../../server/plugin-sdk/testkit/src/main/java/dev/emcc/sdk/testkit/FakeModelLibrary.java), and each fake compute task's `models()` gives the same one ([testing.md](testing.md)).

- **By default** it has the four ids. Each model's full and coarse version is the same box of the model's size, in `Mesh`'s frame, one colour per model. `FakeModelLibrary.box(length, width, height, r, g, b)` builds such a box.
- **`glb(id)`** is a minimal valid GLB of the full mesh, in the file convention. The test kit has no GLB reader.
- **`forSymbol`** uses `ModelTable`, as ECore does.
- **`put(model)`** replaces or adds a model, with a GLB of its full mesh. Call it from the test before the code under test runs, since a compute task reads the library from its own thread.
- **`rules(List<ModelTable.Rule>)`** (SDK 1.13.0) sets an admin's rules, read before the shipped table as ECore reads them. A rule for a model the library lacks gives `null`, as in ECore:

  ```java
  ctx.models().put(new Model3d("bmp-2", mesh, mesh))
      .rules(List.of(new ModelTable.Rule("10", "1205", Set.of('6'), "bmp-2")));   // hostile armour
  ```

## Rules

- Copy a mesh's arrays once, when a task or worker starts, not per frame.
- Ask `forSymbol`, not `ModelTable`.
- Never read a model file yourself: plugins do no file I/O (R59 in [rules.md](rules.md)).

## See also

[ADR-0067](../../adr/0067-models-in-the-simulated-camera.md) · [CR-0059](../../change-requests/CR-0059-sdk-1-11-0-the-model-library.md) · [sdk-v1.md, SDK 1.11.0](../sdk-v1.md#sdk-1110-m10-cr-0059) · [workers.md](workers.md) · [testing.md](testing.md)
