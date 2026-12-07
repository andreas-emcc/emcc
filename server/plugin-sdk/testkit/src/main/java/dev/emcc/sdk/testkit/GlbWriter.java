package dev.emcc.sdk.testkit;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.model3d.Mesh;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * SDK 1.11.0 (CR-0059 part 1 point 8): writes a minimal valid GLB file (glTF 2.0, binary) of a
 * mesh, for {@link FakeModelLibrary#glb}. The test kit has no GLB reader (ADR-0067 point 1).
 *
 * <p>The file is in the library's file convention (ADR-0067 point 1): Y up, the front towards +Z,
 * metres. From {@link Mesh}'s frame that is X = −x, Y = z, Z = y, a rotation, so the winding stays.
 * One node, one mesh, one primitive of triangles without indices: {@code POSITION} with its bounds,
 * and {@code COLOR_0}, each triangle's colour at its three corners, on a white material.
 */
final class GlbWriter {

  private static final int MAGIC = 0x46546C67; // "glTF"
  private static final int JSON = 0x4E4F534A;
  private static final int BIN = 0x004E4942;

  private GlbWriter() {}

  static Bytes write(Mesh mesh, String name) {
    float[] p = mesh.positions();
    float[] c = mesh.colours();
    int vertices = p.length / 3;
    float[] file = new float[p.length];
    float[] min = {Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY};
    float[] max = {Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY};
    for (int v = 0; v < vertices; v++) {
      float x = p[3 * v];
      float y = p[3 * v + 1];
      float z = p[3 * v + 2];
      float[] xyz = {-x, z, y};
      for (int axis = 0; axis < 3; axis++) {
        file[3 * v + axis] = xyz[axis];
        min[axis] = Math.min(min[axis], xyz[axis]);
        max[axis] = Math.max(max[axis], xyz[axis]);
      }
    }
    int viewBytes = vertices * 3 * Float.BYTES;
    ByteBuffer bin = ByteBuffer.allocate(2 * viewBytes).order(ByteOrder.LITTLE_ENDIAN);
    for (float f : file) {
      bin.putFloat(f);
    }
    for (int v = 0; v < vertices; v++) {
      int t = v / 3;
      bin.putFloat(c[3 * t]).putFloat(c[3 * t + 1]).putFloat(c[3 * t + 2]);
    }
    String json = "{\"asset\":{\"version\":\"2.0\",\"generator\":\"emc2 test kit\"},\"scene\":0,\"scenes\":[{\"nodes\":[0]}],"
        + "\"nodes\":[{\"mesh\":0,\"name\":\"" + name + "\"}],"
        + "\"meshes\":[{\"primitives\":[{\"attributes\":{\"POSITION\":0,\"COLOR_0\":1},\"material\":0,\"mode\":4}]}],"
        + "\"materials\":[{\"pbrMetallicRoughness\":{\"baseColorFactor\":[1,1,1,1],\"metallicFactor\":0,\"roughnessFactor\":1}}],"
        + "\"buffers\":[{\"byteLength\":" + 2 * viewBytes + "}],"
        + "\"bufferViews\":[{\"buffer\":0,\"byteOffset\":0,\"byteLength\":" + viewBytes + ",\"target\":34962},"
        + "{\"buffer\":0,\"byteOffset\":" + viewBytes + ",\"byteLength\":" + viewBytes + ",\"target\":34962}],"
        + "\"accessors\":[{\"bufferView\":0,\"componentType\":5126,\"count\":" + vertices + ",\"type\":\"VEC3\","
        + "\"min\":" + array(min) + ",\"max\":" + array(max) + "},"
        + "{\"bufferView\":1,\"componentType\":5126,\"count\":" + vertices + ",\"type\":\"VEC3\"}]}";
    byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
    int jsonLength = (jsonBytes.length + 3) & ~3; // padded with spaces
    int binLength = (2 * viewBytes + 3) & ~3; // a multiple of 4 already
    int total = 12 + 8 + jsonLength + 8 + binLength;
    ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
    out.putInt(MAGIC).putInt(2).putInt(total);
    out.putInt(jsonLength).putInt(JSON).put(jsonBytes);
    for (int i = jsonBytes.length; i < jsonLength; i++) {
      out.put((byte) ' ');
    }
    out.putInt(binLength).putInt(BIN).put(bin.array());
    return Bytes.of(out.array());
  }

  private static String array(float[] v) {
    return "[" + v[0] + "," + v[1] + "," + v[2] + "]";
  }
}
