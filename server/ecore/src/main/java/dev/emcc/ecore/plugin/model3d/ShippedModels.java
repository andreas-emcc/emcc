package dev.emcc.ecore.plugin.model3d;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import dev.emcc.sdk.model3d.ModelTable;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ECore's model library (ADR-0067 point 1, CR-0059 part 1): the shipped models, read once from
 * ECore's resources, and afterwards a look-up in memory that never reads a file or blocks.
 *
 * <p><b>The files</b> are {@code tank.glb}, {@code truck.glb}, {@code helicopter.glb} and {@code
 * fighter.glb} beside this class, in ADR-0067 point 1's one convention (Y up, the front towards +Z,
 * metres, standing on y = 0 and centred on the footprint). The converter in ECore's tests ({@code
 * ConvertShippedModels}) made them from the downloaded originals, whose hashes it holds; {@code
 * server/README.md} says how.
 *
 * <p><b>The meshes</b> are in {@link Mesh}'s frame: x = −X, y = Z, z = Y, a rotation, so the winding
 * stays. The coarse version is the full one by vertex clustering on a grid of {@value
 * #COARSE_CELLS} cells along the model's length (spike S12's), each cell's corners moved to their
 * mean, with fewer cells while it has more than {@link Model3d#MAX_COARSE_TRIANGLES} triangles.
 *
 * <p>Every value is immutable, so the library may be used from any worker or compute task. A file
 * that fails to load gives no model, and is logged when the library is read.
 */
public final class ShippedModels implements ModelLibrary {

  private static final Logger LOG = LoggerFactory.getLogger(ShippedModels.class);

  /** The coarse version's grid: this many cells along the model's length, at most. */
  static final int COARSE_CELLS = 20;

  private record Entry(Model3d model, Bytes glb) {}

  private final Map<String, Entry> models;
  private final List<String> ids;

  private ShippedModels(Map<String, Entry> models) {
    this.models = Map.copyOf(models);
    this.ids = List.copyOf(models.keySet());
  }

  /**
   * The shipped models, read once in the JVM, at the first call: at ECore's start, when it builds the
   * plugin host's services, before any plugin starts.
   */
  public static ShippedModels library() {
    return Holder.LIBRARY;
  }

  private static final class Holder {
    static final ShippedModels LIBRARY = loadAndLog();

    private static ShippedModels loadAndLog() {
      ShippedModels library = load(ShippedModels::resource);
      LOG.info("3D models: {}", library.ids());
      return library;
    }
  }

  /** The models of {@link ModelTable#SHIPPED_IDS}, in that order, from {@code files} (tests); a file that is missing or refused is left out and logged. */
  static ShippedModels load(Function<String, byte @Nullable []> files) {
    Map<String, Entry> loaded = new LinkedHashMap<>();
    for (String id : ModelTable.SHIPPED_IDS) {
      byte @Nullable [] glb = files.apply(id);
      if (glb == null) {
        LOG.error("The shipped 3D model {} is missing; it is left out", id);
        continue;
      }
      try {
        loaded.put(id, new Entry(model(id, glb), Bytes.of(glb)));
      } catch (GlbReader.Refused | RuntimeException e) {
        LOG.error("The shipped 3D model {} did not load and is left out: {}", id, e.toString());
      }
    }
    return new ShippedModels(loaded);
  }

  private static byte @Nullable [] resource(String id) {
    try (InputStream in = ShippedModels.class.getResourceAsStream(id + ".glb")) {
      return in == null ? null : in.readNBytes(GlbReader.MAX_FILE_BYTES + 1);
    } catch (IOException e) {
      LOG.error("The shipped 3D model {} could not be read: {}", id, e.toString());
      return null;
    }
  }

  /** A model from its GLB file in the library's convention. */
  static Model3d model(String id, byte[] glb) throws GlbReader.Refused {
    GlbReader.Triangles t = GlbReader.read(glb);
    Mesh full = Mesh.of(meshFrame(t.positions()), t.colours());
    return new Model3d(id, full, coarse(full));
  }

  /** glTF's axes (Y up, the front towards +Z) to the mesh's: x = −X, y = Z, z = Y. */
  static float[] meshFrame(float[] gltf) {
    float[] p = new float[gltf.length];
    for (int i = 0; i < gltf.length; i += 3) {
      p[i] = -gltf[i];
      p[i + 1] = gltf[i + 2];
      p[i + 2] = gltf[i + 1];
    }
    return p;
  }

  /** The coarse version: vertex clustering, coarser until it has at most {@link Model3d#MAX_COARSE_TRIANGLES} triangles. */
  static Mesh coarse(Mesh full) {
    double length = (double) full.maxY() - full.minY();
    float[] p = full.positions();
    float[] c = full.colours();
    for (int cells = COARSE_CELLS; cells >= 1; cells--) {
      Mesh m = length > 0 ? cluster(p, c, length / cells) : null;
      if (m != null && m.triangles() <= Model3d.MAX_COARSE_TRIANGLES) {
        return m;
      }
    }
    if (full.triangles() <= Model3d.MAX_COARSE_TRIANGLES) {
      return full;
    }
    throw new IllegalArgumentException("no coarse version of at most " + Model3d.MAX_COARSE_TRIANGLES + " triangles");
  }

  /** A cell index's range on each axis: 21 bits, centred on 0. */
  private static final long CELL_RANGE = 1L << 20;

  /** One clustering on cubes of {@code cell} metres, or null when every triangle collapses or the mesh is too large for its keys. */
  private static @Nullable Mesh cluster(float[] p, float[] c, double cell) {
    for (float v : p) {
      if (Math.abs(v / cell) >= CELL_RANGE - 1) {
        return null;
      }
    }
    int corners = p.length / 3;
    long[] keys = new long[corners];
    Map<Long, double[]> sums = new HashMap<>();
    for (int v = 0; v < corners; v++) {
      long key = 0;
      for (int axis = 0; axis < 3; axis++) {
        long k = (long) Math.floor(p[v * 3 + axis] / cell) + CELL_RANGE;
        key = key << 21 | (k & 0x1FFFFF);
      }
      keys[v] = key;
      double[] s = sums.computeIfAbsent(key, k -> new double[4]);
      s[0] += p[v * 3];
      s[1] += p[v * 3 + 1];
      s[2] += p[v * 3 + 2];
      s[3]++;
    }
    Set<List<Long>> seen = new HashSet<>();
    List<float[]> kept = new ArrayList<>();
    List<float[]> keptColours = new ArrayList<>();
    for (int t = 0; t < corners / 3; t++) {
      long a = keys[t * 3];
      long b = keys[t * 3 + 1];
      long d = keys[t * 3 + 2];
      if (a == b || b == d || a == d) {
        continue;
      }
      long[] sorted = {a, b, d};
      Arrays.sort(sorted);
      if (!seen.add(List.of(sorted[0], sorted[1], sorted[2]))) {
        continue;
      }
      float[] tri = new float[9];
      long[] corner = {a, b, d};
      for (int j = 0; j < 3; j++) {
        double[] s = Objects.requireNonNull(sums.get(corner[j]));
        tri[j * 3] = (float) (s[0] / s[3]);
        tri[j * 3 + 1] = (float) (s[1] / s[3]);
        tri[j * 3 + 2] = (float) (s[2] / s[3]);
      }
      kept.add(tri);
      keptColours.add(new float[] {c[t * 3], c[t * 3 + 1], c[t * 3 + 2]});
    }
    if (kept.isEmpty()) {
      return null;
    }
    float[] positions = new float[kept.size() * 9];
    float[] colours = new float[kept.size() * 3];
    for (int i = 0; i < kept.size(); i++) {
      System.arraycopy(kept.get(i), 0, positions, i * 9, 9);
      System.arraycopy(keptColours.get(i), 0, colours, i * 3, 3);
    }
    return Mesh.of(positions, colours);
  }

  @Override
  public @Nullable Model3d forSymbol(Symbol symbol) {
    String id = ModelTable.modelId(Objects.requireNonNull(symbol, "symbol"));
    return id == null ? null : model(id);
  }

  @Override
  public @Nullable Model3d model(String id) {
    Entry e = models.get(Objects.requireNonNull(id, "id"));
    return e == null ? null : e.model();
  }

  @Override
  public List<String> ids() {
    return ids;
  }

  @Override
  public @Nullable Bytes glb(String id) {
    Entry e = models.get(Objects.requireNonNull(id, "id"));
    return e == null ? null : e.glb();
  }

  @Override
  public String toString() {
    return "ShippedModels" + ids;
  }
}
