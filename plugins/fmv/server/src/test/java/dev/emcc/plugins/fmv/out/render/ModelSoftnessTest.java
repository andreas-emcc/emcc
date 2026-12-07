package dev.emcc.plugins.fmv.out.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.geo.LocalFrame;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.testkit.FakeModelLibrary;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;

/**
 * The models' softness from the pose (owner AKT A, 2026-11-30; ADR-0067 point 5): the models'
 * layer, colour and cover, blurred by a box 3, 3.5 or 5 px wide at 1280 px (owner AKZ A), scaled with
 * the picture's width, before it is mixed into the picture. Every camera at 17.3° E 62.4° N (latitude ≠
 * longitude); the test's own box models.
 */
class ModelSoftnessTest {

  private static final Renderer.Options PLAIN = new Renderer.Options(false, false);
  private static final double LON = 17.3;
  private static final double LAT = 62.4;
  /** A bright ground, far from the red pad's luma. */
  private static final int GROUND = 230;

  /**
   * The CRC-32 of {@link #todaysScene}'s picture as the code before AKT A drew it (pca-fmv/models-look
   * at 39b91752, run there): softness 0 must keep it byte for byte.
   */
  private static final long TODAYS_CRC = 2_670_908_184L;

  /** Straight down from 500 m, north up, a frame of {@code w} × {@code h}. */
  private static Pose down(int w, int h) {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-30T10:00:00Z"), new Pose.Platform(LON, LAT, 500, 0, 0, 0, null),
        new Pose.Pointing(0, 90, 0), 20, 11.25, w, h, 25, null);
  }

  /** 1 000 m up, 30° down, looking east of north-east. */
  private static Pose oblique() {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-30T10:00:00Z"), new Pose.Platform(LON, LAT, 1000, 45, 0, 0, null),
        new Pose.Pointing(90, 30, 0), 20, 11.25, 1280, 720, 25, null);
  }

  /** A flat picture of one luma and neutral chroma. */
  private static byte[] flat(int w, int h, int luma) {
    byte[] out = new byte[w * h * 3 / 2];
    Arrays.fill(out, 0, w * h, (byte) luma);
    Arrays.fill(out, w * h, out.length, (byte) 128);
    return out;
  }

  /** A picture with a pattern in its luma and its chroma, so that every mix shows. */
  private static byte[] pattern(int w, int h) {
    byte[] out = new byte[w * h * 3 / 2];
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        out[y * w + x] = (byte) (20 + (x * 7 + y * 3) % 200);
      }
    }
    for (int i = w * h; i < out.length; i++) {
      out[i] = (byte) (64 + i * 13 % 128);
    }
    return out;
  }

  private static ModelRaster.Scene scene(Map<String, ModelRaster.Kept> meshes, int softness, ModelPlace... places) {
    return new ModelRaster.Scene(List.of(places), meshes, new Terrain(), 0, softness);
  }

  /** A red pad 20 m square, 5 cm thick, flat on the ground straight below the camera, in the air (so without a shadow). */
  private static ModelPlace pad() {
    return pad(0, 0);
  }

  /** The pad {@code east} and {@code north} metres from below the camera (straight down, 1 m is about 7.26 px at 1280 wide). */
  private static ModelPlace pad(double east, double north) {
    return pad("pad", east, north);
  }

  private static ModelPlace pad(String model, double east, double north) {
    double[] at = new double[3];
    new LocalFrame(LON, LAT, 500).toGeodetic(east, north, -500, at);
    return new ModelPlace("t1", model, at[0], at[1], at[2], 0, 0, 1);
  }

  /** The red pad 20 m square, and a wide one 40 m square. */
  private static Map<String, ModelRaster.Kept> pads() {
    return ModelLookTest.library(new Model3d("pad", FakeModelLibrary.box(20, 20, 0.05, 0.8f, 0.1f, 0.1f), FakeModelLibrary.box(20, 20, 0.05, 0.8f, 0.1f, 0.1f)),
        new Model3d("wide", FakeModelLibrary.box(40, 40, 0.05, 0.8f, 0.1f, 0.1f), FakeModelLibrary.box(40, 40, 0.05, 0.8f, 0.1f, 0.1f)));
  }

  /**
   * The test's own box blur of one plane: each pixel weighs as much as a box {@code b} px wide,
   * centred on the pixel, covers of it; along the rows, then down the columns, the edges repeated.
   */
  private static double[] boxBlur(byte[] picture, int at, int w, int h, double b) {
    int reach = b <= 1 ? 0 : (int) Math.ceil(b / 2 - 0.5);
    double[] weight = new double[2 * reach + 1];
    for (int d = -reach; d <= reach; d++) {
      double from = Math.max(-b / 2, d - 0.5);
      double to = Math.min(b / 2, d + 0.5);
      weight[d + reach] = reach == 0 ? 1 : Math.max(0, to - from) / b;
    }
    double[] rows = new double[w * h];
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        double s = 0;
        for (int d = -reach; d <= reach; d++) {
          s += weight[d + reach] * (picture[at + y * w + Math.max(0, Math.min(w - 1, x + d))] & 0xFF);
        }
        rows[y * w + x] = s;
      }
    }
    double[] out = new double[w * h];
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        double s = 0;
        for (int d = -reach; d <= reach; d++) {
          s += weight[d + reach] * rows[Math.max(0, Math.min(h - 1, y + d)) * w + x];
        }
        out[y * w + x] = s;
      }
    }
    return out;
  }

  /** The most a plane of {@code soft} differs from the box blur of the same plane of {@code sharp}. */
  private static double worst(byte[] soft, byte[] sharp, int at, int w, int h, double b) {
    double[] expected = boxBlur(sharp, at, w, h, b);
    double worst = 0;
    for (int i = 0; i < w * h; i++) {
      worst = Math.max(worst, Math.abs((soft[at + i] & 0xFF) - expected[i]));
    }
    return worst;
  }

  /** How many pixels of the middle row, from its left end to its middle, lie strictly between the ground's luma and the pad's. */
  private static int leftEdgeWidth(byte[] picture, int w, int h, int ground) {
    int pad = picture[h / 2 * w + w / 2] & 0xFF;
    int between = 0;
    for (int x = 0; x < w / 2; x++) {
      int v = picture[h / 2 * w + x] & 0xFF;
      if (v > Math.min(ground, pad) && v < Math.max(ground, pad)) {
        between++;
      }
    }
    return between;
  }

  /** The largest luma step between neighbouring pixels of the middle row, from its left end to its middle. */
  private static int leftEdgeSteepest(byte[] picture, int w, int h) {
    int steepest = 0;
    for (int x = 0; x < w / 2; x++) {
      steepest = Math.max(steepest, Math.abs((picture[h / 2 * w + x] & 0xFF) - (picture[h / 2 * w + x + 1] & 0xFF)));
    }
    return steepest;
  }

  /** Today's look on a patterned ground: a full model and its shadow, a coarse one and its shadow, and one in the air. */
  private static byte[] todaysScene(int softness, boolean withField) {
    Map<String, ModelRaster.Kept> meshes = ModelLookTest.library(
        new Model3d("tank", FakeModelLibrary.box(9.5, 5.4, 2.5, 0.20f, 0.26f, 0.12f), FakeModelLibrary.box(9.5, 5.4, 2.5, 0.6f, 0.5f, 0.3f)));
    Pose pose = oblique();
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    Renderer.FrameCentre near = Renderer.groundAt(pose, new Terrain(), GroundFallback.SEA_LEVEL, 0.3, -0.7);
    assertThat(near).isNotNull();
    List<ModelPlace> places = List.of(new ModelPlace("t1", "tank", c.lon(), c.lat(), Double.NaN, 30, 0, 1),
        new ModelPlace("t2", "tank", near.lon(), near.lat(), Double.NaN, 100, 0, 1), new ModelPlace("t3", "tank", c.lon() + 0.002, c.lat(), 150, 200, 0, 1));
    ModelRaster.Scene scene = withField ? new ModelRaster.Scene(places, meshes, new Terrain(), 0, softness) : new ModelRaster.Scene(places, meshes, new Terrain(), 0);
    byte[] out = pattern(1280, 720);
    assertThat(new ModelRaster(1280, 720).draw(pose, scene, PLAIN, out).drawn()).isEqualTo(3);
    return out;
  }

  private static long crc(byte[] b) {
    CRC32 crc = new CRC32();
    crc.update(b);
    return crc.getValue();
  }

  @Test
  void softnessZeroDrawsTodaysPictureByteForByte() {
    byte[] today = todaysScene(0, false);
    assertThat(crc(today)).as("the picture before AKT A").isEqualTo(TODAYS_CRC);
    assertThat(todaysScene(0, true)).as("softness 0, given").isEqualTo(today);
    assertThat(todaysScene(3, true)).as("softness 3").isNotEqualTo(today);
  }

  @Test
  void aModelsEdgeSpreadsOverItsSoftnesssBoxAt1280AndEachStepIsSofter() {
    int w = 1280;
    int h = 720;
    Map<String, ModelRaster.Kept> meshes = pads();
    byte[] sharp = flat(w, h, GROUND);
    new ModelRaster(w, h).draw(down(w, h), scene(meshes, 0, pad()), PLAIN, sharp);
    // the pad's left edge lies inside a pixel: softness 0 has that one pixel between the ground and the pad
    assertThat(leftEdgeWidth(sharp, w, h, GROUND)).as("softness 0").isEqualTo(1);
    int steeper = leftEdgeSteepest(sharp, w, h);
    for (int s = 1; s <= ModelRaster.MAX_SOFTNESS; s++) {
      byte[] soft = flat(w, h, GROUND);
      ModelRaster.Result r = new ModelRaster(w, h).draw(down(w, h), scene(meshes, s, pad()), PLAIN, soft);
      assertThat(r.drawn()).isEqualTo(1);
      double b = ModelRaster.softnessBox(s);
      assertThat(worst(soft, sharp, 0, w, h, b)).as("softness %d: the luma is softness 0's blurred by a box %s px wide", s, b).isLessThanOrEqualTo(1);
      assertThat(worst(soft, sharp, w * h, w / 2, h / 2, b / 2)).as("softness %d: Cb, a box %s chroma samples wide", s, b / 2).isLessThanOrEqualTo(1);
      assertThat(worst(soft, sharp, w * h * 5 / 4, w / 2, h / 2, b / 2)).as("softness %d: Cr", s).isLessThanOrEqualTo(1);
      // the box 3 px wide reaches one pixel either side of the edge's, those 3.5 and 5 px wide two
      assertThat(leftEdgeWidth(soft, w, h, GROUND)).as("softness %d: the edge's pixels between the ground and the pad", s).isEqualTo(s == 1 ? 3 : 5);
      // each step softer than the one before (owner AKZ A): the edge's steepest step lower
      int steepest = leftEdgeSteepest(soft, w, h);
      assertThat(steepest).as("softness %d: the edge's steepest step", s).isLessThan(steeper);
      steeper = steepest;
    }
    // the pads' right edges at about 641.5 px and their lower ones at about 385.5 px, just past a 64 px
    // chunk's and a band's border, so that the blur reaches back over them (the wide one with chunks
    // covered whole on both sides); and one over the picture's left edge
    for (ModelPlace p : List.of(pad(-9.79, 6.49), pad("wide", -19.79, 16.49), pad(-85, 0))) {
      byte[] near = flat(w, h, GROUND);
      new ModelRaster(w, h).draw(down(w, h), scene(meshes, 0, p), PLAIN, near);
      for (int s = 1; s <= ModelRaster.MAX_SOFTNESS; s++) {
        byte[] soft = flat(w, h, GROUND);
        new ModelRaster(w, h).draw(down(w, h), scene(meshes, s, p), PLAIN, soft);
        assertThat(worst(soft, near, 0, w, h, ModelRaster.softnessBox(s))).as("pad at %.4f, %.4f, softness %d: luma", p.lon(), p.lat(), s).isLessThanOrEqualTo(1);
        assertThat(worst(soft, near, w * h, w / 2, h / 2, ModelRaster.softnessBox(s) / 2)).as("pad at %.4f, %.4f, softness %d: Cb", p.lon(), p.lat(), s)
            .isLessThanOrEqualTo(1);
      }
    }
  }

  @Test
  void theBoxScalesWithThePicturesWidthAndIsHalfInTheDegradedCamerasPicture() {
    Map<String, ModelRaster.Kept> meshes = pads();
    for (int[] size : new int[][] {{640, 360}, {1920, 1080}}) {
      int w = size[0];
      int h = size[1];
      byte[] sharp = flat(w, h, 100);
      new ModelRaster(w, h).draw(down(w, h), scene(meshes, 0, pad()), PLAIN, sharp);
      for (int s = 1; s <= ModelRaster.MAX_SOFTNESS; s++) {
        byte[] soft = flat(w, h, 100);
        new ModelRaster(w, h).draw(down(w, h), scene(meshes, s, pad()), PLAIN, soft);
        double b = ModelRaster.softnessBox(s) * w / 1280;
        assertThat(soft).as("%d wide, softness %d", w, s).isNotEqualTo(sharp);
        assertThat(worst(soft, sharp, 0, w, h, b)).as("%d wide, softness %d: a box %s px wide", w, s, b).isLessThanOrEqualTo(1);
        assertThat(worst(soft, sharp, w * h, w / 2, h / 2, b / 2)).as("%d wide, softness %d: Cb", w, s).isLessThanOrEqualTo(1);
      }
    }
    // a raster 320 wide (the pose's angles, its own size, as the degraded camera's): softness 1's scaled box is
    // 0.75 px, nothing to blur, so the picture is softness 0's
    byte[] sharp = flat(320, 180, 100);
    new ModelRaster(320, 180).draw(down(1280, 720), scene(meshes, 0, pad()), PLAIN, sharp);
    byte[] one = flat(320, 180, 100);
    new ModelRaster(320, 180).draw(down(1280, 720), scene(meshes, 1, pad()), PLAIN, one);
    assertThat(one).as("320 wide, softness 1").isEqualTo(sharp);
    byte[] three = flat(320, 180, 100);
    new ModelRaster(320, 180).draw(down(1280, 720), scene(meshes, 3, pad()), PLAIN, three);
    assertThat(three).as("320 wide, softness 3: a box 1.25 px wide").isNotEqualTo(sharp);
    // the degraded camera draws its models at half the frame's width: there the box is half as wide
    Degrader d = new Degrader(1280, 720, 1);
    assertThat(d.drawnWidth()).isEqualTo(640);
    assertThat(d.drawnHeight()).isEqualTo(360);
  }

  @Test
  void theDegradedCameraDrawsItsModelsWithTheSoftness() {
    Map<String, ModelRaster.Kept> meshes = pads();
    Pose pose = down(1280, 720);
    Degrader.Settings settings = new Degrader.Settings(0, 0);
    byte[] none = new byte[1280 * 720 * 3 / 2];
    byte[] zero = new byte[none.length];
    byte[] three = new byte[none.length];
    new Degrader(1280, 720, 1).render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, null, false, settings,
        new ModelRaster.Scene(List.of(pad()), meshes, new Terrain(), 0), none);
    new Degrader(1280, 720, 1).render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, null, false, settings, scene(meshes, 0, pad()), zero);
    Degrader d = new Degrader(1280, 720, 1);
    d.render(pose, new Terrain(), GroundFallback.SEA_LEVEL, null, null, false, settings, scene(meshes, 3, pad()), three);
    assertThat(zero).as("softness 0").isEqualTo(none);
    assertThat(three).as("softness 3").isNotEqualTo(none);
    assertThat(d.models().drawn()).isEqualTo(1);
  }

  @Test
  void theShadowsKeepTheirOwnSoftEdgeAndAreNotBlurredAgain() {
    int w = 1280;
    int h = 720;
    Pose pose = down(w, h); // the shadow reaches about 18 px past the model's 69 px
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    ModelPlace tank = new ModelPlace("t1", "tank", c.lon(), c.lat(), Double.NaN, 30, 0, 1);
    Map<String, ModelRaster.Kept> light = ModelLookTest.library(
        new Model3d("tank", FakeModelLibrary.box(9.5, 5.4, 2.5, 0.9f, 0.9f, 0.9f), FakeModelLibrary.box(9.5, 5.4, 2.5, 0.9f, 0.9f, 0.9f)));
    Map<String, ModelRaster.Kept> dark = ModelLookTest.library(
        new Model3d("tank", FakeModelLibrary.box(9.5, 5.4, 2.5, 0.1f, 0.3f, 0.1f), FakeModelLibrary.box(9.5, 5.4, 2.5, 0.1f, 0.3f, 0.1f)));
    byte[] sharp = flat(w, h, 150);
    byte[] other = flat(w, h, 150);
    byte[] soft = flat(w, h, 150);
    new ModelRaster(w, h).draw(pose, scene(light, 0, tank), PLAIN, sharp);
    new ModelRaster(w, h).draw(pose, scene(dark, 0, tank), PLAIN, other);
    new ModelRaster(w, h).draw(pose, scene(light, 3, tank), PLAIN, soft);
    // the model's pixels: where its colour shows (the shadow is the same for both colours), grown by the box's reach
    boolean[] model = new boolean[w * h];
    int reach = 2;
    for (int i = 0; i < w * h; i++) {
      if (sharp[i] != other[i]) {
        for (int dy = -reach; dy <= reach; dy++) {
          for (int dx = -reach; dx <= reach; dx++) {
            int x = i % w + dx;
            int y = i / w + dy;
            if (x >= 0 && x < w && y >= 0 && y < h) {
              model[y * w + x] = true;
            }
          }
        }
      }
    }
    int shadowOnly = 0;
    for (int i = 0; i < w * h; i++) {
      if (!model[i]) {
        assertThat(soft[i]).as("pixel %d, away from the model", i).isEqualTo(sharp[i]);
        if ((sharp[i] & 0xFF) < 150) {
          shadowOnly++;
        }
      }
    }
    assertThat(shadowOnly).as("shadow pixels away from the model, its soft edge among them").isGreaterThan(100);
  }

  @Test
  void aSceneRefusesASoftnessOutsideZeroToThreeAndTheBoxesAreTheOwners() {
    assertThat(ModelRaster.softnessBox(1)).as("Light").isEqualTo(3);
    assertThat(ModelRaster.softnessBox(2)).as("Medium").isEqualTo(3.5);
    assertThat(ModelRaster.softnessBox(3)).as("Strong").isEqualTo(5);
    assertThatThrownBy(() -> ModelRaster.softnessBox(0)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ModelRaster.softnessBox(4)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ModelRaster.Scene(List.of(), Map.of(), new Terrain(), 0, 4)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new ModelRaster.Scene(List.of(), Map.of(), new Terrain(), 0, -1)).isInstanceOf(IllegalArgumentException.class);
  }
}
