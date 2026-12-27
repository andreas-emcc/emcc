package dev.emcc.itatest.hook;

import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.SettingsUpgrade;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;

/**
 * A test-only plugin of the ITA (tests/integration/README.md, "Test plugins"; M12 T6, ADR-0076 point 4, CR-0069 part
 * 5). Its only work is its settings hook, steered by the stored values' {@code mode}:
 * <ul>
 *   <li>{@code up}: appends {@code -upgraded} to {@code name} and writes the stored version it was given (or
 *       {@code none}) into {@code from};
 *   <li>{@code throw}: throws, so ECore keeps the stored values and makes the plugin DEGRADED;
 *   <li>{@code bad}: gives a {@code mode} the schema refuses.
 * </ul>
 * Compiled by the tests with javac against the SDK jar, installed only into test servers and test releases' folders,
 * never shipped.
 */
public final class HookPlugin implements Plugin, SettingsUpgrade {

  @Override
  public JsonObject upgradeSettings(JsonObject stored, String storedVersion) {
    JsonValue mode = stored.get("mode");
    String m = mode instanceof JsonString s ? s.value() : "up";
    if (m.equals("throw")) throw new IllegalStateException("ITA hook refuses on purpose");
    if (m.equals("bad")) return stored.with("mode", JsonString.of("not-a-mode"));
    JsonValue name = stored.get("name");
    String n = name instanceof JsonString s ? s.value() : "initial";
    return stored.with("name", JsonString.of(n + "-upgraded")).with("from", JsonString.of(storedVersion == null ? "none" : storedVersion));
  }

  @Override
  public void init(PluginContext context) {
  }

  @Override
  public void start() {
  }

  @Override
  public void stop() {
  }
}
