package dev.emcc.ecore.plugin;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.json.Problem;
import dev.emcc.ecore.persistence.ConfigStore;
import dev.emcc.ecore.persistence.Configuration;
import dev.emcc.ecore.runtime.WorkerHandle;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Cancellable;
import dev.emcc.sdk.Permissions;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonObject;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * The plugins' current settings (SDK v1 design, "Settings at runtime"). A plugin's settings are the
 * values a user with {@code settings.admin} configured, validated against the plugin's settings
 * schema, or its manifest's defaults until then. They are replaced as a whole; a plugin is never
 * restarted for a change.
 *
 * <ul>
 *   <li>{@link #current} may be called from any thread (a plugin's {@code settings()}).
 *   <li>Subscribers ({@code subscribeSettings}) get the complete settings after each accepted
 *       change. Those messages are always delivered; when several wait undelivered, the worker gets
 *       the latest values, so it always ends with the current ones.
 *   <li>Stored values that no longer match the schema (e.g. after a plugin update) are not used:
 *       the plugin gets its defaults, and an error is logged.
 *   <li>SDK 1.8.0 (CR-0047 F2): every item of a list that declares {@code x-emc2.item.id} has an
 *       id. ECore fills in a missing one ({@link SettingsItemIds}) at load and at every change,
 *       before it validates, and stores the result; a change with two items of one id in a list is
 *       refused, and at load the second of a pair gets a new id.
 *   <li>Owner ALR A (M11 C5): the value of a field that the form hides ({@code x-emc2.visibleWhen},
 *       {@link HiddenSettings}) is dropped at load, at every change and at an import, after the ids
 *       and before it validates; at load the result is stored, and what was dropped is logged.
 *   <li>CR-0065 part 1: the plugin ({@code settings()}, {@code subscribeSettings}) and the browsers ({@code GET
 *       /api/plugins}, the settings notices) get the stored values with the schema's defaults for absent values
 *       ({@link SettingsDefaults}); the settings view, the export, the import and a save's answer keep the stored values.
 *       Filled values that do not match the schema are not given: a warning is logged and the stored values are.
 * </ul>
 */
public final class PluginSettings {

  private static final Logger LOG = LoggerFactory.getLogger(PluginSettings.class);

  /** The outcome of {@link #change}. */
  public sealed interface Change {
    /** Stored and delivered: the plugin's new settings. */
    record Applied(JsonObject values) implements Change {}

    /** The values do not match the plugin's settings schema; nothing changed. */
    record Refused(List<Problem> problems) implements Change {}

    /** The user lacks {@code settings.admin}. */
    record Forbidden(String reason) implements Change {}

    /** No loaded plugin has this id. */
    record NotFound(String pluginId) implements Change {}
  }

  /** What the settings view shows of a plugin: its schema (null if it has no settings) and values. */
  public record View(@Nullable JsonNode schema, JsonObject values) {}

  private final WorkerRuntime runtime;
  private final Configuration configuration;
  private final ModelJson json;
  private final Map<String, Registered> plugins = new ConcurrentHashMap<>();
  private final List<BiConsumer<String, JsonObject>> listeners = new CopyOnWriteArrayList<>();

  private static final class Registered {
    final @Nullable SettingsSchema schema;
    /** CR-0069 part 4: the plugin's manifest version, stored with its settings. */
    final String version;
    /** The values as stored: the settings view, the export and the import. */
    volatile JsonObject current;
    /** CR-0065 part 1: what the plugin and the browsers get, {@link #current} with the schema's defaults filled in. */
    volatile JsonObject effective;
    final List<Subscription<?>> subscriptions = new CopyOnWriteArrayList<>();

    Registered(@Nullable SettingsSchema schema, String version, JsonObject current, JsonObject effective) {
      this.schema = schema;
      this.version = version;
      this.current = current;
      this.effective = effective;
    }

    void set(JsonObject current, JsonObject effective) {
      this.effective = effective; // a reader of effective never sees one older than current
      this.current = current;
    }
  }

  PluginSettings(WorkerRuntime runtime, Configuration configuration, ModelJson json) {
    this.runtime = runtime;
    this.configuration = configuration;
    this.json = json;
  }

  /**
   * CR-0069 part 4: the stored settings and the version that stored them, if the plugin's settings hook is due at this
   * start ({@link SettingsHook#due}); null otherwise.
   */
  SettingsHook.@Nullable Due due(PluginManifest manifest) {
    ConfigStore.Config c = configuration.current();
    JsonObject stored = c.pluginSettings().get(manifest.id());
    String storedVersion = c.pluginSettingsVersions().get(manifest.id());
    return stored != null && SettingsHook.due(stored, storedVersion, manifest.version())
        ? new SettingsHook.Due(stored, storedVersion) : null;
  }

  /**
   * At start, before the plugin's {@code init}: its current settings are the stored ones, or its settings hook's result
   * (CR-0069 part 4), if they are valid.
   *
   * @param hook what came of the plugin's settings hook
   * @return the plugin's ECore status detail when the hook failed (it is DEGRADED until an admin saves its settings), else
   *     null
   */
  @Nullable String register(PluginManifest manifest, @Nullable SettingsSchema schema, SettingsHook.Outcome hook) {
    String id = manifest.id();
    String version = manifest.version();
    ConfigStore.Config config = configuration.current();
    JsonObject stored = config.pluginSettings().get(id);
    String storedVersion = config.pluginSettingsVersions().get(id);
    JsonObject current = null;
    boolean store = false;
    String keptVersion = version;
    String degraded = null;
    if (stored != null) {
      Start start = start(id, schema, stored, hook, json);
      Loaded loaded = start.loaded();
      if (start.hookFailure() != null) {
        LOG.error("settings hook of {} failed: {}", id, start.hookFailure());
        degraded = "settings hook failed: " + start.hookFailure() + "; started with its "
            + (loaded.problems().isEmpty() ? "stored" : "default") + " settings";
      }
      if (loaded.problems().isEmpty()) {
        current = loaded.values();
        if (start.upgraded()) {
          store = true;
          LOG.info("settings of {} upgraded from {} to {}", id, storedVersion == null ? "an earlier release" : storedVersion,
              version);
        } else if (start.hookFailure() == null) { // the new version with them; as it was if the start did not reach the hook
          keptVersion = hook instanceof SettingsHook.NotReached ? storedVersion : version;
          store = loaded.changed() || !Objects.equals(keptVersion, storedVersion);
        } // a failed hook: the stored values and version stay in the file, so a later release can try again
        if (!loaded.droppedHidden().isEmpty()) {
          LOG.info("Plugin {}'s stored settings held values of fields that their form hides; ECore dropped them: {}", id,
              loaded.droppedHidden());
        }
      } else {
        LOG.error("The stored settings of plugin {} do not match its settings schema; it gets its defaults until they "
            + "are configured again: {}", id, loaded.problems());
      }
    }
    if (current == null) {
      SettingsItemIds.Filled filled = fillAtLoad(id, schema, manifest.settings());
      current = dropHidden(schema, filled.values()).values();
      store = stored == null && filled.changed(); // invalid stored values stay for the admin; these ids last until a restart
    }
    if (store) {
      JsonObject values = current;
      String storing = keptVersion;
      try {
        configuration.change(c -> c.withPluginSettings(id, values, storing), next -> {});
        LOG.info("ECore stored plugin {}'s settings{}", id, Objects.equals(storing, storedVersion)
            ? " with the item ids it gave or without the hidden values it dropped" : " with its version " + storing);
      } catch (RuntimeException e) { // never stops the start: the change lasts until a restart, as before part F
        LOG.warn("ECore changed plugin {}'s settings at its start (item ids, hidden values, the hook's result or its "
            + "version), but could not store them; the change lasts until a restart", id, e);
      }
    }
    plugins.put(id, new Registered(schema, version, current, withDefaults(id, schema, current)));
    return degraded;
  }

  /**
   * What a start takes of a plugin's stored settings (CR-0069 part 4): the hook's result when it passes, else the stored
   * values ({@link #load} each), with the hook's failure if there was one.
   *
   * @param upgraded whether {@link #loaded} is the hook's result
   * @param hookFailure why the hook failed (it threw, returned null, ran past its budget, or its result fails the schema)
   */
  public record Start(Loaded loaded, boolean upgraded, @Nullable String hookFailure) {}

  /**
   * The start's decision on a plugin's stored settings and its hook's outcome, as a pure function: the start ({@link
   * #register}) and the upgrade tool's dry run (CR-0069 part 5) both use it.
   */
  public static Start start(String id, @Nullable SettingsSchema schema, JsonObject stored, SettingsHook.Outcome hook,
      ModelJson json) {
    String failure = null;
    if (hook instanceof SettingsHook.Upgraded upgraded) {
      Loaded loaded = load(id, schema, upgraded.values(), json);
      if (loaded.problems().isEmpty()) {
        return new Start(loaded, true, null);
      }
      failure = "its result does not match the settings schema: " + Problem.summary(loaded.problems());
    } else if (hook instanceof SettingsHook.Failed failed) {
      failure = failed.reason();
    }
    return new Start(load(id, schema, stored, json), false, failure);
  }

  /** CR-0069 part 4: the manifest version of a started plugin, which ECore stores with its settings; null if unknown. */
  public @Nullable String version(String pluginId) {
    Registered r = plugins.get(pluginId);
    return r == null ? null : r.version;
  }

  /**
   * CR-0065 part 1: {@code values} with the schema's defaults for absent values ({@link SettingsDefaults}), if the result
   * still matches the schema; otherwise the values unfilled, and a warning that names the plugin and the paths.
   */
  private JsonObject withDefaults(String pluginId, @Nullable SettingsSchema schema, JsonObject values) {
    if (schema == null) {
      return values;
    }
    SettingsDefaults.Filled filled = SettingsDefaults.fill(schema.tree(), values);
    if (!filled.changed()) {
      return values;
    }
    List<Problem> problems = problems(schema, filled.values());
    if (!problems.isEmpty()) {
      LOG.warn("The defaults of plugin {}'s settings schema for {} do not fit with its configured values; the plugin and "
          + "the browsers get the configured values without them: {}", pluginId, filled.filled(), problems);
      return values;
    }
    return filled.values();
  }

  /**
   * A plugin's stored settings as ECore takes them at start: the values after the items got their ids and hidden values
   * were dropped, whether that changed them, which hidden values were dropped, and the problems that make the plugin fall
   * back to its defaults (none if the values are taken).
   */
  public record Loaded(JsonObject values, boolean changed, List<String> droppedHidden, List<Problem> problems) {}

  /**
   * The start-time check of a plugin's stored settings (or its hook's result) against its manifest's schema, as a pure
   * function, through {@link #start}: the start ({@link #register}) and the upgrade tool's dry run (ADR-0076 point 2)
   * both use it, so the dry run reports exactly the plugins whose settings the start would replace by their defaults.
   */
  public static Loaded load(String id, @Nullable SettingsSchema schema, JsonObject stored, ModelJson json) {
    SettingsItemIds.Filled filled = fillAtLoad(id, schema, stored);
    HiddenSettings.Dropped shown = dropHidden(schema, filled.values());
    List<Problem> problems = problems(schema, shown.values(), json);
    return new Loaded(shown.values(), filled.changed() || shown.changed(), shown.dropped(), problems);
  }

  /** CR-0047 F2 at load: missing ids filled in, repeated ones renewed (and logged). */
  private static SettingsItemIds.Filled fillAtLoad(String pluginId, @Nullable SettingsSchema schema, JsonObject values) {
    if (schema == null) {
      return new SettingsItemIds.Filled(values, List.of(), List.of());
    }
    SettingsItemIds.Filled filled = SettingsItemIds.fill(schema.tree(), values, true);
    if (!filled.duplicates().isEmpty()) {
      LOG.warn("Plugin {}'s settings had items with an id that another item of the list has; they got new ids: {}",
          pluginId, filled.duplicates());
    }
    return filled;
  }

  /**
   * The plugin's current settings, with the schema's defaults for absent values (CR-0065 part 1): what the plugin's
   * {@code settings()} and the browsers get. Empty for an unknown plugin. The stored values are in {@link #view}.
   */
  public JsonObject current(String pluginId) {
    Registered r = plugins.get(pluginId);
    return r == null ? JsonObject.of(Map.of()) : r.effective;
  }

  /** Every started plugin's current settings, by plugin id, as {@link #current} gives them. */
  public Map<String, JsonObject> all() {
    Map<String, JsonObject> all = new java.util.TreeMap<>();
    plugins.forEach((id, r) -> all.put(id, r.effective));
    return all;
  }

  /** The settings view of a plugin, or null for an unknown one. Needs {@code settings.admin}: the caller checks. */
  public @Nullable View view(String pluginId) {
    Registered r = plugins.get(pluginId);
    return r == null ? null : new View(r.schema == null ? null : r.schema.tree(), r.current);
  }

  /**
   * Changes a plugin's settings for {@code user}: needs {@code settings.admin}, and values that
   * match the plugin's settings schema once their missing item ids are filled in (CR-0047 F2), with
   * no repeated id in a list. They are stored, then delivered to the plugin's subscribers
   * and to ECore's own listeners.
   */
  public Change change(String pluginId, JsonObject values, User user) {
    Objects.requireNonNull(values, "values");
    Registered r = plugins.get(pluginId);
    if (r == null) {
      return new Change.NotFound(pluginId);
    }
    if (!user.has(Permissions.SETTINGS_ADMIN)) {
      return new Change.Forbidden("changing settings needs " + Permissions.SETTINGS_ADMIN);
    }
    JsonObject given = values;
    if (r.schema != null) { // CR-0047 F2: missing ids filled in before validating, repeated ones refused
      SettingsItemIds.Filled filled = SettingsItemIds.fill(r.schema.tree(), values, false);
      if (!filled.duplicates().isEmpty()) {
        return new Change.Refused(filled.duplicates().stream()
            .map(at -> new Problem(at, "another item of this list has the same id")).toList());
      }
      HiddenSettings.Dropped shown = dropHidden(r.schema, filled.values());
      if (shown.changed()) {
        LOG.info("ECore dropped the values of fields that the form hides from user {}'s settings of plugin {}: {}", user.id(),
            pluginId, shown.dropped());
      }
      given = shown.values();
    }
    JsonObject accepted = given;
    List<Problem> problems = problems(r.schema, accepted);
    if (!problems.isEmpty()) {
      return new Change.Refused(problems);
    }
    JsonObject effective = withDefaults(pluginId, r.schema, accepted);
    configuration.change(c -> c.withPluginSettings(pluginId, accepted, r.version), stored -> r.set(accepted, effective));
    LOG.info("User {} changed the settings of plugin {}", user.id(), pluginId);
    r.subscriptions.forEach(Subscription::changed);
    listeners.forEach(l -> l.accept(pluginId, r.effective));
    return new Change.Applied(accepted);
  }

  /** ADR-0065 point 2: a unit of a plugin's settings the import skipped, and why. */
  public record Skipped(String setting, SkipReason reason, String detail) {}

  /** Why the settings import skipped a unit (ADR-0065 point 3). */
  public enum SkipReason { NOT_INSTALLED, UNKNOWN, INVALID, REFUSED }

  /** What the import decided for one plugin: its new settings, the units applied and the ones skipped. */
  public record Imported(String pluginId, JsonObject values, List<String> applied, List<Skipped> skipped) {}

  /**
   * ADR-0065 point 2: decides the file's units for a plugin, without storing anything. ECore starts
   * from its current values and applies each top-level setting of {@code file} in name order. Each
   * is checked as a save is (item ids filled in, no repeated id, the schema) with the units kept so
   * far, and is skipped if it fails. Call it in {@link Configuration#change}'s turn, so that no
   * save comes between this and the store.
   *
   * @return null for a plugin that is not loaded here
   */
  public @Nullable Imported decideImport(String pluginId, JsonObject file) {
    Registered r = plugins.get(pluginId);
    if (r == null) {
      return null;
    }
    SettingsSchema schema = r.schema;
    JsonNode properties = schema == null ? null : schema.tree().get("properties");
    Map<String, dev.emcc.sdk.json.JsonValue> kept = new java.util.LinkedHashMap<>(r.current.members());
    List<String> applied = new java.util.ArrayList<>();
    List<Skipped> skipped = new java.util.ArrayList<>();
    for (String name : new java.util.TreeSet<>(file.names())) {
      if (schema == null || properties == null || !properties.has(name)) {
        skipped.add(new Skipped(name, SkipReason.UNKNOWN, "the installed version has no such setting"));
        continue;
      }
      Map<String, dev.emcc.sdk.json.JsonValue> candidate = new java.util.LinkedHashMap<>(kept);
      candidate.put(name, Objects.requireNonNull(file.get(name)));
      SettingsItemIds.Filled filled = SettingsItemIds.fill(schema.tree(), JsonObject.of(candidate), false);
      JsonObject shown = dropHidden(schema, filled.values()).values(); // owner ALR A: as a save
      List<Problem> problems = filled.duplicates().isEmpty()
          ? problems(schema, shown)
          : filled.duplicates().stream().map(at -> new Problem(at, "another item of this list has the same id")).toList();
      if (problems.isEmpty()) {
        kept = new java.util.LinkedHashMap<>(shown.members());
        applied.add(name);
      } else {
        skipped.add(new Skipped(name, SkipReason.INVALID, Problem.summary(problems)));
      }
    }
    return new Imported(pluginId, JsonObject.of(kept), List.copyOf(applied), List.copyOf(skipped));
  }

  /**
   * ADR-0065 point 2: the stored import becomes current. Only in {@link Configuration#change}'s
   * {@code whenStored}: it sets the volatile values and calls nothing out.
   */
  public void importStored(List<Imported> imported) {
    for (Imported i : imported) {
      Registered r = plugins.get(i.pluginId());
      if (r != null && !i.applied().isEmpty()) {
        r.set(i.values(), withDefaults(i.pluginId(), r.schema, i.values()));
      }
    }
  }

  /**
   * ADR-0065 point 2: after the import's store, outside the configuration's lock: each plugin with
   * an applied unit gets its complete new settings once, as after a save.
   */
  public void importDelivered(List<Imported> imported, String userId) {
    for (Imported i : imported) {
      Registered r = plugins.get(i.pluginId());
      if (r != null && !i.applied().isEmpty()) {
        LOG.info("User {} imported settings of plugin {}: {}", userId, i.pluginId(), i.applied());
        r.subscriptions.forEach(Subscription::changed);
        listeners.forEach(l -> l.accept(i.pluginId(), r.effective));
      }
    }
  }

  /** {@code subscribeSettings}: {@code toMessage} is plugin code and runs in the target's worker. */
  <M> Cancellable subscribe(String pluginId, WorkerHandle<M> target, Function<JsonObject, ? extends M> toMessage) {
    Registered r = Objects.requireNonNull(plugins.get(pluginId), "unknown plugin " + pluginId);
    Subscription<M> subscription = new Subscription<>(r, target, toMessage);
    r.subscriptions.add(subscription);
    return () -> r.subscriptions.remove(subscription);
  }

  /** When the plugin stops: no more settings messages. */
  void unsubscribeAll(String pluginId) {
    Registered r = plugins.get(pluginId);
    if (r != null) {
      r.subscriptions.clear();
    }
  }

  /** ECore's own parts that follow every change (e.g. to tell browsers); called on the changer's thread. */
  public void onChange(BiConsumer<String, JsonObject> listener) {
    listeners.add(Objects.requireNonNull(listener, "listener"));
  }

  /** Owner ALR A: the values without those of the fields that the form hides ({@link HiddenSettings}). */
  private static HiddenSettings.Dropped dropHidden(@Nullable SettingsSchema schema, JsonObject values) {
    return schema == null ? new HiddenSettings.Dropped(values, List.of()) : HiddenSettings.drop(schema.tree(), values);
  }

  private List<Problem> problems(@Nullable SettingsSchema schema, JsonObject values) {
    return problems(schema, values, json);
  }

  private static List<Problem> problems(@Nullable SettingsSchema schema, JsonObject values, ModelJson json) {
    if (schema == null) {
      return values.isEmpty() ? List.of() : List.of(new Problem("", "the plugin has no settings"));
    }
    return schema.validate(values, json);
  }

  /** One {@code subscribeSettings}: at most one message waits, and it carries the values current when it is handled. */
  private final class Subscription<M> {
    private final Registered registered;
    private final WorkerHandle<M> target;
    private final Function<JsonObject, ? extends M> toMessage;
    private final AtomicBoolean waiting = new AtomicBoolean();

    Subscription(Registered registered, WorkerHandle<M> target, Function<JsonObject, ? extends M> toMessage) {
      this.registered = registered;
      this.target = target;
      this.toMessage = toMessage;
    }

    void changed() {
      if (waiting.compareAndSet(false, true)) {
        boolean queued = runtime.deliverAlways(target, () -> {
          waiting.set(false); // a change from now on queues another message
          return toMessage.apply(registered.effective);
        });
        if (!queued) {
          waiting.set(false); // the worker has stopped
        }
      }
    }
  }
}
