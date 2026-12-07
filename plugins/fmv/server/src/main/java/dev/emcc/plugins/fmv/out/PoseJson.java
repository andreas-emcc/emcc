package dev.emcc.plugins.fmv.out;

import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Reads the payload of an {@code fmv.camera-pose} item (brief section 10.1) into a {@link Pose}.
 * ECore has checked it against the kind's schema at {@code send} (PQ2 A); this reads it again
 * without trusting that, and a payload it cannot read is refused with the reason.
 */
public final class PoseJson {

  /** The kind's id. */
  public static final String KIND = "fmv.camera-pose";

  private PoseJson() {}

  /**
   * The pose of a payload.
   *
   * @throws IllegalArgumentException with the first thing wrong in it
   */
  public static Pose read(JsonObject payload) {
    JsonObject platform = object(payload, "platform");
    JsonObject pointing = object(payload, "pointing");
    JsonObject fov = object(payload, "fieldOfView");
    JsonObject frame = object(payload, "frame");
    if (!(platform.get("position") instanceof JsonArray position) || position.size() != 3) {
      throw new IllegalArgumentException("platform.position is [longitude, latitude, height]");
    }
    Instant time;
    try {
      time = Instant.parse(text(payload, "time"));
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException("time is not ISO 8601 UTC: " + e.getParsedString());
    }
    return new Pose(
        text(payload, "camera"),
        time,
        new Pose.Platform(element(position, 0), element(position, 1), element(position, 2), number(platform, "heading"), number(platform, "pitch"),
            number(platform, "roll"), optionalText(platform, "name")),
        new Pose.Pointing(number(pointing, "azimuth"), number(pointing, "depression"), number(pointing, "roll")),
        number(fov, "horizontal"),
        number(fov, "vertical"),
        whole(frame, "width"),
        whole(frame, "height"),
        whole(frame, "rate"),
        optionalText(payload, "mission"));
  }

  /**
   * Whether a payload asks for the data overlay (CR-0055; brief 10.1 point 1, function 27): its
   * {@code overlay}, absent meaning {@code false}.
   *
   * @throws IllegalArgumentException when it is there and not a boolean
   */
  public static boolean overlay(JsonObject payload) {
    JsonValue v = payload.get("overlay");
    if (v == null) {
      return false;
    }
    if (!(v instanceof JsonBoolean b)) {
      throw new IllegalArgumentException("overlay is true or false");
    }
    return b.value();
  }

  /** The highest model softness (owner AKT A). */
  public static final int MAX_SOFTNESS = 3;

  /**
   * How soft a payload asks its models to be drawn (owner AKT A, 2026-11-30; ADR-0067 point 5): its
   * {@code modelSoftness}, 0 (off) to {@link #MAX_SOFTNESS}, absent meaning 0.
   *
   * @throws IllegalArgumentException when it is there and not a whole number from 0 to 3
   */
  public static int modelSoftness(JsonObject payload) {
    if (payload.get("modelSoftness") == null) {
      return 0;
    }
    if (!(payload.get("modelSoftness") instanceof JsonNumber n) || n.doubleValue() != Math.rint(n.doubleValue()) || n.doubleValue() < 0
        || n.doubleValue() > MAX_SOFTNESS) {
      throw new IllegalArgumentException("modelSoftness is a whole number from 0 to " + MAX_SOFTNESS);
    }
    return (int) n.doubleValue();
  }

  /**
   * The tracks a payload asks to draw (CR-0059 part 3; brief section 12 function 39): its {@code
   * objects}, or {@code null} when it has none, as a camera with its 3D models checkbox off sends it.
   *
   * @throws IllegalArgumentException with the first thing wrong in it
   */
  public static @Nullable List<Track> objects(JsonObject payload) {
    JsonValue v = payload.get("objects");
    if (v == null) {
      return null;
    }
    if (!(v instanceof JsonArray a) || a.size() > Track.MAX) {
      throw new IllegalArgumentException("objects is a list of at most " + Track.MAX + " tracks");
    }
    List<Track> tracks = new ArrayList<>(a.size());
    for (JsonValue e : a.values()) {
      if (!(e instanceof JsonObject o) || !TRACK_MEMBERS.containsAll(o.members().keySet())) {
        throw new IllegalArgumentException("a track has id, symbol, position, heading and label only");
      }
      JsonObject symbol = object(o, "symbol");
      JsonObject label = object(o, "label");
      if (!(o.get("position") instanceof JsonArray position) || position.size() < 2 || position.size() > 3) {
        throw new IllegalArgumentException("a track's position is [longitude, latitude] or [longitude, latitude, height]");
      }
      tracks.add(new Track(text(o, "id"), text(symbol, "standard"), text(symbol, "sidc"), element(position, 0), element(position, 1),
          position.size() == 3 ? element(position, 2) : null, number(o, "heading"), text(label, "policy"), text(label, "classification")));
    }
    return List.copyOf(tracks);
  }

  private static final Set<String> TRACK_MEMBERS = Set.of("id", "symbol", "position", "heading", "label");

  private static JsonObject object(JsonObject o, String key) {
    if (o.get(key) instanceof JsonObject v) {
      return v;
    }
    throw new IllegalArgumentException(key + " is missing");
  }

  private static String text(JsonObject o, String key) {
    if (o.get(key) instanceof JsonString s) {
      return s.value();
    }
    throw new IllegalArgumentException(key + " is missing");
  }

  private static @Nullable String optionalText(JsonObject o, String key) {
    return o.get(key) instanceof JsonString s ? s.value() : null;
  }

  private static double number(JsonObject o, String key) {
    if (o.get(key) instanceof JsonNumber n && Double.isFinite(n.doubleValue())) {
      return n.doubleValue();
    }
    throw new IllegalArgumentException(key + " is not a number");
  }

  private static double element(JsonArray a, int i) {
    JsonValue v = a.get(i);
    if (v instanceof JsonNumber n && Double.isFinite(n.doubleValue())) {
      return n.doubleValue();
    }
    throw new IllegalArgumentException("a position holds numbers");
  }

  private static int whole(JsonObject o, String key) {
    double v = number(o, key);
    if (v != Math.rint(v) || Math.abs(v) > 100_000) {
      throw new IllegalArgumentException(key + " is a whole number");
    }
    return (int) v;
  }
}
