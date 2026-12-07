package dev.emcc.plugins.uavsimulation.pose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.geo.GeodesicLeg;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The field of view on flat ground at 0 m HAE (brief function 18, criterion 31; ADR-0066 point 4). */
class FootprintTest {

  private static final Position AT = Position.of(17.30, 62.40, 1000);
  private static final Position NADIR = Position.of(17.30, 62.40);

  private static Pose pose(double heading, double azimuth, double depression, double cameraRoll) {
    return new Pose("c1", Instant.parse("2026-11-24T10:00:00Z"), AT, heading, 0, 0, new Aim(azimuth, depression), cameraRoll, 30, 17,
        Frame.DEFAULT, null, "", SecurityLabel.of("NATO", "UNCLASSIFIED"));
  }

  /** The point's offset from the camera's ground point: {east, north}, metres. */
  private static double[] offset(Footprint.Ground g) {
    GeodesicLeg leg = Geodesy.inverse(NADIR, Position.of(g.longitude(), g.latitude()));
    double az = Math.toRadians(leg.initialAzimuth());
    return new double[] {leg.distanceMetres() * Math.sin(az), leg.distanceMetres() * Math.cos(az)};
  }

  private static void assertAt(Footprint.Ground g, double east, double north, double tolerance) {
    double[] o = offset(g);
    assertThat(o[0]).as("east").isCloseTo(east, within(tolerance));
    assertThat(o[1]).as("north").isCloseTo(north, within(tolerance));
    assertThat(g.cut()).isFalse();
  }

  @Test
  @DisplayName("Criterion 31: straight down from 1 000 m, 30° by 17°: the corners about ±268 m east and ±149 m north, longitude first")
  void straightDown() {
    Footprint f = Footprint.of(pose(0, 0, 90, 0));
    double east = 1000 * Math.tan(Math.toRadians(15)); // 267.9 m
    double north = 1000 * Math.tan(Math.toRadians(8.5)); // 149.5 m
    assertAt(f.corners().get(0), -east, north, 1); // top left
    assertAt(f.corners().get(1), east, north, 1);
    assertAt(f.corners().get(2), east, -north, 1);
    assertAt(f.corners().get(3), -east, -north, 1);
    assertAt(f.centre(), 0, 0, 0.01);
    // ADR-0007: longitude before latitude, with latitude ≠ longitude
    assertThat(f.corners().get(0).longitude()).isCloseTo(17.30, within(0.01));
    assertThat(f.corners().get(0).latitude()).isCloseTo(62.40, within(0.01));
    assertThat(f.camera()).isEqualTo(NADIR);
  }

  @Test
  @DisplayName("Criterion 31: depression 30°: the centre about 1 732 m north (±2 m)")
  void depression30() {
    Footprint f = Footprint.of(pose(0, 0, 30, 0));
    assertAt(f.centre(), 0, 1000 / Math.tan(Math.toRadians(30)), 2);
    // the near edge is nearer than the far edge
    assertThat(offset(f.corners().get(3))[1]).isLessThan(offset(f.corners().get(0))[1]);
  }

  @Test
  @DisplayName("Function 18: the heading and the camera's azimuth turn the footprint, as fmv aims its rays")
  void turned() {
    // Straight down with heading 90°: the picture's up is east, its right south.
    Footprint f = Footprint.of(pose(90, 0, 90, 0));
    double right = 1000 * Math.tan(Math.toRadians(15));
    double up = 1000 * Math.tan(Math.toRadians(8.5));
    assertAt(f.corners().get(0), up, right, 1); // top left: up (east) and left (north)
    // Heading 45° and azimuth 90° look towards 135°, 30° down (fmv's Camera): the centre south-east.
    Footprint g = Footprint.of(pose(45, 90, 30, 0));
    double d = 1000 / Math.tan(Math.toRadians(30));
    assertAt(g.centre(), d * Math.sin(Math.toRadians(135)), d * Math.cos(Math.toRadians(135)), 2);
  }

  @Test
  @DisplayName("Function 18: the camera's roll turns the footprint round the line of sight")
  void rolled() {
    // Straight down, rolled 90°: the picture's right is down the old up (north to south), so top left is north-east.
    Footprint f = Footprint.of(pose(0, 0, 90, 90));
    double h = 1000 * Math.tan(Math.toRadians(15));
    double v = 1000 * Math.tan(Math.toRadians(8.5));
    double[] o = offset(f.corners().get(0));
    assertThat(Math.abs(o[0])).isCloseTo(v, within(1.0));
    assertThat(Math.abs(o[1])).isCloseTo(h, within(1.0));
  }

  @Test
  @DisplayName("Criterion 30: depression 0: the far corners and the centre are cut at 20 km along their direction; the near corners meet the ground")
  void cutAtTheHorizon() {
    Footprint f = Footprint.of(pose(0, 0, 0, 0));
    for (Footprint.Ground g : new Footprint.Ground[] {f.corners().get(0), f.corners().get(1), f.centre()}) {
      assertThat(g.cut()).isTrue();
      assertThat(Geodesy.inverse(NADIR, Position.of(g.longitude(), g.latitude())).distanceMetres()).isCloseTo(Footprint.CUT_METRES, within(0.01));
    }
    assertThat(offset(f.centre())[0]).as("the centre straight north").isCloseTo(0, within(0.01));
    // The near corners at 8.5° down: about 6.7 km out on a flat Earth. The ellipsoid falls away about
    // 3.6 m there, which at this grazing angle puts the point about 24 m further (3.6 / tan 8.5°).
    assertThat(f.corners().get(2).cut()).isFalse();
    assertThat(f.corners().get(3).cut()).isFalse();
    double flat = 1000 / Math.tan(Math.toRadians(8.5));
    double drop = flat * flat / (2 * 6_380_000);
    assertThat(offset(f.corners().get(3))[1]).isCloseTo((1000 + drop) / Math.tan(Math.toRadians(8.5)), within(3.0));
  }

  @Test
  @DisplayName("Function 18: a ray that meets the ground beyond 20 km is cut at 20 km")
  void cutBeyond20Km() {
    Footprint f = Footprint.of(pose(0, 0, 2, 0)); // the centre meets the ground about 28 km out
    assertThat(f.centre().cut()).isTrue();
    assertThat(offset(f.centre())[1]).isCloseTo(Footprint.CUT_METRES, within(0.01));
    assertThat(f.corners().get(2).cut()).as("10.5° down: about 5.4 km").isFalse();
  }

  @Test
  @DisplayName("Function 18: a camera at 0 m HAE sees no ground, so its rays are cut")
  void onTheGround() {
    Pose p = new Pose("c1", Instant.parse("2026-11-24T10:00:00Z"), Position.of(17.30, 62.40, 0), 0, 0, 0, new Aim(0, 45), 0, 30, 17,
        Frame.DEFAULT, null, "", SecurityLabel.of("NATO", "UNCLASSIFIED"));
    Footprint f = Footprint.of(p);
    assertThat(f.centre().cut()).isTrue();
    assertThat(f.corners()).allMatch(Footprint.Ground::cut);
  }

  @Test
  @DisplayName("The ECEF round trip: geodetic gives back the point's longitude, latitude and height")
  void geodeticRoundTrip() {
    double[] p = LookAngles.ecef(17.30, 62.40, 123.4);
    double[] g = Footprint.geodetic(p[0], p[1], p[2]);
    assertThat(g[0]).isCloseTo(17.30, within(1e-9));
    assertThat(g[1]).isCloseTo(62.40, within(1e-9));
    assertThat(g[2]).isCloseTo(123.4, within(1e-6));
  }
}
