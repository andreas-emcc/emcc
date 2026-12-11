package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;

/**
 * A vehicle's camera and gimbal as the controller commands them (the brief, function 18): the
 * pointing, as pitch and yaw or a point to look at, the rates the worker integrates at 10 Hz, and
 * the zoom. It is the gimbal's whole commanded state, which each {@code camera-control} item
 * carries; {@code uav-simulation} points its camera by it. Only the vehicle's link worker touches it.
 */
final class Camera {

  static final String KIND = "uav-simulation.camera-control";

  /** Pitch limits, degrees, up positive (function 18). */
  static final double PITCH_MIN = -90;
  static final double PITCH_MAX = 30;
  /** Yaw limits, degrees. */
  static final double YAW_MIN = -180;
  static final double YAW_MAX = 180;
  /** Continuous zoom, percent a second, and one zoom step, percent. */
  static final double ZOOM_RATE = 20;
  static final double ZOOM_STEP = 10;

  // Gimbal Protocol v2's manager flags (GIMBAL_MANAGER_FLAGS).
  static final int FLAG_RETRACT = 1;
  static final int FLAG_NEUTRAL = 2;
  static final int FLAG_YAW_LOCK = 16;
  static final int FLAG_YAW_IN_VEHICLE_FRAME = 32;
  static final int FLAG_YAW_IN_EARTH_FRAME = 64;

  private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  /** Degrees, up positive, within the limits. */
  double pitch;
  /** Degrees −180 to 180, clockwise, relative to the vehicle's heading or, when {@link #north}, to north. */
  double yaw;
  boolean north;
  /** Degrees a second. */
  double pitchRate;
  double yawRate;
  /** The point it looks at, {@code [longitude, latitude, height HAE]}, or null for angles. */
  double @Nullable [] lookAt;
  /** Percent, 0 (widest) to 100 (narrowest). */
  double zoom;
  /** −1, 0 or 1: continuous zoom out, stopped, in. */
  int zoomDirection;
  /** The controller with primary control (DO_GIMBAL_MANAGER_CONFIGURE), 0 for none. */
  int primarySystem;
  int primaryComponent;
  /** A controller commanded it since the start: it then keeps sending its state, handed over or not. */
  boolean commanded;
  /** Its state changed since the last item. */
  boolean changed;
  /** When the last item went, or null. */
  @Nullable Instant lastItem;

  /** Ahead and level, widest, uncommanded (the start, and after a restart). */
  void reset() {
    pitch = 0;
    yaw = 0;
    north = false;
    pitchRate = 0;
    yawRate = 0;
    lookAt = null;
    zoom = 0;
    zoomDirection = 0;
    primarySystem = 0;
    primaryComponent = 0;
    commanded = false;
    changed = false;
    lastItem = null;
  }

  Camera() {
    reset();
  }

  // ---- the commands ----

  /**
   * Gimbal Protocol v2's pitch and yaw: angles in degrees, or, for an angle that is NaN, its rate in
   * degrees a second; NaN for both keeps the axis. The flags choose the yaw's frame, and neutral or
   * retract points ahead and level.
   */
  void pitchYaw(double pitchAngle, double yawAngle, double pitchRateIn, double yawRateIn, int flags, Vehicle v) {
    commanded();
    if ((flags & (FLAG_NEUTRAL | FLAG_RETRACT)) != 0) {
      neutral();
      return;
    }
    double[] point = lookAt;
    if (point != null) {
      double[] angles = anglesTo(point, v);
      lookAt = null; // angles now: stop looking at the point
      pitch = angles[0];
      yaw = angles[1];
      north = false;
    }
    boolean wantNorth = (flags & (FLAG_YAW_LOCK | FLAG_YAW_IN_EARTH_FRAME)) != 0;
    if (wantNorth != north) {
      yaw = Flight.wrap(north ? yaw - v.heading : yaw + v.heading); // the same direction in the other frame
      north = wantNorth;
    }
    if (Double.isFinite(pitchAngle)) {
      pitch = clamp(pitchAngle, PITCH_MIN, PITCH_MAX);
      pitchRate = 0;
    } else if (Double.isFinite(pitchRateIn)) {
      pitchRate = pitchRateIn;
    }
    if (Double.isFinite(yawAngle)) {
      yaw = clamp(Flight.wrap(yawAngle), YAW_MIN, YAW_MAX);
      yawRate = 0;
    } else if (Double.isFinite(yawRateIn)) {
      yawRate = yawRateIn;
    }
  }

  /** Ahead and level: azimuth 0°, depression 0°, relative to the vehicle. */
  void neutral() {
    commanded();
    lookAt = null;
    pitch = 0;
    yaw = 0;
    north = false;
    pitchRate = 0;
    yawRate = 0;
  }

  /** Looks at a point: {@code [longitude, latitude, height HAE]}. */
  void lookAt(double longitude, double latitude, double height) {
    commanded();
    lookAt = new double[] {longitude, latitude, clamp(height, -1_000, 10_000)};
    pitchRate = 0;
    yawRate = 0;
  }

  /** Stops looking at the point and keeps the angles of this moment, relative to the vehicle. */
  void lookAtNone(Vehicle v) {
    commanded();
    double[] point = lookAt;
    if (point != null) {
      double[] angles = anglesTo(point, v);
      pitch = angles[0];
      yaw = angles[1];
      north = false;
      lookAt = null;
    }
  }

  /** {@code ZOOM_TYPE_RANGE}: 0 to 100 %. */
  void zoomTo(double percent) {
    commanded();
    zoom = clamp(percent, 0, 100);
    zoomDirection = 0;
  }

  /** {@code ZOOM_TYPE_STEP}: 10 % a step, in (positive) or out. */
  void zoomSteps(double steps) {
    commanded();
    zoom = clamp(zoom + Math.signum(steps) * Math.max(1, Math.round(Math.abs(steps))) * ZOOM_STEP, 0, 100);
    zoomDirection = 0;
  }

  /** {@code ZOOM_TYPE_CONTINUOUS}: −1 out, 0 stop, 1 in, at 20 % a second. */
  void zoomContinuous(double direction) {
    commanded();
    zoomDirection = (int) Math.signum(direction);
  }

  private void commanded() {
    commanded = true;
    changed = true;
  }

  // ---- the 10 Hz step ----

  /** Turns by the rates and zooms by the continuous zoom over {@code dt} seconds. */
  void step(double dt) {
    if (pitchRate != 0 && lookAt == null) {
      double next = clamp(pitch + pitchRate * dt, PITCH_MIN, PITCH_MAX);
      changed |= next != pitch;
      pitch = next;
    }
    if (yawRate != 0 && lookAt == null) {
      double next = clamp(yaw + yawRate * dt, YAW_MIN, YAW_MAX);
      changed |= next != yaw;
      yaw = next;
    }
    if (zoomDirection != 0) {
      double next = clamp(zoom + zoomDirection * ZOOM_RATE * dt, 0, 100);
      changed |= next != zoom;
      zoom = next;
    }
  }

  // ---- what it says ----

  /** The horizontal field of view, degrees: from the widest at 0 % to the narrowest at 100 %, by equal ratios (M13). */
  double fieldOfView(VehicleConfig config) {
    double widest = config.widestFieldOfView();
    double narrowest = config.narrowestFieldOfView();
    return clamp(widest * Math.pow(narrowest / widest, zoom / 100), 0.1, 120);
  }

  /** The item's payload ({@code uav-simulation}'s brief, section 12.2): the whole commanded state at {@code time}. */
  JsonObject payload(VehicleConfig config, Instant time) {
    JsonObject.Builder b = JsonObject.builder().put("time", JsonString.of(TIME.format(time)));
    double[] point = lookAt;
    if (point != null) {
      b.put("lookAt", JsonArray.of(JsonNumber.of(round(point[0], 7)), JsonNumber.of(round(point[1], 7)), JsonNumber.of(round(point[2], 2))));
    } else {
      double azimuth = round(((yaw % 360) + 360) % 360, 3);
      b.put("pointing", JsonObject.builder()
          .put("azimuth", JsonNumber.of(azimuth >= 360 ? 0 : azimuth))
          .put("depression", JsonNumber.of(round(-pitch, 3) + 0.0)) // MAVLink's pitch is up positive (+0.0: no −0)
          .put("relativeTo", JsonString.of(north ? "north" : "vehicle"))
          .build());
    }
    b.put("fieldOfView", JsonObject.builder().put("horizontal", JsonNumber.of(round(fieldOfView(config), 3))).build());
    return b.build();
  }

  /**
   * The commanded pointing relative to the vehicle, {@code [pitch, yaw]} in degrees, for the gimbal
   * device's attitude: a point to look at turned into angles from the vehicle's position.
   */
  double[] relative(Vehicle v) {
    double[] point = lookAt;
    if (point != null) {
      return anglesTo(point, v);
    }
    return new double[] {pitch, north ? Flight.wrap(yaw - v.heading) : yaw};
  }

  /**
   * The angles from the vehicle to a point, {@code [pitch, yaw relative to its heading]}, along the
   * straight (ECEF) line, the pitch clamped to the gimbal's limits.
   */
  private static double[] anglesTo(double[] point, Vehicle v) {
    double[] from = ecef(v.longitude, v.latitude, v.height);
    double[] to = ecef(point[0], point[1], point[2]);
    double dx = to[0] - from[0];
    double dy = to[1] - from[1];
    double dz = to[2] - from[2];
    double lon = Math.toRadians(v.longitude);
    double lat = Math.toRadians(v.latitude);
    double east = -Math.sin(lon) * dx + Math.cos(lon) * dy;
    double northward = -Math.sin(lat) * Math.cos(lon) * dx - Math.sin(lat) * Math.sin(lon) * dy + Math.cos(lat) * dz;
    double up = Math.cos(lat) * Math.cos(lon) * dx + Math.cos(lat) * Math.sin(lon) * dy + Math.sin(lat) * dz;
    double azimuth = Math.toDegrees(Math.atan2(east, northward));
    double elevation = Math.toDegrees(Math.atan2(up, Math.hypot(east, northward)));
    return new double[] {clamp(elevation, PITCH_MIN, PITCH_MAX), Flight.wrap(azimuth - v.heading)};
  }

  /** WGS84 longitude, latitude (degrees) and height (metres HAE) to earth-centred coordinates, metres. */
  static double[] ecef(double longitude, double latitude, double height) {
    double a = 6_378_137.0;
    double f = 1 / 298.257223563;
    double e2 = f * (2 - f);
    double lat = Math.toRadians(latitude);
    double lon = Math.toRadians(longitude);
    double n = a / Math.sqrt(1 - e2 * Math.sin(lat) * Math.sin(lat));
    return new double[] {
        (n + height) * Math.cos(lat) * Math.cos(lon), (n + height) * Math.cos(lat) * Math.sin(lon), (n * (1 - e2) + height) * Math.sin(lat)};
  }

  /** The manager's flags now: the yaw's frame. */
  int managerFlags() {
    return north ? FLAG_YAW_LOCK | FLAG_YAW_IN_EARTH_FRAME : FLAG_YAW_IN_VEHICLE_FRAME;
  }

  static double clamp(double value, double min, double max) {
    return Math.max(min, Math.min(max, value));
  }

  private static double round(double value, int places) {
    double scale = Math.pow(10, places);
    return Math.round(value * scale) / scale;
  }
}
