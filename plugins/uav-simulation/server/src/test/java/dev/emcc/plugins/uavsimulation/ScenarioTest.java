package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * M11's V2 (brief functions 31 to 33, criterion 52; owner ANU A, U17): the cameras in a scenario. The
 * part is the cameras' file of function 19; {@code POST /cameras/scenario} takes it back with the
 * scenario's old-to-new ids, as the simulator's import gives them after its objects.
 */
class ScenarioTest {

  private static final User EDITOR = Rig.user("plugin.simulator.view", CameraWorker.VIEW, CameraWorker.EDIT, CameraWorker.RUN);
  private static final User RUNNER = Rig.user("plugin.simulator.view", CameraWorker.VIEW, CameraWorker.RUN);

  private static Rig rig() {
    Rig rig = new Rig();
    rig.ctx.channels().declare(CameraWorker.KIND, SendTest.schema());
    rig.ctx.channels().addOther(SendTest.fmvOut(SendTest.OUT, "UAV North (out)"));
    return rig.started();
  }

  private static JsonObject exported(Rig rig) {
    FakeHttpExchange call = rig.ctx.call("/cameras/export");
    rig.ctx.runUntilIdle();
    return Rig.answer(call, 200);
  }

  private static FakeHttpExchange scenario(Rig rig, JsonValue part, Map<UUID, UUID> remap, String mode, User user) {
    var r = JsonObject.builder();
    remap.forEach((from, to) -> r.put(from.toString(), JsonString.of(to.toString())));
    JsonObject body = JsonObject.builder().put("part", part).put("remap", r.build()).put("mode", JsonString.of(mode)).build();
    FakeHttpExchange call = rig.ctx.post("/cameras/scenario", dev.emcc.sdk.http.Headers.empty(), body, user);
    rig.ctx.runUntilIdle();
    return call;
  }

  private static List<JsonObject> lines(FakeHttpExchange call) {
    var lines = new ArrayList<JsonObject>();
    ((JsonArray) Rig.answer(call, 200).get("lines")).values().forEach(v -> lines.add((JsonObject) v));
    return lines;
  }

  private static List<JsonObject> cameras(Rig rig) {
    var list = new ArrayList<JsonObject>();
    ((JsonArray) rig.get().get("cameras")).values().forEach(v -> list.add((JsonObject) v));
    return list;
  }

  private static JsonObject on(Rig rig, UUID platform) {
    return cameras(rig).stream().filter(c -> c.get("platform") instanceof JsonString s && s.value().equals(platform.toString())).findFirst()
        .orElseThrow(() -> new AssertionError("no camera on " + platform));
  }

  @Test
  @DisplayName("Criterion 52: exportCameras' part is the cameras' file, every camera with its settings and its platform, target and output by id and name")
  void export() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    rig.camera(hawk, "\"mode\": \"trackObject\", \"target\": \"" + boat + "\", \"output\": \"fmv/out-a\"");
    JsonObject part = exported(rig);
    assertThat(part.getString("kind")).isEqualTo(CamerasFile.KIND);
    JsonObject camera = (JsonObject) ((JsonArray) part.get("cameras")).get(0);
    assertThat(camera.getObject("platform")).isEqualTo(CamerasFile.reference(hawk.toString(), "Hawk 1"));
    assertThat(camera.getObject("target")).isEqualTo(CamerasFile.reference(boat.toString(), "Boat"));
    assertThat(camera.getObject("output")).isEqualTo(CamerasFile.reference("fmv/out-a", "UAV North (out)"));
  }

  @Test
  @DisplayName("Criterion 52: as-new removes the cameras first, maps a platform through remap, keeps one whose id still exists, drops and names one that does neither")
  void asNew() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.40, 62.50), null, null, "Eagle 2");
    UUID owl = rig.track(rig.layer, Position.of(17.50, 62.60), null, null, "Owl 3");
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    UUID hawkCamera = rig.camera(hawk, "\"mode\": \"trackObject\", \"target\": \"" + boat + "\", \"azimuth\": 33, \"output\": \"fmv/out-a\"");
    rig.camera(eagle, "\"mode\": \"sweep\", \"sectorStart\": 10, \"sectorEnd\": 80");
    rig.camera(owl, "\"depression\": 45");
    Rig.answer(rig.post("/cameras/" + hawkCamera + "/start", "{}"), 200);
    JsonObject part = exported(rig);

    // The simulator's "As new": new objects for Hawk 1 and the boat, Eagle 2 kept by its id (a mavlink vehicle), Owl 3 gone.
    UUID hawk2 = rig.track(rig.layer, Position.of(17.31, 62.41), null, null, "Hawk 1");
    UUID boat2 = rig.track(rig.layer, Position.of(17.36, 62.46), null, null, "Boat");
    rig.delete(owl);
    List<JsonObject> lines = lines(scenario(rig, part, Map.of(hawk, hawk2, boat, boat2), "as-new", EDITOR));

    assertThat(lines).extracting(l -> l.getString("name") + " " + l.getString("outcome")).containsExactly("Hawk 1 added", "Eagle 2 added", "Owl 3 dropped");
    assertThat(lines.get(2).get("missing")).isEqualTo(JsonArray.of(JsonString.of("platform")));
    assertThat(lines.get(2).getString("camera")).isEqualTo("#3");
    assertThat(lines.get(0).has("missing")).isFalse();
    List<JsonObject> now = cameras(rig);
    assertThat(now).hasSize(2).noneMatch(c -> c.getString("id").equals(hawkCamera.toString()));
    assertThat(now).allMatch(c -> c.getString("state").equals("stopped"));
    JsonObject h = on(rig, hawk2);
    assertThat(h.getString("id")).isEqualTo(lines.get(0).getString("camera"));
    assertThat(h.getObject("settings").getString("target")).as("the target through remap").isEqualTo(boat2.toString());
    assertThat(h.getObject("settings").getString("output")).isEqualTo("fmv/out-a");
    assertThat(((JsonNumber) h.getObject("settings").get("azimuth")).doubleValue()).isEqualTo(33);
    assertThat(on(rig, eagle).getObject("settings").getString("mode")).isEqualTo("sweep");
    // the removed running camera sends nothing any more
    int sent = rig.ctx.channels().sentDeclared(SendTest.OUT).size();
    rig.ctx.advance(Duration.ofSeconds(1));
    assertThat(rig.ctx.channels().sentDeclared(SendTest.OUT)).hasSize(sent);
  }

  @Test
  @DisplayName("Criterion 52: a platform that already has a camera takes none; a target gone is kept (Target gone), an output not on offer is Output missing")
  void dropsAndKeeps() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.40, 62.50), null, null, "Eagle 2");
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    rig.camera(hawk, "\"mode\": \"trackObject\", \"target\": \"" + boat + "\"");
    rig.camera(eagle, "\"output\": \"fmv/out-a\"");
    JsonObject part = exported(rig);
    rig.delete(boat);
    rig.ctx.channels().removeOther(SendTest.OUT);
    rig.ctx.runUntilIdle();
    // merge onto the same cameras: both platforms have one, so both are dropped
    List<JsonObject> twice = lines(scenario(rig, part, Map.of(), "merge", EDITOR));
    assertThat(twice).extracting(l -> l.getString("outcome")).containsExactly("dropped", "dropped");
    assertThat(twice.get(0).getString("text")).contains("has a camera already");
    assertThat(cameras(rig)).hasSize(2);
    // as new: they come back, the target kept by its id as Target gone, the output kept as Output missing
    List<JsonObject> lines = lines(scenario(rig, part, Map.of(), "as-new", EDITOR));
    assertThat(lines.get(0).get("missing")).isEqualTo(JsonArray.of(JsonString.of("target")));
    assertThat(lines.get(0).getString("text")).contains("Target gone");
    assertThat(on(rig, hawk).getObject("settings").getString("target")).isEqualTo(boat.toString());
    assertThat(lines.get(1).get("missing")).isEqualTo(JsonArray.of(JsonString.of("output")));
    assertThat(on(rig, eagle).getBoolean("outputMissing")).isTrue();
  }

  @Test
  @DisplayName("Criterion 52: merge keeps the current cameras and refuses above 50 with nothing added; a newer format is refused whole; an empty part with as-new removes all")
  void mergeAndLimits() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    rig.camera(hawk, "");
    JsonObject part = exported(rig);
    UUID eagle = rig.track(rig.layer, Position.of(17.40, 62.50), null, null, "Eagle 2");
    List<JsonObject> merged = lines(scenario(rig, part, Map.of(hawk, eagle), "merge", EDITOR));
    assertThat(merged).extracting(l -> l.getString("outcome")).containsExactly("added");
    assertThat(cameras(rig)).hasSize(2);

    for (int i = 0; i < CameraWorker.MAX_CAMERAS - 2; i++) {
      rig.camera(rig.track(rig.layer, Position.of(16 + i * 0.01, 61), null, null, "T" + i), "");
    }
    UUID spare = rig.track(rig.layer, Position.of(15, 60), null, null, "Spare");
    FakeHttpExchange over = scenario(rig, part, Map.of(hawk, spare), "merge", EDITOR);
    // APS A: the workspace's "Scenario" is "Simulation" in every text a user sees.
    assertThat(Rig.answer(over, 409).getString("error")).contains("in the simulation; nothing was added").doesNotContainIgnoringCase("scenario");
    assertThat(cameras(rig)).hasSize(CameraWorker.MAX_CAMERAS);

    FakeHttpExchange newer = scenario(rig, part.with("formatVersion", JsonNumber.of(2)), Map.of(), "as-new", EDITOR);
    assertThat(Rig.answer(newer, 400).getString("error")).contains("newer");
    assertThat(cameras(rig)).as("refused whole: nothing removed").hasSize(CameraWorker.MAX_CAMERAS);
    assertThat(Rig.answer(scenario(rig, part, Map.of(), "replace", EDITOR), 400).getString("error")).contains("mode");

    assertThat(lines(scenario(rig, part.with("cameras", JsonArray.of()), Map.of(), "as-new", EDITOR))).isEmpty();
    assertThat(cameras(rig)).isEmpty();
  }

  @Test
  @DisplayName("Criterion 52: without edit both the export and the scenario's import are refused (403)")
  void withoutEdit() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    rig.camera(hawk, "");
    JsonObject part = exported(rig);
    assertThat(scenario(rig, part, Map.of(), "as-new", RUNNER).reply().status()).isEqualTo(403);
    FakeHttpExchange export = rig.ctx.call("/cameras/export", dev.emcc.sdk.http.Headers.empty(), RUNNER);
    rig.ctx.runUntilIdle();
    assertThat(export.reply().status()).isEqualTo(403);
    assertThat(cameras(rig)).hasSize(1);
  }

  @Test
  @DisplayName("Criterion 52: two cameras of one part on the same platform: the second is dropped (U2)")
  void twoOnOnePlatform() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.40, 62.50), null, null, "Eagle 2");
    rig.camera(hawk, "");
    rig.camera(eagle, "");
    JsonObject part = exported(rig);
    UUID one = rig.track(rig.layer, Position.of(17.31, 62.41), null, null, "One");
    List<JsonObject> lines = lines(scenario(rig, part, Map.of(hawk, one, eagle, one), "as-new", EDITOR));
    assertThat(lines).extracting(l -> l.getString("outcome")).containsExactly("added", "dropped");
    assertThat(lines.get(1).getString("text")).contains("has a camera already");
    assertThat(cameras(rig)).hasSize(1);
  }

  @Test
  @DisplayName("Criterion 52: remap's object missing falls back to the own id; entries that are not object ids are left out")
  void remapFallbackAndOddEntries() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    rig.camera(hawk, "");
    JsonObject part = exported(rig);
    var r = JsonObject.builder().put(hawk.toString(), JsonString.of(UUID.randomUUID().toString())).put("layer-7", JsonString.of("x"))
        .put(UUID.randomUUID().toString(), JsonNumber.of(3));
    JsonObject body = JsonObject.builder().put("part", part).put("remap", r.build()).put("mode", JsonString.of("as-new")).build();
    FakeHttpExchange call = rig.ctx.post("/cameras/scenario", dev.emcc.sdk.http.Headers.empty(), body, EDITOR);
    rig.ctx.runUntilIdle();
    assertThat(lines(call)).extracting(l -> l.getString("outcome")).containsExactly("added");
    on(rig, hawk);

    JsonObject notAnObject = JsonObject.builder().put("part", part).put("remap", JsonArray.of()).put("mode", JsonString.of("merge")).build();
    FakeHttpExchange refused = rig.ctx.post("/cameras/scenario", dev.emcc.sdk.http.Headers.empty(), notAnObject, EDITOR);
    rig.ctx.runUntilIdle();
    assertThat(Rig.answer(refused, 400).getString("error")).contains("the simulation's old ids").doesNotContainIgnoringCase("scenario");
  }

  @Test
  @DisplayName("Criterion 52: as-new with 50 cameras here and 50 in the part: the 50 are replaced")
  void asNewAtFifty() {
    Rig rig = rig();
    for (int i = 0; i < CameraWorker.MAX_CAMERAS; i++) {
      rig.camera(rig.track(rig.layer, Position.of(16 + i * 0.01, 61), null, null, "T" + i), "");
    }
    JsonObject part = exported(rig);
    List<JsonObject> lines = lines(scenario(rig, part, Map.of(), "as-new", EDITOR));
    assertThat(lines).hasSize(CameraWorker.MAX_CAMERAS).allMatch(l -> l.getString("outcome").equals("added"));
    assertThat(cameras(rig)).hasSize(CameraWorker.MAX_CAMERAS);
    assertThat(Rig.answer(scenario(rig, part, Map.of(), "merge", EDITOR), 409).getString("error")).contains("nothing was added");
  }
}
