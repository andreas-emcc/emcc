package dev.emcc.plugins.uavsimulation.pose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.geo.GeodesicLeg;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The platform between its updates (brief function 5, U4). */
class FixTest {

  private static final Instant T0 = Instant.parse("2026-11-16T12:00:00Z");
  private static final Position AT = Position.of(17.3, 62.4, 500.0);

  private static Instant after(long millis) {
    return T0.plusMillis(millis);
  }

  @Test
  @DisplayName("Criterion 11: at 50 m/s east, 25 m after 0.5 s, 75 m after 1.5 s, still 75 m after 3 s (held)")
  void extrapolatesThenHolds() {
    Fix fix = new Fix(AT, 90.0, 50.0, T0);
    assertMoved(fix.at(after(500)), 25, false);
    assertMoved(fix.at(after(1500)), 75, false);
    assertMoved(fix.at(after(3000)), 75, true);
    assertMoved(fix.at(after(1501)), 75, true);
  }

  private static void assertMoved(Fix.Extrapolated e, double metres, boolean held) {
    GeodesicLeg leg = Geodesy.inverse(AT, e.position());
    assertThat(leg.distanceMetres()).isCloseTo(metres, within(0.1));
    assertThat(leg.initialAzimuth()).isCloseTo(90, within(0.01));
    assertThat(e.position().altitude()).as("the height is held: only one update").isEqualTo(500.0);
    assertThat(e.held()).isEqualTo(held);
  }

  @Test
  @DisplayName("Criterion 11: a new update replaces the extrapolation at once")
  void newUpdateReplacesAtOnce() {
    Fix first = new Fix(AT, 90.0, 50.0, T0);
    Position reported = Position.of(17.301, 62.4001, 520.0);
    Fix next = new Fix(reported, 95.0, 50.0, after(1000));
    assertThat(first.at(after(1000)).position()).isNotEqualTo(reported);
    assertThat(next.at(after(1000)).position()).isEqualTo(reported);
    assertThat(next.at(after(1000)).held()).isFalse();
  }

  @Test
  @DisplayName("Criterion 11: speed 0 or absent: no movement, and nothing counted as held")
  void stillPlatforms() {
    for (Fix fix : new Fix[] {new Fix(AT, 90.0, 0.0, T0), new Fix(AT, 90.0, null, T0), new Fix(AT, null, null, T0)}) {
      assertThat(fix.at(after(800))).isEqualTo(new Fix.Extrapolated(AT, false));
      assertThat(fix.at(after(5000))).isEqualTo(new Fix.Extrapolated(AT, false));
    }
  }

  @Test
  @DisplayName("Without a direction the heading is 0, and a moving platform goes north")
  void noDirectionIsNorth() {
    Fix fix = new Fix(AT, null, 10.0, T0);
    assertThat(fix.heading()).isZero();
    Position p = fix.at(after(1000)).position();
    assertThat(Geodesy.inverse(AT, p).initialAzimuth()).isCloseTo(0, within(0.01));
    assertThat(p.latitude()).isGreaterThan(AT.latitude());
  }

  @Test
  @DisplayName("A frame time before the update gives the update's position")
  void timeBeforeTheUpdate() {
    assertThat(new Fix(AT, 90.0, 50.0, T0).at(T0.minusMillis(40))).isEqualTo(new Fix.Extrapolated(AT, false));
  }

  @Test
  @DisplayName("Across the antimeridian the longitude wraps (no split, ADR-0019)")
  void acrossTheAntimeridian() {
    Fix fix = new Fix(Position.of(179.9999, -16.5, 300.0), 90.0, 50.0, T0);
    Position p = fix.at(after(1500)).position();
    assertThat(p.longitude()).isLessThan(-179.99);
    assertThat(Geodesy.inverse(fix.position(), p).distanceMetres()).isCloseTo(75, within(0.1));
  }

  /** An update {@code seconds} after T0, {@code metres} east of AT at {@code altitude}, at {@code speed} east. */
  private static Fix east(double seconds, double metres, double altitude, @Nullable Double speed) {
    Position p = metres == 0 ? AT : Geodesy.direct(AT, 90, metres);
    return new Fix(Position.of(p.longitude(), p.latitude(), altitude), 90.0, speed, after(Math.round(seconds * 1000)));
  }

  private static Fix east(double seconds, double metres, double altitude) {
    return east(seconds, metres, altitude, 5.0);
  }

  private static double altitude(Fix fix, long millis) {
    return java.util.Objects.requireNonNull(fix.at(fix.received().plusMillis(millis)).position().altitude());
  }

  @Test
  @DisplayName("Criterion 57: after two updates the height goes on at their climb rate, for at most 1.5 s, and starts from each new update's")
  void theHeightGoesOnAtTheClimbRate() {
    Fix second = east(1, 5, 502).after(east(0, 0, 500));
    assertThat(altitude(second, 0)).isEqualTo(502);
    assertThat(altitude(second, 500)).isCloseTo(503, within(1e-9));
    assertThat(altitude(second, 1500)).isCloseTo(505, within(1e-9));
    assertThat(altitude(second, 3000)).as("held after 1.5 s").isCloseTo(505, within(1e-9));
    Fix third = east(2, 10, 504).after(second);
    assertThat(altitude(third, 0)).isEqualTo(504);
    assertThat(altitude(third, 1000)).isCloseTo(506, within(1e-9));
    assertThat(altitude(east(1, 5, 498).after(east(0, 0, 500)), 1000)).as("downhill").isCloseTo(496, within(1e-9));
  }

  @Test
  @DisplayName("Criterion 57: the height is held after the first update, one 1.5 s and more after the one before, one without an altitude and at a stop")
  void theHeightIsHeld() {
    Fix first = east(0, 0, 500);
    assertThat(altitude(first, 1000)).isEqualTo(500);
    assertThat(altitude(east(2, 10, 504).after(first), 1000)).as("2 s after the one before").isEqualTo(504);
    Fix without = new Fix(Position.of(AT.longitude(), AT.latitude()), 90.0, 5.0, T0);
    assertThat(altitude(east(1, 5, 502).after(without), 1000)).isEqualTo(502);
    Position p = east(1, 5, 502).position();
    assertThat(new Fix(Position.of(p.longitude(), p.latitude()), 90.0, 5.0, after(1000)).after(first).at(after(1500)).position().altitude()).isNull();
    assertThat(altitude(east(1, 5, 502, 0.0).after(east(0, 0, 500, 10.0)), 1000)).as("just stopped").isEqualTo(502);
    assertThat(altitude(east(1, 5, 502, null).after(east(0, 0, 500, 10.0)), 1000)).as("just stopped, without a speed").isEqualTo(502);
  }

  @Test
  @DisplayName("Criterion 57: two updates less than 0.5 s apart keep the climb rate from before")
  void aLateUpdateAndTheNext() {
    Fix second = east(1, 5, 502).after(east(0, 0, 500));
    Fix late = east(1.9, 10, 504).after(second);
    Fix next = east(2, 15, 506).after(late);
    assertThat(next.climb()).as("not 20 m a second").isEqualTo(late.climb()).isCloseTo(2 / 0.9, within(1e-9));
  }

  @Test
  @DisplayName("Criterion 57: without a speed it keeps its place and its height goes on; from 1.5 s after its last move it is at the stored altitude, and the same values are no move")
  void climbingOnTheSpot() {
    Fix second = east(1, 0, 502, null).after(east(0, 0, 500, null));
    assertThat(second.at(after(1500)).position()).isEqualTo(Position.of(AT.longitude(), AT.latitude(), 503.0));
    assertThat(altitude(second, 1499)).isCloseTo(505, within(0.01));
    assertThat(altitude(second, 1500)).isEqualTo(502);
    assertThat(second.at(after(5000)).held()).as("nothing to extrapolate").isFalse();
    assertThat(east(2, 0, 502, null).after(second)).isSameAs(second);
    assertThat(altitude(east(3, 0, 504, null).after(second), 1000)).as("2 s later: held").isEqualTo(504);
    Fix moving = east(1, 5, 502).after(east(0, 0, 500));
    assertThat(east(2, 5, 502).after(moving)).isSameAs(moving);
    assertThat(altitude(moving, 5000)).as("over ground the height it came to is held").isCloseTo(505, within(1e-9));
    assertThat(east(1.1, 5, 502, 0.0).after(moving).climb()).as("just stopped, however soon after").isZero();
  }

  @Test
  @DisplayName("Criterion 57: an update beyond a limit for far gives no climb rate; a turn is never far")
  void movedFar() {
    Fix first = east(0, 0, 500);
    assertThat(altitude(east(1, 5, 1500).after(first), 1000)).isEqualTo(1500);
    assertThat(east(1, 5, 509.9).movedFar(first)).isFalse();
    assertThat(east(1, 5, 510.1).movedFar(first)).as("10 m in height").isTrue();
    assertThat(east(1, 24.9, 500).movedFar(first)).as("5 m on, and 19.9 m more").isFalse();
    assertThat(east(1, 25.1, 500).movedFar(first)).as("20 m along the ground").isTrue();
    assertThat(east(1, 249, 500, 50.0).movedFar(east(0, 0, 500, 50.0))).as("4 s at 50 m/s, from 50 m on").isFalse();
    assertThat(east(1, 251, 500, 50.0).movedFar(east(0, 0, 500, 50.0))).isTrue();
    assertThat(east(1, 50, 537, 50.0).movedFar(east(0, 0, 500, 50.0))).as("37.5 m in height at 50 m/s").isFalse();
    assertThat(east(1, 50, 538, 50.0).movedFar(east(0, 0, 500, 50.0))).isTrue();
    assertThat(east(1.5, -75, 500, 50.0).movedFar(east(0, 0, 500, 50.0))).as("turned right round, 1.5 s later").isFalse();
    Fix climbing = east(1, 50, 537, 50.0).after(east(0, 0, 500, 50.0));
    assertThat(east(2, 100, 574, 50.0).movedFar(climbing)).as("from where the climb had it").isFalse();
  }

  @Test
  @DisplayName("Criterion 57: a climb stops at the heights a pose may carry, so no pose is refused between updates; a height beyond them is not changed")
  void aClimbStopsAtThePosesLimits() {
    assertThat(altitude(east(1, 5, 19_999).after(east(0, 0, 19_997)), 1000)).isEqualTo(20_000);
    assertThat(altitude(east(1, 5, -999).after(east(0, 0, -997)), 1000)).isEqualTo(-1_000);
    assertThat(altitude(east(1, 5, 20_010).after(east(0, 0, 20_008)), 1000)).isEqualTo(20_010);
  }
}
