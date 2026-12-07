package dev.emcc.ecore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.SettingsTransfer.Report;
import dev.emcc.ecore.SettingsTransfer.Skip;
import dev.emcc.ecore.persistence.ConfigStore;
import dev.emcc.ecore.plugin.PluginFolders;
import dev.emcc.ecore.plugin.PluginSettings.SkipReason;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

/** ADR-0065: the settings export and import, between two installations. */
class SettingsTransferTest {

  private static final User ADMIN = User.noLoginUser();
  private static final Map<String, List<String>> POLICIES = Map.of("NATO", List.of("UNCLASSIFIED", "RESTRICTED"));

  /** A plugin whose settings have a plain value, a number with a limit, and links naming a TLS credential and a layer. */
  private static final String MANIFEST = """
      {"id": "alpha", "name": "Alpha", "version": "%s", "sdkVersion": "^1.0.0", "kind": "general",
       "server": {"entryClass": "%s"},
       "settings": {"type": "object", "additionalProperties": false, "properties": {
         "mode": {"type": "string", "default": "ok"},
         "port": {"type": "integer", "minimum": 1, "maximum": 65535, "default": 8087},
         "links": {"type": "array", "default": [], "items": {"$ref": "#/$defs/link"}}},
        "$defs": {"link": {"type": "object", "additionalProperties": false, "properties": {
          "credential": {"type": "string", "x-emc2": {"kind": "tls-credential"}},
          "layer": {"type": "object", "x-emc2": {"kind": "layer"},
            "properties": {"id": {"type": "string"}, "name": {"type": "string"}}}}}}}}
      """;

  @TempDir Path dataA;
  @TempDir Path pluginsA;
  @TempDir Path dataB;
  @TempDir Path pluginsB;

  private ECore start(Path data, Path plugins, String version) {
    if (!Files.exists(plugins.resolve("alpha"))) { // installed once; a restart finds it
      new PluginFolders(plugins).install("alpha", MANIFEST.formatted(version, PluginFolders.ENTRY_CLASS), true);
    }
    ECore core = new ECore(ECoreConfig.defaults().dataDirectory(data).pluginsDirectory(plugins));
    core.start();
    return core;
  }

  private static JsonObject object(ECore core, String json) {
    return (JsonObject) dev.emcc.ecore.json.ModelJson.toJsonValue(core.json().parse(json));
  }

  @Test
  void movesWhatAnAdminSetToAnotherInstallationInOneDeliveryPerPlugin() {
    String file;
    try (ECore a = start(dataA, pluginsA, "0.1.0")) {
      a.plugins().settings().change("alpha", object(a, "{\"mode\": \"night\", \"port\": 9000, \"links\": []}"), ADMIN);
      a.look().set("chart-room");
      a.plugins().changeBehaviour("core.general", object(a, "{\"fadeWhenExpired\": true, \"expiresAfterSeconds\": 60}"), ADMIN);
      JsonNode exported = a.settingsTransfer().export(Map.of("name", "M10-RC1", "commit", "abc1234"));
      assertThat(exported.get("format").stringValue()).isEqualTo("emcc-settings/1");
      assertThat(exported.at("/emcc/name").stringValue()).isEqualTo("M10-RC1");
      assertThat(exported.at("/plugins/alpha/version").stringValue()).isEqualTo("0.1.0");
      assertThat(exported.at("/plugins/alpha/settings/port").intValue()).isEqualTo(9000);
      assertThat(exported.at("/general/defaultLook").stringValue()).isEqualTo("chart-room");
      assertThat(exported.at("/dataTypes/core.general/expiresAfterSeconds").intValue()).isEqualTo(60);
      assertThat(exported.has("display")).as("not set: not in the file").isFalse();
      assertThat(exported.has("labeling")).isFalse();
      assertThat(exported.toString()).as("no compute threads, no layers").doesNotContain("computeThreads").doesNotContain("Drawing");
      file = exported.toString();
    }

    try (ECore b = start(dataB, pluginsB, "0.1.0")) {
      List<String> delivered = new CopyOnWriteArrayList<>();
      b.plugins().settings().onChange((id, values) -> delivered.add(id));
      Report report = b.settingsTransfer().importFile(file, ADMIN.id(), POLICIES);

      assertThat(report.skipped()).isEmpty();
      assertThat(report.warnings()).isEmpty();
      assertThat(report.applied()).as("mode, port, links, the look, core.general").isEqualTo(5);
      assertThat(b.plugins().settings().current("alpha").get("port")).hasToString(object(b, "{\"p\": 9000}").get("p").toString());
      assertThat(b.plugins().settings().current("alpha").getString("mode")).isEqualTo("night");
      assertThat(b.look().current()).isEqualTo("chart-room");
      assertThat(b.plugins().behaviours().get("core.general")).isEqualTo(new ConfigStore.Behaviour(60L, true, null));
      assertThat(delivered).as("one delivery per plugin").containsExactly("alpha");
    }
    try (ECore again = start(dataB, pluginsB, "0.1.0")) {
      assertThat(again.plugins().settings().current("alpha").getString("mode")).as("stored").isEqualTo("night");
    }
  }

  @Test
  void skipsEachUnitThatCannotBeAppliedAndAppliesTheRest() {
    try (ECore b = start(dataB, pluginsB, "0.1.0")) {
      List<String> delivered = new CopyOnWriteArrayList<>();
      b.plugins().settings().onChange((id, values) -> delivered.add(id));
      Report report = b.settingsTransfer().importFile("""
          {"format": "emcc-settings/1", "future": {"ignored": true},
           "plugins": {"alpha": {"settings": {"mode": "night", "port": 70000, "colour": "red"}},
                       "ghost": {"settings": {"host": "x"}}},
           "general": {"defaultLook": "pink"},
           "display": {"speedVectorSeconds": "fast"},
           "dataTypes": {"nope.track": {"fadeWhenExpired": true}, "core.general": {"fadeWhenExpired": "yes"}},
           "labeling": {"policies": {"SECRET-POLICY": {"classifications": ["X"]}}}}
          """, ADMIN.id(), POLICIES);

      assertThat(report.applied()).as("alpha's mode").isEqualTo(1);
      assertThat(report.skipped()).extracting(Skip::where, Skip::setting, Skip::reason).containsExactlyInAnyOrder(
          org.assertj.core.groups.Tuple.tuple("alpha", "colour", SkipReason.UNKNOWN),
          org.assertj.core.groups.Tuple.tuple("alpha", "port", SkipReason.INVALID),
          org.assertj.core.groups.Tuple.tuple("ghost", "host", SkipReason.NOT_INSTALLED),
          org.assertj.core.groups.Tuple.tuple("General", "defaultLook", SkipReason.INVALID),
          org.assertj.core.groups.Tuple.tuple("Display", "display defaults", SkipReason.INVALID),
          org.assertj.core.groups.Tuple.tuple("Data types", "nope.track", SkipReason.NOT_INSTALLED),
          org.assertj.core.groups.Tuple.tuple("Data types", "core.general", SkipReason.INVALID),
          org.assertj.core.groups.Tuple.tuple("Labeling", "premade labels", SkipReason.REFUSED));
      assertThat(report.skipped()).filteredOn(s -> s.setting().equals("port")).singleElement()
          .satisfies(s -> assertThat(s.detail()).as("the schema's message").contains("/port"));
      assertThat(b.plugins().settings().current("alpha").getString("mode")).isEqualTo("night");
      assertThat(b.plugins().settings().current("alpha").get("port")).as("as before").hasToString("8087");
      assertThat(b.look().current()).isEqualTo(InstallationLook.BUILT_IN);
      assertThat(delivered).containsExactly("alpha");
    }
  }

  @Test
  void warnsOfTheCredentialsAndLayersItNamesAndThisInstallationLacks() {
    try (ECore b = start(dataB, pluginsB, "0.2.0")) {
      UUID elsewhere = UUID.randomUUID();
      Report report = b.settingsTransfer().importFile("""
          {"format": "emcc-settings/1",
           "plugins": {"alpha": {"version": "0.1.0", "settings": {"links": [
             {"credential": "tak-north", "layer": {"id": "%s", "name": "Drawing"}},
             {"credential": "", "layer": {"id": "%s", "name": "Far away"}}]}}}}
          """.formatted(elsewhere, UUID.randomUUID()), ADMIN.id(), POLICIES);

      assertThat(report.applied()).isEqualTo(1);
      assertThat(report.warnings()).hasSize(4);
      assertThat(report.warnings().get(0)).isEqualTo("plugin alpha: the file is from version 0.1.0, this installation has 0.2.0");
      assertThat(report.warnings().get(1)).contains("/links/0/credential").contains("\"tak-north\"").contains("settings/credentials/");
      assertThat(report.warnings().get(2)).contains("/links/0/layer").contains(elsewhere.toString())
          .endsWith("a layer of that name is: choose it in the form");
      assertThat(report.warnings().get(3)).contains("/links/1/layer").contains("\"Far away\"").endsWith("is not here");
      assertThat(b.plugins().settings().current("alpha").get("links").toString()).as("never rewritten").contains(elsewhere.toString());
    }
  }

  @Test
  void refusesAFileOfANewerOrAnotherFormatOrTooDeepWholeAndChangesNothing() throws Exception {
    try (ECore b = start(dataB, pluginsB, "0.1.0")) {
      SettingsTransfer transfer = b.settingsTransfer();
      assertThatThrownBy(() -> transfer.importFile("{\"format\": \"emcc-settings/2\", \"general\": {\"defaultLook\": \"signal\"}}",
          ADMIN.id(), POLICIES)).isInstanceOf(SettingsTransfer.RefusedFile.class).hasMessageContaining("newer format");
      assertThatThrownBy(() -> transfer.importFile("{\"format\": \"emc2-config/1\"}", ADMIN.id(), POLICIES))
          .isInstanceOf(SettingsTransfer.RefusedFile.class).hasMessageContaining("not an emcc settings file");
      assertThatThrownBy(() -> transfer.importFile("[1]", ADMIN.id(), POLICIES)).isInstanceOf(SettingsTransfer.RefusedFile.class);
      String deep = "{\"format\": \"emcc-settings/1\", \"x\": " + "[".repeat(SettingsTransfer.MAX_DEPTH) + "]".repeat(SettingsTransfer.MAX_DEPTH) + "}";
      assertThatThrownBy(() -> transfer.importFile(deep, ADMIN.id(), POLICIES))
          .isInstanceOf(SettingsTransfer.RefusedFile.class).hasMessageContaining("nested more than 64");
      assertThat(b.look().current()).isEqualTo(InstallationLook.BUILT_IN);

      Report nothing = transfer.importFile("{\"format\": \"emcc-settings/1\", \"general\": {\"defaultLook\": \"pink\"}}", ADMIN.id(), POLICIES);
      assertThat(nothing.applied()).isZero();
      assertThat(Files.exists(dataB.resolve(ConfigStore.FILE))).as("nothing applied: nothing written").isFalse();
    }
  }

  @Test
  void aPremadeLabelsUnitThatPassesTheLabelingCheckIsApplied() {
    try (ECore b = start(dataB, pluginsB, "0.1.0")) {
      Report report = b.settingsTransfer().importFile(
          "{\"format\": \"emcc-settings/1\", \"labeling\": {\"policies\": {}}, \"display\": {}}", ADMIN.id(), POLICIES);
      assertThat(report.skipped()).isEmpty();
      assertThat(report.applied()).isEqualTo(2);
      assertThat(b.labeling().current().toString()).isEqualTo("{\"policies\":{}}");
    }
  }
}
