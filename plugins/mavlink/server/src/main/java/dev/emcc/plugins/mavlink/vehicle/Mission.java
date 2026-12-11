package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A vehicle's mission (the brief, function 15): its items as the controller sent them, so a download
 * gives them back unchanged, and a version that changes with every upload and clear. Immutable.
 */
record Mission(List<Item> items, long version) {

  /** The most items a mission may have (function 15): {@code NO_SPACE} above. */
  static final int MAX_ITEMS = 100;

  /** The items with a position (function 15), whose frame must be one of the global ones. */
  static final Set<Integer> POSITIONED = Set.of(Mav.CMD_NAV_WAYPOINT, Mav.CMD_NAV_LOITER_UNLIM, Mav.CMD_NAV_LOITER_TIME, Mav.CMD_NAV_LAND,
      Mav.CMD_NAV_TAKEOFF, Mav.CMD_DO_SET_ROI_LOCATION);
  /**
   * The items without one: frame MISSION, or a global frame whose position is not used. Besides the
   * brief's, the three QGroundControl 5.1.5 puts in a plan for a vehicle with a camera (K5's live check;
   * the owner in PCA-mavlink's session, 2026-12-09): {@code SET_CAMERA_MODE} (taken, changes nothing:
   * the camera always streams video), {@code DO_MOUNT_CONTROL} (pitch and yaw) and {@code SET_CAMERA_ZOOM}.
   */
  static final Set<Integer> UNPOSITIONED = Set.of(Mav.CMD_NAV_RETURN_TO_LAUNCH, Mav.CMD_DO_CHANGE_SPEED, Mav.CMD_DO_SET_ROI_NONE,
      Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, Mav.CMD_SET_CAMERA_MODE, Mav.CMD_DO_MOUNT_CONTROL, Mav.CMD_SET_CAMERA_ZOOM);
  /** The items the vehicle flies to or by: each reached one is reported. */
  static final Set<Integer> NAVIGATION = Set.of(Mav.CMD_NAV_WAYPOINT, Mav.CMD_NAV_LOITER_UNLIM, Mav.CMD_NAV_LOITER_TIME,
      Mav.CMD_NAV_RETURN_TO_LAUNCH, Mav.CMD_NAV_LAND, Mav.CMD_NAV_TAKEOFF);
  private static final Set<Integer> GLOBAL = Set.of(Mav.FRAME_GLOBAL, Mav.FRAME_GLOBAL_RELATIVE_ALT, Mav.FRAME_GLOBAL_INT,
      Mav.FRAME_GLOBAL_RELATIVE_ALT_INT);

  static final Mission NONE = new Mission(List.of(), 0);

  Mission {
    items = List.copyOf(items);
  }

  int size() {
    return items.size();
  }

  boolean isEmpty() {
    return items.isEmpty();
  }

  Item get(int seq) {
    return items.get(seq);
  }

  /**
   * One item, as {@code MISSION_ITEM_INT} carries it: {@code x} the latitude and {@code y} the
   * longitude in degrees × 10⁷, {@code z} the altitude in the item's frame; a parameter may be NaN
   * (e.g. a yaw that is not given).
   */
  record Item(int frame, int command, double param1, double param2, double param3, double param4, int x, int y, double z) {

    static Item of(MavMessage m) {
      return new Item((int) m.integer("frame"), (int) m.integer("command"), m.real("param1"), m.real("param2"), m.real("param3"),
          m.real("param4"), (int) m.integer("x"), (int) m.integer("y"), m.real("z"));
    }

    /** {@code MAV_MISSION_ACCEPTED}, or why an upload with this item is refused whole (function 15). */
    int check() {
      if (POSITIONED.contains(command)) {
        return GLOBAL.contains(frame) ? Mav.MISSION_ACCEPTED : Mav.MISSION_UNSUPPORTED_FRAME;
      }
      if (UNPOSITIONED.contains(command)) {
        return frame == Mav.FRAME_MISSION || GLOBAL.contains(frame) ? Mav.MISSION_ACCEPTED : Mav.MISSION_UNSUPPORTED_FRAME;
      }
      return Mav.MISSION_UNSUPPORTED;
    }

    boolean positioned() {
      return POSITIONED.contains(command);
    }

    /** Whether it names a point: latitude and longitude both 0 mean none, as for a command (function 11). */
    boolean hasPoint() {
      return positioned() && !(x == 0 && y == 0) && x != Integer.MAX_VALUE && y != Integer.MAX_VALUE;
    }

    double longitude() {
      return y / 1e7;
    }

    double latitude() {
      return x / 1e7;
    }

    /** Its altitude as metres HAE: above home in the RELATIVE_ALT frames, AMSL in the others (HAE = AMSL + geoid, APF A); NaN when not given. */
    double height(Vehicle v, double geoidHeight) {
      if (!Double.isFinite(z)) {
        return Double.NaN;
      }
      boolean relative = frame == Mav.FRAME_GLOBAL_RELATIVE_ALT || frame == Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;
      return relative ? v.ground() + z : z + geoidHeight;
    }

    MavMessage message(int seq, int to, int toComponent) {
      return MavMessage.of(Messages.MISSION_ITEM_INT).set("target_system", to).set("target_component", toComponent).set("seq", seq)
          .set("frame", frame).set("command", command).set("current", 0).set("autocontinue", 1).set("param1", param1)
          .set("param2", param2).set("param3", param3).set("param4", param4).set("x", x).set("y", y).set("z", z)
          .set("mission_type", Mav.MISSION_TYPE_MISSION).build();
    }

    JsonArray json() {
      return JsonArray.of(JsonNumber.of(frame), JsonNumber.of(command), number(param1), number(param2), number(param3), number(param4),
          JsonNumber.of(x), JsonNumber.of(y), number(z));
    }

    static @Nullable Item of(JsonValue value) {
      if (!(value instanceof JsonArray a) || a.size() != 9) {
        return null;
      }
      double[] n = new double[9];
      for (int i = 0; i < 9; i++) {
        if (a.get(i) instanceof JsonNumber number) {
          n[i] = number.doubleValue();
        } else if (a.get(i) instanceof JsonNull) {
          n[i] = Double.NaN;
        } else {
          return null;
        }
      }
      return new Item((int) n[0], (int) n[1], n[2], n[3], n[4], n[5], (int) n[6], (int) n[7], n[8]);
    }

    private static JsonValue number(double value) {
      return Double.isFinite(value) ? JsonNumber.of(value) : JsonNull.INSTANCE; // JSON has no NaN
    }
  }

  /** The plugin document {@code mission.<vehicle id>} (function 15). */
  JsonObject json() {
    List<JsonValue> list = new ArrayList<>();
    items.forEach(i -> list.add(i.json()));
    return JsonObject.builder().put("version", JsonNumber.of(version)).put("items", new JsonArray(list)).build();
  }

  /** A mission from its document, or null when the document is not one. */
  static @Nullable Mission of(JsonObject doc) {
    if (!(doc.get("version") instanceof JsonNumber version) || !(doc.get("items") instanceof JsonArray array) || array.size() > MAX_ITEMS) {
      return null;
    }
    List<Item> items = new ArrayList<>();
    for (JsonValue value : array.values()) {
      Item item = Item.of(value);
      if (item == null || item.check() != Mav.MISSION_ACCEPTED) {
        return null;
      }
      items.add(item);
    }
    return new Mission(items, (long) version.doubleValue());
  }

  /** The document key of a vehicle's mission, or null when its id cannot be one. */
  static @Nullable String documentKey(String vehicleId) {
    String key = "mission." + vehicleId.toLowerCase(java.util.Locale.ROOT);
    return dev.emcc.sdk.document.Documents.KEY_PATTERN.matcher(key).matches() && key.length() <= 128 ? key : null;
  }
}
