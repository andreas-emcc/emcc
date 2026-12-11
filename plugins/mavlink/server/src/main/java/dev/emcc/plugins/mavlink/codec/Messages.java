package dev.emcc.plugins.mavlink.codec;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The messages {@code mavlink} speaks (the brief, section 3's tables), written by hand from MAVLink's
 * {@code minimal.xml}, {@code standard.xml} and {@code common.xml} (MIT; commit {@code 3c74ee39}, in the
 * test resources). A frame of any other id is dropped as {@code unknown message}: its CRC cannot be
 * checked.
 */
public final class Messages {

  private Messages() {}

  public static final MessageDef HEARTBEAT = new MessageDef(0, "HEARTBEAT",
      "uint8_t type, uint8_t autopilot, uint8_t base_mode, uint32_t custom_mode, uint8_t system_status, uint8_t mavlink_version");
  public static final MessageDef SYS_STATUS = new MessageDef(1, "SYS_STATUS",
      "uint32_t onboard_control_sensors_present, uint32_t onboard_control_sensors_enabled, uint32_t onboard_control_sensors_health,"
          + " uint16_t load, uint16_t voltage_battery, int16_t current_battery, int8_t battery_remaining, uint16_t drop_rate_comm,"
          + " uint16_t errors_comm, uint16_t errors_count1, uint16_t errors_count2, uint16_t errors_count3, uint16_t errors_count4,"
          + " +uint32_t onboard_control_sensors_present_extended, +uint32_t onboard_control_sensors_enabled_extended,"
          + " +uint32_t onboard_control_sensors_health_extended");
  /** The old mode change, which QGroundControl 5.1.5 sends for Return, Land and Hold (K2's live check). */
  public static final MessageDef SET_MODE = new MessageDef(11, "SET_MODE", "uint8_t target_system, uint8_t base_mode, uint32_t custom_mode");
  public static final MessageDef PARAM_REQUEST_READ = new MessageDef(20, "PARAM_REQUEST_READ",
      "uint8_t target_system, uint8_t target_component, char[16] param_id, int16_t param_index");
  public static final MessageDef PARAM_REQUEST_LIST = new MessageDef(21, "PARAM_REQUEST_LIST",
      "uint8_t target_system, uint8_t target_component");
  public static final MessageDef PARAM_VALUE = new MessageDef(22, "PARAM_VALUE",
      "char[16] param_id, float param_value, uint8_t param_type, uint16_t param_count, uint16_t param_index");
  public static final MessageDef PARAM_SET = new MessageDef(23, "PARAM_SET",
      "uint8_t target_system, uint8_t target_component, char[16] param_id, float param_value, uint8_t param_type");
  public static final MessageDef GPS_RAW_INT = new MessageDef(24, "GPS_RAW_INT",
      "uint64_t time_usec, uint8_t fix_type, int32_t lat, int32_t lon, int32_t alt, uint16_t eph, uint16_t epv, uint16_t vel,"
          + " uint16_t cog, uint8_t satellites_visible, +int32_t alt_ellipsoid, +uint32_t h_acc, +uint32_t v_acc, +uint32_t vel_acc,"
          + " +uint32_t hdg_acc, +uint16_t yaw");
  public static final MessageDef ATTITUDE = new MessageDef(30, "ATTITUDE",
      "uint32_t time_boot_ms, float roll, float pitch, float yaw, float rollspeed, float pitchspeed, float yawspeed");
  public static final MessageDef GLOBAL_POSITION_INT = new MessageDef(33, "GLOBAL_POSITION_INT",
      "uint32_t time_boot_ms, int32_t lat, int32_t lon, int32_t alt, int32_t relative_alt, int16_t vx, int16_t vy, int16_t vz, uint16_t hdg");
  public static final MessageDef MISSION_CURRENT = new MessageDef(42, "MISSION_CURRENT",
      "uint16_t seq, +uint16_t total, +uint8_t mission_state, +uint8_t mission_mode, +uint32_t mission_id, +uint32_t fence_id,"
          + " +uint32_t rally_points_id");
  public static final MessageDef MISSION_REQUEST_LIST = new MessageDef(43, "MISSION_REQUEST_LIST",
      "uint8_t target_system, uint8_t target_component, +uint8_t mission_type");
  public static final MessageDef MISSION_COUNT = new MessageDef(44, "MISSION_COUNT",
      "uint8_t target_system, uint8_t target_component, uint16_t count, +uint8_t mission_type, +uint32_t opaque_id");
  public static final MessageDef MISSION_CLEAR_ALL = new MessageDef(45, "MISSION_CLEAR_ALL",
      "uint8_t target_system, uint8_t target_component, +uint8_t mission_type");
  public static final MessageDef MISSION_ITEM_REACHED = new MessageDef(46, "MISSION_ITEM_REACHED", "uint16_t seq");
  public static final MessageDef MISSION_ACK = new MessageDef(47, "MISSION_ACK",
      "uint8_t target_system, uint8_t target_component, uint8_t type, +uint8_t mission_type, +uint32_t opaque_id");
  public static final MessageDef MISSION_REQUEST_INT = new MessageDef(51, "MISSION_REQUEST_INT",
      "uint8_t target_system, uint8_t target_component, uint16_t seq, +uint8_t mission_type");
  public static final MessageDef MISSION_ITEM_INT = new MessageDef(73, "MISSION_ITEM_INT",
      "uint8_t target_system, uint8_t target_component, uint16_t seq, uint8_t frame, uint16_t command, uint8_t current,"
          + " uint8_t autocontinue, float param1, float param2, float param3, float param4, int32_t x, int32_t y, float z,"
          + " +uint8_t mission_type");
  public static final MessageDef VFR_HUD = new MessageDef(74, "VFR_HUD",
      "float airspeed, float groundspeed, int16_t heading, uint16_t throttle, float alt, float climb");
  public static final MessageDef COMMAND_INT = new MessageDef(75, "COMMAND_INT",
      "uint8_t target_system, uint8_t target_component, uint8_t frame, uint16_t command, uint8_t current, uint8_t autocontinue,"
          + " float param1, float param2, float param3, float param4, int32_t x, int32_t y, float z");
  public static final MessageDef COMMAND_LONG = new MessageDef(76, "COMMAND_LONG",
      "uint8_t target_system, uint8_t target_component, uint16_t command, uint8_t confirmation, float param1, float param2,"
          + " float param3, float param4, float param5, float param6, float param7");
  public static final MessageDef COMMAND_ACK = new MessageDef(77, "COMMAND_ACK",
      "uint16_t command, uint8_t result, +uint8_t progress, +int32_t result_param2, +uint8_t target_system, +uint8_t target_component");
  public static final MessageDef AUTOPILOT_VERSION = new MessageDef(148, "AUTOPILOT_VERSION",
      "uint64_t capabilities, uint32_t flight_sw_version, uint32_t middleware_sw_version, uint32_t os_sw_version,"
          + " uint32_t board_version, uint8_t[8] flight_custom_version, uint8_t[8] middleware_custom_version,"
          + " uint8_t[8] os_custom_version, uint16_t vendor_id, uint16_t product_id, uint64_t uid, +uint8_t[18] uid2");
  public static final MessageDef HOME_POSITION = new MessageDef(242, "HOME_POSITION",
      "int32_t latitude, int32_t longitude, int32_t altitude, float x, float y, float z, float[4] q, float approach_x,"
          + " float approach_y, float approach_z, +uint64_t time_usec");
  public static final MessageDef EXTENDED_SYS_STATE = new MessageDef(245, "EXTENDED_SYS_STATE", "uint8_t vtol_state, uint8_t landed_state");
  public static final MessageDef CAMERA_INFORMATION = new MessageDef(259, "CAMERA_INFORMATION",
      "uint32_t time_boot_ms, uint8_t[32] vendor_name, uint8_t[32] model_name, uint32_t firmware_version, float focal_length,"
          + " float sensor_size_h, float sensor_size_v, uint16_t resolution_h, uint16_t resolution_v, uint8_t lens_id, uint32_t flags,"
          + " uint16_t cam_definition_version, char[140] cam_definition_uri, +uint8_t gimbal_device_id, +uint8_t camera_device_id");
  public static final MessageDef CAMERA_SETTINGS = new MessageDef(260, "CAMERA_SETTINGS",
      "uint32_t time_boot_ms, uint8_t mode_id, +float zoomLevel, +float focusLevel, +uint8_t camera_device_id");
  public static final MessageDef CAMERA_CAPTURE_STATUS = new MessageDef(262, "CAMERA_CAPTURE_STATUS",
      "uint32_t time_boot_ms, uint8_t image_status, uint8_t video_status, float image_interval, uint32_t recording_time_ms,"
          + " float available_capacity, +int32_t image_count, +uint8_t camera_device_id");
  public static final MessageDef VIDEO_STREAM_INFORMATION = new MessageDef(269, "VIDEO_STREAM_INFORMATION",
      "uint8_t stream_id, uint8_t count, uint8_t type, uint16_t flags, float framerate, uint16_t resolution_h, uint16_t resolution_v,"
          + " uint32_t bitrate, uint16_t rotation, uint16_t hfov, char[32] name, char[160] uri, +uint8_t encoding,"
          + " +uint8_t camera_device_id, +uint16_t vfov");
  public static final MessageDef GIMBAL_MANAGER_INFORMATION = new MessageDef(280, "GIMBAL_MANAGER_INFORMATION",
      "uint32_t time_boot_ms, uint32_t cap_flags, uint8_t gimbal_device_id, float roll_min, float roll_max, float pitch_min,"
          + " float pitch_max, float yaw_min, float yaw_max");
  public static final MessageDef GIMBAL_MANAGER_STATUS = new MessageDef(281, "GIMBAL_MANAGER_STATUS",
      "uint32_t time_boot_ms, uint32_t flags, uint8_t gimbal_device_id, uint8_t primary_control_sysid, uint8_t primary_control_compid,"
          + " uint8_t secondary_control_sysid, uint8_t secondary_control_compid");
  public static final MessageDef GIMBAL_DEVICE_ATTITUDE_STATUS = new MessageDef(285, "GIMBAL_DEVICE_ATTITUDE_STATUS",
      "uint8_t target_system, uint8_t target_component, uint32_t time_boot_ms, uint16_t flags, float[4] q, float angular_velocity_x,"
          + " float angular_velocity_y, float angular_velocity_z, uint32_t failure_flags, +float delta_yaw, +float delta_yaw_velocity,"
          + " +uint8_t gimbal_device_id");
  public static final MessageDef GIMBAL_MANAGER_SET_PITCHYAW = new MessageDef(287, "GIMBAL_MANAGER_SET_PITCHYAW",
      "uint8_t target_system, uint8_t target_component, uint32_t flags, uint8_t gimbal_device_id, float pitch, float yaw,"
          + " float pitch_rate, float yaw_rate");
  public static final MessageDef PROTOCOL_VERSION = new MessageDef(300, "PROTOCOL_VERSION",
      "uint16_t version, uint16_t min_version, uint16_t max_version, uint8_t[8] spec_version_hash, uint8_t[8] library_version_hash");

  /** Every message the codec knows. */
  public static final List<MessageDef> ALL = List.of(HEARTBEAT, SYS_STATUS, SET_MODE, PARAM_REQUEST_READ, PARAM_REQUEST_LIST, PARAM_VALUE, PARAM_SET,
      GPS_RAW_INT, ATTITUDE, GLOBAL_POSITION_INT, MISSION_CURRENT, MISSION_REQUEST_LIST, MISSION_COUNT, MISSION_CLEAR_ALL,
      MISSION_ITEM_REACHED, MISSION_ACK, MISSION_REQUEST_INT, MISSION_ITEM_INT, VFR_HUD, COMMAND_INT, COMMAND_LONG, COMMAND_ACK,
      AUTOPILOT_VERSION, HOME_POSITION, EXTENDED_SYS_STATE, CAMERA_INFORMATION, CAMERA_SETTINGS, CAMERA_CAPTURE_STATUS,
      VIDEO_STREAM_INFORMATION, GIMBAL_MANAGER_INFORMATION, GIMBAL_MANAGER_STATUS, GIMBAL_DEVICE_ATTITUDE_STATUS,
      GIMBAL_MANAGER_SET_PITCHYAW, PROTOCOL_VERSION);

  private static final Map<Integer, MessageDef> BY_ID = ALL.stream().collect(Collectors.toUnmodifiableMap(MessageDef::id, Function.identity()));

  /** The message of that id, or {@code null} for one the codec does not know. */
  public static @Nullable MessageDef byId(int id) {
    return BY_ID.get(id);
  }
}
