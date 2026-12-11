package dev.emcc.sdk.testkit;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import dev.emcc.sdk.model3d.ModelTable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * SDK 1.11.0 (CR-0059 part 1 point 8): the test kit's model library, from {@code
 * FakePluginContext.models()} and the fake compute context's {@code models()}, the same one.
 *
 * <pre>{@code
 * Model3d tank = ctx.models().forSymbol(new Symbol(SymbolStandard.APP_6D, "10061500001202000000", null));
 * ctx.models().put(new Model3d("tank", myMesh, myMesh));   // a test's own model
 * }</pre>
 *
 * <p><b>By default</b> the four shipped ids ({@link ModelTable#SHIPPED_IDS}). Each model's full and
 * coarse version is the same box of the model's size, length × width × height as ECore's files
 * (CR-0059 part 1 point 6), in {@link Mesh}'s frame (centred on x and y, its bottom at z = 0), one
 * colour per model ({@link #box}). Its {@link #glb} is a minimal valid GLB of the full mesh, which
 * the test kit writes in the library's file convention; the test kit has no GLB reader.
 *
 * <p><b>The table</b> is the SDK's own {@link ModelTable}, as in ECore. {@link #put} replaces or adds
 * a model, with a GLB of its full mesh; call it from the test, before the code under test runs (a
 * compute task reads the library from its own thread).
 *
 * <p><b>SDK 1.13.0 (CR-0063):</b> {@link #rules} sets an admin's rules, which {@link #forSymbol}
 * reads before the shipped table through {@link ModelTable#modelId(List, Symbol)}, as ECore does:
 *
 * <pre>{@code
 * ctx.models().put(new Model3d("bmp-2", mesh, mesh))
 *     .rules(List.of(new ModelTable.Rule("10", "1205", Set.of('6'), "bmp-2")));   // hostile armour
 * }</pre>
 */
public final class FakeModelLibrary implements ModelLibrary {

  /** The tank's box: 9.5 × 5.4 × 2.5 m. */
  private static final double[] TANK_SIZE = {9.5, 5.4, 2.5};
  /** The truck's box: 7.5 × 3.9 × 4.1 m. */
  private static final double[] TRUCK_SIZE = {7.5, 3.9, 4.1};
  /** The helicopter's box: 12.0 × 9.1 × 3.6 m. */
  private static final double[] HELICOPTER_SIZE = {12.0, 9.1, 3.6};
  /** The fighter's box: 15.0 × 10.1 × 4.3 m. */
  private static final double[] FIGHTER_SIZE = {15.0, 10.1, 4.3};

  private record Entry(Model3d model, Bytes glb) {}

  private volatile Map<String, Entry> entries = Map.of();
  private volatile List<ModelTable.Rule> rules = List.of();

  FakeModelLibrary() {
    put(boxModel(ModelTable.TANK, TANK_SIZE, 0.20f, 0.26f, 0.12f));
    put(boxModel(ModelTable.TRUCK, TRUCK_SIZE, 0.42f, 0.36f, 0.22f));
    put(boxModel(ModelTable.HELICOPTER, HELICOPTER_SIZE, 0.26f, 0.29f, 0.31f));
    put(boxModel(ModelTable.FIGHTER, FIGHTER_SIZE, 0.52f, 0.54f, 0.57f));
  }

  private static Model3d boxModel(String id, double[] size, float r, float g, float b) {
    Mesh box = box(size[0], size[1], size[2], r, g, b);
    return new Model3d(id, box, box);
  }

  /**
   * A box of 12 triangles in {@link Mesh}'s frame: {@code length} along y, {@code width} along x,
   * both centred on 0, from z = 0 to {@code height}, every face counter-clockwise seen from outside,
   * all in one colour.
   */
  public static Mesh box(double length, double width, double height, float r, float g, float b) {
    if (!(length > 0 && width > 0 && height > 0)) {
      throw new IllegalArgumentException("a box has a positive size: " + length + " × " + width + " × " + height);
    }
    float x = (float) (width / 2);
    float y = (float) (length / 2);
    float h = (float) height;
    float[][] faces = {
      {-x, -y, h, x, -y, h, x, y, h, -x, y, h}, // top
      {-x, -y, 0, -x, y, 0, x, y, 0, x, -y, 0}, // bottom
      {-x, y, 0, -x, y, h, x, y, h, x, y, 0}, // front, +y
      {-x, -y, 0, x, -y, 0, x, -y, h, -x, -y, h}, // back, -y
      {x, -y, 0, x, y, 0, x, y, h, x, -y, h}, // right, +x
      {-x, -y, 0, -x, -y, h, -x, y, h, -x, y, 0}, // left, -x
    };
    float[] positions = new float[12 * 9];
    int i = 0;
    for (float[] f : faces) {
      for (int[] t : new int[][] {{0, 1, 2}, {0, 2, 3}}) {
        for (int corner : t) {
          positions[i++] = f[3 * corner];
          positions[i++] = f[3 * corner + 1];
          positions[i++] = f[3 * corner + 2];
        }
      }
    }
    float[] colours = new float[12 * 3];
    for (int t = 0; t < 12; t++) {
      colours[3 * t] = r;
      colours[3 * t + 1] = g;
      colours[3 * t + 2] = b;
    }
    return Mesh.of(positions, colours);
  }

  /** Replaces the model with the same id, or adds it, with a GLB of its full mesh; {@link #ids} lists an added one after the shipped ids, by name. */
  public FakeModelLibrary put(Model3d model) {
    Objects.requireNonNull(model, "model");
    var next = new LinkedHashMap<>(entries);
    next.put(model.id(), new Entry(model, GlbWriter.write(model.full(), model.id())));
    entries = Collections.unmodifiableMap(next);
    return this;
  }

  /**
   * SDK 1.13.0 (CR-0063 part 3): the admin's rules, in place of any set before; read before the
   * shipped table, as ECore reads an admin's {@code models.json}. A rule naming a model the library
   * lacks gives {@code null} from {@link #forSymbol}, as in ECore. Call it from the test, before the
   * code under test runs.
   */
  public FakeModelLibrary rules(List<ModelTable.Rule> rules) {
    this.rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
    return this;
  }

  @Override
  public @Nullable Model3d forSymbol(Symbol symbol) {
    String id = ModelTable.modelId(rules, symbol);
    return id == null ? null : model(id);
  }

  @Override
  public @Nullable Model3d model(String id) {
    Entry e = entries.get(id);
    return e == null ? null : e.model();
  }

  /** As ECore's: the shipped ids in their order, then the others sorted by name (SDK 1.13.0, CR-0063). */
  @Override
  public List<String> ids() {
    List<String> ids = new ArrayList<>();
    List<String> others = new ArrayList<>();
    for (String id : entries.keySet()) {
      (ModelTable.SHIPPED_IDS.contains(id) ? ids : others).add(id);
    }
    ids.sort(java.util.Comparator.comparingInt(ModelTable.SHIPPED_IDS::indexOf));
    others.sort(null);
    ids.addAll(others);
    return List.copyOf(ids);
  }

  @Override
  public @Nullable Bytes glb(String id) {
    Entry e = entries.get(id);
    return e == null ? null : e.glb();
  }
}
