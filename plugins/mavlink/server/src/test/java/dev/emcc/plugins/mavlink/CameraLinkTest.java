package dev.emcc.plugins.mavlink;

import static dev.emcc.plugins.mavlink.FlyingTest.PILOT;
import static dev.emcc.plugins.mavlink.FlyingTest.QUAD;
import static dev.emcc.plugins.mavlink.FlyingTest.command;
import static dev.emcc.plugins.mavlink.FlyingTest.of;
import static dev.emcc.plugins.mavlink.FlyingTest.post;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.ChannelSpec;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.testkit.TestJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The camera over a real loopback link, with {@code uav-simulation}'s camera-control channel as its
 * manifest declares it (the brief, functions 17 to 19; acceptance criteria 20, 21 and 24): the
 * items' ids, labels and rates, the components that answer, and a link without the channel.
 */
class CameraLinkTest {

  static final String KIND = "uav-simulation.camera-control";
  static final ChannelId CHANNEL = new ChannelId("uav-simulation", "camera-control");

  /** {@code uav-simulation}'s channel as its V1 offers it (its brief, function 27). */
  static ChannelInfo cameraControl() {
    return ChannelInfo.of("uav-simulation", ChannelSpec.of("camera-control", "Camera control", "uav-simulation").declaredKinds(Set.of(KIND)).kinds(Set.of()));
  }

  /** The kind's payload schema from {@code uav-simulation}'s own manifest, so the items are checked against the real contract. */
  static JsonObject schema() {
    try {
      JsonObject manifest = (JsonObject) TestJson.parse(Files.readString(Manifest.PLUGIN_FOLDER.resolveSibling("uav-simulation").resolve("plugin.json")));
      JsonObject kind = (JsonObject) ((JsonArray) manifest.get("channelKinds")).values().getFirst();
      assertThat(kind.get("name")).isEqualTo(JsonString.of("camera-control"));
      return (JsonObject) kind.get("payload");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static Rig rig(boolean channel) {
    var controller = Rig.controllerSocket();
    var ctx = Rig.builder(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), QUAD), true).build();
    ctx.channels().declare(KIND, schema());
    if (channel) {
      ctx.channels().addOther(cameraControl());
    }
    return new Rig(ctx, controller).started();
  }

  static List<DeclaredItem> items(Rig rig) {
    return rig.ctx.channels().sentDeclared(CHANNEL);
  }

  static JsonObject pointing(DeclaredItem item) {
    return (JsonObject) item.payload().get("pointing");
  }

  static double number(JsonObject o, String member) {
    return ((JsonNumber) o.get(member)).doubleValue();
  }

  static List<Integer> heartbeatComponents(List<Rig.Received> received) {
    return of(received, Messages.HEARTBEAT.id()).stream().map(Frame::component).distinct().sorted().toList();
  }

  static MavMessage commandTo(int component, int command, double... params) {
    MavMessage.Builder b = MavMessage.of(Messages.COMMAND_LONG).set("target_system", 1).set("target_component", component).set("command", command);
    for (int i = 0; i < 7; i++) {
      b.set("param" + (i + 1), i < params.length ? params[i] : Double.NaN);
    }
    return b.build();
  }

  static int listen(Rig rig) {
    var link = (JsonObject) ((JsonArray) rig.ctx.settings().get("links")).values().getFirst();
    return (int) ((JsonNumber) ((JsonObject) link.get("listen")).get("port")).longValueExact();
  }

  @Test
  void criteria20and21_itemsCarryTheVehiclesIdAndLabelAtMostTenASecond() {
    try (Rig rig = rig(true)) {
      rig.seconds(2);
      assertThat(items(rig)).as("nothing before a hand-over or a command").isEmpty();
      assertThat(heartbeatComponents(rig.receive())).containsExactly(Mav.COMP_AUTOPILOT, Mav.COMP_CAMERA, Mav.COMP_GIMBAL);

      post(rig, "hand-over", PILOT);
      rig.seconds(3);
      int handedOver = items(rig).size();
      assertThat(handedOver).as("neutral once a second").isBetween(2, 4);
      DeclaredItem neutral = items(rig).getLast();
      MapObject vehicle = rig.vehicles().getFirst();
      assertThat(neutral.kind()).isEqualTo(KIND);
      assertThat(neutral.id()).isEqualTo(vehicle.id());
      assertThat(neutral.label()).isEqualTo(vehicle.content().label());
      assertThat(number(pointing(neutral), "azimuth")).isZero();

      assertThat(command(rig, Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, -30, 90, Double.NaN, Double.NaN, 0, 0, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
      rig.seconds(0.2);
      DeclaredItem pointed = items(rig).getLast();
      assertThat(number(pointing(pointed), "azimuth")).isEqualTo(90);
      assertThat(number(pointing(pointed), "depression")).isEqualTo(30);
      assertThat(pointed.payload().get("relativeTo")).isNull();
      assertThat(pointing(pointed).get("relativeTo")).isEqualTo(JsonString.of("vehicle"));
      command(rig, Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, -30, 90, Double.NaN, Double.NaN, Mav.GIMBAL_FLAG_YAW_LOCK, 0, 0);
      rig.seconds(0.2);
      assertThat(pointing(items(rig).getLast()).get("relativeTo")).isEqualTo(JsonString.of("north"));

      // A yaw rate of 10°/s for 2 s: 20° more, at most 10 items a second.
      command(rig, Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, Double.NaN, Double.NaN, Double.NaN, 10, 0, 0, 0);
      int before = items(rig).size();
      double start = number(pointing(items(rig).getLast()), "azimuth");
      rig.secondsPaced(2);
      command(rig, Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, Double.NaN, Double.NaN, Double.NaN, 0, 0, 0, 0);
      rig.seconds(0.2);
      int turning = items(rig).size() - before;
      assertThat(turning).as("items while turning").isBetween(15, 22);
      assertThat(number(pointing(items(rig).getLast()), "azimuth") - start).isCloseTo(20, within(0.5));

      // Unchanged: once a second, also once taken back (it holds a commanded state).
      post(rig, "take-back", PILOT);
      int still = items(rig).size();
      rig.seconds(3);
      assertThat(items(rig).size() - still).isBetween(2, 4);
      assertThat(rig.counters()).containsEntry("camera: items sent", (long) items(rig).size());
    }
  }

  @Test
  void eachComponentAnswersForItselfAndTheZoomChangesTheFieldOfView() {
    try (Rig rig = rig(true)) {
      post(rig, "hand-over", PILOT);
      rig.receive();
      rig.sendFromController(listen(rig), commandTo(Mav.COMP_CAMERA, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 100));
      rig.sendFromController(listen(rig), commandTo(Mav.COMP_CAMERA, Mav.CMD_REQUEST_MESSAGE, Messages.CAMERA_INFORMATION.id()));
      rig.sendFromController(listen(rig), commandTo(Mav.COMP_AUTOPILOT, Mav.CMD_REQUEST_MESSAGE, Messages.GIMBAL_MANAGER_INFORMATION.id()));
      // The frames come over a real socket: wait until the link took all three before the fake clock moves on.
      rig.await(() -> rig.counters().getOrDefault("commands: accepted", 0L) >= 3, "the three commands taken");
      rig.seconds(1); // the manager's status goes once a second
      List<Rig.Received> got = rig.receive();
      List<Frame> acks = of(got, Messages.COMMAND_ACK.id());
      assertThat(acks).extracting(f -> f.message().integer("result")).containsOnly((long) Mav.RESULT_ACCEPTED);
      assertThat(acks).extracting(Frame::component).containsExactly(Mav.COMP_CAMERA, Mav.COMP_CAMERA, Mav.COMP_AUTOPILOT);
      assertThat(of(got, Messages.CAMERA_INFORMATION.id())).extracting(Frame::component).containsExactly(Mav.COMP_CAMERA);
      assertThat(of(got, Messages.GIMBAL_MANAGER_INFORMATION.id())).extracting(Frame::component).containsExactly(Mav.COMP_AUTOPILOT);
      assertThat(of(got, Messages.GIMBAL_DEVICE_ATTITUDE_STATUS.id())).isNotEmpty().extracting(Frame::component).containsOnly(Mav.COMP_GIMBAL);
      assertThat(of(got, Messages.GIMBAL_MANAGER_STATUS.id())).extracting(Frame::component).containsOnly(Mav.COMP_AUTOPILOT);
      JsonObject fov = (JsonObject) items(rig).getLast().payload().get("fieldOfView");
      assertThat(number(fov, "horizontal")).isEqualTo(3);
    }
  }

  @Test
  void criterion24_withoutTheChannelNoCameraButTheVehicleFlies() {
    try (Rig rig = rig(false)) {
      post(rig, "hand-over", PILOT);
      rig.seconds(2);
      assertThat(heartbeatComponents(rig.receive())).containsExactly(Mav.COMP_AUTOPILOT);
      assertThat(command(rig, Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, -30, 90, Double.NaN, Double.NaN, 0, 0, 0)).isEqualTo(Mav.RESULT_UNSUPPORTED);
      assertThat(command(rig, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 50)).isEqualTo(Mav.RESULT_UNSUPPORTED);
      assertThat(command(rig, Mav.CMD_REQUEST_MESSAGE, Messages.CAMERA_INFORMATION.id())).isEqualTo(Mav.RESULT_UNSUPPORTED);
      assertThat(command(rig, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 30)).isEqualTo(Mav.RESULT_ACCEPTED);
      rig.seconds(3);
      assertThat(rig.vehicles().getFirst().content().geometry().toString()).doesNotContain("10.0]"); // climbing

      // The channel comes: the camera with it.
      rig.ctx.channels().addOther(cameraControl());
      rig.seconds(2);
      assertThat(heartbeatComponents(rig.receive())).containsExactly(Mav.COMP_AUTOPILOT, Mav.COMP_CAMERA, Mav.COMP_GIMBAL);
      assertThat(command(rig, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 50)).isEqualTo(Mav.RESULT_ACCEPTED);
      rig.seconds(1);
      assertThat(items(rig)).isNotEmpty();

      // And goes: the camera with it.
      rig.ctx.channels().removeOther(CHANNEL);
      rig.seconds(1);
      rig.receive();
      rig.seconds(2);
      assertThat(heartbeatComponents(rig.receive())).containsExactly(Mav.COMP_AUTOPILOT);
    }
  }

  @Test
  void aWrongFieldOfViewRangeTurnsTheCameraOffAndSaysSo() {
    var controller = Rig.controllerSocket();
    String vehicle = QUAD.replace("}}", "}, \"camera\": {\"widestFieldOfView\": 2, \"narrowestFieldOfView\": 30}}");
    var ctx = Rig.builder(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), vehicle), true).build();
    ctx.channels().declare(KIND, schema());
    ctx.channels().addOther(cameraControl());
    try (Rig rig = new Rig(ctx, controller).started()) {
      rig.seconds(2);
      assertThat(heartbeatComponents(rig.receive())).containsExactly(Mav.COMP_AUTOPILOT);
      assertThat(rig.status()).contains("camera off, narrowest field of view above the widest: Hawk 1");
      assertThat(rig.ctx.pluginStatus().state()).isEqualTo(dev.emcc.sdk.PluginState.DEGRADED);
    }
  }
}
