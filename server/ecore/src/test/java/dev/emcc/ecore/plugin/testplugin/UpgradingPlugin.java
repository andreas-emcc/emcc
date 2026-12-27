package dev.emcc.ecore.plugin.testplugin;

import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.SettingsUpgrade;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A test plugin with a settings hook (CR-0069), for the plugin host's tests and the upgrade tool's dry run. The stored
 * {@code hook} value says what the hook does: {@code "upgrade"} gives {@code {"mode": "from <storedVersion>"}}, {@code
 * "throw"} throws, {@code "null"} returns null, {@code "bad"} gives a value the schema refuses ({@code {"mode": 5}}),
 * {@code "hang"} sleeps for 30 s; anything else gives the stored values unchanged. The host's settings show what {@code init} got.
 */
public final class UpgradingPlugin implements Plugin, SettingsUpgrade {

  @Override
  @SuppressWarnings("NullAway") // "null" returns null on purpose
  public JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion) {
    String hook = stored.get("hook") instanceof JsonString s ? s.value() : "";
    return switch (hook) {
      case "upgrade" -> JsonObject.of(Map.of("mode", JsonString.of("from " + storedVersion)));
      case "throw" -> throw new IllegalStateException("no way from " + storedVersion);
      case "null" -> null;
      case "bad" -> JsonObject.of(Map.of("mode", dev.emcc.sdk.json.JsonNumber.of(5)));
      case "hang" -> {
        try {
          Thread.sleep(30_000); // past any test's budget, but it ends
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        yield stored;
      }
      default -> stored;
    };
  }

  @Override
  public void init(PluginContext context) {}

  @Override
  public void start() {}

  @Override
  public void stop() {}
}
