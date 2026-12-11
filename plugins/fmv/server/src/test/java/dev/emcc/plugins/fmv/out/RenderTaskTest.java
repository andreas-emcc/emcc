package dev.emcc.plugins.fmv.out;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.compute.ComputeRef;
import dev.emcc.sdk.compute.ComputeSpec;
import dev.emcc.sdk.connection.ConnectionRef;
import dev.emcc.sdk.connection.ConnectionSpec;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.stream.EncoderSpec;
import dev.emcc.sdk.testkit.FakeConversions.FakeEncoder;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.TestJson;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The render task's side of a new encoder (owner AJG A): a new bit rate or keyframe interval gives
 * the running task a new encoder; the stopped one's last pictures are not muxed, and the transport
 * stream goes on with the same muxer, since the sender is the same.
 */
class RenderTaskTest {

  private FakePluginContext ctx;

  @AfterEach
  void stop() {
    if (ctx != null) {
      ctx.compute().stopAll();
      ctx.connections().stopAll();
    }
  }

  private static Pose pose(java.time.Instant at) {
    return PoseJson.read((JsonObject) TestJson.parse(String.format(Locale.ROOT, """
        {"camera":"0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b57","time":"%s","platform":{"position":[17.3,62.4,1000],"heading":45,"pitch":0,"roll":0},
         "pointing":{"azimuth":90,"depression":30,"roll":0},"fieldOfView":{"horizontal":20,"vertical":11.4},
         "frame":{"width":640,"height":360,"rate":25}}""", at)));
  }

  /** An access unit as the test encoder gives it: a delimiter and a slice. */
  private static Bytes accessUnit(boolean key) {
    byte[] au = new byte[key ? 4000 : 600];
    au[2] = 1;
    au[3] = 0x09;
    au[4] = (byte) 0xF0;
    au[7] = 1;
    au[8] = (byte) (key ? 0x65 : 0x41);
    return Bytes.of(au);
  }

  /** The PID of a datagram's first transport stream packet. */
  private static int firstPid(SendItem item) {
    byte[] d = ((SendItem.Datagrams) item).datagrams().getFirst().toArray();
    return (d[1] & 0x1F) << 8 | d[2] & 0xFF;
  }

  @Test
  void ajgA1TheTaskMuxesOnlyTheCurrentEncodersPicturesAndTheStreamGoesOn() {
    ctx = FakePluginContext.builder("fmv").compute(2).build();
    WorkerRef<OutputMsg> worker = ctx.workers().spawn(WorkerSpec.of("outputs", OutputMsg.class, () -> (m, c) -> { }));
    ConnectionRef<SendItem> sender = ctx.connections().start(ConnectionSpec.of("send", SendItem.class), () -> t -> {
      while (!t.stopping()) {
        t.poll(Duration.ofMillis(20));
      }
    });
    ComputeRef<TaskItem> task = ctx.compute().start(ComputeSpec.of("render", TaskItem.class), () -> new RenderTask("link", worker, ctx::clock));
    OutLink link = OutLink.from((JsonObject) TestJson.parse("""
        {"id":"0193a1f2-7c4e-7d10-9a3b-000000000001","name":"UAV North","direction":"out","mode":"udp","port":15000}"""));
    EncoderSpec frame = EncoderSpec.of("render", 640, 360, 25).bitrate(4_000_000).keyframeSeconds(1);
    FakeEncoder first = ctx.conversions().encode(new EncoderSpec("enc-1", 640, 360, 25, 4_000_000, 1), task, p -> TaskItem.Encoded.of(1, p), worker,
        e -> new OutputMsg.Ignored());
    task.post(new TaskItem.Setup(frame, sender, link));
    task.post(new TaskItem.UseEncoder(first, 1));
    task.post(new TaskItem.Frame(pose(ctx.clock()), 1, "Hawk 1", false));
    ctx.computeTask("render").awaitIdle();
    task.post(new TaskItem.Frame(pose(ctx.clock()), 1, "Hawk 1", false)); // a second picture waits in the first encoder
    ctx.computeTask("render").awaitIdle();
    assertThat(first.pictures()).hasSize(2);
    first.emit(true, accessUnit(true));
    ctx.computeTask("render").awaitIdle();
    assertThat(ctx.computeTask("render").counter("muxed")).isEqualTo(1);

    // the worker's new encoder: a new bit rate, the same sender
    EncoderSpec next = EncoderSpec.of("render", 640, 360, 25).bitrate(6_000_000).keyframeSeconds(2);
    FakeEncoder second = ctx.conversions().encode(new EncoderSpec("enc-2", 640, 360, 25, 6_000_000, 2), task, p -> TaskItem.Encoded.of(2, p), worker,
        e -> new OutputMsg.Ignored());
    task.post(new TaskItem.Setup(next, sender, link));
    task.post(new TaskItem.UseEncoder(second, 2));
    ctx.computeTask("render").awaitIdle();
    first.emit(false, accessUnit(false)); // the old encoder's last picture, as ECore's flushes it
    ctx.computeTask("render").awaitIdle();
    assertThat(ctx.computeTask("render").counter("old encoder's pictures dropped")).isEqualTo(1);
    assertThat(ctx.computeTask("render").counter("muxed")).isEqualTo(1);

    ctx.advance(Duration.ofMillis(40));
    task.post(new TaskItem.Frame(pose(ctx.clock()), 1, "Hawk 1", false));
    ctx.computeTask("render").awaitIdle();
    assertThat(second.pictures()).hasSize(1);
    second.emit(true, accessUnit(true));
    ctx.computeTask("render").awaitIdle();
    assertThat(ctx.computeTask("render").counter("muxed")).isEqualTo(2);
    List<SendItem> sent = ctx.connections().task("send", SendItem.class).posted();
    assertThat(sent).hasSize(2);
    assertThat(firstPid(sent.get(0))).as("a new stream begins with the PAT").isZero();
    assertThat(firstPid(sent.get(1))).as("the same muxer: the PAT comes every third picture, not again at once").isNotZero();
  }

  @Test
  void m11F1NoImageryCountsOnlyAFrameWhoseGroundHasNoneAndAPartlyCoveredOneIsPartWithoutImagery() {
    ctx = FakePluginContext.builder("fmv").compute(2).build();
    WorkerRef<OutputMsg> worker = ctx.workers().spawn(WorkerSpec.of("outputs", OutputMsg.class, () -> (m, c) -> { }));
    ConnectionRef<SendItem> sender = ctx.connections().start(ConnectionSpec.of("send", SendItem.class), () -> t -> {
      while (!t.stopping()) {
        t.poll(Duration.ofMillis(20));
      }
    });
    ComputeRef<TaskItem> task = ctx.compute().start(ComputeSpec.of("render", TaskItem.class), () -> new RenderTask("link", worker, ctx::clock));
    OutLink link = OutLink.from((JsonObject) TestJson.parse("""
        {"id":"0193a1f2-7c4e-7d10-9a3b-000000000001","name":"UAV North","direction":"out","mode":"udp","port":15000}"""));
    FakeEncoder encoder = ctx.conversions().encode(new EncoderSpec("enc-1", 640, 360, 25, 4_000_000, 1), task, p -> TaskItem.Encoded.of(1, p), worker,
        e -> new OutputMsg.Ignored());
    task.post(new TaskItem.Setup(EncoderSpec.of("render", 640, 360, 25).bitrate(4_000_000).keyframeSeconds(1), sender, link));
    task.post(new TaskItem.UseEncoder(encoder, 1));

    // no imagery at all: the ground is grey, "no imagery"
    task.post(new TaskItem.Frame(pose(ctx.clock()), 1, "Hawk 1", false));
    ctx.computeTask("render").awaitIdle();
    assertThat(ctx.computeTask("render").counter("no imagery")).isEqualTo(1);
    assertThat(ctx.computeTask("render").counter("part without imagery")).isZero();

    // a tile over the west part of the view (the camera at 17.3, 62.4 looks south-east, its frame centre about
    // 17.3235, 62.389): imagery on part of the ground, the rest grey, "part without imagery"
    byte[] samples = new byte[64 * 64];
    Arrays.fill(samples, (byte) 200);
    ImagerySet.TileSpec west = new ImagerySet.TileSpec("west.tif", 17.29, 62.37, 17.3235, 62.41, 64, 64);
    task.post(new TaskItem.UseSet(new ImagerySet("test", "Test", "emcc tests", "CC0-1.0", ImagerySet.Crs.EPSG_4326, List.of(west))));
    task.post(new TaskItem.Raster("test", west, 64, 64, 1, Bytes.of(samples)));
    long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos(); // the task decodes it between frames (F1), so wait for it
    while (ctx.computeTask("render").counter("tiles decoded") < 1 && System.nanoTime() < deadline) {
      Thread.onSpinWait();
    }
    assertThat(ctx.computeTask("render").counter("tiles decoded")).isEqualTo(1);
    ctx.advance(Duration.ofMillis(40));
    task.post(new TaskItem.Frame(pose(ctx.clock()), 1, "Hawk 1", false));
    ctx.computeTask("render").awaitIdle();
    assertThat(ctx.computeTask("render").counter("rendered")).isEqualTo(2);
    assertThat(ctx.computeTask("render").counter("no imagery")).isEqualTo(1);
    assertThat(ctx.computeTask("render").counter("part without imagery")).isEqualTo(1);
  }

  @Test
  void m11F1TheMonitorGivesTheLastFramesShareOfGroundWithoutImagery() {
    assertThat(RenderTask.withoutImagery(0, 0)).isEqualTo("no ground");
    assertThat(RenderTask.withoutImagery(0, 230_400)).isEqualTo("0 %");
    assertThat(RenderTask.withoutImagery(12, 230_400)).isEqualTo("under 1 %");
    assertThat(RenderTask.withoutImagery(78_336, 230_400)).isEqualTo("34 %");
    assertThat(RenderTask.withoutImagery(230_399, 230_400)).isEqualTo("100 %");
    assertThat(RenderTask.withoutImagery(230_400, 230_400)).isEqualTo("100 %");
  }
}
