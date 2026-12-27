package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.ConfigStore;
import dev.emcc.ecore.persistence.Configuration;
import dev.emcc.ecore.persistence.PluginDocumentStore;
import dev.emcc.ecore.plugin.testplugin.UpgradingPlugin;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.ecore.store.DataTypes;
import dev.emcc.ecore.store.DeclaredFields;
import dev.emcc.ecore.store.Workspaces;
import dev.emcc.sdk.Permissions;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.PluginStatus;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.SecurityLabel;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** CR-0069 part 4 and 5: ECore's call of a plugin's settings hook at its start, and in the upgrade tool's dry run. */
class SettingsHookTest {

  private static final ModelJson JSON = new ModelJson();
  private static final String VERSION = "0.1.0";
  private static final User ADMIN = User.of("admin", "Admin", Set.of(Permissions.SETTINGS_ADMIN));

  @TempDir Path plugins;
  @TempDir Path data;

  private final PluginStatuses statuses = new PluginStatuses();
  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults().listener(statuses));
  private final List<PluginHost> hosts = new ArrayList<>();
  private PluginHost host;

  @AfterEach
  void close() {
    hosts.forEach(PluginHost::stop);
    runtime.close();
  }

  private static String manifest(String entryClass) {
    return """
        {"id": "alpha", "name": "Test plugin alpha", "version": "%s", "sdkVersion": "^1.0.0", "kind": "general",
         "server": {"entryClass": "%s"},
         "settings": {"type": "object", "properties": {"mode": {"type": "string", "default": "ok"}, "hook": {"type": "string"}}}}
        """.formatted(VERSION, entryClass);
  }

  private void install(String entryClass) {
    new PluginFolders(plugins).install("alpha", manifest(entryClass), true);
  }

  private void store(JsonObject settings, @Nullable String version) {
    new ConfigStore(data, JSON).save(ConfigStore.Config.EMPTY.withPluginSettings("alpha", settings, version));
  }

  private ConfigStore.Config stored() {
    return new ConfigStore(data, JSON).load();
  }

  private void start() {
    host = new PluginHost(plugins, runtime, statuses, SecurityLabel.of("NATO", "UNCLASSIFIED"), JSON, PluginHost.DEFAULT_LIMITS,
        Duration.ofSeconds(1), new PluginHost.Services(null, new PluginDocumentStore(data, JSON), new DataTypes(),
            new Configuration(new ConfigStore(data, JSON)), ListenerConfig.DEFAULT, PluginHost.DEFAULT_CLASSIFICATION_ORDERS,
            PluginHost.DEFAULT_MAX_CHANNELS, new DeclaredFields(), new Workspaces()));
    hosts.add(host);
    host.start();
  }

  private PluginHost.PluginInfo info() {
    return host.plugins().stream().filter(p -> p.id().equals("alpha")).findFirst().orElseThrow();
  }

  private static JsonObject values(String... pairs) {
    Map<String, JsonValue> members = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      members.put(pairs[i], JsonString.of(pairs[i + 1]));
    }
    return JsonObject.of(members);
  }

  private void assertDegraded(String detail) {
    assertThat(info().active()).isTrue();
    assertThat(info().status()).isEqualTo(new PluginStatus(PluginState.DEGRADED, detail));
  }

  // ---- at the start -------------------------------------------------------------------------------

  @Test
  void settingsStoredByAnEarlierReleaseGoThroughTheHookAndAreStoredWithTheVersion() {
    install(UpgradingPlugin.class.getName());
    store(values("hook", "upgrade"), null); // M11 kept no version

    start();

    assertThat(host.settings().view("alpha").values()).isEqualTo(values("mode", "from null"));
    assertThat(stored().pluginSettings().get("alpha")).isEqualTo(values("mode", "from null"));
    assertThat(stored().pluginSettingsVersions()).containsEntry("alpha", VERSION);
    assertThat(info().status().state()).isEqualTo(PluginState.OK);
  }

  @Test
  void theHookGetsTheStoredVersion() {
    install(UpgradingPlugin.class.getName());
    store(values("hook", "upgrade"), "0.0.9");

    start();

    assertThat(host.settings().view("alpha").values()).isEqualTo(values("mode", "from 0.0.9"));
  }

  @Test
  void theHookIsNotCalledWhenTheStoredVersionIsTheManifests() {
    install(UpgradingPlugin.class.getName());
    store(values("hook", "upgrade", "mode", "mine"), VERSION);

    start();

    assertThat(host.settings().view("alpha").values()).as("not called").isEqualTo(values("hook", "upgrade", "mode", "mine"));
  }

  @Test
  void aPluginWithoutTheHookGetsTheNewVersionStoredWithItsSettings() {
    install(PluginFolders.ENTRY_CLASS);
    store(values("mode", "mine"), null);

    start();

    assertThat(host.settings().view("alpha").values()).isEqualTo(values("mode", "mine"));
    assertThat(stored().pluginSettingsVersions()).containsEntry("alpha", VERSION);
    assertThat(info().status().state()).isEqualTo(PluginState.OK);
  }

  @Test
  void withoutStoredSettingsNothingIsCalledOrStored() {
    install(UpgradingPlugin.class.getName());

    start();

    assertThat(host.settings().view("alpha").values()).isEqualTo(values("mode", "ok"));
    assertThat(stored().pluginSettings()).isEmpty();
    assertThat(stored().pluginSettingsVersions()).isEmpty();
  }

  @Test
  void aHookThatThrowsKeepsTheStoredValuesAndVersionAndDegradesThePluginUntilASave() {
    install(UpgradingPlugin.class.getName());
    store(values("hook", "throw", "mode", "mine"), "0.0.9");

    start();

    assertThat(host.settings().view("alpha").values()).as("started with them").isEqualTo(values("hook", "throw", "mode", "mine"));
    assertThat(stored().pluginSettings().get("alpha")).isEqualTo(values("hook", "throw", "mode", "mine"));
    assertThat(stored().pluginSettingsVersions()).containsEntry("alpha", "0.0.9");
    assertDegraded("settings hook failed: it threw java.lang.IllegalStateException: no way from 0.0.9; started with its "
        + "stored settings");

    assertThat(host.settings().change("alpha", values("mode", "saved"), ADMIN)).isInstanceOf(PluginSettings.Change.Applied.class);

    assertThat(info().status().state()).isEqualTo(PluginState.OK);
    assertThat(stored().pluginSettingsVersions()).as("a save stores the version").containsEntry("alpha", VERSION);
  }

  @Test
  void aHookThatReturnsNullFails() {
    install(UpgradingPlugin.class.getName());
    store(values("hook", "null"), null);

    start();

    assertDegraded("settings hook failed: it returned null; started with its stored settings");
    assertThat(stored().pluginSettingsVersions()).doesNotContainKey("alpha");
  }

  @Test
  void aResultThatFailsTheSchemaFailsAndStoredValuesThatFailItGiveTheDefaults() {
    install(UpgradingPlugin.class.getName());
    store(JsonObject.of(Map.of("hook", JsonString.of("bad"), "mode", JsonNumber.of(7))), null);

    start();

    assertThat(host.settings().view("alpha").values()).isEqualTo(values("mode", "ok"));
    assertThat(info().status().detail()).startsWith("settings hook failed: its result does not match the settings schema: ")
        .contains("/mode").endsWith("; started with its default settings");
    assertThat(stored().pluginSettings().get("alpha")).as("kept for a later release")
        .isEqualTo(JsonObject.of(Map.of("hook", JsonString.of("bad"), "mode", JsonNumber.of(7))));
  }

  @Test
  void aHookPastTheBudgetHoldsTheLifecycleThreadSoTheStartFails() {
    install(UpgradingPlugin.class.getName());
    store(values("hook", "hang", "mode", "mine"), null);

    start();

    assertThat(info().active()).isFalse();
    assertThat(info().status().state()).isEqualTo(PluginState.FAILED);
    assertThat(info().status().detail()).contains("init did not return");
    assertThat(stored().pluginSettingsVersions()).as("kept for a later release").doesNotContainKey("alpha");
  }

  @Test
  void aPluginRefusedBeforeItsEntryClassKeepsItsStoredVersion() {
    install("no.such.EntryClass");
    store(values("hook", "upgrade", "mode", "mine"), "0.0.9");

    start();

    assertThat(info().active()).isFalse();
    assertThat(host.settings().view("alpha").values()).isEqualTo(values("hook", "upgrade", "mode", "mine"));
    assertThat(stored().pluginSettingsVersions()).containsEntry("alpha", "0.0.9");
  }

  // ---- the upgrade tool's dry run -----------------------------------------------------------------

  private SettingsHook.Outcome dryRun(JsonObject stored, Duration budget) {
    if (!java.nio.file.Files.exists(plugins.resolve("alpha"))) {
      install(UpgradingPlugin.class.getName());
    }
    PluginHost.Read read = PluginHost.readFolder(plugins.resolve("alpha"), JSON);
    assertThat(read.reason()).isNull();
    return SettingsHook.dryRun(plugins.resolve("alpha"), java.util.Objects.requireNonNull(read.manifest()), stored, "0.0.9",
        budget);
  }

  @Test
  void theDryRunCallsTheHookInTheReleasesJarAndWritesNothing() {
    assertThat(dryRun(values("hook", "upgrade"), Duration.ofSeconds(5)))
        .isEqualTo(new SettingsHook.Upgraded(values("mode", "from 0.0.9")));
    assertThat(stored().pluginSettings()).isEmpty();
  }

  @Test
  void theDryRunReportsAThrowAndAHookPastItsBudget() {
    assertThat(dryRun(values("hook", "throw"), Duration.ofSeconds(5)))
        .isEqualTo(new SettingsHook.Failed("it threw java.lang.IllegalStateException: no way from 0.0.9"));
    assertThat(dryRun(values("hook", "hang"), Duration.ofMillis(200)))
        .isEqualTo(new SettingsHook.Failed("it ran past its 0.2 s budget"));
  }

  @Test
  void theStartsDecisionIsTheDryRunsToo() {
    SettingsSchema schema = PluginHost.readFolder(installed(), JSON).schema();
    PluginSettings.Start upgraded = PluginSettings.start("alpha", schema, values("hook", "upgrade"),
        new SettingsHook.Upgraded(values("mode", "new")), JSON);
    PluginSettings.Start failed = PluginSettings.start("alpha", schema, values("mode", "old"),
        new SettingsHook.Failed("it returned null"), JSON);

    assertThat(upgraded.upgraded()).isTrue();
    assertThat(upgraded.loaded().values()).isEqualTo(values("mode", "new"));
    assertThat(failed.upgraded()).isFalse();
    assertThat(failed.hookFailure()).isEqualTo("it returned null");
    assertThat(failed.loaded().values()).isEqualTo(values("mode", "old"));
  }

  private Path installed() {
    install(UpgradingPlugin.class.getName());
    return plugins.resolve("alpha");
  }
}
