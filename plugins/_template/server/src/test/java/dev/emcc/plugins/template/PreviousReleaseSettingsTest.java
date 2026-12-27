package dev.emcc.plugins.template;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Plugin;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.testkit.SettingsUpgrades;
import dev.emcc.sdk.testkit.TestJson;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The rule across releases (ADR-0076 point 4; CR-0069): a release keeps the previous release's stored
 * settings valid. It adds only optional keys with defaults and never tightens a stored shape; a plugin
 * that must change a shape implements {@code SettingsUpgrade} on its entry class.
 *
 * <p>{@code previous-release-settings.json} holds settings as the previous release stored them, every
 * setting an admin may set included. <b>At each release,</b> replace it with the settings of the
 * release before the new one (e.g. the values a test installation of it saved), and set {@link
 * #PREVIOUS_VERSION} to that release's manifest version. The test then fails the build of a release
 * that breaks them without a hook. ECore checks the whole schema; the test kit checks its common
 * keywords ({@code SettingsUpgrades.problem}).
 */
class PreviousReleaseSettingsTest {

  /** The manifest version that stored {@code previous-release-settings.json}. */
  private static final String PREVIOUS_VERSION = "0.1.0";

  @Test
  void thePreviousReleasesSettingsStillLoad() throws Exception {
    JsonObject stored = (JsonObject) TestJson.parse(Files.readString(Path.of(getClass().getResource("/previous-release-settings.json").toURI())));
    Plugin entry = (Plugin) Class.forName(Manifest.entryClass()).getConstructor().newInstance();

    JsonObject upgraded = SettingsUpgrades.run(entry, stored, PREVIOUS_VERSION);

    assertThat(SettingsUpgrades.problem(Manifest.PLUGIN_FOLDER.resolve("plugin.json"), upgraded)).isNull();
  }
}
