package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.SettingsUpgrade;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.BiFunction;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0069 part 2, owner AVG A) in the test kit: the settings hook run as ECore runs it. */
class FakeSdk114SettingsUpgradeTest {

  static final Path FADE_OFF = TestJsonTest.MODEL.resolve("examples/valid/manifest-data-type-fade-setting-off.json");
  static final Path NO_SETTINGS = TestJsonTest.MODEL.resolve("examples/valid/manifest-server-services.json");

  static class Plain implements Plugin {
    @Override
    public void init(PluginContext context) {}

    @Override
    public void start() {}

    @Override
    public void stop() {}
  }

  static final class Hooked extends Plain implements SettingsUpgrade {
    private final BiFunction<JsonObject, @Nullable String, @Nullable JsonObject> hook;

    Hooked(BiFunction<JsonObject, @Nullable String, @Nullable JsonObject> hook) {
      this.hook = hook;
    }

    @SuppressWarnings("NullAway") // a hook that returns null is one of the failures under test
    @Override
    public JsonObject upgradeSettings(JsonObject stored, @Nullable String storedVersion) {
      return hook.apply(stored, storedVersion);
    }
  }

  private static final JsonObject STORED = JsonObject.empty().with("fade", JsonObject.empty().with("on", JsonBoolean.FALSE));

  @Test
  void anEntryWithoutTheHookKeepsTheStoredValues() {
    assertThat(SettingsUpgrades.run(new Plain(), STORED, null)).isSameAs(STORED);
  }

  @Test
  void theHookGetsTheStoredValuesAndVersionAndItsResultIsKept() {
    String[] seen = new String[1];
    JsonObject renamed = SettingsUpgrades.run(new Hooked((stored, version) -> {
      seen[0] = String.valueOf(version);
      return stored.without("fade").with("detectionFade", stored.getObject("fade"));
    }), STORED, "0.8.0");
    assertThat(seen[0]).isEqualTo("0.8.0");
    assertThat(renamed.getObject("detectionFade").getBoolean("on")).isFalse();
    assertThat(SettingsUpgrades.run(new Hooked((stored, version) -> {
      seen[0] = String.valueOf(version);
      return stored;
    }), STORED, null)).isSameAs(STORED);
    assertThat(seen[0]).isEqualTo("null");
  }

  @Test
  void aHookThatThrowsReturnsNullOrRunsPastTheBudgetFailsWithEcoresWords() {
    assertThatThrownBy(() -> SettingsUpgrades.run(new Hooked((s, v) -> {
      throw new IllegalStateException("no links");
    }), STORED, null)).isInstanceOf(AssertionError.class).hasMessageContaining("settings hook failed: it threw").hasMessageContaining("no links");
    assertThatThrownBy(() -> SettingsUpgrades.run(new Hooked((s, v) -> null), STORED, null))
        .isInstanceOf(AssertionError.class).hasMessage("settings hook failed: it returned null");
    assertThatThrownBy(() -> SettingsUpgrades.run(new Hooked((s, v) -> {
      long end = System.nanoTime() + Duration.ofSeconds(2).toNanos();
      while (System.nanoTime() < end) {
        Thread.onSpinWait(); // a hook stuck in a loop
      }
      return s;
    }), STORED, null, Duration.ofMillis(100))).isInstanceOf(AssertionError.class).hasMessageContaining("ran past its 0.1 s budget");
    assertThat(SettingsUpgrades.BUDGET).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void problemChecksTheValuesAgainstTheManifestsSettingsSchema() {
    JsonObject off = JsonObject.empty().with("detectionFade", JsonObject.empty().with("on", JsonBoolean.FALSE));
    assertThat(SettingsUpgrades.problem(FADE_OFF, off)).isNull();
    assertThat(SettingsUpgrades.problem(FADE_OFF, JsonObject.empty().with("detectionFade", JsonObject.empty().with("on", JsonString.of("yes")))))
        .startsWith("/detectionFade/on:");
    assertThat(SettingsUpgrades.problem(FADE_OFF, off.with("unknown", JsonBoolean.TRUE))).isNull(); // the settings root allows unknown keys, as fmv's
    assertThatThrownBy(() -> SettingsUpgrades.problem(NO_SETTINGS, off)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no settings schema");
  }
}
