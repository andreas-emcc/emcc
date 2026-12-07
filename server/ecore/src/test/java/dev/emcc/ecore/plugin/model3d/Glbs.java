package dev.emcc.ecore.plugin.model3d;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** GLB files for the tests: a box, and the parts to change before it is written. */
final class Glbs {

  static final JsonMapper JSON = JsonMapper.builder().build();

  private Glbs() {}

  /** A file's JSON and BIN data, to change before {@link #write}. */
  record Parts(ObjectNode json, byte[] bin) {}

  /** A GLB of a JSON text and the BIN data. */
  static byte[] glb(String json, byte[] bin) {
    byte[] text = json.getBytes(StandardCharsets.UTF_8);
    int padded = (text.length + 3) & ~3;
    int binPadded = (bin.length + 3) & ~3;
    ByteBuffer b = ByteBuffer.allocate(20 + padded + 8 + binPadded).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x46546C67).putInt(2).putInt(b.capacity()).putInt(padded).putInt(0x4E4F534A);
    b.put(text);
    for (int i = text.length; i < padded; i++) {
      b.put((byte) ' ');
    }
    b.putInt(binPadded).putInt(0x004E4942);
    b.put(bin);
    return b.array();
  }

  static byte[] write(Parts parts) {
    return glb(parts.json().toString(), parts.bin());
  }

  /** The BIN chunk of a GLB, its header included. */
  static byte[] binChunk(byte[] glb) {
    int jsonLength = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN).getInt(12);
    return Arrays.copyOfRange(glb, 20 + jsonLength, glb.length);
  }

  /** A box from {@code lo} to {@code hi} in glTF's axes. */
  static byte[] box(double[] lo, double[] hi) {
    return write(boxParts(lo, hi));
  }

  /**
   * A box's parts: 8 corners (accessor 0, buffer view 0), 36 unsigned short indices (accessor 1,
   * buffer view 1) of 12 triangles counter-clockwise seen from outside, one node with the mesh, and
   * a material with the base colour (0.5, 0.25, 1).
   */
  static Parts boxParts(double[] lo, double[] hi) {
    ByteBuffer bin = ByteBuffer.allocate(8 * 12 + 36 * 2).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < 8; i++) {
      bin.putFloat((float) ((i & 1) == 0 ? lo[0] : hi[0]));
      bin.putFloat((float) ((i & 2) == 0 ? lo[1] : hi[1]));
      bin.putFloat((float) ((i & 4) == 0 ? lo[2] : hi[2]));
    }
    // Each face's four corners in turn round it; the winding is set from the outward normal below.
    int[][] faces = {{0, 2, 6, 4}, {1, 5, 7, 3}, {0, 4, 5, 1}, {2, 3, 7, 6}, {0, 1, 3, 2}, {4, 6, 7, 5}};
    for (int[] f : faces) {
      int[] t1 = {f[0], f[1], f[2]};
      int[] t2 = {f[0], f[2], f[3]};
      for (int[] t : new int[][] {t1, t2}) {
        if (!outward(t, lo, hi)) {
          int swap = t[1];
          t[1] = t[2];
          t[2] = swap;
        }
        for (int v : t) {
          bin.putShort((short) v);
        }
      }
    }
    ObjectNode json = JSON.createObjectNode();
    json.putObject("asset").put("version", "2.0");
    json.put("scene", 0);
    json.putArray("scenes").addObject().putArray("nodes").add(0);
    json.putArray("nodes").addObject().put("mesh", 0);
    ObjectNode primitive = json.putArray("meshes").addObject().putArray("primitives").addObject();
    primitive.putObject("attributes").put("POSITION", 0);
    primitive.put("indices", 1);
    primitive.put("material", 0);
    ArrayNode base = json.putArray("materials").addObject().putObject("pbrMetallicRoughness").putArray("baseColorFactor");
    base.add(0.5).add(0.25).add(1.0).add(1.0);
    json.putArray("buffers").addObject().put("byteLength", bin.capacity());
    ArrayNode views = json.putArray("bufferViews");
    views.addObject().put("buffer", 0).put("byteOffset", 0).put("byteLength", 96);
    views.addObject().put("buffer", 0).put("byteOffset", 96).put("byteLength", 72);
    ArrayNode accessors = json.putArray("accessors");
    accessors.addObject().put("bufferView", 0).put("componentType", 5126).put("count", 8).put("type", "VEC3");
    accessors.addObject().put("bufferView", 1).put("componentType", 5123).put("count", 36).put("type", "SCALAR");
    return new Parts(json, bin.array());
  }

  private static boolean outward(int[] t, double[] lo, double[] hi) {
    double[][] p = new double[3][];
    for (int j = 0; j < 3; j++) {
      int i = t[j];
      p[j] = new double[] {(i & 1) == 0 ? lo[0] : hi[0], (i & 2) == 0 ? lo[1] : hi[1], (i & 4) == 0 ? lo[2] : hi[2]};
    }
    double[] u = {p[1][0] - p[0][0], p[1][1] - p[0][1], p[1][2] - p[0][2]};
    double[] v = {p[2][0] - p[0][0], p[2][1] - p[0][1], p[2][2] - p[0][2]};
    double[] n = {u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
    double dot = 0;
    for (int a = 0; a < 3; a++) {
      dot += n[a] * ((p[0][a] + p[1][a] + p[2][a]) / 3 - (lo[a] + hi[a]) / 2);
    }
    return dot > 0;
  }
}
