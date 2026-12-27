package dev.emcc.plugins.fmv.out.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.geo.LocalFrame;
import dev.emcc.plugins.fmv.out.terrain.GroundGrid;
import dev.emcc.plugins.fmv.out.terrain.Grounds;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import dev.emcc.sdk.testkit.FakeModelLibrary;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The models drawn into the picture (brief section 12 function 41; criteria 59, 60, 63 and 64), with
 * test models of the test kit's kind (boxes, {@link FakeModelLibrary#box}) and the test's own: never
 * the shipped files' details. Each test checks the drawing against the renderer's own ground search
 * ({@link Renderer#groundAt}), not against the drawing's own projection.
 */
class ModelRasterTest {

  private static final int W = 1280;
  private static final int H = 720;
  /** The picture's background: black, so that every lit model pixel shows. */
  private static final int BLACK = 16;
  private static final Renderer.Options PLAIN = new Renderer.Options(false, false);

  /** A camera at 17.3° E 62.4° N (latitude ≠ longitude), 1 000 m up, looking 30° down to the east of north-east. */
  private static Pose oblique(double hfov) {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-28T10:00:00Z"), new Pose.Platform(17.3, 62.4, 1000, 45, 0, 0, null),
        new Pose.Pointing(90, 30, 0), hfov, hfov * 9 / 16, W, H, 25, null);
  }

  private static Pose down() {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-28T10:00:00Z"), new Pose.Platform(17.3, 62.4, 500, 0, 0, 0, null),
        new Pose.Pointing(0, 90, 0), 20, 11.25, W, H, 25, null);
  }

  /** A library of the test's models, by id. */
  private static Map<String, ModelRaster.Kept> library(Model3d... models) {
    Map<String, Model3d> byId = new LinkedHashMap<>();
    for (Model3d m : models) {
      byId.put(m.id(), m);
    }
    return ModelRaster.copy(new ModelLibrary() {
      @Override
      public @Nullable Model3d forSymbol(Symbol symbol) {
        return null;
      }

      @Override
      public @Nullable Model3d model(String id) {
        return byId.get(id);
      }

      @Override
      public List<String> ids() {
        return List.copyOf(byId.keySet());
      }

      @Override
      public @Nullable Bytes glb(String id) {
        return null;
      }
    });
  }

  private static Model3d model(String id, Mesh mesh) {
    return new Model3d(id, mesh, mesh);
  }

  /** A flat white pad, 20 × 20 m and 5 cm high: its pixels' centre is where its origin falls. */
  private static final Model3d PAD = model("pad", FakeModelLibrary.box(20, 20, 0.05, 1, 1, 1));

  /** A ground track of a model; its track id is its place's. */
  private static ModelPlace ground(String id, double lon, double lat, double heading, int rank) {
    return new ModelPlace(id + "@" + lon + "," + lat, id, lon, lat, Double.NaN, heading, rank, rank + 1);
  }

  private static ModelPlace air(String id, double lon, double lat, double height, double heading, int rank) {
    return new ModelPlace(id + "@" + lon + "," + lat + "," + height, id, lon, lat, height, heading, rank, rank + 1);
  }

  private static byte[] black() {
    byte[] out = new byte[W * H * 3 / 2];
    Arrays.fill(out, 0, W * H, (byte) BLACK);
    Arrays.fill(out, W * H, out.length, (byte) 128);
    return out;
  }

  private static ModelRaster.Result draw(Pose pose, Map<String, ModelRaster.Kept> meshes, Terrain terrain, List<ModelPlace> places, byte[] out) {
    return new ModelRaster(W, H).draw(pose, new ModelRaster.Scene(places, meshes, terrain, 0), PLAIN, out);
  }

  /** The centre of the pixels whose luma is not the background's, {x, y, count}, pixel centres at half pixels. */
  private static double[] centroid(byte[] out, int luma) {
    double sx = 0;
    double sy = 0;
    int n = 0;
    for (int y = 0; y < H; y++) {
      for (int x = 0; x < W; x++) {
        if ((out[y * W + x] & 0xFF) != luma) {
          sx += x + 0.5;
          sy += y + 0.5;
          n++;
        }
      }
    }
    return new double[] {sx / n, sy / n, n};
  }

  @Test
  void criterion59AModelAtTheKlvFrameCentreLandsAtThePictureCentre() {
    Pose pose = oblique(20);
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    assertThat(c.lon()).isNotCloseTo(c.lat(), within(1.0)); // latitude ≠ longitude
    byte[] out = black();
    ModelRaster.Result r = draw(pose, library(PAD), new Terrain(), List.of(ground("pad", c.lon(), c.lat(), 0, 0)), out);
    assertThat(r.drawn()).isEqualTo(1);
    double[] at = centroid(out, BLACK);
    assertThat(at[2]).isGreaterThan(100);
    assertThat(at[0]).isCloseTo(W / 2.0, within(1.0));
    assertThat(at[1]).isCloseTo(H / 2.0, within(1.0));
  }

  @Test
  void criterion59ModelsSpreadOverTheFrameLandOnTheirGroundPoints() {
    Pose pose = oblique(20);
    for (double px : new double[] {160, 640, 1120}) {
      for (double py : new double[] {200, 360, 640}) {
        Renderer.FrameCentre g = Renderer.groundAt(pose, new Terrain(), GroundFallback.SEA_LEVEL, 2 * px / W - 1, 1 - 2 * py / H);
        assertThat(g).isNotNull();
        byte[] out = black();
        draw(pose, library(PAD), new Terrain(), List.of(ground("pad", g.lon(), g.lat(), 0, 0)), out);
        double[] at = centroid(out, BLACK);
        assertThat(at[0]).as("x at %s, %s", px, py).isCloseTo(px, within(1.0));
        assertThat(at[1]).as("y at %s, %s", px, py).isCloseTo(py, within(1.0));
      }
    }
  }

  /** A body (dark) with a nose (bright) towards +y, the model's forward. */
  private static Model3d nosed() {
    Mesh body = FakeModelLibrary.box(10, 4, 0.05, 0.05f, 0.05f, 0.05f);
    Mesh nose = FakeModelLibrary.box(3, 3, 0.05, 1, 1, 1);
    float[] bp = body.positions();
    float[] np = nose.positions();
    float[] p = Arrays.copyOf(bp, bp.length + np.length);
    for (int i = 0; i < np.length; i++) {
      p[bp.length + i] = np[i] + (i % 3 == 1 ? 6.5f : 0); // the nose 6.5 m ahead of the body's centre
    }
    float[] bc = body.colours();
    float[] nc = nose.colours();
    float[] c = Arrays.copyOf(bc, bc.length + nc.length);
    System.arraycopy(nc, 0, c, bc.length, nc.length);
    return model("nosed", Mesh.of(p, c));
  }

  /** The centre of the pixels at or above a luma, {x, y}. */
  private static double[] centreAbove(byte[] out, int luma, boolean above) {
    double sx = 0;
    double sy = 0;
    int n = 0;
    for (int i = 0; i < W * H; i++) {
      int v = out[i] & 0xFF;
      if (v != BLACK && (v >= luma) == above) {
        sx += i % W + 0.5;
        sy += i / W + 0.5;
        n++;
      }
    }
    assertThat(n).isPositive();
    return new double[] {sx / n, sy / n};
  }

  @Test
  void criterion59AtHeading90TheModelsFrontPointsEastAndAtHeading0North() {
    Pose pose = down();
    LocalFrame frame = new LocalFrame(17.3, 62.4, 500);
    double[] origin = new double[3];
    double[] east = new double[3];
    double[] north = new double[3];
    frame.toGeodetic(0, 0, -500, origin);
    frame.toGeodetic(40, 0, -500, east);
    frame.toGeodetic(0, 40, -500, north);
    Map<String, ModelRaster.Kept> meshes = library(PAD, nosed());
    double[] here = centroid(paint(pose, meshes, ground("pad", origin[0], origin[1], 0, 0)), BLACK);
    double[] toEast = minus(centroid(paint(pose, meshes, ground("pad", east[0], east[1], 0, 0)), BLACK), here);
    double[] toNorth = minus(centroid(paint(pose, meshes, ground("pad", north[0], north[1], 0, 0)), BLACK), here);
    for (double[] c : List.of(new double[] {90, 0}, new double[] {0, 1})) {
      byte[] out = paint(pose, meshes, ground("nosed", origin[0], origin[1], c[0], 0));
      double[] front = minus(centreAbove(out, 128, true), centreAbove(out, 128, false));
      double[] expected = c[1] == 0 ? toEast : toNorth;
      double cos = (front[0] * expected[0] + front[1] * expected[1]) / Math.hypot(front[0], front[1]) / Math.hypot(expected[0], expected[1]);
      assertThat(cos).as("heading %s", c[0]).isGreaterThan(0.999);
    }
  }

  private static byte[] paint(Pose pose, Map<String, ModelRaster.Kept> meshes, ModelPlace... places) {
    byte[] out = black();
    draw(pose, meshes, new Terrain(), List.of(places), out);
    return out;
  }

  private static double[] minus(double[] a, double[] b) {
    return new double[] {a[0] - b[0], a[1] - b[1]};
  }

  @Test
  void criterion59AGroundTrackStandsOnTheTerrainElseAt0MetresAndAnAirTrackAtItsHeight() throws Exception {
    Pose pose = oblique(20);
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    Terrain hill = Grounds.covering(GroundGrid.COARSE, 17, 62, 18, 63, (lon, lat) -> 136); // as terrain.heights answers it
    Map<String, ModelRaster.Kept> meshes = library(PAD);
    byte[] onHill = black();
    draw(pose, meshes, hill, List.of(ground("pad", c.lon(), c.lat(), 0, 0)), onHill);
    byte[] at136 = black();
    draw(pose, meshes, new Terrain(), List.of(air("pad", c.lon(), c.lat(), 136, 0, 0)), at136);
    assertThat(onHill).as("on the terrain's 136 m").isEqualTo(at136);
    byte[] flat = black();
    draw(pose, meshes, new Terrain(), List.of(ground("pad", c.lon(), c.lat(), 0, 0)), flat);
    byte[] at0 = black();
    draw(pose, meshes, new Terrain(), List.of(air("pad", c.lon(), c.lat(), 0, 0, 0)), at0);
    assertThat(flat).as("without terrain at 0 m HAE").isEqualTo(at0).isNotEqualTo(at136);

    // an air track at 300 m: where the centre ray reaches 300 m HAE
    Renderer.FrameCentre up = Renderer.groundAt(pose, new Terrain(), () -> 300, 0, 0);
    assertThat(up).isNotNull();
    byte[] out = black();
    draw(pose, meshes, new Terrain(), List.of(air("pad", up.lon(), up.lat(), 300, 0, 0)), out);
    double[] at = centroid(out, BLACK);
    assertThat(at[0]).isCloseTo(W / 2.0, within(1.0));
    assertThat(at[1]).isCloseTo(H / 2.0, within(1.0));
  }

  private static final Model3d TANK = model("tank", FakeModelLibrary.box(9.5, 5.4, 2.5, 0.20f, 0.26f, 0.12f));
  private static final Model3d HELICOPTER = model("helicopter", FakeModelLibrary.box(12.0, 9.1, 3.6, 0.9f, 0.9f, 0.9f));

  @Test
  void criterion60AHelicopterBetweenTheCameraAndTheTankHidesItWhereTheyOverlap() {
    Pose pose = oblique(3);
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    Renderer.FrameCentre above = Renderer.groundAt(pose, new Terrain(), () -> 40, 0, 0.01); // on the line of sight, 40 m up
    assertThat(c).isNotNull();
    assertThat(above).isNotNull();
    Map<String, ModelRaster.Kept> meshes = library(TANK, HELICOPTER);
    ModelPlace tank = ground("tank", c.lon(), c.lat(), 0, 0);
    ModelPlace heli = air("helicopter", above.lon(), above.lat(), 40, 90, 0);
    byte[] tankOnly = paint(pose, meshes, tank);
    byte[] heliOnly = paint(pose, meshes, heli);
    byte[] both = paint(pose, meshes, tank, heli);
    assertThat(paint(pose, meshes, heli, tank)).as("the same in either order").isEqualTo(both);
    int overlap = 0;
    for (int i = 0; i < W * H; i++) {
      // away from the helicopter's smoothed edge (AKF A), where it blends with what lies behind it
      if ((tankOnly[i] & 0xFF) != BLACK && around(heliOnly, i, true)) {
        overlap++;
        assertThat(both[i]).as("pixel %d: the helicopter in front", i).isEqualTo(heliOnly[i]);
      } else if ((tankOnly[i] & 0xFF) != BLACK && around(heliOnly, i, false)) {
        assertThat(both[i]).isEqualTo(tankOnly[i]);
      }
    }
    assertThat(overlap).as("they overlap").isGreaterThan(500);
  }

  /** Whether every pixel within 2 of pixel {@code i} is a model's ({@code covered}) or the background's. */
  private static boolean around(byte[] out, int i, boolean covered) {
    int x = i % W;
    int y = i / W;
    for (int dy = -2; dy <= 2; dy++) {
      for (int dx = -2; dx <= 2; dx++) {
        int xx = Math.max(0, Math.min(W - 1, x + dx));
        int yy = Math.max(0, Math.min(H - 1, y + dy));
        if (((out[yy * W + xx] & 0xFF) != BLACK) != covered) {
          return false;
        }
      }
    }
    return true;
  }

  @Test
  void criterion60AModelCrossingTheNearPlaneGivesAValidFrameWithNoTornTriangles() {
    // a camera 1 000 m up looking north, level, with a 200 m wall 2 m to its left, from behind it to far ahead
    Pose pose = new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-28T10:00:00Z"), new Pose.Platform(17.3, 62.4, 1000, 0, 0, 0, null),
        new Pose.Pointing(0, 0, 0), 60, 33.75, W, H, 25, null);
    LocalFrame frame = new LocalFrame(17.3, 62.4, 1000);
    double[] at = new double[3];
    frame.toGeodetic(-3, 0, -1, at);
    Map<String, ModelRaster.Kept> meshes = library(model("wall", FakeModelLibrary.box(200, 2, 2, 0.6f, 0.6f, 0.6f)));
    byte[] out = black();
    ModelRaster.Result r = draw(pose, meshes, new Terrain(), List.of(air("wall", at[0], at[1], at[2], 0, 0)), out);
    assertThat(r.drawn()).isEqualTo(1);
    int covered = 0;
    Set<Integer> lumas = new HashSet<>();
    for (int y = 0; y < H; y++) {
      int first = -1;
      int last = -1;
      int n = 0;
      for (int x = 0; x < W; x++) {
        if ((out[y * W + x] & 0xFF) != BLACK) {
          if (first < 0) {
            first = x;
          }
          last = x;
          n++;
          lumas.add(out[y * W + x] & 0xFF);
        }
      }
      if (n > 0) {
        assertThat(n).as("row %d is one span: no torn triangle", y).isEqualTo(last - first + 1);
        assertThat(last).as("the wall is on the left").isLessThan(W / 2);
        covered += n;
      }
    }
    assertThat(covered).isGreaterThan(10_000);
    // one shade per face seen, and between them and at the outline the smoothed edges' mixes (AKF A)
    int[] counts = new int[256];
    for (int i = 0; i < W * H; i++) {
      if ((out[i] & 0xFF) != BLACK) {
        counts[out[i] & 0xFF]++;
      }
    }
    int[] sorted = Arrays.stream(counts).sorted().toArray();
    int six = 0;
    for (int k = 250; k < 256; k++) {
      six += sorted[k];
    }
    assertThat(six).as("six shades hold nearly all the wall").isGreaterThan(covered * 95 / 100);
  }

  @Test
  void criterion60ACameraInsideAModelsBoxGrownByHalfAMetreDrawsNoModel() {
    // looking west, 10° down, at the helicopter just west of the lens
    Pose pose = new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-28T10:00:00Z"), new Pose.Platform(17.3, 62.4, 1000, 0, 0, 0, null),
        new Pose.Pointing(270, 10, 0), 60, 33.75, W, H, 25, null);
    LocalFrame frame = new LocalFrame(17.3, 62.4, 1000);
    Map<String, ModelRaster.Kept> meshes = library(HELICOPTER);
    double[] at = new double[3];
    // the camera 1 m above the box's floor and 0.4 m beyond its right side (half width 4.55 m): inside the grown box
    frame.toGeodetic(-4.95, 0, -1, at);
    byte[] out = black();
    ModelRaster.Result r = draw(pose, meshes, new Terrain(), List.of(air("helicopter", at[0], at[1], at[2], 0, 2)), out);
    assertThat(r).isEqualTo(ModelRaster.Result.NONE);
    assertThat(out).as("the ground shows").isEqualTo(black());
    // 0.6 m beyond it: outside, drawn
    frame.toGeodetic(-5.15, 0, -1, at);
    r = draw(pose, meshes, new Terrain(), List.of(air("helicopter", at[0], at[1], at[2], 0, 2)), out);
    assertThat(r.drawn()).isEqualTo(1);
    assertThat(out).isNotEqualTo(black());
  }

  @Test
  void theResultIsTheHighestRankAmongTheModelsInThePictureOnly() {
    Pose pose = oblique(20);
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    Renderer.FrameCentre behind = Renderer.groundAt(pose, new Terrain(), GroundFallback.SEA_LEVEL, 0, -1.5); // below the picture
    assertThat(c).isNotNull();
    assertThat(behind).isNotNull();
    Map<String, ModelRaster.Kept> meshes = library(TANK);
    byte[] out = black();
    ModelRaster.Result r = draw(pose, meshes, new Terrain(), List.of(ground("tank", c.lon(), c.lat(), 0, 1), ground("tank", behind.lon(), behind.lat(), 0, 3)), out);
    assertThat(r).isEqualTo(new ModelRaster.Result(1, 1, 2));
    assertThat(draw(pose, meshes, new Terrain(), List.of(), out)).isEqualTo(ModelRaster.Result.NONE);
  }

  @Test
  void criterion63WithTheDegradedCameraTheModelsAreDrawnBeforeTheCutAndDegradeAsTheGroundDoes() {
    Pose pose = oblique(3);
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    Map<String, ModelRaster.Kept> meshes = library(PAD);
    ModelRaster.Scene scene = new ModelRaster.Scene(List.of(ground("pad", c.lon(), c.lat(), 0, 0)), meshes, new Terrain(), 0);
    Degrader.Settings settings = new Degrader.Settings(0.5, 0.3);
    byte[] without = new byte[W * H * 3 / 2];
    new Degrader(W, H, 1).render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, null, true, settings, without);
    byte[] none = new byte[W * H * 3 / 2];
    Degrader d = new Degrader(W, H, 1);
    d.render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, null, true, settings, new ModelRaster.Scene(List.of(), meshes, new Terrain(), 0), none);
    assertThat(none).as("no models: byte for byte the degraded picture").isEqualTo(without);
    byte[] with = new byte[W * H * 3 / 2];
    d = new Degrader(W, H, 1);
    d.render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, null, true, settings, scene, with);
    assertThat(d.models().drawn()).isEqualTo(1);
    byte[] plain = new byte[W * H * 3 / 2];
    new Renderer(W, H).render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, new Renderer.Options(true, false), plain);
    new ModelRaster(W, H).draw(pose, scene, PLAIN, plain);
    // the pad is white: against the grey ground, its contrast is cut, and it is softer at its edge
    int centre = (H / 2) * W + W / 2;
    int groundAt = 20 * W + W / 2;
    int plainContrast = (plain[centre] & 0xFF) - (plain[groundAt] & 0xFF);
    int degradedContrast = mean(with, W / 2, H / 2, 3) - mean(with, W / 2, 20, 3);
    assertThat(plainContrast).isPositive();
    assertThat(degradedContrast).as("greyer").isPositive().isLessThan(plainContrast);
    assertThat(with).isNotEqualTo(without);
  }

  private static int mean(byte[] out, int x, int y, int r) {
    int s = 0;
    int n = 0;
    for (int dy = -r; dy <= r; dy++) {
      for (int dx = -r; dx <= r; dx++) {
        s += out[(y + dy) * W + x + dx] & 0xFF;
        n++;
      }
    }
    return s / n;
  }

  /** A box whose every face is {@code n × n} squares: {@code 12 n²} triangles, for the cost. */
  private static Mesh subdivided(double length, double width, double height, int n) {
    float[] p = new float[12 * n * n * 9];
    int i = 0;
    double x = width / 2;
    double y = length / 2;
    // each face as an origin and two edges, counter-clockwise seen from outside
    double[][] faces = {
      {-x, -y, height, 2 * x, 0, 0, 0, 2 * y, 0}, // top
      {-x, -y, 0, 0, 2 * y, 0, 2 * x, 0, 0}, // bottom
      {-x, y, 0, 0, 0, height, 2 * x, 0, 0}, // front
      {-x, -y, 0, 2 * x, 0, 0, 0, 0, height}, // back
      {x, -y, 0, 0, 2 * y, 0, 0, 0, height}, // right
      {-x, -y, 0, 0, 0, height, 0, 2 * y, 0}, // left
    };
    for (double[] f : faces) {
      for (int a = 0; a < n; a++) {
        for (int b = 0; b < n; b++) {
          double[][] q = new double[4][3];
          int[][] uv = {{a, b}, {a + 1, b}, {a + 1, b + 1}, {a, b + 1}};
          for (int k = 0; k < 4; k++) {
            for (int d = 0; d < 3; d++) {
              q[k][d] = f[d] + f[3 + d] * uv[k][0] / n + f[6 + d] * uv[k][1] / n;
            }
          }
          for (int[] t : new int[][] {{0, 1, 2}, {0, 2, 3}}) {
            for (int k : t) {
              p[i++] = (float) q[k][0];
              p[i++] = (float) q[k][1];
              p[i++] = (float) q[k][2];
            }
          }
        }
      }
    }
    float[] c = new float[p.length / 3];
    Arrays.fill(c, 0.4f);
    return Mesh.of(p, c);
  }

  @Test
  void criterion64ThirtyTwoCoarseModelsAt2To5KmAndOneFillingTheFrameStayWithinTheFramePeriod() {
    // a full mesh of 6 912 triangles and a coarse one of 1 200, about the shipped models' (S12)
    Model3d tank = new Model3d("tank", subdivided(9.5, 5.4, 2.5, 24), subdivided(9.5, 5.4, 2.5, 10));
    Map<String, ModelRaster.Kept> meshes = library(tank);
    Pose pose = new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-28T10:00:00Z"), new Pose.Platform(17.3, 62.4, 1500, 0, 0, 0, null),
        new Pose.Pointing(0, 25, 0), 20, 11.25, W, H, 25, null);
    List<ModelPlace> far = new ArrayList<>();
    for (int k = 0; far.size() < 32; k++) {
      Renderer.FrameCentre g = Renderer.groundAt(pose, new Terrain(), GroundFallback.SEA_LEVEL, -0.9 + 0.25 * (k % 8), -0.9 + 0.45 * (k / 8));
      if (g != null && g.slantRange() >= 2000 && g.slantRange() <= 5000) {
        far.add(ground("tank", g.lon(), g.lat(), 37.0 * k % 360, 0));
      }
    }
    LocalFrame frame = new LocalFrame(17.3, 62.4, 1500);
    Camera cam = new Camera(pose);
    double[] at = new double[3];
    frame.toGeodetic(cam.forward[0] * 8, cam.forward[1] * 8, cam.forward[2] * 8 - 1.2, at); // 8 m ahead, its middle on the axis
    List<ModelPlace> filling = List.of(air("tank", at[0], at[1], at[2], 0, 0));
    Renderer renderer = new Renderer(W, H);
    ModelRaster raster = new ModelRaster(W, H);
    byte[] out = new byte[W * H * 3 / 2];
    for (int softness : new int[] {0, ModelRaster.MAX_SOFTNESS}) { // owner AKT A: at softness 3 as well as 0
      for (List<ModelPlace> places : List.of(far, filling)) {
        ModelRaster.Scene scene = new ModelRaster.Scene(places, meshes, new Terrain(), 0, softness);
        String what = String.format(Locale.ROOT, "%s, softness %d", places.size() == 1 ? "one model filling the frame" : "32 coarse models at 2 to 5 km", softness);
        // robust on a shared machine (AKR A's run failed once at 41.1 ms with other processes busy): the
        // median of 40 frames is measured again, up to ATTEMPTS times, and the best one must keep the bound
        double best = Double.MAX_VALUE;
        for (int attempt = 1; attempt <= ATTEMPTS && best >= bound(); attempt++) {
          best = Math.min(best, medianFrame(renderer, raster, pose, scene, out, places.size(), what, attempt));
        }
        // with 4 samples a pixel and the ground tracks' shadows (AKF A)
        assertThat(best).as("%s: within %s", what, BENCHMARK ? "the frame period at 25 frames a second" : "two frame periods (fmv.benchmark not set)")
            .isLessThan(bound());
      }
    }
  }

  /** How many times criterion 64 measures a case at most before it fails. */
  private static final int ATTEMPTS = 3;

  /**
   * Whether criterion 64 holds the frame period itself, 40 ms: only on a quiet machine, with {@code
   * -Dfmv.benchmark=true}. Otherwise it records the times and fails past two frame periods, 80 ms, a
   * regression and not the load of other processes (the owner, 2026-12-07, in PCA-fmv's session, on
   * the CDA's report: one model filling the frame took 41 ms in every run of a busy machine, and its
   * CPU time is as long, so the frame really costs that much there).
   */
  private static final boolean BENCHMARK = Boolean.getBoolean("fmv.benchmark");

  private static double bound() {
    return BENCHMARK ? 40 : 80;
  }

  /** The median ground and models of 40 frames, after 20 to warm up, in milliseconds. */
  private static double medianFrame(Renderer renderer, ModelRaster raster, Pose pose, ModelRaster.Scene scene, byte[] out, int expected, String what,
      int attempt) {
    long[] ground = new long[40];
    long[] models = new long[40];
    for (int i = -20; i < 40; i++) {
      long t0 = System.nanoTime();
      renderer.render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, new Renderer.Options(true, true), out);
      long t1 = System.nanoTime();
      ModelRaster.Result r = raster.draw(pose, scene, new Renderer.Options(true, true), out);
      long t2 = System.nanoTime();
      if (i >= 0) {
        ground[i] = t1 - t0;
        models[i] = t2 - t1;
        assertThat(r.drawn()).isEqualTo(expected);
      }
    }
    Arrays.sort(ground);
    Arrays.sort(models);
    double g = ground[20] / 1e6;
    double m = models[20] / 1e6;
    System.out.printf(Locale.ROOT, "criterion 64, %s (attempt %d): the ground %.1f ms, the models %.1f ms (median of 40, 1280 × 720; bound %.0f ms)%n", what, attempt, g,
        m, bound());
    return g + m;
  }
}
