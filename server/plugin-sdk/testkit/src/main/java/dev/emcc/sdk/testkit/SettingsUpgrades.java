package dev.emcc.sdk.testkit;

import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.SettingsUpgrade;
import dev.emcc.sdk.json.JsonObject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.14.0 (CR-0069 part 2, owner AVG A): a plugin's settings hook ({@link SettingsUpgrade}) run as
 * ECore runs it, and its result checked against the manifest.
 *
 * <pre>{@code
 * // the previous-release test (plugins/_template): the stored settings of the last release still load
 * JsonObject stored = (JsonObject) TestJson.parse(Files.readString(resources.resolve("previous-release-settings.json")));
 * JsonObject upgraded = SettingsUpgrades.run(new AcmePlugin(), stored, "1.4.0");
 * assertThat(SettingsUpgrades.problem(pluginJson, upgraded)).isNull();
 * }</pre>
 *
 * <p><b>The failures</b> fail the test, with ECore's words for them: the hook threw, returned {@code
 * null}, or ran past {@link #BUDGET}. A result that fails the schema is {@link #problem}'s to find.
 *
 * <p><b>The schema check</b> is {@link PayloadCheck}'s subset of JSON Schema (as CR-0067's SQ1 A), so
 * the test kit gains no dependency; <b>ECore checks the whole schema</b>, after dropping the values
 * the settings form hides (M11's C5), so a value that passes here may still be refused there.
 */
public final class SettingsUpgrades {

  /** The hook's budget: {@code init}'s, since ECore runs it on the same thread just before (QH2 A). */
  public static final Duration BUDGET = Duration.ofSeconds(5);

  private SettingsUpgrades() {}

  /**
   * Runs {@code entry}'s hook on {@code stored} as ECore does at a start where the stored version
   * differs from the manifest's or is absent: an entry class without {@link SettingsUpgrade} gives
   * {@code stored} unchanged.
   *
   * @param storedVersion the plugin's version that stored the values; {@code null} for an ECore before
   *     SDK 1.14.0, which kept none
   * @throws AssertionError if the hook throws, returns {@code null} or runs past {@link #BUDGET}
   */
  public static JsonObject run(Plugin entry, JsonObject stored, @Nullable String storedVersion) {
    return run(entry, stored, storedVersion, BUDGET);
  }

  /** As {@link #run(Plugin, JsonObject, String)} with another budget, for the test kit's own tests. */
  static JsonObject run(Plugin entry, JsonObject stored, @Nullable String storedVersion, Duration budget) {
    Objects.requireNonNull(entry, "entry");
    Objects.requireNonNull(stored, "stored");
    if (!(entry instanceof SettingsUpgrade hook)) {
      return stored;
    }
    AtomicReference<@Nullable JsonObject> result = new AtomicReference<>();
    AtomicReference<@Nullable Throwable> thrown = new AtomicReference<>();
    // A test's thread, not plugin code: it lets a hook that never returns fail the test after the budget.
    Thread runner = Thread.ofPlatform().daemon().name("settings-hook").unstarted(() -> {
      try {
        result.set(hook.upgradeSettings(stored, storedVersion));
      } catch (Throwable t) {
        thrown.set(t);
      }
    });
    runner.start();
    try {
      runner.join(budget);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted while the settings hook ran", e);
    }
    if (runner.isAlive()) {
      throw new AssertionError("settings hook failed: it ran past its " + budget.toMillis() / 1000.0 + " s budget");
    }
    Throwable t = thrown.get();
    if (t != null) {
      throw new AssertionError("settings hook failed: it threw " + t, t);
    }
    JsonObject values = result.get();
    if (values == null) {
      throw new AssertionError("settings hook failed: it returned null");
    }
    return values;
  }

  /**
   * The first problem of {@code values} against the {@code settings} schema of the manifest at {@code
   * pluginJson}, as {@code <JSON pointer>: <problem>}, or {@code null}; with {@link PayloadCheck}'s
   * subset of JSON Schema.
   *
   * @throws IllegalArgumentException if the manifest has no {@code settings} schema
   * @throws UncheckedIOException if the file cannot be read
   */
  public static @Nullable String problem(Path pluginJson, JsonObject values) {
    String text;
    try {
      text = Files.readString(pluginJson, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + pluginJson, e);
    }
    if (!(TestJson.parse(text) instanceof JsonObject manifest) || !(manifest.get("settings") instanceof JsonObject schema)) {
      throw new IllegalArgumentException(pluginJson + " has no settings schema");
    }
    return PayloadCheck.problem(schema, values);
  }
}
