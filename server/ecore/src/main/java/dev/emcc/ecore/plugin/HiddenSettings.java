package dev.emcc.ecore.plugin;

import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Owner ALR A (M11 C5): ECore drops the value of a settings field that its form hides, at start, at a save and at an
 * import, before it checks the schema. A field is hidden when its {@code x-emc2.visibleWhen} does not hold in the
 * object that holds it, by the web SDK's {@code settingsConditionHolds} (SDK 1.3.0's {@code {property, in}}, 1.11.0's
 * {@code allOf} and {@code anyOf}): a leaf holds when the sibling's value, else its {@code default}, is in {@code in},
 * and also when there is neither. A condition the form cannot use shows the field, so its value stays, as does the
 * value of a field the schema does not know. A nested field goes with its hidden object. It follows the schema's
 * {@code properties} and {@code items} as the form does; a field with a {@code $ref} is one JSON text box in the form, so
 * nothing inside it is hidden or dropped (its own {@code visibleWhen} still counts).
 */
final class HiddenSettings {

  /** How deep the schema is followed; a deeper or self-referring schema is not walked further. */
  private static final int MAX_DEPTH = 64;

  /** The web SDK's limits for a condition (SDK 1.11.0, CR-0060). */
  static final int MIN_CONDITION_ENTRIES = 2;
  static final int MAX_CONDITION_ENTRIES = 8;
  static final int MAX_CONDITION_DEPTH = 3;
  static final int MAX_CONDITION_VALUES = 32;

  /**
   * The outcome of {@link #drop}.
   *
   * @param values the values without the hidden fields' values
   * @param dropped the JSON Pointers of the values dropped
   */
  record Dropped(JsonObject values, List<String> dropped) {
    boolean changed() {
      return !dropped.isEmpty();
    }
  }

  private final List<String> dropped = new ArrayList<>();

  private HiddenSettings() {
  }

  /** The values of {@code values} that the form of {@code schema} hides, dropped. */
  static Dropped drop(JsonNode schema, JsonObject values) {
    HiddenSettings walker = new HiddenSettings();
    JsonValue result = walker.walk(schema, values, "", 0);
    return new Dropped((JsonObject) result, List.copyOf(walker.dropped));
  }

  private JsonValue walk(JsonNode schema, JsonValue value, String pointer, int depth) {
    JsonNode node = schema;
    if (node.has("$ref") || depth > MAX_DEPTH) {
      return value; // the form shows a reference as one JSON text box, with nothing hidden inside
    }
    if (value instanceof JsonObject object && node.path("properties").isObject()) {
      JsonNode properties = node.get("properties");
      Map<String, JsonValue> members = new LinkedHashMap<>();
      boolean changed = false;
      for (Map.Entry<String, JsonValue> member : object.members().entrySet()) {
        String name = member.getKey();
        JsonNode property = properties.get(name);
        String at = pointer + "/" + escape(name);
        if (property == null) {
          members.put(name, member.getValue());
          continue;
        }
        if (!shown(property, name, object, properties)) {
          dropped.add(at);
          changed = true;
          continue;
        }
        JsonValue next = walk(property, member.getValue(), at, depth + 1);
        changed |= next != member.getValue();
        members.put(name, next);
      }
      return changed ? JsonObject.of(members) : object;
    }
    if (value instanceof JsonArray array && node.path("items").isObject()) {
      JsonNode items = node.get("items");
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

  /** Whether the form shows the field {@code name}: no {@code visibleWhen}, one it cannot use, or one that holds. */
  static boolean shown(JsonNode property, String name, JsonObject holder, JsonNode properties) {
    JsonNode when = visibleWhen(property);
    if (when == null) {
      return true;
    }
    Set<String> siblings = new HashSet<>(properties.propertyNames());
    if (problem(when, siblings, name, 1)) {
      return true;
    }
    return holds(when, holder, properties);
  }

  /** The field's own {@code x-emc2.visibleWhen}, as the form reads it (never through a reference); null without one. */
  private static @Nullable JsonNode visibleWhen(JsonNode property) {
    return property.path("x-emc2").get("visibleWhen");
  }

  /** The web SDK's {@code conditionProblem}: true when the form cannot use the condition. */
  static boolean problem(JsonNode condition, Set<String> siblings, String self, int level) {
    if (!condition.isObject()) {
      return true;
    }
    String compound = condition.has("allOf") ? "allOf" : condition.has("anyOf") ? "anyOf" : null;
    if (compound != null) {
      if (condition.size() != 1 || level >= MAX_CONDITION_DEPTH) {
        return true;
      }
      JsonNode entries = condition.get(compound);
      if (!entries.isArray() || entries.size() < MIN_CONDITION_ENTRIES || entries.size() > MAX_CONDITION_ENTRIES) {
        return true;
      }
      for (JsonNode entry : entries) {
        if (problem(entry, siblings, self, level + 1)) {
          return true;
        }
      }
      return false;
    }
    for (String key : condition.propertyNames()) {
      if (!key.equals("property") && !key.equals("in")) {
        return true;
      }
    }
    JsonNode property = condition.get("property");
    if (property == null || !property.isString() || property.stringValue().isEmpty()
        || !siblings.contains(property.stringValue()) || property.stringValue().equals(self)) {
      return true;
    }
    JsonNode in = condition.get("in");
    if (in == null || !in.isArray() || in.isEmpty() || in.size() > MAX_CONDITION_VALUES) {
      return true;
    }
    for (JsonNode v : in) {
      if (!(v.isString() || v.isNumber() || v.isBoolean())) {
        return true;
      }
    }
    return false;
  }

  /** The web SDK's {@code settingsConditionHolds} for a usable condition. */
  private static boolean holds(JsonNode condition, JsonObject holder, JsonNode properties) {
    if (condition.has("allOf")) {
      for (JsonNode c : condition.get("allOf")) {
        if (!holds(c, holder, properties)) {
          return false;
        }
      }
      return true;
    }
    if (condition.has("anyOf")) {
      for (JsonNode c : condition.get("anyOf")) {
        if (holds(c, holder, properties)) {
          return true;
        }
      }
      return false;
    }
    String name = condition.get("property").stringValue();
    JsonValue value = holder.get(name);
    if (value == null) {
      JsonNode sibling = properties.get(name);
      JsonNode fallback = sibling == null ? null : sibling.get("default");
      if (fallback == null) {
        return true;
      }
      value = scalar(fallback);
      if (value == null) {
        return false; // an object or array default equals no value in in
      }
    }
    for (JsonNode v : condition.get("in")) {
      if (value.equals(scalar(v))) {
        return true;
      }
    }
    return false;
  }

  /** A string, number or boolean as the SDK's value; null for any other node (null too, as JSON's null is in no {@code in}). */
  private static @Nullable JsonValue scalar(JsonNode node) {
    if (node.isString()) {
      return new JsonString(node.stringValue());
    }
    if (node.isNumber()) {
      return JsonNumber.of(node.decimalValue());
    }
    if (node.isBoolean()) {
      return JsonBoolean.of(node.booleanValue());
    }
    return null;
  }

  /** A JSON Pointer token (RFC 6901). */
  private static String escape(String name) {
    return name.replace("~", "~0").replace("/", "~1");
  }
}
