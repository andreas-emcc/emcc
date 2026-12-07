package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.TestJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M10's V5, brief function 19 (criteria 32 and 33; Q12 A): the cameras' file, exported and imported. */
class ExportImportTest {

  private static final Position AT = Position.of(17.3, 62.4);
  private static final User EDITOR = Rig.user("plugin.simulator.view", CameraWorker.VIEW, CameraWorker.EDIT, CameraWorker.RUN);

  /** A rig with {@code fmv}'s outputs {@code out-a} and {@code out-b} on offer. */
  private static Rig rig() {
    Rig rig = new Rig();
    rig.ctx.channels().declare(CameraWorker.KIND, SendTest.schema());
    rig.ctx.channels().addOther(SendTest.fmvOut(SendTest.OUT, "UAV North (out)"));
    rig.ctx.channels().addOther(SendTest.fmvOut(SendTest.OTHER, "UAV South (out)"));
    return rig.started();
  }

  private static JsonObject exported(Rig rig) {
    FakeHttpExchange call = rig.ctx.call("/cameras/export");
    rig.ctx.runUntilIdle();
    return Rig.answer(call, 200);
  }

  private static FakeHttpExchange imported(Rig rig, JsonValue file) {
    FakeHttpExchange call = rig.ctx.post("/cameras/import", file);
    rig.ctx.runUntilIdle();
    return call;
  }

  private static List<JsonObject> cameras(Rig rig) {
    var list = new ArrayList<JsonObject>();
    ((JsonArray) rig.get().get("cameras")).values().forEach(v -> list.add((JsonObject) v));
    return list;
  }

  private static JsonObject named(Rig rig, String name) {
    return cameras(rig).stream().filter(c -> c.get("platformName") instanceof JsonString s && s.value().equals(name)).findFirst()
        .orElseThrow(() -> new AssertionError("no camera on " + name));
  }

  private static List<String> report(FakeHttpExchange call) {
    var lines = new ArrayList<String>();
    ((JsonArray) Rig.answer(call, 200).get("report")).values().forEach(v -> lines.add(((JsonObject) v).getString("text")));
    return lines;
  }

  /** Three cameras: one tracking an object with the sway and the overlay on, one sweeping to out-a, one fixed. */
  private static Rig threeCameras() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, AT, null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.4, 62.5), null, null, "Eagle 2");
    UUID owl = rig.track(rig.layer, Position.of(17.5, 62.6), null, null, "Owl 3");
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    rig.camera(hawk, "\"mode\": \"trackObject\", \"target\": \"" + boat + "\", \"sway\": true, \"swayAmplitude\": 1.5, \"swaySeed\": 42, \"overlay\": true");
    rig.camera(eagle, "\"mode\": \"sweep\", \"sectorStart\": 10, \"sectorEnd\": 80, \"output\": \"fmv/out-a\", \"mission\": \"Övning\"");
    rig.camera(owl, "\"azimuth\": 270, \"depression\": 45, \"horizontalFov\": 12");
    return rig;
  }

  @Test
  @DisplayName("Criterion 32: every camera is in the file with its settings, sway and overlay included, and its platform's, target's and output's ids and names")
  void export() {
    Rig rig = threeCameras();
    JsonObject file = exported(rig);
    assertThat(file.getString("kind")).isEqualTo(CamerasFile.KIND);
    assertThat(file.getNumber("formatVersion").longValueExact()).isEqualTo(1);
    assertThat(file.getString("pluginVersion")).isEqualTo(Manifest.read().getString("version"));
    assertThat(file.getString("exported")).isEqualTo(rig.ctx.clock().toString());
    JsonArray list = (JsonArray) file.get("cameras");
    assertThat(list.size()).isEqualTo(3);
    JsonObject hawk = (JsonObject) list.get(0);
    JsonObject hawkNow = named(rig, "Hawk 1");
    assertThat(hawk.getObject("platform")).isEqualTo(CamerasFile.reference(hawkNow.getString("platform"), "Hawk 1"));
    assertThat(hawk.getObject("target")).isEqualTo(CamerasFile.reference(hawkNow.getObject("settings").getString("target"), "Boat"));
    assertThat(hawk.get("output")).isEqualTo(JsonNull.INSTANCE);
    JsonObject settings = hawk.getObject("settings");
    assertThat(settings).isEqualTo(hawkNow.getObject("settings").without("target").without("output"));
    assertThat(settings.getBoolean("sway")).isTrue();
    assertThat(settings.getNumber("swayAmplitude").doubleValue()).isEqualTo(1.5);
    assertThat(settings.getNumber("swaySeed").longValueExact()).isEqualTo(42);
    assertThat(settings.getBoolean("overlay")).isTrue();
    JsonObject eagle = (JsonObject) list.get(1);
    assertThat(eagle.getObject("output")).isEqualTo(CamerasFile.reference("fmv/out-a", "UAV North (out)"));
    assertThat(eagle.getObject("settings").getString("mission")).isEqualTo("Övning");
    assertThat(((JsonObject) list.get(2)).get("target")).isEqualTo(JsonNull.INSTANCE);
  }

  @Test
  @DisplayName("Criterion 32: without edit, or without Simulation's view, the export answers 403 and names nothing")
  void exportPermissions() {
    Rig rig = threeCameras();
    FakeHttpExchange viewer = rig.ctx.call("/cameras/export", Rig.user("plugin.simulator.view", CameraWorker.VIEW, CameraWorker.RUN));
    FakeHttpExchange blind = rig.ctx.call("/cameras/export", Rig.user(CameraWorker.VIEW, CameraWorker.EDIT, CameraWorker.RUN));
    rig.ctx.runUntilIdle();
    assertThat(viewer.reply().status()).isEqualTo(403);
    assertThat(blind.reply().status()).isEqualTo(403);
    assertThat(blind.reply().body().toUtf8()).doesNotContain("Hawk 1");
    FakeHttpExchange editor = rig.ctx.call("/cameras/export", EDITOR);
    rig.ctx.runUntilIdle();
    assertThat(editor.reply().status()).isEqualTo(200);
  }

  @Test
  @DisplayName("Criterion 33: three cameras into a Simulation with new ids: two found by name, one kept Platform missing, stopped, that cannot start until Use selection and Save")
  void importByName() {
    JsonObject file = exported(threeCameras());
    Rig other = rig();
    other.track(other.layer, AT, null, null, "Hawk 1");
    other.track(other.layer, Position.of(17.4, 62.5), null, null, "Eagle 2");
    UUID boat = other.track(other.layer, Position.of(17.35, 62.45), null, null, "Boat");
    // No Owl 3 here.
    List<String> lines = report(imported(other, file));
    assertThat(lines).containsExactly("Hawk 1: added (platform found by name; target found by name)", "Eagle 2: added (platform found by name)",
        "Owl 3: added (Platform missing: no track in Simulation has its id, or alone its name)");
    assertThat(cameras(other)).hasSize(3).allSatisfy(c -> assertThat(c.getBoolean("running")).isFalse());
    JsonObject hawk = named(other, "Hawk 1");
    assertThat(hawk.getString("state")).isEqualTo("stopped");
    assertThat(hawk.getObject("settings").getString("target")).isEqualTo(boat.toString());
    assertThat(hawk.getObject("settings").getNumber("swaySeed").longValueExact()).as("the sway's seed is the file's").isEqualTo(42);
    JsonObject eagle = named(other, "Eagle 2");
    assertThat(eagle.getString("output")).isEqualTo("fmv/out-a");
    assertThat(eagle.getObject("settings").getNumber("sectorEnd").doubleValue()).isEqualTo(80);

    JsonObject owl = named(other, "Owl 3");
    assertThat(owl.getString("state")).isEqualTo("platformMissing");
    assertThat(owl.get("platform")).isEqualTo(JsonNull.INSTANCE);
    String id = owl.getString("id");
    CamerasTest.assertField(other.post("/cameras/" + id + "/start", "{}"), 409, "platform");
    assertThat(other.ctx.effectiveStatus().detail()).contains("1 platform missing");
    // Use selection and Save: the panel posts the selected track as the platform (B7, function 2's rules).
    CamerasTest.assertField(other.post("/cameras/" + id, "{\"platform\": \"" + hawk.getString("platform") + "\"}"), 409, "platform"); // U2
    assertThat(named(other, "Owl 3").getString("state")).isEqualTo("platformMissing");
    UUID owl3 = other.track(other.layer, Position.of(17.5, 62.6), null, null, "Owl 3");
    JsonObject saved = Rig.answer(other.post("/cameras/" + id, "{\"platform\": \"" + owl3 + "\"}"), 200);
    assertThat(saved.getString("state")).isEqualTo("stopped");
    assertThat(saved.getObject("settings").getNumber("azimuth").doubleValue()).isEqualTo(270);
    Rig.answer(other.post("/cameras/" + id + "/start", "{}"), 200);
    assertThat(other.camera(UUID.fromString(id)).getString("state")).isEqualTo("running");
  }

  @Test
  @DisplayName("Function 19: by id first; a name two tracks share finds none; U2: a track with a camera takes none, also within the file")
  void importById() {
    Rig rig = threeCameras();
    JsonObject file = exported(rig);
    rig.track(rig.layer, Position.of(17.6, 62.7), null, null, "Owl 3"); // a second Owl 3
    List<String> lines = report(imported(rig, file));
    // Into the same Simulation: every platform is found by id, and each already has a camera.
    assertThat(lines).containsExactly("Hawk 1: added (Platform missing: its track already has a camera)",
        "Eagle 2: added (Platform missing: its track already has a camera; no output: UAV North (out) is used by the camera on Eagle 2)",
        "Owl 3: added (Platform missing: its track already has a camera)");
    assertThat(cameras(rig)).hasSize(6);

    Rig twice = rig();
    UUID hawk = twice.track(twice.layer, AT, null, null, "Hawk 1");
    twice.track(twice.layer, Position.of(17.6, 62.7), null, null, "Owl 3");
    twice.track(twice.layer, Position.of(17.7, 62.8), null, null, "Owl 3");
    JsonObject one = (JsonObject) ((JsonArray) file.get("cameras")).get(0);
    JsonObject owl = (JsonObject) ((JsonArray) file.get("cameras")).get(2);
    JsonObject sameTrack = file.with("cameras", JsonArray.of(one, one.with("platform", CamerasFile.reference(hawk.toString(), "Someone")), owl));
    assertThat(report(imported(twice, sameTrack))).containsExactly("Hawk 1: added (platform found by name; Target gone)",
        "Someone: added (Platform missing: its track already has a camera; Target gone)",
        "Owl 3: added (Platform missing: no track in Simulation has its id, or alone its name)");
  }

  @Test
  @DisplayName("Function 19: an output on offer is kept, one not on offer is kept as Output missing, one another camera has chosen is not taken (U10)")
  void outputs() {
    JsonObject file = exported(threeCameras());
    JsonObject eagle = (JsonObject) ((JsonArray) file.get("cameras")).get(1);
    Rig rig = rig();
    UUID a = rig.track(rig.layer, AT, null, null, "Eagle 2");
    UUID b = rig.track(rig.layer, Position.of(17.4, 62.5), null, null, "Kite");
    UUID c = rig.track(rig.layer, Position.of(17.5, 62.6), null, null, "Crow");
    JsonObject gone = eagle.with("platform", CamerasFile.reference(b.toString(), "Kite")).with("output", CamerasFile.reference("fmv/out-z", "UAV West (out)"));
    JsonObject taken = eagle.with("platform", CamerasFile.reference(c.toString(), "Crow"));
    List<String> lines = report(imported(rig, file.with("cameras", JsonArray.of(eagle, gone, taken))));
    assertThat(lines).containsExactly("Eagle 2: added (platform found by name)", "Kite: added (Output missing)",
        "Crow: added (no output: UAV North (out) is used by the camera on Eagle 2)");
    assertThat(named(rig, "Eagle 2").getString("output")).isEqualTo("fmv/out-a");
    JsonObject kite = named(rig, "Kite");
    assertThat(kite.getString("output")).isEqualTo("fmv/out-z");
    assertThat(kite.getBoolean("outputMissing")).isTrue();
    assertThat(kite.getString("outputName")).as("the file's name, while it is missing").isEqualTo("UAV West (out)");
    assertThat(named(rig, "Crow").get("output")).isEqualTo(JsonNull.INSTANCE);
    assertThat(a).isNotNull();
  }

  @Test
  @DisplayName("Function 19 (U7): a target not found is kept by its id, Target gone: the camera saves but cannot start until it has one")
  void targetGone() {
    JsonObject file = exported(threeCameras());
    JsonObject hawk = (JsonObject) ((JsonArray) file.get("cameras")).get(0);
    Rig rig = rig();
    rig.track(rig.layer, AT, null, null, "Hawk 1");
    assertThat(report(imported(rig, file.with("cameras", JsonArray.of(hawk))))).containsExactly("Hawk 1: added (platform found by name; Target gone)");
    JsonObject c = named(rig, "Hawk 1");
    String id = c.getString("id");
    assertThat(c.getObject("settings").getString("target")).isEqualTo(hawk.getObject("target").getString("id"));
    Rig.answer(rig.post("/cameras/" + id, "{\"mission\": \"Kept\"}"), 200); // function 17: the gone target is kept
    CamerasTest.assertField(rig.post("/cameras/" + id + "/start", "{}"), 409, "target");
    JsonObject exported = (JsonObject) ((JsonArray) exported(rig).get("cameras")).get(0);
    assertThat(exported.getObject("target")).as("a gone target keeps its name in the next file").isEqualTo(hawk.getObject("target"));
  }

  @Test
  @DisplayName("Section 5: a target that is the platform, found or kept by its id, is dropped; Track an object without a target says so")
  void targetIsNeverThePlatform() {
    JsonObject file = exported(threeCameras());
    JsonObject hawk = (JsonObject) ((JsonArray) file.get("cameras")).get(0);
    Rig rig = rig();
    UUID track = rig.track(rig.layer, AT, null, null, "Hawk 1");
    assertThat(track).isNotNull();
    JsonObject found = hawk.with("target", CamerasFile.reference(null, "Hawk 1"));
    assertThat(report(imported(rig, file.with("cameras", JsonArray.of(found))))).containsExactly("Hawk 1: added (platform found by name; no target)");
    assertThat(named(rig, "Hawk 1").getObject("settings").get("target")).isEqualTo(JsonNull.INSTANCE);
    Rig other = rig();
    UUID kite = other.track(other.layer, AT, null, null, "Kite");
    JsonObject keptHere = hawk.with("platform", CamerasFile.reference(UUID.randomUUID().toString(), "Kite"))
        .with("target", CamerasFile.reference(kite.toString(), "Kite"));
    assertThat(report(imported(other, file.with("cameras", JsonArray.of(keptHere))))).containsExactly("Kite: added (platform found by name; no target)");
    assertThat(named(other, "Kite").getObject("settings").get("target")).isEqualTo(JsonNull.INSTANCE);
    JsonObject none = hawk.with("target", JsonNull.INSTANCE);
    assertThat(report(imported(rig(), file.with("cameras", JsonArray.of(none))))).containsExactly("Hawk 1: added (Platform missing: no track in Simulation has its id, or alone its name; no target)");
  }

  @Test
  @DisplayName("Criterion 33: a newer format version, a value outside its limits (its camera named) and a 51st camera are refused whole")
  void refusedWhole() {
    JsonObject file = exported(threeCameras());
    Rig rig = rig();
    rig.track(rig.layer, AT, null, null, "Hawk 1");
    JsonObject newer = Rig.answer(imported(rig, file.with("formatVersion", JsonNumber.of(2))), 400);
    assertThat(newer.getString("error")).contains("format version, 2, is newer").contains("nothing was imported");
    JsonArray list = (JsonArray) file.get("cameras");
    JsonObject wrong = ((JsonObject) list.get(1)).with("settings", ((JsonObject) list.get(1)).getObject("settings").with("height", JsonNumber.of(5)));
    JsonObject limits = Rig.answer(imported(rig, file.with("cameras", JsonArray.of(list.get(0), wrong, list.get(2)))), 400);
    assertThat(limits.getString("error")).isEqualTo("Camera 2 (on Eagle 2): height: 10 to 20 000 m; nothing was imported");
    assertThat(Rig.answer(imported(rig, TestJson.parse("{\"kind\": \"simulator.scenario\", \"formatVersion\": 1}")), 400).getString("error"))
        .isEqualTo("not a cameras file of uav-simulation");
    assertThat(Rig.answer(imported(rig, file.with("cameras", JsonArray.of())), 400).getString("error")).isEqualTo("the file holds no cameras");
    JsonObject badId = ((JsonObject) list.get(0)).with("platform", TestJson.parse("{\"id\": \"not-an-id\", \"name\": \"Hawk 1\"}"));
    assertThat(Rig.answer(imported(rig, file.with("cameras", JsonArray.of(badId))), 400).getString("error")).contains("Camera 1 (on Hawk 1): platform");
    JsonObject longName = ((JsonObject) list.get(0)).with("target", CamerasFile.reference(null, "y".repeat(CamerasFile.MAX_NAME + 1)));
    assertThat(Rig.answer(imported(rig, file.with("cameras", JsonArray.of(longName))), 400).getString("error"))
        .isEqualTo("Camera 1 (on Hawk 1): target: its name is longer than 200 characters; nothing was imported");
    assertThat(cameras(rig)).as("nothing was added").isEmpty();

    for (int i = 0; i < CameraWorker.MAX_CAMERAS - 2; i++) {
      rig.camera(rig.track(Position.of(17 + i * 0.01, 61.4)), "");
    }
    JsonObject full = Rig.answer(imported(rig, file), 409);
    assertThat(full.getString("error")).isEqualTo("at most 50 cameras: 48 here and 3 in the file; nothing was imported");
    assertThat(cameras(rig)).hasSize(48);
    var many = new ArrayList<JsonValue>();
    for (int i = 0; i < CameraWorker.MAX_CAMERAS + 1; i++) {
      many.add(list.get(2));
    }
    assertThat(Rig.answer(imported(rig(), file.with("cameras", new JsonArray(many))), 400).getString("error")).contains("51 cameras; at most 50");
  }

  @Test
  @DisplayName("Function 19: without edit, or without Simulation's view, the import answers 403 and adds nothing; a body over 1 MiB is ECore's 413")
  void importPermissionsAndSize() {
    JsonObject file = exported(threeCameras());
    Rig rig = rig();
    FakeHttpExchange viewer = rig.ctx.post("/cameras/import", file, Rig.user("plugin.simulator.view", CameraWorker.VIEW, CameraWorker.RUN));
    FakeHttpExchange blind = rig.ctx.post("/cameras/import", file, Rig.user(CameraWorker.VIEW, CameraWorker.EDIT, CameraWorker.RUN));
    rig.ctx.runUntilIdle();
    assertThat(viewer.reply().status()).isEqualTo(403);
    assertThat(blind.reply().status()).isEqualTo(403);
    assertThat(cameras(rig)).isEmpty();
    // A file above the other commands' 16 KiB is taken: 50 cameras with names of 200 characters.
    var big = new ArrayList<JsonValue>();
    JsonObject one = (JsonObject) ((JsonArray) file.get("cameras")).get(2);
    for (int i = 0; i < CameraWorker.MAX_CAMERAS; i++) {
      String name = String.format("Owl %02d ", i);
      big.add(one.with("platform", CamerasFile.reference(null, name + "x".repeat(CamerasFile.MAX_NAME - name.length()))));
    }
    JsonObject bigFile = file.with("cameras", new JsonArray(big));
    assertThat(bigFile.toString().length()).isGreaterThan(UavSimulationPlugin.BODY);
    assertThat(report(imported(rig, bigFile))).hasSize(50);
    JsonObject huge = file.with("padding", JsonString.of("x".repeat(1024 * 1024)));
    assertThat(imported(rig(), huge).reply().status()).isEqualTo(413);
  }

  @Test
  @DisplayName("Function 19: a camera with Platform missing is stored with its name and comes back after a restart, still missing")
  void missingOverARestart() {
    JsonObject file = exported(threeCameras());
    Rig rig = rig();
    imported(rig, file);
    Map<String, JsonObject> stored = rig.ctx.documents().stored();
    Rig again = new Rig(stored).started();
    assertThat(cameras(again)).hasSize(3).allSatisfy(c -> assertThat(c.getString("state")).isEqualTo("platformMissing"));
    assertThat(named(again, "Owl 3").getObject("settings").getNumber("azimuth").doubleValue()).isEqualTo(270);
    JsonArray back = (JsonArray) exported(again).get("cameras");
    assertThat(((JsonObject) back.get(0)).getObject("platform")).as("exported by its name only").isEqualTo(CamerasFile.reference(null, "Hawk 1"));
  }
}
