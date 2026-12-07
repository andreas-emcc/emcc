package dev.emcc.ecore.plugin.model3d;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The conversion script of the shipped models (ADR-0067 point 1, CR-0059 part 1): it turns the
 * downloaded originals into the library's one convention, run once by hand, never in a build.
 *
 * <p>Run it from the repository root with the originals' folder (see {@code server/README.md}); the
 * tests run in {@code server/ecore}, so the output path below is ECore's whatever the folder Maven
 * starts in:
 *
 * <pre>
 * mvn -f server/pom.xml -pl ecore -am test -Dtest=ConvertShippedModels -Dsurefire.failIfNoSpecifiedTests=false -Demc2.models.originals=&lt;folder&gt;
 * </pre>
 *
 * <p>It refuses an original whose SHA-256 is not the one recorded below. Each converted file is the
 * original with one node more: a root that scales the model to its real length, turns its front
 * to +Z and stands it on y = 0, centred on its footprint. The meshes, colours, textures, skins and
 * animations stay byte for byte as downloaded, and so does the BIN chunk. It writes the files into
 * {@code src/main/resources/dev/emcc/ecore/plugin/model3d/} and prints their hashes.
 */
@EnabledIfSystemProperty(named = "emc2.models.originals", matches = ".+")
class ConvertShippedModels {

  /**
   * An original: its file, its SHA-256 as downloaded (spike S12, 2026-11-24), where its front points
   * in glTF's axes, and the real length it is scaled to, metres.
   */
  record Original(String id, String sha256, String front, double length) {}

  static final List<Original> ORIGINALS = List.of(
      // Quaternius, poly.pizza/m/FA5daiyZQq, CC0
      new Original("tank", "d46acaeb563f401bfb389bd7708342f97d0cd62f9b2c6dc88f8537be8c85ed80", "-x", 9.5),
      // Quaternius, poly.pizza/m/cXw6oiFtZ8, CC0
      new Original("truck", "a5d107b5b06f8ca2d8d7e66ae6309f2e1a25cac577c5db8ebb661b3f0ca5ed8f", "+z", 7.5),
      // kazuma, poly.pizza/m/EQJ2MECUbx, CC0
      new Original("helicopter", "1eff0579e18e5a8585b4f2cdc4d234772a4285b2f93a435da545a41f42a76819", "+z", 12.0),
      // emcc's own, spikes/s12-fmv-models/make_fighter.py, CC0 1.0
      new Original("fighter", "ec7bddb4aa9aed7234ba4e0b09014d5105de1ace182e391f4f9a2699a7d576bc", "+z", 15.0));

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void convertsTheOriginals() throws Exception {
    Path in = Path.of(System.getProperty("emc2.models.originals"));
    Path out = Path.of("src/main/resources/dev/emcc/ecore/plugin/model3d");
    Files.createDirectories(out);
    for (Original o : ORIGINALS) {
      byte[] original = Files.readAllBytes(in.resolve(o.id() + ".glb"));
      assertThat(sha256(original)).as("the original %s.glb as downloaded", o.id()).isEqualTo(o.sha256());
      byte[] converted = convert(original, o.front(), o.length());
      Files.write(out.resolve(o.id() + ".glb"), converted);
      System.out.println("converted " + o.id() + ".glb: " + converted.length + " bytes, SHA-256 " + sha256(converted));
    }
  }

  /** The original with a new root node, which brings it into the library's convention. */
  static byte[] convert(byte[] original, String front, double length) throws GlbReader.Refused {
    GlbReader.Triangles t = GlbReader.read(original);
    // The rotation about Y that turns the front to +Z: -X by +90°; +Z stays.
    double[] q = switch (front) {
      case "+z" -> new double[] {0, 0, 0, 1};
      case "-x" -> new double[] {0, Math.sqrt(0.5), 0, Math.sqrt(0.5)};
      default -> throw new IllegalArgumentException("front " + front);
    };
    double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
    double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
    float[] p = t.positions();
    for (int i = 0; i < p.length; i += 3) {
      double[] r = turn(q, p[i], p[i + 1], p[i + 2]);
      for (int a = 0; a < 3; a++) {
        lo[a] = Math.min(lo[a], r[a]);
        hi[a] = Math.max(hi[a], r[a]);
      }
    }
    double s = length / (hi[2] - lo[2]);
    double[] translation = {-s * (lo[0] + hi[0]) / 2, -s * lo[1], -s * (lo[2] + hi[2]) / 2};

    ObjectNode json = (ObjectNode) GlbReader.json(original);
    ArrayNode nodes = (ArrayNode) json.get("nodes");
    int scene = json.has("scene") ? json.get("scene").intValue() : 0;
    ObjectNode sceneNode = (ObjectNode) json.get("scenes").get(scene);
    ObjectNode root = JSON.createObjectNode();
    root.put("name", "emcc convention: front +Z, metres, on y = 0, centred");
    root.set("children", sceneNode.get("nodes").deepCopy());
    root.set("translation", numbers(translation));
    root.set("rotation", numbers(q));
    root.set("scale", numbers(new double[] {s, s, s}));
    nodes.add(root);
    ArrayNode roots = JSON.createArrayNode();
    roots.add(nodes.size() - 1);
    sceneNode.set("nodes", roots);

    byte[] text = JSON.writeValueAsBytes(json);
    int padded = (text.length + 3) & ~3;
    ByteBuffer header = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
    int binAt = 20 + header.getInt(12);
    byte[] binChunk = java.util.Arrays.copyOfRange(original, binAt, original.length);
    ByteArrayOutputStream file = new ByteArrayOutputStream();
    ByteBuffer head = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN);
    head.putInt(0x46546C67).putInt(2).putInt(20 + padded + binChunk.length).putInt(padded).putInt(0x4E4F534A);
    file.writeBytes(head.array());
    file.writeBytes(text);
    file.writeBytes(" ".repeat(padded - text.length).getBytes(StandardCharsets.US_ASCII));
    file.writeBytes(binChunk);
    return file.toByteArray();
  }

  /** {@code v} turned by the unit quaternion {@code q} (x, y, z, w). */
  private static double[] turn(double[] q, double x, double y, double z) {
    double qx = q[0];
    double qy = q[1];
    double qz = q[2];
    double qw = q[3];
    double tx = 2 * (qy * z - qz * y);
    double ty = 2 * (qz * x - qx * z);
    double tz = 2 * (qx * y - qy * x);
    return new double[] {x + qw * tx + (qy * tz - qz * ty), y + qw * ty + (qz * tx - qx * tz), z + qw * tz + (qx * ty - qy * tx)};
  }

  private static JsonNode numbers(double[] values) {
    ArrayNode a = JSON.createArrayNode();
    for (double v : values) {
      a.add(v);
    }
    return a;
  }

  static String sha256(byte[] data) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
  }
}
