package dev.emcc.plugins.mavlink;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNull;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.TestJson;
import java.net.DatagramSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Missions over a real loopback link (the brief, K5): the upload as the controller sends it, the
 * counter, the plugin document, {@code GET vehicles}' mission and {@code GET vehicles/{id}/mission},
 * the run's reports, and the mission after a restart, not running (acceptance criterion 30).
 */
class MissionLinkTest {

  static final User VIEWER = User.of("u-3", "Viewer", Set.of("plugin.mavlink.view", "plugin.simulator.view"));

  private static int listen(Rig rig) {
    var link = (JsonObject) ((JsonArray) rig.ctx.settings().get("links")).values().getFirst();
    return (int) ((JsonNumber) ((JsonObject) link.get("listen")).get("port")).longValueExact();
  }

  private static List<Frame> of(List<Rig.Received> got, int id) {
    return got.stream().map(Rig.Received::frame).filter(f -> f.message().id() == id && f.system() == 1).toList();
  }

  /** The controller uploads the items as the vehicle asks for them; the MISSION_ACK's result. */
  private static int upload(Rig rig, List<MavMessage> items) {
    rig.receive();
    rig.sendFromController(listen(rig), MissionTestItems.count(items.size()));
    for (int i = 0; i <= items.size(); i++) {
      rig.settle();
      List<Rig.Received> got = rig.receive();
      List<Frame> acks = of(got, Messages.MISSION_ACK.id());
      if (!acks.isEmpty()) {
        return (int) acks.getFirst().message().integer("type");
      }
      List<Frame> asked = of(got, Messages.MISSION_REQUEST_INT.id());
      assertThat(asked).as("one request").hasSize(1);
      rig.sendFromController(listen(rig), items.get((int) asked.getFirst().message().integer("seq")));
    }
    throw new AssertionError("no MISSION_ACK");
  }

  private static JsonObject get(Rig rig, String path, User user, int status) {
    FakeHttpExchange x = rig.ctx.call(path, user);
    rig.settle();
    assertThat(x.reply().status()).as(path).isEqualTo(status);
    return status == 200 ? (JsonObject) TestJson.parse(new String(x.reply().body().toArray(), StandardCharsets.UTF_8)) : JsonObject.empty();
  }

  private static JsonObject mission(JsonObject vehicles) {
    JsonObject link = (JsonObject) ((JsonArray) vehicles.get("links")).values().getFirst();
    JsonObject vehicle = (JsonObject) ((JsonArray) link.get("vehicles")).values().getFirst();
    return (JsonObject) vehicle.get("mission");
  }

  @Test
  void criterion30_anUploadIsCountedKeptServedAndSurvivesARestartNotRunning() {
    DatagramSocket controller = Rig.controllerSocket();
    Rig first = new Rig(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), FlyingTest.QUAD), controller, true).started();
    first.seconds(1);
    assertThat(mission(get(first, "/vehicles", VIEWER, 200))).isEqualTo(JsonObject.builder().put("count", JsonNumber.of(0))
        .put("current", JsonNull.INSTANCE).put("version", JsonNumber.of(0)).build());

    assertThat(upload(first, MissionTestItems.five())).isEqualTo(Mav.MISSION_ACCEPTED);
    assertThat(first.counters()).containsEntry("missions uploaded", 1L);
    assertThat(first.ctx.documents().stored()).containsKey("mission.v-1");
    first.seconds(1.1);
    JsonObject summary = mission(get(first, "/vehicles", VIEWER, 200));
    assertThat(summary.get("count")).isEqualTo(JsonNumber.of(5));
    assertThat(summary.get("current")).isEqualTo(JsonNumber.of(0));
    assertThat(summary.get("version")).isEqualTo(JsonNumber.of(1));

    // The overlay's endpoint: positions in longitude, latitude order, heights HAE (home is at 10 m).
    JsonObject served = get(first, "/vehicles/v-1/mission", VIEWER, 200);
    List<?> items = ((JsonArray) served.get("items")).values();
    assertThat(items).hasSize(5);
    JsonObject second = (JsonObject) items.get(2);
    assertThat(second.get("command")).isEqualTo(JsonNumber.of(Mav.CMD_NAV_WAYPOINT));
    assertThat(((JsonArray) second.get("position")).values()).extracting(v -> ((JsonNumber) v).doubleValue()).containsExactly(17.3040, 62.4020);
    assertThat(((JsonNumber) second.get("height")).doubleValue()).isEqualTo(50.0);
    assertThat(((JsonObject) items.get(4)).get("position")).isEqualTo(JsonNull.INSTANCE); // the return
    get(first, "/vehicles/v-1/mission", User.of("u-2", "Viewer", Set.of("plugin.mavlink.view")), 403);
    get(first, "/vehicles/nobody/mission", VIEWER, 404);

    // Run it a little: the take-off is reported reached, and MISSION_CURRENT follows the current item.
    FlyingTest.post(first, "hand-over", FlyingTest.PILOT);
    assertThat(FlyingTest.command(first, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(FlyingTest.command(first, Mav.CMD_MISSION_START, 0, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    first.seconds(15);
    List<Rig.Received> got = first.receive();
    assertThat(of(got, Messages.MISSION_ITEM_REACHED.id())).extracting(f -> f.message().integer("seq")).contains(0L);
    MavMessage current = of(got, Messages.MISSION_CURRENT.id()).getLast().message();
    assertThat(current.integer("seq")).isEqualTo(1);
    assertThat(current.integer("total")).isEqualTo(5);
    assertThat(current.integer("mission_state")).isEqualTo(Mav.MISSION_STATE_ACTIVE);

    first.plugin.stop();
    first.ctx.connections().stopAll();
    var again = Rig.builder(first.ctx.settings(), true).build();
    first.ctx.documents().stored().forEach(again.documents()::seed);
    first.ctx.store().layers().forEach(again.store()::seed);
    first.ctx.store().objects().forEach(again.store()::seed);
    try (Rig restarted = new Rig(again, controller)) {
      restarted.started();
      restarted.seconds(1.1);
      MavMessage after = of(restarted.receive(), Messages.MISSION_CURRENT.id()).getLast().message();
      assertThat(after.integer("total")).isEqualTo(5);
      assertThat(after.integer("seq")).isZero();
      assertThat(after.integer("mission_state")).isEqualTo(Mav.MISSION_STATE_NOT_STARTED);
      assertThat(mission(get(restarted, "/vehicles", VIEWER, 200)).get("version")).isEqualTo(JsonNumber.of(1));
      restarted.sendFromController(listen(restarted), MavMessage.of(Messages.MISSION_REQUEST_LIST).set("target_system", 1).set("target_component", 1).build());
      restarted.settle();
      assertThat(of(restarted.receive(), Messages.MISSION_COUNT.id()).getFirst().message().integer("count")).isEqualTo(5);
    }
  }

  @Test
  void takenBackOnTheGroundTheVehicleLeavesItsMissionSoALaterArmStartsNothing() {
    // STPA-9 (the external review): function 22's "taken back, it stops its mission" also on the ground. Before the fix
    // a vehicle waiting disarmed in Mission mode kept it, so the next arm after a later hand-over took off.
    DatagramSocket controller = Rig.controllerSocket();
    try (Rig rig = new Rig(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), FlyingTest.QUAD), controller, true).started()) {
      assertThat(upload(rig, MissionTestItems.five())).isEqualTo(Mav.MISSION_ACCEPTED);
      FlyingTest.post(rig, "hand-over", FlyingTest.PILOT);
      assertThat(FlyingTest.command(rig, Mav.CMD_MISSION_START, 0, 0)).as("disarmed on the ground: it waits").isEqualTo(Mav.RESULT_ACCEPTED);
      rig.seconds(1.1);
      assertThat(of(rig.receive(), Messages.HEARTBEAT.id()).getLast().message().integer("custom_mode")).isEqualTo(Mav.px4CustomMode(4, 4));

      assertThat(FlyingTest.post(rig, "take-back", FlyingTest.PILOT).reply().status()).isEqualTo(200);
      rig.seconds(1.1);
      List<Rig.Received> got = rig.receive();
      assertThat(of(got, Messages.HEARTBEAT.id()).getLast().message().integer("custom_mode")).as("Ready").isEqualTo(Mav.px4CustomMode(4, 1));
      assertThat(of(got, Messages.MISSION_CURRENT.id()).getLast().message().integer("mission_state"))
          .as("the mission stays, not running").isEqualTo(Mav.MISSION_STATE_NOT_STARTED);

      FlyingTest.post(rig, "hand-over", FlyingTest.PILOT);
      assertThat(FlyingTest.command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
      rig.seconds(3);
      assertThat(of(rig.receive(), Messages.EXTENDED_SYS_STATE.id()).getLast().message().integer("landed_state"))
          .as("armed later, it stays on the ground").isEqualTo(Mav.LANDED_ON_GROUND);
      assertThat(mission(get(rig, "/vehicles", VIEWER, 200)).get("count")).isEqualTo(JsonNumber.of(5));
    }
  }

  /** Criterion 30's mission, as {@code MissionTest} has it: take-off, three waypoints (latitude ≠ longitude), return. */
  static final class MissionTestItems {
    private MissionTestItems() {}

    static MavMessage count(int n) {
      return MavMessage.of(Messages.MISSION_COUNT).set("target_system", 1).set("target_component", 1).set("count", n).build();
    }

    static MavMessage item(int seq, int frame, int command, double lat, double lon, double z) {
      return MavMessage.of(Messages.MISSION_ITEM_INT).set("target_system", 1).set("target_component", 1).set("seq", seq).set("frame", frame)
          .set("command", command).set("autocontinue", 1).set("x", Math.round(lat * 1e7)).set("y", Math.round(lon * 1e7)).set("z", z).build();
    }

    static List<MavMessage> five() {
      int rel = Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;
      return List.of(item(0, rel, Mav.CMD_NAV_TAKEOFF, 0, 0, 30), item(1, rel, Mav.CMD_NAV_WAYPOINT, 62.4020, 17.3000, 30),
          item(2, rel, Mav.CMD_NAV_WAYPOINT, 62.4020, 17.3040, 40), item(3, rel, Mav.CMD_NAV_WAYPOINT, 62.4000, 17.3040, 40),
          item(4, Mav.FRAME_MISSION, Mav.CMD_NAV_RETURN_TO_LAUNCH, 0, 0, 0));
    }
  }
}
