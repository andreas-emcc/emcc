package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.geo.GeodesicLeg;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;

/**
 * The flight model (the brief, functions 13 and 14; M8 to M11, M14): one step moves a vehicle by
 * {@code dt} seconds towards what it was told. Its link's worker runs it at 10 Hz. Pure: no time,
 * no randomness, no wind (M3).
 *
 * <p>A <b>multirotor</b> moves straight towards its point, its nose turning that way at its turn
 * rate, and hovers there; it takes off straight up and lands straight down. A <b>fixed-wing</b>
 * flies at least its minimum speed, turns with at most its bank, and holds by circling its point
 * clockwise at 15 m/s with a radius of 80 m; it takes off ahead along its heading and lands by
 * circling down onto its point. The ground is flat at home's height (M10).
 */
final class Flight {

  private Flight() {}

  /** A kind's numbers (function 13). {@code turnRate} is a multirotor's, degrees a second; a fixed-wing's follows from its bank. */
  record Performance(double min, double cruise, double max, double climb, double descent, double turnRate, double acceleration) {}

  static final Performance MULTIROTOR = new Performance(0, 10, 15, 5, 3, 90, 3);
  static final Performance FIXED_WING = new Performance(15, 22, 35, 5, 4, 0, 2);

  static final double G = 9.80665;
  /** A fixed-wing's largest bank, degrees. */
  static final double BANK = 30;
  /** A fixed-wing's hold: its circle's radius and speed (M9). */
  static final double LOITER_RADIUS = 80;
  static final double LOITER_SPEED = 15;
  /** A multirotor lands at 1 m/s for its last metres. */
  static final double SLOW_LANDING = 1;
  static final double SLOW_LANDING_HEIGHT = 5;
  /** A vehicle armed on the ground disarms itself after this many seconds, as PX4 does (function 14). */
  static final double AUTO_DISARM = 5;
  /** A return climbs to at least this above home (function 11). */
  static final double RETURN_HEIGHT = 30;
  /** A take-off without an altitude climbs this far above home (MIS_TAKEOFF_ALT). */
  static final double TAKEOFF_HEIGHT = 20;
  /** A multirotor is at its point within this. */
  static final double ARRIVED = 0.5;
  /** How far ahead a fixed-wing looks to meet its circle, metres. */
  private static final double LOOK_AHEAD = 40;
  /** How hard a fixed-wing turns to its wanted heading, per second. */
  private static final double STEER = 1.0;
  /** How hard a vehicle climbs to its height, per second. */
  private static final double HEIGHT_GAIN = 2.0;

  static Performance performance(VehicleConfig.Kind kind) {
    return kind == VehicleConfig.Kind.FIXED_WING ? FIXED_WING : MULTIROTOR;
  }

  /** A speed within the kind's limits; a multirotor's at least 1 m/s. */
  static double clampSpeed(VehicleConfig.Kind kind, double speed) {
    Performance p = performance(kind);
    return Math.max(Math.max(p.min(), 1), Math.min(p.max(), speed));
  }

  /** One step of {@code dt} seconds. */
  static void step(Vehicle v, double dt) {
    boolean fixedWing = v.config.kind() == VehicleConfig.Kind.FIXED_WING;
    switch (v.mode) {
      case READY -> onGround(v, dt);
      case MISSION -> mission(v, dt, fixedWing);
      case TAKEOFF -> takeOff(v, dt, fixedWing);
      case HOLD -> hold(v, dt, fixedWing);
      case RETURN -> returnHome(v, dt, fixedWing);
      case LAND -> land(v, dt, fixedWing);
    }
    if (v.onGround() && v.armed) {
      v.armedOnGround += dt;
      if (v.armedOnGround >= AUTO_DISARM) {
        v.armed = false;
        v.mode = Vehicle.Mode.READY;
      }
    } else {
      v.armedOnGround = 0;
    }
  }

  private static void onGround(Vehicle v, double dt) {
    if (!v.onGround()) {
      v.holdHere(); // in the air without a guided mode: hold
      return;
    }
    stand(v);
  }

  private static void stand(Vehicle v) {
    v.groundSpeed = 0;
    v.climb = 0;
    v.roll = 0;
    v.pitch = 0;
    v.height = v.ground();
  }

  private static void takeOff(Vehicle v, double dt, boolean fixedWing) {
    v.landedState = Mav.LANDED_TAKEOFF;
    if (fixedWing) {
      // Ahead along its heading at its cruise speed; it climbs once it flies.
      Performance p = FIXED_WING;
      v.groundSpeed = approach(v.groundSpeed, p.cruise(), p.acceleration() * dt);
      v.course = v.heading;
      double rate = v.groundSpeed >= p.min() ? vertical(v, dt, p) : 0;
      v.climb = rate;
      v.height += rate * dt;
      v.roll = 0;
      v.pitch = Math.toDegrees(Math.atan2(rate, Math.max(v.groundSpeed, 1)));
      advance(v, v.course, v.groundSpeed * dt);
    } else {
      v.groundSpeed = 0;
      v.climb = vertical(v, dt, MULTIROTOR);
      v.height += v.climb * dt;
    }
    if (Math.abs(v.targetHeight - v.height) < 0.05) {
      v.height = v.targetHeight;
      v.climb = 0;
      v.landedState = Mav.LANDED_IN_AIR;
      if (v.mode != Vehicle.Mode.MISSION) {
        v.holdHere(); // a mission's take-off goes on with the next item (Missions)
      }
    }
  }

  /**
   * A mission's step ({@link Missions} set the target): on the ground it stands until a take-off,
   * then it climbs; at a reached item it holds there (a multirotor hovers, a fixed-wing circles);
   * otherwise it flies to the item, a fixed-wing straight towards it at its commanded speed.
   */
  private static void mission(Vehicle v, double dt, boolean fixedWing) {
    if (v.landedState == Mav.LANDED_TAKEOFF) {
      takeOff(v, dt, fixedWing);
    } else if (v.onGround()) {
      stand(v);
    } else if (v.atItem) {
      hold(v, dt, fixedWing);
    } else if (fixedWing) {
      v.landedState = Mav.LANDED_IN_AIR;
      toward(v, dt, v.targetLongitude, v.targetLatitude);
    } else {
      v.landedState = Mav.LANDED_IN_AIR;
      hover(v, dt, v.targetLongitude, v.targetLatitude, true);
    }
  }

  /** A fixed-wing straight towards a point: it turns to it at most at its bank's rate, at its commanded speed. */
  private static void toward(Vehicle v, double dt, double lon, double lat) {
    Performance p = FIXED_WING;
    v.groundSpeed = Math.max(p.min(), approach(v.groundSpeed, v.commandedSpeed, p.acceleration() * dt));
    double error = Math.toRadians(wrap(bearing(v, lon, lat) - v.heading));
    double maxRate = G * Math.tan(Math.toRadians(BANK)) / v.groundSpeed; // rad/s
    double rate = Math.max(-maxRate, Math.min(maxRate, STEER * error));
    v.heading = normalise(v.heading + Math.toDegrees(rate * dt));
    v.course = v.heading;
    v.roll = Math.toDegrees(Math.atan(v.groundSpeed * rate / G));
    advance(v, v.course, v.groundSpeed * dt);
    v.climb = vertical(v, dt, p);
    v.height += v.climb * dt;
    v.pitch = Math.toDegrees(Math.atan2(v.climb, v.groundSpeed));
  }

  private static void hold(Vehicle v, double dt, boolean fixedWing) {
    v.landedState = Mav.LANDED_IN_AIR;
    if (fixedWing) {
      circle(v, dt, v.targetLongitude, v.targetLatitude, FIXED_WING, false);
    } else {
      hover(v, dt, v.targetLongitude, v.targetLatitude, true);
    }
  }

  private static void returnHome(Vehicle v, double dt, boolean fixedWing) {
    v.landedState = Mav.LANDED_IN_AIR;
    VehicleConfig c = v.config;
    v.targetLongitude = c.longitude();
    v.targetLatitude = c.latitude();
    v.targetHeight = Math.max(v.targetHeight, c.height() + RETURN_HEIGHT);
    double distance = distance(v, c.longitude(), c.latitude());
    if (fixedWing) {
      circle(v, dt, c.longitude(), c.latitude(), FIXED_WING, false);
      if (distance <= LOITER_RADIUS * 1.2) {
        v.mode = Vehicle.Mode.LAND; // circles down onto home
      }
      return;
    }
    // A multirotor climbs first, then flies home, then lands there.
    boolean high = v.height >= v.targetHeight - 0.5;
    if (high) {
      hover(v, dt, c.longitude(), c.latitude(), true);
    } else {
      hover(v, dt, v.longitude, v.latitude, true); // stops where it is and climbs
    }
    if (high && distance <= ARRIVED) {
      v.mode = Vehicle.Mode.LAND;
    }
  }

  private static void land(Vehicle v, double dt, boolean fixedWing) {
    if (v.onGround()) {
      stand(v); // landed: it waits for its disarm
      return;
    }
    v.landedState = Mav.LANDED_LANDING;
    double ground = v.ground();
    if (fixedWing) {
      v.targetHeight = ground;
      circle(v, dt, v.targetLongitude, v.targetLatitude, FIXED_WING, true);
    } else {
      // Over its point first, then straight down, slowly for the last metres.
      boolean over = distance(v, v.targetLongitude, v.targetLatitude) <= ARRIVED;
      if (!over) {
        double h = v.targetHeight;
        v.targetHeight = v.height;
        hover(v, dt, v.targetLongitude, v.targetLatitude, true);
        v.targetHeight = h;
        return;
      }
      hover(v, dt, v.targetLongitude, v.targetLatitude, false);
      double rate = v.height - ground > SLOW_LANDING_HEIGHT ? MULTIROTOR.descent() : SLOW_LANDING;
      v.climb = -Math.min(rate, (v.height - ground) / dt);
      v.height += v.climb * dt;
    }
    if (v.height <= ground + 0.01) {
      touchDown(v);
    }
  }

  private static void touchDown(Vehicle v) {
    stand(v);
    v.landedState = Mav.LANDED_ON_GROUND;
    v.targetHeight = v.ground();
    v.armedOnGround = 0; // it disarms itself 5 s after it landed
  }

  /**
   * A multirotor towards a point: its speed up to the commanded one and down to stop there, its nose
   * turning towards it; with {@code climb} it also climbs or descends to its target height.
   */
  private static void hover(Vehicle v, double dt, double lon, double lat, boolean climb) {
    Performance p = MULTIROTOR;
    GeodesicLeg leg = Geodesy.inverse(position(v), Position.of(lon, lat));
    double distance = leg.distanceMetres();
    double wanted = distance <= ARRIVED ? 0 : Math.min(v.commandedSpeed, Math.sqrt(2 * p.acceleration() * distance));
    v.groundSpeed = approach(v.groundSpeed, wanted, p.acceleration() * dt);
    if (distance > ARRIVED) {
      v.course = leg.initialAzimuth();
      v.heading = turn(v.heading, v.course, p.turnRate() * dt);
    }
    double step = v.groundSpeed * dt;
    if (step >= distance) {
      v.longitude = lon;
      v.latitude = lat;
      if (distance <= ARRIVED) {
        v.groundSpeed = 0;
      }
    } else {
      advance(v, v.course, step);
    }
    v.roll = 0; // M8
    v.pitch = 0;
    if (climb) {
      v.climb = vertical(v, dt, p);
      v.height += v.climb * dt;
    } else {
      v.climb = 0;
    }
  }

  /**
   * A fixed-wing towards a point and round it, clockwise at {@link #LOITER_RADIUS}: it steers for the
   * circle's tangent, turning towards the point while outside it, at most at its bank's rate. Near
   * the point it slows to {@link #LOITER_SPEED}; with {@code landing} it descends at its descent rate.
   */
  private static void circle(Vehicle v, double dt, double lon, double lat, Performance p, boolean landing) {
    GeodesicLeg leg = Geodesy.inverse(position(v), Position.of(lon, lat));
    double distance = leg.distanceMetres();
    double toCentre = leg.initialAzimuth();
    boolean near = distance < LOITER_RADIUS * 3;
    double wantedSpeed = near ? LOITER_SPEED : v.commandedSpeed;
    v.groundSpeed = Math.max(p.min(), approach(v.groundSpeed, wantedSpeed, p.acceleration() * dt));
    double tangent = toCentre - 90; // the centre on the right
    double wanted = tangent + Math.toDegrees(Math.atan((distance - LOITER_RADIUS) / LOOK_AHEAD));
    double error = Math.toRadians(wrap(wanted - v.heading));
    double maxRate = G * Math.tan(Math.toRadians(BANK)) / v.groundSpeed; // rad/s
    double feedForward = near ? v.groundSpeed / LOITER_RADIUS : 0;
    double rate = Math.max(-maxRate, Math.min(maxRate, feedForward + STEER * error));
    v.heading = normalise(v.heading + Math.toDegrees(rate * dt));
    v.course = v.heading;
    v.roll = Math.toDegrees(Math.atan(v.groundSpeed * rate / G));
    advance(v, v.course, v.groundSpeed * dt);
    if (landing) {
      v.climb = -Math.min(p.descent(), (v.height - v.ground()) / dt);
    } else {
      v.climb = vertical(v, dt, p);
    }
    v.height += v.climb * dt;
    v.pitch = Math.toDegrees(Math.atan2(v.climb, v.groundSpeed));
  }

  /** The climb rate towards the target height, at most the kind's climb and descent rates, landing on it. */
  private static double vertical(Vehicle v, double dt, Performance p) {
    double target = Math.max(v.targetHeight, v.ground());
    double difference = target - v.height;
    double rate = Math.max(-p.descent(), Math.min(p.climb(), difference * HEIGHT_GAIN));
    if (Math.abs(rate * dt) > Math.abs(difference)) {
      rate = difference / dt;
    }
    return rate;
  }

  private static void advance(Vehicle v, double azimuth, double metres) {
    if (metres <= 0) {
      return;
    }
    Position next = Geodesy.direct(position(v), azimuth, metres);
    v.longitude = next.longitude();
    v.latitude = next.latitude();
  }

  static double distance(Vehicle v, double lon, double lat) {
    return Geodesy.inverse(position(v), Position.of(lon, lat)).distanceMetres();
  }

  /** The initial azimuth from the vehicle to a point, degrees. */
  static double bearing(Vehicle v, double lon, double lat) {
    return Geodesy.inverse(position(v), Position.of(lon, lat)).initialAzimuth();
  }

  private static Position position(Vehicle v) {
    return Position.of(v.longitude, v.latitude);
  }

  private static double approach(double value, double target, double step) {
    return value < target ? Math.min(target, value + step) : Math.max(target, value - step);
  }

  /** {@code from} turned towards {@code to} by at most {@code step} degrees. */
  private static double turn(double from, double to, double step) {
    double error = wrap(to - from);
    return normalise(from + Math.max(-step, Math.min(step, error)));
  }

  /** An angle as âˆ’180 to 180 degrees. */
  static double wrap(double degrees) {
    double a = ((degrees % 360) + 540) % 360 - 180;
    return a == -180 ? 180 : a;
  }

  /** An angle as 0 to below 360 degrees. */
  static double normalise(double degrees) {
    double a = ((degrees % 360) + 360) % 360;
    return a >= 360 ? 0 : a;
  }
}
