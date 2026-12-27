package dev.emcc.plugins.fmv.out.render;

import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.geo.LocalFrame;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Draws the tracks' 3D models into an I420 picture the {@link Renderer} has drawn (ADR-0067 point
 * 5; brief section 12 function 41; spike S12's {@code ModelRaster}), from the same pose: the same
 * {@link LocalFrame} at the camera, the same {@link Camera} axes and field of view, the same picture
 * mapping.
 *
 * <ul>
 *   <li><b>Where:</b> each model stands at its track's longitude, latitude and height, turned to its
 *       heading, in the local east, north and up at the track, exact through ECEF. The model's frame
 *       is the SDK's (CR-0059 part 1 point 5): x right, y forward, z up, so at heading h east = x ·
 *       cos h + y · sin h and north = −x · sin h + y · cos h. A ground track stands on fmv's own
 *       terrain (brief section 14 function 53): on the plane fitted to nine heights over its box,
 *       turned onto it with its heading kept ({@link Slope}); where any of the nine has no height,
 *       level at its centre's, else at the fallback's height.
 *   <li><b>Smooth edges</b> (owner AKF A): {@link #SAMPLES} samples a pixel on a rotated grid, each
 *       with its own depth and colour. A pixel's luma is the mean of its samples, the ground's in
 *       those no model covers; each 2 × 2 block's chroma the mean of its 16 samples the same way.
 *   <li><b>Hiding:</b> each triangle is clipped at {@link #NEAR} in front of the lens and filled by
 *       spans, depth-tested on 1/z between the models, sample by sample; the faces turned to the
 *       camera first, and for a coarse version only those (owner AKL B). The ground needs no depth
 *       test, and the terrain does not hide a model (ADR-0067
 *       point 9).
 *   <li><b>The light</b> (owner AKG A; brief function 41): fixed relative to the camera, {@link
 *       #LIGHT_UP} degrees up in the local east, north and up at the track, and on the ground
 *       {@link #LIGHT_RIGHT} degrees to the right of the camera's forward direction (the horizontal
 *       part of the optical axis plus the picture's up axis, defined also straight down). It lights
 *       the faces (the ambient {@code 0.45} plus the rest times the cosine to the light, the normal
 *       turned to the camera) and casts the shadows. One colour per triangle (the library's linear
 *       RGB) lit by it, then the ground's haze at the triangle's distance or the degraded camera's
 *       grey haze, with the renderer's formula and constants.
 *   <li><b>The shadow</b> of a ground track (AKF A): the coarse version (owner AKL B), or under
 *       {@link #BOX_SHADOW_PIXELS} long the model's box, projected along the light onto the
 *       model's own ground plane: the plane fitted under it, or the horizontal plane through its
 *       ground point where it stands level (function 53), so that it falls to the model's left and
 *       towards the camera. Its cover, from the same samples, overlapping triangles once, is
 *       blurred over {@link #SHADOW_BLUR} px at 1280 px wide (scaled with the width), and the ground's
 *       luma and its chroma's distance from neutral are multiplied by 1 − (1 − {@link #SHADOW}) ·
 *       cover. Drawn after the ground and before the models, not depth-tested, and not counted in
 *       the {@link Result}.
 *   <li><b>The softness</b> (owner AKT A, 2026-11-30): with the pose's model softness N above 0, the
 *       models are mixed not into the picture but into a layer of their own, colour times cover and
 *       cover, which is blurred by a box {@link #softnessBox} px wide at 1280 px (3, 3.5 and 5 px;
 *       owner AKZ A), scaled with the picture's width (so half in the degraded camera's half-size
 *       picture), the same kind of box as the shadow's soft edge, and then mixed into the picture: only
 *       near what the models covered,
 *       band by band of tiles, and a stretch the models cover whole in one colour, with the same all
 *       round within the box's reach, is written as it is. The shadows keep their own soft edge. At 0,
 *       or where the scaled box is 1 px wide or less, the models are drawn as without it.
 *   <li><b>The coarse version</b> under {@link #LOD_PIXELS} long, with a margin of {@link
 *       #LOD_MARGIN} px either side against flicker (AKF A): a track drawn coarse in the last frame
 *       changes to full only at 72 px or more, one drawn full to coarse only under 56 px; a track not
 *       drawn in the last frame takes the plain rule. <b>The collision rule:</b> no model, and no
 *       shadow, whose box, grown by {@link #NEAR}, holds the camera (S12, finding C).
 * </ul>
 *
 * The shadows, then the models, are each one pass: its triangles are projected into the picture and
 * sorted into tiles of {@link #TILE} × {@link #TILE} pixels, and each tile is filled, mixed into the
 * picture and cleared in a small sample buffer of its own, which stays in the processor's cache.
 *
 * <p>One instance per picture size, reused every frame; only its compute task uses it, and it keeps
 * the version each track was drawn in from one frame to the next.
 */
public final class ModelRaster {

  /** The near plane, metres in front of the lens; also how far a model's box is grown for the collision rule. */
  public static final double NEAR = 0.5;

  /** Below this length in the picture, in pixels, a new track's model is drawn in its coarse version. */
  public static final double LOD_PIXELS = 64;

  /**
   * The switch's margin in pixels (AKF A; the brief's starting value): a track drawn coarse in the
   * last frame changes to full at {@link #LOD_PIXELS} + this or more, one drawn full to coarse under
   * {@link #LOD_PIXELS} − this.
   */
  public static final double LOD_MARGIN = 8;

  /**
   * Samples a pixel, on a rotated grid: each in its own row and column of the pixel's 4 × 4 grid
   * (the brief's starting value; 16 would cost about four times as much, over criterion 64's frame
   * period for a model filling the frame).
   */
  public static final int SAMPLES = 4;

  /** The light's height above the horizon, degrees (AKG A). */
  public static final double LIGHT_UP = 45;

  /** How far to the right of the camera's forward direction the light is on the ground, degrees (AKG A). */
  public static final double LIGHT_RIGHT = 45;

  /** What a shadow covering a pixel whole leaves of the ground: its luma and its chroma's distance from neutral, times this. */
  public static final double SHADOW = 0.6;

  /** The shadow's soft edge: its cover blurred over this many pixels at 1280 px wide, scaled with the picture's width. */
  public static final double SHADOW_BLUR = 3;

  /** Under this length in the picture, in pixels, a ground track's shadow is its box's (owner AKL B, 2026-11-29). */
  public static final double BOX_SHADOW_PIXELS = 16;

  /** The highest model softness (owner AKT A, 2026-11-30). */
  public static final int MAX_SOFTNESS = 3;

  /**
   * The models' softness's box blur at 1280 px wide, in pixels, for a softness of 1 (Light) to {@link
   * #MAX_SOFTNESS} (Strong), scaled with the picture's width: 3, 3.5 and 5 px (owner AKZ A,
   * 2026-11-30: Light about AKT A's Medium, Medium between that and AKT A's Strong, Strong a bit
   * beyond it, as AKT A's 2, 3 and 4 px looked too little after H.264).
   *
   * @throws IllegalArgumentException for a softness outside 1 to {@link #MAX_SOFTNESS}
   */
  public static double softnessBox(int softness) {
    return switch (softness) {
      case 1 -> 3;
      case 2 -> 3.5;
      case 3 -> 5;
      default -> throw new IllegalArgumentException("a model softness's box is for 1 to " + MAX_SOFTNESS + ": " + softness);
    };
  }

  /**
   * How far beyond the near plane, in metres, every corner of a model's box must lie for its
   * triangles to skip the clipping: room for a coarse version a little outside the full one's box.
   */
  private static final double WHOLLY_MARGIN = 1;

  /** A tile's side in pixels: even, so that the 2 × 2 chroma blocks fall inside tiles. */
  static final int TILE = 64;

  /** What a face turned away from the light still gets. */
  private static final double AMBIENT = 0.45;

  /** The light's lowest sine of height in a model's own frame for a shadow: lower, it would stretch without end. */
  private static final double LIGHT_MIN_UP = 0.05;

  /** One mesh as the task keeps it: its own copies, and a normal per triangle (outward, as the faces run). */
  static final class Shape {
    final float[] xyz;
    final float[] rgb;
    final float[] normal;
    final int triangles;

    private Shape(Mesh m) {
      xyz = m.positions(); // fresh copies (CR-0059 part 1 point 5)
      rgb = m.colours();
      triangles = m.triangles();
      normal = new float[triangles * 3];
      for (int t = 0; t < triangles; t++) {
        int a = t * 9;
        double ux = xyz[a + 3] - xyz[a];
        double uy = xyz[a + 4] - xyz[a + 1];
        double uz = xyz[a + 5] - xyz[a + 2];
        double vx = xyz[a + 6] - xyz[a];
        double vy = xyz[a + 7] - xyz[a + 1];
        double vz = xyz[a + 8] - xyz[a + 2];
        double nx = uy * vz - uz * vy;
        double ny = uz * vx - ux * vz;
        double nz = ux * vy - uy * vx;
        double n = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (n > 0) {
          normal[t * 3] = (float) (nx / n);
          normal[t * 3 + 1] = (float) (ny / n);
          normal[t * 3 + 2] = (float) (nz / n);
        }
      }
    }
  }

  /** A model as the task keeps it: both meshes copied, the full one's box and its length. */
  public static final class Kept {
    final Shape full;
    final Shape coarse;
    final double minX;
    final double maxX;
    final double minY;
    final double maxY;
    final double minZ;
    final double maxZ;
    final double length;

    private Kept(Model3d m) {
      full = new Shape(m.full());
      coarse = new Shape(m.coarse());
      minX = m.full().minX();
      maxX = m.full().maxX();
      minY = m.full().minY();
      maxY = m.full().maxY();
      minZ = m.full().minZ();
      maxZ = m.full().maxZ();
      length = m.length();
    }
  }

  /**
   * The library's models, copied once (brief function 41: when the task starts, never per frame), by
   * id; empty when the library has none.
   */
  public static Map<String, Kept> copy(ModelLibrary library) {
    Map<String, Kept> kept = new HashMap<>();
    for (String id : library.ids()) {
      Model3d m = library.model(id);
      if (m != null) {
        kept.put(id, new Kept(m));
      }
    }
    return Map.copyOf(kept);
  }

  /** What a frame's models came to: how many were drawn (in the picture, not left out), and the highest of their classifications. */
  public record Result(int drawn, int rank, int classification) {
    /** No model drawn. */
    public static final Result NONE = new Result(0, -1, 0);
  }

  /**
   * The models of a frame, with what they need: for the degraded camera, which draws them into its
   * half-size picture.
   *
   * @param softness the pose's model softness, 0 (off) to {@link #MAX_SOFTNESS} (owner AKT A)
   */
  public record Scene(List<ModelPlace> places, Map<String, Kept> meshes, Terrain terrain, double flat, int softness) {
    public Scene {
      if (softness < 0 || softness > MAX_SOFTNESS) {
        throw new IllegalArgumentException("a model softness is 0 to " + MAX_SOFTNESS + ": " + softness);
      }
    }

    /** A scene drawn without softness. */
    public Scene(List<ModelPlace> places, Map<String, Kept> meshes, Terrain terrain, double flat) {
      this(places, meshes, terrain, flat, 0);
    }
  }

  /**
   * A model as this frame places it: its version, its axes and origin in the camera's frame, the
   * light in its own frame, its length in the picture, and whether its box (and its shadow's) lies
   * wholly in the view, past the near plane. Kept in a pool, reused frame after frame (owner AKL B).
   */
  private static final class Placed {
    ModelPlace place;
    Kept kept;
    Shape shape;
    boolean full;
    boolean inView;
    boolean wholly;
    boolean shadowWholly;
    double length;
    double lx;
    double ly;
    double lz;
    final double[] oc = new double[3];
    final double[] ax = new double[3];
    final double[] ay = new double[3];
    final double[] az = new double[3];
  }

  private final int width;
  private final int height;
  private final int tilesX;
  /** The frame's placed models, from a pool that grows to the most a frame has had. */
  private final List<Placed> pool = new ArrayList<>();
  private int placedCount;
  /** The model's axes in the camera's east, north and up, the light on the ground, and {@link #overlapsPicture}'s corners. */
  private final double[] mx = new double[3];
  private final double[] my = new double[3];
  private final double[] mz = new double[3];
  private final double[] across = new double[3];
  private final double[] pu = new double[4];
  private final double[] pv = new double[4];
  /** The samples' places in a pixel, from its top left corner. */
  private final double[] sampleX = {0.375, 0.875, 0.125, 0.625};
  private final double[] sampleY = {0.125, 0.375, 0.625, 0.875};
  /** One tile's samples, {@link #SAMPLES} a pixel side by side: 1/z, 0 where nothing covers it, and the colour (Y, Cb and Cr in bytes 2, 1 and 0). */
  private final float[] depth = new float[TILE * TILE * SAMPLES];
  private final int[] colour = new int[TILE * TILE * SAMPLES];
  /** A pass's triangles in the picture: x, y and 1/z of each corner, and their colour. */
  private double[] screen = new double[9 * 256];
  private int[] screenColour = new int[256];
  private int screenCount;
  /** For each tile, the pass's triangles whose box touches it, in the order they came. */
  private final int[][] bins;
  private final int[] binCount;
  /** The part of the tile the current tile's triangles covered, in the tile's pixels. */
  private int coverX0;
  private int coverY0;
  private int coverX1;
  private int coverY1;
  /** The pixels the shadows cover, and the samples covered in each (index · 8 + samples). */
  private int[] shaded = new int[256];
  private int shadedCount;
  /** The shadows' blurred cover for the whole picture, made at the first shadow, and the pixels and 2 × 2 blocks it reaches. */
  private float[] soft = new float[0];
  private int[] reached = new int[256];
  private int reachedCount;
  private boolean[] blockSeen = new boolean[0];
  /** The soft edge's weights from −{@link #blurReach} to +{@link #blurReach} pixels, adding up to 1. */
  private final double[] blurWeight;
  private final int blurReach;
  /**
   * The models' softness (owner AKT A): for each softness, the box's weights at full and at chroma
   * resolution, each {@code 2 · reach + 1} long; a softness whose full weights are one wide draws as
   * without softness.
   */
  private final double[][] softWeight = new double[MAX_SOFTNESS + 1][];
  private final double[][] softChromaWeight = new double[MAX_SOFTNESS + 1][];
  /** Whether the models' pass mixes into {@link #luma} and {@link #chroma} instead of the picture. */
  private boolean layered;
  /**
   * The models' layer, made at the first soft frame: each pixel's luma times its cover and its cover,
   * and each 2 × 2 block's Cb and Cr times its cover and its cover.
   */
  private @Nullable Layer luma;
  private @Nullable Layer chroma;
  /** Whether each track was drawn full, last frame and this one (AKF A's margin). */
  private Map<String, Boolean> fullBefore = new HashMap<>();
  private Map<String, Boolean> fullNow = new HashMap<>();
  private final double[] axes = new double[9];
  /** A ground track's fitted plane (a, b, c) and its model's turned axes (brief function 53). */
  private final double[] plane = new double[3];
  private final double[] turn = new double[9];
  private final double[] o = new double[3];
  private final double[] tri = new double[9];
  private final double[] poly = new double[3 * 4];
  private final double[] scr = new double[3 * 4];
  private final double[] corner = new double[3 * 8];
  /** sRGB of a linear value, in 1/4096 steps (an instance's: rule C2 keeps arrays out of static fields). */
  private final int[] srgb = new int[4097];

  public ModelRaster(int width, int height) {
    this.width = width;
    this.height = height;
    tilesX = (width + TILE - 1) / TILE;
    int tiles = tilesX * ((height + TILE - 1) / TILE);
    bins = new int[tiles][];
    binCount = new int[tiles];
    for (int t = 0; t < tiles; t++) {
      bins[t] = new int[8];
    }
    blurWeight = boxWeights(SHADOW_BLUR * width / 1280.0);
    blurReach = blurWeight.length / 2;
    for (int s = 1; s <= MAX_SOFTNESS; s++) {
      double b = softnessBox(s) * width / 1280.0;
      softWeight[s] = boxWeights(b);
      softChromaWeight[s] = boxWeights(b / 2); // a chroma sample is two pixels wide
    }
    for (int i = 0; i <= 4096; i++) {
      double c = i / 4096.0;
      double s = c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055;
      srgb[i] = (int) Math.round(s * 255);
    }
  }

  /**
   * Draws a scene's models, and the ground tracks' shadows, into {@code out}, an I420 picture of this
   * size.
   *
   * @return how many were drawn and the highest classification among them (function 42)
   */
  public Result draw(Pose pose, Scene scene, Renderer.Options options, byte[] out) {
    if (out.length != width * height * 3 / 2) {
      throw new IllegalArgumentException("an I420 picture of " + width + " × " + height + " is " + width * height * 3 / 2 + " bytes: " + out.length);
    }
    fullNow.clear();
    try {
      return scene.places().isEmpty() ? Result.NONE : drawPlaces(pose, scene, options, out);
    } finally {
      Map<String, Boolean> last = fullBefore; // only this frame's tracks are kept
      fullBefore = fullNow;
      fullNow = last;
    }
  }

  private Result drawPlaces(Pose pose, Scene scene, Renderer.Options options, byte[] out) {
    Pose.Platform p = pose.platform();
    LocalFrame frame = new LocalFrame(p.lon(), p.lat(), p.height());
    Camera cam = new Camera(pose);
    lightOnGround(cam, across);
    double lightLevel = Math.cos(Math.toRadians(LIGHT_UP));
    double lightUp = Math.sin(Math.toRadians(LIGHT_UP));
    placedCount = 0;
    int drawn = 0;
    int rank = -1;
    int classification = 0;
    for (ModelPlace place : scene.places()) {
      Kept m = scene.meshes().get(place.model());
      if (m == null) {
        continue; // the worker kept only tracks with a model, from the same library
      }
      double sh = Math.sin(Math.toRadians(place.heading()));
      double ch = Math.cos(Math.toRadians(place.heading()));
      // a ground track stands on the plane fitted under its box (brief function 53), else level
      boolean tilted = false;
      double h;
      if (!place.onGround()) {
        h = place.height();
      } else if (Slope.fit(scene.terrain(), place.lon(), place.lat(), sh, ch, m.minX, m.maxX, m.minY, m.maxY, plane)) {
        h = plane[0];
        tilted = plane[1] != 0 || plane[2] != 0;
      } else {
        h = Renderer.ground(scene.terrain(), scene.flat(), place.lon(), place.lat());
      }
      frame.toEnu(place.lon(), place.lat(), h, o);
      frame.axesAt(place.lon(), place.lat(), axes);
      // the model's x (right), y (forward) and z (up) in the camera's east, north and up, level
      for (int k = 0; k < 3; k++) {
        mx[k] = ch * axes[k] - sh * axes[3 + k];
        my[k] = sh * axes[k] + ch * axes[3 + k];
        mz[k] = axes[6 + k];
      }
      // the light at the track: its direction on the ground in the track's own level, LIGHT_UP up
      double hx = dot(across, mx);
      double hy = dot(across, my);
      double hn = Math.hypot(hx, hy);
      double lx = lightLevel * hx / hn;
      double ly = lightLevel * hy / hn;
      double lz = lightUp;
      if (tilted) { // the axes and the light in the turned model's own frame, so its shadow falls on the plane
        Slope.axes(plane[1], plane[2], turn);
        for (int k = 0; k < 3; k++) {
          double x = mx[k];
          double y = my[k];
          double z = mz[k];
          mx[k] = turn[0] * x + turn[1] * y + turn[2] * z;
          my[k] = turn[3] * x + turn[4] * y + turn[5] * z;
          mz[k] = turn[6] * x + turn[7] * y + turn[8] * z;
        }
        double x = lx;
        double y = ly;
        lx = turn[0] * x + turn[1] * y + turn[2] * lz;
        ly = turn[3] * x + turn[4] * y + turn[5] * lz;
        lz = turn[6] * x + turn[7] * y + turn[8] * lz;
      }
      if (placedCount == pool.size()) {
        pool.add(new Placed());
      }
      Placed pl = pool.get(placedCount);
      double[] ax = pl.ax;
      double[] ay = pl.ay;
      double[] az = pl.az;
      double[] oc = pl.oc;
      toCamera(mx, cam, ax);
      toCamera(my, cam, ay);
      toCamera(mz, cam, az);
      toCamera(o, cam, oc);
      // the camera in the model's frame: inside its box grown by NEAR, the model is not drawn
      double camX = -dot(oc, ax);
      double camY = -dot(oc, ay);
      double camZ = -dot(oc, az);
      if (camX > m.minX - NEAR && camX < m.maxX + NEAR && camY > m.minY - NEAR && camY < m.maxY + NEAR && camZ > m.minZ - NEAR && camZ < m.maxZ + NEAR) {
        continue;
      }
      double length = m.length * width / (2 * Math.max(NEAR, oc[2]) * cam.tanHalfH);
      Boolean was = fullBefore.get(place.track());
      boolean full = was == null ? length >= LOD_PIXELS : was ? length >= LOD_PIXELS - LOD_MARGIN : length >= LOD_PIXELS + LOD_MARGIN;
      boolean inView = boxInView(oc, ax, ay, az, cam, m.minX, m.maxX, m.minY, m.maxY, m.minZ, m.maxZ);
      pl.wholly = inView && wholly(cam);
      if (inView) {
        fullNow.put(place.track(), full); // only a drawn track keeps its version (brief function 41)
        drawn++;
        if (place.rank() > rank || (place.rank() == rank && place.classification() > classification)) {
          rank = place.rank();
          classification = place.classification();
        }
      }
      pl.place = place;
      pl.kept = m;
      pl.full = full;
      pl.shape = full ? m.full : m.coarse;
      pl.length = length;
      pl.inView = inView;
      pl.lx = lx;
      pl.ly = ly;
      pl.lz = lz;
      placedCount++;
    }
    // the shadows: after the ground, before the models
    for (int i = 0; i < placedCount; i++) {
      Placed pl = pool.get(i);
      if (pl.place.onGround() && pl.lz > LIGHT_MIN_UP && shadowInView(pl, cam)) {
        drawShadow(pl, cam);
      }
    }
    pass(out, true);
    soften(out);
    for (int i = 0; i < placedCount; i++) {
      Placed pl = pool.get(i);
      if (pl.inView) {
        drawShape(pl, cam, options);
      }
    }
    int s = scene.softness();
    layered = s > 0 && softWeight[s].length > 1;
    if (layered) {
      if (luma == null || chroma == null) {
        luma = new Layer(width, height, TILE, tilesX, TILE, false, 1f / SAMPLES);
        chroma = new Layer(width / 2, height / 2, TILE / 2, tilesX, TILE / 2, true, 1f / (4 * SAMPLES));
      }
      luma.start(softWeight[s]);
      chroma.start(softChromaWeight[s]);
    }
    try {
      pass(out, false);
    } finally {
      layered = false;
    }
    return drawn == 0 ? Result.NONE : new Result(drawn, rank, classification);
  }

  /**
   * The light's direction on the ground (AKG A; brief function 41), a unit vector in the camera's
   * east, north and up with no up: {@link #LIGHT_RIGHT} degrees to the right of the camera's forward
   * direction, the horizontal part of the optical axis plus the picture's up axis, which is defined
   * also when the camera looks straight down.
   */
  static void lightOnGround(Camera cam, double[] out) {
    double fx = cam.forward[0] + cam.up[0];
    double fy = cam.forward[1] + cam.up[1];
    double n = Math.hypot(fx, fy);
    if (n < 1e-9) { // only for a camera looking up into the sky: the picture's up alone
      fx = cam.up[0];
      fy = cam.up[1];
      n = Math.hypot(fx, fy);
    }
    if (n < 1e-9) {
      fx = 0;
      fy = 1;
      n = 1;
    }
    fx /= n;
    fy /= n;
    double rx = fy; // the right of forward, seen from above
    double ry = -fx;
    double turn = Math.toRadians(LIGHT_RIGHT);
    out[0] = Math.cos(turn) * fx + Math.sin(turn) * rx;
    out[1] = Math.cos(turn) * fy + Math.sin(turn) * ry;
    out[2] = 0;
  }

  /** The light, a unit vector towards it in the camera's east, north and up: {@link #lightOnGround} raised {@link #LIGHT_UP} degrees. */
  static double[] light(Camera cam) {
    double[] g = new double[3];
    lightOnGround(cam, g);
    double up = Math.toRadians(LIGHT_UP);
    return new double[] {Math.cos(up) * g[0], Math.cos(up) * g[1], Math.sin(up)};
  }

  /**
   * Draws a model's triangles. A full version draws the faces turned to the camera first, then those
   * turned away (seen through an open model, lit as their other side), which then mostly fail the
   * depth test and write nothing. A coarse version (under {@link #LOD_PIXELS} long, owner AKL B)
   * leaves the faces turned away out: they lie behind its front faces, and where a model is open the
   * hole is under a pixel at that size.
   */
  private void drawShape(Placed pl, Camera cam, Renderer.Options options) {
    Shape m = pl.shape;
    double[] oc = pl.oc;
    double[] ax = pl.ax;
    double[] ay = pl.ay;
    double[] az = pl.az;
    float[] xyz = m.xyz;
    for (int pass = 0; pass < (pl.full ? 2 : 1); pass++) {
      for (int t = 0; t < m.triangles; t++) {
        int a = t * 9;
        double n0 = m.normal[t * 3];
        double n1 = m.normal[t * 3 + 1];
        double n2 = m.normal[t * 3 + 2];
        double ncx = n0 * ax[0] + n1 * ay[0] + n2 * az[0];
        double ncy = n0 * ax[1] + n1 * ay[1] + n2 * az[1];
        double ncz = n0 * ax[2] + n1 * ay[2] + n2 * az[2];
        double vx = oc[0] + xyz[a] * ax[0] + xyz[a + 1] * ay[0] + xyz[a + 2] * az[0];
        double vy = oc[1] + xyz[a] * ax[1] + xyz[a + 1] * ay[1] + xyz[a + 2] * az[1];
        double vz = oc[2] + xyz[a] * ax[2] + xyz[a + 1] * ay[2] + xyz[a + 2] * az[2];
        boolean away = ncx * vx + ncy * vy + ncz * vz > 0;
        if (away != (pass == 1)) {
          continue;
        }
        tri[0] = vx;
        tri[1] = vy;
        tri[2] = vz;
        for (int j = 1; j < 3; j++) {
          double px = xyz[a + j * 3];
          double py = xyz[a + j * 3 + 1];
          double pz = xyz[a + j * 3 + 2];
          for (int k = 0; k < 3; k++) {
            tri[j * 3 + k] = oc[k] + px * ax[k] + py * ay[k] + pz * az[k];
          }
        }
        int nv = pl.wholly && pastNear() ? copy(tri, poly) : inFront(cam);
        if (nv < 3) {
          continue;
        }
        double lit = n0 * pl.lx + n1 * pl.ly + n2 * pl.lz;
        if (away) {
          lit = -lit; // the inside of a face seen through an open model
        }
        double k = AMBIENT + (1 - AMBIENT) * Math.max(0, lit);
        int rr = srgb(m.rgb[t * 3] * k);
        int gg = srgb(m.rgb[t * 3 + 1] * k);
        int bb = srgb(m.rgb[t * 3 + 2] * k);
        int yy = Renderer.luma(rr, gg, bb);
        int b = Renderer.cb(rr, gg, bb);
        int r = Renderer.cr(rr, gg, bb);
        double dist = Math.sqrt(sq(tri[0] + tri[3] + tri[6]) + sq(tri[1] + tri[4] + tri[7]) + sq(tri[2] + tri[5] + tri[8])) / 3;
        if (options.greyHaze() > 0) {
          double s = options.greyHaze() * -Math.expm1(-dist / Renderer.GREY_HAZE_METRES);
          yy = mix(yy, Renderer.GREY_Y, s);
          b = mix(b, Renderer.GREY_CB, s);
          r = mix(r, Renderer.GREY_CR, s);
        } else if (options.haze()) {
          double s = Math.min(dist / Renderer.HAZE_METRES, Renderer.HAZE_MAX);
          yy = mix(yy, Renderer.SKY_Y, s);
          b = mix(b, Renderer.SKY_CB, s);
          r = mix(r, Renderer.SKY_CR, s);
        }
        fan(nv, cam, (yy & 0xFF) << 16 | (b & 0xFF) << 8 | (r & 0xFF));
      }
    }
  }

  /**
   * A ground track's shadow, projected along the light onto the model's ground plane, z = 0 in its
   * own frame, which is turned onto the fitted plane where it stands on a slope (function 53; owner
   * AKL B): its coarse version's triangles, or under {@link #BOX_SHADOW_PIXELS} long its box's twelve.
   */
  private void drawShadow(Placed pl, Camera cam) {
    double[] oc = pl.oc;
    double[] ax = pl.ax;
    double[] ay = pl.ay;
    double sx = pl.lx / pl.lz;
    double sy = pl.ly / pl.lz;
    if (pl.length < BOX_SHADOW_PIXELS) {
      Kept m = pl.kept;
      for (int t = 0; t < BOX_TRIANGLES.length(); t += 3) {
        for (int j = 0; j < 3; j++) {
          int c = BOX_TRIANGLES.charAt(t + j) - '0';
          double bz = (c & 4) == 0 ? m.minZ : m.maxZ;
          shadowCorner(j, ((c & 1) == 0 ? m.minX : m.maxX) - bz * sx, ((c & 2) == 0 ? m.minY : m.maxY) - bz * sy, oc, ax, ay);
        }
        int nv = pl.shadowWholly && pastNear() ? copy(tri, poly) : inFront(cam);
        if (nv >= 3) {
          fan(nv, cam, 0);
        }
      }
      return;
    }
    Shape m = pl.kept.coarse;
    float[] xyz = m.xyz;
    for (int t = 0; t < m.triangles; t++) {
      int a = t * 9;
      for (int j = 0; j < 3; j++) {
        double pz = xyz[a + j * 3 + 2];
        shadowCorner(j, xyz[a + j * 3] - pz * sx, xyz[a + j * 3 + 1] - pz * sy, oc, ax, ay);
      }
      int nv = pl.shadowWholly && pastNear() ? copy(tri, poly) : inFront(cam);
      if (nv >= 3) {
        fan(nv, cam, 0);
      }
    }
  }

  /** A shadow's corner {@code j} of {@link #tri}: the point x, y on the model's ground plane, in the camera's frame. */
  private void shadowCorner(int j, double x, double y, double[] oc, double[] ax, double[] ay) {
    for (int k = 0; k < 3; k++) {
      tri[j * 3 + k] = oc[k] + x * ax[k] + y * ay[k];
    }
  }

  /** Whether part of a ground track's shadow lies in the picture: the box of its box's corners projected along the light, flat on the ground. */
  private boolean shadowInView(Placed pl, Camera cam) {
    Kept m = pl.kept;
    double sx = pl.lx / pl.lz;
    double sy = pl.ly / pl.lz;
    double minX = Double.MAX_VALUE;
    double maxX = -Double.MAX_VALUE;
    double minY = Double.MAX_VALUE;
    double maxY = -Double.MAX_VALUE;
    for (int c = 0; c < 8; c++) {
      double bz = (c & 4) == 0 ? m.minZ : m.maxZ;
      double bx = ((c & 1) == 0 ? m.minX : m.maxX) - bz * sx;
      double by = ((c & 2) == 0 ? m.minY : m.maxY) - bz * sy;
      minX = Math.min(minX, bx);
      maxX = Math.max(maxX, bx);
      minY = Math.min(minY, by);
      maxY = Math.max(maxY, by);
    }
    boolean in = boxInView(pl.oc, pl.ax, pl.ay, pl.az, cam, minX, maxX, minY, maxY, 0, 0);
    pl.shadowWholly = in && wholly(cam);
    return in;
  }

  /**
   * Whether the box {@link #boxInView} last looked at lies wholly in the view: every corner at least
   * {@link #WHOLLY_MARGIN} beyond the near plane and inside the picture's cone. Its triangles then need
   * no clipping or culling one by one (owner AKL B).
   */
  private boolean wholly(Camera cam) {
    for (int c = 0; c < 8; c++) {
      double x = corner[c * 3];
      double y = corner[c * 3 + 1];
      double z = corner[c * 3 + 2];
      if (z < NEAR + WHOLLY_MARGIN || Math.abs(x) > z * cam.tanHalfH || Math.abs(y) > z * cam.tanHalfV) {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether all of {@link #tri}'s corners lie past the near plane: a model wholly in view skips the
   * clipping only then, in case its coarse version reaches out of the full one's box.
   */
  private boolean pastNear() {
    return tri[2] >= NEAR && tri[5] >= NEAR && tri[8] >= NEAR;
  }

  /** {@link #tri}, a triangle in the camera's frame, culled to the view and clipped at the near plane into {@link #poly}: how many vertices, under 3 for none. */
  private int inFront(Camera cam) {
    double minZ = Math.min(tri[2], Math.min(tri[5], tri[8]));
    double maxZ = Math.max(tri[2], Math.max(tri[5], tri[8]));
    if (maxZ < NEAR || outside(tri, 3, cam.tanHalfH, 0) || outside(tri, 3, cam.tanHalfV, 1)) {
      return 0;
    }
    return minZ >= NEAR ? copy(tri, poly) : clip(tri, poly);
  }

  /** {@link #poly}'s {@code nv} vertices projected into the picture and kept, as a fan, for the pass. */
  private void fan(int nv, Camera cam, int c) {
    for (int j = 0; j < nv; j++) {
      double zz = poly[j * 3 + 2];
      scr[j * 3] = width * (poly[j * 3] / (zz * cam.tanHalfH) + 1) / 2;
      scr[j * 3 + 1] = height * (1 - poly[j * 3 + 1] / (zz * cam.tanHalfV)) / 2;
      scr[j * 3 + 2] = 1 / zz;
    }
    for (int j = 1; j + 1 < nv; j++) {
      keep(0, j, j + 1, c);
    }
  }

  /** One picture triangle of {@link #scr} kept for the pass, in the bins of the tiles its box touches. */
  private void keep(int i0, int i1, int i2, int c) {
    double ax = scr[i0 * 3];
    double ay = scr[i0 * 3 + 1];
    double bx = scr[i1 * 3];
    double by = scr[i1 * 3 + 1];
    double cx = scr[i2 * 3];
    double cy = scr[i2 * 3 + 1];
    double area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    if (area == 0 || !Double.isFinite(area)) {
      return;
    }
    int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
    int maxX = Math.min(width - 1, (int) Math.floor(Math.max(ax, Math.max(bx, cx))));
    int minY = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
    int maxY = Math.min(height - 1, (int) Math.floor(Math.max(ay, Math.max(by, cy))));
    if (minX > maxX || minY > maxY) {
      return;
    }
    int n = screenCount;
    if (n == screenColour.length) {
      screen = Arrays.copyOf(screen, screen.length * 2);
      screenColour = Arrays.copyOf(screenColour, screenColour.length * 2);
    }
    int at = n * 9;
    screen[at] = ax;
    screen[at + 1] = ay;
    screen[at + 2] = scr[i0 * 3 + 2];
    screen[at + 3] = bx;
    screen[at + 4] = by;
    screen[at + 5] = scr[i1 * 3 + 2];
    screen[at + 6] = cx;
    screen[at + 7] = cy;
    screen[at + 8] = scr[i2 * 3 + 2];
    screenColour[n] = c;
    screenCount = n + 1;
    for (int ty = minY / TILE; ty <= maxY / TILE; ty++) {
      for (int tx = minX / TILE; tx <= maxX / TILE; tx++) {
        int t = ty * tilesX + tx;
        if (binCount[t] == bins[t].length) {
          bins[t] = Arrays.copyOf(bins[t], bins[t].length * 2);
        }
        bins[t][binCount[t]++] = n;
      }
    }
  }

  /**
   * The pass's triangles into the picture, tile by tile, and then forgotten: each tile's filled into
   * its samples, then mixed into the picture and its samples cleared. The models' ({@code shadow}
   * false): each pixel's luma and each 2 × 2 block's chroma mixed with the ground's by cover. The
   * shadows' (true): their cover kept for the whole picture, for {@link #soften}.
   */
  private void pass(byte[] out, boolean shadow) {
    for (int t = 0; t < binCount.length; t++) {
      if (layered && t > 0 && t % tilesX == 0) {
        advanceLayer(out, t / tilesX * TILE, false); // a band of tiles done: its rows are blurred while in the cache
      }
      int n = binCount[t];
      if (n == 0) {
        continue;
      }
      binCount[t] = 0;
      int tx0 = t % tilesX * TILE;
      int ty0 = t / tilesX * TILE;
      int tw = Math.min(TILE, width - tx0);
      int th = Math.min(TILE, height - ty0);
      coverX0 = Integer.MAX_VALUE;
      coverY0 = Integer.MAX_VALUE;
      coverX1 = -1;
      coverY1 = -1;
      int[] bin = bins[t];
      for (int j = 0; j < n; j++) {
        fill(bin[j], tx0, ty0, tw, th, shadow);
      }
      if (coverX1 >= 0) {
        mixIn(out, tx0, ty0, shadow);
      }
    }
    if (layered) {
      advanceLayer(out, height, true);
    }
    screenCount = 0;
  }

  /** The models' layer's rows above {@code rows} are all in: blur and mix what they allow (all of it at the end). */
  private void advanceLayer(byte[] out, int rows, boolean last) {
    Layer l = java.util.Objects.requireNonNull(luma);
    Layer c = java.util.Objects.requireNonNull(chroma);
    int cbAt = width * height;
    l.advance(rows, last, out, 0, 0);
    c.advance(rows / 2, last, out, cbAt, cbAt + width / 2 * (height / 2));
  }

  /**
   * Fills a kept triangle into the tile's samples, within the tile: a model's depth-tested on 1/z
   * with its colour, a shadow's marked covered without a test.
   */
  private void fill(int i, int tx0, int ty0, int tw, int th, boolean shadow) {
    double[] s = screen;
    int at = i * 9;
    double ax = s[at];
    double ay = s[at + 1];
    double bx = s[at + 3];
    double by = s[at + 4];
    double cx = s[at + 6];
    double cy = s[at + 7];
    double area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    double top = Math.min(ay, Math.min(by, cy));
    double bottom = Math.max(ay, Math.max(by, cy));
    int minX = Math.max(tx0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
    int maxX = Math.min(tx0 + tw - 1, (int) Math.floor(Math.max(ax, Math.max(bx, cx))));
    int minY = Math.max(ty0, (int) Math.floor(top));
    int maxY = Math.min(ty0 + th - 1, (int) Math.floor(bottom));
    if (minX > maxX || minY > maxY) {
      return;
    }
    double za = s[at + 2];
    double zb = s[at + 5];
    double zc = s[at + 8];
    double inv = 1 / area;
    // each barycentric weight is linear along a row, w = (A·x + K(y)) / area, K(y) = c + g·y, and so
    // is 1/z: a sample row's span is where all three weights are ≥ 0, where a weight is 0 at x = −K / A
    double aBc = (by - cy) * inv;
    double aCa = (cy - ay) * inv;
    double aAb = (ay - by) * inv;
    double cBc = (bx * cy - by * cx) * inv;
    double cCa = (cx * ay - cy * ax) * inv;
    double cAb = (ax * by - ay * bx) * inv;
    double gBc = (cx - bx) * inv;
    double gCa = (ax - cx) * inv;
    double gAb = (bx - ax) * inv;
    double rBc = aBc == 0 ? 0 : -1 / aBc;
    double rCa = aCa == 0 ? 0 : -1 / aCa;
    double rAb = aAb == 0 ? 0 : -1 / aAb;
    double izA = aBc * za + aCa * zb + aAb * zc;
    float step = (float) izA;
    boolean any = false;
    int c = screenColour[i];
    for (int py = minY; py <= maxY; py++) {
      for (int q = 0; q < SAMPLES; q++) {
        double qx = sampleX[q];
        double qy = py + sampleY[q];
        if (qy < top || qy > bottom) {
          continue;
        }
        double kBc = cBc + gBc * qy;
        double kCa = cCa + gCa * qy;
        double kAb = cAb + gAb * qy;
        double lo = minX + qx;
        double hi = maxX + qx;
        if (aBc > 0) {
          lo = Math.max(lo, kBc * rBc);
        } else if (aBc < 0) {
          hi = Math.min(hi, kBc * rBc);
        } else if (kBc < 0) {
          continue;
        }
        if (aCa > 0) {
          lo = Math.max(lo, kCa * rCa);
        } else if (aCa < 0) {
          hi = Math.min(hi, kCa * rCa);
        } else if (kCa < 0) {
          continue;
        }
        if (aAb > 0) {
          lo = Math.max(lo, kAb * rAb);
        } else if (aAb < 0) {
          hi = Math.min(hi, kAb * rAb);
        } else if (kAb < 0) {
          continue;
        }
        int from = (int) Math.ceil(lo - qx);
        int to = (int) Math.floor(hi - qx);
        if (from > to) {
          continue;
        }
        any = true;
        int k = ((py - ty0) * TILE + from - tx0) * SAMPLES + q;
        if (shadow) {
          for (int px = from; px <= to; px++, k += SAMPLES) {
            depth[k] = 1;
          }
          continue;
        }
        float iz = (float) (izA * (from + qx) + kBc * za + kCa * zb + kAb * zc);
        for (int px = from; px <= to; px++, k += SAMPLES, iz += step) {
          if (iz > depth[k]) { // 0 where nothing covers it yet
            depth[k] = iz;
            colour[k] = c;
          }
        }
      }
    }
    if (any) {
      coverX0 = Math.min(coverX0, minX - tx0);
      coverY0 = Math.min(coverY0, minY - ty0);
      coverX1 = Math.max(coverX1, maxX - tx0);
      coverY1 = Math.max(coverY1, maxY - ty0);
    }
  }

  /**
   * The tile's covered samples into the picture, then cleared: the models' ({@code shadow} false)
   * mixed with the ground by cover, the shadows' (true) into the whole picture's cover. The chroma by whole 2 × 2
   * blocks: a tile's sides are even.
   */
  private void mixIn(byte[] out, int tx0, int ty0, boolean shadow) {
    int x0 = coverX0 & ~1;
    int x1 = coverX1 | 1;
    int y0 = coverY0 & ~1;
    int y1 = coverY1 | 1;
    if (shadow) {
      coverShadow(tx0, ty0, x0, x1, y0, y1);
    } else if (layered) {
      layerIn(tx0, ty0, x0, x1, y0, y1);
    } else {
      mixLuma(out, tx0, ty0, x0, x1, y0, y1);
      mixChroma(out, tx0, ty0, x0, x1, y0, y1);
    }
    for (int y = y0; y <= y1; y++) {
      Arrays.fill(depth, (y * TILE + x0) * SAMPLES, (y * TILE + x1 + 1) * SAMPLES, 0f);
    }
  }

  /** Each pixel's luma: its samples' mean, the ground's where nothing covers one. */
  private void mixLuma(byte[] out, int tx0, int ty0, int x0, int x1, int y0, int y1) {
    for (int y = y0; y <= y1; y++) {
      int k = (y * TILE + x0) * SAMPLES;
      int i = (ty0 + y) * width + tx0 + x0;
      for (int x = x0; x <= x1; x++, i++) {
        int m = 0;
        int sum = 0;
        for (int q = 0; q < SAMPLES; q++, k++) {
          if (depth[k] > 0) {
            m++;
            sum += (colour[k] >>> 16) & 0xFF;
          }
        }
        if (m > 0) {
          out[i] = (byte) ((sum + (out[i] & 0xFF) * (SAMPLES - m) + SAMPLES / 2) / SAMPLES);
        }
      }
    }
  }

  /** Each 2 × 2 block's chroma: its 16 samples' mean, the ground's where nothing covers one. */
  private void mixChroma(byte[] out, int tx0, int ty0, int x0, int x1, int y0, int y1) {
    int cw = width / 2;
    int cbAt = width * height;
    int crAt = cbAt + cw * (height / 2);
    int all = 4 * SAMPLES;
    for (int y = y0; y < y1; y += 2) {
      int k0 = (y * TILE + x0) * SAMPLES;
      int k1 = k0 + TILE * SAMPLES;
      int c = (ty0 + y) / 2 * cw + (tx0 + x0) / 2;
      for (int x = x0; x < x1; x += 2, c++) {
        int n = 0;
        int sb = 0;
        int sr = 0;
        for (int q = 0; q < 2 * SAMPLES; q++, k0++, k1++) {
          if (depth[k0] > 0) {
            n++;
            sb += (colour[k0] >>> 8) & 0xFF;
            sr += colour[k0] & 0xFF;
          }
          if (depth[k1] > 0) {
            n++;
            sb += (colour[k1] >>> 8) & 0xFF;
            sr += colour[k1] & 0xFF;
          }
        }
        if (n > 0) {
          out[cbAt + c] = (byte) ((sb + (out[cbAt + c] & 0xFF) * (all - n) + all / 2) / all);
          out[crAt + c] = (byte) ((sr + (out[crAt + c] & 0xFF) * (all - n) + all / 2) / all);
        }
      }
    }
  }

  /** The tile's shadow cover into the picture's list: the samples covered in each pixel, overlapping triangles once. */
  private void coverShadow(int tx0, int ty0, int x0, int x1, int y0, int y1) {
    for (int y = y0; y <= y1; y++) {
      int k = (y * TILE + x0) * SAMPLES;
      int i = (ty0 + y) * width + tx0 + x0;
      for (int x = x0; x <= x1; x++, i++) {
        int m = 0;
        for (int q = 0; q < SAMPLES; q++, k++) {
          if (depth[k] > 0) {
            m++;
          }
        }
        if (m > 0) {
          if (shadedCount == shaded.length) {
            shaded = Arrays.copyOf(shaded, shaded.length * 2);
          }
          shaded[shadedCount++] = i * 8 + m;
        }
      }
    }
  }

  /**
   * The shadows into the picture (brief function 41): their cover blurred over {@link
   * #SHADOW_BLUR} px (scaled; each covered pixel's cover spread over its neighbours by the blur's
   * weights, so the work follows the shadows' area), then each pixel's luma and each 2 × 2 block's
   * chroma distance from neutral multiplied by 1 − (1 − {@link #SHADOW}) · cover, the block's cover
   * its four pixels' mean. The luma stays at or above 16, black in the picture's range. Then the
   * cover is cleared.
   */
  private void soften(byte[] out) {
    if (shadedCount == 0) {
      return;
    }
    if (soft.length == 0) {
      soft = new float[width * height];
      blockSeen = new boolean[width / 2 * (height / 2)];
    }
    int r = blurReach;
    for (int j = 0; j < shadedCount; j++) {
      int i = shaded[j] >>> 3;
      double m = (double) (shaded[j] & 7) / SAMPLES;
      int x = i % width;
      int y = i / width;
      for (int dy = -r; dy <= r; dy++) {
        int yy = y + dy;
        if (yy < 0 || yy >= height) {
          continue;
        }
        double wy = blurWeight[dy + r] * m;
        for (int dx = -r; dx <= r; dx++) {
          int xx = x + dx;
          if (xx < 0 || xx >= width) {
            continue;
          }
          int q = yy * width + xx;
          if (soft[q] == 0) {
            if (reachedCount == reached.length) {
              reached = Arrays.copyOf(reached, reached.length * 2);
            }
            reached[reachedCount++] = q;
          }
          soft[q] += (float) (wy * blurWeight[dx + r]);
        }
      }
    }
    double dark = 1 - SHADOW;
    int cw = width / 2;
    int cbAt = width * height;
    int crAt = cbAt + cw * (height / 2);
    for (int j = 0; j < reachedCount; j++) {
      int q = reached[j];
      int g = out[q] & 0xFF;
      out[q] = (byte) Math.max(Math.min(g, 16), (int) Math.round(g * (1 - dark * Math.min(1, soft[q]))));
      int bx = q % width / 2;
      int by = q / width / 2;
      int b = by * cw + bx;
      if (blockSeen[b]) {
        continue;
      }
      blockSeen[b] = true;
      int p = by * 2 * width + bx * 2;
      double cover = Math.min(1, (soft[p] + soft[p + 1] + soft[p + width] + soft[p + width + 1]) / 4);
      double f = 1 - dark * cover;
      out[cbAt + b] = (byte) Math.round(128 + ((out[cbAt + b] & 0xFF) - 128) * f);
      out[crAt + b] = (byte) Math.round(128 + ((out[crAt + b] & 0xFF) - 128) * f);
    }
    for (int j = 0; j < reachedCount; j++) {
      int q = reached[j];
      soft[q] = 0;
      blockSeen[q / width / 2 * cw + q % width / 2] = false;
    }
    reachedCount = 0;
    shadedCount = 0;
  }

  /**
   * A box {@code b} pixels wide on whole pixels: each pixel weighs as much as the box covers of it,
   * adding up to 1, from −reach to +reach; one weight of 1 for a box 1 px wide or less.
   */
  private static double[] boxWeights(double b) {
    int reach = Math.max(0, (int) Math.ceil(b / 2 - 0.5));
    double[] w = new double[2 * reach + 1];
    if (reach == 0) {
      w[0] = 1;
      return w;
    }
    for (int d = -reach; d <= reach; d++) {
      w[d + reach] = Math.max(0, Math.min(b / 2, d + 0.5) - Math.max(-b / 2, d - 0.5)) / b;
    }
    return w;
  }

  /**
   * One plane of the models' layer (owner AKT A; brief function 41): colour times cover and the cover
   * (and for the chroma Cr times cover beside Cb), zero where no model is. The models' pass fills it
   * band by band of tiles, into a ring of rows one band and the blur's reach deep, so that it stays in
   * the processor's cache; each row is blurred down the columns and then along the row and mixed into
   * the picture as soon as the rows within the box's reach below it are in, and a row is cleared once
   * no row still to mix needs it. Only the chunks of a row (a tile's width) near what a model filled
   * are worked on. Each ring row is an array of its own, and every loop over a row runs over arrays at
   * the same index, so that the compiler can do it a few values at a time.
   */
  private static final class Layer {
    /** Rows kept beyond a band: twice the widest reach (3 px, a box 6 px wide at 1920) and room. */
    private static final int SPARE_ROWS = 8;

    private final int w;
    private final int h;
    private final int chunk;
    private final int chunks;
    private final int ring;
    final float[][] colour;
    final float[][] cover;
    final float @Nullable [][] colour2;
    /** For each ring row and chunk, whether a model put anything there; for each ring row, whether a model did. */
    private final boolean[] filled;
    private final boolean[] anyFilled;
    private final boolean[] near;
    /**
     * For each ring row and chunk a model covered whole in one colour, the sum over each pixel's
     * samples (each block's, for the chroma: Cb's sum · 65 536 + Cr's), else −1: a blur leaves such a
     * chunk, with the same around it within reach, as it is.
     */
    private final int[] flat;
    private final boolean[] fast;
    /** What turns a flat sum into its value: one over the samples a pixel (a block, for the chroma). */
    private final float flatScale;
    private final float[] accC;
    private final float[] accA;
    private final float[] accC2;
    private final float[] shifted;
    private final float[] alongC;
    private final float[] alongA;
    private final float[] alongC2;
    private float[] weight = {1};
    private int reach;
    private int mixed;
    private int cleared;

    Layer(int w, int h, int chunk, int chunks, int band, boolean two, float flatScale) {
      this.w = w;
      this.h = h;
      this.chunk = chunk;
      this.chunks = chunks;
      this.flatScale = flatScale;
      ring = band + SPARE_ROWS;
      colour = new float[ring][w];
      cover = new float[ring][w];
      colour2 = two ? new float[ring][w] : null;
      filled = new boolean[ring * chunks];
      anyFilled = new boolean[ring];
      near = new boolean[chunks];
      flat = new int[ring * chunks];
      Arrays.fill(flat, -1);
      fast = new boolean[chunks];
      accC = new float[w];
      accA = new float[w];
      accC2 = new float[w];
      shifted = new float[w];
      alongC = new float[w];
      alongA = new float[w];
      alongC2 = new float[w];
    }

    /** A frame's layer, empty, blurred by these weights. */
    void start(double[] wt) {
      weight = new float[wt.length];
      for (int i = 0; i < wt.length; i++) {
        weight[i] = (float) wt[i];
      }
      reach = wt.length / 2;
      mixed = 0;
      cleared = 0;
    }

    /** Row {@code y}'s slot in the ring. */
    int slot(int y) {
      return y % ring;
    }

    /** A model put something into row {@code y}, chunk {@code c}. */
    void mark(int y, int c) {
      int slot = y % ring;
      filled[slot * chunks + c] = true;
      anyFilled[slot] = true;
    }

    /** Row {@code y}'s chunk {@code c} is covered whole in one colour, of this sum. */
    void markFlat(int y, int c, int sum) {
      flat[y % ring * chunks + c] = sum;
    }

    /** The width of chunk {@code c} within the picture. */
    int chunkWidth(int c) {
      return Math.min(chunk, w - c * chunk);
    }

    /** Whether row {@code y}'s chunk {@code c} comes out of the blur as it is: it and its neighbours, within reach up and down, flat in one colour. */
    private boolean flatAround(int y, int c) {
      int v = flat[y % ring * chunks + c];
      if (v < 0) {
        return false;
      }
      for (int d = -reach; d <= reach; d++) {
        int line = Math.max(0, Math.min(h - 1, y + d)) % ring * chunks;
        for (int k = Math.max(0, c - 1); k <= Math.min(chunks - 1, c + 1); k++) {
          if (flat[line + k] != v) {
            return false;
          }
        }
      }
      return true;
    }

    /**
     * The rows above {@code rows} are all in: mix the rows that no later row can change into {@code out}
     * (its plane at {@code at}, and the second at {@code at2}), and clear the rows no row still to mix
     * needs; at the {@code last}, all of them.
     */
    void advance(int rows, boolean last, byte[] out, int at, int at2) {
      int in = Math.min(rows, h);
      int end = last ? h : Math.max(mixed, in - reach);
      for (int y = mixed; y < end; y++) {
        mixRow(y, out, at, at2);
      }
      mixed = end;
      int free = last ? h : Math.max(cleared, mixed - reach);
      for (int y = cleared; y < free; y++) {
        clearRow(y);
      }
      cleared = free;
    }

    /** A row blurred down the columns, then along the row, and mixed into the picture, run of chunks near a model by run. */
    private void mixRow(int y, byte[] out, int at, int at2) {
      int r = reach;
      boolean anyNear = false;
      Arrays.fill(near, false);
      for (int d = -r; d <= r; d++) {
        int slot = Math.max(0, Math.min(h - 1, y + d)) % ring;
        if (!anyFilled[slot]) {
          continue;
        }
        for (int c = 0; c < chunks; c++) {
          if (filled[slot * chunks + c]) {
            near[c] = true; // a chunk's blur reaches less than a chunk into its neighbours
            if (c > 0) {
              near[c - 1] = true;
            }
            if (c + 1 < chunks) {
              near[c + 1] = true;
            }
            anyNear = true;
          }
        }
      }
      if (!anyNear) {
        return;
      }
      for (int c = 0; c < chunks; c++) {
        fast[c] = near[c] && flatAround(y, c);
        if (fast[c]) { // covered whole: the colour alone, nothing of what lies behind
          int v = flat[y % ring * chunks + c];
          int x0 = y * w + c * chunk;
          int x1 = x0 + chunkWidth(c);
          if (colour2 == null) {
            Arrays.fill(out, at + x0, at + x1, (byte) (int) (v * flatScale + 0.5f));
          } else {
            Arrays.fill(out, at + x0, at + x1, (byte) (int) ((v >>> 16) * flatScale + 0.5f));
            Arrays.fill(out, at2 + x0, at2 + x1, (byte) (int) ((v & 0xFFFF) * flatScale + 0.5f));
          }
        }
      }
      for (int c = 0; c < chunks; c++) {
        if (!near[c] || fast[c]) {
          continue;
        }
        int c1 = c;
        while (c1 + 1 < chunks && near[c1 + 1] && !fast[c1 + 1]) {
          c1++;
        }
        mixRun(y, c * chunk, Math.min(w, (c1 + 1) * chunk) - 1, out, at, at2);
        c = c1;
      }
    }

    /**
     * Row {@code y} from {@code a} to {@code b}: down the columns over {@code a − reach} to {@code b +
     * reach} (within the picture), then along it, the picture's edges repeated; then the blurred colour
     * plus what the blurred cover leaves of what lies behind.
     */
    private void mixRun(int y, int a, int b, byte[] out, int at, int at2) {
      int r = reach;
      int lo = Math.max(0, a - r);
      int hi = Math.min(w - 1, b + r);
      float @Nullable [][] second = colour2;
      boolean first = true;
      for (int d = -r; d <= r; d++) {
        int slot = Math.max(0, Math.min(h - 1, y + d)) % ring;
        if (!anyFilled[slot]) {
          continue;
        }
        float f = weight[d + r];
        down(colour[slot], accC, lo, hi, f, first);
        down(cover[slot], accA, lo, hi, f, first);
        if (second != null) {
          down(second[slot], accC2, lo, hi, f, first);
        }
        first = false;
      }
      if (first) {
        return; // nothing within reach
      }
      int n = b - a + 1;
      along(accC, a, n, lo, hi, alongC);
      along(accA, a, n, lo, hi, alongA);
      if (second != null) {
        along(accC2, a, n, lo, hi, alongC2);
      }
      int line = at + y * w + a;
      int line2 = at2 + y * w + a;
      // colour ≤ 255 · cover, so colour + (1 − cover) · behind lies within 0 to 255 (the min keeps a rounding off it)
      for (int i = 0; i < n; i++) {
        float cov = alongA[i];
        if (cov > 0) {
          float left = 1 - Math.min(1f, cov);
          out[line + i] = (byte) Math.min(255, (int) (alongC[i] + (out[line + i] & 0xFF) * left + 0.5f));
          if (second != null) {
            out[line2 + i] = (byte) Math.min(255, (int) (alongC2[i] + (out[line2 + i] & 0xFF) * left + 0.5f));
          }
        }
      }
    }

    /** {@code acc[x]} = (or +=, after the {@code first}) {@code f} times {@code row[x]}, from {@code lo} to {@code hi}. */
    private static void down(float[] row, float[] acc, int lo, int hi, float f, boolean first) {
      if (first) {
        for (int x = lo; x <= hi; x++) {
          acc[x] = f * row[x];
        }
      } else {
        for (int x = lo; x <= hi; x++) {
          acc[x] += f * row[x];
        }
      }
    }

    /**
     * {@code into[i]} = the weights over {@code acc} from {@code a + i − reach} to {@code a + i + reach},
     * {@code acc} holding {@code lo} to {@code hi} and repeating its ends beyond them: each weight's
     * part over a copy of {@code acc} shifted to start at 0.
     */
    private void along(float[] acc, int a, int n, int lo, int hi, float[] into) {
      int r = reach;
      for (int d = 0; d <= 2 * r; d++) {
        int start = a - r + d; // shifted[i] = acc[start + i], the ends repeated
        int i0 = Math.max(0, lo - start);
        int i1 = Math.min(n, hi - start + 1);
        if (i0 > 0) {
          Arrays.fill(shifted, 0, i0, acc[lo]);
        }
        System.arraycopy(acc, start + i0, shifted, i0, i1 - i0);
        if (i1 < n) {
          Arrays.fill(shifted, i1, n, acc[hi]);
        }
        float f = weight[d];
        if (d == 0) {
          for (int i = 0; i < n; i++) {
            into[i] = f * shifted[i];
          }
        } else {
          for (int i = 0; i < n; i++) {
            into[i] += f * shifted[i];
          }
        }
      }
    }

    private void clearRow(int y) {
      int slot = y % ring;
      if (!anyFilled[slot]) {
        return;
      }
      float @Nullable [][] second = colour2;
      for (int c = 0; c < chunks; c++) {
        if (filled[slot * chunks + c]) {
          int x0 = c * chunk;
          int x1 = Math.min(w, (c + 1) * chunk);
          Arrays.fill(colour[slot], x0, x1, 0f);
          Arrays.fill(cover[slot], x0, x1, 0f);
          if (second != null) {
            Arrays.fill(second[slot], x0, x1, 0f);
          }
          filled[slot * chunks + c] = false;
          flat[slot * chunks + c] = -1;
        }
      }
      anyFilled[slot] = false;
    }
  }

  /**
   * The tile's covered samples into the models' layer, as {@link #mixLuma} and {@link #mixChroma}
   * would mix them, but kept apart from the ground: each pixel's luma times its cover (the mean over
   * its samples, 0 where none covers it) and its cover, the same for each 2 × 2 block's chroma.
   */
  private void layerIn(int tx0, int ty0, int x0, int x1, int y0, int y1) {
    Layer l = java.util.Objects.requireNonNull(luma);
    Layer ch = java.util.Objects.requireNonNull(chroma);
    float[][] crRows = java.util.Objects.requireNonNull(ch.colour2);
    int column = tx0 / TILE;
    float perSample = 1f / SAMPLES;
    float perBlock = 1f / (4 * SAMPLES);
    int[] col = colour;
    float[] dep = depth;
    // two rows at a time, 2 × 2 pixels at a time: each sample read once for the luma and the chroma
    for (int y = y0; y < y1; y += 2) {
      int top = l.slot(ty0 + y);
      int bottom = l.slot(ty0 + y + 1);
      float[] colourTop = l.colour[top];
      float[] coverTop = l.cover[top];
      float[] colourBottom = l.colour[bottom];
      float[] coverBottom = l.cover[bottom];
      int slot = ch.slot((ty0 + y) / 2);
      float[] cb = ch.colour[slot];
      float[] cr = crRows[slot];
      float[] blockCover = ch.cover[slot];
      boolean anyTop = false;
      boolean anyBottom = false;
      // whether each row (and the block row) covers its whole chunk in one colour, and that colour's sum
      boolean wholeWidth = x0 == 0 && x1 == Math.min(TILE, width - tx0) - 1;
      boolean flatTop = wholeWidth;
      boolean flatBottom = wholeWidth;
      boolean flatBlocks = wholeWidth;
      int topSum = -1;
      int bottomSum = -1;
      int blockSum = -1;
      int kt = (y * TILE + x0) * SAMPLES;
      int kb = kt + TILE * SAMPLES;
      int i = tx0 + x0;
      int c = i / 2;
      for (int x = x0; x < x1; x += 2, i += 2, c++) {
        int n = 0;
        int sb = 0;
        int sr = 0;
        for (int p = 0; p < 4; p++) { // top left, top right, bottom left, bottom right
          int k = p < 2 ? kt + p * SAMPLES : kb + (p - 2) * SAMPLES;
          int m = 0;
          int sum = 0;
          for (int q = 0; q < SAMPLES; q++) {
            if (dep[k + q] > 0) {
              int v = col[k + q];
              m++;
              sum += (v >>> 16) & 0xFF;
              sb += (v >>> 8) & 0xFF;
              sr += v & 0xFF;
            }
          }
          if (p < 2) {
            flatTop &= m == SAMPLES && (topSum < 0 || sum == topSum);
            topSum = sum;
          } else {
            flatBottom &= m == SAMPLES && (bottomSum < 0 || sum == bottomSum);
            bottomSum = sum;
          }
          if (m > 0) {
            int at = i + (p & 1);
            if (p < 2) {
              colourTop[at] = sum * perSample;
              coverTop[at] = m * perSample;
              anyTop = true;
            } else {
              colourBottom[at] = sum * perSample;
              coverBottom[at] = m * perSample;
              anyBottom = true;
            }
            n += m;
          }
        }
        int packed = sb << 16 | sr;
        flatBlocks &= n == 4 * SAMPLES && (blockSum < 0 || packed == blockSum);
        blockSum = packed;
        if (n > 0) {
          cb[c] = sb * perBlock;
          cr[c] = sr * perBlock;
          blockCover[c] = n * perBlock;
        }
        kt += 2 * SAMPLES;
        kb += 2 * SAMPLES;
      }
      if (anyTop) {
        l.mark(ty0 + y, column);
        if (flatTop) {
          l.markFlat(ty0 + y, column, topSum);
        }
      }
      if (anyBottom) {
        l.mark(ty0 + y + 1, column);
        if (flatBottom) {
          l.markFlat(ty0 + y + 1, column, bottomSum);
        }
      }
      if (anyTop || anyBottom) {
        ch.mark((ty0 + y) / 2, column);
        if (flatBlocks) {
          ch.markFlat((ty0 + y) / 2, column, blockSum);
        }
      }
    }
  }

  /**
   * Whether part of a box in a model's frame lies in the picture after clipping at the near plane
   * (function 42: "drawn", whether or not another model hides it): any of its twelve faces'
   * triangles, clipped, overlaps the picture's rectangle.
   */
  private boolean boxInView(double[] oc, double[] ax, double[] ay, double[] az, Camera cam, double minX, double maxX, double minY, double maxY,
      double minZ, double maxZ) {
    for (int c = 0; c < 8; c++) {
      double bx = (c & 1) == 0 ? minX : maxX;
      double by = (c & 2) == 0 ? minY : maxY;
      double bz = (c & 4) == 0 ? minZ : maxZ;
      for (int k = 0; k < 3; k++) {
        corner[c * 3 + k] = oc[k] + bx * ax[k] + by * ay[k] + bz * az[k];
      }
    }
    for (int t = 0; t < BOX_TRIANGLES.length(); t += 3) {
      for (int j = 0; j < 3; j++) {
        System.arraycopy(corner, (BOX_TRIANGLES.charAt(t + j) - '0') * 3, tri, j * 3, 3);
      }
      double nearest = Math.min(tri[2], Math.min(tri[5], tri[8]));
      double farthest = Math.max(tri[2], Math.max(tri[5], tri[8]));
      if (farthest < NEAR) {
        continue;
      }
      int nv = nearest >= NEAR ? copy(tri, poly) : clip(tri, poly);
      if (nv >= 3 && overlapsPicture(poly, nv, cam)) {
        return true;
      }
    }
    return false;
  }

  /** The box's six faces, two triangles each, three corners a triangle (bit 0: x, bit 1: y, bit 2: z). */
  private static final String BOX_TRIANGLES = "013032" + "467475" + "045051" + "237276" + "026064" + "157173";

  /**
   * Whether a convex polygon in front of the lens (every z ≥ {@link #NEAR}) overlaps the picture, the
   * square −1 to 1 in the normalised picture: separated neither along the square's axes nor along
   * any of the polygon's edge normals.
   */
  private boolean overlapsPicture(double[] p, int n, Camera cam) {
    double[] u = pu;
    double[] v = pv;
    double minU = Double.MAX_VALUE;
    double maxU = -Double.MAX_VALUE;
    double minV = Double.MAX_VALUE;
    double maxV = -Double.MAX_VALUE;
    for (int j = 0; j < n; j++) {
      u[j] = p[j * 3] / (p[j * 3 + 2] * cam.tanHalfH);
      v[j] = p[j * 3 + 1] / (p[j * 3 + 2] * cam.tanHalfV);
      minU = Math.min(minU, u[j]);
      maxU = Math.max(maxU, u[j]);
      minV = Math.min(minV, v[j]);
      maxV = Math.max(maxV, v[j]);
    }
    if (maxU < -1 || minU > 1 || maxV < -1 || minV > 1) {
      return false;
    }
    for (int j = 0; j < n; j++) {
      int i = (j + 1) % n;
      double nu = v[i] - v[j];
      double nv = u[j] - u[i];
      double lo = Double.MAX_VALUE;
      double hi = -Double.MAX_VALUE;
      for (int q = 0; q < n; q++) {
        double d = nu * u[q] + nv * v[q];
        lo = Math.min(lo, d);
        hi = Math.max(hi, d);
      }
      double r = Math.abs(nu) + Math.abs(nv); // the square's half-extent along the normal
      if (hi < -r || lo > r) {
        return false;
      }
    }
    return true;
  }

  /** Whether the first {@code n} vertices all lie beyond one side of the view's cone along an axis (0: x, 1: y). */
  private static boolean outside(double[] p, int n, double tan, int axis) {
    boolean beyondHigh = true;
    boolean beyondLow = true;
    for (int j = 0; j < n; j++) {
      double s = p[j * 3 + axis];
      double z = p[j * 3 + 2];
      beyondHigh &= s > z * tan;
      beyondLow &= s < -z * tan;
    }
    return beyondHigh || beyondLow;
  }

  private static int copy(double[] tri, double[] poly) {
    System.arraycopy(tri, 0, poly, 0, 9);
    return 3;
  }

  /** A triangle clipped to z ≥ {@link #NEAR}: up to four vertices. */
  private static int clip(double[] tri, double[] poly) {
    int n = 0;
    for (int j = 0; j < 3; j++) {
      int a = j * 3;
      int b = ((j + 1) % 3) * 3;
      double za = tri[a + 2];
      double zb = tri[b + 2];
      boolean inA = za >= NEAR;
      boolean inB = zb >= NEAR;
      if (inA) {
        poly[n * 3] = tri[a];
        poly[n * 3 + 1] = tri[a + 1];
        poly[n * 3 + 2] = za;
        n++;
      }
      if (inA != inB) {
        double s = (NEAR - za) / (zb - za);
        poly[n * 3] = tri[a] + (tri[b] - tri[a]) * s;
        poly[n * 3 + 1] = tri[a + 1] + (tri[b + 1] - tri[a + 1]) * s;
        poly[n * 3 + 2] = NEAR;
        n++;
      }
    }
    return n;
  }

  private static void toCamera(double[] v, Camera cam, double[] out) {
    out[0] = dot(v, cam.right);
    out[1] = dot(v, cam.up);
    out[2] = dot(v, cam.forward);
  }

  private int srgb(double lin) {
    return srgb[(int) (Math.max(0, Math.min(1, lin)) * 4096 + 0.5)];
  }

  private static int mix(int a, int b, double s) {
    return (int) Math.round(a + (b - a) * s);
  }

  private static double sq(double v) {
    return v * v;
  }

  private static double dot(double[] a, double[] b) {
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  }
}
