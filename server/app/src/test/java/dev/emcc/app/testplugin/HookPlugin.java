package dev.emcc.app.testplugin;

import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.SettingsUpgrade;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A plugin with a settings hook (CR-0069), for the upgrade tool's dry run: it renames {@code server} to {@code host},
 * and throws for settings without either.
 */
public final class HookPlugin implements Plugin, SettingsUpgrade {

  @Override
  public JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion) {
    if (stored.get("server") instanceof JsonString server) {
      return JsonObject.of(Map.of("host", server));
    }
    if (stored.get("host") != null) {
      return stored;
    }
    throw new IllegalStateException("nothing to upgrade from " + storedVersion);
  }

  @Override
  public void init(PluginContext context) {}

  @Override
  public void start() {}

  @Override
  public void stop() {}
}
