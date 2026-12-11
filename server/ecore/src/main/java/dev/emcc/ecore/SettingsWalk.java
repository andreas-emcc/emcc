package dev.emcc.ecore;

import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Walks a plugin's settings value with its schema, for the names it holds: the TLS credentials' (kind {@code
 * tls-credential}) and the picked layers' (kinds {@code layer} and {@code layers}). The import's warnings (ADR-0065
 * point 3) and the Certificates panel's "used by" (owner AQI) read them.
 */
final class SettingsWalk {

  private SettingsWalk() {}

  /**
   * A credential's name, or a picked layer's id (with the name it was picked under), at a place in a plugin's settings.
   *
   * @param at the place, a JSON pointer such as {@code /links/0/credential}
   * @param item the {@code name} of the nearest list item around it, or empty
   * @param implicit a credential field left empty, which names the list item's own name (the kind's meaning, data model
   *     1.9.0: "empty for the link's name"); {@code value} is then that name
   * @param enabled false where an {@code enabledWhen} or {@code visibleWhen} on the way to it is false: the plugin ignores
   *     the value
   */
  record Named(String pluginId, String at, boolean credential, String value, String name, String item, boolean implicit, boolean enabled) {}

  /** Walks a value with its schema: objects' properties, arrays' items, local {@code $ref}s. */
  static void walk(String pluginId, JsonNode root, JsonNode schema, @Nullable JsonNode value, String at, String item, List<Named> out) {
    walk(pluginId, root, schema, value, at, item, true, out);
  }

  private static void walk(String pluginId, JsonNode root, JsonNode schema, @Nullable JsonNode value, String at, String item,
      boolean enabled, List<Named> out) {
    if (value == null || value.isNull()) {
      return;
    }
    JsonNode s = resolve(root, schema, 0);
    String kind = s.path("x-emc2").path("kind").asString("");
    if (kind.equals("tls-credential")) {
      if (value.isString() && !value.stringValue().isEmpty()) {
        out.add(new Named(pluginId, at, true, value.stringValue(), "", item, false, enabled));
      } else if (value.isString() && !item.isEmpty()) {
        out.add(new Named(pluginId, at, true, item, "", item, true, enabled));
      }
      return;
    }
    if (kind.equals("layer")) {
      layerPick(pluginId, at, value, item, enabled, out);
      return;
    }
    if (kind.equals("layers") && value.isArray()) {
      for (int i = 0; i < value.size(); i++) {
        layerPick(pluginId, at + "/" + i, value.get(i), item, enabled, out);
      }
      return;
    }
    if (value.isObject()) {
      for (String name : value.propertyNames()) {
        JsonNode p = s.path("properties").path(name);
        if (!p.isMissingNode()) {
          JsonNode marks = resolve(root, p, 0).path("x-emc2");
          boolean on = enabled && holds(root, s, value, marks.get("enabledWhen"), 0) && holds(root, s, value, marks.get("visibleWhen"), 0);
          walk(pluginId, root, p, value.get(name), at + "/" + name, item, on, out);
        }
      }
    } else if (value.isArray() && s.has("items")) {
      for (int i = 0; i < value.size(); i++) {
        JsonNode v = value.get(i);
        String name = v.path("name").asString("");
        walk(pluginId, root, s.get("items"), v, at + "/" + i, name.isEmpty() ? item : name, enabled, out);
      }
    }
  }

  /**
   * A condition of {@code enabledWhen} or {@code visibleWhen} on an object's property (data model 1.3.0 and 1.11.0): a
   * sibling's value, or its {@code default}, in {@code in}; or {@code allOf} / {@code anyOf} of such. One the form cannot
   * use (no condition, an unknown sibling, an empty {@code in}, a sibling with neither value nor default) holds, as the
   * form shows the field then.
   */
  static boolean holds(JsonNode root, JsonNode objectSchema, JsonNode object, @Nullable JsonNode condition, int depth) {
    if (condition == null || !condition.isObject() || depth > 3) {
      return true;
    }
    for (String compound : List.of("allOf", "anyOf")) {
      JsonNode parts = condition.get(compound);
      if (parts != null) {
        if (!parts.isArray() || parts.isEmpty()) {
          return true;
        }
        boolean all = compound.equals("allOf");
        for (JsonNode part : parts) {
          if (holds(root, objectSchema, object, part, depth + 1) != all) {
            return !all;
          }
        }
        return all;
      }
    }
    JsonNode property = condition.get("property");
    JsonNode in = condition.get("in");
    if (property == null || !property.isString() || in == null || !in.isArray() || in.isEmpty()) {
      return true;
    }
    JsonNode sibling = objectSchema.path("properties").path(property.stringValue());
    if (sibling.isMissingNode()) {
      return true;
    }
    JsonNode v = object.get(property.stringValue());
    if (v == null || v.isNull()) {
      v = resolve(root, sibling, 0).get("default");
    }
    if (v == null || v.isNull()) {
      return true;
    }
    for (JsonNode allowed : in) {
      if (allowed.equals(v) || (allowed.isNumber() && v.isNumber() && allowed.decimalValue().compareTo(v.decimalValue()) == 0)) {
        return true;
      }
    }
    return false;
  }

  private static void layerPick(String pluginId, String at, JsonNode value, String item, boolean enabled, List<Named> out) {
    if (value.isObject() && value.path("id").isString()) {
      out.add(new Named(pluginId, at, false, value.path("id").stringValue(), value.path("name").asString(""), item, false, enabled));
    }
  }

  /** A local {@code $ref} ({@code #/$defs/...}) followed, at most a few times. */
  private static JsonNode resolve(JsonNode root, JsonNode schema, int depth) {
    JsonNode ref = schema.get("$ref");
    if (ref == null || !ref.isString() || !ref.stringValue().startsWith("#/") || depth > 8) {
      return schema;
    }
    return resolve(root, root.at(ref.stringValue().substring(1)), depth + 1);
  }
}
