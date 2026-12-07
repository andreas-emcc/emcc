package dev.emcc.ecore.plugin.model3d;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelTable;
import dev.emcc.sdk.testkit.FakeModelLibrary;
import dev.emcc.sdk.testkit.FakePluginContext;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** ECore's GLB reader (CR-0059 part 1): what it reads, and the files it refuses. */
class GlbReaderTest {

  private static final double[] LO = {-1, 0, -2};
  private static final double[] HI = {1, 3, 2};

  private static Mesh read(byte[] glb) throws GlbReader.Refused {
    GlbReader.Triangles t = GlbReader.read(glb);
    return Mesh.of(t.positions(), t.colours());
  }

  private static void refused(byte[] glb, String why) {
    assertThatThrownBy(() -> GlbReader.read(glb)).isInstanceOf(GlbReader.Refused.class).hasMessageContaining(why);
  }

  private static void refused(Glbs.Parts parts, String why) {
    refused(Glbs.write(parts), why);
  }

  @Test
  void readsTheTestKitsBoxesAsTheTestKitDrawsThem() throws GlbReader.Refused {
    FakeModelLibrary fake = FakePluginContext.builder("reader").build().models();
    for (String id : ModelTable.SHIPPED_IDS) {
      Model3d expected = Objects.requireNonNull(fake.model(id));
      Mesh mesh = ShippedModels.model(id, Objects.requireNonNull(fake.glb(id)).toArray()).full();

      assertThat(mesh.triangles()).as(id).isEqualTo(expected.full().triangles());
      assertThat(mesh.minX()).as(id).isCloseTo(expected.full().minX(), within(1e-5f));
      assertThat(mesh.maxY()).as(id).isCloseTo(expected.full().maxY(), within(1e-5f));
      assertThat(mesh.maxZ()).as(id).isCloseTo(expected.full().maxZ(), within(1e-5f));
      assertThat(ShippedModelsTest.signedVolume(mesh)).as(id).isCloseTo(ShippedModelsTest.signedVolume(expected.full()), within(1e-3));
    }
  }

  @Test
  void readsABoxWithItsBaseColour() throws GlbReader.Refused {
    Mesh box = read(Glbs.box(LO, HI));

    assertThat(box.triangles()).isEqualTo(12);
    assertThat(box.minX()).isEqualTo(-1f);
    assertThat(box.maxY()).isEqualTo(3f);
    assertThat(box.maxZ()).isEqualTo(2f);
    assertThat(ShippedModelsTest.signedVolume(box)).isCloseTo(2 * 3 * 4, within(1e-6));
    assertThat(box.colours()).containsExactly(repeat(new float[] {0.5f, 0.25f, 1f}, 12));
  }

  @Test
  void appliesTheNodeTreesTransformsAndKeepsAMirroredFaceCounterClockwise() throws GlbReader.Refused {
    Glbs.Parts parts = Glbs.boxParts(LO, HI);
    ArrayNode nodes = (ArrayNode) parts.json().get("nodes");
    ObjectNode parent = nodes.addObject();
    parent.putArray("translation").add(10).add(0).add(0);
    parent.putArray("scale").add(-2).add(1).add(1); // a mirror
    parent.putArray("children").add(0);
    parts.json().putArray("scenes").addObject().putArray("nodes").add(1);

    Mesh box = read(Glbs.write(parts));

    assertThat(box.minX()).isEqualTo(8f);
    assertThat(box.maxX()).isEqualTo(12f);
    assertThat(ShippedModelsTest.signedVolume(box)).as("still counter-clockwise from outside").isCloseTo(4 * 3 * 4, within(1e-5));
  }

  @Test
  void aTrianglesColourIsBaseTimesVertexColourTimesTheTextureAtItsUvCentroid() throws Exception {
    Glbs.Parts parts = Glbs.boxParts(LO, HI);
    byte[] png = png(2, 1, 0xFF0000, 0xBCBCBC); // left red, right grey; 188 is about 0.5 linear
    ByteBuffer extra = ByteBuffer.allocate(8 * 16 + 8 * 8 + png.length).order(ByteOrder.LITTLE_ENDIAN);
    for (int i = 0; i < 8; i++) {
      extra.putFloat(0.5f).putFloat(1f).putFloat(1f).putFloat(1f); // COLOR_0
    }
    for (int i = 0; i < 8; i++) {
      extra.putFloat(0.75f).putFloat(0.5f); // TEXCOORD_0, in the grey half
    }
    extra.put(png);
    byte[] bin = new byte[parts.bin().length + extra.capacity() + 3 & ~3];
    System.arraycopy(parts.bin(), 0, bin, 0, parts.bin().length);
    System.arraycopy(extra.array(), 0, bin, parts.bin().length, extra.capacity());
    int at = parts.bin().length;
    ObjectNode json = parts.json();
    ((ObjectNode) json.get("buffers").get(0)).put("byteLength", bin.length);
    ArrayNode views = (ArrayNode) json.get("bufferViews");
    views.addObject().put("buffer", 0).put("byteOffset", at).put("byteLength", 128);
    views.addObject().put("buffer", 0).put("byteOffset", at + 128).put("byteLength", 64);
    views.addObject().put("buffer", 0).put("byteOffset", at + 192).put("byteLength", png.length);
    ArrayNode accessors = (ArrayNode) json.get("accessors");
    accessors.addObject().put("bufferView", 2).put("componentType", 5126).put("count", 8).put("type", "VEC4");
    accessors.addObject().put("bufferView", 3).put("componentType", 5126).put("count", 8).put("type", "VEC2");
    ObjectNode attributes = (ObjectNode) json.get("meshes").get(0).get("primitives").get(0).get("attributes");
    attributes.put("COLOR_0", 2).put("TEXCOORD_0", 3);
    json.putArray("images").addObject().put("bufferView", 4).put("mimeType", "image/png");
    json.putArray("textures").addObject().put("source", 0);
    ((ObjectNode) json.get("materials").get(0).get("pbrMetallicRoughness")).putObject("baseColorTexture").put("index", 0);

    Mesh box = read(Glbs.write(new Glbs.Parts(json, bin)));

    double grey = GlbReader.linear(188 / 255.0);
    float[] c = box.colours();
    assertThat((double) c[0]).isCloseTo(0.5 * 0.5 * grey, within(1e-6));
    assertThat((double) c[1]).isCloseTo(0.25 * grey, within(1e-6));
    assertThat((double) c[2]).isCloseTo(grey, within(1e-6));
  }

  @Test
  void refusesWhatIsNotAGlbTwoFile() {
    refused(new byte[] {1, 2, 3}, "not a GLB file");
    byte[] glb = Glbs.box(LO, HI);
    byte[] wrong = glb.clone();
    wrong[0] = 'x';
    refused(wrong, "not a GLB file");
    byte[] one = glb.clone();
    one[4] = 1;
    refused(one, "not GLB version 2");
    refused(java.util.Arrays.copyOf(glb, glb.length - 4), "is not the file's");
    refused(new byte[GlbReader.MAX_FILE_BYTES + 1], "over " + GlbReader.MAX_FILE_BYTES);
  }

  @Test
  void refusesJsonThatIsBadTooDeepOrRequiresAnExtension() {
    refused(Glbs.glb("{\"asset\": ", new byte[0]), "not valid JSON");
    refused(Glbs.glb("{\"asset\":{\"version\":\"1.0\"}}", new byte[0]), "not glTF 2");
    String deep = "[".repeat(GlbReader.MAX_JSON_NESTING + 1) + "]".repeat(GlbReader.MAX_JSON_NESTING + 1);
    refused(Glbs.glb("{\"asset\":{\"version\":\"2.0\"},\"extras\":" + deep + "}", new byte[0]), "not valid JSON");
    Glbs.Parts draco = Glbs.boxParts(LO, HI);
    draco.json().putArray("extensionsRequired").add("KHR_draco_mesh_compression");
    refused(draco, "requires extensions");
  }

  @Test
  void refusesAnotherFileAndAnythingBeyondWhatItPointsInto() {
    Glbs.Parts external = Glbs.boxParts(LO, HI);
    ((ObjectNode) external.json().get("buffers").get(0)).put("uri", "box.bin");
    refused(external, "a buffer in another file");

    Glbs.Parts longView = Glbs.boxParts(LO, HI);
    ((ObjectNode) longView.json().get("bufferViews").get(1)).put("byteLength", 1_000);
    refused(longView, "a buffer view beyond its buffer");

    Glbs.Parts longAccessor = Glbs.boxParts(LO, HI);
    ((ObjectNode) longAccessor.json().get("accessors").get(0)).put("count", 9);
    refused(longAccessor, "beyond its buffer view");

    Glbs.Parts index = Glbs.boxParts(LO, HI);
    ((ObjectNode) index.json().get("accessors").get(0)).put("count", 7);
    refused(index, "beyond the 7 vertices");

    Glbs.Parts badRef = Glbs.boxParts(LO, HI);
    ((ObjectNode) badRef.json().get("nodes").get(0)).put("mesh", 3);
    refused(badRef, "an index out of range");

    Glbs.Parts sparse = Glbs.boxParts(LO, HI);
    ((ObjectNode) sparse.json().get("accessors").get(0)).putObject("sparse").put("count", 1);
    refused(sparse, "a sparse accessor");

    Glbs.Parts odd = Glbs.boxParts(LO, HI);
    ((ObjectNode) odd.json().get("accessors").get(1)).put("count", 35);
    refused(odd, "a triangle list of 35 corners");
  }

  @Test
  void refusesANodeTreeThatLoopsOrIsTooDeep() {
    Glbs.Parts twice = Glbs.boxParts(LO, HI);
    twice.json().putArray("scenes").addObject().putArray("nodes").add(0).add(0);
    refused(twice, "reached twice");

    Glbs.Parts loop = Glbs.boxParts(LO, HI);
    ((ObjectNode) loop.json().get("nodes").get(0)).putArray("children").add(0);
    refused(loop, "reached twice");

    Glbs.Parts deep = Glbs.boxParts(LO, HI);
    ArrayNode nodes = (ArrayNode) deep.json().get("nodes");
    for (int i = 1; i <= GlbReader.MAX_NODE_DEPTH; i++) {
      nodes.addObject().putArray("children").add(i - 1);
    }
    deep.json().putArray("scenes").addObject().putArray("nodes").add(GlbReader.MAX_NODE_DEPTH);
    refused(deep, "deeper than " + GlbReader.MAX_NODE_DEPTH);
  }

  @Test
  void refusesTooManyTrianglesAPositionThatIsNotFiniteAndNoTriangles() {
    int corners = (Mesh.MAX_TRIANGLES / 2 + 1) * 3;
    Glbs.Parts many = Glbs.boxParts(LO, HI);
    byte[] bin = new byte[96 + corners * 2];
    System.arraycopy(many.bin(), 0, bin, 0, 96 + 72);
    for (int i = 96 + 72; i < bin.length; i += 6) {
      bin[i] = 0;
      bin[i + 2] = 1;
      bin[i + 4] = 2;
    }
    ((ObjectNode) many.json().get("buffers").get(0)).put("byteLength", bin.length);
    ((ObjectNode) many.json().get("bufferViews").get(1)).put("byteLength", corners * 2);
    ((ObjectNode) many.json().get("accessors").get(1)).put("count", corners);
    ArrayNode primitives = (ArrayNode) many.json().get("meshes").get(0).get("primitives");
    primitives.add(primitives.get(0).deepCopy()); // two primitives of 8 193 triangles each
    refused(new Glbs.Parts(many.json(), bin), "more than " + Mesh.MAX_TRIANGLES + " triangles");

    Glbs.Parts big = Glbs.boxParts(LO, HI);
    ((ObjectNode) big.json().get("accessors").get(1)).put("count", GlbReader.MAX_ACCESSOR_COUNT + 1);
    refused(big, "count is not a whole number from 1 to " + GlbReader.MAX_ACCESSOR_COUNT);

    Glbs.Parts nan = Glbs.boxParts(LO, HI);
    ByteBuffer.wrap(nan.bin()).order(ByteOrder.LITTLE_ENDIAN).putFloat(4, Float.NaN);
    refused(nan, "not finite");

    Glbs.Parts lines = Glbs.boxParts(LO, HI);
    ((ObjectNode) lines.json().get("meshes").get(0).get("primitives").get(0)).put("mode", 1);
    refused(lines, "no triangles");
  }

  @Test
  void refusesAnImageInAnotherFileOrTooLarge() throws Exception {
    Glbs.Parts external = Glbs.boxParts(LO, HI);
    external.json().putArray("images").addObject().put("uri", "texture.png");
    textured(external.json());
    refused(external, "an image in another file");

    byte[] png = png(GlbReader.MAX_IMAGE_SIDE + 1, 1, 0, 0);
    Glbs.Parts large = Glbs.boxParts(LO, HI);
    byte[] bin = new byte[large.bin().length + png.length + 3 & ~3];
    System.arraycopy(large.bin(), 0, bin, 0, large.bin().length);
    System.arraycopy(png, 0, bin, large.bin().length, png.length);
    ((ObjectNode) large.json().get("buffers").get(0)).put("byteLength", bin.length);
    ((ArrayNode) large.json().get("bufferViews")).addObject().put("buffer", 0).put("byteOffset", large.bin().length)
        .put("byteLength", png.length);
    large.json().putArray("images").addObject().put("bufferView", 2).put("mimeType", "image/png");
    textured(large.json());
    refused(new Glbs.Parts(large.json(), bin), "over " + GlbReader.MAX_IMAGE_SIDE);

    Glbs.Parts unused = Glbs.boxParts(LO, HI);
    unused.json().putArray("images").addObject().put("uri", "texture.png");
    assertThat(GlbReader.read(Glbs.write(unused)).count()).as("an image no material uses is never read").isEqualTo(12);
  }

  @Test
  void refusesImagesOverTheirPixelsTogetherOrWhoseDataIsAnotherFormat() throws Exception {
    byte[] png = png(2_048, 2_049, 0, 0); // one row more than 4 Mi pixels
    refused(withImage(png, "image/png"), "over " + GlbReader.MAX_IMAGE_PIXELS + " pixels together");
    refused(withImage(png(2, 2, 0, 0), "image/jpeg"), "whose data is not jpeg");
    refused(withImage(new byte[] {1, 2, 3, 4}, "image/png"), "an image that cannot be read");
  }

  /** A box whose material uses one image, its data in the BIN chunk. */
  private static Glbs.Parts withImage(byte[] data, String mimeType) {
    Glbs.Parts parts = Glbs.boxParts(LO, HI);
    byte[] bin = new byte[parts.bin().length + data.length + 3 & ~3];
    System.arraycopy(parts.bin(), 0, bin, 0, parts.bin().length);
    System.arraycopy(data, 0, bin, parts.bin().length, data.length);
    ((ObjectNode) parts.json().get("buffers").get(0)).put("byteLength", bin.length);
    ((ArrayNode) parts.json().get("bufferViews")).addObject().put("buffer", 0).put("byteOffset", parts.bin().length)
        .put("byteLength", data.length);
    parts.json().putArray("images").addObject().put("bufferView", 2).put("mimeType", mimeType);
    textured(parts.json());
    return new Glbs.Parts(parts.json(), bin);
  }

  /** Gives the box's material image 0 as its base colour texture. */
  private static void textured(ObjectNode json) {
    json.putArray("textures").addObject().put("source", 0);
    ((ObjectNode) json.get("materials").get(0).get("pbrMetallicRoughness")).putObject("baseColorTexture").put("index", 0);
  }

  @Test
  void refusesListsThatAreNotArraysAndTooMuchWork() {
    for (String list : new String[] {"nodes", "meshes", "accessors", "bufferViews", "buffers"}) {
      Glbs.Parts object = Glbs.boxParts(LO, HI);
      object.json().putObject(list).putObject("a");
      refused(object, list + " is not an array");
    }
    Glbs.Parts children = Glbs.boxParts(LO, HI);
    ((ObjectNode) children.json().get("nodes").get(0)).putObject("children").put("a", 0);
    refused(children, "children is not an array");

    Glbs.Parts primitives = Glbs.boxParts(LO, HI);
    ArrayNode list = (ArrayNode) primitives.json().get("meshes").get(0).get("primitives");
    for (int i = 0; i < GlbReader.MAX_PRIMITIVES; i++) {
      list.add(list.get(0).deepCopy());
    }
    refused(primitives, "more than " + GlbReader.MAX_PRIMITIVES + " primitives");

    // One large accessor read again by node after node, each primitive with one triangle.
    int vertices = GlbReader.MAX_ACCESSOR_COUNT;
    Glbs.Parts again = Glbs.boxParts(LO, HI);
    byte[] bin = new byte[vertices * 12 + 8];
    ObjectNode json = again.json();
    ((ObjectNode) json.get("buffers").get(0)).put("byteLength", bin.length);
    ((ObjectNode) json.get("bufferViews").get(0)).put("byteLength", vertices * 12);
    ((ObjectNode) json.get("bufferViews").get(1)).put("byteOffset", vertices * 12).put("byteLength", 6);
    ((ObjectNode) json.get("accessors").get(0)).put("count", vertices);
    ((ObjectNode) json.get("accessors").get(1)).put("count", 3);
    ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN).putShort(vertices * 12, (short) 0).putShort(vertices * 12 + 2, (short) 1)
        .putShort(vertices * 12 + 4, (short) 2);
    ArrayNode nodes = (ArrayNode) json.get("nodes");
    ArrayNode roots = json.putArray("scenes").addObject().putArray("nodes");
    roots.add(0);
    for (int i = 1; i < 8; i++) {
      nodes.addObject().put("mesh", 0);
      roots.add(i);
    }
    refused(new Glbs.Parts(json, bin), "more than " + GlbReader.MAX_ELEMENTS_READ + " accessor elements");
  }

  /** A PNG of {@code width} × {@code height}, its left half {@code left} and its right half {@code right} (RGB). */
  private static byte[] png(int width, int height, int left, int right) throws Exception {
    BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    for (int x = 0; x < width && (left != 0 || right != 0); x++) {
      for (int y = 0; y < height; y++) {
        image.setRGB(x, y, x < width / 2 ? left : right);
      }
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(image, "png", out);
    return out.toByteArray();
  }

  private static float[] repeat(float[] values, int times) {
    float[] out = new float[values.length * times];
    for (int i = 0; i < times; i++) {
      System.arraycopy(values, 0, out, i * values.length, values.length);
    }
    return out;
  }
}
