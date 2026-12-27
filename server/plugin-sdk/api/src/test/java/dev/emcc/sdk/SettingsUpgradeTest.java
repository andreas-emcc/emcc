package dev.emcc.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0069, owner AVG A, QH1 A): the settings hook is an interface of its own, apart from Plugin. */
class SettingsUpgradeTest {

  /** A plugin that renames its key "host" to "address" for versions before 2.0.0. */
  static final class Renaming implements Plugin, SettingsUpgrade {
    @Override
    public JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion) {
      if (storedVersion != null && storedVersion.startsWith("2.") || !stored.has("host")) {
        return stored;
      }
      return stored.without("host").with("address", java.util.Objects.requireNonNull(stored.get("host")));
    }

    @Override
    public void init(PluginContext context) {}

    @Override
    public void start() {}

    @Override
    public void stop() {}
  }

  @Test
  void isAnInterfaceOfItsOwnWithOneAbstractMethod() throws Exception {
    assertThat(SettingsUpgrade.class.isInterface()).isTrue();
    assertThat(Plugin.class.isAssignableFrom(SettingsUpgrade.class)).isFalse();
    assertThat(SettingsUpgrade.class.isAssignableFrom(Plugin.class)).isFalse();
    Method hook = SettingsUpgrade.class.getMethod("upgradeSettings", JsonObject.class, String.class);
    assertThat(Modifier.isAbstract(hook.getModifiers())).isTrue();
    assertThat(hook.getReturnType()).isEqualTo(JsonObject.class);
    assertThat(SettingsUpgrade.class.getMethods()).hasSize(1);
  }

  @Test
  void aPluginImplementsItBesidePlugin() {
    Plugin plugin = new Renaming();
    JsonObject stored = JsonObject.empty().with("host", JsonString.of("10.0.0.7"));
    assertThat(plugin).isInstanceOf(SettingsUpgrade.class);
    JsonObject upgraded = ((SettingsUpgrade) plugin).upgradeSettings(stored, null);
    assertThat(upgraded.getString("address")).isEqualTo("10.0.0.7");
    assertThat(upgraded.has("host")).isFalse();
    assertThat(((SettingsUpgrade) plugin).upgradeSettings(stored, "2.1.0")).isSameAs(stored);
  }
}
