package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * The answers to the controller's messages for one vehicle (the brief, functions 10 and 11): the
 * requests for messages, the parameter protocol with the parameters of {@link Params} (K1 found that
 * QGroundControl does not accept none, M4), the mission protocol ({@link Missions}), and the commands.
 *
 * <p>Every command that flies the vehicle or points its camera is {@code DENIED} while the vehicle is
 * not handed over (function 22). Handed over, the flying commands change what it was told, and
 * {@link Flight} flies it, and the camera's change its {@link Camera}. Without a camera the controller can
 * point (no {@code uav-simulation} channel, function 17) the camera's are {@code UNSUPPORTED}.
 */
final class Commands {

  private Commands() {}

  /**
   * What to send back, and the counter to count, if any. {@code component} answers (the one the
   * message was for, as QGroundControl matches a {@code COMMAND_ACK} by it); a requested message
   * comes from its own component ({@link Telemetry#componentOf}).
   */
  record Reply(List<MavMessage> messages, @Nullable String counter, int component) {

    Reply(List<MavMessage> messages, @Nullable String counter) {
      this(messages, counter, Mav.COMP_AUTOPILOT);
    }
  }

  /** MAV_FRAME: the frames a command's position may be in (function 11; no terrain frames, M7). */
  static final int FRAME_GLOBAL = Mav.FRAME_GLOBAL;
  static final int FRAME_GLOBAL_RELATIVE_ALT = Mav.FRAME_GLOBAL_RELATIVE_ALT;
  static final int FRAME_GLOBAL_INT = Mav.FRAME_GLOBAL_INT;
  static final int FRAME_GLOBAL_RELATIVE_ALT_INT = Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;

  /** {@code COMPONENT_ARM_DISARM}'s magic number that forces it; a disarm in the air is refused anyway (M5). */
  static final int FORCE = 21_196;

  /** The commands that fly a vehicle or point its camera (function 11): DENIED while not handed over. */
  static final Set<Integer> CONTROL = Set.of(Mav.CMD_COMPONENT_ARM_DISARM, Mav.CMD_NAV_TAKEOFF, Mav.CMD_NAV_LAND, Mav.CMD_NAV_RETURN_TO_LAUNCH,
      Mav.CMD_DO_REPOSITION, Mav.CMD_DO_CHANGE_SPEED, Mav.CMD_DO_CHANGE_ALTITUDE, Mav.CMD_DO_SET_MODE, Mav.CMD_DO_PAUSE_CONTINUE,
      Mav.CMD_MISSION_START, Mav.CMD_DO_SET_MISSION_CURRENT);

  /** The commands that point the camera (function 18): UNSUPPORTED without a camera to point, then DENIED while not handed over. */
  static final Set<Integer> CAMERA = Set.of(Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, Mav.CMD_DO_GIMBAL_MANAGER_CONFIGURE, Mav.CMD_DO_SET_ROI_LOCATION,
      Mav.CMD_DO_SET_ROI_NONE, Mav.CMD_SET_CAMERA_ZOOM);

  /** The commands with a position or an altitude, whose {@code COMMAND_INT} frame must be one of function 11's. */
  static final Set<Integer> POSITIONED = Set.of(Mav.CMD_NAV_TAKEOFF, Mav.CMD_NAV_LAND, Mav.CMD_DO_REPOSITION, Mav.CMD_DO_CHANGE_ALTITUDE);

  /** The messages {@code REQUEST_MESSAGE} may ask for. */
  static final Set<Integer> REQUESTABLE = Set.of(Messages.HEARTBEAT.id(), Messages.SYS_STATUS.id(), Messages.GPS_RAW_INT.id(), Messages.ATTITUDE.id(),
      Messages.GLOBAL_POSITION_INT.id(), Messages.VFR_HUD.id(), Messages.HOME_POSITION.id(), Messages.EXTENDED_SYS_STATE.id(),
      Messages.AUTOPILOT_VERSION.id(), Messages.PROTOCOL_VERSION.id(), Messages.MISSION_CURRENT.id());

  /** The camera's and gimbal's messages, requestable only with a camera to point (function 19). */
  static final Set<Integer> CAMERA_REQUESTABLE = Set.of(Messages.CAMERA_INFORMATION.id(), Messages.CAMERA_SETTINGS.id(),
      Messages.CAMERA_CAPTURE_STATUS.id(), Messages.VIDEO_STREAM_INFORMATION.id(), Messages.GIMBAL_MANAGER_INFORMATION.id(),
      Messages.GIMBAL_MANAGER_STATUS.id(), Messages.GIMBAL_DEVICE_ATTITUDE_STATUS.id());

  /**
   * A command's arguments, its position and altitude turned into emcc's: degrees, and metres HAE.
   *
   * @param longitude degrees, or NaN when not given
   * @param latitude degrees, or NaN when not given
   * @param height the position's altitude, metres HAE, or NaN when not given
   * @param frameOk the position's frame is one this plugin takes
   */
  record Arguments(int command, double[] params, double longitude, double latitude, double height, boolean frameOk) {

    double param(int n) {
      return params[n - 1];
    }

    boolean hasPoint() {
      return Double.isFinite(longitude) && Double.isFinite(latitude) && !(longitude == 0 && latitude == 0);
    }
  }

  /**
   * @param from the sender's system id, {@code fromComponent} its component: the answers' targets
   * @param geoidHeight the link's, for altitudes
   */
  static Reply answer(Vehicle v, int from, int fromComponent, MavMessage m, double geoidHeight, long epochMicros, long bootMs) {
    int id = m.id();
    if (id == Messages.COMMAND_LONG.id() || id == Messages.COMMAND_INT.id()) {
      Arguments a = arguments(v, m, geoidHeight);
      Reply r = command(v, from, fromComponent, a, geoidHeight, epochMicros, bootMs);
      return new Reply(r.messages(), r.counter(), responder(v, (int) m.integer("target_component")));
    }
    if (id == Messages.GIMBAL_MANAGER_SET_PITCHYAW.id()) {
      // Gimbal Protocol v2's message: radians, no answer.
      int result = !v.cameraUp ? Mav.RESULT_UNSUPPORTED : !v.handedOver ? Mav.RESULT_DENIED : Mav.RESULT_ACCEPTED;
      if (result == Mav.RESULT_ACCEPTED) {
        v.camera.pitchYaw(Math.toDegrees(m.real("pitch")), Math.toDegrees(m.real("yaw")), Math.toDegrees(m.real("pitch_rate")),
            Math.toDegrees(m.real("yaw_rate")), (int) m.integer("flags"), v);
      }
      return new Reply(List.of(), counter(result));
    }
    if (id == Messages.SET_MODE.id()) {
      // As DO_SET_MODE, but with no COMMAND_ACK: the heartbeat shows the mode it took.
      long custom = m.integer("custom_mode");
      int result = v.handedOver ? setMode(v, (int) (custom >>> 16) & 0xFF, (int) (custom >>> 24) & 0xFF) : Mav.RESULT_DENIED;
      return new Reply(List.of(), counter(result));
    }
    if (id == Messages.PARAM_REQUEST_LIST.id()) {
      List<Params.Param> params = Params.of(v.config);
      List<MavMessage> all = new ArrayList<>();
      for (int p = 0; p < params.size(); p++) {
        all.add(Params.value(params, p));
      }
      return new Reply(List.copyOf(all), null);
    }
    if (id == Messages.PARAM_REQUEST_READ.id() || id == Messages.PARAM_SET.id()) {
      long index = id == Messages.PARAM_SET.id() ? -1 : m.integer("param_index");
      MavMessage value = Params.read(Params.of(v.config), index, m.text("param_id"));
      return new Reply(value == null ? List.of() : List.of(value), null); // unknown (e.g. _HASH_CHECK): no answer; a set changes nothing
    }
    if (Missions.handles(id)) {
      Missions.Answer a = Missions.answer(v, from, fromComponent, m, Instant.EPOCH.plus(epochMicros, ChronoUnit.MICROS));
      return new Reply(a.messages(), a.counter());
    }
    return new Reply(List.of(), null); // nothing to answer
  }

  /**
   * The arguments of a {@code COMMAND_LONG} or {@code COMMAND_INT}. {@code COMMAND_LONG}'s
   * positions are degrees in {@code param5} and {@code param6} and its altitudes AMSL;
   * {@code COMMAND_INT}'s are degrees × 10⁷ in {@code x} and {@code y} ({@code INT32_MAX} for none)
   * and {@code z} in its {@code frame}: GLOBAL and GLOBAL_INT AMSL, the RELATIVE_ALT ones above home.
   * {@code DO_CHANGE_ALTITUDE}'s altitude is {@code param1}, in the frame {@code param2} names for a
   * {@code COMMAND_LONG}.
   */
  static Arguments arguments(Vehicle v, MavMessage m, double geoidHeight) {
    int command = (int) m.integer("command");
    boolean isInt = m.id() == Messages.COMMAND_INT.id();
    double[] params = new double[7];
    for (int i = 0; i < 4; i++) {
      params[i] = m.real("param" + (i + 1));
    }
    double lon;
    double lat;
    double altitude;
    int frame;
    if (isInt) {
      long x = m.integer("x");
      long y = m.integer("y");
      lat = x == Integer.MAX_VALUE ? Double.NaN : x / 1e7;
      lon = y == Integer.MAX_VALUE ? Double.NaN : y / 1e7;
      altitude = m.real("z");
      frame = (int) m.integer("frame");
      params[4] = lat;
      params[5] = lon;
      params[6] = altitude;
    } else {
      for (int i = 4; i < 7; i++) {
        params[i] = m.real("param" + (i + 1));
      }
      lat = params[4];
      lon = params[5];
      altitude = params[6];
      frame = FRAME_GLOBAL;
    }
    if (command == Mav.CMD_DO_CHANGE_ALTITUDE) {
      altitude = params[0];
      if (!isInt) {
        frame = Double.isFinite(params[1]) ? (int) params[1] : FRAME_GLOBAL;
      }
    }
    boolean relative = frame == FRAME_GLOBAL_RELATIVE_ALT || frame == FRAME_GLOBAL_RELATIVE_ALT_INT;
    boolean frameOk = relative || frame == FRAME_GLOBAL || frame == FRAME_GLOBAL_INT;
    double height = !Double.isFinite(altitude) ? Double.NaN : relative ? v.ground() + altitude : altitude + geoidHeight; // HAE = AMSL + geoid (APF A)
    return new Arguments(command, params, lon, lat, height, frameOk);
  }

  private static Reply command(Vehicle v, int from, int fromComponent, Arguments a, double geoidHeight, long epochMicros, long bootMs) {
    int command = a.command();
    if (CONTROL.contains(command)) {
      int result = v.handedOver ? fly(v, a) : Mav.RESULT_DENIED;
      return ack(command, result, from, fromComponent, List.of(), counter(result));
    }
    if (CAMERA.contains(command)) {
      int result = !v.cameraUp ? Mav.RESULT_UNSUPPORTED : !v.handedOver ? Mav.RESULT_DENIED : point(v, a, from, fromComponent);
      return ack(command, result, from, fromComponent, List.of(), counter(result));
    }
    if (command == Mav.CMD_SET_MESSAGE_INTERVAL) {
      return ack(command, Mav.RESULT_UNSUPPORTED, from, fromComponent, List.of(), counter(Mav.RESULT_UNSUPPORTED)); // fixed rates (M6)
    }
    Integer wanted = switch (command) {
      case Mav.CMD_REQUEST_MESSAGE -> (int) a.param(1);
      case Mav.CMD_REQUEST_PROTOCOL_VERSION -> Messages.PROTOCOL_VERSION.id();
      case Mav.CMD_REQUEST_AUTOPILOT_CAPABILITIES -> Messages.AUTOPILOT_VERSION.id();
      case Mav.CMD_REQUEST_CAMERA_INFORMATION -> Messages.CAMERA_INFORMATION.id();
      case Mav.CMD_REQUEST_CAMERA_SETTINGS -> Messages.CAMERA_SETTINGS.id();
      case Mav.CMD_REQUEST_CAMERA_CAPTURE_STATUS -> Messages.CAMERA_CAPTURE_STATUS.id();
      case Mav.CMD_REQUEST_VIDEO_STREAM_INFORMATION -> Messages.VIDEO_STREAM_INFORMATION.id();
      default -> null;
    };
    boolean camera = wanted != null && CAMERA_REQUESTABLE.contains(wanted) && v.cameraUp
        && (wanted != Messages.VIDEO_STREAM_INFORMATION.id() || !v.config.videoUri().isEmpty()); // no address: no stream
    if (wanted == null || !(REQUESTABLE.contains(wanted) || camera)) {
      return ack(command, Mav.RESULT_UNSUPPORTED, from, fromComponent, List.of(), counter(Mav.RESULT_UNSUPPORTED));
    }
    MavMessage out = message(v, wanted, geoidHeight, epochMicros, bootMs);
    return ack(command, Mav.RESULT_ACCEPTED, from, fromComponent, List.of(out), counter(Mav.RESULT_ACCEPTED));
  }

  private static String counter(int result) {
    return switch (result) {
      case Mav.RESULT_ACCEPTED -> "commands: accepted";
      case Mav.RESULT_UNSUPPORTED -> "commands: unsupported";
      default -> "commands: denied";
    };
  }

  /** The component that answers a command or request sent to {@code target}: the camera or gimbal if the vehicle has them, else the autopilot. */
  static int responder(Vehicle v, int target) {
    return v.cameraUp && (target == Mav.COMP_CAMERA || target == Mav.COMP_GIMBAL) ? target : Mav.COMP_AUTOPILOT;
  }

  /** A camera command for a handed-over vehicle with a camera (function 18). */
  static int point(Vehicle v, Arguments a, int from, int fromComponent) {
    Camera c = v.camera;
    switch (a.command()) {
      case Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW -> c.pitchYaw(a.param(1), a.param(2), a.param(3), a.param(4), flags(a.param(5)), v);
      case Mav.CMD_DO_GIMBAL_MANAGER_CONFIGURE -> {
        // primary control: -1 leaves it, -2 takes it for the sender, -3 releases it, else the ids given
        double system = a.param(1);
        if (system == -2) {
          c.primarySystem = from;
          c.primaryComponent = fromComponent;
        } else if (system == -3) {
          c.primarySystem = 0;
          c.primaryComponent = 0;
        } else if (system >= 0 && system <= 255) {
          c.primarySystem = (int) system;
          c.primaryComponent = Double.isFinite(a.param(2)) ? (int) Camera.clamp(a.param(2), 0, 255) : 0;
        }
      }
      case Mav.CMD_DO_SET_ROI_LOCATION -> {
        if (!a.frameOk() || !a.hasPoint()) {
          return Mav.RESULT_DENIED; // a terrain frame or another (M7), or no point
        }
        c.lookAt(a.longitude(), a.latitude(), Double.isFinite(a.height()) ? a.height() : v.ground());
      }
      case Mav.CMD_DO_SET_ROI_NONE -> c.lookAtNone(v);
      case Mav.CMD_SET_CAMERA_ZOOM -> {
        double value = a.param(2);
        if (!Double.isFinite(value)) {
          return Mav.RESULT_DENIED;
        }
        switch ((int) a.param(1)) {
          case Mav.ZOOM_TYPE_RANGE -> c.zoomTo(value);
          case Mav.ZOOM_TYPE_CONTINUOUS -> c.zoomContinuous(value);
          case Mav.ZOOM_TYPE_STEP -> c.zoomSteps(value);
          default -> {
            return Mav.RESULT_UNSUPPORTED; // focal length, field of view
          }
        }
      }
      default -> {
        return Mav.RESULT_UNSUPPORTED;
      }
    }
    return Mav.RESULT_ACCEPTED;
  }

  private static int flags(double param) {
    return Double.isFinite(param) ? (int) param : 0;
  }

  /** A flying command for a vehicle that is handed over: what it was told changes; the result (function 11). */
  static int fly(Vehicle v, Arguments a) {
    if (POSITIONED.contains(a.command()) && !a.frameOk()) {
      return Mav.RESULT_DENIED; // a terrain frame or another (M7)
    }
    return switch (a.command()) {
      case Mav.CMD_COMPONENT_ARM_DISARM -> arm(v, a.param(1) >= 0.5);
      case Mav.CMD_NAV_TAKEOFF -> takeOff(v, a.height());
      case Mav.CMD_NAV_LAND -> land(v, a);
      case Mav.CMD_NAV_RETURN_TO_LAUNCH -> returnHome(v);
      case Mav.CMD_DO_REPOSITION -> reposition(v, a);
      case Mav.CMD_DO_CHANGE_SPEED -> changeSpeed(v, a.param(2));
      case Mav.CMD_DO_CHANGE_ALTITUDE -> changeAltitude(v, a.height());
      case Mav.CMD_DO_SET_MODE -> setMode(v, a);
      case Mav.CMD_DO_PAUSE_CONTINUE -> pauseContinue(v, a.param(1));
      case Mav.CMD_MISSION_START -> Missions.start(v, Double.isFinite(a.param(1)) && a.param(1) >= 0 ? (int) a.param(1) : 0);
      default -> Mav.RESULT_UNSUPPORTED; // DO_SET_MISSION_CURRENT (not in the brief)
    };
  }

  static int arm(Vehicle v, boolean arm) {
    if (arm) {
      if (v.onGround() && !v.armed) {
        v.armed = true;
        v.armedOnGround = 0;
      }
      return Mav.RESULT_ACCEPTED;
    }
    if (!v.onGround()) {
      return Mav.RESULT_DENIED; // never in the air, forced too (M5)
    }
    v.armed = false;
    v.mode = Vehicle.Mode.READY;
    return Mav.RESULT_ACCEPTED;
  }

  /**
   * Takes off to {@code height} HAE, or {@link Flight#TAKEOFF_HEIGHT} above home without one. A
   * vehicle on the ground arms itself for it, as PX4 does: QGroundControl's Takeoff sends no arm
   * first (K2's live check; the owner in PCA-mavlink's session, 2026-12-07, instead of function 11's
   * "refused when not armed").
   */
  static int takeOff(Vehicle v, double height) {
    if (!v.onGround()) {
      return Mav.RESULT_DENIED;
    }
    double target = Double.isFinite(height) ? height : v.ground() + Flight.TAKEOFF_HEIGHT;
    if (target < v.ground() + 1) {
      return Mav.RESULT_DENIED; // not above the ground
    }
    v.armed = true;
    v.targetHeight = target;
    v.targetLongitude = v.longitude;
    v.targetLatitude = v.latitude;
    v.mode = Vehicle.Mode.TAKEOFF;
    v.landedState = Mav.LANDED_TAKEOFF;
    v.armedOnGround = 0;
    v.resume = null;
    return Mav.RESULT_ACCEPTED;
  }

  static int land(Vehicle v, Arguments a) {
    if (v.onGround()) {
      return Mav.RESULT_DENIED;
    }
    landAt(v, a.hasPoint() ? a.longitude() : v.longitude, a.hasPoint() ? a.latitude() : v.latitude);
    return Mav.RESULT_ACCEPTED;
  }

  static void landAt(Vehicle v, double lon, double lat) {
    v.mode = Vehicle.Mode.LAND;
    v.targetLongitude = lon;
    v.targetLatitude = lat;
    v.targetHeight = v.ground();
    v.resume = null;
  }

  static int returnHome(Vehicle v) {
    if (v.onGround()) {
      return Mav.RESULT_DENIED;
    }
    v.mode = Vehicle.Mode.RETURN;
    v.targetHeight = Math.max(v.height, v.ground() + Flight.RETURN_HEIGHT);
    v.resume = null;
    return Mav.RESULT_ACCEPTED;
  }

  /** Flies to the point at {@code param1}'s speed when above 0, and holds there; what is not given stays as it was told. */
  static int reposition(Vehicle v, Arguments a) {
    if (v.onGround()) {
      return Mav.RESULT_DENIED;
    }
    boolean holding = v.mode == Vehicle.Mode.HOLD;
    double lon = Double.isFinite(a.longitude()) && a.hasPoint() ? a.longitude() : holding ? v.targetLongitude : v.longitude;
    double lat = Double.isFinite(a.latitude()) && a.hasPoint() ? a.latitude() : holding ? v.targetLatitude : v.latitude;
    double height = Double.isFinite(a.height()) ? a.height() : holding ? v.targetHeight : v.height;
    if (height < v.ground() + 1) {
      return Mav.RESULT_DENIED;
    }
    if (a.param(1) > 0) {
      v.commandedSpeed = Flight.clampSpeed(v.config.kind(), a.param(1));
    }
    v.mode = Vehicle.Mode.HOLD;
    v.targetLongitude = lon;
    v.targetLatitude = lat;
    v.targetHeight = height;
    v.resume = null;
    return Mav.RESULT_ACCEPTED;
  }

  /** {@code param2} as the commanded speed, within the kind's limits; −1 (or none) keeps it. */
  static int changeSpeed(Vehicle v, double speed) {
    if (Double.isFinite(speed) && speed > 0) {
      v.commandedSpeed = Flight.clampSpeed(v.config.kind(), speed);
    }
    return Mav.RESULT_ACCEPTED;
  }

  static int changeAltitude(Vehicle v, double height) {
    if (v.onGround() || !Double.isFinite(height) || height < v.ground() + 1) {
      return Mav.RESULT_DENIED;
    }
    v.targetHeight = height;
    return Mav.RESULT_ACCEPTED;
  }

  /** {@code DO_SET_MODE}: {@code param2} PX4's main mode, {@code param3} its sub mode (function 12). */
  static int setMode(Vehicle v, Arguments a) {
    return setMode(v, (int) a.param(2), (int) a.param(3));
  }

  /** PX4's main and sub mode: one of function 12's modes, or {@code DENIED}. */
  static int setMode(Vehicle v, int main, int sub) {
    Vehicle.Mode mode = Vehicle.modeOf(main, sub);
    if (mode == null) {
      return Mav.RESULT_DENIED; // manual, position, offboard and the others
    }
    if (mode == v.mode) {
      return Mav.RESULT_ACCEPTED;
    }
    return switch (mode) {
      case READY -> v.onGround() ? Mav.RESULT_ACCEPTED : Mav.RESULT_DENIED;
      case TAKEOFF -> takeOff(v, Double.NaN);
      case HOLD -> {
        if (v.onGround()) {
          yield Mav.RESULT_DENIED;
        }
        v.holdHere();
        v.resume = null;
        yield Mav.RESULT_ACCEPTED;
      }
      case RETURN -> returnHome(v);
      case LAND -> {
        if (v.onGround()) {
          yield Mav.RESULT_DENIED;
        }
        landAt(v, v.longitude, v.latitude);
        yield Mav.RESULT_ACCEPTED;
      }
      case MISSION -> Missions.start(v, -1); // from the current item
    };
  }

  /** {@code param1} 0 holds where it is; 1 goes on with what the hold interrupted. */
  static int pauseContinue(Vehicle v, double param1) {
    if (v.onGround()) {
      return Mav.RESULT_ACCEPTED; // nothing to pause
    }
    if (param1 < 0.5) {
      if (v.resume == null) {
        v.resume = new Vehicle.Resume(v.mode, v.targetLongitude, v.targetLatitude, v.targetHeight);
      }
      v.holdHere();
      return Mav.RESULT_ACCEPTED;
    }
    Vehicle.Resume r = v.resume;
    if (r != null) {
      v.mode = r.mode();
      v.targetLongitude = r.longitude();
      v.targetLatitude = r.latitude();
      v.targetHeight = r.height();
      v.resume = null;
    }
    return Mav.RESULT_ACCEPTED;
  }

  private static MavMessage message(Vehicle v, int id, double geoidHeight, long epochMicros, long bootMs) {
    if (id == Messages.HEARTBEAT.id()) {
      return Telemetry.heartbeat(v);
    } else if (id == Messages.SYS_STATUS.id()) {
      return Telemetry.sysStatus();
    } else if (id == Messages.GPS_RAW_INT.id()) {
      return Telemetry.gpsRawInt(v, geoidHeight, epochMicros);
    } else if (id == Messages.ATTITUDE.id()) {
      return Telemetry.attitude(v, bootMs);
    } else if (id == Messages.GLOBAL_POSITION_INT.id()) {
      return Telemetry.globalPositionInt(v, geoidHeight, bootMs);
    } else if (id == Messages.VFR_HUD.id()) {
      return Telemetry.vfrHud(v, geoidHeight);
    } else if (id == Messages.HOME_POSITION.id()) {
      return Telemetry.homePosition(v.config, geoidHeight, epochMicros);
    } else if (id == Messages.EXTENDED_SYS_STATE.id()) {
      return Telemetry.extendedSysState(v);
    } else if (id == Messages.AUTOPILOT_VERSION.id()) {
      return Telemetry.autopilotVersion(v.config, v.cameraUp);
    } else if (id == Messages.MISSION_CURRENT.id()) {
      return Telemetry.missionCurrent(v);
    } else if (id == Messages.CAMERA_INFORMATION.id()) {
      return Telemetry.cameraInformation(v.config, bootMs);
    } else if (id == Messages.CAMERA_SETTINGS.id()) {
      return Telemetry.cameraSettings(v, bootMs);
    } else if (id == Messages.CAMERA_CAPTURE_STATUS.id()) {
      return Telemetry.cameraCaptureStatus(bootMs);
    } else if (id == Messages.VIDEO_STREAM_INFORMATION.id()) {
      return Telemetry.videoStreamInformation(v);
    } else if (id == Messages.GIMBAL_MANAGER_INFORMATION.id()) {
      return Telemetry.gimbalManagerInformation(bootMs);
    } else if (id == Messages.GIMBAL_MANAGER_STATUS.id()) {
      return Telemetry.gimbalManagerStatus(v, bootMs);
    } else if (id == Messages.GIMBAL_DEVICE_ATTITUDE_STATUS.id()) {
      return Telemetry.gimbalDeviceAttitudeStatus(v, bootMs);
    }
    return Telemetry.protocolVersion();
  }

  private static Reply ack(int command, int result, int to, int toComponent, List<MavMessage> then, String counter) {
    List<MavMessage> out = new ArrayList<>();
    out.add(MavMessage.of(Messages.COMMAND_ACK).set("command", command).set("result", result).set("target_system", to)
        .set("target_component", toComponent).build());
    out.addAll(then);
    return new Reply(List.copyOf(out), counter);
  }
}
