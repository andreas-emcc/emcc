package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.model.MapObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One vehicle's state in its link's worker: where it is, how it flies, what it was told and what mode
 * it is in. Only that worker touches it; {@link Flight} moves it.
 */
final class Vehicle {

  /** The modes a vehicle is in (the brief, function 12), with PX4's numbers (M2). */
  enum Mode {
    READY(4, 1, "Ready"),
    TAKEOFF(4, 2, "Take off"),
    HOLD(4, 3, "Hold"),
    MISSION(4, 4, "Mission"),
    RETURN(4, 5, "Return"),
    LAND(4, 6, "Land");

    final int main;
    final int sub;
    final String words;

    Mode(int main, int sub, String words) {
      this.main = main;
      this.sub = sub;
      this.words = words;
    }
  }

  VehicleConfig config;
  /** The vehicle's object id, by {@code Ids.uuidV7()}, kept in the link's document. */
  final UUID objectId;
  /** The stored object's version, or -1 before it is known. */
  long version = -1;
  /** The stored object, once known. */
  @Nullable MapObject stored;
  /** A write is in flight. */
  boolean writing;
  /** Its stored content differs from what it should be: write at the next save. */
  boolean dirty = true;
  /** What the last write sent ({@link #saved()}), to write a vehicle on the ground only when it changed. */
  @Nullable String lastSaved;

  // ---- where it is and how it moves ----
  double longitude;
  double latitude;
  /** Metres above the ellipsoid. */
  double height;
  /** Where its nose points: degrees clockwise from north, 0 to below 360. */
  double heading;
  /** Where it moves over the ground (a multirotor need not move where its nose points), 0 to below 360. */
  double course;
  /** Metres a second over the ground. */
  double groundSpeed;
  /** Metres a second, up positive. */
  double climb;
  /** Degrees, right wing down positive. */
  double roll;
  /** Degrees, nose up positive. */
  double pitch;

  // ---- what it was told ----
  boolean armed;
  Mode mode = Mode.READY;
  int landedState = Mav.LANDED_ON_GROUND;
  /** A user handed it over to the link's controller (the brief, function 22); never kept across a restart (M12). */
  boolean handedOver;
  /** The point it flies to and holds at (a reposition, home on a return, the landing point). */
  double targetLongitude;
  double targetLatitude;
  /** The height it climbs or descends to, metres HAE. */
  double targetHeight;
  /** The commanded speed, metres a second, within its kind's limits. */
  double commandedSpeed;
  /** Seconds it has stood armed on the ground. */
  double armedOnGround;
  /** What a pause interrupted, for its continue (function 11), or null. */
  @Nullable Resume resume;

  /** Its camera and gimbal as commanded (the brief, function 18). */
  final Camera camera = new Camera();
  /**
   * It has a camera the controller can point: one in its settings, with a sound field-of-view range,
   * and {@code uav-simulation}'s camera-control channel there (function 17). The link worker sets it.
   */
  boolean cameraUp;

  // ---- its mission (the brief, function 15) ----
  /** The uploaded mission, kept in the plugin's documents. */
  Mission mission = Mission.NONE;
  /** The current item's sequence number. */
  int current;
  /** It has reached the current item and holds there for {@link #holdLeft} seconds. */
  boolean atItem;
  /** The current item has been started: its target set. */
  boolean itemBegun;
  double holdLeft;
  /** It ran its mission to the end; {@link #missionStarted} once it started it since the upload or restart. */
  boolean missionDone;
  boolean missionStarted;
  /** An upload in progress, or null. */
  @Nullable Upload upload;
  /** What the last {@code MISSION_CURRENT} said, to send one at once when it changes. */
  @Nullable String missionShown;

  /** An upload from the controller (function 15): the items so far, and when the next was asked for. */
  static final class Upload {
    final int count;
    final int from;
    final int fromComponent;
    final List<Mission.Item> items = new ArrayList<>();
    Instant askedAt;
    int tries;

    Upload(int count, int from, int fromComponent, Instant askedAt) {
      this.count = count;
      this.from = from;
      this.fromComponent = fromComponent;
      this.askedAt = askedAt;
    }
  }

  /** The guided state a {@code DO_PAUSE_CONTINUE} goes back to. */
  record Resume(Mode mode, double longitude, double latitude, double height) {}

  Vehicle(VehicleConfig config, UUID objectId) {
    this.config = config;
    this.objectId = objectId;
    standAt(config.longitude(), config.latitude());
  }

  /** Stands disarmed on the ground at a position (at the start and after a restart, function 16), at home's height. */
  void standAt(double lon, double lat) {
    longitude = lon;
    latitude = lat;
    height = config.height();
    heading = 0;
    course = 0;
    groundSpeed = 0;
    climb = 0;
    roll = 0;
    pitch = 0;
    armed = false;
    mode = Mode.READY;
    landedState = Mav.LANDED_ON_GROUND;
    handedOver = false;
    targetLongitude = lon;
    targetLatitude = lat;
    targetHeight = height;
    commandedSpeed = Flight.performance(config.kind()).cruise();
    armedOnGround = 0;
    resume = null;
    camera.reset();
    current = 0; // the mission stays, not running (function 16)
    atItem = false;
    itemBegun = false;
    holdLeft = 0;
    missionDone = false;
    missionStarted = false;
    upload = null;
  }

  boolean onGround() {
    return landedState == Mav.LANDED_ON_GROUND;
  }

  /** The height of the ground, flat at home's (M10). */
  double ground() {
    return config.height();
  }

  /** Holds where it is now, at its height: a multirotor hovers, a fixed-wing circles (functions 11 and 22). */
  void holdHere() {
    mode = Mode.HOLD;
    targetLongitude = longitude;
    targetLatitude = latitude;
    targetHeight = height;
  }

  /**
   * Taken back on the ground (the brief, function 22; STPA-9): it stops its mission, so a vehicle
   * waiting in Mission mode does not start it when it is armed later. The mission stays, not
   * running; an armed vehicle stays armed until its 5 s disarm.
   */
  void takenBackOnGround() {
    mode = Mode.READY;
    missionStarted = false;
    atItem = false;
    itemBegun = false;
    holdLeft = 0;
    targetLongitude = longitude;
    targetLatitude = latitude;
    targetHeight = height;
  }

  /** What a save writes, rounded as the object stores it, to tell whether a vehicle on the ground changed. */
  String saved() {
    return String.format(java.util.Locale.ROOT, "%.7f %.7f %.2f %.1f %.2f", longitude, latitude, height, heading, groundSpeed);
  }

  /** The value of the declared field {@code vehicle}: {@code <link id>/<system id>}. */
  static String fieldValue(String linkId, int systemId) {
    return linkId + "/" + systemId;
  }

  @Override
  public String toString() {
    return config.name() + " (" + config.systemId() + ")";
  }

  static @Nullable Mode modeOf(int main, int sub) {
    for (Mode m : Mode.values()) {
      if (m.main == main && m.sub == sub) {
        return m;
      }
    }
    return null;
  }
}
