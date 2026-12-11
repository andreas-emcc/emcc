package dev.emcc.plugins.uavsimulation;

import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The cameras' file (M10's V5, brief function 19; Q12 A): {@code uav-simulation-cameras.json}, which the
 * panel's Export downloads and its Import posts back. It holds a kind, the format version, the plugin's
 * version, the time, and every camera with its settings and its platform, target and output by id and
 * name. No camera has a credential, so nothing in it is secret.
 *
 * <p>{@link #read} checks a whole file before anything is added: a newer format version, a value outside
 * the settings' limits (named with its camera) or more than {@link CameraWorker#MAX_CAMERAS} cameras
 * refuse it whole. Finding the platforms, targets and outputs is the worker's, which holds them.
 *
 * @param cameras the file's cameras, in its order
 */
record CamerasFile(List<Entry> cameras) {

  /** The file's kind, so another JSON file (a scenario, say) is refused plainly. */
  static final String KIND = "uav-simulation.cameras";

  /** The format version this plugin writes and reads; a newer one is refused whole. */
  static final int FORMAT_VERSION = 1;

  /** The longest name of a platform, target or output the file may hold: names are stored and shown. */
  static final int MAX_NAME = 200;

  /** The download's name (brief function 19). */
  static final String FILE_NAME = "uav-simulation-cameras.json";

  /** An object (a platform or a target) by id and name; either may be absent. */
  record Ref(@Nullable UUID id, @Nullable String name) {}

  /** An output link by id and name. */
  record OutputRef(ChannelId id, @Nullable String name) {}

  /**
   * One camera of the file.
   *
   * @param number its place in the file, from 1, for the messages
   * @param settings its settings, without a target or an output: those are found by the worker
   */
  record Entry(int number, Ref platform, @Nullable Ref target, @Nullable OutputRef output, CameraSettings settings) {

    /** "Camera 2 (on Hawk 1)", for a message about it. */
    String label() {
      return "Camera " + number + (platform.name() == null ? "" : " (on " + platform.name() + ")");
    }
  }

  /** A file refused whole, with why. */
  static final class Refused extends Exception {
    Refused(String message) {
      super(message, null, false, false);
    }
  }

  /** A reference written to the file: {@code {"id": …, "name": …}}, either may be null. */
  static JsonObject reference(@Nullable String id, @Nullable String name) {
    return JsonObject.builder().put("id", id == null ? JsonNull.INSTANCE : JsonString.of(id))
        .put("name", name == null ? JsonNull.INSTANCE : JsonString.of(name)).build();
  }

  /** The file around {@code cameras}, as the export writes it. */
  static JsonObject write(List<JsonValue> cameras, String pluginVersion, java.time.Instant at) {
    return JsonObject.builder()
        .put("kind", JsonString.of(KIND))
        .put("formatVersion", JsonNumber.of(FORMAT_VERSION))
        .put("pluginVersion", JsonString.of(pluginVersion))
        .put("exported", JsonString.of(at.toString()))
        .put("cameras", new JsonArray(cameras))
        .build();
  }

  /**
   * Reads and checks a whole file.
   *
   * @throws Refused when it is not a cameras file, is of a newer format, holds no camera or more than
   *     {@link CameraWorker#MAX_CAMERAS}, or a camera's value is outside its limits
   */
  static CamerasFile read(@Nullable JsonValue body) throws Refused {
    return read(body, false);
  }

  /**
   * Reads and checks a whole file; {@code empty} lets it hold no camera, as a scenario's part of a
   * Simulation without cameras does (M11's V2, brief function 33).
   *
   * @throws Refused as {@link #read(JsonValue)}
   */
  static CamerasFile read(@Nullable JsonValue body, boolean empty) throws Refused {
    if (!(body instanceof JsonObject file) || !(file.get("kind") instanceof JsonString kind) || !kind.value().equals(KIND)) {
      throw new Refused("not a cameras file of uav-simulation");
    }
    if (!(file.get("formatVersion") instanceof JsonNumber n) || n.doubleValue() != Math.rint(n.doubleValue()) || n.doubleValue() < 1) {
      throw new Refused("the file has no format version this plugin reads");
    }
    if (n.doubleValue() > FORMAT_VERSION) {
      throw new Refused("the file's format version, " + n.text() + ", is newer than this plugin's, " + FORMAT_VERSION + "; nothing was imported");
    }
    if (!(file.get("cameras") instanceof JsonArray list)) {
      throw new Refused("the file has no list of cameras");
    }
    if (list.size() == 0 && !empty) {
      throw new Refused("the file holds no cameras");
    }
    if (list.size() > CameraWorker.MAX_CAMERAS) {
      throw new Refused("the file holds " + list.size() + " cameras; at most " + CameraWorker.MAX_CAMERAS + "; nothing was imported");
    }
    var entries = new ArrayList<Entry>();
    for (int i = 0; i < list.size(); i++) {
      entries.add(entry(i + 1, list.get(i)));
    }
    return new CamerasFile(List.copyOf(entries));
  }

  private static Entry entry(int number, JsonValue value) throws Refused {
    String at = "Camera " + number;
    if (!(value instanceof JsonObject camera)) {
      throw new Refused(at + " is not an object; nothing was imported");
    }
    // The platform's name first, so that every message names the camera, one about the platform's id too.
    if (camera.get("platform") instanceof JsonObject p && p.get("name") instanceof JsonString s && !s.value().isBlank()
        && s.value().codePointCount(0, s.value().length()) <= MAX_NAME) {
      at = new Entry(number, new Ref(null, s.value()), null, null, CameraSettings.DEFAULTS).label();
    }
    Ref platform = ref(camera.get("platform"), at, "platform");
    if (platform == null) {
      platform = new Ref(null, null);
    }
    Ref target = ref(camera.get("target"), at, "target");
    OutputRef output = output(camera.get("output"), at);
    if (!(camera.get("settings") instanceof JsonObject settings)) {
      throw new Refused(at + " has no settings; nothing was imported");
    }
    try {
      // The target and the output are found by the worker, so the settings' own are ignored.
      CameraSettings parsed = CameraSettings.parse(settings.without("target").without("output"), CameraSettings.DEFAULTS);
      return new Entry(number, platform, target, output, parsed);
    } catch (CameraSettings.Invalid e) {
      throw new Refused(at + ": " + e.field + ": " + e.getMessage() + "; nothing was imported");
    }
  }

  /** A platform or target: {@code null} or {@code {"id": <uuid or null>, "name": <text or null>}}. */
  private static @Nullable Ref ref(@Nullable JsonValue value, String at, String what) throws Refused {
    if (value == null || value instanceof JsonNull) {
      return null;
    }
    if (!(value instanceof JsonObject o)) {
      throw new Refused(at + ": " + what + ": {\"id\": …, \"name\": …}; nothing was imported");
    }
    UUID id = null;
    JsonValue i = o.get("id");
    if (i != null && !(i instanceof JsonNull)) {
      id = i instanceof JsonString s ? CameraSettings.uuid(s.value()) : null;
      if (id == null) {
        throw new Refused(at + ": " + what + ": its id is not an object's id; nothing was imported");
      }
    }
    return new Ref(id, name(o, at, what));
  }

  private static @Nullable OutputRef output(@Nullable JsonValue value, String at) throws Refused {
    if (value == null || value instanceof JsonNull) {
      return null;
    }
    if (value instanceof JsonObject o && o.get("id") instanceof JsonString s) {
      try {
        return new OutputRef(ChannelId.parse(s.value()), name(o, at, "output"));
      } catch (IllegalArgumentException e) {
        // refused below
      }
    }
    throw new Refused(at + ": output: {\"id\": \"plugin/link\", \"name\": …}; nothing was imported");
  }

  private static @Nullable String name(JsonObject o, String at, String what) throws Refused {
    JsonValue n = o.get("name");
    if (n == null || n instanceof JsonNull) {
      return null;
    }
    if (n instanceof JsonString s) {
      if (s.value().codePointCount(0, s.value().length()) > MAX_NAME) {
        throw new Refused(at + ": " + what + ": its name is longer than " + MAX_NAME + " characters; nothing was imported");
      }
      return s.value().isBlank() ? null : s.value();
    }
    throw new Refused(at + ": " + what + ": its name is not a text; nothing was imported");
  }
}
