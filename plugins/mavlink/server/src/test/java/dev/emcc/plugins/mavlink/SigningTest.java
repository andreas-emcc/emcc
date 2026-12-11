package dev.emcc.plugins.mavlink;

import static dev.emcc.plugins.mavlink.FlyingTest.PILOT;
import static dev.emcc.plugins.mavlink.FlyingTest.QUAD;
import static dev.emcc.plugins.mavlink.FlyingTest.commandLong;
import static dev.emcc.plugins.mavlink.FlyingTest.of;
import static dev.emcc.plugins.mavlink.FlyingTest.post;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.FrameEncoder;
import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.sdk.User;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.TestJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Signing, the link's highest classification and {@code GET vehicles} (the brief, functions 21 and
 * 23, section 6; acceptance criteria 26, 27 and 29), over a real loopback link.
 */
class SigningTest {

  /** The bytes 0 to 31: the test kit's own test key. */
  static final byte[] KEY = new byte[32];
  static final byte[] OTHER = new byte[32];

  static {
    for (int i = 0; i < 32; i++) {
      KEY[i] = (byte) i;
      OTHER[i] = (byte) (31 - i);
    }
  }

  static final int LINK_ID = 7;

  /** SHA-256(key ‖ data), computed here, apart from the plugin and the test kit. */
  static byte[] sha(byte[] key, byte[] data) {
    try {
      MessageDigest d = MessageDigest.getInstance("SHA-256");
      d.update(key);
      d.update(data);
      return d.digest();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  static JsonObject settings(int listen, int controllerPort, String vehicles, String extra) {
    JsonObject plain = Rig.udpLink(listen, controllerPort, vehicles);
    return (JsonObject) TestJson.parse(TestJson.write(plain).replace("\"vehicles\"", extra + "\"vehicles\""));
  }

  static Rig signedRig(String keyName) {
    DatagramSocket controller = Rig.controllerSocket();
    JsonObject s = settings(Rig.freeUdpPort(), controller.getLocalPort(), QUAD,
        "\"signingKey\": \"" + keyName + "\", \"signingLinkId\": " + LINK_ID + ", ");
    return new Rig(Rig.builder(s, true).key("uav-1", KEY).build(), controller).started();
  }

  static int listen(Rig rig) {
    var link = (JsonObject) ((JsonArray) rig.ctx.settings().get("links")).values().getFirst();
    return (int) ((dev.emcc.sdk.json.JsonNumber) ((JsonObject) link.get("listen")).get("port")).longValueExact();
  }

  static void sendRaw(Rig rig, byte[] frame) {
    try {
      rig.controller.send(new DatagramPacket(frame, frame.length, new InetSocketAddress(InetAddress.getLoopbackAddress(), listen(rig))));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static byte[] signed(MavMessage m, byte[] key, long timestamp) {
    return FrameEncoder.encodeSigned(0, 255, 190, m, 0, timestamp, data -> sha(key, data));
  }

  static long now() {
    return (System.currentTimeMillis() - 1_420_070_400_000L) * 100;
  }

  @Test
  void theTestsOwnHashIsTheTestKitsKnownVector() {
    assertThat(HexFormat.of().formatHex(sha(KEY, "emcc".getBytes(StandardCharsets.US_ASCII))))
        .isEqualTo("adb20ff27aa1c252461c7c80aa81bb98f4545c43175b06547df3f3a6c7a9077e");
  }

  @Test
  void criterion26_everyFrameSentIsSignedWithTheKey() {
    try (Rig rig = signedRig("uav-1")) {
      rig.seconds(2);
      List<Rig.Received> got = rig.receive();
      assertThat(got).isNotEmpty();
      long last = -1;
      for (Rig.Received r : got) {
        Frame.Signature s = r.frame().signature();
        assertThat(s).as("signed").isNotNull();
        assertThat(s.linkId()).isEqualTo(LINK_ID);
        assertThat(s.signature()).isEqualTo(Arrays.copyOf(sha(KEY, s.signedPart()), 6));
        assertThat(s.timestamp()).as("timestamps go forward").isGreaterThan(last);
        last = s.timestamp();
      }
      assertThat(rig.status()).isEqualTo("qgc-1: Waiting for the controller");
      assertThat(rig.ctx.connectionTask("qgc-1").details().get("status")).endsWith(", signed");
    }
  }

  @Test
  void criterion26_unsignedWronglySignedAndReplayedFramesAreDroppedAndCounted() {
    try (Rig rig = signedRig("uav-1")) {
      post(rig, "hand-over", PILOT);
      MavMessage arm = commandLong(Mav.CMD_COMPONENT_ARM_DISARM, 1);
      rig.receive();
      rig.sendFromController(listen(rig), arm); // unsigned
      sendRaw(rig, signed(arm, OTHER, now())); // the wrong key
      rig.settle();
      assertThat(of(rig.receive(), Messages.COMMAND_ACK.id())).isEmpty();

      byte[] good = signed(arm, KEY, now());
      sendRaw(rig, good);
      rig.settle();
      List<Frame> acks = of(rig.receive(), Messages.COMMAND_ACK.id());
      assertThat(acks).hasSize(1);
      assertThat(acks.getFirst().message().integer("result")).isEqualTo(Mav.RESULT_ACCEPTED);

      sendRaw(rig, good); // replayed
      sendRaw(rig, signed(arm, KEY, now() - 120 * 100_000L)); // two minutes old, another stream's first
      rig.settle();
      assertThat(of(rig.receive(), Messages.COMMAND_ACK.id())).isEmpty();
      assertThat(rig.counters())
          .containsEntry("dropped: unsigned", 1L)
          .containsEntry("dropped: bad signature", 1L)
          .containsEntry("dropped: old timestamp", 2L)
          .containsEntry("commands: accepted", 1L);
    }
  }

  @Test
  void criterion27_aKeyNameWithNoKeyOpensNoSocket() throws IOException {
    DatagramSocket controller = Rig.controllerSocket();
    int port = Rig.freeUdpPort();
    JsonObject s = settings(port, controller.getLocalPort(), QUAD, "\"signingKey\": \"no-such-key\", ");
    s = (JsonObject) TestJson.parse(TestJson.write(s).replace("\"address\": \"127.0.0.1\"", "\"address\": \"0.0.0.0\"")
        .replace("\"address\":\"127.0.0.1\"", "\"address\":\"0.0.0.0\""));
    try (Rig rig = new Rig(Rig.builder(s, true).key("uav-1", KEY).build(), controller).started()) {
      rig.seconds(2);
      assertThat(rig.status()).isEqualTo("qgc-1: Signing key not usable (signingKey)");
      assertThat(rig.ctx.pluginStatus().state()).isEqualTo(dev.emcc.sdk.PluginState.DEGRADED);
      assertThat(rig.ctx.logEntries()).as("the log says it too (the UDA's K4 finding), naming the key, never holding it")
          .anyMatch(e -> e.level() == dev.emcc.sdk.testkit.LogEntry.Level.WARN && e.message().contains("qgc-1")
              && e.message().contains("no-such-key"));
      try (var probe = new DatagramSocket(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), port))) {
        assertThat(probe.getLocalPort()).as("the port is free: no socket opened").isEqualTo(port);
      }
      assertThat(rig.receive()).isEmpty();
    }
  }

  @Test
  void criterion29_aVehicleAboveTheLinksClassificationSendsNothingAndIsNotAnswered() {
    String two = QUAD + ", " + """
        {"id": "v-2", "name": "Secret", "systemId": 2, "label": {"policy": "NATO", "classification": "CONFIDENTIAL"},
         "home": {"longitude": 17.31, "latitude": 62.41, "height": 10}}""";
    DatagramSocket controller = Rig.controllerSocket();
    try (Rig rig = new Rig(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), two), controller, true).started()) {
      rig.seconds(2);
      List<Rig.Received> got = rig.receive();
      assertThat(got).extracting(r -> r.frame().system()).contains(1).doesNotContain(2);
      MavMessage request = MavMessage.of(Messages.COMMAND_LONG).set("target_system", 2).set("target_component", 1)
          .set("command", Mav.CMD_REQUEST_MESSAGE).set("param1", (double) Messages.AUTOPILOT_VERSION.id()).build();
      rig.sendFromController(listen(rig), request);
      rig.settle();
      assertThat(rig.receive()).extracting(r -> r.frame().system()).doesNotContain(2);
      assertThat(rig.counters()).containsEntry("dropped: above classification", 1L);
      assertThat(rig.vehicles()).hasSize(2); // it is still made and moved
    }
  }

  @Test
  void criterion29_anUnknownClassificationLetsNothingPass() {
    DatagramSocket controller = Rig.controllerSocket();
    JsonObject s = (JsonObject) TestJson.parse(TestJson.write(Rig.udpLink(Rig.freeUdpPort(), controller.getLocalPort(), QUAD))
        .replace("\"RESTRICTED\"", "\"VERY SPECIAL\""));
    try (Rig rig = new Rig(s, controller, true).started()) {
      rig.seconds(2);
      assertThat(rig.receive()).isEmpty();
      assertThat(rig.status()).contains("nothing offered, unknown classification NATO VERY SPECIAL");
    }
  }

  @Test
  void getVehiclesSaysEachLinkAndVehicle() {
    try (Rig rig = signedRig("uav-1")) {
      rig.seconds(1.5);
      FakeHttpExchange denied = rig.ctx.call("/vehicles", User.of("u-2", "Viewer", Set.of("plugin.mavlink.view")));
      rig.settle();
      assertThat(denied.reply().status()).isEqualTo(403);
      post(rig, "hand-over", PILOT);
      rig.seconds(1.5);
      FakeHttpExchange x = rig.ctx.call("/vehicles", User.of("u-3", "Viewer", Set.of("plugin.mavlink.view", "plugin.simulator.view")));
      rig.settle();
      assertThat(x.reply().status()).isEqualTo(200);
      JsonObject body = (JsonObject) TestJson.parse(new String(x.reply().body().toArray(), StandardCharsets.UTF_8));
      JsonObject link = (JsonObject) ((JsonArray) body.get("links")).values().getFirst();
      assertThat(link.get("name")).isEqualTo(JsonString.of("qgc-1"));
      assertThat(link.get("signed")).isEqualTo(JsonBoolean.TRUE);
      assertThat(link.get("heard")).isEqualTo(JsonBoolean.FALSE);
      JsonObject v = (JsonObject) ((JsonArray) link.get("vehicles")).values().getFirst();
      assertThat(v.get("id")).isEqualTo(JsonString.of("v-1"));
      assertThat(v.get("object")).isEqualTo(JsonString.of(rig.vehicles().getFirst().id().toString()));
      assertThat(v.get("handedOver")).isEqualTo(JsonBoolean.TRUE);
      assertThat(v.get("mode")).isEqualTo(JsonString.of("Ready"));
      assertThat(v.get("kind")).isEqualTo(JsonString.of("multirotor"));
    }
  }
}
