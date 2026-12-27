package dev.emcc.plugins.mavlink;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.testkit.TestJson;
import java.io.IOException;
import java.io.InputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The brief's acceptance criteria 5 to 11 (K1): the link, the layer, the vehicles and the heartbeat. */
class LinkTest {

  private static Rig udpRig(String vehicles) {
    DatagramSocket controller = Rig.controllerSocket();
    int listen = Rig.freeUdpPort();
    return new Rig(Rig.udpLink(listen, controller.getLocalPort(), vehicles), controller, true).started();
  }

  private static int listenPort(Rig rig) {
    if (rig.ctx.settings().get("links") instanceof dev.emcc.sdk.json.JsonArray a && a.values().getFirst() instanceof JsonObject l
        && l.get("listen") instanceof JsonObject at && at.get("port") instanceof dev.emcc.sdk.json.JsonNumber n) {
      return (int) n.longValueExact();
    }
    return -1;
  }

  private static List<Frame> of(List<Rig.Received> received, int msgId, int system) {
    return received.stream().map(Rig.Received::frame).filter(f -> f.message().id() == msgId && f.system() == system).toList();
  }

  @Test
  void criterion8_theLayerAndTheVehicles() {
    try (Rig rig = udpRig(Rig.TWO_VEHICLES)) {
      List<Layer> layers = rig.simulationLayers();
      assertThat(layers).hasSize(1);
      Layer layer = layers.getFirst();
      assertThat(layer.content().name()).isEqualTo("qgc-1");
      assertThat(layer.content().isLocked()).isTrue();
      assertThat(layer.content().label().classification()).isEqualTo("RESTRICTED");
      assertThat(layer.id().version()).isEqualTo(7);
      List<MapObject> vehicles = rig.vehicles();
      assertThat(vehicles).hasSize(2);
      for (MapObject v : vehicles) {
        assertThat(v.id().version()).isEqualTo(7);
        assertThat(v.content().layerId()).isEqualTo(layer.id());
        assertThat(v.content().type()).isEqualTo("core.symbol");
        assertThat(v.content().dataSource()).isEqualTo("qgc-1");
        assertThat(v.content().fieldSets()).contains("mavlink.vehicle");
      }
      MapObject hawk1 = vehicles.stream().filter(v -> "Hawk 1".equals(v.content().properties().name())).findFirst().orElseThrow();
      Geometry.Point p = (Geometry.Point) hawk1.content().geometry();
      assertThat(p.coordinates().longitude()).isEqualTo(17.30); // latitude ≠ longitude: the order is kept
      assertThat(p.coordinates().latitude()).isEqualTo(62.40);
      assertThat(p.coordinates().altitude()).isEqualTo(10.0);
      assertThat(hawk1.content().symbol().sidc()).isEqualTo("10030100001103000000");
      assertThat(hawk1.content().extensions().get("mavlink").get("vehicle")).isEqualTo(JsonString.of("0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b/1"));
      assertThat(rig.ctx.pluginStatus().state()).isEqualTo(PluginState.OK);
      assertThat(rig.status()).isEqualTo("qgc-1: Waiting for the controller");
    }
  }

  @Test
  void criteria5and11_heartbeatsComeFromTheOwnPortWithPx4sReadyMode() {
    try (Rig rig = udpRig(Rig.TWO_VEHICLES)) {
      rig.seconds(1.1);
      List<Rig.Received> got = rig.receive();
      assertThat(got).isNotEmpty();
      assertThat(got).allSatisfy(r -> assertThat(r.sourcePort()).isEqualTo(listenPort(rig)));
      MavMessage quad = of(got, 0, 1).getFirst().message();
      assertThat(quad.integer("type")).isEqualTo(Mav.TYPE_QUADROTOR);
      assertThat(quad.integer("autopilot")).isEqualTo(Mav.AUTOPILOT_PX4);
      assertThat(quad.integer("custom_mode")).isEqualTo(Mav.px4CustomMode(4, 1)); // AUTO.READY
      assertThat(quad.integer("base_mode") & Mav.MODE_FLAG_SAFETY_ARMED).isZero();
      assertThat(quad.integer("base_mode") & Mav.MODE_FLAG_CUSTOM_MODE_ENABLED).isEqualTo(1);
      assertThat(quad.integer("system_status")).isEqualTo(Mav.STATE_STANDBY);
      assertThat(of(got, 0, 2).getFirst().message().integer("type")).isEqualTo(Mav.TYPE_FIXED_WING);
      assertThat(of(got, 0, 1)).allSatisfy(f -> assertThat(f.component()).isEqualTo(Mav.COMP_AUTOPILOT)); // no camera heartbeat without the channel (K3)
      // Telemetry: the position in MAVLink's order, latitude first.
      MavMessage gpi = of(got, Messages.GLOBAL_POSITION_INT.id(), 1).getFirst().message();
      assertThat(gpi.integer("lat")).isEqualTo(624_000_000L);
      assertThat(gpi.integer("lon")).isEqualTo(173_000_000L);
      assertThat(gpi.integer("alt")).isEqualTo(10_000L); // geoid height 0: AMSL = HAE
      assertThat(gpi.integer("relative_alt")).isZero();
      assertThat(of(got, Messages.EXTENDED_SYS_STATE.id(), 1).getFirst().message().integer("landed_state")).isEqualTo(Mav.LANDED_ON_GROUND);
    }
  }

  @Test
  void criterion5_noFrameGoesToASourceAddressAndOtherHostsAreDropped() throws IOException {
    try (Rig rig = udpRig(Rig.TWO_VEHICLES); var stranger = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      stranger.setSoTimeout(300);
      int link = listenPort(rig);
      // From the controller's host but another port: answered, but to the controller's address.
      Rig.send(stranger, link, MavMessage.of(Messages.PARAM_REQUEST_LIST).set("target_system", 1).set("target_component", 1).build());
      rig.settle();
      assertThat(of(rig.receive(), Messages.PARAM_VALUE.id(), 1)).hasSize(4); // the four parameters
      byte[] buffer = new byte[300];
      var packet = new java.net.DatagramPacket(buffer, buffer.length);
      boolean answeredToSource;
      try {
        stranger.receive(packet);
        answeredToSource = true;
      } catch (java.net.SocketTimeoutException e) {
        answeredToSource = false;
      }
      assertThat(answeredToSource).as("a frame went to the datagram's source address").isFalse();
      // From another host (127.0.0.2 is loopback too, but not the controller's address): dropped and counted.
      try (var other = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("127.0.0.2"), 0))) {
        Rig.send(other, link, MavMessage.of(Messages.PARAM_REQUEST_LIST).set("target_system", 1).set("target_component", 1).build());
        rig.await(() -> rig.counters().getOrDefault("dropped: from another host", 0L) == 1, "the drop");
      }
    }
  }

  @Test
  void criterion6_thePortStaysAcrossATaskRestartAPluginRestartAndASettingsChange() {
    DatagramSocket controller = Rig.controllerSocket();
    int listen = Rig.freeUdpPort();
    JsonObject settings = Rig.udpLink(listen, controller.getLocalPort(), Rig.TWO_VEHICLES);
    try (Rig first = new Rig(settings, controller, true).started()) {
      first.ctx.connectionTask("qgc-1").fail("connection reset");
      first.ctx.advance(java.time.Duration.ofSeconds(2));
      first.settle();
      first.receive();
      first.seconds(1.1);
      assertThat(first.receive()).isNotEmpty().allSatisfy(r -> assertThat(r.sourcePort()).isEqualTo(listen));
      // A change that keeps listen: a new vehicle name.
      first.ctx.changeSettings(Rig.udpLink(listen, controller.getLocalPort(), Rig.TWO_VEHICLES.replace("Hawk 2", "Falcon 2")));
      first.settle();
      first.receive();
      first.seconds(1.1);
      assertThat(first.receive()).isNotEmpty().allSatisfy(r -> assertThat(r.sourcePort()).isEqualTo(listen));
      first.plugin.stop();
      first.ctx.connections().stopAll();
      // The plugin's restart: a new context with the first one's documents and store.
      var again = Rig.builder(settings, true).build();
      first.ctx.documents().stored().forEach(again.documents()::seed);
      first.ctx.store().layers().forEach(again.store()::seed);
      first.ctx.store().objects().forEach(again.store()::seed);
      DatagramSocket controller2 = Rig.controllerSocket();
      try (Rig second = new Rig(again, controller)) {
        second.started();
        second.seconds(1.1);
        assertThat(second.receive()).isNotEmpty().allSatisfy(r -> assertThat(r.sourcePort()).isEqualTo(listen));
        assertThat(second.simulationLayers()).hasSize(1); // found again, not made again
        assertThat(second.vehicles()).hasSize(2);
      } finally {
        controller2.close();
      }
    }
  }

  @Test
  void criterion7_tcpServesOneControllerAndRefusesASecond() throws IOException {
    int port = Rig.freeUdpPort();
    JsonObject settings = (JsonObject) TestJson.parse("""
        {"links": [{"id": "0193a1b2-0000-7e5f-8a9b-0c1d2e3f4a5b", "name": "qgc-1", "transport": "tcp",
          "listen": {"address": "127.0.0.1", "port": %d}, "vehicles": [%s]}]}""".formatted(port, Rig.TWO_VEHICLES));
    try (Rig rig = new Rig(settings, Rig.controllerSocket(), true).started();
        var one = new Socket(InetAddress.getLoopbackAddress(), port)) {
      rig.settle();
      try (var two = new Socket(InetAddress.getLoopbackAddress(), port)) {
        two.setSoTimeout(2_000);
        assertThat(two.getInputStream().read()).as("the second controller is closed at once").isEqualTo(-1);
      }
      rig.await(() -> rig.ctx.connectionTask("qgc-1").counters().entrySet().stream()
          .anyMatch(e -> e.getKey().endsWith("second controller refused") && e.getValue() == 1), "the refusal's count");
      rig.seconds(1.1);
      one.setSoTimeout(2_000);
      InputStream in = one.getInputStream();
      byte[] first = in.readNBytes(10);
      assertThat(first[0] & 0xFF).isEqualTo(0xFD);
    }
  }

  @Test
  void aSilentTcpControllerIsDroppedSoItsReconnectionIsServed() throws IOException {
    // FW-2 (the external review): a half-open connection (the station gone without a FIN or RST) once kept the place, so
    // the reconnecting station was refused as a second controller. 5 s without a byte now ends it, as silence does here.
    int port = Rig.freeUdpPort();
    JsonObject settings = (JsonObject) TestJson.parse("""
        {"links": [{"id": "0193a1b2-0000-7e5f-8a9b-0c1d2e3f4a5b", "name": "qgc-1", "transport": "tcp",
          "listen": {"address": "127.0.0.1", "port": %d}, "vehicles": [%s]}]}""".formatted(port, Rig.TWO_VEHICLES));
    try (Rig rig = new Rig(settings, Rig.controllerSocket(), true).started();
        var silent = new Socket(InetAddress.getLoopbackAddress(), port)) {
      rig.settle();
      silent.setSoTimeout(100);
      long end = System.nanoTime() + java.time.Duration.ofSeconds(8).toNanos();
      boolean closed = false;
      while (!closed && System.nanoTime() < end) { // it never writes: the link's telemetry is read until the link closes it
        rig.seconds(0.2);
        try {
          closed = silent.getInputStream().read(new byte[8192]) < 0;
        } catch (java.net.SocketTimeoutException nothingYet) {
          // read on
        } catch (java.net.SocketException reset) {
          closed = true;
        }
      }
      assertThat(closed).as("the silent controller is closed within 8 s").isTrue();
      try (var again = new Socket(InetAddress.getLoopbackAddress(), port)) {
        rig.settle();
        rig.seconds(1.1);
        again.setSoTimeout(2_000);
        // At once, while the old controller's tasks may still be ending: a busy machine once found it closed as a second one.
        byte[] first = again.getInputStream().readNBytes(10);
        assertThat(first).as("the reconnection is served, not closed").isNotEmpty();
        assertThat(first[0] & 0xFF).as("the reconnection is served").isEqualTo(0xFD);
      }
      assertThat(rig.ctx.connectionTask("qgc-1").counters()).doesNotContainKey("dropped: second controller refused");
    }
  }

  @Test
  void criterion41_aStoredM11HomeLoadsUnchanged() {
    // M12's M1 marks home as a position field (x-emc2.kind "position"): an annotation only, so a home stored by M11 is
    // read as before. Latitude ≠ longitude, and a height: the vehicle stands there and HOME_POSITION says so.
    String m11 = """
        {"id": "v-1", "name": "Hawk 1", "systemId": 1, "home": {"longitude": 17.3069, "latitude": 62.3908, "height": 12}}""";
    DatagramSocket controller = Rig.controllerSocket();
    try (Rig rig = new Rig(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), m11), controller, true).started()) {
      var at = ((Geometry.Point) rig.vehicles().getFirst().content().geometry()).coordinates();
      assertThat(at.longitude()).isEqualTo(17.3069);
      assertThat(at.latitude()).isEqualTo(62.3908);
      assertThat(at.altitude()).isEqualTo(12.0);
      rig.seconds(1.1);
      MavMessage home = rig.receive().stream().map(Rig.Received::frame)
          .filter(f -> f.message().id() == Messages.HOME_POSITION.id()).toList().getLast().message();
      assertThat(home.integer("longitude")).isEqualTo(173_069_000L);
      assertThat(home.integer("latitude")).isEqualTo(623_908_000L);
      assertThat(home.integer("altitude")).isEqualTo(12_000L); // AMSL, geoid height 0
    }
  }

  @Test
  void criterion9_goneObjectsComeBackAndRemovedOnesGo() {
    DatagramSocket controller = Rig.controllerSocket();
    int listen = Rig.freeUdpPort();
    JsonObject settings = Rig.udpLink(listen, controller.getLocalPort(), Rig.TWO_VEHICLES);
    try (Rig rig = new Rig(settings, controller, true).started()) {
      MapObject hawk2 = rig.vehicles().stream().filter(v -> "Hawk 2".equals(v.content().properties().name())).findFirst().orElseThrow();
      // A vehicle removed from the settings is deleted.
      String oneVehicle = Rig.TWO_VEHICLES.substring(0, Rig.TWO_VEHICLES.indexOf("},") + 1);
      rig.ctx.changeSettings(Rig.udpLink(listen, controller.getLocalPort(), oneVehicle));
      rig.settle();
      assertThat(rig.vehicles()).extracting(MapObject::id).doesNotContain(hawk2.id()).hasSize(1);
      // A deleted vehicle and layer come back at the link's next start.
      var actor = dev.emcc.sdk.model.Actor.plugin("layer-panel");
      rig.vehicles().forEach(v -> rig.ctx.store().applyAs(actor, dev.emcc.sdk.store.Change.deleteObject(v)));
      rig.simulationLayers().forEach(l -> rig.ctx.store().applyAs(actor, dev.emcc.sdk.store.Change.deleteLayer(l)));
      assertThat(rig.simulationLayers()).isEmpty();
      rig.ctx.changeSettings(settings); // two vehicles again: the link starts again
      rig.settle();
      assertThat(rig.simulationLayers()).hasSize(1);
      assertThat(rig.vehicles()).hasSize(2);
      // A removed link's layer and vehicles go.
      rig.ctx.changeSettings((JsonObject) TestJson.parse("{\"links\": []}"));
      rig.settle();
      assertThat(rig.simulationLayers()).isEmpty();
      assertThat(rig.vehicles()).isEmpty();
      assertThat(rig.ctx.documents().stored()).doesNotContainKey("link.0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b");
      assertThat(rig.status()).isEqualTo("No links");
    }
  }

  @Test
  void criterion10_withoutSimulationTheLinkWaitsAndTriesAgainEvery30Seconds() {
    DatagramSocket controller = Rig.controllerSocket();
    try (Rig rig = new Rig(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), Rig.TWO_VEHICLES), controller, false).started()) {
      assertThat(rig.status()).isEqualTo("qgc-1: No Simulation workspace");
      assertThat(rig.ctx.pluginStatus().state()).isEqualTo(PluginState.DEGRADED);
      assertThat(rig.ctx.connections().names()).doesNotContain("qgc-1");
      long requests = rig.ctx.store().requests().size();
      rig.ctx.advance(java.time.Duration.ofSeconds(29));
      assertThat(rig.ctx.store().requests()).hasSize((int) requests);
      rig.ctx.advance(java.time.Duration.ofSeconds(1));
      assertThat(rig.ctx.store().requests().size()).isGreaterThan((int) requests);
    }
  }

  @Test
  void theControllersRequestsAreAnsweredAndFlyingIsDeniedUntilHandedOver() {
    try (Rig rig = udpRig(Rig.TWO_VEHICLES)) {
      int link = listenPort(rig);
      rig.receive();
      rig.sendFromController(link, MavMessage.of(Messages.COMMAND_LONG).set("target_system", 1).set("target_component", 1)
          .set("command", Mav.CMD_REQUEST_MESSAGE).set("param1", Messages.AUTOPILOT_VERSION.id()).build());
      rig.sendFromController(link, MavMessage.of(Messages.COMMAND_LONG).set("target_system", 1).set("target_component", 1)
          .set("command", Mav.CMD_COMPONENT_ARM_DISARM).set("param1", 1).build());
      rig.sendFromController(link, MavMessage.of(Messages.COMMAND_INT).set("target_system", 1).set("target_component", 1)
          .set("command", Mav.CMD_SET_MESSAGE_INTERVAL).build());
      rig.sendFromController(link, MavMessage.of(Messages.MISSION_REQUEST_LIST).set("target_system", 2).set("target_component", 1).build());
      rig.sendFromController(link, MavMessage.of(Messages.PARAM_REQUEST_LIST).set("target_system", 2).set("target_component", 1).build());
      rig.sendFromController(link, MavMessage.of(Messages.COMMAND_LONG).set("target_system", 99).set("target_component", 1)
          .set("command", Mav.CMD_COMPONENT_ARM_DISARM).build());
      rig.await(() -> rig.counters().getOrDefault("dropped: not for a vehicle", 0L) == 1, "the last request");
      rig.settle();
      List<Rig.Received> got = rig.receive();
      List<MavMessage> acks = of(got, Messages.COMMAND_ACK.id(), 1).stream().map(Frame::message).toList();
      assertThat(acks).extracting(a -> a.integer("command") + ":" + a.integer("result")).containsExactly(
          Mav.CMD_REQUEST_MESSAGE + ":" + Mav.RESULT_ACCEPTED, Mav.CMD_COMPONENT_ARM_DISARM + ":" + Mav.RESULT_DENIED,
          Mav.CMD_SET_MESSAGE_INTERVAL + ":" + Mav.RESULT_UNSUPPORTED);
      assertThat(acks).allSatisfy(a -> assertThat(a.integer("target_system")).isEqualTo(255));
      MavMessage version = of(got, Messages.AUTOPILOT_VERSION.id(), 1).getFirst().message();
      assertThat(version.integer("capabilities")).isEqualTo(Mav.CAPABILITY_MISSION_INT | Mav.CAPABILITY_COMMAND_INT | Mav.CAPABILITY_MAVLINK2);
      assertThat(of(got, Messages.MISSION_COUNT.id(), 2).getFirst().message().integer("count")).isZero();
      // The parameters QGroundControl needs (K1's live check, owner in PCA-mavlink's session, replacing M4), integers bytewise.
      List<MavMessage> params = of(got, Messages.PARAM_VALUE.id(), 2).stream().map(Frame::message).toList();
      assertThat(params).extracting(p -> p.text("param_id")).containsExactly("SYS_AUTOSTART", "MIS_TAKEOFF_ALT", "COM_RC_IN_MODE", "RC_MAP_ROLL");
      assertThat(params).allSatisfy(p -> assertThat(p.integer("param_count")).isEqualTo(4));
      assertThat(Float.floatToRawIntBits((float) params.get(0).real("param_value"))).isEqualTo(2100); // vehicle 2 is a fixed-wing
      assertThat(params.get(1).real("param_value")).isEqualTo(20.0);
      assertThat(rig.counters()).containsEntry("commands: accepted", 1L).containsEntry("commands: denied", 1L).containsEntry("commands: unsupported", 1L);
      assertThat(got.stream().filter(r -> r.frame().message().id() == Messages.COMMAND_ACK.id() && r.frame().system() == 99)).isEmpty();
    }
  }

  @Test
  void theControllersHeartbeatMakesItHeard() {
    try (Rig rig = udpRig(Rig.TWO_VEHICLES)) {
      rig.sendFromController(listenPort(rig), MavMessage.of(Messages.HEARTBEAT).set("type", Mav.TYPE_GCS).set("autopilot", 8).set("mavlink_version", 3).build());
      rig.await(() -> rig.status().equals("qgc-1: Controller heard"), "heard");
      rig.seconds(6);
      assertThat(rig.status()).isEqualTo("qgc-1: Waiting for the controller");
    }
  }

  @Test
  void theLinkRefusesToStartWithoutSigningOffLoopbackOrWithADuplicateSystemId() {
    DatagramSocket controller = Rig.controllerSocket();
    JsonObject open = Rig.udpLink("0.0.0.0", Rig.freeUdpPort(), controller.getLocalPort(), Rig.TWO_VEHICLES);
    try (Rig rig = new Rig(open, controller, true).started()) {
      assertThat(rig.status()).isEqualTo("qgc-1: Signing key required");
      assertThat(rig.ctx.connections().names()).isEmpty();
      String dup = Rig.TWO_VEHICLES.replace("\"systemId\": 2", "\"systemId\": 1");
      rig.ctx.changeSettings(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), dup));
      rig.settle();
      assertThat(rig.status()).isEqualTo("qgc-1: Duplicate system id 1");
    }
  }

  @Test
  void theVehiclesLabelsComeFromTheSettings() {
    String labelled = Rig.TWO_VEHICLES.replace("\"systemId\": 1,", "\"systemId\": 1, \"label\": {\"policy\": \"NATO\", \"classification\": \"CONFIDENTIAL\"},");
    try (Rig rig = udpRig(labelled)) {
      assertThat(rig.vehicles()).extracting(v -> v.content().label().classification()).contains("CONFIDENTIAL");
      SecurityLabel layer = rig.simulationLayers().getFirst().content().label();
      assertThat(layer.classification()).isEqualTo("RESTRICTED");
    }
  }
}
