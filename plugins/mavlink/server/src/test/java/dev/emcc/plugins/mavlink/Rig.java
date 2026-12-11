package dev.emcc.plugins.mavlink;

import dev.emcc.plugins.mavlink.codec.Drop;
import dev.emcc.plugins.mavlink.codec.Frame;
import dev.emcc.plugins.mavlink.codec.FrameEncoder;
import dev.emcc.plugins.mavlink.codec.FrameParser;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.sdk.DataType;
import dev.emcc.sdk.DeclaredField;
import dev.emcc.sdk.FieldSet;
import dev.emcc.sdk.Workspace;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.Layer;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * A mavlink plugin on the test kit, with the Simulation workspace, the manifest's data type, field and
 * field set, and a controller on a real loopback UDP socket.
 */
final class Rig implements AutoCloseable {

  static final Workspace SIMULATION = new Workspace("simulator.simulation", "Simulation", "plugin.simulator.view", "plugin.simulator.edit", 100);
  static final DataType VEHICLE = new DataType("mavlink.vehicle", "MAVLink vehicle", null, "mavlink", DataType.Defaults.NONE, List.of("mavlink.vehicle"), false);

  final FakePluginContext ctx;
  final MavlinkPlugin plugin;
  /** The controller's socket: the link sends here. */
  final DatagramSocket controller;
  final List<Frame> heard = new ArrayList<>();

  Rig(JsonObject settings, DatagramSocket controller, boolean simulation) {
    this(builder(settings, simulation).build(), controller);
  }

  Rig(FakePluginContext ctx, DatagramSocket controller) {
    this.ctx = ctx;
    this.controller = controller;
    this.plugin = new MavlinkPlugin(ctx::clock);
  }

  static FakePluginContext.Builder builder(JsonObject settings, boolean simulation) {
    var b = FakePluginContext.builder("mavlink").settings(settings)
        .dataTypes(VEHICLE)
        .declaredFields(DeclaredField.of("mavlink", "vehicle", DeclaredField.Type.TEXT, "MAVLink vehicle"))
        .fieldSets(new FieldSet("mavlink", "vehicle", "MAVLink vehicle", List.of("vehicle")));
    return simulation ? b.workspaces(SIMULATION) : b;
  }

  static DatagramSocket controllerSocket() {
    try {
      var s = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
      s.setSoTimeout(100);
      return s;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static int freeUdpPort() {
    try (var s = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      return s.getLocalPort();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Settings with one UDP link from {@code listen} to the controller, with the given vehicles' JSON. */
  static JsonObject udpLink(int listen, int controllerPort, String vehicles) {
    return udpLink("127.0.0.1", listen, controllerPort, vehicles);
  }

  static JsonObject udpLink(String address, int listen, int controllerPort, String vehicles) {
    return (JsonObject) TestJson.parse("""
        {"links": [{"id": "0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b", "name": "qgc-1", "transport": "udp",
          "listen": {"address": "%s", "port": %d}, "host": "127.0.0.1", "port": %d,
          "highestClassification": {"policy": "NATO", "classification": "RESTRICTED"},
          "vehicles": [%s]}]}""".formatted(address, listen, controllerPort, vehicles));
  }

  static final String TWO_VEHICLES = """
      {"id": "v-1", "name": "Hawk 1", "systemId": 1, "home": {"longitude": 17.30, "latitude": 62.40, "height": 10}},
      {"id": "v-2", "name": "Hawk 2", "systemId": 2, "kind": "fixed-wing", "home": {"longitude": 17.35, "latitude": 62.42, "height": 12}}""";

  Rig started() {
    plugin.init(ctx);
    plugin.start();
    settle();
    return this;
  }

  /** Lets the workers and the tasks work, briefly, on real time for the sockets. */
  void settle() {
    for (int i = 0; i < 20; i++) {
      ctx.runUntilIdle();
      sleep(10);
    }
    ctx.runUntilIdle();
  }

  /** Waits until a condition holds, running the workers. */
  void await(BooleanSupplier condition, String what) {
    long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (System.nanoTime() < end) {
      ctx.runUntilIdle();
      if (condition.getAsBoolean()) {
        return;
      }
      sleep(10);
    }
    throw new AssertionError("timed out waiting for " + what);
  }

  /** Advances the fake clock by a second in steps, so the timers fire and the task sends. */
  void seconds(double n) {
    long steps = Math.round(n * 10);
    for (long i = 0; i < steps; i++) {
      ctx.advance(Duration.ofMillis(100));
    }
    settle();
  }

  /**
   * As {@link #seconds}, but letting the task send after each step, so no telemetry is coalesced
   * away: for counting the rates.
   */
  void secondsPaced(double n) {
    long steps = Math.round(n * 10);
    for (long i = 0; i < steps; i++) {
      ctx.advance(Duration.ofMillis(100));
      ctx.runUntilIdle();
      sleep(5);
    }
    settle();
  }

  /** Reads what the controller socket got until it is quiet; returns the frames, and the source ports. */
  List<Received> receive() {
    List<Received> out = new ArrayList<>();
    byte[] buffer = new byte[65_535];
    var parser = new FrameParser();
    while (true) {
      var packet = new DatagramPacket(buffer, buffer.length);
      try {
        controller.receive(packet);
      } catch (SocketTimeoutException e) {
        return out;
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      int port = packet.getPort();
      parser.datagram(buffer, 0, packet.getLength(), new FrameParser.Sink() {
        @Override
        public void frame(Frame frame) {
          out.add(new Received(frame, port));
        }

        @Override
        public void dropped(Drop why) {
          throw new AssertionError("the link sent a bad frame: " + why);
        }
      });
    }
  }

  record Received(Frame frame, int sourcePort) {}

  /** Sends a frame from the controller's socket (system 255, component 190, as QGroundControl) to the link. */
  void sendFromController(int linkPort, MavMessage message) {
    send(controller, linkPort, message);
  }

  static void send(DatagramSocket from, int linkPort, MavMessage message) {
    byte[] frame = FrameEncoder.encode(0, 255, 190, message);
    try {
      from.send(new DatagramPacket(frame, frame.length, new InetSocketAddress(InetAddress.getLoopbackAddress(), linkPort)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  List<Layer> simulationLayers() {
    return ctx.store().layers().stream().filter(l -> SIMULATION.id().equals(l.content().workspace())).toList();
  }

  List<MapObject> vehicles() {
    return ctx.store().objects().stream().filter(o -> o.content().dataType().equals("mavlink.vehicle")).toList();
  }

  String status() {
    return ctx.pluginStatus().detail();
  }

  Map<String, Long> counters() {
    return ctx.connectionTask("qgc-1").counters();
  }

  static void sleep(long ms) {
    try {
      Thread.sleep(ms);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {
    plugin.stop();
    ctx.connections().stopAll();
    controller.close();
  }
}
