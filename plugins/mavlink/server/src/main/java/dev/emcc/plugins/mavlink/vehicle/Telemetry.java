package dev.emcc.plugins.mavlink.vehicle;

import static dev.emcc.plugins.mavlink.codec.Degrees.toE7;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;

/**
 * The messages a vehicle sends (the brief, function 10), from its state. Heights are the ellipsoid's
 * in emcc; MAVLink's {@code alt} fields are above mean sea level: AMSL = HAE − the link's geoid
 * height (owner APF A).
 */
final class Telemetry {

  private Telemetry() {}

  /** The MAVLink version a heartbeat names: MAVLink 2's {@code mavlink_version} field is 3. */
  static final int MAVLINK_VERSION = 3;

  static MavMessage heartbeat(Vehicle v) {
    int base = Mav.MODE_FLAG_CUSTOM_MODE_ENABLED | (v.armed ? Mav.MODE_FLAG_SAFETY_ARMED : 0);
    return MavMessage.of(Messages.HEARTBEAT)
        .set("type", v.config.kind() == VehicleConfig.Kind.FIXED_WING ? Mav.TYPE_FIXED_WING : Mav.TYPE_QUADROTOR)
        .set("autopilot", Mav.AUTOPILOT_PX4)
        .set("base_mode", base)
        .set("custom_mode", Mav.px4CustomMode(v.mode.main, v.mode.sub))
        .set("system_status", v.armed ? Mav.STATE_ACTIVE : Mav.STATE_STANDBY)
        .set("mavlink_version", MAVLINK_VERSION)
        .build();
  }

  /** A simulated vehicle's sensors, all present, enabled and healthy; a full battery (100 %, 16 V). */
  static MavMessage sysStatus() {
    return MavMessage.of(Messages.SYS_STATUS)
        .set("onboard_control_sensors_present", Mav.SENSORS)
        .set("onboard_control_sensors_enabled", Mav.SENSORS)
        .set("onboard_control_sensors_health", Mav.SENSORS)
        .set("voltage_battery", 16_000)
        .set("current_battery", -1)
        .set("battery_remaining", 100)
        .build();
  }

  static MavMessage gpsRawInt(Vehicle v, double geoidHeight, long epochMicros) {
    return MavMessage.of(Messages.GPS_RAW_INT)
        .set("time_usec", epochMicros)
        .set("fix_type", Mav.GPS_FIX_3D)
        .set("lat", toE7(v.latitude))
        .set("lon", toE7(v.longitude))
        .set("alt", millimetres(v.height - geoidHeight))
        .set("eph", 100)
        .set("epv", 100)
        .set("vel", Math.round(v.groundSpeed * 100))
        .set("cog", centidegrees(v.course))
        .set("satellites_visible", 12)
        .set("alt_ellipsoid", millimetres(v.height))
        .set("h_acc", 1000)
        .set("v_acc", 1000)
        .set("vel_acc", 100)
        .set("hdg_acc", 100_000)
        .build();
  }

  static MavMessage attitude(Vehicle v, long timeBootMs) {
    double yaw = Math.toRadians(v.heading > 180 ? v.heading - 360 : v.heading);
    return MavMessage.of(Messages.ATTITUDE).set("time_boot_ms", timeBootMs).set("roll", Math.toRadians(v.roll)).set("pitch", Math.toRadians(v.pitch))
        .set("yaw", yaw).build();
  }

  static MavMessage globalPositionInt(Vehicle v, double geoidHeight, long timeBootMs) {
    double course = Math.toRadians(v.course);
    return MavMessage.of(Messages.GLOBAL_POSITION_INT)
        .set("time_boot_ms", timeBootMs)
        .set("lat", toE7(v.latitude))
        .set("lon", toE7(v.longitude))
        .set("alt", millimetres(v.height - geoidHeight))
        .set("relative_alt", millimetres(v.height - v.config.height()))
        .set("vx", Math.round(v.groundSpeed * Math.cos(course) * 100))
        .set("vy", Math.round(v.groundSpeed * Math.sin(course) * 100))
        .set("vz", Math.round(-v.climb * 100))
        .set("hdg", centidegrees(v.heading))
        .build();
  }

  static MavMessage vfrHud(Vehicle v, double geoidHeight) {
    return MavMessage.of(Messages.VFR_HUD)
        .set("airspeed", v.groundSpeed)
        .set("groundspeed", v.groundSpeed)
        .set("heading", Math.round(v.heading) % 360)
        .set("throttle", v.armed ? 50 : 0)
        .set("alt", v.height - geoidHeight)
        .set("climb", v.climb)
        .build();
  }

  static MavMessage homePosition(VehicleConfig home, double geoidHeight, long epochMicros) {
    return MavMessage.of(Messages.HOME_POSITION)
        .set("latitude", toE7(home.latitude()))
        .set("longitude", toE7(home.longitude()))
        .set("altitude", millimetres(home.height() - geoidHeight))
        .set("q", 0, 1.0)
        .set("time_usec", epochMicros)
        .build();
  }

  static MavMessage extendedSysState(Vehicle v) {
    return MavMessage.of(Messages.EXTENDED_SYS_STATE).set("vtol_state", 0).set("landed_state", v.landedState).build();
  }

  /** No mission yet (K5 fills it in). */
  /** The current item, the count and the mission's state (the brief, function 15); mission_id 0: QGroundControl then compares no plan ids. */
  static MavMessage missionCurrent(Vehicle v) {
    boolean none = v.mission.isEmpty();
    return MavMessage.of(Messages.MISSION_CURRENT).set("seq", none ? 0 : v.current).set("total", none ? 0 : v.mission.size())
        .set("mission_state", Missions.state(v)).set("mission_mode", none ? 0 : v.mode == Vehicle.Mode.MISSION ? 1 : 2).build();
  }

  static MavMessage autopilotVersion(VehicleConfig config) {
    return autopilotVersion(config, false);
  }

  /** With {@code gimbalManager}, the autopilot says it is the camera's gimbal manager (Gimbal Protocol v2). */
  static MavMessage autopilotVersion(VehicleConfig config, boolean gimbalManager) {
    long capabilities = Mav.CAPABILITY_MISSION_INT | Mav.CAPABILITY_COMMAND_INT | Mav.CAPABILITY_MAVLINK2
        | (gimbalManager ? Mav.CAPABILITY_COMPONENT_IMPLEMENTS_GIMBAL_MANAGER : 0);
    return MavMessage.of(Messages.AUTOPILOT_VERSION)
        .set("capabilities", capabilities)
        .set("flight_sw_version", 0x010F_00FFL) // 1.15.0, release: QGroundControl warns below its newest stable PX4 (K1)
        .set("uid", config.systemId())
        .build();
  }

  // ---- the camera (component 100) and the gimbal (device 154, managed by the autopilot): function 19 ----

  /** The component that sends a message: the camera's from the camera, the gimbal device's from it, others from {@code fallback}. */
  static int componentOf(int messageId, int fallback) {
    if (messageId == Messages.CAMERA_INFORMATION.id() || messageId == Messages.CAMERA_SETTINGS.id()
        || messageId == Messages.CAMERA_CAPTURE_STATUS.id() || messageId == Messages.VIDEO_STREAM_INFORMATION.id()) {
      return Mav.COMP_CAMERA;
    }
    if (messageId == Messages.GIMBAL_DEVICE_ATTITUDE_STATUS.id()) {
      return Mav.COMP_GIMBAL;
    }
    if (messageId == Messages.GIMBAL_MANAGER_INFORMATION.id() || messageId == Messages.GIMBAL_MANAGER_STATUS.id()) {
      return Mav.COMP_AUTOPILOT;
    }
    return fallback;
  }

  /** The heartbeat of a component that is not an autopilot: the camera (CAMERA) or the gimbal device (GIMBAL). */
  static MavMessage componentHeartbeat(int type) {
    return MavMessage.of(Messages.HEARTBEAT).set("type", type).set("autopilot", Mav.AUTOPILOT_INVALID).set("base_mode", 0).set("custom_mode", 0)
        .set("system_status", Mav.STATE_ACTIVE).set("mavlink_version", MAVLINK_VERSION).build();
  }

  static MavMessage cameraInformation(VehicleConfig config, long timeBootMs) {
    long flags = Mav.CAMERA_CAP_HAS_BASIC_ZOOM | (config.videoUri().isEmpty() ? 0 : Mav.CAMERA_CAP_HAS_VIDEO_STREAM);
    return MavMessage.of(Messages.CAMERA_INFORMATION)
        .set("time_boot_ms", timeBootMs)
        .text("vendor_name", "emcc")
        .text("model_name", "Simulated camera")
        .set("focal_length", Double.NaN) // the message has no field of view; NaN: unknown
        .set("sensor_size_h", Double.NaN)
        .set("sensor_size_v", Double.NaN)
        .set("flags", flags)
        .set("gimbal_device_id", Mav.COMP_GIMBAL)
        .build();
  }

  static MavMessage cameraSettings(Vehicle v, long timeBootMs) {
    return MavMessage.of(Messages.CAMERA_SETTINGS).set("time_boot_ms", timeBootMs).set("mode_id", Mav.CAMERA_MODE_VIDEO)
        .set("zoomLevel", v.camera.zoom).set("focusLevel", Double.NaN).build();
  }

  /** Nothing being captured. */
  static MavMessage cameraCaptureStatus(long timeBootMs) {
    return MavMessage.of(Messages.CAMERA_CAPTURE_STATUS).set("time_boot_ms", timeBootMs).set("available_capacity", Double.NaN).build();
  }

  /** One stream at the vehicle's video address; its frame size is the camera's in {@code uav-simulation}, unknown here (0). */
  static MavMessage videoStreamInformation(Vehicle v) {
    return MavMessage.of(Messages.VIDEO_STREAM_INFORMATION)
        .set("stream_id", 1)
        .set("count", 1)
        .set("type", Mav.VIDEO_STREAM_TYPE_MPEG_TS)
        .set("flags", Mav.VIDEO_STREAM_STATUS_RUNNING)
        .set("hfov", Math.round(v.camera.fieldOfView(v.config)))
        .text("name", "emcc")
        .text("uri", v.config.videoUri())
        .set("encoding", Mav.VIDEO_STREAM_ENCODING_H264)
        .build();
  }

  /** The gimbal device 154 and its limits (function 18), radians. */
  static MavMessage gimbalManagerInformation(long timeBootMs) {
    return MavMessage.of(Messages.GIMBAL_MANAGER_INFORMATION)
        .set("time_boot_ms", timeBootMs)
        .set("cap_flags", Mav.GIMBAL_MANAGER_CAPS)
        .set("gimbal_device_id", Mav.COMP_GIMBAL)
        .set("pitch_min", Math.toRadians(Camera.PITCH_MIN))
        .set("pitch_max", Math.toRadians(Camera.PITCH_MAX))
        .set("yaw_min", Math.toRadians(Camera.YAW_MIN))
        .set("yaw_max", Math.toRadians(Camera.YAW_MAX))
        .build();
  }

  static MavMessage gimbalManagerStatus(Vehicle v, long timeBootMs) {
    return MavMessage.of(Messages.GIMBAL_MANAGER_STATUS)
        .set("time_boot_ms", timeBootMs)
        .set("flags", v.camera.managerFlags())
        .set("gimbal_device_id", Mav.COMP_GIMBAL)
        .set("primary_control_sysid", v.camera.primarySystem)
        .set("primary_control_compid", v.camera.primaryComponent)
        .build();
  }

  /**
   * The commanded pointing relative to the vehicle, as a quaternion (roll 0, then pitch, then yaw);
   * {@code uav-simulation}'s sway is not in it (ADR-0069 point 9).
   */
  static MavMessage gimbalDeviceAttitudeStatus(Vehicle v, long timeBootMs) {
    double[] angles = v.camera.relative(v);
    double halfPitch = Math.toRadians(angles[0]) / 2;
    double halfYaw = Math.toRadians(angles[1]) / 2;
    int flags = Mav.GIMBAL_FLAG_YAW_IN_VEHICLE_FRAME | (v.camera.north ? Mav.GIMBAL_FLAG_YAW_LOCK : 0);
    return MavMessage.of(Messages.GIMBAL_DEVICE_ATTITUDE_STATUS)
        .set("time_boot_ms", timeBootMs)
        .set("flags", flags)
        .set("q", 0, Math.cos(halfPitch) * Math.cos(halfYaw))
        .set("q", 1, -Math.sin(halfPitch) * Math.sin(halfYaw))
        .set("q", 2, Math.sin(halfPitch) * Math.cos(halfYaw))
        .set("q", 3, Math.cos(halfPitch) * Math.sin(halfYaw))
        .set("angular_velocity_x", Double.NaN)
        .set("angular_velocity_y", Double.NaN)
        .set("angular_velocity_z", Double.NaN)
        .set("delta_yaw", Math.toRadians(angles[1]))
        .set("delta_yaw_velocity", Double.NaN)
        .build();
  }

  static MavMessage protocolVersion() {
    return MavMessage.of(Messages.PROTOCOL_VERSION).set("version", 200).set("min_version", 200).set("max_version", 200).build();
  }

  static long millimetres(double metres) {
    return Math.round(metres * 1000);
  }

  /** Centidegrees 0 to 35 999. */
  static long centidegrees(double degrees) {
    long c = Math.round(((degrees % 360) + 360) % 360 * 100);
    return c >= 36_000 ? 0 : c;
  }
}
