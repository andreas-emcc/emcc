package dev.emcc.ecore.plugin.model3d;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.ecore.json.ModelJson;
import dev.emcc.ecore.plugin.model3d.ModelFolder.Choice;
import dev.emcc.ecore.plugin.model3d.ModelFolder.Loaded;
import dev.emcc.ecore.plugin.model3d.ModelFolder.Refusal;
import dev.emcc.sdk.model.Symbol;
import dev.emcc.sdk.model.SymbolStandard;
import dev.emcc.sdk.model3d.ModelLibrary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** CR-0063: an admin's 3D models folder over the shipped models. */
class ModelFolderTest {

  static final ModelJson JSON = new ModelJson();
  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC);
  /** A box 4 m wide, 5 m high and 60 m long, in glTF's axes (X, Y up, Z front). */
  static final byte[] CORVETTE = Glbs.box(new double[] {-2, 0, -30}, new double[] {2, 5, 30});

  @TempDir Path folder;
  @TempDir Path elsewhere;

  static Loaded read(Choice choice) {
    return ModelFolder.read(choice, ShippedModels.library(), JSON, CLOCK);
  }

  static Symbol app6d(String sidc) {
    return new Symbol(SymbolStandard.APP_6D, sidc, null);
  }

  /** Hostile and friendly sea surface combatants (30, 120100), and land equipment (15, 120200) the shipped table gives a tank. */
  static final String HOSTILE_SHIP = "10063000001201000000";
  static final String FRIENDLY_SHIP = "10033000001201000000";
  static final String FRIENDLY_TANK = "10031500001202000000";

  @Test
  void withoutAFolderTheLibraryIsTheShippedOne() {
    Loaded l = read(Choice.NONE);

    assertThat(l.library().ids()).containsExactly("tank", "truck", "helicopter", "fighter");
    assertThat(l.report().state()).isEqualTo(ModelFolder.NONE);
    assertThat(l.report().folder()).isNull();
    assertThat(l.report().readAtMillis()).isEqualTo(CLOCK.millis());
    assertThat(l.report().refused()).isEmpty();
    assertThat(l.library().forSymbol(app6d(FRIENDLY_TANK))).isSameAs(ShippedModels.library().model("tank"));
  }

  @Test
  void aMissingDefaultFolderIsNoProblemButAMissingSetOneIs() {
    Path none = folder.resolve("models");

    Loaded byDefault = read(new Choice(none, false));
    assertThat(byDefault.report().state()).isEqualTo(ModelFolder.MISSING);
    assertThat(byDefault.report().refused()).isEmpty();
    assertThat(byDefault.library().ids()).hasSize(4);

    Loaded set = read(new Choice(none, true));
    assertThat(set.report().state()).isEqualTo(ModelFolder.MISSING);
    assertThat(set.report().refused()).containsExactly(new Refusal(none.toString(), "the folder does not exist"));
    assertThat(set.library().ids()).hasSize(4);
  }

  @Test
  void theAdminsModelsAndRulesSitOnTopOfTheShippedOnes() throws IOException {
    Files.write(folder.resolve("corvette.glb"), CORVETTE);
    Files.write(folder.resolve("tank.glb"), Glbs.box(new double[] {-1, 0, -3}, new double[] {1, 2, 3}));
    Files.write(folder.resolve("readme.txt"), "not read".getBytes());
    Files.createDirectory(folder.resolve("sub.glb"));
    Files.write(folder.resolve("Bad_Name.glb"), CORVETTE);
    Files.write(folder.resolve("broken.glb"), new byte[] {1, 2, 3});
    Files.write(folder.resolve("huge.glb"), new byte[GlbReader.MAX_FILE_BYTES + 1]);
    Files.writeString(folder.resolve(ModelFolder.TABLE), """
        {"version": 1, "symbols": [
          {"symbolSet": "30", "entity": "1201", "model": "corvette", "comment": "surface combatants"},
          {"symbolSet": "30", "entity": "12", "identity": ["5", "6"], "model": "truck"},
          {"symbolSet": "30", "entity": "1201", "identity": ["6"], "model": "helicopter"},
          {"symbolSet": "01", "entity": "1103", "model": "uav-small"}
        ]}""");

    Loaded l = read(new Choice(folder, true));
    ModelLibrary library = l.library();

    assertThat(library.ids()).as("shipped first, then the admin's new ones").containsExactly("tank", "truck", "helicopter", "fighter", "corvette");
    assertThat(library.model("tank")).as("the admin's tank replaces the shipped one").isNotSameAs(ShippedModels.library().model("tank"));
    assertThat(java.util.Objects.requireNonNull(library.glb("corvette")).toArray()).isEqualTo(CORVETTE);
    assertThat(library.forSymbol(app6d(FRIENDLY_SHIP))).isSameAs(library.model("corvette"));
    assertThat(library.forSymbol(app6d(HOSTILE_SHIP))).as("the same length with an identity wins").isSameAs(library.model("helicopter"));
    assertThat(library.forSymbol(app6d(FRIENDLY_TANK))).as("no rule: the shipped table").isSameAs(library.model("tank"));

    ModelFolder.Report r = l.report();
    assertThat(r.state()).isEqualTo(ModelFolder.READ);
    assertThat(r.folder()).isEqualTo(folder.toString());
    assertThat(r.shipped()).isEqualTo(3);
    assertThat(r.admins()).isEqualTo(2);
    assertThat(r.rules()).isEqualTo(3);
    assertThat(r.models()).extracting(ModelFolder.Model::source).containsExactly("admin", "shipped", "shipped", "shipped", "admin");
    ModelFolder.Model corvette = r.models().get(4);
    assertThat(corvette.length()).isCloseTo(60, within(1e-6));
    assertThat(corvette.width()).isCloseTo(4, within(1e-6));
    assertThat(corvette.height()).isCloseTo(5, within(1e-6));
    assertThat(corvette.bytes()).isEqualTo(CORVETTE.length);
    assertThat(r.bytes()).isEqualTo(r.models().stream().mapToLong(ModelFolder.Model::bytes).sum());
    assertThat(r.refused()).extracting(Refusal::what)
        .containsExactlyInAnyOrder("Bad_Name.glb", "broken.glb", "huge.glb", "sub.glb", "models.json/symbols/3");
    assertThat(r.refused()).contains(
        new Refusal("huge.glb", "it is larger than " + GlbReader.MAX_FILE_BYTES + " bytes"),
        new Refusal("sub.glb", "it is not a file"),
        new Refusal("models.json/symbols/3", "no model uav-small in the library; the rule is left out"));
  }

  @Test
  void aTableAgainstTheSchemaIsRefusedWholeButTheModelsStay() throws IOException {
    Files.write(folder.resolve("corvette.glb"), CORVETTE);
    Files.writeString(folder.resolve(ModelFolder.TABLE), """
        {"version": 1, "symbols": [{"symbolSet": "30", "entity": "1201", "modell": "corvette"}]}""");

    Loaded l = read(new Choice(folder, true));

    assertThat(l.library().ids()).contains("corvette");
    assertThat(l.report().rules()).isZero();
    assertThat(l.library().forSymbol(app6d(FRIENDLY_SHIP))).isNull();
    assertThat(l.report().refused()).singleElement().satisfies(f -> {
      assertThat(f.what()).isEqualTo("models.json");
      assertThat(f.reason()).startsWith("not a valid table: /symbols/0").endsWith("; the shipped table only");
    });
  }

  @Test
  void aNewerTableNoJsonAndATooLargeTableAreRefusedWhole() throws IOException {
    Files.writeString(folder.resolve(ModelFolder.TABLE), "{\"version\": 2, \"symbols\": [], \"more\": true}");
    assertThat(read(new Choice(folder, true)).report().refused()).containsExactly(new Refusal("models.json",
        "its version 2 is newer than this emcc reads (1); the shipped table only"));

    Files.writeString(folder.resolve(ModelFolder.TABLE), "{\"version\": 1,");
    assertThat(read(new Choice(folder, true)).report().refused()).singleElement()
        .satisfies(f -> assertThat(f.reason()).startsWith("not JSON: "));

    Files.write(folder.resolve(ModelFolder.TABLE), new byte[ModelFolder.MAX_TABLE_BYTES + 1]);
    assertThat(read(new Choice(folder, true)).report().refused()).containsExactly(new Refusal("models.json",
        "it is larger than " + ModelFolder.MAX_TABLE_BYTES + " bytes"));
  }

  @Test
  void aFileThatResolvesOutsideTheFolderIsRefusedUnopened() throws IOException {
    Path outside = Files.write(elsewhere.resolve("outside.glb"), CORVETTE);
    try {
      Files.createSymbolicLink(folder.resolve("corvette.glb"), outside);
    } catch (IOException | UnsupportedOperationException | SecurityException e) {
      Assumptions.abort("no symbolic links here (Windows without the right): " + e);
    }

    Loaded l = read(new Choice(folder, true));

    assertThat(l.library().ids()).doesNotContain("corvette");
    assertThat(l.report().refused()).containsExactly(new Refusal("corvette.glb", "it resolves outside the folder"));
  }

  @Test
  void aFolderThatIsAFileIsUnreadable() throws IOException {
    Path file = Files.write(folder.resolve("models"), new byte[1]);

    Loaded l = read(new Choice(file, true));

    assertThat(l.report().state()).isEqualTo(ModelFolder.UNREADABLE);
    assertThat(l.report().refused()).containsExactly(new Refusal(file.toString(), "it is not a folder"));
    assertThat(l.library().ids()).hasSize(4);
  }
}
