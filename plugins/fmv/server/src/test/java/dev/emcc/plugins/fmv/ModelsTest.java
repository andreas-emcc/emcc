package dev.emcc.plugins.fmv;

import static dev.emcc.plugins.fmv.OutputTest.CAMERA;
import static dev.emcc.plugins.fmv.OutputTest.LINK;
import static dev.emcc.plugins.fmv.OutputTest.UNCLASSIFIED;
import static dev.emcc.plugins.fmv.OutputTest.freePort;
import static dev.emcc.plugins.fmv.OutputTest.out;
import static dev.emcc.plugins.fmv.OutputTest.to;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.plugins.fmv.klv.Metadata;
import dev.emcc.plugins.fmv.klv.St0601;
import dev.emcc.plugins.fmv.out.PoseJson;
import dev.emcc.plugins.fmv.out.render.GroundFallback;
import dev.emcc.plugins.fmv.out.render.Renderer;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.plugins.fmv.ts.Program;
import dev.emcc.plugins.fmv.ts.TsReader;
import dev.emcc.plugins.fmv.ts.VideoSize;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.testkit.FakeConversions.FakeEncoder;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import dev.emcc.sdk.worker.SendResult;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pose's tracks drawn as 3D models, end to end through the worker and the compute task (brief
 * section 12; CR-0059 parts 3 and 4; criteria 57 and 58), with the test kit's model library (boxes
 * of the shipped sizes) and ids only.
 */
class ModelsTest {

  static final String TANK = "10061500001202000000"; // land equipment, tank
  static final String HELICOPTER = "10060100001102000000"; // air, military rotary wing
  static final String SHIP = "10063000001201000000"; // sea surface: no model

  @TempDir Path terrain;
  @TempDir Path imagery;

  FakePluginContext ctx;
  long sequence;

  void start() {
    ctx = Manifest.context().compute(8).folder("terrain", terrain).folder("imagery", imagery).build();
    JsonObject kind = (JsonObject) ((JsonArray) Manifest.read().get("channelKinds")).get(0);
    ctx.channels().declare("fmv.camera-pose", kind.getObject("payload"));
    FmvPlugin plugin = new FmvPlugin(ctx::clock);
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

  void useLinks(String... entries) {
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + String.join(",", entries) + "]}"));
    ctx.runUntilIdle();
  }

  /** {@link OutputTest#poseWith}'s pose with a label of its own. */
  static DeclaredItem pose(SecurityLabel label, Instant time, String more) {
    DeclaredItem p = OutputTest.poseWith(CAMERA, time, more);
    return new DeclaredItem(p.kind(), p.id(), label, p.payload());
  }

  /** Where the test pose's frame centre lies on flat ground: {longitude, latitude}. */
  static double[] centre() {
    Renderer.FrameCentre c = Renderer.centre(PoseJson.read(OutputTest.poseWith(CAMERA, Instant.EPOCH, "").payload()), new Terrain(), GroundFallback.SEA_LEVEL);
    return new double[] {c.lon(), c.lat()};
  }

  static String track(String sidc, double lon, double lat, String policy, String classification) {
    return String.format(Locale.ROOT, """
        {"id":"%s","symbol":{"standard":"APP-6D","sidc":"%s"},"position":[%.7f,%.7f],"heading":30,\
        "label":{"policy":"%s","classification":"%s"}}""", UUID.randomUUID(), sidc, lon, lat, policy, classification);
  }

  static String objects(String... tracks) {
    return ",\"objects\":[" + String.join(",", tracks) + "]";
  }

  /** Sends one pose, renders it and returns its picture. */
  byte[] picture(DeclaredItem pose) {
    String task = "render-" + LINK;
    ctx.advance(Duration.ofMillis(40));
    assertThat(ctx.channels().send(new ChannelId("fmv", "out-" + LINK), pose)).isEqualTo(SendResult.ACCEPTED);
    ctx.runUntilIdle();
    ctx.computeTask(task).awaitIdle();
    FakeEncoder e = ctx.conversions().encoders().getLast();
    byte[] last = e.pictures().getLast().data().toArray();
    while (e.waiting() > 0) {
      e.emit(sequence++ % 25 == 0, Bytes.of(new byte[] {0, 0, 1, 0x09, (byte) 0xF0, 0, 0, 1, 0x65}));
    }
    ctx.computeTask(task).awaitIdle();
    return last;
  }

  /** The ST 0601 sets a link's datagrams carry, read as they arrive. */
  static final class Klv implements AutoCloseable {
    final DatagramSocket socket;
    final TsReader reader = new TsReader();
    final List<byte[]> sets = new ArrayList<>();
    final TsReader.Sink sink = new TsReader.Sink() {
      @Override public void program(Program program) {}

      @Override public void header(byte[] packets) {}

      @Override public void klv(byte[] payload) {
        sets.add(payload);
      }

      @Override public void dropped(String reason) {
        throw new AssertionError("dropped: " + reason);
      }

      @Override public void size(VideoSize size) {}
    };

    Klv() throws Exception {
      socket = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
      socket.setSoTimeout(5000);
    }

    int port() {
      return socket.getLocalPort();
    }

    /** The next set's metadata. */
    Metadata next() throws Exception {
      int before = sets.size();
      byte[] buffer = new byte[65_536];
      while (sets.size() == before) {
        DatagramPacket p = new DatagramPacket(buffer, buffer.length);
        try {
          socket.receive(p);
        } catch (SocketTimeoutException e) {
          throw new AssertionError("no KLV set", e);
        }
        reader.feed(buffer, 0, p.getLength(), sink);
      }
      St0601.Result r = St0601.read(sets.getLast()).getFirst();
      assertThat(r.dropped()).isNull();
      return java.util.Objects.requireNonNull(r.metadata());
    }

    @Override
    public void close() {
      socket.close();
    }
  }

  String status() {
    ctx.advance(Duration.ofMillis(500));
    ctx.runUntilIdle();
    return FullStatus.of(ctx, ctx.pluginStatus().detail());
  }

  @Test
  void criterion57APoseWithoutObjectsOrWithNoneRendersAsBeforeAndATrackInViewIsDrawn() {
    start();
    useLinks(out(LINK, "UAV North", to(freePort())));
    double[] c = centre();
    byte[] without = picture(pose(UNCLASSIFIED, ctx.clock(), ""));
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), ""))).as("the same pose, the same picture").isEqualTo(without);
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), objects()))).as("an empty list: byte for byte").isEqualTo(without);
    byte[] tank = picture(pose(UNCLASSIFIED, ctx.clock(), objects(track(TANK, c[0], c[1], "NATO", "UNCLASSIFIED")))); // latitude ≠ longitude
    assertThat(tank).isNotEqualTo(without);
    assertThat(ctx.computeTask("render-" + LINK).counter("models drawn")).isEqualTo(1);
    // the task reports its details once a second (function 44)
    var details = ctx.computeTask("render-" + LINK).details();
    for (long until = System.nanoTime() + 5_000_000_000L; !details.containsKey("models in the last frame") && System.nanoTime() < until; ) {
      java.util.concurrent.locks.LockSupport.parkNanos(50_000_000L);
      details = ctx.computeTask("render-" + LINK).details();
    }
    assertThat(details).containsEntry("models in the last frame", "1");
    assertThat(details.get("models time (median, 10 s)")).matches("\\d+\\.\\d ms");
  }

  @Test
  void criterion57APoseWithTracksTheSchemaRefusesIsRefusedAtSendAndOneFmvCannotReadIsCounted() {
    start();
    useLinks(out(LINK, "UAV North", to(freePort())));
    ChannelId channel = new ChannelId("fmv", "out-" + LINK);
    double[] c = centre();
    String ok = track(TANK, c[0], c[1], "NATO", "UNCLASSIFIED");
    String[] many = new String[33];
    java.util.Arrays.fill(many, ok);
    assertThatThrownBy(() -> ctx.channels().send(channel, pose(UNCLASSIFIED, ctx.clock(), objects(many)))).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> ctx.channels().send(channel, pose(UNCLASSIFIED, ctx.clock(), objects(ok.replace("\"heading\"", "\"name\":\"T-72\",\"heading\"")))))
        .isInstanceOf(IllegalArgumentException.class);
    // the test kit does not check a pattern (ECore does): fmv reads the track again and refuses the pose
    picture(pose(UNCLASSIFIED, ctx.clock(), "")); // a running task, whose details show the counters
    ctx.channels().send(channel, pose(UNCLASSIFIED, ctx.clock(), objects(track("1006150000120200000X", c[0], c[1], "NATO", "UNCLASSIFIED"))));
    ctx.runUntilIdle();
    assertThat(status()).contains("bad pose 1");
  }

  /** Owner AKT A (2026-11-30): the pose's model softness, 0 to 3, absent meaning 0; it softens the models only. */
  @Test
  void thePosesModelSoftnessSoftensTheModelsAndZeroOrNoneDrawsAsBefore() {
    start();
    useLinks(out(LINK, "UAV North", to(freePort())));
    ChannelId channel = new ChannelId("fmv", "out-" + LINK);
    double[] c = centre();
    String tank = objects(track(TANK, c[0], c[1], "NATO", "UNCLASSIFIED"));
    byte[] sharp = picture(pose(UNCLASSIFIED, ctx.clock(), tank));
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), ",\"modelSoftness\":0" + tank))).as("0: byte for byte").isEqualTo(sharp);
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), ",\"modelSoftness\":3" + tank))).as("3").isNotEqualTo(sharp);
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), tank))).as("absent again").isEqualTo(sharp);
    byte[] ground = picture(pose(UNCLASSIFIED, ctx.clock(), ""));
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), ",\"modelSoftness\":3"))).as("no models: nothing to soften").isEqualTo(ground);
    for (String bad : List.of("4", "-1", "1.5", "\"light\"", "true")) { // criterion 57
      assertThatThrownBy(() -> ctx.channels().send(channel, pose(UNCLASSIFIED, ctx.clock(), ",\"modelSoftness\":" + bad + tank))).as(bad)
          .isInstanceOf(IllegalArgumentException.class);
    }
    // fmv reads it again without trusting the schema
    for (String bad : List.of("4", "-1", "1.5", "\"2\"", "true")) {
      assertThatThrownBy(() -> PoseJson.modelSoftness((JsonObject) TestJson.parse("{\"modelSoftness\":" + bad + "}"))).as(bad)
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(PoseJson.modelSoftness((JsonObject) TestJson.parse("{}"))).isZero();
    assertThat(PoseJson.modelSoftness((JsonObject) TestJson.parse("{\"modelSoftness\":2}"))).isEqualTo(2);
  }

  @Test
  void criterion58EachTrackAboveTheLimitOrOutsideTheOrderOrWithoutAModelIsLeftOutAndCounted() {
    start();
    useLinks(out(LINK, "UAV North", to(freePort()) + ",\"highestClassification\":{\"policy\":\"NATO\",\"classification\":\"RESTRICTED\"}"));
    double[] c = centre();
    byte[] without = picture(pose(UNCLASSIFIED, ctx.clock(), ""));
    String secret = track(TANK, c[0], c[1], "NATO", "SECRET");
    String otherPolicy = track(TANK, c[0], c[1], "EU", "UNCLASSIFIED");
    String ship = track(SHIP, c[0], c[1], "NATO", "UNCLASSIFIED");
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), objects(secret, otherPolicy, ship))))
        .as("none of them reaches the task: the picture as without tracks").isEqualTo(without);
    assertThat(ctx.computeTask("render-" + LINK).counter("models drawn")).isZero();
    String status = status();
    assertThat(status).contains("tracks above release limit 1").contains("tracks outside the order 1").contains("tracks without a model 1");

    String unclassified = track(TANK, c[0], c[1], "NATO", "UNCLASSIFIED");
    byte[] drawn = picture(pose(UNCLASSIFIED, ctx.clock(), objects(secret, unclassified)));
    assertThat(drawn).isNotEqualTo(without);
    assertThat(ctx.computeTask("render-" + LINK).counter("models drawn")).isEqualTo(1);
    assertThat(status()).contains("tracks above release limit 2");

    // a SECRET camera is not rendered (criterion 26), whatever its tracks
    int pictures = ctx.conversions().encoders().getLast().pictures().size();
    ctx.advance(Duration.ofMillis(40));
    ctx.channels().send(new ChannelId("fmv", "out-" + LINK), pose(SecurityLabel.of("NATO", "SECRET"), ctx.clock(), objects(unclassified)));
    ctx.runUntilIdle();
    assertThat(ctx.conversions().encoders().getLast().pictures()).hasSize(pictures);
    assertThat(status()).contains("UAV North: Above release limit");
  }

  static final String RESTRICTED_LIMIT = ",\"highestClassification\":{\"policy\":\"NATO\",\"classification\":\"RESTRICTED\"}";

  @Test
  void criterion61ADrawnRestrictedTrackRaisesTheFramesClassificationAndOneOutsideThePictureDoesNot() throws Exception {
    start();
    try (Klv klv = new Klv()) {
      useLinks(out(LINK, "UAV North", to(klv.port()) + RESTRICTED_LIMIT));
      double[] c = centre();
      picture(pose(UNCLASSIFIED, ctx.clock(), ""));
      Metadata none = klv.next();
      assertThat(none.security().classification()).as("the camera's: UNCLASSIFIED").isEqualTo(1);

      picture(pose(UNCLASSIFIED, ctx.clock(), objects(track(TANK, c[0], c[1], "NATO", "RESTRICTED"))));
      Metadata raised = klv.next();
      assertThat(raised.security().classification()).as("raised to RESTRICTED").isEqualTo(2);
      assertThat(raised.security().country()).as("tag 3 stays the camera's").isEqualTo(none.security().country());

      Renderer.FrameCentre below = Renderer.groundAt(PoseJson.read(OutputTest.poseWith(CAMERA, Instant.EPOCH, "").payload()), new Terrain(),
          GroundFallback.SEA_LEVEL, 0, -1.3); // just below the picture's bottom edge
      picture(pose(UNCLASSIFIED, ctx.clock(), objects(track(TANK, below.lon(), below.lat(), "NATO", "RESTRICTED"))));
      assertThat(klv.next().security().classification()).as("not in the picture: not raised").isEqualTo(1);

      picture(pose(UNCLASSIFIED, ctx.clock(), ""));
      assertThat(klv.next().security().classification()).as("and back with the track gone").isEqualTo(1);
    }
  }

  @Test
  void criterion61ATrackHiddenBehindAnotherStillRaisesIt() throws Exception {
    start();
    try (Klv klv = new Klv()) {
      useLinks(out(LINK, "UAV North", to(klv.port()) + RESTRICTED_LIMIT));
      double[] c = centre();
      Renderer.FrameCentre up = Renderer.groundAt(PoseJson.read(OutputTest.poseWith(CAMERA, Instant.EPOCH, "").payload()), new Terrain(), () -> 300, 0, 0);
      String heli = String.format(Locale.ROOT, "{\"id\":\"%s\",\"symbol\":{\"standard\":\"APP-6D\",\"sidc\":\"%s\"},\"position\":[%.7f,%.7f,300],"
          + "\"heading\":0,\"label\":{\"policy\":\"NATO\",\"classification\":\"UNCLASSIFIED\"}}", UUID.randomUUID(), HELICOPTER, up.lon(), up.lat());
      byte[] heliOnly = picture(pose(UNCLASSIFIED, ctx.clock(), objects(heli)));
      assertThat(klv.next().security().classification()).isEqualTo(1);
      byte[] both = picture(pose(UNCLASSIFIED, ctx.clock(), objects(heli, track(TANK, c[0], c[1], "NATO", "RESTRICTED"))));
      assertThat(both).as("the tank is hidden behind the helicopter").isNotEqualTo(heliOnly); // its shadow (AKF A) shows
      // the tank is hidden behind the helicopter: inside the helicopter the picture is the
      // helicopter's alone, and elsewhere only the tank's shadow darkens the ground
      byte[] none = picture(pose(UNCLASSIFIED, ctx.clock(), ""));
      int inside = 0;
      for (int y = 2; y < 358; y++) {
        for (int x = 2; x < 638; x++) {
          int i = y * 640 + x;
          boolean heliAround = true;
          for (int d = -2; d <= 2 && heliAround; d++) {
            for (int e = -2; e <= 2 && heliAround; e++) {
              heliAround = heliOnly[i + d * 640 + e] != none[i + d * 640 + e];
            }
          }
          if (heliAround) {
            inside++;
            assertThat(both[i]).as("inside the helicopter, %d %d", x, y).isEqualTo(heliOnly[i]);
          } else {
            assertThat(both[i] & 0xFF).as("pixel %d %d", x, y).isLessThanOrEqualTo(heliOnly[i] & 0xFF);
          }
        }
      }
      assertThat(inside).isGreaterThan(50);
      assertThat(klv.next().security().classification()).as("yet it raises the classification").isEqualTo(2);
    }
  }

  @Test
  void criterion61TheOverlaysTopCentreShowsTheRaisedClassification() {
    start();
    useLinks(out(LINK, "UAV North", to(freePort()) + RESTRICTED_LIMIT));
    double[] c = centre();
    String restricted = objects(track(TANK, c[0], c[1], "NATO", "RESTRICTED"));
    byte[] raised = picture(pose(UNCLASSIFIED, ctx.clock(), ",\"overlay\":true" + restricted));
    byte[] restrictedCamera = picture(pose(SecurityLabel.of("NATO", "RESTRICTED"), ctx.clock(), ",\"overlay\":true" + restricted));
    byte[] unclassified = picture(pose(UNCLASSIFIED, ctx.clock(), ",\"overlay\":true"));
    assertThat(topCentre(raised)).as("RESTRICTED, as a RESTRICTED camera's").isEqualTo(topCentre(restrictedCamera)).isNotEqualTo(topCentre(unclassified));
  }

  /** The overlay's top centre at 640 × 360: where the classification is written. */
  static byte[] topCentre(byte[] picture) {
    byte[] out = new byte[160 * 30];
    for (int y = 0; y < 30; y++) {
      System.arraycopy(picture, y * 640 + 240, out, y * 160, 160);
    }
    return out;
  }

  @Test
  void anAirTrackFliesAtItsHeightAndAGroundTrackWithAHeightStandsOnTheGround() {
    start();
    useLinks(out(LINK, "UAV North", to(freePort())));
    double[] c = centre();
    byte[] tankOnGround = picture(pose(UNCLASSIFIED, ctx.clock(), objects(track(TANK, c[0], c[1], "NATO", "UNCLASSIFIED"))));
    String raised = track(TANK, c[0], c[1], "NATO", "UNCLASSIFIED").replace(String.format(Locale.ROOT, "%.7f]", c[1]), String.format(Locale.ROOT, "%.7f,300]", c[1]));
    assertThat(raised).contains(",300]");
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), objects(raised)))).as("a tank sent with a height stands on the ground (CR-0059 part 3 point 2)")
        .isEqualTo(tankOnGround);
    String heli = track(HELICOPTER, c[0], c[1], "NATO", "UNCLASSIFIED");
    byte[] heliLow = picture(pose(UNCLASSIFIED, ctx.clock(), objects(heli)));
    String heliHigh = heli.replace(String.format(Locale.ROOT, "%.7f]", c[1]), String.format(Locale.ROOT, "%.7f,300]", c[1]));
    assertThat(picture(pose(UNCLASSIFIED, ctx.clock(), objects(heliHigh)))).as("a helicopter with a height flies").isNotEqualTo(heliLow);
    assertThat(List.of(tankOnGround, heliLow)).doesNotContainNull();
  }
}
