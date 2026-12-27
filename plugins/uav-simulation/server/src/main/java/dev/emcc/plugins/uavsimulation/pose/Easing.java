package dev.emcc.plugins.uavsimulation.pose;

import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.geo.GeodesicLeg;
import dev.emcc.sdk.model.Position;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * The point Track an object aims at (brief function 6, U18, owner BEJ A). An update puts the target
 * elsewhere than the one before it had it by then; the camera does not follow that in one frame: over
 * the next {@link #DURATION} the point goes over to the target's extrapolated position, so the picture
 * does not yank at each update.
 *
 * <p>What is eased is the point, not the angles: a step of the platform's own position or heading then
 * leaves the target where it is in the picture. The point starts with the place and the speed it has
 * and ends with the target's (a cubic Hermite curve). An update while one is running adds to what is left.
 *
 * <p>Immutable; the worker keeps one for each running camera and drops it at a start and at a change of
 * target, mode or platform.
 *
 * @param target the target's update the point follows
 * @param from how far the point was from the target's extrapolated position at {@code since}
 * @param rate how fast that changed at {@code since}, a second
 * @param since when the easing began
 */
public record Easing(Fix target, Offset from, Offset rate, Instant since) {

  /** How long a difference is spread: the simulator's update interval. */
  public static final Duration DURATION = Duration.ofSeconds(1);

  /** An update that changes the target's place less than this, metres, and its speed less than this, metres a second, starts no easing. */
  static final double LEAST = 0.05;

  /** Over this time ahead the difference's rate is measured, about one frame. */
  private static final Duration STEP = Duration.ofMillis(40);

  public Easing {
    Objects.requireNonNull(target, "target");
    Objects.requireNonNull(from, "from");
    Objects.requireNonNull(rate, "rate");
    Objects.requireNonNull(since, "since");
  }

  /** From the target's extrapolated position to the point aimed at, metres north, east and up, or its rate. */
  record Offset(double north, double east, double up) {
    static final Offset NONE = new Offset(0, 0, 0);

    Offset plus(Offset o) {
      return new Offset(north + o.north, east + o.east, up + o.up);
    }

    Offset minus(Offset o) {
      return new Offset(north - o.north, east - o.east, up - o.up);
    }

    Offset times(double k) {
      return new Offset(north * k, east * k, up * k);
    }

    double length() {
      return Math.sqrt(north * north + east * east + up * up);
    }
  }

  /** Follows {@code target} with nothing to ease. */
  static Easing none(Fix target, Instant time) {
    return new Easing(target, Offset.NONE, Offset.NONE, time);
  }

  /**
   * The easing at {@code time}: {@code previous} while the target has no new update; at one, what is
   * left of it and the difference the update makes; nothing without a previous one, or when the update
   * moved the target far ({@link Fix#movedFar}). The end of a climb on the spot ({@link Fix#settled})
   * is eased as an update is.
   *
   * @param height the target's height where it has no altitude, metres HAE (U5)
   */
  static Easing next(@Nullable Easing previous, Fix update, double height, Instant time) {
    Fix target = update.settled(time);
    if (previous == null) {
      return none(target, time);
    }
    if (previous.target.equals(target)) {
      return previous;
    }
    if (target.movedFar(previous.target)) {
      return none(target, time);
    }
    Offset jump = between(target, previous.target, height, time);
    Offset rate = between(target, previous.target, height, time.plus(STEP)).minus(jump).times(1 / seconds(STEP));
    if (jump.length() < LEAST && rate.length() < LEAST) {
      return new Easing(target, previous.from, previous.rate, previous.since);
    }
    return new Easing(target, previous.left(time).plus(jump), previous.leftRate(time).plus(rate), time);
  }

  /** The point to aim at, at {@code time}, with its height. For the time of its {@link #next}. */
  Position point(double height, Instant time) {
    Position at = target.at(time).position();
    double up = heightOf(at, height);
    Offset left = left(time);
    if (left.equals(Offset.NONE)) {
      return Position.of(at.longitude(), at.latitude(), up);
    }
    Position moved = Geodesy.direct(at, Angles.azimuth(Math.toDegrees(Math.atan2(left.east, left.north))), Math.hypot(left.north, left.east));
    return Position.of(moved.longitude(), moved.latitude(), up + left.up);
  }

  /** What is left to ease at {@code time}: nothing from {@link #DURATION} after it began. */
  Offset left(Instant time) {
    double s = part(time);
    return s >= 1 ? Offset.NONE : from.times(1 + s * s * (2 * s - 3)).plus(rate.times(seconds(DURATION) * s * (1 - s) * (1 - s)));
  }

  /** How fast {@link #left} changes at {@code time}, a second. */
  private Offset leftRate(Instant time) {
    double s = part(time);
    return s >= 1 ? Offset.NONE : from.times(6 * s * (s - 1) / seconds(DURATION)).plus(rate.times((1 - s) * (1 - 3 * s)));
  }

  private double part(Instant time) {
    return Math.max(0, seconds(Duration.between(since, time)) / seconds(DURATION));
  }

  private static double seconds(Duration d) {
    return d.toNanos() / 1e9;
  }

  /** From where {@code to} has the target at {@code time} to where {@code from} has it. */
  private static Offset between(Fix to, Fix from, double height, Instant time) {
    Position a = to.extrapolated(time).position();
    Position b = from.extrapolated(time).position();
    GeodesicLeg leg = Geodesy.inverse(a, b);
    double azimuth = Math.toRadians(leg.initialAzimuth());
    return new Offset(leg.distanceMetres() * Math.cos(azimuth), leg.distanceMetres() * Math.sin(azimuth), heightOf(b, height) - heightOf(a, height));
  }

  private static double heightOf(Position p, double height) {
    return p.altitude() != null ? p.altitude() : height;
  }
}
