package dev.emcc.plugins.mavlink.codec;

/** The enum values and command ids of MAVLink's XML that {@code mavlink} uses, as the XML has them. */
public final class Mav {

  private Mav() {}

  // MAV_TYPE
  public static final int TYPE_FIXED_WING = 1;
  public static final int TYPE_QUADROTOR = 2;
  public static final int TYPE_GCS = 6;
  public static final int TYPE_GIMBAL = 26;
  public static final int TYPE_CAMERA = 30;
  // MAV_AUTOPILOT
  public static final int AUTOPILOT_PX4 = 12;
  public static final int AUTOPILOT_INVALID = 8;
  // MAV_MODE_FLAG
  public static final int MODE_FLAG_CUSTOM_MODE_ENABLED = 1;
  public static final int MODE_FLAG_SAFETY_ARMED = 128;
  // MAV_STATE
  public static final int STATE_STANDBY = 3;
  public static final int STATE_ACTIVE = 4;
  // MAV_COMPONENT
  public static final int COMP_AUTOPILOT = 1;
  public static final int COMP_CAMERA = 100;
  public static final int COMP_GIMBAL = 154;
  // MAV_SYS_STATUS_SENSOR
  public static final long SENSORS = 1 | 2 | 4 | 8 | 32 | 2_097_152L | 33_554_432L | 268_435_456L; // gyro, accel, mag, baro, GPS, AHRS, battery, prearm
  // GPS_FIX_TYPE
  public static final int GPS_FIX_3D = 3;
  // MAV_LANDED_STATE
  public static final int LANDED_UNDEFINED = 0;
  public static final int LANDED_ON_GROUND = 1;
  public static final int LANDED_IN_AIR = 2;
  public static final int LANDED_TAKEOFF = 3;
  public static final int LANDED_LANDING = 4;
  // MISSION_STATE
  public static final int MISSION_STATE_NO_MISSION = 1;
  public static final int MISSION_STATE_NOT_STARTED = 2;
  public static final int MISSION_STATE_ACTIVE = 3;
  public static final int MISSION_STATE_PAUSED = 4;
  public static final int MISSION_STATE_COMPLETE = 5;
  // MAV_MISSION_RESULT
  public static final int MISSION_ACCEPTED = 0;
  public static final int MISSION_UNSUPPORTED_FRAME = 2;
  public static final int MISSION_UNSUPPORTED = 3;
  public static final int MISSION_NO_SPACE = 4;
  public static final int MISSION_INVALID_SEQUENCE = 13;
  public static final int MISSION_DENIED = 14;
  public static final int MISSION_OPERATION_CANCELLED = 15;
  // MAV_MISSION_TYPE
  public static final int MISSION_TYPE_MISSION = 0;
  // MAV_FRAME: the frames a position may be in (the brief, functions 11 and 15; no terrain frames, M7), and MISSION for an item without one
  public static final int FRAME_GLOBAL = 0;
  public static final int FRAME_MISSION = 2;
  public static final int FRAME_GLOBAL_RELATIVE_ALT = 3;
  public static final int FRAME_GLOBAL_INT = 5;
  public static final int FRAME_GLOBAL_RELATIVE_ALT_INT = 6;
  // MAV_PROTOCOL_CAPABILITY
  public static final long CAPABILITY_MISSION_INT = 4;
  public static final long CAPABILITY_COMMAND_INT = 8;
  public static final long CAPABILITY_MAVLINK2 = 8192;
  public static final long CAPABILITY_COMPONENT_IMPLEMENTS_GIMBAL_MANAGER = 262_144;
  // MAV_RESULT
  public static final int RESULT_ACCEPTED = 0;
  public static final int RESULT_TEMPORARILY_REJECTED = 1;
  public static final int RESULT_DENIED = 2;
  public static final int RESULT_UNSUPPORTED = 3;
  public static final int RESULT_FAILED = 4;
  // MAV_PARAM_TYPE
  public static final int PARAM_TYPE_REAL32 = 9;

  // MAV_CMD
  public static final int CMD_NAV_WAYPOINT = 16;
  public static final int CMD_NAV_LOITER_UNLIM = 17;
  public static final int CMD_NAV_LOITER_TIME = 19;
  public static final int CMD_NAV_RETURN_TO_LAUNCH = 20;
  public static final int CMD_NAV_LAND = 21;
  public static final int CMD_NAV_TAKEOFF = 22;
  public static final int CMD_DO_SET_MODE = 176;
  public static final int CMD_DO_CHANGE_SPEED = 178;
  public static final int CMD_DO_CHANGE_ALTITUDE = 186;
  public static final int CMD_DO_REPOSITION = 192;
  public static final int CMD_DO_PAUSE_CONTINUE = 193;
  public static final int CMD_DO_SET_ROI_LOCATION = 195;
  /** The older gimbal command (deprecated in common.xml), which QGroundControl 5.1.5 sends for a plan's gimbal setting. */
  public static final int CMD_DO_MOUNT_CONTROL = 205;
  public static final int CMD_DO_SET_ROI_NONE = 197;
  public static final int CMD_DO_SET_MISSION_CURRENT = 224;
  public static final int CMD_MISSION_START = 300;
  public static final int CMD_COMPONENT_ARM_DISARM = 400;
  public static final int CMD_SET_MESSAGE_INTERVAL = 511;
  public static final int CMD_REQUEST_MESSAGE = 512;
  public static final int CMD_REQUEST_PROTOCOL_VERSION = 519;
  public static final int CMD_REQUEST_AUTOPILOT_CAPABILITIES = 520;
  public static final int CMD_REQUEST_CAMERA_INFORMATION = 521;
  /** Sent first in a plan for a vehicle with a camera by QGroundControl 5.1.5. */
  public static final int CMD_SET_CAMERA_MODE = 530;
  public static final int CMD_SET_CAMERA_ZOOM = 531;
  public static final int CMD_DO_GIMBAL_MANAGER_PITCHYAW = 1000;
  public static final int CMD_DO_GIMBAL_MANAGER_CONFIGURE = 1001;
  public static final int CMD_REQUEST_CAMERA_SETTINGS = 522;
  public static final int CMD_REQUEST_CAMERA_CAPTURE_STATUS = 527;
  public static final int CMD_REQUEST_VIDEO_STREAM_INFORMATION = 2504;
  // CAMERA_ZOOM_TYPE
  public static final int ZOOM_TYPE_STEP = 0;
  public static final int ZOOM_TYPE_CONTINUOUS = 1;
  public static final int ZOOM_TYPE_RANGE = 2;
  // CAMERA_CAP_FLAGS
  public static final long CAMERA_CAP_HAS_BASIC_ZOOM = 64;
  public static final long CAMERA_CAP_HAS_VIDEO_STREAM = 256;
  // CAMERA_MODE
  public static final int CAMERA_MODE_VIDEO = 1;
  // VIDEO_STREAM_TYPE, VIDEO_STREAM_STATUS_FLAGS, VIDEO_STREAM_ENCODING
  public static final int VIDEO_STREAM_TYPE_MPEG_TS = 3;
  public static final int VIDEO_STREAM_STATUS_RUNNING = 1;
  public static final int VIDEO_STREAM_ENCODING_H264 = 1;
  // GIMBAL_MANAGER_CAP_FLAGS: retract, neutral, pitch axis, follow and lock, yaw axis, follow and lock, yaw in the earth frame, a global point
  public static final long GIMBAL_MANAGER_CAPS = 1 | 2 | 32 | 64 | 128 | 256 | 512 | 1024 | 4096 | 131_072;
  // GIMBAL_DEVICE_FLAGS (the manager's GIMBAL_MANAGER_FLAGS have the same values)
  public static final int GIMBAL_FLAG_YAW_LOCK = 16;
  public static final int GIMBAL_FLAG_YAW_IN_VEHICLE_FRAME = 32;
  public static final int GIMBAL_FLAG_YAW_IN_EARTH_FRAME = 64;

  /** PX4's main modes and sub modes (the brief, function 12; M2): {@code custom_mode} has the main mode in bits 16 to 23 and the sub mode in 24 to 31. */
  public static long px4CustomMode(int main, int sub) {
    return ((long) main << 16) | ((long) sub << 24);
  }
}
