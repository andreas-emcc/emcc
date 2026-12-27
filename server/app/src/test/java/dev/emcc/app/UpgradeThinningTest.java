package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.persistence.FileStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The upgrade from M11 leaves thinning out old history off (ADR-0073 point 8 and ADR-0076 point 3, amended; owner,
 * 2026-12-12): {@code emc2.history.thinning.enabled} is added set to {@code false}, not as a commented default, and the
 * report says why.
 */
class UpgradeThinningTest {

  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T10:15:30Z"), ZoneOffset.UTC);
  private static final Path SHIPPED = Path.of("src/release/settings/emcc.properties");
  private static final String TEMPLATE = """
      # The HTTP port.
      # server.port=8080

      # Thinning out old history.
      # emc2.history.thinning.enabled=true

      # The bands.
      # emc2.history.thinning.bands=1d:10s,7d:1m,30d:10m
      """;

  @TempDir
  Path root;

  @Test
  void onlyAReleaseBeforeThinningGetsTheKeySet() {
    assertThat(Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M11"))).containsOnlyKeys(Upgrade.THINNING_ENABLED);
    assertThat(Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M11.2")).get(Upgrade.THINNING_ENABLED).value()).isEqualTo("false");
    assertThat(Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M11-RC2")).get(Upgrade.THINNING_ENABLED).note())
        .allMatch(line -> line.startsWith("# ")).anyMatch(line -> line.contains("pg_dump")).anyMatch(line -> line.contains("M11-RC2"));
    assertThat(Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M12"))).isEmpty();
    assertThat(Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M12.1"))).isEmpty();
    assertThat(Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M13"))).isEmpty();
  }

  @Test
  void aForcedKeyIsAddedSetUnderItsCommentAndItsNoteAndTheOthersStayComments() {
    String admin = "server.port=9090\n";

    UpgradeProperties.Merged merged = UpgradeProperties.merge(admin, TEMPLATE, "M12", "2026-12-12",
        Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M11")));

    assertThat(merged.text()).startsWith(admin);
    assertThat(merged.added()).containsExactly("emc2.history.thinning.enabled", "emc2.history.thinning.bands");
    assertThat(merged.forced()).containsExactly("emc2.history.thinning.enabled");
    assertThat(merged.setInTemplate()).isEmpty();
    String added = merged.text().substring(admin.length());
    assertThat(added).contains("# Thinning out old history.\n# Set to false by the upgrade from M11,")
        .contains("pg_dump first, then set this to true.\n# With the picture in files it has no effect.\nemc2.history.thinning.enabled=false\n")
        .contains("# The bands.\n# emc2.history.thinning.bands=1d:10s,7d:1m,30d:10m")
        .contains("# Not commented out: emc2.history.thinning.enabled, set by the upgrade; the note above it says why.")
        .doesNotContain("emc2.history.thinning.enabled=true");
    // the one line that is not a comment is the forced key
    assertThat(added.lines().filter(l -> !l.isBlank() && !l.startsWith("#"))).containsExactly("emc2.history.thinning.enabled=false");
  }

  @Test
  void anAdminsFileThatNamesTheKeyIsLeftAsItIs() {
    for (String admin : new String[] {"emc2.history.thinning.enabled=true\n# emc2.history.thinning.bands=1d:10s\nserver.port=1\n",
        "# emc2.history.thinning.enabled=true\nemc2.history.thinning.bands=2d:1m\n# server.port=8080\n"}) {
      UpgradeProperties.Merged merged = UpgradeProperties.merge(admin, TEMPLATE, "M12", "2026-12-12",
          Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M11")));

      assertThat(merged.text()).isEqualTo(admin);
      assertThat(merged.forced()).isEmpty();
    }
  }

  @Test
  void withoutAForcedKeyTheBlockIsAsBefore() {
    UpgradeProperties.Merged merged = UpgradeProperties.merge("server.port=1\n", TEMPLATE, "M13", "2027-01-12",
        Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M12")));

    assertThat(merged.forced()).isEmpty();
    assertThat(merged.text()).contains("# emc2.history.thinning.enabled=true").doesNotContain("Not commented out")
        .doesNotContain("enabled=false");
  }

  /** The release's own settings file, as an M11 admin's file meets it: M11's file is the same without the thinning keys. */
  @Test
  void theShippedSettingsFileGivesAnM11InstallationThinningOffAndTheOtherThinningKeysAsCommentedDefaults() throws IOException {
    String shipped = Files.readString(SHIPPED, StandardCharsets.ISO_8859_1).replace("\r\n", "\n");
    String m11 = shipped.lines().filter(line -> !line.contains("emc2.history.thinning.")).collect(Collectors.joining("\n", "", "\n"));
    assertThat(m11).isNotEqualTo(shipped);

    UpgradeProperties.Merged merged = UpgradeProperties.merge(m11, shipped, "M12", "2026-12-12",
        Upgrade.forcedSettings(Upgrade.ReleaseName.parse("M11")));

    assertThat(merged.added()).containsExactly("emc2.history.thinning.enabled", "emc2.history.thinning.bands", "emc2.history.thinning.at",
        "emc2.history.thinning.max-duration");
    Properties before = new Properties();
    before.load(new StringReader(m11));
    Properties after = new Properties();
    after.load(new StringReader(merged.text()));
    Properties expected = new Properties();
    expected.putAll(before);
    expected.setProperty("emc2.history.thinning.enabled", "false"); // the only value the upgrade changes
    assertThat(after).isEqualTo(expected);
    String added = merged.text().substring(m11.length());
    // each key keeps its own explanation from the shipped file
    assertThat(added).contains("# The bands: age:interval pairs").contains("# emc2.history.thinning.bands=1d:10s,7d:1m,30d:10m")
        .contains("# When the night's run starts").contains("# emc2.history.thinning.at=02:00")
        .contains("# emc2.history.thinning.max-duration=2h").contains("# Set to false by the upgrade from M11");
  }

  @Test
  void theUpgradeFromM11WritesTheKeyAndItsReportSaysWhy() throws IOException {
    Path old = root.resolve("emcc-M11");
    Path now = root.resolve("emcc-M12");
    String plugin = "{\"id\": \"p1\", \"name\": \"Test plugin\", \"version\": \"0.1.0\", \"sdkVersion\": \"^1.0.0\", \"kind\": \"general\", "
        + "\"server\": {\"entryClass\": \"test.Plugin\"}}";
    write(old.resolve("version.properties"), "emcc.version=M11\nemcc.build.date=2026-12-01\n");
    write(old.resolve("settings/emcc.properties"), "server.port=9090\n");
    new FileStore(old.resolve("data"), new ModelJson()).load();
    write(old.resolve("plugins/p1/plugin.json"), plugin);
    write(now.resolve("version.properties"), "emcc.version=M12\nemcc.build.date=2026-12-20\n");
    write(now.resolve("settings/emcc.properties"), TEMPLATE);
    write(now.resolve("plugins/p1/plugin.json"), plugin);
    ByteArrayOutputStream printed = new ByteArrayOutputStream();

    int result = new Upgrade(new UpgradeTest.FakeSystem(), CLOCK, Map.of(), new PrintStream(printed, true, StandardCharsets.UTF_8))
        .run(new Upgrade.Options(old, now, false, false));

    String report = printed.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    assertThat(result).as(report).isEqualTo(Upgrade.OK);
    Properties settings = new Properties();
    settings.load(new StringReader(Files.readString(now.resolve("settings/emcc.properties"))));
    assertThat(settings).containsOnly(Map.entry("server.port", "9090"), Map.entry("emc2.history.thinning.enabled", "false"));
    assertThat(report).contains("emc2.history.thinning.enabled is added set to false, not as a comment")
        .contains("removes old moves for good, and M11 did not").contains("take a backup of the database with pg_dump")
        .contains("set emc2.history.thinning.enabled=true");
    try (var logs = Files.list(now.resolve("logs"))) {
      assertThat(Files.readString(logs.findFirst().orElseThrow())).contains("emc2.history.thinning.enabled is added set to false");
    }
    assertThat(Files.readString(old.resolve("settings/emcc.properties"))).isEqualTo("server.port=9090\n"); // the old folder is never changed
  }

  private static void write(Path file, String text) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }
}
