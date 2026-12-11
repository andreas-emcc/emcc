package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.sdk.json.JsonObject;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** Owner ALR A (M11 C5): ECore drops a value that the form hides, by the web SDK's {@code settingsConditionHolds}. */
class HiddenSettingsTest {

  private static final ModelJson JSON = new ModelJson();

  /**
   * gmti's links in small (SDK 1.11.0): {@code host} for tcp-client or udp out, {@code listen} (an object) for udp in,
   * {@code mode} defaulting to udp; {@code group} through a reference with its own condition inside.
   */
  private static final JsonNode SCHEMA = JSON.parse("""
      {"type": "object", "properties": {
        "links": {"type": "array", "items": {"type": "object", "properties": {
          "mode": {"type": "string", "default": "udp"},
          "direction": {"type": "string"},
          "host": {"type": "string", "x-emc2": {"visibleWhen": {"anyOf": [{"property": "mode", "in": ["tcp-client"]},
            {"allOf": [{"property": "mode", "in": ["udp"]}, {"property": "direction", "in": ["out"]}]}]}}},
          "listen": {"type": "object", "x-emc2": {"visibleWhen": {"allOf": [{"property": "mode", "in": ["udp"]},
            {"property": "direction", "in": ["in"]}]}},
            "properties": {"port": {"type": "integer"}, "group": {"$ref": "#/$defs/group"}}},
          "rate": {"type": "number", "x-emc2": {"visibleWhen": {"property": "direction", "in": [1.0, true]}}}}}},
        "odd": {"type": "string", "x-emc2": {"visibleWhen": {"property": "nobody", "in": ["x"]}}},
        "self": {"type": "string", "x-emc2": {"visibleWhen": {"property": "self", "in": ["x"]}}}},
       "$defs": {"group": {"type": "object", "properties": {
         "multicast": {"type": "boolean"},
         "address": {"type": "string", "x-emc2": {"visibleWhen": {"property": "multicast", "in": [true]}}}}}}}
      """);

  private static JsonObject values(String json) {
    return (JsonObject) ModelJson.toJsonValue(JSON.parse(json));
  }

  @Test
  void dropsWhatTheFormHidesAtAnyDepthWithAnyOfAllOfAndDefaultsButNotInsideAReference() {
    HiddenSettings.Dropped dropped = HiddenSettings.drop(SCHEMA, values("""
        {"links": [
          {"direction": "in", "host": "h", "listen": {"port": 1, "group": {"multicast": false, "address": "239.1.1.1"}}},
          {"mode": "tcp-client", "host": "h", "listen": {"port": 2}},
          {"direction": "out", "host": "h", "listen": {"port": 3}, "rate": 5}]}
        """));

    assertThat(dropped.values()).isEqualTo(values("""
        {"links": [
          {"direction": "in", "listen": {"port": 1, "group": {"multicast": false, "address": "239.1.1.1"}}},
          {"mode": "tcp-client", "host": "h"},
          {"direction": "out", "host": "h"}]}
        """));
    assertThat(dropped.dropped()).as("not inside a reference: the form shows it as one JSON text box")
        .containsExactly("/links/0/host", "/links/1/listen",
        "/links/2/listen", "/links/2/rate");
  }

  @Test
  void keepsWhatTheFormShows() {
    JsonObject given = values("""
        {"links": [{"mode": "udp", "direction": "in", "listen": {"port": 1}}, {"rate": 2}, {"direction": 1, "rate": 3}],
         "odd": "kept: names no sibling", "self": "kept: names itself", "unknown": "kept: not in the schema"}
        """);

    HiddenSettings.Dropped dropped = HiddenSettings.drop(SCHEMA, given);

    assertThat(dropped.values()).as("no direction and no default: the condition holds; 1 equals 1.0").isSameAs(given);
    assertThat(dropped.changed()).isFalse();
  }

  @Test
  void aConditionTheFormCannotUseShowsTheField() {
    JsonNode schema = JSON.parse("""
        {"type": "object", "properties": {"a": {"type": "string"},
          "one": {"x-emc2": {"visibleWhen": {"allOf": [{"property": "a", "in": ["x"]}]}}},
          "deep": {"x-emc2": {"visibleWhen": {"anyOf": [{"property": "a", "in": ["x"]}, {"anyOf": [{"property": "a", "in": ["x"]},
            {"anyOf": [{"property": "a", "in": ["x"]}, {"property": "a", "in": ["y"]}]}]}]}}},
          "empty": {"x-emc2": {"visibleWhen": {"property": "a", "in": []}}},
          "object": {"x-emc2": {"visibleWhen": {"property": "a", "in": [{"no": 1}]}}},
          "extra": {"x-emc2": {"visibleWhen": {"property": "a", "in": ["x"], "not": true}}}}}
        """);
    JsonObject given = values("{\"a\": \"z\", \"one\": 1, \"deep\": 2, \"empty\": 3, \"object\": 4, \"extra\": 5}");

    assertThat(HiddenSettings.drop(schema, given).values()).isSameAs(given);
  }
}
