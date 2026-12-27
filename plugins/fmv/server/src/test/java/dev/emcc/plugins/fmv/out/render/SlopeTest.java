package dev.emcc.plugins.fmv.out.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.geo.LocalFrame;
import dev.emcc.plugins.fmv.out.geo.Wgs84;
import dev.emcc.plugins.fmv.out.terrain.GroundGrid;
import dev.emcc.plugins.fmv.out.terrain.Grounds;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.testkit.FakeModelLibrary;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The models on the slope (brief section 14 function 53; criterion 85), on synthetic grids as
 * {@code terrain.heights} answers them (F2; F1 had DTED-like cells): a plane rising 20° to the north,
 * a ridge, a data edge and a void, on the coarse grid's tiles (80 m posts) over 17° to 18° E and 62°
 * to 63° N. Every point has latitude
 * ≠ longitude. The picture is checked against the renderer's own ground search ({@link
 * Renderer#groundAt}), and the plane against the test's own least squares.
 */
class SlopeTest {

  private static final int W = 1280;
  private static final int H = 720;
  /** The coarse grid's post nearest 17.3° E, so the ridge's crest is a post. */
  private static final double LON = Grounds.lonPost(GroundGrid.COARSE, 17.3);
  private static final double STEP = GroundGrid.COARSE.step();
  private static final double LAT = 62.4;
  private static final double SLOPE = Math.tan(Math.toRadians(20));
  /** Metres per degree of latitude at the test point. */
  private static final double NORTH = Math.toRadians(Wgs84.meridianRadius(LAT));
  /** Metres per degree of longitude at the test point. */
  private static final double EAST = Math.toRadians(Wgs84.primeVerticalRadius(LAT) * Math.cos(Math.toRadians(LAT)));
  private static final Renderer.Options PLAIN = new Renderer.Options(false, false);

  /** 3 000 m HAE at the test point, rising 20° to the north (0 m and below held at 0 m). */
  private static Terrain risingNorth() {
    return Grounds.covering(GroundGrid.COARSE, 17, 62, 18, 63, SlopeTest::risingNorthAt);
  }

  private static double risingNorthAt(double lon, double lat) {
    return clamp(3000 + SLOPE * (lat - LAT) * NORTH);
  }

  /** A ridge along the meridian through the test point, 2 000 m at its crest, falling 20° to each side; one post on the crest. */
  private static Terrain ridge() {
    return Grounds.covering(GroundGrid.COARSE, 17, 62, 18, 63, (lon, lat) -> clamp(2000 - SLOPE * Math.abs(lon - LON) * EAST));
  }

  private static double clamp(double h) {
    return Math.max(0, Math.min(32000, h));
  }

  private static double[] fit(Terrain t, double lon, double lat, double heading, double length, double width) {
    double[] abc = new double[3];
    double sh = Math.sin(Math.toRadians(heading));
    double ch = Math.cos(Math.toRadians(heading));
    boolean fitted = Slope.fit(t, lon, lat, sh, ch, -width / 2, width / 2, -length / 2, length / 2, abc);
    return fitted ? abc : new double[0];
  }

  /** The pitch (forward axis' slope) and roll (right axis' slope, positive right side up) of the turned axes, degrees. */
  private static double[] attitude(double b, double c) {
    double[] a = new double[9];
    Slope.axes(b, c, a);
    return new double[] {Math.toDegrees(Math.asin(a[5])), Math.toDegrees(Math.asin(a[2]))};
  }

  @Test
  void criterion85OnAPlaneRising20DegreesNorthAModelHeadingNorthIsPitched20NoseUp() throws Exception {
    Terrain t = risingNorth();
    double[] p = fit(t, LON, LAT, 0, 9.5, 5.4);
    assertThat(p).hasSize(3);
    assertThat(p[0]).as("the centre on the plane").isCloseTo(3000, within(0.6));
    double[] pr = attitude(p[1], p[2]);
    assertThat(pr[0]).as("pitch, nose up").isCloseTo(20, within(0.1));
    assertThat(pr[1]).as("roll").isCloseTo(0, within(0.1));
  }

  @Test
  void criterion85HeadingEastItIsRolled20WithItsLeftSideUp() throws Exception {
    double[] p = fit(risingNorth(), LON, LAT, 90, 9.5, 5.4);
    double[] pr = attitude(p[1], p[2]);
    assertThat(pr[0]).as("pitch").isCloseTo(0, within(0.1));
    assertThat(pr[1]).as("roll: the right side (south) down, the left up").isCloseTo(-20, within(0.1));
  }

  @Test
  void criterion85HeadingNorthEastItHasBothAndItsBaseLiesOnThePlane() throws Exception {
    double[] p = fit(risingNorth(), LON, LAT, 45, 9.5, 5.4);
    double[] pr = attitude(p[1], p[2]);
    double along = Math.toDegrees(Math.atan(SLOPE * Math.cos(Math.toRadians(45))));
    assertThat(pr[0]).as("pitch, the slope along the heading").isCloseTo(along, within(0.1));
    assertThat(pr[1]).as("roll, the left side up").isLessThan(-5);
    // the base on the plane: right and forward both lie in it, up is its normal
    double[] a = new double[9];
    Slope.axes(p[1], p[2], a);
    assertThat(a[2]).as("right lies in z = b · x + c · y").isCloseTo(p[1] * a[0] + p[2] * a[1], within(1e-12));
    assertThat(a[5]).as("so does forward").isCloseTo(p[1] * a[3] + p[2] * a[4], within(1e-12));
    for (int i = 0; i < 3; i++) {
      assertThat(Math.sqrt(a[i * 3] * a[i * 3] + a[i * 3 + 1] * a[i * 3 + 1] + a[i * 3 + 2] * a[i * 3 + 2])).isCloseTo(1, within(1e-12));
      for (int j = i + 1; j < 3; j++) {
        assertThat(a[i * 3] * a[j * 3] + a[i * 3 + 1] * a[j * 3 + 1] + a[i * 3 + 2] * a[j * 3 + 2]).isCloseTo(0, within(1e-12));
      }
    }
  }

  @Test
  void criterion85OnARidgeATrackAstrideItTakesTheFittedPlane() throws Exception {
    Terrain t = ridge();
    for (double heading : new double[] {0, 30, 90}) {
      double length = 9.5;
      double width = 5.4;
      double[] p = fit(t, LON, LAT, heading, length, width);
      double[] expected = leastSquares(t, LON, LAT, heading, length, width);
      assertThat(p[0]).as("heading %s: a", heading).isCloseTo(expected[0], within(1e-6));
      assertThat(p[1]).as("heading %s: b", heading).isCloseTo(expected[1], within(1e-9));
      assertThat(p[2]).as("heading %s: c", heading).isCloseTo(expected[2], within(1e-9));
      assertThat(p[0]).as("heading %s: below the crest", heading).isLessThan(t.height(LON, LAT) - 0.1);
    }
    double[] along = fit(t, LON, LAT, 0, 9.5, 5.4);
    assertThat(along[1]).as("astride along the crest: level across").isCloseTo(0, within(1e-9));
    assertThat(along[2]).as("and along").isCloseTo(0, within(1e-9));
    assertThat(along[0]).as("at the nine heights' mean, 2/3 of the fall over half its width below the crest").isCloseTo(2000 - SLOPE * 2.7 * 2 / 3, within(0.05));
  }

  /** The plane through the nine points by the normal equations, in the model's frame, as the brief defines it. */
  private static double[] leastSquares(Terrain t, double lon, double lat, double heading, double length, double width) {
    double sh = Math.sin(Math.toRadians(heading));
    double ch = Math.cos(Math.toRadians(heading));
    double[][] m = new double[3][4];
    for (int i = -1; i <= 1; i++) {
      for (int j = -1; j <= 1; j++) {
        double x = i * width / 2;
        double y = j * length / 2;
        double e = x * ch + y * sh;
        double n = -x * sh + y * ch;
        double z = t.height(lon + e / EAST, lat + n / NORTH);
        double[] r = {1, x, y};
        for (int u = 0; u < 3; u++) {
          for (int v = 0; v < 3; v++) {
            m[u][v] += r[u] * r[v];
          }
          m[u][3] += r[u] * z;
        }
      }
    }
    for (int c = 0; c < 3; c++) { // Gauss–Jordan; the matrix is diagonal on this grid but the test does not count on it
      double d = m[c][c];
      for (int k = 0; k < 4; k++) {
        m[c][k] /= d;
      }
      for (int r = 0; r < 3; r++) {
        if (r != c) {
          double f = m[r][c];
          for (int k = 0; k < 4; k++) {
            m[r][k] -= f * m[c][k];
          }
        }
      }
    }
    return new double[] {m[0][3], m[1][3], m[2][3]};
  }

  @Test
  void criterion85AtADataEdgeOrAVoidTheModelStandsLevelAtItsCentresHeight() throws Exception {
    Terrain t = risingNorth();
    double edge = Grounds.eastEdge(GroundGrid.COARSE, 18) - 0.00001; // the next tile east is not held: the eastern points have no height
    assertThat(fit(t, edge, LAT, 0, 9.5, 5.4)).isEmpty();
    assertThat(fit(t, edge - 0.001, LAT, 0, 9.5, 5.4)).hasSize(3);

    double voidLon = LON + STEP; // a post without data, east of the test point's post
    double voidLat = Grounds.latPost(GroundGrid.COARSE, LAT);
    Terrain voided = Grounds.covering(GroundGrid.COARSE, 17, 62, 18, 63,
        (lon, lat) -> Math.abs(lon - voidLon) < STEP / 4 && Math.abs(lat - voidLat) < STEP / 4 ? Double.NaN : risingNorthAt(lon, lat));
    double nearVoid = voidLon - 0.00005; // its points' cells touch the void
    assertThat(fit(voided, nearVoid, LAT, 0, 9.5, 5.4)).isEmpty();

    // drawn as a level model at its centre's height on flat ground of that height, byte for byte
    Pose pose = oblique(edge - 0.02, LAT - 0.01, 3880, 43); // the track about 1.5 km off, 30° down
    Map<String, ModelRaster.Kept> meshes = ModelLookTest.library(BOX);
    double centre = t.height(edge, LAT);
    assertThat(centre).isNotNaN();
    byte[] atEdge = black();
    byte[] level = black();
    ModelPlace place = new ModelPlace("t", "box", edge, LAT, Double.NaN, 0, 0, 1);
    new ModelRaster(W, H).draw(pose, new ModelRaster.Scene(List.of(place), meshes, t, 0), PLAIN, atEdge);
    new ModelRaster(W, H).draw(pose, new ModelRaster.Scene(List.of(place), meshes, new Terrain(), centre), PLAIN, level);
    assertThat(count(level)).isGreaterThan(100);
    assertThat(atEdge).isEqualTo(level);
  }

  @Test
  void criterion85AnAirTrackIsUnchangedByteForByte() throws Exception {
    Pose pose = oblique(LON, LAT - 0.03, 4000, 10);
    Renderer.FrameCentre c = Renderer.centre(pose, risingNorth(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    Map<String, ModelRaster.Kept> meshes = ModelLookTest.library(BOX);
    ModelPlace air = new ModelPlace("t", "box", c.lon(), c.lat(), c.height() + 30, 25, 0, 1);
    byte[] onSlope = grey();
    byte[] flat = grey();
    new ModelRaster(W, H).draw(pose, new ModelRaster.Scene(List.of(air), meshes, risingNorth(), 0), PLAIN, onSlope);
    new ModelRaster(W, H).draw(pose, new ModelRaster.Scene(List.of(air), meshes, new Terrain(), 0), PLAIN, flat);
    assertThat(count(flat)).isGreaterThan(100);
    assertThat(onSlope).isEqualTo(flat);
  }

  /** A slab 24 m long and 12 m wide, 5 cm high: its footprint on the ground is all of it. */
  private static final Model3d SLAB = new Model3d("slab", FakeModelLibrary.box(24, 12, 0.05, 1, 1, 1), FakeModelLibrary.box(24, 12, 0.05, 1, 1, 1));
  private static final Model3d BOX = new Model3d("box", FakeModelLibrary.box(9.5, 5.4, 2.5, 1, 1, 1), FakeModelLibrary.box(9.5, 5.4, 2.5, 1, 1, 1));
  /** A post 1 m square and 12 m high, for its shadow. */
  private static final Model3d POST = new Model3d("post", FakeModelLibrary.box(1, 1, 12, 1, 1, 1), FakeModelLibrary.box(1, 1, 12, 1, 1, 1));

  private static Pose oblique(double lon, double lat, double height, double heading) {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-12-12T10:00:00Z"), new Pose.Platform(lon, lat, height, heading, 0, 0, null),
        new Pose.Pointing(0, 30, 0), 10, 5.625, W, H, 25, null);
  }

  private static byte[] black() {
    byte[] out = new byte[W * H * 3 / 2];
    Arrays.fill(out, 0, W * H, (byte) 16);
    Arrays.fill(out, W * H, out.length, (byte) 128);
    return out;
  }

  private static byte[] grey() {
    byte[] out = new byte[W * H * 3 / 2];
    Arrays.fill(out, 0, W * H, (byte) 120);
    Arrays.fill(out, W * H, out.length, (byte) 128);
    return out;
  }

  private static int count(byte[] out) {
    int n = 0;
    for (int i = 0; i < W * H; i++) {
      if ((out[i] & 0xFF) != 16 && (out[i] & 0xFF) != 120) {
        n++;
      }
    }
    return n;
  }

  /** The plane's normal, and a heading's forward and right along it, in east, north and up: the test's own, from the 20° rise to the north. */
  private static double[][] planeAxes(double heading) {
    double[] n = {0, -Math.sin(Math.toRadians(20)), Math.cos(Math.toRadians(20))};
    double sh = Math.sin(Math.toRadians(heading));
    double ch = Math.cos(Math.toRadians(heading));
    double[] f = {sh, ch, SLOPE * ch};
    double fl = Math.sqrt(f[0] * f[0] + f[1] * f[1] + f[2] * f[2]);
    for (int k = 0; k < 3; k++) {
      f[k] /= fl;
    }
    double[] r = {f[1] * n[2] - f[2] * n[1], f[2] * n[0] - f[0] * n[2], f[0] * n[1] - f[1] * n[0]};
    return new double[][] {r, f, n};
  }

  /** The ground point at a pixel's centre, in the local east, north and up at {@code at}; null off the ground. */
  private static double[] groundAt(Pose pose, Terrain t, LocalFrame at, double px, double py) {
    Renderer.FrameCentre g = Renderer.groundAt(pose, t, GroundFallback.SEA_LEVEL, 2 * px / W - 1, 1 - 2 * py / H);
    if (g == null) {
      return null;
    }
    double[] d = new double[3];
    at.toEnu(g.lon(), g.lat(), g.height(), d);
    return d;
  }

  private static double dot(double[] a, double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }

  /**
   * Criterion 85's 2 px: a slab on the 20° plane, at headings 0, 90 and 45, seen from 4 000 m HAE
   * 30° down. Every pixel it covers wholly shows the ground within 2 px of its footprint on the plane,
   * and each of its four corners has such a pixel within 2 px: so its lowest corners lie on the drawn
   * ground. A level slab (as before function 53) misses by metres.
   */
  @Test
  void criterion85AtFullSizeTheModelsLowestCornersLieWithin2PixelsOfTheDrawnGround() throws Exception {
    Terrain t = risingNorth();
    Map<String, ModelRaster.Kept> meshes = ModelLookTest.library(SLAB);
    for (double heading : new double[] {0, 90, 45}) {
      Pose pose = oblique(LON + 0.01, LAT - 0.025, 4000, 340);
      Renderer.FrameCentre c = Renderer.centre(pose, t, GroundFallback.SEA_LEVEL);
      assertThat(c).isNotNull();
      double[] abc = fit(t, c.lon(), c.lat(), heading, 24, 12);
      LocalFrame at = new LocalFrame(c.lon(), c.lat(), abc[0]);
      double[][] axes = planeAxes(heading);
      byte[] out = black();
      ModelRaster.Result r = new ModelRaster(W, H).draw(pose,
          new ModelRaster.Scene(List.of(new ModelPlace("t", "slab", c.lon(), c.lat(), Double.NaN, heading, 0, 1)), meshes, t, 0), PLAIN, out);
      assertThat(r.drawn()).isEqualTo(1);
      // 2 px in metres on the ground there, from the ground search at the centre and 2 px off it
      double[] g0 = groundAt(pose, t, at, W / 2.0, H / 2.0);
      double[] gx = groundAt(pose, t, at, W / 2.0 + 2, H / 2.0);
      double[] gy = groundAt(pose, t, at, W / 2.0, H / 2.0 + 2);
      double tol = Math.max(Math.sqrt(sq(gx, g0)), Math.sqrt(sq(gy, g0)));
      assertThat(tol).as("2 px on the ground").isBetween(0.2, 3.0);
      double[][] corners = new double[4][];
      double[] best = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
      for (int k = 0; k < 4; k++) {
        double u = (k & 1) == 0 ? -6 : 6;
        double v = (k & 2) == 0 ? -12 : 12;
        corners[k] = new double[] {u * axes[0][0] + v * axes[1][0], u * axes[0][1] + v * axes[1][1], u * axes[0][2] + v * axes[1][2]};
      }
      int covered = 0;
      for (int y = 0; y < H; y++) {
        for (int x = 0; x < W; x++) {
          if ((out[y * W + x] & 0xFF) < 200) { // wholly covered pixels only: the white slab's lit luma
            continue;
          }
          double[] g = groundAt(pose, t, at, x + 0.5, y + 0.5);
          assertThat(g).isNotNull();
          covered++;
          double u = dot(g, axes[0]);
          double v = dot(g, axes[1]);
          assertThat(Math.abs(u)).as("heading %s: pixel %d,%d across", heading, x, y).isLessThan(6 + tol);
          assertThat(Math.abs(v)).as("heading %s: pixel %d,%d along", heading, x, y).isLessThan(12 + tol);
          for (int k = 0; k < 4; k++) {
            best[k] = Math.min(best[k], Math.sqrt(sq(g, corners[k])));
          }
        }
      }
      assertThat(covered).isGreaterThan(200);
      for (int k = 0; k < 4; k++) {
        assertThat(best[k]).as("heading %s: corner %d reached within 2 px", heading, k).isLessThan(tol);
      }
    }
  }

  private static double sq(double[] a, double[] b) {
    return (a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]);
  }

  /**
   * Criterion 85's shadow: a 12 m post on the 20° plane casts its shadow along the light onto the
   * plane, so the shadow's far end is where the post's top, turned with it, falls on the plane along
   * the light, within 3 px (2 px and the soft edge's half).
   */
  @Test
  void criterion85ItsShadowLiesOnThePlane() throws Exception {
    Terrain t = risingNorth();
    Map<String, ModelRaster.Kept> meshes = ModelLookTest.library(POST);
    Pose pose = oblique(LON + 0.01, LAT - 0.025, 4000, 340);
    Renderer.FrameCentre c = Renderer.centre(pose, t, GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    double[] abc = fit(t, c.lon(), c.lat(), 0, 1, 1);
    LocalFrame at = new LocalFrame(c.lon(), c.lat(), abc[0]);
    double[][] axes = planeAxes(0);
    double[] light = ModelRaster.light(new Camera(pose)); // the camera's east, north and up; the track is 3 km off, under 0.03° apart
    byte[] out = grey();
    new ModelRaster(W, H).draw(pose, new ModelRaster.Scene(List.of(new ModelPlace("t", "post", c.lon(), c.lat(), Double.NaN, 0, 0, 1)), meshes, t, 0), PLAIN, out);
    // the post's top corners along the light onto the plane: the shadow's far end is the farthest of them
    double far = 0;
    for (int k = 0; k < 4; k++) {
      double u = (k & 1) == 0 ? -0.5 : 0.5;
      double v = (k & 2) == 0 ? -0.5 : 0.5;
      double[] top = new double[3];
      for (int i = 0; i < 3; i++) {
        top[i] = u * axes[0][i] + v * axes[1][i] + 12 * axes[2][i];
      }
      double s = dot(top, axes[2]) / dot(light, axes[2]);
      double[] p = {top[0] - s * light[0], top[1] - s * light[1], top[2] - s * light[2]};
      far = Math.max(far, Math.sqrt(dot(p, p)));
    }
    double[] g0 = groundAt(pose, t, at, W / 2.0, H / 2.0);
    double[] gx = groundAt(pose, t, at, W / 2.0 + 3, H / 2.0);
    double[] gy = groundAt(pose, t, at, W / 2.0, H / 2.0 + 3);
    double tol = Math.max(Math.sqrt(sq(gx, g0)), Math.sqrt(sq(gy, g0)));
    double reach = 0;
    int shaded = 0;
    for (int y = 0; y < H; y++) {
      for (int x = 0; x < W; x++) {
        if ((out[y * W + x] & 0xFF) >= 96) { // more than half darkened: 120 · (1 − 0.4 · cover)
          continue;
        }
        double[] g = groundAt(pose, t, at, x + 0.5, y + 0.5);
        reach = Math.max(reach, Math.sqrt(dot(g, g)));
        shaded++;
      }
    }
    assertThat(shaded).isGreaterThan(30);
    assertThat(far).as("a 12 m post's shadow on the plane").isBetween(5.0, 40.0); // longer than 12 m: it falls down the slope, towards the camera
    assertThat(reach).as("the shadow's far end on the plane").isCloseTo(far, within(tol));
  }
}
