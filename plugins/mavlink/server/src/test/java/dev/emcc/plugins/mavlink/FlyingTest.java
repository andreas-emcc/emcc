package dev.emcc.plugins.mavlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.ChangeRejection;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import java.net.DatagramSocket;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Flying over a real loopback link (the brief, K2): handing a vehicle over (brought forward from K4,
 * the owner in PCA-mavlink's session, 2026-12-07), taking off from the controller, the saves once a
 * second, the restart and the telemetry's rates (acceptance criteria 12, 17, 18 and 19).
 */
class FlyingTest {

  static final String QUAD = """
      {"id": "v-1", "name": "Hawk 1", "systemId": 1, "home": {"longitude": 17.30, "latitude": 62.40, "height": 10}}""";

  private static Rig rig(DatagramSocket controller, int listen, String vehicles, double geoidHeight) {
    JsonObject settings = Rig.udpLink(listen, controller.getLocalPort(), vehicles);
    if (geoidHeight != 0) {
      settings = (JsonObject) dev.emcc.sdk.testkit.TestJson.parse(
          dev.emcc.sdk.testkit.TestJson.write(settings).replace("\"vehicles\"", "\"geoidHeight\": " + geoidHeight + ", \"vehicles\""));
    }
    return new Rig(settings, controller, true).started();
  }

  private static Rig rig(String vehicles) {
    return rig(Rig.controllerSocket(), Rig.freeUdpPort(), vehicles, 0);
  }

  private static int listen(Rig rig) {
    var link = (JsonObject) ((dev.emcc.sdk.json.JsonArray) rig.ctx.settings().get("links")).values().getFirst();
    return (int) ((dev.emcc.sdk.json.JsonNumber) ((JsonObject) link.get("listen")).get("port")).longValueExact();
  }

  static MavMessage commandLong(int command, double... params) {
    MavMessage.Builder b = MavMessage.of(Messages.COMMAND_LONG).set("target_system", 1).set("target_component", 1).set("command", command);
    for (int i = 0; i < 7; i++) {
      b.set("param" + (i + 1), i < params.length ? params[i] : 0.0);
    }
    return b.build();
  }

  /** Sends a command from the controller; the result of its {@code COMMAND_ACK}. */
  static int command(Rig rig, int command, double... params) {
    rig.receive();
    rig.sendFromController(listen(rig), commandLong(command, params));
    rig.settle();
    List<Frame> acks = of(rig.receive(), Messages.COMMAND_ACK.id());
    assertThat(acks).as("one COMMAND_ACK").hasSize(1);
    assertThat(acks.getFirst().message().integer("command")).isEqualTo(command);
    return (int) acks.getFirst().message().integer("result");
  }

  static List<Frame> of(List<Rig.Received> received, int msgId) {
    return received.stream().map(Rig.Received::frame).filter(f -> f.message().id() == msgId && f.system() == 1).toList();
  }

  static FakeHttpExchange post(Rig rig, String path, User user) {
    FakeHttpExchange x = rig.ctx.post("/vehicles/v-1/" + path, JsonObject.empty(), user);
    rig.settle();
    return x;
  }

  static User user(String... permissions) {
    return User.of("u-1", "Pilot", Set.of(permissions));
  }

  static final User PILOT = user("plugin.mavlink.control", "plugin.simulator.view");

  static MapObject vehicle(Rig rig) {
    return rig.vehicles().getFirst();
  }

  @Test
  void handingOverIsCheckedAndDecidesWhetherTheControllerFlies() {
    try (Rig rig = rig(QUAD)) {
      assertThat(command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_DENIED); // not handed over
      assertThat(post(rig, "hand-over", user("plugin.simulator.view")).reply().status()).isEqualTo(403); // no control
      assertThat(post(rig, "hand-over", user("plugin.mavlink.control")).reply().status()).isEqualTo(403); // no Simulation
      FakeHttpExchange nobody = rig.ctx.post("/vehicles/nobody/hand-over", JsonObject.empty(), PILOT);
      rig.settle();
      assertThat(nobody.reply().status()).isEqualTo(404);
      assertThat(post(rig, "hand-over", PILOT).reply().status()).isEqualTo(200);
      assertThat(command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
      assertThat(command(rig, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 40)).isEqualTo(Mav.RESULT_ACCEPTED);
      rig.seconds(8);
      // Taken back: it hovers where it is, and the next command is DENIED.
      assertThat(post(rig, "take-back", PILOT).reply().status()).isEqualTo(200);
      rig.seconds(0.5);
      MapObject before = vehicle(rig);
      rig.seconds(3);
      MapObject after = vehicle(rig);
      assertThat(((Geometry.Point) after.content().geometry()).coordinates().altitude())
          .isCloseTo(((Geometry.Point) before.content().geometry()).coordinates().altitude(), within(0.6));
      assertThat(command(rig, Mav.CMD_NAV_LAND)).isEqualTo(Mav.RESULT_DENIED);
      assertThat(rig.counters()).containsEntry("commands: accepted", 2L);
    }
  }

  @Test
  void criteria12and17_takeOffFromTheControllerAndTheSavesOnceASecond() {
    try (Rig rig = rig(QUAD)) {
      post(rig, "hand-over", PILOT);
      command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1);
      long version = vehicle(rig).version();
      rig.seconds(3);
      assertThat(vehicle(rig).version()).as("on the ground, no write without a change").isEqualTo(version);
      assertThat(command(rig, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 60)).isEqualTo(Mav.RESULT_ACCEPTED); // 50 m above home
      rig.seconds(12);
      List<Rig.Received> got = rig.receive();
      MavMessage gpi = of(got, Messages.GLOBAL_POSITION_INT.id()).getLast().message();
      assertThat(gpi.integer("relative_alt")).isBetween(49_000L, 51_000L);
      assertThat(of(got, Messages.HEARTBEAT.id()).getLast().message().integer("custom_mode")).isEqualTo(Mav.px4CustomMode(4, 3));
      assertThat(of(got, Messages.EXTENDED_SYS_STATE.id()).getLast().message().integer("landed_state")).isEqualTo(Mav.LANDED_IN_AIR);
      // Flying (hovering), it is written once a second, saved, with its altitude, direction and speed.
      long v0 = vehicle(rig).version();
      rig.seconds(5);
      assertThat(vehicle(rig).version() - v0).isBetween(4L, 6L);
      MapObject o = vehicle(rig);
      assertThat(((Geometry.Point) o.content().geometry()).coordinates().altitude()).isCloseTo(60, within(1.0));
      assertThat(o.content().symbol().modifiers().direction()).isNotNull();
      assertThat(o.content().symbol().modifiers().speed()).isNotNull();
      // A write refused with STORE_UNAVAILABLE: counted, and the next second's write sends it all.
      long v1 = vehicle(rig).version();
      rig.ctx.store().rejectNext(ChangeRejection.Code.STORE_UNAVAILABLE, "the database is down");
      rig.seconds(1);
      assertThat(rig.counters()).containsEntry("writes refused", 1L);
      rig.seconds(1);
      assertThat(vehicle(rig).version()).isGreaterThan(v1);
    }
  }

  @Test
  void criterion18_afterARestartAFlyingVehicleStandsDisarmedOnTheGroundWhereItWasSaved() {
    DatagramSocket controller = Rig.controllerSocket();
    int listen = Rig.freeUdpPort();
    Rig first = rig(controller, listen, QUAD, 0);
    post(first, "hand-over", PILOT);
    command(first, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    command(first, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 110);
    first.seconds(25);
    command(first, Mav.CMD_DO_REPOSITION, -1, 0, 0, Double.NaN, 62.41, 17.31, Double.NaN);
    first.seconds(20);
    Geometry.Point saved = (Geometry.Point) vehicle(first).content().geometry();
    assertThat(saved.coordinates().altitude()).isCloseTo(110, within(1.0));
    first.plugin.stop();
    first.ctx.connections().stopAll();
    var again = Rig.builder(first.ctx.settings(), true).build();
    first.ctx.documents().stored().forEach(again.documents()::seed);
    first.ctx.store().layers().forEach(again.store()::seed);
    first.ctx.store().objects().forEach(again.store()::seed);
    try (Rig second = new Rig(again, controller)) {
      second.started();
      second.seconds(1.1);
      Geometry.Point p = (Geometry.Point) vehicle(second).content().geometry();
      assertThat(p.coordinates().longitude()).isEqualTo(saved.coordinates().longitude());
      assertThat(p.coordinates().latitude()).isEqualTo(saved.coordinates().latitude());
      assertThat(p.coordinates().altitude()).isEqualTo(10.0); // on the ground, at home's height
      List<Rig.Received> got = second.receive();
      MavMessage heartbeat = of(got, Messages.HEARTBEAT.id()).getLast().message();
      assertThat(heartbeat.integer("base_mode") & Mav.MODE_FLAG_SAFETY_ARMED).isZero();
      assertThat(heartbeat.integer("custom_mode")).isEqualTo(Mav.px4CustomMode(4, 1)); // AUTO.READY
      assertThat(command(second, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_DENIED); // not handed over (M12)
    }
  }

  @Test
  void aSettingsChangeWhileFlyingKeepsTheVehicleInTheAir() {
    DatagramSocket controller = Rig.controllerSocket();
    int listen = Rig.freeUdpPort();
    try (Rig rig = rig(controller, listen, QUAD, 0)) {
      post(rig, "hand-over", PILOT);
      command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1);
      command(rig, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 40);
      rig.seconds(10);
      rig.ctx.changeSettings(Rig.udpLink(listen, controller.getLocalPort(), QUAD.replace("Hawk 1", "Falcon 1")));
      rig.settle();
      rig.seconds(2);
      MapObject o = vehicle(rig);
      assertThat(o.content().properties().name()).isEqualTo("Falcon 1");
      assertThat(((Geometry.Point) o.content().geometry()).coordinates().altitude()).isCloseTo(40, within(0.5));
      assertThat(command(rig, Mav.CMD_NAV_LAND)).isEqualTo(Mav.RESULT_ACCEPTED); // still handed over
    }
  }

  @Test
  void criterion19_theRatesAndTheAltitudesWithAGeoidHeight() {
    String high = QUAD.replace("\"height\": 10", "\"height\": 0");
    try (Rig rig = rig(Rig.controllerSocket(), Rig.freeUdpPort(), high, 25)) {
      post(rig, "hand-over", PILOT);
      command(rig, Mav.CMD_COMPONENT_ARM_DISARM, 1);
      assertThat(command(rig, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 100)).isEqualTo(Mav.RESULT_ACCEPTED); // 100 m AMSL = 125 m HAE
      rig.seconds(30);
      rig.receive();
      rig.secondsPaced(10);
      List<Rig.Received> got = rig.receive();
      for (var m : List.of(Messages.GPS_RAW_INT, Messages.ATTITUDE, Messages.GLOBAL_POSITION_INT, Messages.VFR_HUD)) {
        assertThat(of(got, m.id())).as(m.name()).hasSizeBetween(36, 44); // 4 Hz ±10 %
      }
      for (var m : List.of(Messages.HEARTBEAT, Messages.SYS_STATUS, Messages.HOME_POSITION, Messages.EXTENDED_SYS_STATE)) {
        assertThat(of(got, m.id())).as(m.name()).hasSizeBetween(9, 11); // 1 Hz
      }
      MavMessage gpi = of(got, Messages.GLOBAL_POSITION_INT.id()).getLast().message();
      assertThat(gpi.integer("alt")).isEqualTo(100_000);
      assertThat(gpi.integer("relative_alt")).isEqualTo(125_000);
      assertThat(((Geometry.Point) vehicle(rig).content().geometry()).coordinates().altitude()).isCloseTo(125, within(0.01));
    }
  }
}
