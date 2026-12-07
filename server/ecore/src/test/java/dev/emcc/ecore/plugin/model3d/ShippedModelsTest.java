package dev.emcc.ecore.plugin.model3d;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model3d.Mesh;
import dev.emcc.sdk.model3d.Model3d;
import dev.emcc.sdk.model3d.ModelTable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/** ECore's model library of the shipped models (CR-0059 part 1). */
class ShippedModelsTest {

  /** CR-0059 part 1 point 6: length × width × height, metres, to 0.1 m. */
  private static final Map<String, double[]> SIZES = Map.of(
      ModelTable.TANK, new double[] {9.5, 5.4, 2.5},
      ModelTable.TRUCK, new double[] {7.5, 3.9, 4.1},
      ModelTable.HELICOPTER, new double[] {12.0, 9.1, 3.6},
      ModelTable.FIGHTER, new double[] {15.0, 10.1, 4.3});

  /**
   * The shipped files' sizes as measured, metres (owner, 2026-11-27, in the CDA's session): the
   * lengths are the CR's, since the converter scales to them; the widths and heights follow from
   * the models, and the CR gives them rounded to 0.1 m.
   */
  private static final Map<String, double[]> MEASURED = Map.of(
      ModelTable.TANK, new double[] {9.5, 5.423, 2.483},
      ModelTable.TRUCK, new double[] {7.5, 3.866, 4.116},
      ModelTable.HELICOPTER, new double[] {12.0, 9.110, 3.588},
      ModelTable.FIGHTER, new double[] {15.0, 10.066, 4.293});

  /** The models whose faces are wound counter-clockwise from outside: all four since the ACA's fixed make_fighter.py. */
  private static final java.util.List<String> WOUND = ModelTable.SHIPPED_IDS;

  private final ShippedModels library = ShippedModels.library();

  private static Model3d model(String id) {
    return Objects.requireNonNull(ShippedModels.library().model(id), id);
  }

  @Test
  void everyShippedModelLoadsInTheTablesOrder() {
    assertThat(library.ids()).isEqualTo(ModelTable.SHIPPED_IDS);
    for (String id : ModelTable.SHIPPED_IDS) {
      assertThat(library.model(id)).as(id).isNotNull();
      assertThat(library.glb(id)).as(id).isNotNull();
    }
    assertThat(library.model("ship")).isNull();
    assertThat(library.glb("ship")).isNull();
  }

  @Test
  void eachModelsBoxIsItsMeasuredSizeWithinACentimetreAndTheCrsToItsRounding() {
    org.assertj.core.api.SoftAssertions soft = new org.assertj.core.api.SoftAssertions();
    for (String id : ModelTable.SHIPPED_IDS) {
      Model3d m = model(id);
      double[] actual = {m.length(), m.width(), m.height()};
      String[] sides = {"length", "width", "height"};
      for (int i = 0; i < 3; i++) {
        soft.assertThat(actual[i]).as("%s's %s, as measured", id, sides[i]).isCloseTo(MEASURED.get(id)[i], within(0.01));
        soft.assertThat(actual[i]).as("%s's %s, as the CR rounds it", id, sides[i]).isCloseTo(SIZES.get(id)[i], within(0.05));
      }
      soft.assertThat(m.length()).as("%s's length, the CR's", id).isCloseTo(SIZES.get(id)[0], within(0.01));
    }
    soft.assertAll();
  }

  @Test
  void eachMeshIsCentredOnItsFootprintAndStandsOnZero() {
    // The conformance review's remark 3: Mesh.of does not check it, so ECore's meshes are checked here.
    for (String id : ModelTable.SHIPPED_IDS) {
      Mesh full = model(id).full();
      assertThat((full.minX() + full.maxX()) / 2.0).as("%s centred on x = 0", id).isCloseTo(0.0, within(0.001));
      assertThat((full.minY() + full.maxY()) / 2.0).as("%s centred on y = 0", id).isCloseTo(0.0, within(0.001));
      assertThat((double) full.minZ()).as("%s's lowest point at z = 0", id).isCloseTo(0.0, within(0.001));
    }
  }

  @Test
  void eachMeshsFacesAreCounterClockwiseSeenFromOutside() {
    // A closed surface wound counter-clockwise from outside encloses a positive signed volume, and a mirrored one a negative.
    for (String id : WOUND) {
      Model3d m = model(id);
      double box = m.length() * m.width() * m.height();
      assertThat(signedVolume(m.full())).as("%s, full", id).isPositive().isLessThan(box);
      assertThat(signedVolume(m.coarse())).as("%s, coarse", id).isPositive().isLessThan(box);
    }
  }

  @Test
  void theFrontIsAlongYAndTheTopAlongZ() {
    // The length, along y (forward), is the longest side of each.
    for (String id : ModelTable.SHIPPED_IDS) {
      Model3d m = model(id);
      assertThat(m.length()).as(id).isGreaterThan(m.width());
    }
  }

  @Test
  void eachCoarseVersionIsSmallAndInsideTheFullOne() {
    for (String id : ModelTable.SHIPPED_IDS) {
      Model3d m = model(id);
      Mesh full = m.full();
      Mesh coarse = m.coarse();
      assertThat(coarse.triangles()).as(id).isPositive().isLessThanOrEqualTo(Model3d.MAX_COARSE_TRIANGLES)
          .isLessThan(full.triangles());
      assertThat(coarse.minX()).as(id).isGreaterThanOrEqualTo(full.minX());
      assertThat(coarse.maxX()).as(id).isLessThanOrEqualTo(full.maxX());
      assertThat(coarse.minY()).as(id).isGreaterThanOrEqualTo(full.minY());
      assertThat(coarse.maxY()).as(id).isLessThanOrEqualTo(full.maxY());
      assertThat(coarse.minZ()).as(id).isGreaterThanOrEqualTo(full.minZ());
      assertThat(coarse.maxZ()).as(id).isLessThanOrEqualTo(full.maxZ());
    }
  }

  @Test
  void forSymbolGivesTheTablesModelForEachRow() {
    Map<String, String> rows = Map.of(
        "10061000001205000000", ModelTable.TANK, // land unit, armour
        "10061500001201000000", ModelTable.TANK, // land equipment, armoured vehicle
        "10061500001202000000", ModelTable.TANK, // land equipment, tank
        "10061500001203000000", ModelTable.TANK, // land equipment, tank recovery vehicle
        "10061500001401000000", ModelTable.TRUCK, // land equipment, utility vehicle
        "10060100001102000000", ModelTable.HELICOPTER, // air, military rotary wing
        "10060100001202000000", ModelTable.HELICOPTER, // air, civilian rotary wing
        "10060100001101040000", ModelTable.FIGHTER, // air, fighter
        "10060100001101050000", ModelTable.FIGHTER); // air, fighter/bomber
    rows.forEach((sidc, id) -> {
      assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6D, sidc, null))).as("APP-6D %s", sidc).isSameAs(library.model(id));
      assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6E, sidc, null))).as("APP-6E %s", sidc).isSameAs(library.model(id));
    });
    assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6D, "10060100001101000000", null))).as("other fixed wing").isNull();
    assertThat(library.forSymbol(new Symbol(SymbolStandard.APP_6D, "10061500001204000000", null))).as("another land equipment").isNull();
  }

  @Test
  void glbIsTheShippedFileAsTheLibraryHoldsIt() throws IOException {
    for (String id : ModelTable.SHIPPED_IDS) {
      try (InputStream in = ShippedModels.class.getResourceAsStream(id + ".glb")) {
        assertThat(Objects.requireNonNull(library.glb(id)).toArray()).as(id).isEqualTo(Objects.requireNonNull(in).readAllBytes());
      }
    }
  }

  @Test
  void aFileThatIsRefusedOrMissingGivesNoModelAndTheOthersLoad() throws IOException {
    byte[] tank;
    try (InputStream in = ShippedModels.class.getResourceAsStream("tank.glb")) {
      tank = Objects.requireNonNull(in).readAllBytes();
    }
    ShippedModels some = ShippedModels.load(id -> switch (id) {
      case ModelTable.TANK -> tank;
      case ModelTable.TRUCK -> new byte[] {1, 2, 3};
      default -> null;
    });

    assertThat(some.ids()).containsExactly(ModelTable.TANK);
    assertThat(some.model(ModelTable.TRUCK)).isNull();
    assertThat(some.forSymbol(new Symbol(SymbolStandard.APP_6D, "10061500001401000000", null))).as("the truck's row").isNull();
  }

  @Test
  void theConverterGivesTheShippedFilesConventionAnyOriginalTurnedAndScaled() throws Exception {
    // A box as an original would come: front towards -X, in centimetres, off centre and below y = 0.
    byte[] original = Glbs.box(new double[] {-450, -20, 30}, new double[] {550, 180, 330});
    byte[] converted = ConvertShippedModels.convert(original, "-x", 9.5);
    Model3d m = ShippedModels.model("test-box", converted);

    assertThat(m.length()).isCloseTo(9.5, within(1e-4));
    assertThat(m.width()).as("300 cm scaled as the 1 000 cm length").isCloseTo(300 * 9.5 / 1000, within(1e-4));
    assertThat(m.height()).isCloseTo(200 * 9.5 / 1000, within(1e-4));
    assertThat((m.full().minY() + m.full().maxY()) / 2.0).isCloseTo(0.0, within(1e-4));
    assertThat((m.full().minX() + m.full().maxX()) / 2.0).isCloseTo(0.0, within(1e-4));
    assertThat((double) m.full().minZ()).isCloseTo(0.0, within(1e-4));
    assertThat(signedVolume(m.full())).isCloseTo(m.length() * m.width() * m.height(), within(1e-3));
    assertThat(java.util.Arrays.copyOfRange(converted, converted.length - Glbs.binChunk(original).length, converted.length))
        .as("the BIN chunk as it was").isEqualTo(Glbs.binChunk(original));
  }

  /** The signed volume a mesh encloses. */
  static double signedVolume(Mesh mesh) {
    float[] p = mesh.positions();
    double v = 0;
    for (int t = 0; t < p.length; t += 9) {
      double ax = p[t];
      double ay = p[t + 1];
      double az = p[t + 2];
      double bx = p[t + 3];
      double by = p[t + 4];
      double bz = p[t + 5];
      double cx = p[t + 6];
      double cy = p[t + 7];
      double cz = p[t + 8];
      v += ax * (by * cz - bz * cy) - ay * (bx * cz - bz * cx) + az * (bx * cy - by * cx);
    }
    return v / 6;
  }
}
