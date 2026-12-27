package dev.emcc.plugins.uavsimulation.pose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleFunction;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Track an object's picture at its target's updates (brief functions 5 and 6; owner BEJ A): what the ground does in it, frame by frame. */
class EasingTest {

  private static final Instant T0 = Instant.parse("2026-12-26T12:00:00Z");
  private static final SecurityLabel LABEL = SecurityLabel.of("NATO", "UNCLASSIFIED");
  /** Latitude ≠ longitude. */
  private static final Position START = Position.of(17.30, 62.40, 100);
  private static final double FOV = 7;
  private static final int WIDTH = 1280;
  private static final double FOCAL = WIDTH / 2.0 / Math.tan(Math.toRadians(FOV / 2));
  /** The simulator's updates come up to about 0.1 s late (U4). */
  private static final double[] LATE = {0, 0.1, 0.03, 0, 0.08, 0.1, 0, 0.05, 0.1, 0.02};
  private static final double SLOPE = Math.tan(Math.toRadians(22));

  /** Where a track is after so many seconds, and how it moves. */
  private record State(Position at, @Nullable Double direction, @Nullable Double speed) {}

  /** One frame: its pose, and where the target is drawn and a point fixed to the ground lies in the picture. */
  private record Shot(double seconds, Pose pose, Position target) {}

  /** The latest update of {@code track} that has reached the worker by {@code seconds}, with its climb rate. */
  private static final class Feed {
    private final DoubleFunction<State> track;
    private final double until;
    private Fix fix;
    private int next = 1;

    Feed(DoubleFunction<State> track, double until) {
      this.track = track;
      this.until = until;
      this.fix = fix(track.apply(0), 0);
    }

    Fix at(double seconds) {
      while (next <= until && next + LATE[next % LATE.length] <= seconds) {
        fix = fix(track.apply(next), next + LATE[next % LATE.length]).after(fix);
        next++;
      }
      return fix;
    }

    private static Fix fix(State s, double received) {
      return new Fix(s.at(), s.direction(), s.speed(), time(received));
    }
  }

  private static Instant time(double seconds) {
    return T0.plusNanos(Math.round(seconds * 1e9));
  }

  private static List<Shot> film(DoubleFunction<State> platform, DoubleFunction<State> target, int rate, double to) {
    return film(platform, target, rate, to, to, true);
  }

  /** With {@code asNow} false: the height held between the updates and no easing, as before BEJ A. */
  private static List<Shot> film(DoubleFunction<State> platform, DoubleFunction<State> target, int rate, double to, double updatesUntil, boolean asNow) {
    Pose.Setup setup = new Pose.Setup(new Pointing.TrackObject(100), FOV, new Frame(WIDTH, 720, rate), 1000, "");
    var platforms = new Feed(platform, updatesUntil);
    var targets = new Feed(target, updatesUntil);
    var shots = new ArrayList<Shot>();
    Aim last = null;
    Easing easing = null;
    for (int i = 0; i <= to * rate; i++) {
      double s = i / (double) rate;
      Fix t = targets.at(s);
      if (!asNow) {
        t = new Fix(t.position(), t.direction(), t.speed(), t.received());
      }
      Pose.Computed c = Pose.at("c", setup, new Platform(platforms.at(s), "Hawk 1", LABEL), t, time(s), Duration.between(T0, time(s)), last, easing);
      last = c.pose().aim();
      easing = asNow ? c.easing() : null;
      shots.add(new Shot(s, c.pose(), t.at(time(s)).position()));
    }
    return shots;
  }

  /** Where a point is in the picture, pixels right of and above its centre. */
  private static double[] pixel(Pose pose, Position p) {
    return pixel(pose, ecef(p));
  }

  private static double[] pixel(Pose pose, double[] ecef) {
    double[] c = ecef(pose.position());
    double[] d = {ecef[0] - c[0], ecef[1] - c[1], ecef[2] - c[2]};
    double[][] to = northEastDown(pose.position());
    double[] ned = {dot(d, to[0]), dot(d, to[1]), dot(d, to[2])};
    double[][] axes = Footprint.axes(pose);
    double ahead = dot(ned, axes[0]);
    return new double[] {FOCAL * dot(ned, axes[1]) / ahead, FOCAL * dot(ned, axes[2]) / ahead};
  }

  private static double[][] northEastDown(Position p) {
    double lat = Math.toRadians(p.latitude());
    double lon = Math.toRadians(p.longitude());
    return new double[][] {
        {-Math.sin(lat) * Math.cos(lon), -Math.sin(lat) * Math.sin(lon), Math.cos(lat)},
        {-Math.sin(lon), Math.cos(lon), 0},
        {-Math.cos(lat) * Math.cos(lon), -Math.cos(lat) * Math.sin(lon), -Math.sin(lat)}};
  }

  private static double[] ecef(Position p) {
    return LookAngles.ecef(p.longitude(), p.latitude(), p.altitude() == null ? 100 : p.altitude());
  }

  private static double dot(double[] a, double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  /**
   * The most that one frame's step differs from the step before it, pixels (criteria 58 to 60): a step
   * is where the point that lay in the picture's centre, as far away as the target, went by the next frame.
   */
  private static double unevenness(List<Shot> shots) {
    double most = 0;
    double[] before = null;
    for (int i = 1; i < shots.size(); i++) {
      double[] step = pixel(shots.get(i).pose(), centre(shots.get(i - 1)));
      if (before != null) {
        most = Math.max(most, Math.hypot(step[0] - before[0], step[1] - before[1]));
      }
      before = step;
    }
    return most;
  }

  /** The point on a frame's centre ray as far from the camera as the target, ECEF. */
  private static double[] centre(Shot shot) {
    double[] c = ecef(shot.pose().position());
    double[] t = ecef(shot.target());
    double range = Math.sqrt((t[0] - c[0]) * (t[0] - c[0]) + (t[1] - c[1]) * (t[1] - c[1]) + (t[2] - c[2]) * (t[2] - c[2]));
    double[] ray = Footprint.axes(shot.pose())[0];
    double[][] ned = northEastDown(shot.pose().position());
    double[] p = c.clone();
    for (int axis = 0; axis < 3; axis++) {
      for (int k = 0; k < 3; k++) {
        p[k] += range * ray[axis] * ned[axis][k];
      }
    }
    return p;
  }

  /**
   * The most the target itself moves in the picture from one frame to the next, pixels: its position is
   * not eased. From 2 s, once its climb rate is known.
   */
  private static double hop(List<Shot> shots) {
    double most = 0;
    for (int i = 1; i < shots.size(); i++) {
      if (shots.get(i).seconds() < 2) {
        continue;
      }
      double[] a = pixel(shots.get(i - 1).pose(), shots.get(i - 1).target());
      double[] b = pixel(shots.get(i).pose(), shots.get(i).target());
      most = Math.max(most, Math.hypot(b[0] - a[0], b[1] - a[1]));
    }
    return most;
  }

  private static Position up(Position p, double metres) {
    return Position.of(p.longitude(), p.latitude(), START.altitude() + metres);
  }

  /** A still platform 500 m from the start on bearing {@code from}, {@code depression} degrees above it. */
  private static DoubleFunction<State> hover(double from, double depression) {
    Position ground = Geodesy.direct(START, from, 500 * Math.cos(Math.toRadians(depression)));
    State s = new State(up(ground, 500 * Math.sin(Math.toRadians(depression))), 0.0, null);
    return t -> s;
  }

  /** Straight on {@code direction} at 5 m/s, climbing {@code slope}. */
  private static DoubleFunction<State> straight(double direction, double slope) {
    return t -> new State(up(Geodesy.direct(START, direction, 5 * t), slope * 5 * t), direction, 5.0);
  }

  /** At 5 m/s on {@code direction}, then right by 90° at {@code turn} seconds, climbing all the way. */
  private static DoubleFunction<State> turning(double direction, double turn, double slope) {
    Position corner = Geodesy.direct(START, direction, 5 * turn);
    return t -> new State(up(t < turn ? Geodesy.direct(START, direction, 5 * t) : Geodesy.direct(corner, direction + 90, 5 * (t - turn)), slope * 5 * t),
        t < turn ? direction : (direction + 90) % 360, 5.0);
  }

  @ParameterizedTest(name = "{0} frames a second")
  @ValueSource(ints = {15, 25})
  @DisplayName("Criterion 58: 5 m/s up 22°, 500 m away, 7° wide, 1280 pixels, updates up to 0.1 s late: no step differs from its neighbours by more than 3 pixels")
  void evenOnASlope(int rate) {
    double most = 0;
    for (double from = 0; from < 360; from += 45) { // from the south at 180: the azimuth crosses north
      for (double depression : new double[] {15, 45, 80}) {
        for (double direction : new double[] {20, 110, 200, 290}) {
          for (double slope : new double[] {SLOPE, -SLOPE}) {
            most = Math.max(most, unevenness(film(hover(from, depression), straight(direction, slope), rate, 12)));
          }
        }
      }
    }
    assertThat(most).isLessThan(3);
  }

  @ParameterizedTest(name = "{0} frames a second")
  @ValueSource(ints = {15, 25})
  @DisplayName("Criterion 59: the same under a platform that flies at 10 m/s with late updates of its own")
  void evenUnderAMovingPlatform(int rate) {
    double most = 0;
    for (double from = 0; from < 360; from += 45) {
      Position start = hover(from, 45).apply(0).at();
      for (double heading : new double[] {0, 120, 240}) {
        for (double climb : new double[] {0, 2}) {
          DoubleFunction<State> flying = t -> new State(
              up(Geodesy.direct(start, heading, 10 * t), start.altitude() - START.altitude() + climb * t), heading, 10.0);
          most = Math.max(most, unevenness(film(flying, straight(20, SLOPE), rate, 12)));
        }
      }
    }
    assertThat(most).isLessThan(3);
  }

  @ParameterizedTest(name = "{0} frames a second")
  @ValueSource(ints = {15, 25})
  @DisplayName("Criterion 60: a 90° turn at 5 m/s: by no more than 10 pixels, wherever between two updates the corner is")
  void evenInATurn(int rate) {
    double most = 0;
    for (double from = 0; from < 360; from += 45) {
      for (double depression : new double[] {15, 45, 80}) {
        for (double turn = 5; turn < 6; turn += 0.1) {
          for (double slope : new double[] {0, SLOPE}) {
            most = Math.max(most, unevenness(film(hover(from, depression), turning(30, turn, slope), rate, 12)));
          }
        }
      }
    }
    assertThat(most).isLessThan(10);
  }

  @Test
  @DisplayName("Before BEJ A the same slope yanked the ground by 30 pixels and more at an update: what these tests measure is what the owner saw")
  void asItWas() {
    double before = unevenness(film(hover(180, 25), straight(0, SLOPE), 15, 12, 12, false));
    assertThat(before).isBetween(30.0, 60.0);
    assertThat(unevenness(film(hover(180, 25), straight(0, SLOPE), 15, 12))).isLessThan(3);
  }

  @Test
  @DisplayName("The target's own position is not eased: on a straight slope a late update moves it by up to 12 pixels, in a sharp turn it hops")
  void theTargetItselfHops() {
    double straight = 0;
    double turn = 0;
    for (double from = 0; from < 360; from += 15) {
      for (double depression : new double[] {15, 25, 35}) {
        straight = Math.max(straight, hop(film(hover(from, depression), straight(30, SLOPE), 15, 12)));
        for (double corner = 5; corner < 6; corner += 0.25) {
          turn = Math.max(turn, hop(film(hover(from, depression), turning(30, corner, SLOPE), 15, 9)));
        }
      }
    }
    assertThat(straight).as("0.1 s late: 0.54 m, 11.3 pixels").isLessThan(12);
    assertThat(turn).as("7 m, and it is seen again within the second").isLessThan(150);
  }

  @Test
  @DisplayName("The easing ends on the target within a second, and the picture carries it: the aim goes to the target's direction")
  void endsOnTheTarget() {
    List<Shot> shots = film(hover(270, 30), turning(30, 5.5, SLOPE), 25, 9);
    Shot moved = shots.stream().filter(s -> s.seconds() > 6 && s.seconds() < 6.2).findFirst().orElseThrow();
    double[] off = pixel(moved.pose(), moved.target());
    assertThat(Math.hypot(off[0], off[1])).as("just after the turn's update the aim still leaves the old way").isGreaterThan(30);
    // the turn's update is the last one, so nothing moves the target after it
    double shown = 6 + LATE[6 % LATE.length];
    assertThat(film(hover(270, 30), turning(30, 5.5, SLOPE), 25, 9, 6, true)).filteredOn(s -> s.seconds() >= shown + 1.04).isNotEmpty().allSatisfy(s -> {
      Position at = s.target();
      LookAngles look = LookAngles.between(s.pose().position().longitude(), s.pose().position().latitude(), s.pose().position().altitude(),
          at.longitude(), at.latitude(), at.altitude());
      assertThat(s.pose().aim().azimuth()).isCloseTo(look.azimuth(), within(0.05));
      assertThat(s.pose().aim().depression()).isCloseTo(look.depression(), within(0.05));
    });
  }

  @Test
  @DisplayName("BEJ A: paused, the picture is still within 1.5 s of the last update, the easing over before that")
  void paused() {
    List<Shot> shots = film(hover(200, 30), turning(30, 5.9, SLOPE), 25, 12, 6, true); // the last update, late, after a turn
    double still = 6 + LATE[6 % LATE.length] + 1.5;
    List<Shot> rest = shots.stream().filter(s -> s.seconds() >= still).toList();
    assertThat(rest).hasSizeGreaterThan(50).allSatisfy(s -> {
      assertThat(s.pose().aim()).isEqualTo(rest.get(0).pose().aim());
      assertThat(s.pose().position()).isEqualTo(rest.get(0).pose().position());
    });
    double[] off = pixel(rest.get(0).pose(), rest.get(0).target());
    assertThat(Math.hypot(off[0], off[1])).as("on the target").isLessThan(0.01);
  }

  @Test
  @DisplayName("BEJ A: a target without an altitude is aimed at the height setting, and its turns are eased too")
  void withoutAnAltitude() {
    DoubleFunction<State> track = turning(30, 5.5, 0);
    DoubleFunction<State> flat = t -> {
      State s = track.apply(t);
      return new State(Position.of(s.at().longitude(), s.at().latitude()), s.direction(), s.speed());
    };
    assertThat(unevenness(film(hover(200, 30), flat, 15, 9))).isLessThan(10);
    assertThat(film(hover(200, 30), flat, 15, 9)).extracting(s -> s.pose().aim())
        .as("the setting is 100 m, the other target's altitude").isEqualTo(film(hover(200, 30), track, 15, 9).stream().map(s -> s.pose().aim()).toList());
  }

  @Test
  @DisplayName("BEJ A: the azimuth crosses north on a turn, latitude ≠ longitude: never the long way round")
  void acrossNorth() {
    // The camera south of the target; the target drives west to east across north, and turns there.
    DoubleFunction<State> west = turning(270, 1, 0);
    Position begin = Geodesy.direct(START, 90, 3);
    DoubleFunction<State> track = t -> {
      State s = west.apply(t);
      return new State(up(Geodesy.direct(begin, 270, 5 * Math.min(t, 1.5)), 0), t < 1.5 ? 270.0 : 90.0, 5.0);
    };
    List<Shot> shots = film(hover(180, 30), track, 25, 4);
    assertThat(shots).anySatisfy(s -> assertThat(s.pose().aim().azimuth()).isLessThan(2)).anySatisfy(s -> assertThat(s.pose().aim().azimuth()).isGreaterThan(358));
    assertThat(shots).allSatisfy(s -> assertThat(Math.min(s.pose().aim().azimuth(), 360 - s.pose().aim().azimuth())).isLessThan(2));
    assertThat(unevenness(shots)).isLessThan(10);
  }

  @Test
  @DisplayName("BEJ A: the platform's own updates and its change of heading do not move the ground under the target, eased or not")
  void platformsUpdates() {
    Position start = up(Geodesy.direct(START, 200, 450), 250);
    DoubleFunction<State> weaving = t -> { // 50 m/s, another heading at each update, climbing 1 in 10
      Position p = start;
      for (int i = 0; i < (int) t; i++) {
        p = Geodesy.direct(p, 90 + (i % 2 == 0 ? 40 : -40), 50);
      }
      return new State(up(p, 250 + 5 * (int) t), 90 + ((int) t % 2 == 0 ? 40.0 : -40.0), 50.0);
    };
    State still = new State(START, 0.0, null);
    List<Shot> shots = film(weaving, t -> still, 25, 6);
    assertThat(shots).allSatisfy(s -> {
      double[] off = pixel(s.pose(), START);
      assertThat(Math.hypot(off[0], off[1])).as("the target stays in the centre at %s s", s.seconds()).isLessThan(0.01);
    });
  }

  // ---------------------------------------------------------------- where there is no easing

  private static Fix still(double east, double seconds) {
    Position p = Geodesy.direct(Position.of(17.30, 62.41), 90, east);
    return new Fix(Position.of(p.longitude(), p.latitude(), 0.0), null, null, time(seconds));
  }

  private static final double HEIGHT = 0;

  private static double metres(Position a, Position b) {
    return Math.hypot(Geodesy.inverse(a, b).distanceMetres(), java.util.Objects.requireNonNull(a.altitude()) - java.util.Objects.requireNonNull(b.altitude()));
  }

  @Test
  @DisplayName("Criterion 61: no easing at a start or after a far move; a nearer move is eased over a second")
  void startAndFarMove() {
    Fix first = still(0, 0);
    Easing start = Easing.next(null, first, HEIGHT, time(0));
    assertThat(start.point(HEIGHT, time(0))).as("at the target at once").isEqualTo(first.position());

    Fix near = still(19.9, 1);
    Easing small = Easing.next(start, near, HEIGHT, time(1));
    assertThat(metres(small.point(HEIGHT, time(1)), first.position())).as("the frame of the update still looks where it did").isLessThan(1e-6);
    assertThat(Easing.next(small, near, HEIGHT, time(1.5))).as("no new update").isSameAs(small);
    assertThat(metres(small.point(HEIGHT, time(1.5)), near.position())).as("half way after half a second").isCloseTo(9.95, within(0.01));
    assertThat(small.point(HEIGHT, time(2))).as("there after a second").isEqualTo(near.position());

    Fix far = still(20.1, 1);
    assertThat(Easing.next(start, far, HEIGHT, time(1)).point(HEIGHT, time(1))).as("20 m and more without a speed: at once").isEqualTo(far.position());
    Position p = first.position();
    Fix lifted = new Fix(Position.of(p.longitude(), p.latitude(), 10.1), null, null, time(1));
    assertThat(Easing.next(start, lifted, HEIGHT, time(1)).point(HEIGHT, time(1))).as("10 m and more in height").isEqualTo(lifted.position());
  }

  @Test
  @DisplayName("A second update while one is eased goes on from where the point is; one within 0.05 m of the extrapolation lets it go on as it was")
  void anotherUpdateMeanwhile() {
    Fix first = still(0, 0);
    Fix second = still(15, 1);
    Easing one = Easing.next(Easing.next(null, first, HEIGHT, time(0)), second, HEIGHT, time(1));
    Fix third = still(-4, 1.6);
    Easing two = Easing.next(one, third, HEIGHT, time(1.6));
    assertThat(metres(two.point(HEIGHT, time(1.6)), one.point(HEIGHT, time(1.6)))).isLessThan(0.001);
    assertThat(metres(two.point(HEIGHT, time(1.601)), one.point(HEIGHT, time(1.601)))).as("at the speed it has").isLessThan(0.001);
    assertThat(two.point(HEIGHT, time(2.6))).isEqualTo(third.position());

    Fix same = still(15.04, 1.6);
    Easing on = Easing.next(one, same, HEIGHT, time(1.6));
    assertThat(on.since()).as("not started again").isEqualTo(time(1));
    assertThat(on.point(HEIGHT, time(2))).isEqualTo(same.position());
    Fix off = new Fix(second.position(), 90.0, 5.0, time(1.6));
    assertThat(Easing.next(one, off, HEIGHT, time(1.6)).since()).as("in place but no longer still: its new speed is eased").isEqualTo(time(1.6));
  }

  @Test
  @DisplayName("The height's return at the end of a climb on the spot is eased as an update is, and the picture is still 2.5 s after the last move")
  void aClimbOnTheSpotEnds() {
    Position p = still(0, 0).position();
    Fix up = new Fix(Position.of(p.longitude(), p.latitude(), 8.0), null, null, time(1)).after(new Fix(p, null, null, time(0)));
    Easing e = Easing.next(Easing.next(null, up, HEIGHT, time(1)), up, HEIGHT, time(2.48));
    assertThat(e.point(HEIGHT, time(2.48)).altitude()).isCloseTo(8 + 8 * 1.48, within(1e-6));
    Easing back = Easing.next(e, up, HEIGHT, time(2.52));
    assertThat(back.point(HEIGHT, time(2.52)).altitude()).as("from where it came to, though 12 m off").isCloseTo(20, within(1e-6));
    assertThat(Easing.next(back, up, HEIGHT, time(2.56))).as("once").isSameAs(back);
    assertThat(back.point(HEIGHT, time(3.02)).altitude()).as("half way back").isCloseTo(14, within(0.01));
    assertThat(back.point(HEIGHT, time(3.52)).altitude()).isEqualTo(8);
  }
}
