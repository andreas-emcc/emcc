package dev.emcc.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Sdk;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** M9 RC2 (owner ACQ): the release's version.properties and manual, for the shell's help menu. */
class ReleaseInfoTest {

  @TempDir Path folder;

  @Test
  void readsTheVersionFileAsTheReleaseWritesIt() throws IOException {
    Files.writeString(folder.resolve("version.properties"), String.join("\r\n",
        "# The emcc release in this folder, written by tools/release.mjs. Do not edit.", "emcc.version=M9-RC1",
        "emcc.build.date=2026-11-18", "emcc.build.commit=ea32e90f", "emcc.build.dirty=false", "emcc.sdk.version=1.9.0", ""));
    ReleaseInfo release = new ReleaseInfo(folder.toString());
    assertThat(release.version()).containsExactly(Map.entry("name", "M9-RC1"), Map.entry("date", "2026-11-18"),
        Map.entry("commit", "ea32e90f"), Map.entry("dirty", false), Map.entry("sdk", "1.9.0"));
    assertThat(release.hasManual()).isFalse();
  }

  @Test
  void withoutTheFileItIsADevBuildWithTheServersSdk() {
    assertThat(new ReleaseInfo(folder.toString()).version()).containsExactly(Map.entry("name", "dev"), Map.entry("sdk", Sdk.VERSION));
  }

  @Test
  void aPartialFileGivesWhatItHas() throws IOException {
    Files.writeString(folder.resolve("version.properties"), "emcc.build.commit=ea32e90f\nemcc.build.dirty=true\n");
    assertThat(new ReleaseInfo(folder.toString()).version())
        .containsExactly(Map.entry("name", "unknown"), Map.entry("commit", "ea32e90f"), Map.entry("dirty", true));
  }

  @Test
  void hasTheLicencesWhenTheNoticesAreThere() throws IOException { // M10 C3
    assertThat(new ReleaseInfo(folder.toString()).hasLicences()).isFalse();
    Files.writeString(folder.resolve("THIRD-PARTY-NOTICES.txt"), "notices");
    ReleaseInfo release = new ReleaseInfo(folder.toString());
    assertThat(release.hasLicences()).isTrue();
    assertThat(release.noticesFile()).isEqualTo(folder.toAbsolutePath().normalize().resolve("THIRD-PARTY-NOTICES.txt"));
  }

  @Test
  void hasTheManualWhenItsIndexIsThere() throws IOException {
    Files.writeString(Files.createDirectories(folder.resolve("manual")).resolve("index.html"), "<!doctype html>");
    assertThat(new ReleaseInfo(folder.toString()).hasManual()).isTrue();
    assertThat(new ReleaseInfo(folder.toString()).hasAdminManual()).as("owner AMH A: a book of its own").isFalse();
  }

  @Test
  void hasTheAdministratorsManualWhenItsIndexIsThere() throws IOException { // owner AMH A
    Files.createDirectories(folder.resolve("manual").resolve("admin"));
    assertThat(new ReleaseInfo(folder.toString()).hasAdminManual()).as("the folder alone is not enough").isFalse();
    Files.writeString(folder.resolve("manual").resolve("admin").resolve("index.html"), "<!doctype html>");
    ReleaseInfo release = new ReleaseInfo(folder.toString());
    assertThat(release.hasAdminManual()).isTrue();
    assertThat(release.hasManual()).as("without the user manual's own index").isFalse();
  }
}
