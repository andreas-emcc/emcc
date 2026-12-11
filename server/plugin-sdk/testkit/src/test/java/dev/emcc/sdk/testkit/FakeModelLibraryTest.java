package dev.emcc.sdk.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.compute.ComputeContext;
import dev.emcc.sdk.compute.ComputeSpec;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelLibrary;
import dev.emcc.sdk.model3d.ModelTable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** SDK 1.11.0 (CR-0059 part 1 point 8): the test kit's model library. */
class FakeModelLibraryTest {

  private static final Map<String, double[]> SIZES = Map.of(
      "tank", new double[] {9.5, 5.4, 2.5},
      "truck", new double[] {7.5, 3.9, 4.1},
      "helicopter", new double[] {12.0, 9.1, 3.6},
      "fighter", new double[] {15.0, 10.1, 4.3});

  private final FakeModelLibrary library = FakePluginContext.builder("fmv").build().models();

  @Test
  void theFourShippedModelsAreBoxesOfTheirSizes() {
    assertThat(library.ids()).containsExactly("tank", "truck", "helicopter", "fighter");
    for (String id : library.ids()) {
      Model3d m = library.model(id);
      assertThat(m).as(id).isNotNull();
      double[] size = SIZES.get(id);
      assertThat(m.length()).as(id + " length").isCloseTo(size[0], within(1e-5));
      assertThat(m.width()).as(id + " width").isCloseTo(size[1], within(1e-5));
      assertThat(m.height()).as(id + " height").isCloseTo(size[2], within(1e-5));
      assertThat(m.full().triangles()).isEqualTo(12);
      assertThat(m.coarse()).isEqualTo(m.full());
      Mesh f = m.full();
      assertThat(f.minX() + f.maxX()).as(id + " centred on x").isZero();
      assertThat(f.minY() + f.maxY()).as(id + " centred on y").isZero();
      assertThat(f.minZ()).as(id + " bottom at z = 0").isZero();
    }
    assertThat(library.model("tank").full().colours()).isNotEqualTo(library.model("truck").full().colours());
    assertThat(library.model("ship")).isNull();
  }

  @Test
  void everyFaceIsCounterClockwiseSeenFromOutside() {
    Mesh box = FakeModelLibrary.box(9.5, 5.4, 2.5, 0.2f, 0.3f, 0.1f);
    float[] p = box.positions();
    for (int t = 0; t < box.triangles(); t++) {
      double[] a = corner(p, t, 0);
      double[] b = corner(p, t, 1);
      double[] c = corner(p, t, 2);
      double[] u = {b[0] - a[0], b[1] - a[1], b[2] - a[2]};
      double[] v = {c[0] - a[0], c[1] - a[1], c[2] - a[2]};
      double[] n = {u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
      double[] out = {(a[0] + b[0] + c[0]) / 3, (a[1] + b[1] + c[1]) / 3, (a[2] + b[2] + c[2]) / 3 - 1.25};
      assertThat(n[0] * out[0] + n[1] * out[1] + n[2] * out[2]).as("triangle " + t + " faces out").isPositive();
    }
  }

  private static double[] corner(float[] p, int t, int k) {
    int i = 9 * t + 3 * k;
    return new double[] {p[i], p[i + 1], p[i + 2]};
  }

  @Test
  void forSymbolUsesTheSdksTable() {
    assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6D, "10061500001202000000", null))).isSameAs(library.model("tank"));
    assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6E, "13030100001101040000", null))).isSameAs(library.model("fighter"));
    assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6D, "10030100001101000000", null))).as("other fixed wing").isNull();
  }

  @Test
  void putReplacesOrAddsAModel() {
    Mesh small = FakeModelLibrary.box(4, 2, 1, 1, 0, 0);
    library.put(new Model3d("tank", small, small));
    assertThat(library.model("tank").length()).isCloseTo(4, within(1e-6));
    assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6D, "10061500001202000000", null)).full()).isEqualTo(small);
    library.put(new Model3d("boat", small, small));
    assertThat(library.ids()).containsExactly("tank", "truck", "helicopter", "fighter", "boat");
    assertThat(library.glb("boat")).isNotNull();
    assertThat(library.glb("ship")).isNull();
  }

  @Test
  void aModelsGlbIsAValidFileOfItsBoxInTheFileConvention() {
    Bytes glb = library.glb("truck");
    assertThat(glb).isNotNull();
    ByteBuffer b = ByteBuffer.wrap(glb.toArray()).order(ByteOrder.LITTLE_ENDIAN);
    assertThat(b.getInt()).as("magic glTF").isEqualTo(0x46546C67);
    assertThat(b.getInt()).as("version").isEqualTo(2);
    assertThat(b.getInt()).as("length").isEqualTo(glb.size());
    int jsonLength = b.getInt();
    assertThat(jsonLength % 4).isZero();
    assertThat(b.getInt()).as("JSON chunk").isEqualTo(0x4E4F534A);
    byte[] json = new byte[jsonLength];
    b.get(json);
    int binLength = b.getInt();
    assertThat(b.getInt()).as("BIN chunk").isEqualTo(0x004E4942);
    assertThat(b.remaining()).isEqualTo(binLength);
    ByteBuffer bin = b.slice().order(ByteOrder.LITTLE_ENDIAN);

    JsonObject gltf = (JsonObject) TestJson.parse(new String(json, StandardCharsets.UTF_8).strip());
    assertThat(((JsonObject) gltf.get("asset")).get("version")).isEqualTo(dev.emcc.sdk.json.JsonString.of("2.0"));
    JsonObject primitive = (JsonObject) ((JsonArray) ((JsonObject) ((JsonArray) gltf.get("meshes")).get(0)).get("primitives")).get(0);
    assertThat(primitive.get("mode")).isEqualTo(JsonNumber.of(4));
    JsonObject position = (JsonObject) ((JsonArray) gltf.get("accessors")).get(0);
    assertThat(position.get("count")).isEqualTo(JsonNumber.of(36));
    // Y up, the front towards +Z: X = -x, Y = z, Z = y.
    assertThat(floats(position.get("min"))).containsExactly(new double[] {-1.95, 0, -3.75}, within(1e-6));
    assertThat(floats(position.get("max"))).containsExactly(new double[] {1.95, 4.1, 3.75}, within(1e-6));
    assertThat(((JsonNumber) ((JsonObject) ((JsonArray) gltf.get("buffers")).get(0)).get("byteLength")).toString()).isEqualTo(Integer.toString(binLength));

    float[] p = library.model("truck").full().positions();
    float[] c = library.model("truck").full().colours();
    for (int v = 0; v < 36; v++) {
      assertThat(bin.getFloat(12 * v)).isEqualTo(-p[3 * v]);
      assertThat(bin.getFloat(12 * v + 4)).isEqualTo(p[3 * v + 2]);
      assertThat(bin.getFloat(12 * v + 8)).isEqualTo(p[3 * v + 1]);
      assertThat(bin.getFloat(36 * 12 + 12 * v)).as("COLOR_0").isEqualTo(c[3 * (v / 3)]);
    }
  }

  private static double[] floats(JsonValue array) {
    List<Double> out = new ArrayList<>();
    for (JsonValue v : ((JsonArray) array).values()) {
      out.add(Double.parseDouble(v.toString()));
    }
    return out.stream().mapToDouble(Double::doubleValue).toArray();
  }

  record Carries(Model3d model, Mesh mesh) implements Message {}

  record HoldsLibrary(ModelLibrary library) implements Message {}

  @Test
  void modelsAndMeshesTravelInMessagesAndTheLibraryDoesNot() {
    Model3d tank = library.model("tank");
    MessageCheck.requireImmutable(new Carries(tank, tank.coarse()));
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> MessageCheck.requireImmutable(new HoldsLibrary(library)))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SDK service");
  }

  record Go(int n) implements Message {}

  record Seen(String ids, boolean same) implements Message {}

  @Test
  void aComputeTaskSeesTheSameLibrary() {
    var ctx = FakePluginContext.builder("fmv").compute(1).build();
    var seen = new ArrayList<Seen>();
    var w = ctx.workers().spawn(dev.emcc.sdk.worker.WorkerSpec.of("link", Seen.class, () -> (m, wc) -> seen.add(m)));
    ModelLibrary workers = ctx.models();
    ctx.compute().start(ComputeSpec.of("camera", Go.class), () -> (ComputeContext<Go> task) -> {
      for (Go g; (g = task.take()) != null; ) {
        task.send(w, new Seen(String.join(",", task.models().ids()), task.models() == workers));
      }
    }).post(new Go(1));
    ctx.computeTask("camera").awaitIdle();
    ctx.runUntilIdle();
    assertThat(seen).containsExactly(new Seen("tank,truck,helicopter,fighter", true));
  }

  /** SDK 1.13.0 (CR-0063 part 3): an admin's rules, read before the shipped table, as ECore reads them. */
  @Test
  void anAdminsRulesAreReadBeforeTheShippedTable() {
    var library = FakePluginContext.builder("fmv").build().models();
    Mesh box = FakeModelLibrary.box(6.7, 3.1, 2.5, 0.3f, 0.3f, 0.2f);
    library.put(new Model3d("bmp-2", box, box)).rules(List.of(
        new ModelTable.Rule("10", "1205", Set.of('5', '6'), "bmp-2"),
        new ModelTable.Rule("30", "1201", "corvette")));
    var hostile = new Symbol(SymbolStandard.APP_6D, "10061000001205000000", null);
    var friend = new Symbol(SymbolStandard.APP_6D, "10031000001205000000", null);
    var ship = new Symbol(SymbolStandard.APP_6D, "10033000001201000000", null);
    assertThat(library.forSymbol(hostile)).extracting(Model3d::id).isEqualTo("bmp-2");
    assertThat(library.forSymbol(friend)).extracting(Model3d::id).isEqualTo(ModelTable.TANK);
    assertThat(library.forSymbol(ship)).as("a rule for a model the library lacks").isNull();
    assertThat(library.ids()).containsExactly("tank", "truck", "helicopter", "fighter", "bmp-2");
    library.rules(List.of());
    assertThat(library.forSymbol(hostile)).extracting(Model3d::id).isEqualTo(ModelTable.TANK);
  }

  /** SDK 1.13.0 (CR-0063 part 2): ids() as ECore's, the shipped ones first, then the others by name. */
  @Test
  void anAdminsIdsFollowTheShippedOnesByName() {
    var library = FakePluginContext.builder("fmv").build().models();
    Mesh box = FakeModelLibrary.box(5, 3, 2, 0.3f, 0.3f, 0.2f);
    library.put(new Model3d("zsu-23", box, box)).put(new Model3d("bmp-2", box, box)).put(new Model3d("tank", box, box));
    assertThat(library.ids()).containsExactly("tank", "truck", "helicopter", "fighter", "bmp-2", "zsu-23");
  }
}
