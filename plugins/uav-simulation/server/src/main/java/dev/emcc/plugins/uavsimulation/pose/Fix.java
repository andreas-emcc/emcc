package dev.emcc.plugins.uavsimulation.pose;

import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * An object's last update as the camera uses it (brief functions 3 and 5): its position, its {@code
 * direction} and {@code speed} modifiers, and the time the update reached the worker on ECore's clock.
 *
 * <p>Between updates it is extrapolated along its direction at its speed, by {@link Geodesy#direct}
 * on WGS84, and its altitude at its climb rate (owner BEJ A), for at most {@link #MAX_EXTRAPOLATION}
 * (U4); then it holds. Its heading is held. With no speed, or speed 0, it keeps its place and its
 * altitude still goes on, but then goes back to the update's: such a climb may end without an update.
 *
 * @param position longitude, latitude and the altitude (metres HAE) when the object has one
 * @param direction degrees clockwise from true north, or {@code null}
 * @param speed metres a second over ground, or {@code null}
 * @param received when the update reached the worker
 * @param climb the climb rate, metres a second, downwards negative; 0 holds the altitude
 */
public record Fix(Position position, @Nullable Double direction, @Nullable Double speed, Instant received, double climb) {

  /** How far past an update the position is extrapolated (U4: about one tick and a late one). */
  public static final Duration MAX_EXTRAPOLATION = Duration.ofMillis(1500);

  /** The heights a pose may carry, metres HAE: a climb does not go on past them, or ECore would refuse the pose. */
  public static final double LOWEST = -1_000;
  public static final double HIGHEST = 20_000;

  /** Updates nearer in time than this give no climb rate of their own: a late one and the next can come almost together. */
  static final Duration LEAST_INTERVAL = Duration.ofMillis(500);

  /**
   * Moved far (brief function 5), along the ground: this many seconds at the object's speed, and at
   * least {@link #FAR_METRES}. An object that turns right round is off by 3 seconds of its speed when
   * its update is 1.5 s after the last, so a turn is never far.
   */
  static final double FAR_SECONDS = 4;
  static final double FAR_METRES = 20;

  /**
   * Moved far in height: this many seconds at the object's speed, and at least {@link
   * #FAR_HEIGHT_METRES}: room for a climb of 1 in 2 in an update 1.5 s after the last.
   */
  static final double FAR_HEIGHT_SECONDS = 0.75;
  static final double FAR_HEIGHT_METRES = 10;

  public Fix {
    Objects.requireNonNull(position, "position");
    Objects.requireNonNull(received, "received");
  }

  /** An update with nothing known of the one before it: its altitude is held. */
  public Fix(Position position, @Nullable Double direction, @Nullable Double speed, Instant received) {
    this(position, direction, speed, received, 0);
  }

  /**
   * This update as the one that follows {@code before} (brief function 5): with its climb rate, or,
   * when the position with its altitude, the direction and the speed are the same, {@code before}
   * itself: no move, so the extrapolation does not start again.
   */
  public Fix after(Fix before) {
    if (position.equals(before.position) && Objects.equals(direction, before.direction) && Objects.equals(speed, before.speed)) {
      return before;
    }
    return climbing(climbAfter(before, Duration.between(before.received, received)));
  }

  private double climbAfter(Fix before, Duration interval) {
    Double from = before.position.altitude();
    Double to = position.altitude();
    boolean stopped = !moving() && before.moving();
    if (from == null || to == null || stopped || interval.compareTo(MAX_EXTRAPOLATION) > 0 || movedFar(before)) {
      return 0;
    }
    return interval.compareTo(LEAST_INTERVAL) < 0 ? before.climb : (to - from) / seconds(interval);
  }

  private Fix climbing(double rate) {
    return new Fix(position, direction, speed, received, rate);
  }

  /** Whether this update puts the object further than the limits from where {@code before} had it by now. */
  boolean movedFar(Fix before) {
    Position expected = before.at(received).position();
    double v = Math.max(speed == null ? 0 : speed, before.speed == null ? 0 : before.speed);
    if (Geodesy.inverse(expected, position).distanceMetres() > Math.max(FAR_METRES, FAR_SECONDS * v)) {
      return true;
    }
    return expected.altitude() != null && position.altitude() != null
        && Math.abs(position.altitude() - expected.altitude()) > Math.max(FAR_HEIGHT_METRES, FAR_HEIGHT_SECONDS * v);
  }

  /** The heading: the direction, or 0 without one (brief function 4, as the simulator's radar takes it). */
  public double heading() {
    return direction == null ? 0 : Angles.azimuth(direction);
  }

  /** Whether it moves over ground between updates: a speed above 0. */
  public boolean moving() {
    return speed != null && speed > 0;
  }

  /**
   * This update as it counts at {@code time}: without its climb once an object that does not move over
   * ground has climbed for {@link #MAX_EXTRAPOLATION} since it.
   */
  Fix settled(Instant time) {
    return !moving() && climb != 0 && Duration.between(received, time).compareTo(MAX_EXTRAPOLATION) >= 0 ? climbing(0) : this;
  }

  /**
   * Where the object is at {@code time}: extrapolated from this update for the time since it, at most
   * {@link #MAX_EXTRAPOLATION}. A time before the update gives the update's position.
   */
  public Extrapolated at(Instant time) {
    return settled(time).extrapolated(time);
  }

  /** As {@link #at}, but a climb that has ended stays where it came to: what {@link Easing} starts from. */
  Extrapolated extrapolated(Instant time) {
    boolean climbs = climb != 0 && position.altitude() != null;
    Duration since = Duration.between(received, time);
    if (!moving() && !climbs || since.isNegative() || since.isZero()) {
      return new Extrapolated(position, false);
    }
    boolean held = since.compareTo(MAX_EXTRAPOLATION) > 0;
    double seconds = seconds(held ? MAX_EXTRAPOLATION : since);
    Position moved = moving() ? Geodesy.direct(position, heading(), speed * seconds) : position;
    if (climbs) {
      double from = position.altitude();
      double height = Math.clamp(from + climb * seconds, Math.min(from, LOWEST), Math.max(from, HIGHEST));
      moved = Position.of(moved.longitude(), moved.latitude(), height);
    }
    return new Extrapolated(moved, held);
  }

  private static double seconds(Duration d) {
    return d.toNanos() / 1e9;
  }

  /**
   * An extrapolated position.
   *
   * @param position the position, with the altitude carried on at the climb rate
   * @param held whether the extrapolation stopped at {@link #MAX_EXTRAPOLATION} (the status counts these)
   */
  public record Extrapolated(Position position, boolean held) {}
}
