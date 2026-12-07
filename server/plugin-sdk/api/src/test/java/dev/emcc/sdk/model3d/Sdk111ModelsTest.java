package dev.emcc.sdk.model3d;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.compute.ComputeContext;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** SDK 1.11.0 (CR-0059 parts 1 and 2): the model library's types and the shipped table. */
class Sdk111ModelsTest {

  /** One triangle, counter-clockwise seen from +z. */
  private static final float[] TRIANGLE = {0, 0, 0, 1, 0, 0, 0, 1, 0};

  private static final float[] GREY = {0.5f, 0.5f, 0.5f};

  private static Mesh triangles(int n) {
    float[] p = new float[9 * n];
    float[] c = new float[3 * n];
    for (int t = 0; t < n; t++) {
      System.arraycopy(TRIANGLE, 0, p, 9 * t, 9);
      p[9 * t + 2] = t; // each one a little higher
      System.arraycopy(GREY, 0, c, 3 * t, 3);
    }
    return Mesh.of(p, c);
  }

  // ---------------------------------------------------------------- Mesh

  @Test
  void aMeshCopiesItsArraysInAndOut() {
    float[] p = TRIANGLE.clone();
    float[] c = GREY.clone();
    Mesh mesh = Mesh.of(p, c);
    p[0] = 99;
    c[0] = 1;
    assertThat(mesh.positions()).containsExactly(TRIANGLE);
    assertThat(mesh.colours()).containsExactly(GREY);
    mesh.positions()[1] = 42;
    assertThat(mesh.positions()).as("a fresh copy each time").containsExactly(TRIANGLE);
    assertThat(mesh.positions()).isNotSameAs(mesh.positions());
    assertThat(mesh.triangles()).isEqualTo(1);
  }

  @Test
  void aMeshHasItsBox() {
    Mesh mesh = Mesh.of(new float[] {-2, -3, 0, 2, -3, 0, 2, 4, 1.5f}, GREY);
    assertThat(new float[] {mesh.minX(), mesh.maxX(), mesh.minY(), mesh.maxY(), mesh.minZ(), mesh.maxZ()}).containsExactly(-2, 2, -3, 4, 0, 1.5f);
  }

  @Test
  void aMeshRefusesWhatDoesNotFit() {
    assertThatThrownBy(() -> Mesh.of(new float[8], new float[3])).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("9 floats");
    assertThatThrownBy(() -> Mesh.of(new float[0], new float[0])).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1 to 16384");
    assertThatThrownBy(() -> Mesh.of(new float[9 * (Mesh.MAX_TRIANGLES + 1)], new float[3 * (Mesh.MAX_TRIANGLES + 1)]))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("1 to 16384");
    assertThatThrownBy(() -> Mesh.of(TRIANGLE, new float[6])).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("3 floats");
    float[] nan = TRIANGLE.clone();
    nan[4] = Float.NaN;
    assertThatThrownBy(() -> Mesh.of(nan, GREY)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not finite");
    float[] inf = TRIANGLE.clone();
    inf[8] = Float.POSITIVE_INFINITY;
    assertThatThrownBy(() -> Mesh.of(inf, GREY)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not finite");
    assertThatThrownBy(() -> Mesh.of(TRIANGLE, new float[] {0, 1.01f, 0})).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0 to 1");
    assertThatThrownBy(() -> Mesh.of(TRIANGLE, new float[] {-0.01f, 0, 0})).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0 to 1");
    assertThatThrownBy(() -> Mesh.of(TRIANGLE, new float[] {Float.NaN, 0, 0})).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0 to 1");
    assertThat(triangles(Mesh.MAX_TRIANGLES).triangles()).isEqualTo(Mesh.MAX_TRIANGLES);
  }

  @Test
  void meshesAreEqualByTheirValues() {
    assertThat(Mesh.of(TRIANGLE, GREY)).isEqualTo(Mesh.of(TRIANGLE.clone(), GREY.clone())).hasSameHashCodeAs(Mesh.of(TRIANGLE, GREY));
    assertThat(Mesh.of(TRIANGLE, GREY)).isNotEqualTo(Mesh.of(TRIANGLE, new float[] {0.5f, 0.5f, 0.6f}));
    assertThat(Mesh.of(TRIANGLE, GREY).toString()).contains("1 triangles");
  }

  // ---------------------------------------------------------------- Model3d

  @Test
  void aModelHasItsSizeFromTheFullMesh() {
    Mesh full = Mesh.of(new float[] {-2.7f, -4.75f, 0, 2.7f, -4.75f, 0, 0, 4.75f, 2.5f}, GREY);
    Model3d model = new Model3d("tank", full, full);
    assertThat(model.length()).isCloseTo(9.5, within(1e-6));
    assertThat(model.width()).isCloseTo(5.4, within(1e-6));
    assertThat(model.height()).isCloseTo(2.5, within(1e-6));
  }

  @Test
  void aModelChecksItsIdAndItsCoarseVersion() {
    Mesh one = triangles(1);
    assertThat(new Model3d("a", one, one).id()).isEqualTo("a");
    assertThat(new Model3d("main-battle-tank-2", one, one).id()).isEqualTo("main-battle-tank-2");
    assertThat(new Model3d("x".repeat(Model3d.MAX_ID_LENGTH), one, one).id()).hasSize(32);
    for (String bad : new String[] {"", "Tank", "tank_1", "-tank", "tank-", "2tank", "x".repeat(33)}) {
      assertThatThrownBy(() -> new Model3d(bad, one, one)).as(bad).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("model id");
    }
    Mesh coarseLimit = triangles(Model3d.MAX_COARSE_TRIANGLES);
    Mesh above = triangles(Model3d.MAX_COARSE_TRIANGLES + 1);
    assertThat(new Model3d("big", above, coarseLimit).coarse().triangles()).isEqualTo(2048);
    assertThatThrownBy(() -> new Model3d("big", above, above)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at most 2048");
    assertThatThrownBy(() -> new Model3d("small", one, triangles(2))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no more triangles");
  }

  // ---------------------------------------------------------------- ModelTable (part 2 point 4)

  /** A SIDC of {@code standard} with this symbol set and entity, the other digits set to show they are not read. */
  private static Symbol sidc(SymbolStandard standard, String set, String entity) {
    String version = standard == SymbolStandard.APP_6E ? "13" : "10";
    return new Symbol(standard, version + "26" + set + "1" + "2" + "11" + entity + "05" + "07", null);
  }

  private static @Nullable String both(String set, String entity) {
    String d = ModelTable.modelId(sidc(SymbolStandard.APP_6D, set, entity));
    String e = ModelTable.modelId(sidc(SymbolStandard.APP_6E, set, entity));
    assertThat(e).as("APP-6E as APP-6D: set " + set + ", entity " + entity).isEqualTo(d);
    return d;
  }

  @Test
  void eachRowMapsInApp6dAndApp6e() {
    assertThat(both("10", "120500")).as("armour").isEqualTo("tank");
    assertThat(both("10", "120502")).as("armour, a subtype").isEqualTo("tank");
    assertThat(both("15", "120100")).as("armoured vehicle").isEqualTo("tank");
    assertThat(both("15", "120110")).as("a light wheeled armoured vehicle (TQ5 A)").isEqualTo("tank");
    assertThat(both("15", "120200")).as("tank").isEqualTo("tank");
    assertThat(both("15", "120203")).as("heavy tank").isEqualTo("tank");
    assertThat(both("15", "120300")).as("tank recovery vehicle").isEqualTo("tank");
    assertThat(both("15", "140000")).as("utility vehicle").isEqualTo("truck");
    assertThat(both("15", "140600")).as("a truck").isEqualTo("truck");
    assertThat(both("15", "141400")).as("any utility vehicle (TQ5 A)").isEqualTo("truck");
    assertThat(both("01", "110200")).as("military rotary wing").isEqualTo("helicopter");
    assertThat(both("01", "120200")).as("civilian rotary wing").isEqualTo("helicopter");
    assertThat(both("01", "120201")).as("a subtype").isEqualTo("helicopter");
    assertThat(both("01", "110104")).as("fighter").isEqualTo("fighter");
    assertThat(both("01", "110105")).as("fighter/bomber").isEqualTo("fighter");
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6D, "10061500001202000000", null))).as("the CR's example").isEqualTo("tank");
  }

  @Test
  void neighboursOfTheRowsGetNoModel() {
    assertThat(both("01", "110100")).as("military fixed wing (TQ4 A)").isNull();
    assertThat(both("01", "110103")).as("a bomber").isNull();
    assertThat(both("01", "110106")).isNull();
    assertThat(both("01", "120100")).as("civilian fixed wing").isNull();
    assertThat(both("01", "110300")).as("a UAV").isNull();
    assertThat(both("15", "120400")).isNull();
    assertThat(both("15", "130100")).isNull();
    assertThat(both("15", "150000")).isNull();
    assertThat(both("10", "120400")).as("a land unit other than armour").isNull();
    assertThat(both("10", "120200")).isNull();
    assertThat(both("10", "140000")).as("the truck's entity in another set").isNull();
    assertThat(both("30", "120200")).as("sea surface").isNull();
    assertThat(both("11", "120500")).isNull();
  }

  @Test
  void app6eThirtyDigitsReadAsTheirFirstTwenty() {
    String twenty = sidc(SymbolStandard.APP_6E, "15", "120200").sidc();
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6E, twenty + "0123456789", null))).isEqualTo("tank");
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6E, twenty + "0000000000", null))).as("stored as 20 digits").isEqualTo("tank");
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6D, twenty + "0123456789", null))).as("APP-6D has no 30-digit form").isNull();
  }

  @Test
  void app6bVesselsAndOddCodesGetNoModel() {
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6B, "SFGPUCA---*****", null))).isNull();
    assertThat(ModelTable.modelId(Symbol.vessel(Symbol.IDENTITY_FRIEND, 70, null))).isNull();
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6D, "1006150000120200000", null))).as("19 digits").isNull();
    assertThat(ModelTable.modelId(new Symbol(SymbolStandard.APP_6D, "10061500001202000X00", null))).as("not digits").isNull();
  }

  @Test
  void theShippedIdsAreInTheLibrarysOrder() {
    assertThat(ModelTable.SHIPPED_IDS).containsExactly("tank", "truck", "helicopter", "fighter");
  }

  // ---------------------------------------------------------------- models() on the contexts (part 1 point 1)

  @Test
  void bothContextsHaveTheLibraryAbstractSinceTheFreeze() throws NoSuchMethodException {
    // SDK 1.11.0's freeze (owner AJU A): ECore's contexts and the test kit's have it.
    for (Class<?> type : new Class<?>[] {PluginContext.class, ComputeContext.class}) {
      Method m = type.getMethod("models");
      assertThat(m.isDefault()).as(type.getSimpleName()).isFalse();
      assertThat(Modifier.isAbstract(m.getModifiers())).as(type.getSimpleName()).isTrue();
    }
  }
}
