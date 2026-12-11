package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.uavsimulation.pose.FieldOfView;
import dev.emcc.plugins.uavsimulation.pose.Frame;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelState;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.TestJson;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * M11's camera-control channel and the Controlled mode (brief section 12, functions 26 to 30;
 * criteria 46 to 51), with the plugin's own kind declared from its manifest and {@code fmv}'s
 * {@code camera-pose} for the poses. The kit checks a subset of JSON Schema; the web part's test
 * checks the kind's whole schema (criterion 46), as ECore does.
 */
class ControlTest {

  private static final ChannelId CONTROL = new ChannelId("uav-simulation", "camera-control");
  private static final Position AT = Position.of(17.30, 62.40, 1000);

  private static final String VEHICLE = "{\"time\": \"2026-12-07T10:15:30.040Z\", \"pointing\": {\"azimuth\": 90, \"depression\": 30, \"relativeTo\": \"vehicle\"},"
      + " \"fieldOfView\": {\"horizontal\": 12.5}}";
  private static final String NORTH = VEHICLE.replace("vehicle", "north");
  private static final String LOOK_AT = "{\"time\": \"2026-12-07T10:15:31.040Z\", \"lookAt\": [17.31, 62.41, 0], \"fieldOfView\": {\"horizontal\": 12.5}}";

  private static Rig rig() {
    Rig rig = new Rig();
    rig.ctx.channels().declare(CameraWorker.KIND, SendTest.schema());
    rig.ctx.channels().addOther(SendTest.fmvOut(SendTest.OUT, "UAV North (out)"));
    return rig.started();
  }

  private static void command(Rig rig, UUID platform, String payload) {
    rig.ctx.channels().deliver(CONTROL, new DeclaredItem(UavSimulationPlugin.CONTROL_KIND, platform, rig.ctx.defaultLabel(), (JsonObject) TestJson.parse(payload)));
    rig.ctx.runUntilIdle();
  }

  private static JsonObject lastPose(Rig rig) {
    List<DeclaredItem> sent = rig.ctx.channels().sentDeclared(SendTest.OUT);
    assertThat(sent).as("poses sent").isNotEmpty();
    return sent.get(sent.size() - 1).payload();
  }

  private static double num(JsonObject o, String member, String name) {
    return ((JsonNumber) o.getObject(member).get(name)).doubleValue();
  }

  /** A Controlled camera on a still platform heading 45°, Fixed angles' settings 10° and 20°, sending to fmv. */
  private static UUID controlled(Rig rig, UUID track) {
    return rig.camera(track, "\"mode\": \"controlled\", \"azimuth\": 10, \"depression\": 20, \"horizontalFov\": 30, \"output\": \"fmv/out-a\"");
  }

  @Test
  @DisplayName("Criterion 46: the manifest declares camera-control; both examples pass; depression 91, relativeTo east and an unknown member do not")
  void kind() {
    JsonObject schema = Manifest.kindSchema("camera-control");
    assertThat(schema.getString("type")).isEqualTo("object");
    assertThat(schema.get("additionalProperties")).isEqualTo(JsonBoolean.FALSE);
    Rig rig = rig();
    UUID track = rig.track(rig.layer, AT, 45.0, null, "Hawk 1");
    command(rig, track, VEHICLE);
    command(rig, track, LOOK_AT);
    // The kit checks these keywords; oneOf (both or neither), the pattern and prefixItems are checked in the web part's test.
    for (String bad : List.of(VEHICLE.replace("\"depression\": 30", "\"depression\": 91"), VEHICLE.replace("vehicle", "east"),
        VEHICLE.replace("\"fieldOfView\"", "\"zoom\": 2, \"fieldOfView\""), VEHICLE.replace("12.5", "121"))) {
      assertThatThrownBy(() -> command(rig, track, bad)).as(bad).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("does not match its schema");
    }
  }

  @Test
  @DisplayName("Criterion 47: the plugin offers camera-control taking only uav-simulation.camera-control, READY, with no camera at all")
  void channel() {
    Rig rig = rig();
    assertThat(((dev.emcc.sdk.json.JsonArray) rig.get().get("cameras")).size()).isZero();
    ChannelInfo info = rig.ctx.channels().offered().stream().filter(c -> c.id().equals(CONTROL)).findFirst().orElseThrow();
    assertThat(info.declaredKinds()).isEqualTo(Set.of("uav-simulation.camera-control"));
    assertThat(info.kinds()).isEmpty();
    assertThat(info.state()).isEqualTo(ChannelState.READY);
    assertThat(info.stateDetail()).isEmpty();
    assertThat(info.outputType()).isEqualTo("uav-simulation");
    // never an output for the poses: the cameras' outputs are the channels that take fmv.camera-pose
    assertThat(rig.get().get("outputs").toString()).doesNotContain("camera-control");
    rig.plugin.stop();
    assertThat(rig.ctx.channels().offered()).as("withdrawn at stop").noneMatch(c -> c.id().equals(CONTROL));
  }

  @Test
  @DisplayName("Criteria 48 and 50: before any item Fixed angles' settings; then the item's angles (vehicle, then north) and its field of view; held 60 s after items stop")
  void angles() {
    Rig rig = rig();
    UUID track = rig.track(rig.layer, AT, 45.0, null, "Hawk 1");
    UUID camera = controlled(rig, track);
    assertThat(rig.camera(camera).get("commanded")).isEqualTo(JsonBoolean.FALSE);
    Rig.answer(rig.post("/cameras/" + camera + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(200));
    JsonObject before = lastPose(rig);
    assertThat(num(before, "pointing", "azimuth")).isEqualTo(10);
    assertThat(num(before, "pointing", "depression")).isEqualTo(20);
    assertThat(num(before, "fieldOfView", "horizontal")).isEqualTo(30);

    command(rig, track, VEHICLE);
    rig.ctx.advance(Duration.ofMillis(40));
    JsonObject p = lastPose(rig);
    assertThat(num(p, "pointing", "azimuth")).isEqualTo(90);
    assertThat(num(p, "pointing", "depression")).isEqualTo(30);
    assertThat(num(p, "fieldOfView", "horizontal")).as("the item's replaces the setting").isEqualTo(12.5);
    assertThat(num(p, "fieldOfView", "vertical")).as("the vertical follows from the frame").isCloseTo(FieldOfView.vertical(12.5, Frame.DEFAULT), within(1e-9));
    assertThat(rig.camera(camera).get("commanded")).isEqualTo(JsonBoolean.TRUE);

    command(rig, track, NORTH);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(num(lastPose(rig), "pointing", "azimuth")).as("north 90° on a heading of 45°").isCloseTo(45, within(1e-9));

    rig.ctx.advance(Duration.ofSeconds(60));
    JsonObject held = lastPose(rig);
    assertThat(num(held, "pointing", "azimuth")).as("held with no time-out").isCloseTo(45, within(1e-9));
    assertThat(num(held, "pointing", "depression")).isEqualTo(30);
    assertThat(num(held, "fieldOfView", "horizontal")).isEqualTo(12.5);
    // the setting itself is unchanged: the item replaces it only while the camera is Controlled
    assertThat(num(rig.camera(camera), "settings", "horizontalFov")).isEqualTo(30);
  }

  @Test
  @DisplayName("Criterion 49: look at, latitude ≠ longitude, end to end: north of a platform at [17.30, 62.40], 1 000 m: azimuth 0°, depression about 41.9°")
  void lookAt() {
    Rig rig = rig();
    UUID track = rig.track(rig.layer, AT, 0.0, null, "Hawk 1");
    UUID camera = controlled(rig, track);
    Rig.answer(rig.post("/cameras/" + camera + "/start", "{}"), 200);
    command(rig, track, LOOK_AT.replace("17.31", "17.30"));
    rig.ctx.advance(Duration.ofMillis(40));
    JsonObject p = lastPose(rig);
    assertThat(num(p, "pointing", "azimuth")).isCloseTo(0, within(1e-6));
    assertThat(num(p, "pointing", "depression")).isCloseTo(41.9, within(0.05));
    command(rig, track, LOOK_AT.replace("62.41", "62.40"));
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(num(lastPose(rig), "pointing", "azimuth")).as("east: the axes are not swapped").isCloseTo(90, within(0.1));
  }

  @Test
  @DisplayName("Criterion 51: items for a platform with no camera, or a camera in another mode, are dropped and counted; a stopped Controlled camera uses its newest at start")
  void dropped() {
    Rig rig = rig();
    UUID bare = rig.track(rig.layer, Position.of(17.35, 62.42, 800), 0.0, null, "No camera");
    UUID fixedTrack = rig.track(rig.layer, Position.of(17.36, 62.43, 800), 0.0, null, "Fixed");
    UUID fixed = rig.camera(fixedTrack, "\"azimuth\": 10, \"depression\": 20");
    UUID track = rig.track(rig.layer, AT, 45.0, null, "Hawk 1");
    UUID camera = controlled(rig, track);
    command(rig, bare, VEHICLE);
    command(rig, fixedTrack, VEHICLE);
    command(rig, UUID.randomUUID(), VEHICLE);
    command(rig, track, VEHICLE); // stopped: kept as its newest (U16)
    assertThat(rig.camera(camera).get("commanded")).isEqualTo(JsonBoolean.TRUE);
    assertThat(rig.camera(fixed).get("commanded")).isEqualTo(JsonBoolean.FALSE);
    Rig.answer(rig.post("/cameras/" + camera + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(num(lastPose(rig), "pointing", "azimuth")).as("starts where the controller pointed it").isEqualTo(90);
    rig.ctx.advance(Duration.ofMinutes(1));
    assertThat(rig.ctx.effectiveStatus().detail()).contains("camera-control 1 received, 3 dropped");
  }

  @Test
  @DisplayName("U16: a camera that leaves Controlled drops its command; back in Controlled it starts again from Fixed angles' settings")
  void leavingControlled() {
    Rig rig = rig();
    UUID track = rig.track(rig.layer, AT, 45.0, null, "Hawk 1");
    UUID camera = controlled(rig, track);
    command(rig, track, VEHICLE);
    Rig.answer(rig.post("/cameras/" + camera, "{\"mode\": \"fixed\"}"), 200);
    assertThat(rig.camera(camera).get("commanded")).isEqualTo(JsonBoolean.FALSE);
    Rig.answer(rig.post("/cameras/" + camera, "{\"mode\": \"controlled\"}"), 200);
    Rig.answer(rig.post("/cameras/" + camera + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(num(lastPose(rig), "pointing", "azimuth")).isEqualTo(10);
    // a change that keeps Controlled and the platform keeps the command
    command(rig, track, VEHICLE);
    Rig.answer(rig.post("/cameras/" + camera, "{\"mission\": \"Recce\"}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(num(lastPose(rig), "pointing", "azimuth")).isEqualTo(90);
    assertThat(rig.camera(camera).getObject("settings").getString("mode")).isEqualTo("controlled");
  }
}
