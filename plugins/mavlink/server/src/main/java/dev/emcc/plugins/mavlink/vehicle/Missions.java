package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * A vehicle's mission (the brief, function 15): the mission protocol (upload, download, clear), its
 * start, and its run, one step at a time before {@link Flight} flies the vehicle.
 *
 * <p><b>Upload:</b> {@code MISSION_COUNT}, then {@code MISSION_REQUEST_INT} for each item in turn,
 * asked again after 1.5 s up to 5 times, then {@code MISSION_ACK}. The mission is replaced only when
 * every item has arrived; a new upload cancels the one in progress. An upload needs no hand-over: it
 * flies nothing. <b>Running</b> it does: {@code MISSION_START} or the mode AUTO.MISSION, armed, or disarmed
 * on the ground, where it waits to be armed.
 */
final class Missions {

  private Missions() {}

  /** How long the vehicle waits for an item before it asks again, and how often it asks again. */
  static final Duration ASK_AGAIN = Duration.ofMillis(1_500);
  static final int TRIES = 5;
  /** A waypoint's acceptance radius when its {@code param2} is 0, metres. */
  static final double ACCEPTANCE = 10;
  /** A multirotor has reached an item's altitude within this, metres. */
  static final double ACCEPTANCE_HEIGHT = 2;

  static final String UPLOADED = "missions uploaded";

  private static final Set<Integer> IDS = Set.of(Messages.MISSION_COUNT.id(), Messages.MISSION_ITEM_INT.id(), Messages.MISSION_REQUEST_LIST.id(),
      Messages.MISSION_REQUEST_INT.id(), Messages.MISSION_CLEAR_ALL.id(), Messages.MISSION_ACK.id());

  /** The answer to a mission message: what to send back, and the counter to count, if any. */
  record Answer(List<MavMessage> messages, @Nullable String counter) {}

  static boolean handles(int id) {
    return IDS.contains(id);
  }

  // ---- the protocol ----

  static Answer answer(Vehicle v, int from, int fromComponent, MavMessage m, Instant now) {
    int id = m.id();
    int type = (int) m.integer("mission_type");
    if (id == Messages.MISSION_REQUEST_LIST.id()) {
      int count = type == Mav.MISSION_TYPE_MISSION ? v.mission.size() : 0; // no fence, no rally points
      return new Answer(List.of(MavMessage.of(Messages.MISSION_COUNT).set("target_system", from).set("target_component", fromComponent)
          .set("count", count).set("mission_type", type).build()), null);
    }
    if (id == Messages.MISSION_REQUEST_INT.id()) {
      int seq = (int) m.integer("seq");
      if (type != Mav.MISSION_TYPE_MISSION || seq >= v.mission.size()) {
        return new Answer(List.of(ack(from, fromComponent, Mav.MISSION_INVALID_SEQUENCE, type)), null);
      }
      return new Answer(List.of(v.mission.get(seq).message(seq, from, fromComponent)), null);
    }
    if (id == Messages.MISSION_CLEAR_ALL.id()) {
      if (type == Mav.MISSION_TYPE_MISSION) {
        v.upload = null;
        replace(v, List.of());
      }
      return new Answer(List.of(ack(from, fromComponent, Mav.MISSION_ACCEPTED, type)), null);
    }
    if (id == Messages.MISSION_COUNT.id()) {
      long count = m.integer("count");
      if (type != Mav.MISSION_TYPE_MISSION) {
        return new Answer(List.of(ack(from, fromComponent, Mav.MISSION_UNSUPPORTED, type)), null); // a mission's upload goes on
      }
      v.upload = null; // a new upload cancels the old one
      if (count > Mission.MAX_ITEMS) {
        return new Answer(List.of(ack(from, fromComponent, Mav.MISSION_NO_SPACE, type)), null);
      }
      if (count == 0) {
        replace(v, List.of());
        return new Answer(List.of(ack(from, fromComponent, Mav.MISSION_ACCEPTED, type)), null);
      }
      Vehicle.Upload u = new Vehicle.Upload((int) count, from, fromComponent, now);
      v.upload = u;
      return new Answer(List.of(request(u)), null);
    }
    if (id == Messages.MISSION_ITEM_INT.id()) {
      return item(v, from, m, type, now);
    }
    return new Answer(List.of(), null); // MISSION_ACK: a download ended
  }

  private static Answer item(Vehicle v, int from, MavMessage m, int type, Instant now) {
    Vehicle.Upload u = v.upload;
    if (u == null || from != u.from || type != Mav.MISSION_TYPE_MISSION) {
      return new Answer(List.of(), null); // not asked for
    }
    int seq = (int) m.integer("seq");
    int next = u.items.size();
    if (seq != next) {
      // An item it already has (sent twice) is ignored; one ahead of it gets the right one asked for.
      return new Answer(seq < next ? List.of() : List.of(request(u)), null);
    }
    Mission.Item item = Mission.Item.of(m);
    int result = item.check();
    if (result != Mav.MISSION_ACCEPTED) {
      v.upload = null; // refused whole (function 15)
      return new Answer(List.of(ack(u.from, u.fromComponent, result, type)), null);
    }
    u.items.add(item);
    if (u.items.size() == u.count) {
      v.upload = null;
      replace(v, u.items);
      return new Answer(List.of(ack(u.from, u.fromComponent, Mav.MISSION_ACCEPTED, type)), UPLOADED);
    }
    u.askedAt = now;
    u.tries = 0;
    return new Answer(List.of(request(u)), null);
  }

  /** The item asked for again after {@link #ASK_AGAIN}, at most {@link #TRIES} times; then the upload is cancelled. */
  static List<MavMessage> retry(Vehicle v, Instant now) {
    Vehicle.Upload u = v.upload;
    if (u == null || now.isBefore(u.askedAt.plus(ASK_AGAIN))) {
      return List.of();
    }
    if (u.tries >= TRIES) {
      v.upload = null;
      return List.of(ack(u.from, u.fromComponent, Mav.MISSION_OPERATION_CANCELLED, Mav.MISSION_TYPE_MISSION));
    }
    u.tries++;
    u.askedAt = now;
    return List.of(request(u));
  }

  private static MavMessage request(Vehicle.Upload u) {
    return MavMessage.of(Messages.MISSION_REQUEST_INT).set("target_system", u.from).set("target_component", u.fromComponent)
        .set("seq", u.items.size()).set("mission_type", Mav.MISSION_TYPE_MISSION).build();
  }

  private static MavMessage ack(int to, int toComponent, int result, int type) {
    return MavMessage.of(Messages.MISSION_ACK).set("target_system", to).set("target_component", toComponent).set("type", result)
        .set("mission_type", type).build();
  }

  /** A new mission (or none): a running one stops where the vehicle is, and the new one waits to be started. */
  private static void replace(Vehicle v, List<Mission.Item> items) {
    v.mission = new Mission(items, v.mission.version() + 1);
    if (v.mode == Vehicle.Mode.MISSION) {
      stop(v);
    }
    v.current = 0;
    v.atItem = false;
    v.itemBegun = false;
    v.holdLeft = 0;
    v.missionDone = false;
    v.missionStarted = false;
  }

  /** Leaves the mission: in the air it holds where it is, on the ground it stands ready. */
  private static void stop(Vehicle v) {
    if (v.onGround()) {
      v.mode = Vehicle.Mode.READY;
    } else {
      v.holdHere();
    }
  }

  // ---- running it ----

  /**
   * {@code MISSION_START} from {@code first}, or the mode AUTO.MISSION ({@code first} −1: from the
   * current item, or from the start once it ran to its end). On the ground its first position item
   * must be a take-off (function 15); disarmed there, it waits in Mission mode and starts once armed,
   * as PX4 does: QGroundControl's Start Mission sets the mode first and arms after (K5's live check;
   * the owner in PCA-mavlink's session, 2026-12-09, instead of function 15's "while armed").
   */
  static int start(Vehicle v, int first) {
    Mission mission = v.mission;
    if (mission.isEmpty() || !v.armed && !v.onGround()) {
      return Mav.RESULT_DENIED;
    }
    int seq = first >= 0 ? first : v.missionDone ? 0 : v.current;
    if (seq >= mission.size()) {
      return Mav.RESULT_DENIED;
    }
    if (v.onGround()) {
      Mission.Item firstNav = null;
      for (int i = seq; i < mission.size() && firstNav == null; i++) {
        if (Mission.NAVIGATION.contains(mission.get(i).command())) {
          firstNav = mission.get(i);
        }
      }
      if (firstNav == null || firstNav.command() != Mav.CMD_NAV_TAKEOFF) {
        return Mav.RESULT_DENIED;
      }
    }
    if (v.mode == Vehicle.Mode.MISSION && first < 0) {
      return Mav.RESULT_ACCEPTED; // already running
    }
    v.current = seq;
    v.atItem = false;
    v.itemBegun = false;
    v.holdLeft = 0;
    v.missionDone = false;
    v.missionStarted = true;
    v.mode = Vehicle.Mode.MISSION;
    v.resume = null;
    return Mav.RESULT_ACCEPTED;
  }

  /**
   * One step of a running mission, before {@link Flight#step}: it sets what the vehicle flies to,
   * does the items that need no flying at once, and moves on when an item is reached and held.
   *
   * @return the items reached in this step, for {@code MISSION_ITEM_REACHED}
   */
  static List<Integer> run(Vehicle v, double dt, double geoidHeight) {
    List<Integer> reached = new ArrayList<>();
    Mission mission = v.mission;
    if (v.mode != Vehicle.Mode.MISSION) {
      return reached;
    }
    if (mission.isEmpty() || v.current >= mission.size()) {
      stop(v);
      return reached;
    }
    if (v.onGround() && !v.armed) {
      return reached; // waits to be armed
    }
    for (int guard = 0; guard <= mission.size() && v.mode == Vehicle.Mode.MISSION; guard++) {
      int seq = v.current;
      Mission.Item item = mission.get(seq);
      if (!v.itemBegun) {
        v.itemBegun = true;
        if (begin(v, item, geoidHeight)) {
          if (Mission.NAVIGATION.contains(item.command())) {
            reached.add(seq); // a land or a return: reported as it starts, and the mission ends with it
          }
          if (v.mode == Vehicle.Mode.MISSION) {
            next(v); // an item that needs no flying
            continue;
          }
          return reached;
        }
      }
      if (!v.atItem) {
        if (!reached(v, item)) {
          return reached; // Flight flies it there
        }
        v.atItem = true;
        v.holdLeft = holdTime(item);
        reached.add(seq);
      }
      v.holdLeft -= v.holdLeft == Double.POSITIVE_INFINITY ? 0 : dt;
      if (v.holdLeft > 0) {
        return reached; // holds at the item
      }
      next(v);
      dt = 0; // the next item starts in this step
    }
    return reached;
  }

  /**
   * Starts an item: sets where the vehicle flies to. Returns true for an item done as it starts (the
   * camera's and the speed's, a land, a return); false for one the vehicle must reach.
   */
  private static boolean begin(Vehicle v, Mission.Item item, double geoidHeight) {
    double height = item.height(v, geoidHeight);
    switch (item.command()) {
      case Mav.CMD_DO_CHANGE_SPEED -> Commands.changeSpeed(v, item.param2());
      case Mav.CMD_DO_SET_ROI_LOCATION -> {
        if (v.cameraUp && item.hasPoint()) {
          v.camera.lookAt(item.longitude(), item.latitude(), Double.isFinite(height) ? height : v.ground());
        }
      }
      case Mav.CMD_DO_SET_ROI_NONE -> {
        if (v.cameraUp) {
          v.camera.lookAtNone(v);
        }
      }
      case Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW -> {
        if (v.cameraUp) {
          v.camera.pitchYaw(item.param1(), item.param2(), item.param3(), item.param4(), item.x(), v); // x is param5, the flags
        }
      }
      case Mav.CMD_DO_MOUNT_CONTROL -> {
        if (v.cameraUp) {
          v.camera.pitchYaw(item.param1(), item.param3(), Double.NaN, Double.NaN, 0, v); // degrees, yaw relative to the vehicle; roll, altitude, position not used
        }
      }
      case Mav.CMD_SET_CAMERA_ZOOM -> {
        if (v.cameraUp && Double.isFinite(item.param2())) {
          switch ((int) item.param1()) {
            case Mav.ZOOM_TYPE_RANGE -> v.camera.zoomTo(item.param2());
            case Mav.ZOOM_TYPE_STEP -> v.camera.zoomSteps(item.param2());
            default -> { } // continuous makes no sense in a mission; focal length and field of view are not offered
          }
        }
      }
      case Mav.CMD_SET_CAMERA_MODE -> { } // the camera always streams video (a deviation, in the Administrators Manual)
      case Mav.CMD_NAV_LAND -> {
        if (v.onGround()) {
          v.mode = Vehicle.Mode.READY;
        } else {
          Commands.landAt(v, item.hasPoint() ? item.longitude() : v.longitude, item.hasPoint() ? item.latitude() : v.latitude);
        }
        v.missionDone = true;
      }
      case Mav.CMD_NAV_RETURN_TO_LAUNCH -> {
        if (Commands.returnHome(v) != Mav.RESULT_ACCEPTED) {
          v.mode = Vehicle.Mode.READY; // on the ground: home is where it is
        }
        v.missionDone = true;
      }
      case Mav.CMD_NAV_TAKEOFF -> {
        double target = Double.isFinite(height) && height >= v.ground() + 1 ? height : v.ground() + Flight.TAKEOFF_HEIGHT;
        v.targetLongitude = v.longitude;
        v.targetLatitude = v.latitude;
        v.targetHeight = target; // in the air: it climbs or descends to it where it is
        if (v.onGround()) {
          v.landedState = Mav.LANDED_TAKEOFF;
          v.armedOnGround = 0;
        }
        return false;
      }
      default -> { // a waypoint or a loiter: to its point, or where it is; at its altitude, or the one it flies at
        v.targetLongitude = item.hasPoint() ? item.longitude() : v.longitude;
        v.targetLatitude = item.hasPoint() ? item.latitude() : v.latitude;
        if (Double.isFinite(height) && height >= v.ground() + 1) {
          v.targetHeight = height;
        }
        return false;
      }
    }
    return true;
  }

  /** Whether the vehicle has reached the item it flies to. */
  private static boolean reached(Vehicle v, Mission.Item item) {
    if (item.command() == Mav.CMD_NAV_TAKEOFF) {
      return v.landedState == Mav.LANDED_IN_AIR && Math.abs(v.height - v.targetHeight) < 1;
    }
    double radius = item.command() == Mav.CMD_NAV_WAYPOINT && item.param2() > 0 ? item.param2() : ACCEPTANCE;
    double distance = Flight.distance(v, v.targetLongitude, v.targetLatitude);
    if (v.config.kind() == VehicleConfig.Kind.FIXED_WING) {
      // Within the radius, or passed it: the point behind its wing, near enough (it does not circle a 10 m radius).
      return distance <= radius || distance < 2 * Flight.LOITER_RADIUS && Math.abs(Flight.wrap(Flight.bearing(v, v.targetLongitude, v.targetLatitude) - v.course)) > 90;
    }
    return distance <= radius && Math.abs(v.height - v.targetHeight) <= ACCEPTANCE_HEIGHT;
  }

  /** Seconds it holds at a reached item: a waypoint's and a timed loiter's {@code param1}, for ever at an unlimited loiter. */
  private static double holdTime(Mission.Item item) {
    return switch (item.command()) {
      case Mav.CMD_NAV_LOITER_UNLIM -> Double.POSITIVE_INFINITY;
      case Mav.CMD_NAV_WAYPOINT, Mav.CMD_NAV_LOITER_TIME -> Double.isFinite(item.param1()) ? Math.max(0, item.param1()) : 0;
      default -> 0;
    };
  }

  /** On to the next item; after the last it holds at the last point (function 15). */
  private static void next(Vehicle v) {
    v.atItem = false;
    v.itemBegun = false;
    v.holdLeft = 0;
    if (v.current + 1 >= v.mission.size()) {
      v.missionDone = true;
      if (v.mode == Vehicle.Mode.MISSION) {
        if (v.onGround()) {
          v.mode = Vehicle.Mode.READY;
        } else {
          v.mode = Vehicle.Mode.HOLD; // at its target: the last item's point
        }
      }
      return;
    }
    v.current++;
  }

  /** {@code MISSION_CURRENT}'s {@code mission_state} (MISSION_STATE). */
  static int state(Vehicle v) {
    if (v.mission.isEmpty()) {
      return Mav.MISSION_STATE_NO_MISSION;
    }
    if (v.mode == Vehicle.Mode.MISSION) {
      return Mav.MISSION_STATE_ACTIVE;
    }
    if (v.missionDone) {
      return Mav.MISSION_STATE_COMPLETE;
    }
    return v.missionStarted ? Mav.MISSION_STATE_PAUSED : Mav.MISSION_STATE_NOT_STARTED;
  }
}
