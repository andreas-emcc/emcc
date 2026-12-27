# Settings

A plugin's settings are one JSON object, declared as a JSON Schema in the manifest's `settings`. Users with `settings.admin` change them at run time in the plugin's entry of the Settings workspace; ECore validates the values against the schema, stores them and gives them to both parts of the plugin, which apply them without a restart. The Settings workspace shows a form generated from the schema; a plugin whose settings need more shows its own panel instead.

## Server part (Java)

`PluginContext` ([`PluginContext.java`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/PluginContext.java)):

| Call | What it gives |
|---|---|
| `settings()` | The **current** settings as a `JsonObject`: the configured values, validated, with the schema's defaults for what is not configured (filled in as "Defaults for absent settings" below says). An immutable snapshot; call it again for the values valid now. |
| `subscribeSettings(target, toMessage)` | After each accepted change, the complete new settings to the worker `target`, converted by `toMessage` (pure and non-blocking, run in that worker). Always delivered, whatever the mailbox's overflow policy; when several are undelivered, only the latest is kept. Returns a `Cancellable`. |

**A hidden field comes without its value** (from M11, owner ALR A): ECore drops the value of a field its form hides (`x-emc2.visibleWhen` false, [manifest.md](manifest.md#hint-visiblewhen)) at the start, at every save and at a settings import, before it checks the rest, so the plugin gets the field as if it were never set. A value needed in some cases only is required for those cases by the schema's own `if`/`then`. A field greyed by `enabledWhen` keeps its value.

The plugin is not restarted. It applies a change itself, e.g. by stopping the connection tasks of removed links and starting those of new ones.

Settings are JSON values ([`dev.emcc.sdk.json`](../../../server/plugin-sdk/api/src/main/java/dev/emcc/sdk/json/JsonObject.java)): `JsonValue` is one of `JsonObject`, `JsonArray`, `JsonString`, `JsonNumber`, `JsonBoolean` and `JsonNull`. `JsonObject` has `get(name)` (or `null`), `has`, and `getString`, `getNumber`, `getBoolean`, `getObject`, which fail when the member is missing or of another type. `JsonNumber` keeps the exact text and gives `bigDecimalValue()`, `doubleValue()` and `longValueExact()`. A picked layer reads with `LayerChoice.from(value)` or `LayerChoice.list(value)`.

```java
public void init(PluginContext context) {
  feed = context.workers().spawn(WorkerSpec.of("feed", FeedMsg.class, FeedWorker::new));
  context.subscribeSettings(feed, FeedMsg.SettingsChanged::new);
}

// in FeedWorker, on FeedMsg.SettingsChanged(JsonObject settings):
String greeting = settings.getString("greeting");
long idle = settings.getNumber("idleSeconds").longValueExact();
```

## Web part (TypeScript)

`ctx.settings` ([`context.ts`](../../../web/plugin-sdk/src/context.ts)) is the plugin's current settings, a `Settings` object (`{ [name]: JsonValue }`). It is replaced as a whole after each accepted change, and `ctx.onSettingsChange(listener)` is called with the complete new settings; it returns an `Unsubscribe`.

```ts
const read = (s: Settings) => (typeof s['greeting'] === 'string' ? s['greeting'] : '');
let greeting = read(ctx.settings);
ctx.onSettingsChange((s) => { greeting = read(s); redraw(); });
```

### The generated form

The Settings workspace builds the plugin's form from its schema: each property's `title`, `description`, type, `enum` and `default`, and the `x-emc2` annotations (the hints): groups, a hint line, field width and unit, tables of items with a side form whose cells show what the form shows, conditions that hide a field (from SDK 1.11.0 on several fields, `allOf` and `anyOf`), the layer, colour and TLS credential pickers, and from SDK 1.10.0 a group's presets and a field the plugin draws. The hints are annotations only: they never change validation, and a schema without them still gets a form. The schema and every hint are in [manifest.md](manifest.md#settings) and its [hints section](manifest.md#settings-hints). [`settings-form.ts`](../../../web/plugin-sdk/src/settings-form.ts) holds the rules the shell uses to read them, as functions (`fieldHint`, `fieldWidth`, `formSections`, `itemTableColumns` and `itemCell` (1.11.0; `itemColumns` before), `itemName`, `itemId`, `matchingPreset`, `applyPreset`, `settingsField`, `settingsConditionHolds` (1.11.0), `settingsConditionProblem` (1.12.0): why the form cannot use a condition, in the hints check's words), and `settingsHintsProblem(schema)`, which finds the first wrong `x-emc2` annotation.

### Presets (SDK 1.10.0)

A group of related fields may offer named sets of values, e.g. "Low-bandwidth downlink" and "HD" for a link's frame size, rate and bitrate: `presets` on the group ([manifest.md](manifest.md#hint-presets)). The form shows a Preset drop-down with them and Custom.

- **Nothing new is stored.** The form shows the first preset whose values all equal the fields' (`matchingPreset`), else Custom. The server part reads the fields as always.
- Choosing a preset sets its fields in the draft (`applyPreset`), saved as any other change; while it is shown, its fields are hidden. Custom shows every field and changes nothing.
- Declare `sdkVersion` `^1.10.0`.

### A field the plugin draws (SDK 1.10.0)

When one field needs more than the form can draw, e.g. a WMS address with a capabilities button and the layer list from the answer, mark that property with `"x-emc2": { "field": "wms-source" }` and register a component for the name; the rest of the form stays generated.

```ts
const off = ctx.ui.addSettingsField({ name: 'wms-source', component: WmsSource });
function WmsSource({ value, onChange, siblings }: SettingsFieldProps) { /* draw, then onChange(newValue) */ }
```

- The component gets `value` (the draft's), `onChange(value)` and `siblings` (the other values of the same object, a list item's for a field in a list item), and nothing else. The shell frames it with the property's title, hint and description, and honours `visibleWhen` and `groups`; `enabledWhen` is not allowed on it.
- The title shows once: a component built of the SDK's `TextField`, `Select`, `ColorField` or `Slider` passes `hideLabel`, so their label stays for screen readers but is not shown (CR-0056 addendum).
- The property keeps its schema, and ECore validates the value at save. Without the component, or when it throws, the form draws the field as generated, so the setting can always be edited.
- Data from the plugin's server part comes from its own endpoints under `ctx.serverBase`, which require `settings.admin`. Such an endpoint never takes a host from the request: it calls out with the **saved** settings, so the address is saved before it is tried, and it names a list item by its stable id (`item.id`).
- Declare `sdkVersion` `^1.10.0`.

### The texts rule

Every setting explains itself. `settingsTextProblem(schema)` returns the first one that does not, as `"<JSON pointer>: <problem>"`, or `null`:
- every property the form shows has a `title` of 1 to 64 characters (`TITLE_MAX`) and a `description` of 1 to 512 (`DESCRIPTION_MAX`), at every depth, inside an array's `items` too;
- every group in `x-emc2.groups` has a `description`;
- exempt are the property an `item.id` names (the form never shows it) and the properties inside a field with an `x-emc2` `kind` (a picked layer's `id` and `name`), which the form draws as one field.

It is a build rule: the template's manifest test calls it, so each plugin's build checks it. ECore and the shell do not; a plugin without the texts still loads, and the form shows the property's key.

### The plugin's own settings panel

When the generated form cannot do the job, e.g. lists of layers fetched from a server, the plugin shows its own panel in its Settings entry instead:

```ts
const off = ctx.ui.setSettingsPanel({ component: MySettingsPanel });   // off() brings the form back
```

- A second call replaces the first. The shell shows the panel only to users with `settings.admin`, in its own frame, and keeps it mounted while the page lives, so unsaved values survive switching entries.
- The panel gets `SettingsPanelProps`: `values` (the saved settings, with the schema's defaults filled in), `save(values)` and `markUnsaved(unsaved)`.
- **`values` carry the schema's defaults** for absent settings, as `ctx.settings` does ("Defaults for absent settings" below; owner AVQ A). **Never save them back whole:** a panel that did would store copies of the defaults, so the setting would no longer follow the plugin's default after an update, and the shell's form would show it as set. Save what the admin changed in the panel; leave out a setting the admin did not touch whose value equals its schema default. Giving panels the stored values themselves is proposed for M13.
- `save` saves the **whole** settings. ECore validates them and checks `settings.admin`; the answer is `{ ok: true, values }` or `{ ok: false, problems }`, each problem a `path` (a JSON Pointer) and a `problem` text, to show at its field. `save` rejects only on a transport failure or a refused permission.
- Another admin's save arrives as new `values`, also while the panel has unsaved changes. Then do as the form does: keep the edits, say that someone else changed the settings, and offer "Take their values".
- Data from the plugin's own server part comes from its own endpoints under `ctx.serverBase`, which require `settings.admin` ([connections.md](connections.md)).

The schema still defines, validates and defaults the settings.

### No secrets in settings

A plugin's settings reach **every logged-in user's browser** (`ctx.settings`). A settings schema never holds a password, token, key or certificate. Secrets live in the server's local configuration, outside the settings, and a setting names them only.

### The TLS credential field

A string setting with `"x-emc2": { "kind": "tls-credential" }` (without `enum` or `pattern`) names one of the TLS credentials in the server's local configuration. The form lists the names ECore has; an empty value means the credential named like the link. The server part passes the name to `TaskContext.tls(name)` or `sslContext(name)` in a connection task and never sees the key material ([connections.md](connections.md), [ADR-0062](../../adr/0062-tls-credentials-for-connection-tasks.md)).

## In the manifest

- [`settings`](manifest.md#settings): the JSON Schema (draft 2020-12) of an object, with a default for every setting.
- Other fields point into the settings with a JSON Pointer: `connections[].settings` (the links), `folders[].setting` (a folder's path), `dataTypes[].fadeSetting` (a stepped fade, [map.md](map.md)) and `relationKinds[].line.strokeColorSetting` (a line's colour).

## Rules

- **Defaults for absent settings** (CR-0065 part 1, owner ARI A and ARJ A; ECore from M11, in the Javadoc and JSDoc from SDK 1.14.0): ECore gives a plugin's current settings, in `settings()`, `subscribeSettings`, `ctx.settings`, `onSettingsChange` and the shell's resolved fades and line colours, as the stored values with each absent property that has a `default` in the schema given that default:
  - in the settings object and, at any depth, in every object present and every object item of an array;
  - only a property's own `default`: an absent object without one stays absent, and nothing inside it is filled;
  - not a field that the form hides (`x-emc2.visibleWhen`), which stays dropped (M11's C5), and nothing inside a field with a `$ref`;
  - if the filled values do not match the schema, the plugin gets the stored values unfilled, and ECore logs a warning naming the paths.

  The stored values, the settings view (`GET /api/settings/plugins/{id}`, so the form still says "the plugin's default"), the export and `PUT`'s answer stay as stored. So "Use the default" in the form gives the plugin its schema's default, a stepped fade included. The test kits give what a test passes, unfilled: a test that wants ECore's view passes the filled values.
- Every setting has a `default`, so the plugin works with its defaults alone. Two kinds may have none, since a manifest cannot know them: a picked layer (absent means none picked) and a link's highest classification (absent means the server's default label).
- Every setting has a `title` and a `description`, and every group a `description` (the texts rule; [ADR-0060](../../adr/0060-settings-and-credentials-files.md)).
- Never put a secret in the settings: they reach every browser. Name a TLS credential instead.
- A host, port, path or URL a plugin connects to or reads comes from its settings, which only an admin sets, never from a browser request, a message or an object's data ([ADR-0030](../../adr/0030-offline-first-configurable-hosts.md)).
- Apply a change without a restart: `subscribeSettings` on the server, `onSettingsChange` in the browser.
- Validate a value where you read it and report a bad one in the plugin's status ([monitor.md](monitor.md)). Ignore the value of a field its condition hides: the form keeps it, and validation does not change.
- Use an own settings panel only when the form cannot do the job; it saves the whole settings, never the filled defaults back ("The plugin's own settings panel" above). For one field the form cannot draw, draw that field instead (`x-emc2.field`).
- An endpoint behind a drawn field calls out only with the saved settings, never with a host from its request; so does one behind a panel, by the same rule ([ADR-0030](../../adr/0030-offline-first-configurable-hosts.md)).

### Across releases

SDK 1.14.0 (CR-0069, owner AVG A; [ADR-0076](../../adr/0076-upgrading-an-installed-release.md) point 4).
- **The rule:** a release keeps the previous release's stored settings valid. It adds only optional keys with defaults and never tightens a stored shape: no key renamed or newly required, no nested object closed, no enum or range narrowed. ECore checks the stored settings against the new manifest at the start; on a mismatch the plugin gets **all** its defaults, and the upgrade tool's dry run stops.
- **The hook,** for a release that must change a shape: the entry class implements `dev.emcc.sdk.SettingsUpgrade` beside `Plugin`:

  ```java
  public final class AcmePlugin implements Plugin, SettingsUpgrade {
    @Override
    public JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion) {
      return storedVersion != null && AcmeVersions.atLeast(storedVersion, "2.0.0") ? stored : AcmeLinks.renameHostToAddress(stored);
    }
  }
  ```

  - **When:** ECore keeps the plugin's version beside its stored settings, and calls the hook once at the start, **before `init`** and before its check, when the plugin has stored settings and that version differs from the manifest's or is absent (`storedVersion` `null`: stored before 1.14.0's ECore, so at the first M12 start).
  - **How:** on the plugin host's thread that calls `init`, within its 5 s budget. A **pure function**: no I/O, no threads, no locks, no SDK service; it gets no context.
  - **Its result:** values that pass the schema are stored with the new version. **A failure** (it throws, returns `null`, runs past the budget, or the values fail) keeps the stored values and version, the plugin starts as without a hook, ECore logs the reason, and the plugin is DEGRADED with `settings hook failed: <reason>` until an admin saves its settings. The upgrade tool's dry run stops on it.
  - **Not called** for an admin's save or a settings import.
- **Tests** (test kit): `SettingsUpgrades.run(entry, stored, storedVersion)` runs the hook as ECore does (an entry without it gives `stored`); `SettingsUpgrades.problem(pluginJson, values)` checks values against the manifest's settings schema (`PayloadCheck`'s subset; ECore checks the whole schema). The template's `PreviousReleaseSettingsTest` loads `previous-release-settings.json` through both: refresh it at each release.

## Testing

Java ([`FakePluginContext`](../../../server/plugin-sdk/testkit/src/main/java/dev/emcc/sdk/testkit/FakePluginContext.java)):

```java
var settings = (JsonObject) TestJson.parse("{\"greeting\":\"Hi\",\"idleSeconds\":120}");
var ctx = FakePluginContext.builder("my-plugin").settings(settings).build();
plugin.init(ctx);
plugin.start();
ctx.changeSettings(settings.with("greeting", JsonString.of("Hello")));   // settings() and every subscriber
ctx.runUntilIdle();
```

Web ([`testing`](../../../web/plugin-sdk/src/testing/index.ts)):

```ts
const ctx = createFakeContext({ pluginId: 'my-plugin', settings: { greeting: 'Hi' } });
await plugin.activate(ctx);
ctx.changeSettings({ greeting: 'Hello' });            // ctx.settings and every onSettingsChange listener
render(<ctx.settingsPanel!.component {...ctx.settingsPanelProps()} />);   // the own panel, if any
const Field = ctx.settingsFields.get('wms-source')!.component;            // a drawn field (1.10.0)
render(<Field {...ctx.settingsFieldProps('wms-source', { value: { url: 'https://wms.example/wms' } })} />);
```

- `settingsPanel`, `settingsPanelProps()`, `settingsSaves` and `settingsPanelUnsaved` drive and check an own panel; the `saveSettings` option sets ECore's answer, and `save` rejects for a user without `settings.admin`.
- `settingsFields`, `settingsFieldProps(name, { value?, siblings? })` and `settingsFieldChanges` (every `onChange`, with the name) drive and check a drawn field.
- The manifest guard, kept from the template: `manifestProblem(manifest)` from `@emc2/plugin-sdk/build`, `settingsTextProblem(manifest.settings)` and `settingsHintsProblem(manifest.settings)` each expect `null` ([testing.md](testing.md)).

## See also

- [manifest.md](manifest.md#settings): the schema and every hint
- [connections.md](connections.md): links from settings, TLS credentials
- [monitor.md](monitor.md): reporting a bad value
- [panels-and-workspaces.md](panels-and-workspaces.md): the shell's panels
