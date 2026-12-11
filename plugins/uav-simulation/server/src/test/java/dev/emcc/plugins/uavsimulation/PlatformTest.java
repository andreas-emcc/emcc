package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.Position;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M11's V3 (brief function 34, criterion 53): a camera moved to another platform with {@code POST /cameras/{id}}. */
class PlatformTest {

  private static Rig rig() {
    Rig rig = new Rig();
    rig.ctx.channels().declare(CameraWorker.KIND, SendTest.schema());
    rig.ctx.channels().addOther(SendTest.fmvOut(SendTest.OUT, "UAV North (out)"));
    return rig.started();
  }

  private static JsonObject lastPose(Rig rig) {
    List<DeclaredItem> sent = rig.ctx.channels().sentDeclared(SendTest.OUT);
    assertThat(sent).isNotEmpty();
    return sent.get(sent.size() - 1).payload();
  }

  private static double lon(JsonObject pose) {
    return ((JsonNumber) ((JsonArray) pose.getObject("platform").get("position")).get(0)).doubleValue();
  }

  @Test
  @DisplayName("Criterion 53: another Simulation symbol's id moves the camera and keeps its settings; a running camera goes on from the new platform")
  void moves() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40, 800), null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.60, 62.70, 900), null, null, "Eagle 2");
    UUID camera = rig.camera(hawk, "\"azimuth\": 33, \"depression\": 44, \"mission\": \"Recce\", \"output\": \"fmv/out-a\", \"overlay\": true");
    JsonObject before = rig.camera(camera).getObject("settings");
    Rig.answer(rig.post("/cameras/" + camera + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(lon(lastPose(rig))).isCloseTo(17.30, within(1e-9));

    JsonObject moved = Rig.answer(rig.post("/cameras/" + camera, "{\"platform\": \"" + eagle + "\"}"), 200);
    assertThat(moved.getString("platform")).isEqualTo(eagle.toString());
    assertThat(moved.getString("platformName")).isEqualTo("Eagle 2");
    assertThat(moved.getObject("settings")).as("the other settings are kept").isEqualTo(before);
    assertThat(moved.getBoolean("running")).isTrue();
    rig.ctx.advance(Duration.ofMillis(40));
    JsonObject pose = lastPose(rig);
    assertThat(lon(pose)).as("the next pose from the new platform").isCloseTo(17.60, within(1e-9));
    assertThat(pose.getObject("platform").getString("name")).isEqualTo("Eagle 2");
    assertThat(((JsonNumber) pose.getObject("pointing").get("azimuth")).doubleValue()).isEqualTo(33);
    // the old platform takes a camera again (U2)
    rig.camera(hawk, "");
  }

  @Test
  @DisplayName("Criterion 53: a platform that has a camera, the camera's own target, or an object outside Simulation is refused with the reason")
  void refused() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), null, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.40, 62.50), null, null, "Eagle 2");
    UUID boat = rig.track(rig.layer, Position.of(17.35, 62.45), null, null, "Boat");
    UUID ship = rig.track(rig.viewLayer, Position.of(17.36, 62.46), null, null, "Ship");
    UUID camera = rig.camera(hawk, "\"mode\": \"trackObject\", \"target\": \"" + boat + "\"");
    UUID other = rig.camera(eagle, "");

    JsonObject taken = Rig.answer(rig.post("/cameras/" + camera, "{\"platform\": \"" + eagle + "\"}"), 409);
    assertThat(taken.getString("field")).isEqualTo("platform");
    assertThat(taken.getString("camera")).isEqualTo(other.toString());

    JsonObject target = Rig.answer(rig.post("/cameras/" + camera, "{\"platform\": \"" + boat + "\"}"), 400);
    assertThat(target.getString("field")).isEqualTo("platform");
    assertThat(target.getString("error")).contains("target");

    JsonObject outside = Rig.answer(rig.post("/cameras/" + camera, "{\"platform\": \"" + ship + "\"}"), 404);
    assertThat(outside.getString("field")).isEqualTo("platform");
    assertThat(outside.getString("error")).contains("Simulation");

    assertThat(rig.camera(camera).getString("platform")).as("nothing changed").isEqualTo(hawk.toString());
    // moving onto the target together with a new target is a move
    UUID buoy = rig.track(rig.layer, Position.of(17.37, 62.47), null, null, "Buoy");
    Rig.answer(rig.post("/cameras/" + camera, "{\"platform\": \"" + boat + "\", \"target\": \"" + buoy + "\"}"), 200);
    assertThat(rig.camera(camera).getString("platform")).isEqualTo(boat.toString());
  }

  @Test
  @DisplayName("Function 34 with U16: a Controlled camera moved to another platform drops its command")
  void movedControlledCamera() {
    Rig rig = rig();
    UUID hawk = rig.track(rig.layer, Position.of(17.30, 62.40), 0.0, null, "Hawk 1");
    UUID eagle = rig.track(rig.layer, Position.of(17.40, 62.50), 0.0, null, "Eagle 2");
    UUID camera = rig.camera(hawk, "\"mode\": \"controlled\"");
    rig.ctx.channels().deliver(new dev.emcc.sdk.channel.ChannelId("uav-simulation", "camera-control"), new DeclaredItem(UavSimulationPlugin.CONTROL_KIND, hawk,
        rig.ctx.defaultLabel(), (JsonObject) dev.emcc.sdk.testkit.TestJson.parse("{\"time\": \"2026-12-07T10:15:30.040Z\", \"pointing\": {\"azimuth\": 90, "
            + "\"depression\": 30, \"relativeTo\": \"vehicle\"}, \"fieldOfView\": {\"horizontal\": 12.5}}")));
    rig.ctx.runUntilIdle();
    assertThat(rig.camera(camera).getBoolean("commanded")).isTrue();
    Rig.answer(rig.post("/cameras/" + camera, "{\"platform\": \"" + eagle + "\"}"), 200);
    assertThat(rig.camera(camera).getBoolean("commanded")).isFalse();
  }
}
