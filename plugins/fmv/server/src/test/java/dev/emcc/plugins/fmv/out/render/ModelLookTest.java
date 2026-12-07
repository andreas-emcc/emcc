package dev.emcc.plugins.fmv.out.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.geo.LocalFrame;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import dev.emcc.sdk.testkit.FakeModelLibrary;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The models' look (owner AKF A and AKG A, 2026-11-29): smooth edges, the coarse/full switch's
 * margin, the camera-relative light and the ground tracks' shadows, with AKL B's cheaper drawing
 * (the shadow from the coarse version or the box, no back faces for a coarse model). Every camera at 17.3° E 62.4° N
 * (latitude ≠ longitude); the test's own box models, never the shipped files' details.
 */
class ModelLookTest {

  private static final int W = 1280;
  private static final int H = 720;
  private static final Renderer.Options PLAIN = new Renderer.Options(false, false);
  private static final double LON = 17.3;
  private static final double LAT = 62.4;

  /** Straight down from {@code height} metres, north up in the picture. */
  private static Pose down(double height) {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-29T10:00:00Z"), new Pose.Platform(LON, LAT, height, 0, 0, 0, null),
        new Pose.Pointing(0, 90, 0), 20, 11.25, W, H, 25, null);
  }

  /** 1 000 m up, 30° down, looking east of north-east. */
  private static Pose oblique() {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-29T10:00:00Z"), new Pose.Platform(LON, LAT, 1000, 45, 0, 0, null),
        new Pose.Pointing(90, 30, 0), 20, 11.25, W, H, 25, null);
  }

  static Map<String, ModelRaster.Kept> library(Model3d... models) {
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

  /** A picture of a flat ground of one luma, no colour. */
  private static byte[] ground(int luma) {
    byte[] out = new byte[W * H * 3 / 2];
    Arrays.fill(out, 0, W * H, (byte) luma);
    Arrays.fill(out, W * H, out.length, (byte) 128);
    return out;
  }

  private static ModelPlace onGround(String track, String model, double lon, double lat, double heading) {
    return new ModelPlace(track, model, lon, lat, Double.NaN, heading, 0, 1);
  }

  private static ModelPlace inAir(String track, String model, double lon, double lat, double height, double heading) {
    return new ModelPlace(track, model, lon, lat, height, heading, 0, 1);
  }

  private static ModelRaster.Result draw(ModelRaster raster, Pose pose, Map<String, ModelRaster.Kept> meshes, byte[] out, ModelPlace... places) {
    return raster.draw(pose, new ModelRaster.Scene(List.of(places), meshes, new Terrain(), 0), PLAIN, out);
  }

  private static int luma(byte[] out, int x, int y) {
    return out[y * W + x] & 0xFF;
  }

  /** Criterion 60: an edge pixel is the blend of the model's and the ground's luma by the share of its samples covered. */
  @Test
  void anEdgePixelGetsAValueBetweenTheModelsAndTheGrounds() {
    Pose pose = down(500);
    // a red pad turned 30°, so that its edges cross the pixels at a slant; in the air at 0 m: no shadow
    Map<String, ModelRaster.Kept> meshes = library(new Model3d("pad", FakeModelLibrary.box(20, 20, 0.05, 0.8f, 0.1f, 0.1f), FakeModelLibrary.box(20, 20, 0.05, 0.8f, 0.1f, 0.1f)));
    double[] at = new double[3];
    new LocalFrame(LON, LAT, 500).toGeodetic(0, 0, -500, at);
    byte[] out = ground(100);
    ModelRaster raster = new ModelRaster(W, H);
    assertThat(draw(raster, pose, meshes, out, inAir("t1", "pad", at[0], at[1], at[2], 30)).drawn()).isEqualTo(1);
    int pad = luma(out, W / 2, H / 2);
    assertThat(pad).isNotEqualTo(100);
    int lo = Math.min(pad, 100);
    int hi = Math.max(pad, 100);
    int between = 0;
    int[] byShare = new int[ModelRaster.SAMPLES + 1];
    for (int i = 0; i < W * H; i++) {
      int v = out[i] & 0xFF;
      assertThat(v).as("pixel %d", i).isBetween(lo, hi);
      if (v > lo && v < hi) {
        between++;
      }
      // cover · model + (1 − cover) · ground, the cover k of SAMPLES
      int share = -1;
      for (int k = 0; k <= ModelRaster.SAMPLES; k++) {
        if (Math.abs(v - (k * pad + (ModelRaster.SAMPLES - k) * 100) / (double) ModelRaster.SAMPLES) <= 0.5) {
          share = k;
        }
      }
      assertThat(share).as("pixel %d, %d: a blend by a share of the samples", i, v).isNotNegative();
      byShare[share]++;
    }
    assertThat(between).as("the edge's pixels, mixed by cover").isGreaterThan(300);
    assertThat(byShare[ModelRaster.SAMPLES / 2]).as("half covered: half the model's, half the ground's").isGreaterThan(50);
    byte[] again = ground(100);
    draw(raster, pose, meshes, again, inAir("t1", "pad", at[0], at[1], at[2], 30));
    assertThat(again).as("a still pose gives the same picture in every frame").isEqualTo(out);
    // the chroma of the 2 × 2 blocks the edge crosses, mixed by the summed cover
    int crAt = W * H + (W / 2) * (H / 2);
    int padCr = out[crAt + (H / 4) * (W / 2) + W / 4] & 0xFF;
    assertThat(padCr).isGreaterThan(128 + 20);
    int blocks = 0;
    for (int c = crAt; c < out.length; c++) {
      int v = out[c] & 0xFF;
      assertThat(v).isBetween(128, padCr);
      if (v > 128 && v < padCr) {
        blocks++;
      }
    }
    assertThat(blocks).isGreaterThan(100);
  }

  /** Whether a 10 m pad, its full version white and its coarse one black, is drawn full at about {@code across} pixels long. */
  private static boolean full(ModelRaster raster, Model3d lod, Map<String, ModelRaster.Kept> meshes, String track, double across) {
    Pose pose = down(1000);
    double z = lod.length() * W / (2 * across * Math.tan(Math.toRadians(10)));
    double[] at = new double[3];
    new LocalFrame(LON, LAT, 1000).toGeodetic(0, 0, -z, at);
    byte[] out = ground(128);
    assertThat(draw(raster, pose, meshes, out, inAir(track, "lod", at[0], at[1], at[2], 0)).drawn()).isEqualTo(1);
    return luma(out, W / 2, H / 2) > 128;
  }

  /** A frame with the track in the pose but outside the picture: 2 km east of the camera's nadir. */
  private static void outOfView(ModelRaster raster, Map<String, ModelRaster.Kept> meshes, String track) {
    double[] at = new double[3];
    new LocalFrame(LON, LAT, 1000).toGeodetic(2000, 0, -500, at);
    assertThat(draw(raster, down(1000), meshes, ground(128), inAir(track, "lod", at[0], at[1], at[2], 0)).drawn()).isZero();
  }

  @Test
  void theSwitchsMarginHoldsBothWays() {
    Model3d lod = new Model3d("lod", FakeModelLibrary.box(10, 10, 0.05, 1, 1, 1), FakeModelLibrary.box(10, 10, 0.05, 0.01f, 0.01f, 0.01f));
    Map<String, ModelRaster.Kept> meshes = library(lod);
    ModelRaster raster = new ModelRaster(W, H);
    // criterion 60: a new track takes the plain 64 px rule
    assertThat(full(new ModelRaster(W, H), lod, meshes, "t1", 63)).as("new at 63").isFalse();
    assertThat(full(new ModelRaster(W, H), lod, meshes, "t1", 65)).as("new at 65").isTrue();
    // moving between 58 and 70 px it keeps its version, both ways
    assertThat(full(raster, lod, meshes, "t1", 70)).as("new at 70").isTrue();
    for (double px : new double[] {58, 69, 60, 66, 58}) {
      assertThat(full(raster, lod, meshes, "t1", px)).as("full, then %s", px).isTrue();
    }
    assertThat(full(raster, lod, meshes, "t1", 57)).as("full, then 57").isTrue();
    assertThat(full(raster, lod, meshes, "t1", 55)).as("full, then under 56").isFalse();
    for (double px : new double[] {58, 70, 62, 71}) {
      assertThat(full(raster, lod, meshes, "t1", px)).as("coarse, then %s", px).isFalse();
    }
    assertThat(full(raster, lod, meshes, "t1", 72.5)).as("coarse, then 72 or more").isTrue();
    // per track: another track at 60 is new
    assertThat(full(raster, lod, meshes, "t2", 60)).as("t2 new at 60").isFalse();
    // only the last frame's drawn tracks keep theirs: t1, full before t2's frame, takes the plain rule
    assertThat(full(raster, lod, meshes, "t1", 60)).as("t1 after a frame without it").isFalse();
    assertThat(full(raster, lod, meshes, "t1", 75)).isTrue();
    outOfView(raster, meshes, "t1");
    assertThat(full(raster, lod, meshes, "t1", 60)).as("t1 after a frame where it was not drawn").isFalse();
  }

  /** The centre of the pixels below ({@code below} true) or above a luma, {x, y, count}. */
  private static double[] centre(byte[] out, int luma, boolean below) {
    double sx = 0;
    double sy = 0;
    int n = 0;
    for (int i = 0; i < W * H; i++) {
      int v = out[i] & 0xFF;
      if (below ? v < luma : v > luma) {
        sx += i % W + 0.5;
        sy += i / W + 0.5;
        n++;
      }
    }
    return new double[] {sx / n, sy / n, n};
  }

  private static final Model3d WHITE_BOX = new Model3d("box", FakeModelLibrary.box(4, 4, 4, 1, 1, 1), FakeModelLibrary.box(4, 4, 4, 1, 1, 1));

  /** 1 000 m up at a heading, looking 30° down along it. */
  private static Pose oblique(double heading) {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-29T10:00:00Z"), new Pose.Platform(LON, LAT, 1000, heading, 0, 0, null),
        new Pose.Pointing(0, 30, 0), 10, 5.625, W, H, 25, null);
  }

  /** Criterion 59's light and shadow: at headings 0, 90, 180 and 270 and looking straight down. */
  @Test
  void aGroundModelsShadowLiesToItsLeftAndTowardsTheCameraAndAnAirModelHasNone() {
    Map<String, ModelRaster.Kept> meshes = library(WHITE_BOX);
    int inside = (int) Math.max(16, Math.round(120 * ModelRaster.SHADOW));
    for (Pose pose : List.of(down(500), oblique(0), oblique(90), oblique(180), oblique(270))) {
      String at = "heading " + pose.platform().heading() + ", depression " + pose.pointing().depression();
      Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
      assertThat(c).isNotNull();
      byte[] out = ground(120);
      ModelRaster.Result r = draw(new ModelRaster(W, H), pose, meshes, out, onGround("t1", "box", c.lon(), c.lat(), 10));
      assertThat(r.drawn()).as("%s: the shadow not counted", at).isEqualTo(1);
      double[] model = centre(out, 120, false);
      double[] shadow = centre(out, 120, true);
      assertThat(shadow[2]).as(at).isGreaterThan(50);
      assertThat(shadow[0]).as("%s: to the left", at).isLessThan(model[0] - 3);
      assertThat(shadow[1]).as("%s: below, towards the camera", at).isGreaterThan(model[1] + 3);
      int darkest = 255;
      int edge = 0;
      for (int i = 0; i < W * H; i++) {
        int v = out[i] & 0xFF;
        darkest = Math.min(darkest, v);
        if (v > inside && v < 120 && !nearModel(out, i)) {
          edge++;
        }
      }
      assertThat(darkest).as("%s: the ground's luma times %s inside", at, ModelRaster.SHADOW).isEqualTo(inside);
      assertThat(edge).as("%s: the soft edge blends to the ground", at).isGreaterThan(20);

      byte[] air = ground(120);
      assertThat(draw(new ModelRaster(W, H), pose, meshes, air, inAir("t1", "box", c.lon(), c.lat(), 0, 10)).drawn()).isEqualTo(1);
      assertThat(centre(air, 120, true)[2]).as("%s: an air track has no shadow", at).isZero();
      int mx = (int) model[0];
      int my = (int) model[1];
      assertThat(luma(out, mx, my)).as("%s: the model is drawn over its shadow", at).isEqualTo(luma(air, mx, my)).isGreaterThan(120);
    }
  }

  /** Whether a pixel next to pixel {@code i} is a model's (above the ground's 120), where a model's edge blends with the shadow. */
  private static boolean nearModel(byte[] out, int i) {
    int x = i % W;
    int y = i / W;
    for (int dy = -1; dy <= 1; dy++) {
      for (int dx = -1; dx <= 1; dx++) {
        int xx = Math.max(0, Math.min(W - 1, x + dx));
        int yy = Math.max(0, Math.min(H - 1, y + dy));
        if ((out[yy * W + xx] & 0xFF) > 120) {
          return true;
        }
      }
    }
    return false;
  }

  /** Criterion 60: a camera inside a ground model's box grown by 0.5 m draws no model and no shadow. */
  @Test
  void aCameraInsideAGroundModelsBoxDrawsNeitherItNorItsShadow() {
    Model3d tower = new Model3d("tower", FakeModelLibrary.box(4, 4, 1000, 1, 1, 1), FakeModelLibrary.box(4, 4, 1000, 1, 1, 1));
    double[] at = new double[3];
    new LocalFrame(LON, LAT, 500).toGeodetic(0.5, 0.3, -500, at);
    byte[] out = ground(120);
    assertThat(draw(new ModelRaster(W, H), down(500), library(tower), out, onGround("t1", "tower", at[0], at[1], 0))).isEqualTo(ModelRaster.Result.NONE);
    assertThat(out).as("the ground shows").isEqualTo(ground(120));
  }

  @Test
  void aShadowInThePictureOfAModelOutsideItIsDrawnAndNotCounted() {
    Pose pose = down(500);
    Model3d tall = new Model3d("tall", FakeModelLibrary.box(4, 4, 10, 1, 1, 1), FakeModelLibrary.box(4, 4, 10, 1, 1, 1));
    Map<String, ModelRaster.Kept> meshes = library(tall);
    LocalFrame frame = new LocalFrame(LON, LAT, 500);
    // 5 m beyond the picture's right edge: the box's near side 3 m out, its shadow about 7 m to the left
    Renderer.FrameCentre edge = Renderer.groundAt(pose, new Terrain(), GroundFallback.SEA_LEVEL, 1, 0);
    assertThat(edge).isNotNull();
    double[] e = new double[3];
    frame.toEnu(edge.lon(), edge.lat(), 0, e);
    double d = Math.hypot(e[0], e[1]);
    double[] at = new double[3];
    frame.toGeodetic(e[0] * (d + 5) / d, e[1] * (d + 5) / d, -500, at);
    byte[] out = ground(120);
    ModelRaster.Result r = draw(new ModelRaster(W, H), pose, meshes, out, onGround("t1", "tall", at[0], at[1], 0));
    assertThat(r).isEqualTo(ModelRaster.Result.NONE);
    double[] shadow = centre(out, 120, true);
    assertThat(shadow[2]).as("the shadow shows").isGreaterThan(50);
    assertThat(shadow[0]).as("at the right edge").isGreaterThan(W - 60);
    assertThat(centre(out, 120, false)[2]).as("no model pixel").isZero();
  }

  /** Brief function 41: 45° up, and on the ground 45° to the right of the optical axis's horizontal part plus the picture's up axis. */
  @Test
  void theLightIs45DegreesUpAnd45DegreesRightOfTheCamerasForwardDirection() {
    for (Pose pose : List.of(down(500), oblique(0), oblique(90), oblique(180), oblique(270), oblique())) {
      Camera cam = new Camera(pose);
      double[] l = ModelRaster.light(cam);
      assertThat(Math.sqrt(l[0] * l[0] + l[1] * l[1] + l[2] * l[2])).isCloseTo(1, within(1e-9));
      assertThat(l[2]).as("up").isCloseTo(Math.sin(Math.toRadians(45)), within(1e-9));
      double fx = cam.forward[0] + cam.up[0];
      double fy = cam.forward[1] + cam.up[1];
      double n = Math.hypot(fx, fy);
      double ahead = (l[0] * fx + l[1] * fy) / n;
      double right = (l[0] * fy - l[1] * fx) / n; // (fy, −fx): the right of forward, seen from above
      assertThat(Math.toDegrees(Math.atan2(right, ahead))).as("heading %s", pose.platform().heading()).isCloseTo(45, within(1e-9));
      assertThat(right * (cam.right[0] * fy - cam.right[1] * fx)).as("the picture's right").isPositive();
    }
  }

  /** Two white posts, 1 × 1 × 4 m, 8 m apart along the model (its y, its length): a box 9 m long, with ground between them. */
  private static Mesh posts() {
    Mesh one = FakeModelLibrary.box(1, 1, 4, 1, 1, 1);
    float[] p = one.positions();
    float[] both = Arrays.copyOf(p, p.length * 2);
    for (int i = 0; i < p.length; i++) {
      both[i] = p[i] + (i % 3 == 1 ? -4f : 0);
      both[p.length + i] = p[i] + (i % 3 == 1 ? 4f : 0);
    }
    float[] c = one.colours();
    float[] cc = Arrays.copyOf(c, c.length * 2);
    System.arraycopy(c, 0, cc, c.length, c.length);
    return Mesh.of(both, cc);
  }

  /** How much a picture's luma lies below a ground of 120, summed, per square metre of ground at {@code pixelsPerMetre}. */
  private static double darkening(byte[] out, double pixelsPerMetre) {
    double s = 0;
    for (int i = 0; i < W * H; i++) {
      s += Math.max(0, 120 - (out[i] & 0xFF));
    }
    return s / (pixelsPerMetre * pixelsPerMetre);
  }

  private static double pixelsPerMetre(double height) {
    return W / (2 * height * Math.tan(Math.toRadians(10)));
  }

  private static byte[] shadowOf(Map<String, ModelRaster.Kept> meshes, String model, double height) {
    double[] at = new double[3];
    new LocalFrame(LON, LAT, height).toGeodetic(0, 0, -height, at);
    byte[] out = ground(120);
    assertThat(draw(new ModelRaster(W, H), down(height), meshes, out, onGround("t1", model, at[0], at[1], 0)).drawn()).isEqualTo(1);
    return out;
  }

  /** AKL B: a ground model's shadow is its coarse version's, whichever version is drawn. */
  @Test
  void theShadowIsTheCoarseVersionsEvenWhenTheFullOneIsDrawn() {
    Mesh block = FakeModelLibrary.box(9, 1, 4, 1, 1, 1);
    Map<String, ModelRaster.Kept> meshes = library(new Model3d("solid", posts(), block), new Model3d("posts", posts(), posts()));
    double h = 300; // about 110 px long: drawn full
    byte[] solid = shadowOf(meshes, "solid", h);
    byte[] apart = shadowOf(meshes, "posts", h);
    for (int i = 0; i < W * H; i++) {
      if ((apart[i] & 0xFF) > 200) { // the posts' lit tops, away from their smoothed edges
        assertThat(solid[i]).as("the full version drawn, pixel %d", i).isEqualTo(apart[i]);
      }
    }
    assertThat(darkening(solid, pixelsPerMetre(h))).as("the coarse block's shadow, not the posts'").isGreaterThan(2 * darkening(apart, pixelsPerMetre(h)));
  }

  /** AKL B: under 16 px long a ground model's shadow is its box's. */
  @Test
  void underSixteenPixelsTheShadowIsTheBoxs() {
    Map<String, ModelRaster.Kept> meshes = library(new Model3d("posts", posts(), posts()));
    double length = 9; // the posts' box, along the model
    double far = length * pixelsPerMetre(1) / 12; // about 12 px long
    double near = length * pixelsPerMetre(1) / 20; // about 20 px long
    double box = darkening(shadowOf(meshes, "posts", far), pixelsPerMetre(far));
    double two = darkening(shadowOf(meshes, "posts", near), pixelsPerMetre(near));
    assertThat(two).isPositive();
    assertThat(box).as("the box's shadow fills the ground between the posts").isGreaterThan(2 * two);
  }

  /** AKL B: a coarse model leaves out the faces turned away from the camera; a full one draws them (seen through an open model). */
  @Test
  void aCoarseModelLeavesOutTheFacesTurnedAway() {
    Pose pose = oblique(0); // looking north
    Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
    assertThat(c).isNotNull();
    for (double side : new double[] {40, 10}) { // about 146 px long, full; about 37 px, coarse
      float s = (float) side / 2;
      // at heading 90 the model's y is east and its x south: an upright square across the view in
      // the model's plane x = 0, its face turned north (−x), away from the camera
      float[] p = {0, -s, 0, 0, s, 2 * s, 0, s, 0, 0, -s, 0, 0, -s, 2 * s, 0, s, 2 * s};
      float[] col = {1, 1, 1, 1, 1, 1};
      Mesh quad = Mesh.of(p, col);
      Map<String, ModelRaster.Kept> meshes = library(new Model3d("quad", quad, quad));
      byte[] out = ground(120);
      assertThat(draw(new ModelRaster(W, H), pose, meshes, out, inAir("t1", "quad", c.lon(), c.lat(), 0, 90)).drawn()).isEqualTo(1);
      int shown = (int) centre(out, 120, false)[2] + (int) centre(out, 120, true)[2];
      if (side == 40) {
        assertThat(shown).as("full: its back face drawn").isGreaterThan(1000);
      } else {
        assertThat(shown).as("coarse: left out").isZero();
      }
    }
  }

  /** A mesh with one more triangle, tiny and 2 km to the model's right on its ground: never in the picture, but its box then reaches out of the view. */
  private static Mesh withFarTriangle(Mesh m) {
    float[] p = m.positions();
    float[] c = m.colours();
    float[] pp = Arrays.copyOf(p, p.length + 9);
    float[] far = {2000, 0, 0, 2000.5f, 0, 0, 2000, 0.5f, 0};
    System.arraycopy(far, 0, pp, p.length, 9);
    float[] cc = Arrays.copyOf(c, c.length + 3);
    return Mesh.of(pp, cc);
  }

  /**
   * Criterion 64 (AKQ A, AKR A): a model wholly in view, which skips the clipping of its triangles one
   * by one, gives the same picture as with that clipping. The same mesh with one far triangle added
   * has a box that is not wholly in view, so its triangles are clipped one by one; the far triangle
   * adds no pixel and leaves the model's length, so its version and its shadow's kind, as they were.
   * A ground model, so its shadow is compared too: drawn full straight down, and coarse at 2 km.
   */
  @Test
  void aModelWhollyInViewGivesTheSamePictureWithAndWithoutTheClippingOneByOne() {
    Mesh full = FakeModelLibrary.box(9.5, 5.4, 2.5, 0.20f, 0.26f, 0.12f);
    Mesh coarse = FakeModelLibrary.box(9.5, 5.4, 2.5, 0.6f, 0.5f, 0.3f);
    Map<String, ModelRaster.Kept> meshes = library(new Model3d("wholly", full, coarse), new Model3d("clipped", withFarTriangle(full), withFarTriangle(coarse)));
    for (Pose pose : List.of(down(500), oblique(0))) { // about 69 px long, full; about 35 px, coarse (its shadow its mesh's, over 16 px)
      Renderer.FrameCentre c = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL);
      assertThat(c).isNotNull();
      String at = "depression " + pose.pointing().depression();
      byte[] wholly = ground(120);
      byte[] clipped = ground(120);
      ModelRaster.Result a = draw(new ModelRaster(W, H), pose, meshes, wholly, onGround("t1", "wholly", c.lon(), c.lat(), 30));
      ModelRaster.Result b = draw(new ModelRaster(W, H), pose, meshes, clipped, onGround("t1", "clipped", c.lon(), c.lat(), 30));
      assertThat(a).as(at).isEqualTo(b).isNotEqualTo(ModelRaster.Result.NONE);
      assertThat(centre(wholly, 120, true)[2]).as("%s: its shadow shows", at).isGreaterThan(50);
      assertThat(wholly).as("%s: the same picture", at).isEqualTo(clipped).isNotEqualTo(ground(120));
    }
  }}
