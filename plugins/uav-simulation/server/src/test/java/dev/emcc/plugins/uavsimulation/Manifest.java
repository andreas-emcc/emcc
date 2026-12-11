package dev.emcc.plugins.uavsimulation;

import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The plugin's {@code plugin.json}, read the way the plugin host reads it. */
final class Manifest {

  /** {@code plugins/<id>/}, found from the compiled tests ({@code plugins/<id>/server/target/test-classes}), so any working directory works. */
  static final Path PLUGIN_FOLDER = pluginFolder();

  private Manifest() {}

  static JsonObject read() {
    try {
      return (JsonObject) TestJson.parse(Files.readString(PLUGIN_FOLDER.resolve("plugin.json")));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static String id() {
    return read().getString("id");
  }

  static String entryClass() {
    return read().getObject("server").getString("entryClass");
  }

  /**
   * The settings as the plugin host passes them when nothing is configured: the default of every
   * setting, empty when the manifest has none (brief section 5: no admin settings in M9).
   */
  static JsonObject settingDefaults() {
    var defaults = JsonObject.builder();
    if (!(read().get("settings") instanceof JsonObject settings)) {
      return defaults.build();
    }
    settings.getObject("properties").members().forEach((name, schema) -> {
      JsonValue value = ((JsonObject) schema).get("default");
      if (value == null) {
        throw new IllegalStateException("setting " + name + " has no default");
      }
      defaults.put(name, value);
    });
    return defaults.build();
  }

  /**
   * Declares the manifest's {@code channelKinds} to the fake channels, as ECore does from the manifest
   * (M11, function 26), so the plugin's own channel takes its kind and items are checked by its schema.
   * Returns the context.
   */
  static FakePluginContext withKinds(FakePluginContext ctx) {
    String id = id();
    if (read().get("channelKinds") instanceof JsonArray kinds) {
      for (JsonValue k : kinds.values()) {
        JsonObject kind = (JsonObject) k;
        ctx.channels().declare(id + "." + kind.getString("name"), kind.getObject("payload"));
      }
    }
    return ctx;
  }

  /** The schema of the manifest's channel kind {@code name}. */
  static JsonObject kindSchema(String name) {
    for (JsonValue k : ((JsonArray) read().get("channelKinds")).values()) {
      if (((JsonObject) k).getString("name").equals(name)) {
        return ((JsonObject) k).getObject("payload");
      }
    }
    throw new IllegalArgumentException("no channel kind " + name);
  }

  static Path pluginFolder() {
    try {
      Path testClasses = Path.of(Manifest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
      Path folder = testClasses.getParent().getParent().getParent();
      if (!Files.isRegularFile(folder.resolve("plugin.json"))) {
        throw new IllegalStateException("no plugin.json in " + folder + " (tests run from plugins/<id>/server/target/test-classes)");
      }
      return folder;
    } catch (URISyntaxException e) {
      throw new IllegalStateException(e);
    }
  }
}
