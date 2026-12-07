package dev.emcc.ecore;

import dev.emcc.ecore.json.InvalidDocumentException;
import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.Problem;
import dev.emcc.ecore.live.LiveGateway;
import dev.emcc.ecore.persistence.ConfigStore;
import dev.emcc.ecore.persistence.ConfigStore.Config;
import dev.emcc.ecore.persistence.Configuration;
import dev.emcc.ecore.plugin.PluginHost;
import dev.emcc.ecore.plugin.PluginManifest;
import dev.emcc.ecore.plugin.PluginSettings;
import dev.emcc.ecore.plugin.PluginSettings.SkipReason;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.store.AreaSnapshot;
import dev.emcc.ecore.store.StoreMsg;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Layer;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * ADR-0065: an installation's settings exported to one JSON file and imported from one, by an admin.
 *
 * <p>The file ({@value #FORMAT}) holds what an admin set, not the defaults: each plugin's stored
 * settings with the plugin's version, the default look, the display defaults, each data type's
 * stored behaviour and the premade labels. Not the layers, the compute threads, {@code
 * settings/emcc.properties}, the credentials or any plugin's documents. No setting is secret.
 *
 * <p>The import's unit is one top-level setting, applied or skipped whole (point 2). Every unit is
 * decided with the checks a save uses, then everything applied is stored in one change of the
 * configuration, in the turn of {@link Configuration#change}: a leaf lock (rule C4), in which no
 * plugin code runs. The deliveries and live notices follow after it, as after a save. The report
 * lists each skipped unit and why, then the warnings: credentials and layers the applied settings
 * name that this installation lacks, and plugins of another version. The permission ({@code
 * settings.admin}) is the edge's to check, before anything else.
 */
public final class SettingsTransfer {

  private static final Logger LOG = LoggerFactory.getLogger(SettingsTransfer.class);

  /** The file's format, the one this version writes and reads. */
  public static final String FORMAT = "emcc-settings/1";
  static final String FORMAT_PREFIX = "emcc-settings/";
  static final int FORMAT_VERSION = 1;
  /** The deepest nesting of the file's arrays and objects (ADR-0065 point 4; the owner's A3). */
  public static final int MAX_DEPTH = 64;
  /** How long the layer warnings wait for the object store. */
  static final Duration LAYERS_TIMEOUT = Duration.ofSeconds(5);

  /** Where a unit is, as the report names it. */
  public static final String GENERAL = "General";
  public static final String DISPLAY = "Display";
  public static final String DATA_TYPES = "Data types";
  public static final String LABELING = "Labeling";

  /** A unit the import skipped: where (one of the names above or a plugin's id), the setting, why, and the details. */
  public record Skip(String where, String setting, SkipReason reason, String detail) {}

  /** The import's answer (ADR-0065 point 3): how many units were applied, the skipped ones, then the warnings. */
  public record Report(int applied, List<Skip> skipped, List<String> warnings) {
    public Report {
      skipped = List.copyOf(skipped);
      warnings = List.copyOf(warnings);
    }
  }

  /** A file refused whole: not a settings file, another or a newer format, or too deeply nested. */
  public static final class RefusedFile extends RuntimeException {
    private static final long serialVersionUID = 1L;

    RefusedFile(String message) {
      super(message, null, false, false);
    }
  }

  private final Configuration configuration;
  private final PluginHost plugins;
  private final LiveGateway live;
  private final WorkerHandle<StoreMsg> objectStore;
  private final ModelJson json;
  private final Clock clock;

  SettingsTransfer(Configuration configuration, PluginHost plugins, LiveGateway live, WorkerHandle<StoreMsg> objectStore,
      ModelJson json, Clock clock) {
    this.configuration = Objects.requireNonNull(configuration, "configuration");
    this.plugins = Objects.requireNonNull(plugins, "plugins");
    this.live = Objects.requireNonNull(live, "live");
    this.objectStore = Objects.requireNonNull(objectStore, "objectStore");
    this.json = Objects.requireNonNull(json, "json");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  // ---- Export -----------------------------------------------------------------------------------

  /**
   * The file: what an admin set, as stored.
   *
   * @param emcc the emcc version, as the edge knows it (the release's name and commit)
   */
  public JsonNode export(Map<String, String> emcc) {
    Config c = configuration.current();
    Map<String, JsonValue> file = new LinkedHashMap<>();
    file.put("format", JsonString.of(FORMAT));
    Map<String, JsonValue> version = new LinkedHashMap<>();
    new TreeMap<>(emcc).forEach((k, v) -> version.put(k, JsonString.of(v)));
    file.put("emcc", JsonObject.of(version));
    file.put("exported", JsonString.of(clock.instant().toString()));
    Map<String, String> versions = pluginVersions();
    Map<String, JsonValue> pluginsPart = new TreeMap<>();
    c.pluginSettings().forEach((id, values) -> {
      Map<String, JsonValue> entry = new LinkedHashMap<>();
      String v = versions.get(id);
      if (v != null) { // a plugin stored here but not installed has no version (the owner's A2)
        entry.put("version", JsonString.of(v));
      }
      entry.put("settings", values);
      pluginsPart.put(id, JsonObject.of(entry));
    });
    file.put("plugins", JsonObject.of(pluginsPart));
    if (c.defaultLook() != null) {
      file.put("general", JsonObject.of(Map.of("defaultLook", JsonString.of(c.defaultLook()))));
    }
    if (c.displayDefaults() != null) {
      file.put("display", c.displayDefaults());
    }
    Map<String, JsonValue> types = new TreeMap<>();
    c.dataTypes().forEach((id, b) -> types.put(id, behaviour(b)));
    file.put("dataTypes", JsonObject.of(types));
    if (c.labeling() != null) {
      file.put("labeling", c.labeling());
    }
    return json.toNode(JsonObject.of(file));
  }

  private static JsonObject behaviour(ConfigStore.Behaviour b) {
    Map<String, JsonValue> m = new LinkedHashMap<>();
    if (b.expiresAfterSeconds() != null) {
      m.put("expiresAfterSeconds", JsonNumber.of(b.expiresAfterSeconds().longValue()));
    }
    m.put("fadeWhenExpired", JsonBoolean.of(b.fadeWhenExpired()));
    if (b.removeAfterExpirySeconds() != null) {
      m.put("removeAfterExpirySeconds", JsonNumber.of(b.removeAfterExpirySeconds().longValue()));
    }
    return JsonObject.of(m);
  }

  // ---- Import -----------------------------------------------------------------------------------

  /**
   * Imports a file for the user {@code userId}, who has {@code settings.admin} (the edge checked it).
   *
   * @param text the file as sent; the edge has checked its size
   * @param labelPolicies each defined policy's classifications, for the premade labels' check
   * @throws RefusedFile for a file refused whole, before any unit is read
   */
  public Report importFile(String text, String userId, Map<String, List<String>> labelPolicies) {
    JsonNode file;
    try {
      file = json.parse(text, MAX_DEPTH);
    } catch (InvalidDocumentException e) {
      throw new RefusedFile("not a settings file: not JSON, or nested more than " + MAX_DEPTH + " deep");
    }
    JsonObject root = checkFormat(file);
    Decision[] decided = new Decision[1];
    Config before = configuration.current();
    // Decide-and-store in one turn of the configuration's leaf lock (ADR-0065 point 4); first a look, to store only when something applies.
    Decision first = decide(root, configuration.current(), labelPolicies);
    if (first.applied() > 0) {
      configuration.change(current -> {
        decided[0] = decide(root, current, labelPolicies); // again in the turn: no save comes between
        return decided[0].next();
      }, stored -> plugins.settings().importStored(decided[0].plugins()));
    } else {
      decided[0] = first; // nothing to store
    }
    Decision d = decided[0];
    // The deliveries and notices outside the lock, as after each save.
    plugins.settings().importDelivered(d.plugins(), userId);
    if (!d.next().dataTypes().equals(before.dataTypes())) {
      plugins.behavioursChanged();
    }
    if (!Objects.equals(d.next().displayDefaults(), before.displayDefaults())) {
      live.broadcast(() -> DisplaySettings.NOTICE);
    }
    if (!Objects.equals(d.next().labeling(), before.labeling())) {
      live.broadcast(() -> Labeling.NOTICE);
    }
    List<String> warnings = new ArrayList<>(versionNotes(root));
    warnings.addAll(namedButMissing(d.plugins()));
    Report report = new Report(d.applied(), d.skipped(), warnings);
    LOG.info("User {} imported settings: {} applied, {} skipped{}{}", userId, report.applied(), report.skipped().size(),
        report.skipped().stream().map(s -> "\n  skipped " + s.where() + " " + s.setting() + ": " + s.reason() + ", " + s.detail())
            .reduce("", String::concat),
        report.warnings().stream().map(w -> "\n  warning: " + w).reduce("", String::concat));
    return report;
  }

  /** The file's root, if it is a settings file of format 1; otherwise refused whole (ADR-0065 point 1). */
  private static JsonObject checkFormat(JsonNode file) {
    if (!(ModelJson.toJsonValue(file) instanceof JsonObject root) || !(root.get("format") instanceof JsonString format)
        || !format.value().startsWith(FORMAT_PREFIX)) {
      throw new RefusedFile("not an emcc settings file: it has no \"format\": \"" + FORMAT + "\"");
    }
    int number;
    try {
      number = Integer.parseInt(format.value().substring(FORMAT_PREFIX.length()));
    } catch (NumberFormatException e) {
      throw new RefusedFile("not an emcc settings file: its format is " + format.value());
    }
    if (number > FORMAT_VERSION) {
      throw new RefusedFile("the file is of a newer format (" + format.value() + ") than this emcc reads (" + FORMAT + ")");
    }
    if (number != FORMAT_VERSION) {
      throw new RefusedFile("not an emcc settings file: its format is " + format.value());
    }
    return root;
  }

  /** What the import does to {@code current}: the new configuration, the plugins' decisions, the skipped units. */
  private record Decision(Config next, List<PluginSettings.Imported> plugins, int applied, List<Skip> skipped) {}

  private Decision decide(JsonObject root, Config current, Map<String, List<String>> labelPolicies) {
    Config next = current;
    int applied = 0;
    List<Skip> skipped = new ArrayList<>();
    List<PluginSettings.Imported> decided = new ArrayList<>();
    for (Map.Entry<String, JsonObject> e : part(root, "plugins").entrySet()) {
      String id = e.getKey();
      if (!(e.getValue().get("settings") instanceof JsonObject values)) {
        skipped.add(new Skip(id, "settings", SkipReason.INVALID, "the file's entry has no settings object"));
        continue;
      }
      PluginSettings.Imported imported = plugins.settings().decideImport(id, values);
      if (imported == null) {
        new TreeSet<>(values.names()).forEach(name -> skipped.add(new Skip(id, name, SkipReason.NOT_INSTALLED,
            "the plugin " + id + " is not installed here")));
        continue;
      }
      imported.skipped().forEach(s -> skipped.add(new Skip(id, s.setting(), s.reason(), s.detail())));
      if (!imported.applied().isEmpty()) {
        decided.add(imported);
        next = next.withPluginSettings(id, imported.values());
        applied += imported.applied().size();
      }
    }
    if (root.get("general") instanceof JsonObject general && general.get("defaultLook") != null) {
      if (general.get("defaultLook") instanceof JsonString look && InstallationLook.LOOKS.contains(look.value())) {
        next = next.withDefaultLook(look.value());
        applied++;
      } else {
        skipped.add(new Skip(GENERAL, "defaultLook", SkipReason.INVALID,
            "the default look is one of " + String.join(", ", InstallationLook.LOOKS)));
      }
    }
    if (root.get("display") instanceof JsonValue display) {
      String problem = DisplaySettings.problem(json.toNode(display));
      if (problem == null && display instanceof JsonObject defaults) {
        next = next.withDisplayDefaults(defaults);
        applied++;
      } else {
        skipped.add(new Skip(DISPLAY, "display defaults", SkipReason.INVALID, problem == null ? "not an object" : problem));
      }
    }
    for (Map.Entry<String, JsonObject> e : part(root, "dataTypes").entrySet()) {
      if (!plugins.hasDataType(e.getKey())) {
        skipped.add(new Skip(DATA_TYPES, e.getKey(), SkipReason.NOT_INSTALLED, "no plugin here declares the data type " + e.getKey()));
        continue;
      }
      List<Problem> problems = new ArrayList<>();
      ConfigStore.Behaviour b = PluginHost.behaviourOf(e.getValue(), problems);
      if (b == null) {
        skipped.add(new Skip(DATA_TYPES, e.getKey(), SkipReason.INVALID, Problem.summary(problems)));
      } else {
        next = next.withBehaviour(e.getKey(), b);
        applied++;
      }
    }
    if (root.get("labeling") instanceof JsonValue labeling) {
      List<Problem> problems = Labeling.problems(json.toNode(labeling), labelPolicies);
      if (problems.isEmpty() && labeling instanceof JsonObject premade) {
        next = next.withLabeling(premade);
        applied++;
      } else {
        skipped.add(new Skip(LABELING, "premade labels", SkipReason.REFUSED, Problem.summary(problems)));
      }
    }
    return new Decision(next, List.copyOf(decided), applied, skipped);
  }

  /** A part of the file whose members are objects by name; a member that is not an object is left out. */
  private static Map<String, JsonObject> part(JsonObject root, String name) {
    Map<String, JsonObject> out = new TreeMap<>();
    if (root.get(name) instanceof JsonObject part) {
      part.members().forEach((k, v) -> {
        if (v instanceof JsonObject o) {
          out.put(k, o);
        }
      });
    }
    return out;
  }

  // ---- Warnings ---------------------------------------------------------------------------------

  private Map<String, String> pluginVersions() {
    Map<String, String> versions = new TreeMap<>();
    for (PluginHost.PluginInfo p : plugins.plugins()) {
      PluginManifest m = p.manifest();
      if (m != null) {
        versions.put(p.id(), m.version());
      }
    }
    return versions;
  }

  /** A note for each installed plugin whose version differs from the file's: the schema check decides. */
  private List<String> versionNotes(JsonObject root) {
    Map<String, String> installed = pluginVersions();
    List<String> notes = new ArrayList<>();
    part(root, "plugins").forEach((id, entry) -> {
      String here = installed.get(id);
      if (here != null && entry.get("version") instanceof JsonString from && !from.value().equals(here)) {
        notes.add("plugin " + id + ": the file is from version " + from.value() + ", this installation has " + here);
      }
    });
    return notes;
  }

  /** The TLS credentials and layers the applied units name and this installation lacks (ADR-0065 point 3). */
  private List<String> namedButMissing(List<PluginSettings.Imported> imported) {
    List<Named> named = new ArrayList<>();
    for (PluginSettings.Imported i : imported) {
      PluginSettings.View view = plugins.settings().view(i.pluginId());
      JsonNode schema = view == null ? null : view.schema();
      if (schema == null) {
        continue;
      }
      JsonNode values = json.toNode(i.values());
      for (String unit : i.applied()) {
        JsonNode property = schema.path("properties").path(unit);
        walk(i.pluginId(), schema, property, values.get(unit), "/" + unit, named);
      }
    }
    List<String> warnings = new ArrayList<>();
    Set<String> credentials = plugins.tlsCredentials().keySet();
    List<Named> layers = new ArrayList<>();
    for (Named n : named) {
      if (n.credential() && !credentials.contains(n.value())) {
        warnings.add("plugin " + n.pluginId() + ", " + n.at() + ": the TLS credential \"" + n.value()
            + "\" is not in settings/credentials/ here");
      } else if (!n.credential()) {
        layers.add(n);
      }
    }
    if (!layers.isEmpty()) {
      warnings.addAll(missingLayers(layers));
    }
    return warnings;
  }

  /** A credential's name, or a picked layer's id (with the name it was picked under), at a place in a plugin's settings. */
  private record Named(String pluginId, String at, boolean credential, String value, String name) {}

  /** Walks a value with its schema: objects' properties, arrays' items, local {@code $ref}s. */
  private static void walk(String pluginId, JsonNode root, JsonNode schema, @Nullable JsonNode value, String at, List<Named> out) {
    if (value == null || value.isNull()) {
      return;
    }
    JsonNode s = resolve(root, schema, 0);
    String kind = s.path("x-emc2").path("kind").asString("");
    if (kind.equals("tls-credential")) {
      if (value.isString() && !value.stringValue().isEmpty()) {
        out.add(new Named(pluginId, at, true, value.stringValue(), ""));
      }
      return;
    }
    if (kind.equals("layer")) {
      layerPick(pluginId, at, value, out);
      return;
    }
    if (kind.equals("layers") && value.isArray()) {
      for (int i = 0; i < value.size(); i++) {
        layerPick(pluginId, at + "/" + i, value.get(i), out);
      }
      return;
    }
    if (value.isObject()) {
      for (String name : value.propertyNames()) {
        JsonNode p = s.path("properties").path(name);
        if (!p.isMissingNode()) {
          walk(pluginId, root, p, value.get(name), at + "/" + name, out);
        }
      }
    } else if (value.isArray() && s.has("items")) {
      for (int i = 0; i < value.size(); i++) {
        walk(pluginId, root, s.get("items"), value.get(i), at + "/" + i, out);
      }
    }
  }

  private static void layerPick(String pluginId, String at, JsonNode value, List<Named> out) {
    if (value.isObject() && value.path("id").isString()) {
      out.add(new Named(pluginId, at, false, value.path("id").stringValue(), value.path("name").asString("")));
    }
  }

  /** A local {@code $ref} ({@code #/$defs/...}) followed, at most a few times. */
  private static JsonNode resolve(JsonNode root, JsonNode schema, int depth) {
    JsonNode ref = schema.get("$ref");
    if (ref == null || !ref.isString() || !ref.stringValue().startsWith("#/") || depth > 8) {
      return schema;
    }
    return resolve(root, root.at(ref.stringValue().substring(1)), depth + 1);
  }

  /** The picked layers whose id this installation lacks, each saying whether a layer of its name exists here. */
  private List<String> missingLayers(List<Named> picks) {
    FutureReply<AreaSnapshot> reply = new FutureReply<>();
    objectStore.send(new StoreMsg.GetArea(null, false, null, reply));
    AreaSnapshot snapshot = reply.await(LAYERS_TIMEOUT);
    if (snapshot == null) {
      return List.of("the layers the settings name could not be checked: the object store did not answer");
    }
    Set<String> ids = new TreeSet<>();
    Set<String> names = new TreeSet<>();
    for (Layer l : snapshot.layers()) {
      ids.add(l.id().toString());
      names.add(l.content().name());
    }
    List<String> out = new ArrayList<>();
    for (Named p : picks) {
      if (!ids.contains(p.value())) {
        out.add("plugin " + p.pluginId() + ", " + p.at() + ": the layer " + p.value() + (p.name().isEmpty() ? "" : " (\"" + p.name() + "\")")
            + " is not here" + (names.contains(p.name()) ? "; a layer of that name is: choose it in the form" : ""));
      }
    }
    return out;
  }
}
