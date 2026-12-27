package dev.emcc.plugins.fmv;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.User;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.ChannelInfo;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.PayloadCheck;
import dev.emcc.sdk.testkit.TestJson;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A vehicle's video link (M12's F5; brief section 16, functions 62 to 67, criteria 101 to 106): the
 * kind {@code fmv.vehicle-video} delivered on {@code fmv}'s channel {@code vehicle-video} through the
 * test kit, as {@code mavlink} sends it. The compute task and the sender really run, to loopback.
 */
class VehicleTest {

  static final ChannelId CHANNEL = new ChannelId("fmv", "vehicle-video");
  static final UUID HAWK = UUID.fromString("0193a1f2-7c4e-7d10-9a3b-0000000000a1");
  static final UUID KITE = UUID.fromString("0193a1f2-7c4e-7d10-9a3b-0000000000a2");
  static final SecurityLabel UNCLASSIFIED = OutputTest.UNCLASSIFIED;

  @TempDir Path imagery;

  FakePluginContext ctx;
  FmvPlugin plugin;

  static JsonObject kindSchema() {
    return Manifest.kindPayload("vehicle-video");
  }

  void start() {
    start(Manifest.context().compute(8).folder("imagery", imagery).build());
  }

  void start(FakePluginContext context) {
    ctx = context;
    Manifest.declareKinds(ctx);
    plugin = new FmvPlugin(ctx::clock);
    plugin.init(ctx);
    plugin.start();
    ctx.runUntilIdle();
  }

  @AfterEach
  void stop() {
    if (ctx != null) {
      ctx.compute().stopAll();
      ctx.connections().stopAll();
      assertThat(ctx.handlerErrors()).isEmpty();
    }
  }

  static JsonObject payload(String name, int port, boolean on) {
    return (JsonObject) TestJson.parse("{\"source\":\"mavlink\",\"name\":\"" + name + "\",\"port\":" + port + ",\"on\":" + on + "}");
  }

  void announce(UUID vehicle, String name, int port, boolean on) {
    ctx.channels().deliver(CHANNEL, new DeclaredItem("fmv.vehicle-video", vehicle, UNCLASSIFIED, payload(name, port, on)));
    ctx.runUntilIdle();
  }

  /** The vehicle link's pose channel, {@code vehicle-<id>}. */
  static ChannelId poses(UUID vehicle) {
    return new ChannelId("fmv", "vehicle-" + vehicle);
  }

  void pose(UUID vehicle, SecurityLabel label) {
    ctx.channels().deliver(poses(vehicle), OutputTest.pose(OutputTest.CAMERA, label, ctx.clock()));
    ctx.runUntilIdle();
  }

  /** Time goes on by {@code seconds}, half a second at a time, so the output worker's tick runs. */
  void advance(double seconds) {
    for (long ms = 0; ms < Math.round(seconds * 1000); ms += 500) {
      ctx.advance(Duration.ofMillis(500));
      ctx.runUntilIdle();
    }
  }

  String status() {
    advance(0.5);
    return FullStatus.of(ctx, ctx.pluginStatus().detail());
  }

  List<ChannelInfo> vehicleChannels() {
    return ctx.channels().offered().stream().filter(c -> c.id().link().startsWith("vehicle-") && !c.id().equals(CHANNEL)).toList();
  }

  /** The sender's destination, once the vehicle link renders a pose. */
  String destination(UUID vehicle) {
    String sender = "send-vehicle-" + vehicle;
    var task = ctx.connectionTask(sender);
    task.awaitIdle();
    for (int i = 0; i < 200 && task.details().get("destination") == null; i++) {
      sleep();
    }
    return task.details().get("destination");
  }

  static void sleep() {
    try {
      Thread.sleep(10);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  JsonArray vehicleLinks(User user) {
    var call = ctx.call("/vehicle-links", user);
    ctx.runUntilIdle();
    assertThat(call.reply().status()).isEqualTo(200);
    return (JsonArray) TestJson.parse(call.reply().body().toUtf8());
  }

  // --------------------------------------------------------------------- criterion 101

  @Test
  void criterion101TheKindsPayloadTakesAnAnnouncementAndRefusesWhatIsNotOne() {
    JsonObject schema = kindSchema();
    assertThat(PayloadCheck.problem(schema, TestJson.parse("{\"source\":\"mavlink\",\"name\":\"Hawk 1\",\"port\":5600,\"on\":true}"))).isNull();
    assertThat(PayloadCheck.problem(schema, TestJson.parse("{\"source\":\"mavlink\",\"name\":\"Hawk 1\",\"port\":80,\"on\":true}"))).isNotNull();
    assertThat(PayloadCheck.problem(schema, TestJson.parse("{\"source\":\"mavlink\",\"name\":\"Hawk 1\",\"port\":70000,\"on\":true}"))).isNotNull();
    assertThat(PayloadCheck.problem(schema, TestJson.parse("{\"source\":\"mavlink\",\"name\":\"Hawk 1\",\"port\":5600}"))).isNotNull();
    assertThat(PayloadCheck.problem(schema, TestJson.parse("{\"name\":\"Hawk 1\",\"port\":5600,\"on\":true}"))).isNotNull();
    assertThat(PayloadCheck.problem(schema, TestJson.parse("{\"source\":\"mavlink\",\"name\":\"Hawk 1\",\"port\":5600,\"on\":true,\"host\":\"10.0.0.9\"}")))
        .as("never a host (ADR-0030 point 2)").isNotNull();
  }

  @Test
  void criterion101TheChannelTakesTheKindOnlyAndIsOfferedAtTheStart() {
    start();
    ChannelInfo channel = ctx.channels().offered().stream().filter(c -> c.id().equals(CHANNEL)).findFirst().orElseThrow();
    assertThat(channel.name()).isEqualTo("Vehicle video");
    assertThat(channel.declaredKinds()).containsExactly("fmv.vehicle-video");
    assertThat(channel.kinds()).as("no objects or sensor reports").isEmpty();
    assertThat(vehicleChannels()).isEmpty();
    assertThat(ctx.pluginStatus().state()).isEqualTo(PluginState.OK);
  }

  // --------------------------------------------------------------------- criterion 102

  @Test
  void criterion102AnAnnouncementMakesALinkToLoopbackThatItemsKeepAndANewPortMoves() {
    start();
    int port = OutputTest.freePort();
    announce(HAWK, "Hawk 1", port, true);
    assertThat(vehicleChannels()).singleElement().satisfies(c -> {
      assertThat(c.id()).isEqualTo(poses(HAWK));
      assertThat(c.id().link()).hasSize(44);
      assertThat(c.name()).isEqualTo("Hawk 1 (vehicle)");
      assertThat(c.declaredKinds()).containsExactly("fmv.camera-pose");
    });
    assertThat(status()).contains("Hawk 1 (vehicle): Waiting for a pose");

    pose(HAWK, UNCLASSIFIED);
    assertThat(ctx.compute().names()).containsExactly("render-vehicle-" + HAWK);
    assertThat(destination(HAWK)).isEqualTo("udp 127.0.0.1:" + port);
    ctx.computeTask("render-vehicle-" + HAWK).awaitIdle();
    String status = status();
    assertThat(status).contains("Hawk 1 (vehicle): Rendering Hawk 1 640\u00d7360 25 to 127.0.0.1:" + port)
        .contains("Hawk 1 (vehicle) [vehicle to 127.0.0.1:" + port + ", announced by mavlink]");

    for (int i = 0; i < 12; i++) { // items every 5 s for a minute keep it
      advance(5);
      announce(HAWK, "Hawk 1", port, true);
    }
    assertThat(vehicleChannels()).extracting(ChannelInfo::id).containsExactly(poses(HAWK));

    int moved = OutputTest.freePort();
    announce(HAWK, "Hawk 1", moved, true);
    assertThat(ctx.compute().names()).as("a new port restarts the pipeline").isEmpty();
    assertThat(vehicleChannels()).extracting(ChannelInfo::id).containsExactly(poses(HAWK));
    pose(HAWK, UNCLASSIFIED);
    assertThat(destination(HAWK)).isEqualTo("udp 127.0.0.1:" + moved);

    announce(HAWK, "Hawk One", moved, true);
    assertThat(vehicleChannels()).singleElement().satisfies(c -> {
      assertThat(c.id()).as("a rename keeps the channel's id").isEqualTo(poses(HAWK));
      assertThat(c.name()).isEqualTo("Hawk One (vehicle)");
    });
    assertThat(ctx.compute().names()).as("a rename keeps the pipeline").containsExactly("render-vehicle-" + HAWK);
  }

  // --------------------------------------------------------------------- criterion 103

  @Test
  void criterion103OnFalseStopsTheLinkAndWithdrawsItsChannel() {
    start();
    int port = OutputTest.freePort();
    announce(HAWK, "Hawk 1", port, true);
    pose(HAWK, UNCLASSIFIED);
    assertThat(ctx.compute().names()).isNotEmpty();
    announce(HAWK, "Hawk 1", port, false);
    assertThat(vehicleChannels()).isEmpty();
    assertThat(ctx.compute().names()).isEmpty();
    assertThat(ctx.connections().names()).isEmpty();
    assertThat(status()).doesNotContain("Hawk 1");
  }

  @Test
  void criterion103ThirtySecondsWithoutAnItemStopTheLinkAndTwentyNineKeepIt() {
    start();
    announce(HAWK, "Hawk 1", OutputTest.freePort(), true);
    advance(29);
    assertThat(vehicleChannels()).as("29 s keeps it").hasSize(1);
    advance(1);
    assertThat(vehicleChannels()).as("30 s stop it").isEmpty();
    assertThat(status()).doesNotContain("Hawk 1");
  }

  // --------------------------------------------------------------------- criterion 104

  @Test
  void criterion104APortAnAdminsLinkSendsToOnThisMachineIsRefusedUntilItIsDisabled() {
    start();
    int port = OutputTest.freePort();
    String admin = OutputTest.out(OutputTest.LINK, "UAV North", ",\"mode\":\"udp\",\"port\":" + port); // no address: 127.0.0.1
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + admin + "]}"));
    ctx.runUntilIdle();
    announce(HAWK, "Hawk 1", port, true);
    assertThat(vehicleChannels()).isEmpty();
    assertThat(status()).contains("Hawk 1 (vehicle): refused (port " + port + " in use by UAV North)");
    assertThat(ctx.pluginStatus().state()).as("the owner, 2026-12-19").isEqualTo(PluginState.DEGRADED);
    assertThat(vehicleLinks(User.noLoginUser()).values()).singleElement().satisfies(row -> {
      JsonObject o = (JsonObject) row;
      assertThat(o.getString("state")).isEqualTo("refused");
      assertThat(o.getString("detail")).isEqualTo("port " + port + " in use by UAV North");
    });

    String disabled = OutputTest.out(OutputTest.LINK, "UAV North", ",\"mode\":\"udp\",\"port\":" + port + ",\"enabled\":false");
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + disabled + "]}"));
    ctx.runUntilIdle();
    assertThat(vehicleChannels()).as("at once").extracting(ChannelInfo::id).containsExactly(poses(HAWK));
    assertThat(status()).doesNotContain("refused");
    assertThat(ctx.pluginStatus().state()).isEqualTo(PluginState.OK);

    for (String address : List.of("127.0.0.1", "localhost")) {
      String loop = OutputTest.out(OutputTest.LINK, "UAV North", ",\"mode\":\"udp\",\"address\":\"" + address + "\",\"port\":" + port);
      ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + loop + "]}"));
      ctx.runUntilIdle();
      assertThat(vehicleChannels()).as(address).isEmpty();
    }
    String elsewhere = OutputTest.out(OutputTest.LINK, "UAV North", ",\"mode\":\"udp\",\"address\":\"192.0.2.7\",\"port\":" + port);
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + elsewhere + "]}"));
    ctx.runUntilIdle();
    assertThat(vehicleChannels()).as("another machine's port is free here").hasSize(1);
  }

  @Test
  void criterion104ASecondVehicleOnThePortIsRefusedAndANinthVehicleToo() {
    start();
    int port = OutputTest.freePort();
    announce(HAWK, "Hawk 1", port, true);
    announce(KITE, "Kite 2", port, true);
    assertThat(vehicleChannels()).extracting(ChannelInfo::id).containsExactly(poses(HAWK));
    assertThat(status()).contains("Kite 2 (vehicle): refused (port " + port + " in use by Hawk 1 (vehicle))");
    announce(HAWK, "Hawk 1", port, false);
    assertThat(vehicleChannels()).as("the second takes the port once the first is gone").extracting(ChannelInfo::id).containsExactly(poses(KITE));
    announce(KITE, "Kite 2", port, false);

    for (int i = 1; i <= 9; i++) {
      announce(UUID.fromString(String.format("0193a1f2-7c4e-7d10-9a3b-0000000001%02d", i)), "Vehicle " + i, 20000 + i, true);
    }
    assertThat(vehicleChannels()).hasSize(8);
    assertThat(status()).contains("Vehicle 9 (vehicle): refused (more than 8 vehicle links)").doesNotContain("Vehicle 8 (vehicle): refused");
  }

  // --------------------------------------------------------------------- criterion 105

  @Test
  void criterion105ACameraAboveTheServersDefaultClassificationIsNotSentAndIsCounted() {
    start();
    assertThat(ctx.defaultLabel().classification()).isEqualTo("UNCLASSIFIED");
    announce(HAWK, "Hawk 1", OutputTest.freePort(), true);
    pose(HAWK, SecurityLabel.of("NATO", "RESTRICTED"));
    assertThat(ctx.compute().names()).isEmpty();
    assertThat(ctx.connections().names()).isEmpty();
    assertThat(status()).contains("Hawk 1 (vehicle): Above release limit");

    pose(HAWK, UNCLASSIFIED);
    ctx.computeTask("render-vehicle-" + HAWK).awaitIdle();
    assertThat(status()).contains("above release limit 1");
  }

  // --------------------------------------------------------------------- criterion 106

  @Test
  void criterion106ARestartedPluginHasNoVehicleLinkUntilTheNextItemAndTheSettingsNeverHoldOne() {
    start();
    JsonObject settings = (JsonObject) TestJson.parse("{\"links\":[" + OutputTest.out(OutputTest.LINK, "UAV North", "") + "]}");
    ctx.changeSettings(settings);
    ctx.runUntilIdle();
    announce(HAWK, "Hawk 1", OutputTest.freePort(), true);
    assertThat(vehicleChannels()).hasSize(1);
    assertThat(ctx.settings()).isEqualTo(settings);
    assertThat(TestJson.write(ctx.settings())).doesNotContain(HAWK.toString());
    stop();

    start(Manifest.context().compute(8).folder("imagery", imagery).settings(settings).build());
    assertThat(vehicleChannels()).as("nothing until the next item").isEmpty();
    assertThat(status()).doesNotContain("Hawk 1");
    announce(HAWK, "Hawk 1", OutputTest.freePort(), true);
    assertThat(vehicleChannels()).hasSize(1);
  }

  @Test
  void criterion106ASettingsChangeLeavesARenderingVehicleLinkRunning() {
    start();
    announce(HAWK, "Hawk 1", OutputTest.freePort(), true);
    pose(HAWK, UNCLASSIFIED);
    assertThat(ctx.compute().names()).containsExactly("render-vehicle-" + HAWK);
    var channel = vehicleChannels().getFirst();
    JsonObject links = (JsonObject) TestJson.parse("{\"links\":[" + OutputTest.out(OutputTest.LINK, "UAV North", OutputTest.to(OutputTest.freePort())) + "]}");
    var changed = JsonObject.builder();
    ctx.settings().members().forEach((k, v) -> changed.put(k, k.equals("links") ? links.get("links") : v)); // the imagery folder kept: a new one restarts every pipeline (O10)
    ctx.changeSettings(changed.build());
    ctx.runUntilIdle();
    assertThat(ctx.compute().names()).as("the admin's links change, the vehicle link's pipeline runs on").containsExactly("render-vehicle-" + HAWK);
    assertThat(vehicleChannels()).containsExactly(channel);
  }

  @Test
  void criterion106TheListGivesNamePortStateAndAnnouncerToALoginOnly() {
    start();
    int port = OutputTest.freePort();
    announce(HAWK, "Hawk 1", port, true);
    User login = User.of("u2", "Login only", Set.of());
    assertThat(vehicleLinks(login).values()).singleElement().satisfies(row -> {
      JsonObject o = (JsonObject) row;
      assertThat(o.getString("id")).isEqualTo(HAWK.toString());
      assertThat(o.getString("name")).isEqualTo("Hawk 1");
      assertThat(((dev.emcc.sdk.json.JsonNumber) o.get("port")).longValueExact()).isEqualTo((long) port);
      assertThat(o.getString("state")).isEqualTo("waiting");
      assertThat(o.getString("source")).isEqualTo("mavlink");
      assertThat(TestJson.write(o)).as("no host or user").doesNotContain("127.0.0.1").doesNotContain("u2");
    });

    pose(HAWK, UNCLASSIFIED);
    ctx.computeTask("render-vehicle-" + HAWK).awaitIdle();
    status();
    assertThat(((JsonObject) vehicleLinks(login).get(0)).getString("state")).isEqualTo("rendering");

    pose(HAWK, SecurityLabel.of("NATO", "RESTRICTED"));
    JsonObject stopped = (JsonObject) vehicleLinks(login).get(0);
    assertThat(stopped.getString("state")).as("the owner, 2026-12-19: Stopped with the reason").isEqualTo("stopped");
    assertThat(stopped.getString("detail")).isEqualTo("Above release limit");
  }
}
