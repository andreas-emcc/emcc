package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.sdk.json.JsonObject;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** CR-0065 part 1: the schema's defaults for absent settings, walked as C5 walks. */
class SettingsDefaultsTest {

  private static final ModelJson JSON = new ModelJson();

  /**
   * A fade with a default (gmti's in small), an object without a default (a picked layer), a list of links whose items
   * have a default mode and a port shown for tcp-client only, and a reference whose target has a default inside.
   */
  private static final JsonNode SCHEMA = JSON.parse("""
      {"type": "object", "properties": {
        "fade": {"type": "object", "default": {"on": true, "stepPercent": 20},
          "properties": {"on": {"type": "boolean"}, "stepPercent": {"type": "integer", "default": 20},
            "fromSeconds": {"type": "integer", "default": 10,
              "x-emc2": {"visibleWhen": {"property": "on", "in": [true]}}}}},
        "layer": {"type": "object", "properties": {"id": {"type": "string", "default": "none"}}},
        "links": {"type": "array", "items": {"type": "object", "properties": {
          "name": {"type": "string"},
          "mode": {"type": "string", "default": "udp"},
          "port": {"type": "integer", "default": 4000,
            "x-emc2": {"visibleWhen": {"property": "mode", "in": ["tcp-client"]}}}}}},
        "group": {"$ref": "#/$defs/group"}},
       "$defs": {"group": {"type": "object", "default": {}, "properties": {"ttl": {"type": "integer", "default": 1}}}}}
      """);

  private static JsonObject values(String json) {
    return (JsonObject) ModelJson.toJsonValue(JSON.parse(json));
  }

  @Test
  void anAbsentSettingGetsItsDefaultAndTheDefaultIsWalkedLikeAValue() {
    SettingsDefaults.Filled filled = SettingsDefaults.fill(SCHEMA, values("{}"));

    assertThat(filled.values()).as("no layer: an object without a default stays absent, nothing inside it filled")
        .isEqualTo(values("{\"fade\": {\"on\": true, \"stepPercent\": 20, \"fromSeconds\": 10}}"));
    assertThat(filled.filled()).containsExactly("/fade", "/fade/fromSeconds");
  }

  @Test
  void anAbsentValueInsideAPresentObjectAndAListItemGetsItsDefaultButNotAHiddenOne() {
    SettingsDefaults.Filled filled = SettingsDefaults.fill(SCHEMA, values("""
        {"fade": {"on": false}, "layer": {},
         "links": [{"name": "a"}, {"name": "b", "mode": "tcp-client"}, {"name": "c", "mode": "tcp-client", "port": 5}]}
        """));

    assertThat(filled.values()).isEqualTo(values("""
        {"fade": {"on": false, "stepPercent": 20}, "layer": {"id": "none"},
         "links": [{"name": "a", "mode": "udp"}, {"name": "b", "mode": "tcp-client", "port": 4000},
                   {"name": "c", "mode": "tcp-client", "port": 5}]}
        """));
    assertThat(filled.filled()).as("fromSeconds hidden while off; a's port hidden for udp")
        .containsExactly("/fade/stepPercent", "/layer/id", "/links/0/mode", "/links/1/port");
  }

  @Test
  void nothingIsFilledInsideAReferenceAndPresentValuesStay() {
    JsonObject given = values("""
        {"fade": {"on": true, "stepPercent": 5, "fromSeconds": 1}, "layer": {"id": "x"}, "links": [], "group": {}}
        """);

    SettingsDefaults.Filled filled = SettingsDefaults.fill(SCHEMA, given);

    assertThat(filled.changed()).as("the group's ttl is inside a reference: the form shows one JSON text box").isFalse();
    assertThat(filled.values()).isSameAs(given);
  }
}
