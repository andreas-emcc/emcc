package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.ecore.json.InvalidDocumentException;
import dev.emcc.ecore.json.ModelJson;
import dev.emcc.sdk.json.JsonObject;
import java.util.List;
import org.junit.jupiter.api.Test;

/** SDK 1.14.0 (CR-0067 part 1): a manifest's {@code serverServices} and model rule 25. */
class ServerServicesTest {

  static final ModelJson JSON = new ModelJson();

  /** A provider shaped like {@code terrain.heights} (wms-heights.md section 5), version 1.2.0, answers with up to 16 bytes. */
  static final String HEIGHTS = """
      {"provides": [{"name": "heights", "version": "1.2.0", "title": "Heights", "description": "Heights at points.",
        "request": {"type": "object", "properties": {"points": {"type": "array", "maxItems": 4}, "block": {"type": "string"}},"required": ["points"],
                    "additionalProperties": false},
        "answer": {"type": "object", "properties": {"heights": {"type": "array"}}, "required": ["heights"]},
        "answerBytes": 16}]}""";

  /** A use of {@code service} with the range {@code range}. */
  static String using(String service, String range) {
    return "{\"uses\": [{\"service\": \"" + service + "\", \"version\": \"" + range + "\", \"reason\": \"Ground under the video.\"}]}";
  }

  static ServerServices parse(String pluginId, String json) {
    return ServerServices.parse(pluginId, JSON.parse(json));
  }

  /** {@code id}'s manifest, with {@code serverServices} (the manifest schema gains the key with D2). */
  static PluginManifest manifest(String id, String serverServices, String... dependsOn) {
    PluginManifest m = PluginManifest.of(id, id, "0.1.0", "^1.0.0", "general", List.of(dependsOn), List.of(), List.of(), false,
        null, null, null, JsonObject.empty());
    return new PluginManifest(m.id(), m.name(), m.version(), m.sdkVersion(), m.kind(), m.dependsOn(), m.provides(), m.requires(),
        m.required(), m.internet(), m.entryClass(), m.web(), m.settings(), m.uses(), m.permissions(), m.dataTypes(), m.network(),
        m.settingsSchema(), m.connections(), m.fields(), m.workspaces(), m.fieldSets(), m.relationKinds(), m.capabilities(),
        m.folders(), m.category(), m.symbolPalettes(), m.icon(), m.channelKinds(), m.compute(),
        serverServices == null ? ServerServices.NONE : parse(id, serverServices));
  }

  @Test
  void readsWhatAProviderAndAnAskerDeclare() {
    ServerServices terrain = parse("terrain", HEIGHTS);
    ServerServices.Provided heights = terrain.provides().getFirst();
    assertThat(heights.id()).isEqualTo("terrain.heights");
    assertThat(heights.version()).isEqualTo("1.2.0");
    assertThat(heights.requestBytes()).as("absent: none").isZero();
    assertThat(heights.answerBytes()).isEqualTo(16);
    assertThat(terrain.provided("heights")).contains(heights);
    assertThat(terrain.provided("slopes")).isEmpty();

    ServerServices fmv = parse("fmv", using("terrain.heights", "^1.0.0"));
    assertThat(fmv.uses()).containsExactly(new ServerServices.Used("terrain.heights", "^1.0.0", "Ground under the video."));
    assertThat(parse("lonely", using("nobody.here", "^1.0.0")).uses()).as("a use is soft: a missing provider is no reason").hasSize(1);
    assertThat(ServerServices.parse("x", null)).isSameAs(ServerServices.NONE);
  }

  @Test
  void refusesANameOrAUseGivenTwiceAndAUseOfItsOwnService() {
    String twice = "{\"provides\": [" + provided("a", "{\"type\": \"object\"}") + "," + provided("a", "{\"type\": \"object\"}") + "]}";
    assertThatThrownBy(() -> parse("p", twice)).isInstanceOf(InvalidDocumentException.class)
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().path()).isEqualTo("/serverServices/provides/1/name"))
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().problem()).isEqualTo("the service a is provided twice"));

    String usedTwice = "{\"uses\": [{\"service\": \"t.h\", \"version\": \"^1.0.0\", \"reason\": \"r\"},"
        + "{\"service\": \"t.h\", \"version\": \"^2.0.0\", \"reason\": \"r\"}]}";
    assertThatThrownBy(() -> parse("p", usedTwice)).hasMessageContaining("invalid server service")
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().problem()).isEqualTo("the service t.h is used twice"));

    assertThatThrownBy(() -> parse("terrain", using("terrain.heights", "^1.0.0")))
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().problem())
            .isEqualTo("the plugin uses its own service terrain.heights; it reaches its own workers directly"));
  }

  @Test
  void refusesASchemaThatIsNotSelfContainedDoesNotCompileOrIsOver64KiB() {
    assertThatThrownBy(() -> parse("p", "{\"provides\": [" + provided("a", "{\"$ref\": \"https://example.com/s.json\"}") + "]}"))
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().problem())
            .startsWith("the request schema of p.a is not self-contained (model rule 25)"))
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().path()).isEqualTo("/serverServices/provides/0/request"));

    assertThatThrownBy(() -> parse("p", "{\"provides\": [" + provided("a", "{\"type\": \"string\", \"pattern\": \"[\"}") + "]}"))
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().problem())
            .startsWith("the request schema of p.a cannot be used"));

    String big = "{\"type\": \"object\", \"description\": \"" + "x".repeat(ServerServices.MAX_SCHEMA_BYTES) + "\"}";
    assertThatThrownBy(() -> parse("p", "{\"provides\": [" + provided("a", big) + "]}"))
        .satisfies(e -> assertThat(((InvalidDocumentException) e).problems().getFirst().problem())
            .matches("the request schema of p\\.a is \\d+ bytes, at most 65536 \\(model rule 25\\)"));

    String justUnder = "{\"type\": \"object\", \"description\": \"" + "x".repeat(ServerServices.MAX_SCHEMA_BYTES - 40) + "\"}";
    assertThat(parse("p", "{\"provides\": [" + provided("a", justUnder) + "]}").provides()).hasSize(1);
  }

  private static String provided(String name, String request) {
    return "{\"name\": \"" + name + "\", \"version\": \"1.0.0\", \"title\": \"T\", \"description\": \"D\", \"request\": " + request
        + ", \"answer\": {\"type\": \"object\"}}";
  }
}
