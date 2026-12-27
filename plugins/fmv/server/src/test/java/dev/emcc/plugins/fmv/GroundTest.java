package dev.emcc.plugins.fmv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.klv.Metadata;
import dev.emcc.plugins.fmv.klv.St0601;
import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.PoseJson;
import dev.emcc.plugins.fmv.out.render.GroundFallback;
import dev.emcc.plugins.fmv.out.render.Renderer;
import dev.emcc.plugins.fmv.out.terrain.GroundGrid;
import dev.emcc.plugins.fmv.out.terrain.GroundTile;
import dev.emcc.plugins.fmv.out.terrain.Grounds;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import dev.emcc.plugins.fmv.out.terrain.TileKey;
import dev.emcc.plugins.fmv.ts.Program;
import dev.emcc.plugins.fmv.ts.TsReader;
import dev.emcc.plugins.fmv.ts.VideoSize;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import dev.emcc.sdk.testkit.FakeConversions.FakeEncoder;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.FakeServices;
import dev.emcc.sdk.testkit.PayloadCheck;
import dev.emcc.sdk.testkit.ServiceContract;
import dev.emcc.sdk.testkit.TestJson;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The ground from {@code terrain.heights} through the plugin (brief section 14, functions 51 and 52;
 * criteria 78 to 84 and 88): the test kit's {@link FakeServices} with a provider of {@code terrain}'s
 * own declaration, read from {@code plugins/terrain/plugin.json}. The compute task really runs.
 * Every position has latitude ≠ longitude (ADR-0007).
 */
class GroundTest {

  static final String LINK = OutputTest.LINK;
  static final String TASK = "render-" + LINK;
  static final String SERVICE = "terrain.heights";
  static final double LON = 17.3;
  static final double LAT = 62.4;
  static final ServiceContract HEIGHTS = ServiceContract.read(Manifest.PLUGIN_FOLDER.resolve("../terrain/plugin.json"), "heights");

  @TempDir Path imagery;

  FakePluginContext ctx;
  FmvPlugin plugin;
  long sequence;

  /** Criterion 80's surface: h = 100 + 0.002 · metres east + 0.004 · metres north of (LON, LAT). */
  static double surface(double lon, double lat) {
    double east = (lon - LON) * GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(LAT));
    double north = (lat - LAT) * GroundGrid.METRES_PER_DEGREE;
    return 100 + 0.002 * east + 0.004 * north;
  }

  void start(boolean provider) {
    start(provider, Manifest.context());
  }

  void start(boolean provider, FakePluginContext.Builder builder) {
    ctx = builder.compute(8).folder("imagery", imagery).build();
    if (provider) {
      ctx.services().provider(SERVICE, "1.0.0", HEIGHTS.declaration());
    }
    Manifest.declareKinds(ctx); // camera-pose and vehicle-video, as ECore declares them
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

  void useLink(int port) {
    ctx.changeSettings((JsonObject) TestJson.parse("{\"links\":[" + OutputTest.out(LINK, "UAV North", OutputTest.to(port)) + "]}"));
    ctx.runUntilIdle();
  }

  /** A camera 1 000 m up at a point, heading north-east and looking ahead 30° down: it looks at a point 1 732 m north-east. */
  static DeclaredItem pose(double lon, double lat, java.time.Instant time) {
    return poseLooking(lon, lat, 30, time);
  }

  static DeclaredItem poseLooking(double lon, double lat, double depression, java.time.Instant time) {
    String json = String.format(Locale.ROOT, """
        {"camera":"%s","time":"%s","platform":{"position":[%.7f,%.7f,1000],"heading":45,"pitch":0,"roll":0,"name":"Hawk 1"},
         "pointing":{"azimuth":0,"depression":%s,"roll":0},"fieldOfView":{"horizontal":20,"vertical":11.4},
         "frame":{"width":640,"height":360,"rate":25},"mission":"RECCE NORTH"}""", OutputTest.CAMERA, time, lon, lat, depression);
    return new DeclaredItem("fmv.camera-pose", OutputTest.CAMERA, OutputTest.UNCLASSIFIED, (JsonObject) TestJson.parse(json));
  }

  /** {@code east} and {@code north} metres from (LON, LAT). */
  static double[] at(double east, double north) {
    return new double[] {LON + east / (GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(LAT))), LAT + north / GroundGrid.METRES_PER_DEGREE};
  }

  void send(double lon, double lat) {
    ctx.channels().deliver(new ChannelId("fmv", "out-" + LINK), pose(lon, lat, ctx.clock()));
    ctx.runUntilIdle();
  }

  void send() {
    send(LON, LAT);
  }

  /** Time goes on by {@code millis} with a pose every 500 ms, so the link keeps its camera. */
  void fly(long millis) {
    for (long t = 0; t < millis; t += 500) {
      ctx.advance(Duration.ofMillis(Math.min(500, millis - t)));
      ctx.runUntilIdle();
      send();
    }
  }

  List<FakeServices.Call> calls() {
    return ctx.services().calls(SERVICE);
  }

  List<FakeServices.Call> open() {
    return calls().stream().filter(c -> c.result() == null).toList();
  }

  /** The tile a request asks, from its box. */
  static TileKey key(JsonObject request) {
    double west = request.getNumber("west").doubleValue();
    double south = request.getNumber("south").doubleValue();
    double spacing = (request.getNumber("north").doubleValue() - south) / 127 * GroundGrid.METRES_PER_DEGREE;
    GroundGrid grid = Math.abs(spacing - 10) < 1e-6 ? GroundGrid.FINE : GroundGrid.COARSE;
    TileKey k = new TileKey(grid, (int) Math.round((west + 180) / grid.span()), (int) Math.round((south + 90) / grid.span()));
    assertThat(k.west()).isCloseTo(west, within(1e-9));
    assertThat(k.south()).isCloseTo(south, within(1e-9));
    return k;
  }

  static ServiceData answer(JsonObject request, Grounds.Heights h, boolean incomplete) {
    TileKey k = key(request);
    JsonObject json = JsonObject.builder().put("columns", JsonNumber.of(128)).put("rows", JsonNumber.of(128))
        .put("spacingMetres", JsonNumber.of(k.grid().spacingMetres())).put("incomplete", JsonBoolean.of(incomplete))
        .put("partlyWithoutData", JsonBoolean.of(false)).build();
    return new ServiceData(json, Grounds.bytes(k, h));
  }

  /** Answers every open call with the surface, again and again until none is open: the requests answered, in order. */
  List<JsonObject> answerAll(Grounds.Heights h) {
    List<JsonObject> answered = new ArrayList<>();
    for (List<FakeServices.Call> open = open(); !open.isEmpty(); open = open()) {
      assertThat(open.size()).as("never more than 4 outstanding").isLessThanOrEqualTo(4);
      for (FakeServices.Call c : open) {
        assertThat(c.answer(answer(c.request().json(), h, false))).isTrue();
        answered.add(c.request().json());
      }
      ctx.runUntilIdle();
    }
    return answered;
  }

  String status() {
    ctx.advance(Duration.ofMillis(500));
    ctx.runUntilIdle();
    return ctx.pluginStatus().detail();
  }

  String groundDetail() {
    ctx.computeTask(TASK).awaitIdle();
    status();
    ctx.computeTask(TASK).awaitIdle();
    return ctx.computeTask(TASK).details().get("ground");
  }

  /**
   * A counter of the render task once it has settled: the task parses ground tiles from its own load
   * queue after frames, so an idle inbox does not mean they are all parsed; the value must hold for
   * 100 ms (real time, as the task's thread is real), at most 10 s.
   */
  long counter(String name) {
    var task = ctx.computeTask(TASK);
    long deadline = System.nanoTime() + 10_000_000_000L;
    long last = -1;
    for (int same = 0; same < 5 && System.nanoTime() < deadline; ) {
      task.awaitIdle();
      long now = task.counter(name);
      same = now == last ? same + 1 : 0;
      last = now;
      java.util.concurrent.locks.LockSupport.parkNanos(20_000_000L);
    }
    return last;
  }

  // ------------------------------------------------------------------- criterion 78: the manifest and M11's settings

  @Test
  void criterion78TheManifestUsesTerrainHeightsHasNoTerrainFolderAndHasWallMaxVideos() {
    JsonObject m = Manifest.read();
    assertThat(m.getString("sdkVersion")).isEqualTo("^1.14.0");
    JsonObject use = (JsonObject) ((JsonArray) m.getObject("serverServices").get("uses")).get(0);
    assertThat(use.getString("service")).isEqualTo(SERVICE);
    assertThat(use.getString("version")).isEqualTo("^1.0.0");
    assertThat(use.getString("reason")).isNotBlank();
    assertThat(m.has("dependsOn")).as("fmv works without terrain").isFalse();
    JsonObject settings = m.getObject("settings");
    JsonObject properties = settings.getObject("properties");
    assertThat(properties.has("terrainFolder")).isFalse();
    assertThat(((JsonArray) m.get("folders")).values()).extracting(v -> ((JsonObject) v).getString("id")).containsExactly("imagery");
    JsonObject wall = properties.getObject("wallMaxVideos");
    assertThat(wall.getString("title")).isEqualTo("Videos on a wall");
    assertThat(wall.getString("type")).isEqualTo("integer");
    assertThat(wall.getNumber("default").longValueExact()).isEqualTo(4);
    assertThat(wall.getNumber("minimum").longValueExact()).isEqualTo(1);
    assertThat(wall.getNumber("maximum").longValueExact()).as("the owner's AWS B").isEqualTo(4);
    JsonObject defaults = Manifest.settingDefaults();
    for (int n = 1; n <= 4; n++) {
      assertThat(PayloadCheck.problem(settings, defaults.with("wallMaxVideos", JsonNumber.of(n)))).isNull();
    }
    assertThat(PayloadCheck.problem(settings, defaults.with("wallMaxVideos", JsonNumber.of(0)))).isNotNull();
    assertThat(PayloadCheck.problem(settings, defaults.with("wallMaxVideos", JsonNumber.of(5)))).isNotNull();
    assertThat(PayloadCheck.problem(settings, defaults.with("terrainFolder", JsonString.of("%emcc%/settings/terrain"))))
        .as("an M11 value still passes").isNull();
  }

  @Test
  void criterion78AStoredM11TerrainFolderIsNeverReadAndTheLinksStart() throws Exception {
    try (var receiver = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      JsonObject stored = Manifest.settingDefaults().with("terrainFolder", JsonString.of("%emcc%/settings/terrain"))
          .with("links", TestJson.parse("[" + OutputTest.out(LINK, "UAV North", OutputTest.to(receiver.getLocalPort())) + "]"));
      start(true, Manifest.context().settings(stored));
      send();
      assertThat(status()).contains("UAV North: Rendering Hawk 1");
      assertThat(ctx.folders().calls()).isNotEmpty().allSatisfy(c -> assertThat(c.folder()).isEqualTo("imagery"));
      assertThat(calls()).isNotEmpty();
    }
  }

  // ------------------------------------------------------------------- criterion 79: the requests

  @Test
  void criterion79TheFineTilesAreAskedFirstWithin2KmOfTheViewTheOneThereFirstNeverMoreThan4Outstanding() {
    start(true);
    useLink(OutputTest.freePort());
    send();
    Pose pose = PoseJson.read(pose(LON, LAT, ctx.clock()).payload());
    Renderer.FrameCentre view = Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL); // where the camera looks, on flat ground
    assertThat(view).isNotNull();
    assertThat(view.lon()).isGreaterThan(LON);
    assertThat(view.lat()).isGreaterThan(LAT); // north-east
    List<FakeServices.Call> first = calls();
    assertThat(first).hasSize(4);
    TileKey k0 = key(first.getFirst().request().json());
    assertThat(k0).as("the tile where the camera looks first").isEqualTo(TileKey.containing(GroundGrid.FINE, view.lon(), view.lat()));
    List<JsonObject> answered = answerAll((lon, lat) -> 100);
    Set<TileKey> fine = new HashSet<>();
    boolean coarseSeen = false;
    for (JsonObject r : answered) {
      assertThat(HEIGHTS.requestProblem(ServiceData.of(r))).isNull();
      assertThat(r.getNumber("columns").longValueExact()).isEqualTo(128);
      assertThat(r.getNumber("rows").longValueExact()).isEqualTo(128);
      TileKey k = key(r);
      double spacingEast = (r.getNumber("east").doubleValue() - r.getNumber("west").doubleValue()) / 127 * GroundGrid.METRES_PER_DEGREE;
      assertThat(spacingEast).as("the same angle in longitude").isCloseTo(k.grid().spacingMetres(), within(1e-6));
      if (k.grid() == GroundGrid.FINE) {
        assertThat(coarseSeen).as("the fine tiles before the coarse ring").isFalse();
        fine.add(k);
        double dx = Math.max(0, Math.max(k.west() - view.lon(), view.lon() - k.east())) * GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(view.lat()));
        double dy = Math.max(0, Math.max(k.south() - view.lat(), view.lat() - k.north())) * GroundGrid.METRES_PER_DEGREE;
        assertThat(Math.hypot(dx, dy)).isLessThanOrEqualTo(2_000);
      } else {
        coarseSeen = true;
      }
    }
    assertThat(fine).hasSizeGreaterThan(20);
    assertThat(coarseSeen).isTrue();
    assertThat(answered).hasSize(new HashSet<>(answered).size()); // each once
  }

  // ------------------------------------------------------------------- criterion 80: the ground in the stream

  @Test
  void criterion80TheFrameCentresGroundPointLiesOnTheSurfaceTheFakeAnswers() throws Exception {
    start(true);
    try (var receiver = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
      receiver.setSoTimeout(5000);
      useLink(receiver.getLocalPort());
      send();
      answerAll(GroundTest::surface);
      List<Metadata> sets = new ArrayList<>();
      TsReader reader = new TsReader();
      TsReader.Sink sink = new TsReader.Sink() {
        @Override public void program(Program program) {}

        @Override public void header(byte[] packets) {}

        @Override public void klv(byte[] payload) {
          sets.add(St0601.read(payload).getFirst().metadata());
        }

        @Override public void dropped(String reason) {}

        @Override public void size(VideoSize size) {}
      };
      byte[] buffer = new byte[65_536];
      for (int i = 0; i < 6; i++) {
        send();
        ctx.computeTask(TASK).awaitIdle();
        encode();
        ctx.computeTask(TASK).awaitIdle();
        ctx.advance(Duration.ofMillis(40));
      }
      assertThat(counter("ground tiles parsed")).isGreaterThan(20);
      while (sets.size() < 6) {
        var p = new DatagramPacket(buffer, buffer.length);
        receiver.receive(p);
        reader.feed(buffer, 0, p.getLength(), sink);
      }
      Metadata m = sets.getLast(); // a frame after every tile was parsed
      assertThat(m.hasFrameCenter()).isTrue();
      double lon = m.frameCenterLongitude();
      double lat = m.frameCenterLatitude();
      assertThat(m.frameCenterElevation()).as("tag 25 on the surface at tags 23 and 24").isCloseTo(surface(lon, lat), within(0.5));
      assertThat(m.frameCenterElevation()).as("not the flat 0 m").isGreaterThan(100);
      // the mirrored reading (rows as columns) lies off the surface: TerrainTest's criterion80TheMirroredReading…
    }
  }

  /** The link's encoder gives an access unit for each picture waiting, a keyframe every 25th (as {@link OutputTest#encode}). */
  void encode() {
    FakeEncoder e = ctx.conversions().encoders().stream().filter(x -> x.name().startsWith("out-" + LINK + "-")).toList().getLast();
    while (e.waiting() > 0) {
      boolean keyframe = sequence++ % 25 == 0;
      byte[] au = new byte[keyframe ? 4000 : 600];
      au[2] = 1;
      au[3] = 0x09;
      au[4] = (byte) 0xF0;
      au[7] = 1;
      au[8] = (byte) (keyframe ? 0x65 : 0x41);
      e.emit(keyframe, Bytes.of(au));
    }
  }

  // ------------------------------------------------------------------- criterion 81: incomplete

  @Test
  void criterion81AnIncompleteAnswerIsDrawnAtOnceAskedAgainAfter1SecondAndTheCompleteOneReplacesIt() {
    start(true);
    useLink(OutputTest.freePort());
    send();
    FakeServices.Call first = calls().getFirst();
    JsonObject box = first.request().json();
    first.answer(answer(box, (lon, lat) -> 50, true));
    ctx.runUntilIdle();
    send();
    assertThat(counter("ground tiles parsed")).as("drawn at once").isEqualTo(1);
    assertThat(groundDetail()).contains("incomplete 1");
    answerAll((lon, lat) -> 50); // the rest of the plan: the slots free for the incomplete tile (asked again within the 4 outstanding)
    long asked = calls().stream().filter(c -> c.request().json().equals(box)).count();
    assertThat(asked).isEqualTo(1);
    fly(1000);
    List<FakeServices.Call> again = calls().stream().filter(c -> c.request().json().equals(box)).toList();
    assertThat(again).as("asked again after 1 s").hasSize((int) asked + 1);
    long parsed = counter("ground tiles parsed");
    again.getLast().answer(answer(box, (lon, lat) -> 60, false));
    ctx.runUntilIdle();
    send();
    assertThat(counter("ground tiles parsed")).as("the complete answer replaces it").isEqualTo(parsed + 1);
    assertThat(counter("ground tiles dropped")).as("replaced, not dropped").isZero();
    fly(3000);
    assertThat(calls().stream().filter(c -> c.request().json().equals(box)).count()).as("complete: not asked again").isEqualTo(asked + 1);
  }

  // ------------------------------------------------------------------- criterion 82: no provider

  @Test
  void criterion82WithoutAProviderTheGroundIsFlatThenItsUpAndStoppingItFlattensItAgain() {
    start(false);
    useLink(OutputTest.freePort());
    send();
    assertThat(status()).contains("Ground: no height service");
    assertThat(groundDetail()).startsWith("no height service, 0 tiles held");
    fly(3000);
    assertThat(calls()).as("nothing asked, no polling").isEmpty();
    assertThat(counter("ground tiles parsed")).isZero();

    ctx.services().provider(SERVICE, "1.0.0", HEIGHTS.declaration()); // watch says Up
    ctx.runUntilIdle();
    assertThat(calls()).as("the wanted tiles are asked").hasSize(4);
    assertThat(status()).contains("Ground: waiting for heights");
    answerAll(GroundTest::surface);
    send();
    assertThat(status()).contains("Ground: from terrain");
    assertThat(groundDetail()).startsWith("from terrain, finest 10 m, ").contains(" tiles held, ");

    double[] on = at(1_000, 0); // a new fine plan: asks outstanding
    send(on[0], on[1]);
    assertThat(open()).isNotEmpty();
    long parsed = counter("ground tiles parsed");
    ctx.services().stop(SERVICE);
    ctx.runUntilIdle();
    send(on[0], on[1]);
    assertThat(calls()).allSatisfy(c -> assertThat(c.result()).isNotNull());
    assertThat(calls().stream().filter(c -> c.result() instanceof ServiceResult.Failed f && f.reason() == ServiceFailure.STOPPED)).isNotEmpty();
    assertThat(status()).contains("Ground: no height service");
    assertThat(counter("ground tiles dropped")).as("flat at 0 m again").isEqualTo(parsed);
    int before = calls().size();
    fly(3000);
    assertThat(calls()).as("down: nothing asked").hasSize(before);
    ctx.services().start(SERVICE);
    ctx.runUntilIdle();
    assertThat(calls()).as("up again: asked without touching fmv").hasSizeGreaterThan(before);
  }

  // ------------------------------------------------------------------- criterion 83: the other failures

  @Test
  void criterion83ATimeoutIsAskedAgainAfter1Second() {
    start(true);
    useLink(OutputTest.freePort());
    send();
    List<JsonObject> boxes = calls().stream().map(c -> c.request().json()).toList();
    fly(4500);
    assertThat(open()).hasSize(4);
    assertThat(status()).contains("Ground: waiting for heights");
    fly(500); // 5 s: TIMEOUT
    assertThat(calls().subList(0, 4)).allSatisfy(c -> assertThat(c.result()).isInstanceOf(ServiceResult.Failed.class)
        .satisfies(r -> assertThat(((ServiceResult.Failed) r).reason()).isEqualTo(ServiceFailure.TIMEOUT)));
    List<JsonObject> rest = answerAll((lon, lat) -> 100); // the rest of the plan takes the free slots; the four wait 1 s
    assertThat(rest).doesNotContainAnyElementsOf(boxes);
    int before = calls().size();
    fly(1000);
    assertThat(calls()).hasSize(before + 4);
    assertThat(calls().subList(before, before + 4)).extracting(c -> c.request().json()).containsExactlyElementsOf(boxes);
    assertThat(groundDetail()).contains("TIMEOUT 4");
  }

  @Test
  void criterion83BusyIsAskedAgainAfter1Second() {
    start(true, Manifest.context().caps(3, 1000));
    useLink(OutputTest.freePort());
    send();
    List<FakeServices.Call> asked = calls();
    assertThat(asked.size()).as("the plugin's cap took some").isLessThan(4);
    assertThat(groundDetail()).contains("BUSY ");
    answerAll((lon, lat) -> 100);
    fly(1000);
    answerAll((lon, lat) -> 100);
    fly(1000);
    answerAll((lon, lat) -> 100);
    assertThat(counter("ground tiles parsed")).as("the busy ones were asked again and drawn").isGreaterThan(asked.size());
  }

  @Test
  void criterion83RefusedShowsItsReasonAndIsNotAskedAgainUntilTheNextPlan() {
    start(true);
    useLink(OutputTest.freePort());
    send();
    FakeServices.Call first = calls().getFirst();
    JsonObject box = first.request().json();
    first.refuse("no heights at 10 m here");
    ctx.runUntilIdle();
    assertThat(status()).contains("Ground: no heights at 10 m here");
    fly(3000);
    answerAll((lon, lat) -> 100);
    fly(3000);
    assertThat(calls().stream().filter(c -> c.request().json().equals(box))).as("not asked again").hasSize(1);
    double[] on = at(600, 0); // the next plan
    send(on[0], on[1]);
    answerAll((lon, lat) -> 100);
    assertThat(calls().stream().filter(c -> c.request().json().equals(box))).as("asked at the next plan").hasSize(2);
  }

  @Test
  void criterion83ABadAnswerIsCountedAndNotDrawnAndInvalidAnswerIsNamed() {
    start(true);
    useLink(OutputTest.freePort());
    send();
    List<FakeServices.Call> four = calls();
    JsonObject json = answer(four.get(0).request().json(), (lon, lat) -> 100, false).json();
    four.get(0).answer(new ServiceData(json, Bytes.of(new byte[1000])));
    ctx.runUntilIdle();
    send();
    assertThat(counter("ground tiles parsed")).as("not drawn").isZero();
    assertThat(groundDetail()).contains("bad answer 1");
    assertThat(status()).contains("Ground: bad answer: 1000 bytes, not 65536");
    JsonObject broken = JsonObject.builder().put("columns", JsonNumber.of(128)).put("rows", JsonNumber.of(128)).build(); // no spacingMetres, incomplete, …
    four.get(1).answer(new ServiceData(broken, Grounds.bytes(key(four.get(1).request().json()), (lon, lat) -> 100)));
    ctx.runUntilIdle();
    assertThat(four.get(1).result()).isInstanceOf(ServiceResult.Failed.class);
    assertThat(groundDetail()).contains("INVALID_ANSWER 1");
    assertThat(status()).contains("Ground: INVALID_ANSWER");
    assertThat(ctx.effectiveStatus().state()).as("the level does not change (G10)").isEqualTo(dev.emcc.sdk.PluginState.OK);
  }

  // ------------------------------------------------------------------- criterion 84: the tiles held

  @Test
  void criterion84ALongFlightKeepsAtMost256TilesPerLink() {
    start(true);
    useLink(OutputTest.freePort());
    for (int km = 0; km <= 40; km++) {
      double[] p = at(km * 1000.0, 0);
      send(p[0], p[1]);
      answerAll((lon, lat) -> 100);
      ctx.advance(Duration.ofMillis(200));
      ctx.runUntilIdle();
    }
    send(at(40_000, 0)[0], LAT);
    long held = counter("ground tiles parsed") - counter("ground tiles dropped");
    assertThat(counter("ground tiles dropped")).as("the oldest went").isPositive();
    assertThat(held).isEqualTo(256);
    assertThat(groundDetail()).contains(", 256 tiles held, ");
  }

  // ------------------------------------------------------------------- criterion 88: the coarse ring

  @Test
  void criterion88TheCoarseRingFollowsTheFineTilesAndIsPlannedAgainAfter5Km() {
    start(true);
    useLink(OutputTest.freePort());
    send();
    List<TileKey> ring = answerAll((lon, lat) -> 100).stream().map(GroundTest::key).filter(k -> k.grid() == GroundGrid.COARSE).toList();
    assertThat(ring).as("every tile meeting the 10 km circle round the camera, and no other (AWB)")
        .containsExactlyInAnyOrderElementsOf(Grounds.meetingTheCircle(GroundGrid.COARSE, LON, LAT, 10_000));
    double[] moved = at(5_100, 0);
    send(moved[0], moved[1]);
    List<TileKey> next = answerAll((lon, lat) -> 100).stream().map(GroundTest::key).filter(k -> k.grid() == GroundGrid.COARSE).toList();
    assertThat(next).as("the ring planned again: only the new tiles asked").isNotEmpty().doesNotContainAnyElementsOf(ring);
  }

  @Test
  void criterion88ACameraLookingAtTheHorizonDrawsTheFarGroundOnTheCoarseGridNotAt0Metres() {
    Terrain ring = Grounds.covering(GroundGrid.COARSE, LON - 0.25, LAT - 0.1, LON + 0.25, LAT + 0.1, (lon, lat) -> 300);
    Pose pose = PoseJson.read(poseLooking(LON, LAT, 6, java.time.Instant.EPOCH).payload()); // 6° down: the ground about 7 km off
    Renderer.FrameCentre far = Renderer.groundAt(pose, ring, GroundFallback.SEA_LEVEL, 0, 0);
    assertThat(far).isNotNull();
    assertThat(far.height()).isCloseTo(300, within(1e-3));
    assertThat(far.slantRange()).isBetween(6_000.0, 9_000.0);
    Renderer.FrameCentre flat = Renderer.groundAt(pose, new Terrain(), GroundFallback.SEA_LEVEL, 0, 0);
    assertThat(flat).isNotNull();
    assertThat(flat.height()).isZero();
    assertThat(GroundTile.BYTES).isEqualTo(65_536);
  }
}
