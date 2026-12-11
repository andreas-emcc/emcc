package dev.emcc.plugins.uavsimulation;

import dev.emcc.plugins.uavsimulation.pose.Command;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import org.jspecify.annotations.Nullable;

/**
 * The camera-control item's payload (M11, brief section 12.2) as a {@link Command}. ECore has checked
 * it against the kind's schema at send, so this reads it without second-guessing; a payload it cannot
 * read gives {@code null}, which the worker counts as dropped.
 */
final class ControlJson {

  private ControlJson() {}

  /** The command in {@code payload}, or {@code null} when it is not one. */
  static @Nullable Command command(JsonObject payload) {
    try {
      double fov = number(payload.getObject("fieldOfView").get("horizontal"));
      if (payload.get("pointing") instanceof JsonObject p) {
        boolean north = p.get("relativeTo") instanceof JsonString s && s.value().equals("north");
        return new Command.Aimed(number(p.get("azimuth")), number(p.get("depression")), north, fov);
      }
      if (payload.get("lookAt") instanceof JsonArray a && a.size() == 3) {
        return new Command.LookAt(number(a.get(0)), number(a.get(1)), number(a.get(2)), fov);
      }
      return null;
    } catch (RuntimeException e) {
      return null; // a missing member or a value the geometry cannot use
    }
  }

  private static double number(@Nullable JsonValue v) {
    if (v instanceof JsonNumber n) {
      return n.bigDecimalValue().doubleValue();
    }
    throw new IllegalArgumentException("not a number: " + v);
  }
}
