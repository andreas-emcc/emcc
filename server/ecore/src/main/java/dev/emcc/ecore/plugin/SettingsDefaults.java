package dev.emcc.ecore.plugin;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * CR-0065 part 1 (owner ARE, ARJ A): the settings a plugin and the browsers get carry the schema's defaults for absent
 * values. A property absent from an object gets a copy of its own {@code default}, walked as {@link HiddenSettings} walks:
 * the settings object and, at any depth, every object value present and every object item of an array, by that object's
 * own schema {@code properties}. An absent property without a {@code default} stays absent, with nothing inside it filled;
 * a field that its form hides ({@code x-emc2.visibleWhen}, decided as C5 decides) is not filled; nothing inside a field
 * with a {@code $ref} is filled. A filled default is walked like a present value. The stored values are not changed.
 */
final class SettingsDefaults {

  /** How deep the schema is followed, as {@link HiddenSettings}. */
  private static final int MAX_DEPTH = 64;

  /**
   * The outcome of {@link #fill}.
   *
   * @param values the values with the defaults filled in
   * @param filled the JSON Pointers of the values filled in
   */
  record Filled(JsonObject values, List<String> filled) {
    boolean changed() {
      return !filled.isEmpty();
    }
  }

  private final List<String> filled = new ArrayList<>();

  private SettingsDefaults() {
  }

  /** {@code values} with the defaults of {@code schema} filled in for its absent properties. */
  static Filled fill(JsonNode schema, JsonObject values) {
    SettingsDefaults walker = new SettingsDefaults();
    JsonValue result = walker.walk(schema, values, "", 0);
    return new Filled((JsonObject) result, List.copyOf(walker.filled));
  }

  private JsonValue walk(JsonNode schema, JsonValue value, String pointer, int depth) {
    if (schema.has("$ref") || depth > MAX_DEPTH) {
      return value; // the form shows a reference as one JSON text box: nothing inside it is filled
    }
    if (value instanceof JsonObject object && schema.path("properties").isObject()) {
      JsonNode properties = schema.get("properties");
      Map<String, JsonValue> members = new LinkedHashMap<>(object.members());
      boolean changed = false;
      for (String name : properties.propertyNames()) {
        JsonNode property = properties.get(name);
        JsonNode fallback = property.get("default");
        if (!members.containsKey(name) && fallback != null && HiddenSettings.shown(property, name, object, properties)) {
          members.put(name, ModelJson.toJsonValue(fallback));
          filled.add(pointer + "/" + escape(name));
          changed = true;
        }
      }
      for (Map.Entry<String, JsonValue> member : members.entrySet()) {
        JsonNode property = properties.get(member.getKey());
        if (property != null) {
          JsonValue next = walk(property, member.getValue(), pointer + "/" + escape(member.getKey()), depth + 1);
          if (next != member.getValue()) {
            member.setValue(next);
            changed = true;
          }
        }
      }
      return changed ? JsonObject.of(members) : object;
    }
    if (value instanceof JsonArray array && schema.path("items").isObject()) {
      JsonNode items = schema.get("items");
      List<JsonValue> elements = null;
      for (int i = 0; i < array.size(); i++) {
        JsonValue element = array.get(i);
        JsonValue next = walk(items, element, pointer + "/" + i, depth + 1);
        if (next != element) {
          if (elements == null) {
            elements = new ArrayList<>(array.values());
          }
          elements.set(i, next);
        }
      }
      return elements == null ? array : new JsonArray(elements);
    }
    return value;
  }

  /** A JSON Pointer token (RFC 6901). */
  private static String escape(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }
}
