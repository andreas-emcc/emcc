# ADR-0074: Layer files: a whole layer exported to JSON checked by the data model, and imported as a copy or with its ids

- Status: **Accepted** (owner, AST A, 2026-12-10; proposed by the ACA the same day), for M12. After the owner's AQR A, AQS A, AQT C and AQU A (2026-12-08, in the MCA's session) and ASM A to ASQ A (2026-12-10, in the ACA's session). The options are in `docs/architecture/m12-wall-history-layers.md`, Part C.
- Date: 2026-12-10
- Deciders: Owner (advised by the ACA)
- **Amends ADR-0007** (blind forwarding), narrowly: **ECore's own import path**, never a plugin or a browser request, writes other plugins' namespaces, as the whole object from a layer file (point 6). CLAUDE.md's rule for plugins, "write only your own plugin's namespace", is unchanged. ADR-0007 is amended in place (2026-12-10).
- Extends: ADR-0005 and ADR-0018 (changes through the single writer; the requester chooses the id), ADR-0020 (clearance, when built), ADR-0039 (workspaces' rights), ADR-0042 (locked layers), ADR-0051 (relations).

## Context
The owner wants a whole layer exported from the View workspace to a file that another emcc imports (2026-12-08):
- **the file:** the layer's own data and all its objects, each with everything the server holds: the general data, each plugin's data under its namespace, and a reserved part for user annotations;
- **AQR A:** JSON checked by a schema in the data model;
- **AQS A:** an emcc with other plugins warns about the differences, and keeps the data of plugins it lacks untouched;
- **AQT C:** the import asks each time: a copy with new ids, or the ids kept so that importing again updates the layer. Links inside the file are kept either way;
- **AQU A:** the current state only.

Today:
- **no export schema exists;**
- **ids:** the requester chooses an object's id, and a create of an existing id is refused;
- **namespaces:** an update writes only the requester's namespace, and undeclared data types, relation kinds and field sets are refused, except when stored data is loaded;
- **labels are cosmetic,** since ADR-0020's clearance is not built;
- **the other exports:** the settings export (ADR-0065) leaves layers out; the simulator's scenario has its own format with new ids always; NVG is for other systems and lossy.

## Decision
1. **The file:** `emcc-layer`, format version 1, checked by `layer-file.schema.json` in the data model, from 1.14.0. It holds:
   - the format, the data model it was written with, and the time of the export;
   - **the plugins:** each namespace present, with the exporter's plugin version;
   - **the highest classification** per labelling policy, over the layer and its objects;
   - **the layer:** its id and its content, with its extensions;
   - **the objects:** each with its id, its `meta` (`created`, `modified`, `externalRef`) and its whole content, every namespace included;
   - **`annotations`,** reserved per object. Format 1 writes an empty list. An import counts any it finds, warns and keeps none; a later format defines them.

   **The schema requires what the data model requires:** a `label` on the layer and on every object, and an object's `type`, `dataType`, `dataSource`, `layerId` and `geometry`, by reference to the layer and object schemas. So a file without them fails the check and never reaches the store.

   Versions are not carried, since the importing store counts its own. A newer format version is refused whole.
2. **Export** (ASM A):
   - **the right:** the right to see the layer, its workspace's view right. Others get "not found";
   - **the state:** the store's current state at one moment, unsaved moves included;
   - **the file** is streamed as `<layer name>.emcc-layer.json`;
   - **the log:** each export is logged with the user, the layer, the count and the highest classification.
3. **Import, checked whole before anything is applied:**
   - **the check:** the upload is checked against the schema. A file with an invalid object is refused whole, with the first 100 problems. The preview gives:
     - the counts and the highest classification;
     - the warnings: plugins not installed, plugin versions that differ, undeclared data types, relation kinds and field sets, and annotations;
     - for "ids kept", what would be new, changed and removed;
   - **the apply:** the user chooses the mode each time (AQT C). ECore applies it as a job that the dialog polls.
4. **A copy:**
   - new ids for the layer and every object, with relations inside the file remapped;
   - relations to objects outside the file kept as they are;
   - `externalRef` dropped and counted, since it must be unique.
5. **Ids kept:**
   - the layer is created if absent;
   - if present, it must be in the target workspace, unlocked and editable by the user;
   - objects are created or set to the file's content;
   - **the layer's objects that the file lacks are deleted** (ASN A), and the preview shows the counts first;
   - an id that belongs to an object of another layer refuses the import whole. The refusal lists such ids only where the user may see their layers, and otherwise gives their count alone (ADR-0039).
6. **Through the single writer** (ADR-0005):
   - every change is an ordinary change event, with the importing user in `by`, in batches, so that live traffic goes on;
   - **ECore's import path alone** writes every namespace, also on an update (AQS A). This is the amendment of ADR-0007: the file is the whole object, as stored data is at a start, and ECore restores it as it was; no plugin's namespace is written by another plugin;
   - **it alone accepts undeclared data types, relation kinds and field sets,** with the warning (ASO A), as when stored data is loaded. No plugin or browser request can do either;
   - a layer marked locked in the file is locked after its objects;
   - a store that refuses midway (e.g. `STORE_UNAVAILABLE`) stops the job, which reports how far it got. Importing again with the ids kept completes it.
7. **The workspace:** an import goes into the workspace it is started from (View in M12), whatever the file's `workspace` says. Creating needs that workspace's rights to edit layers and objects.
8. **Labels** (ASQ A):
   - kept as in the file;
   - the dialogs show the highest classification before going on;
   - **when ADR-0020's clearance is built,** the import refuses objects the user is not cleared for, and the export leaves them out.
9. **The limits** (ECore's settings; the CDA names them):
   - a file of at most 64 MiB and 100 000 objects;
   - one import at a time per user, two on the server;
   - the JSON's depth checked;
   - the upload refused past its size before it is read;
   - the import checks the request's origin, as the settings import does.
10. **The commands** (ASP A):
    - "Export layer…" in the layer panel's menu for a layer, and "Import layer…" in its toolbar;
    - the dialogs are the shell's, opened through two web SDK 1.14.0 calls.
11. **The others stay apart:** the settings export keeps leaving layers out; the simulator's scenario keeps its format in M12; NVG stays the format for other systems.

## Alternatives considered
- **XML** (AQR's other option): the owner chose JSON with a schema.
- **The import through ordinary change requests from the browser,** as the scenario does: an update would drop other namespaces, and undeclared types would be refused, breaking AQS A.
- **A permission of the export's own** (ASM B): the user can already see every object, and NVG and the scenario need no more.
- **Keeping objects the file lacks** (ASN B): importing again would not make the layer as the file.
- **Leaving undeclared types out** (ASO B): data would be lost on its way through an emcc without the plugin.
- **Settings › Layers only** (ASP B): away from where users work with layers.
- **An admin's import ceiling** (ASQ B): labels restrict nothing yet, and ADR-0020 is the place for clearance.
- **The scenario's format for layers:** it always renumbers and carries the simulator's part.

## Consequences
- **PDA:**
  - in the second CR for 1.14.0: `layer-file.schema.json` with its examples and tests, and the two dialog calls;
  - the `layer-panel` brief.
- **CDA:**
  - the export and the two-step import's endpoints, and the job;
  - ECore's import path in the object store;
  - the shell's two dialogs;
  - the limits, the logs and the settings.
- **PCA-layer-panel:** the two commands.
- **ACA:** ADR-0007 amended in place when this is accepted: ECore's import path as the one writer of other plugins' namespaces besides their owners.
- **SRA:** the import as untrusted input: size, depth, schema, the import path's two exceptions, and the jobs per user.
- **ITA:**
  - a layer with two plugins' namespaces exported, then imported as a copy and with the ids kept, into an emcc without one of the plugins, and exported again unchanged;
  - re-import removing an object;
  - a point where latitude ≠ longitude unchanged.
- **UDA:** the User Manual's export and import; the Administrators Manual's limits.
