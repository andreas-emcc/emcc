package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.testkit.FakeHttpExchange;
import dev.emcc.sdk.testkit.TestJson;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The tracks in the pose for {@code fmv}'s 3D models (brief section 11, functions 21 to 25, criteria 37
 * to 40, 42, 43 and 45; CR-0059 part 3; the models' softness, AKT A), with the test kit's {@code FakeModelLibrary} and {@code fmv}'s
 * {@code camera-pose} schema declared to the fake channels.
 */
class ModelsTest {

  /** APP-6D SIDCs, digits 5 and 6 the symbol set and 11 to 16 the entity (CR-0059 part 2). */
  static final String TANK = "10061500001202000000";
  static final String HELICOPTER = "10030100001102000000";
  static final String FIGHTER = "10030100001101040000";
  static final String BOMBER = "10030100001101030000";

  private static final SecurityLabel RESTRICTED = SecurityLabel.of("NATO", "RESTRICTED");

  private static Rig rig(@Nullable StoreSpy spy) {
    Rig rig = new Rig();
    rig.ctx.channels().declare(CameraWorker.KIND, SendTest.schema());
    rig.ctx.channels().addOther(SendTest.fmvOut(SendTest.OUT, "UAV North (out)"));
    return spy == null ? rig.started() : rig.started(spy);
  }

  /** The point {@code metres} from {@code from} towards {@code azimuth}, on the ground (no altitude). */
  private static Position along(Position from, double azimuth, double metres) {
    Position p = Geodesy.direct(Position.of(from.longitude(), from.latitude()), azimuth, metres);
    return Position.of(p.longitude(), p.latitude());
  }

  private static Position at(Position p, double altitude) {
    return Position.of(p.longitude(), p.latitude(), altitude);
  }

  private static UUID tank(Rig rig, Position at) {
    return rig.symbol(at, TANK, null, null, "Tank", rig.ctx.defaultLabel());
  }

  private static UUID start(Rig rig, UUID platform, String settings) {
    UUID id = rig.camera(platform, "\"output\": \"fmv/out-a\", " + settings);
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    return id;
  }

  private static List<DeclaredItem> sent(Rig rig) {
    return rig.ctx.channels().sentDeclared(SendTest.OUT);
  }

  private static @Nullable JsonArray objects(DeclaredItem item) {
    return item.payload().get("objects") instanceof JsonArray a ? a : null;
  }

  private static JsonArray lastObjects(Rig rig) {
    JsonArray a = objects(sent(rig).getLast());
    assertThat(a).as("the pose has objects").isNotNull();
    return a;
  }

  private static List<UUID> ids(JsonArray objects) {
    var ids = new ArrayList<UUID>();
    objects.values().forEach(v -> ids.add(UUID.fromString(((JsonObject) v).getString("id"))));
    return ids;
  }

  private static List<Double> position(JsonObject item) {
    var list = new ArrayList<Double>();
    ((JsonArray) item.get("position")).values().forEach(v -> list.add(((JsonNumber) v).doubleValue()));
    return list;
  }

  /** The subscriptions on all of Simulation, the tracks' record's (the other one is by id). */
  private static long recordSubscriptions(StoreSpy spy) {
    return spy.active().stream().filter(s -> s.query.ids().isEmpty()).count();
  }

  @Test
  @DisplayName("Criterion 37 (sdkVersion ^1.13.0 since M11's V4, ^1.11.0 at least); the record's subscription only while a camera with 3D models runs; a bomber has no model")
  void criterion37() {
    assertThat(Manifest.read().getString("sdkVersion")).isEqualTo("^1.13.0");
    StoreSpy spy = new StoreSpy();
    Rig rig = rig(spy);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.track(p);
    UUID kite = rig.track(rig.layer, Position.of(17.5, 62.5, 1000), null, null, "Kite");
    UUID fighter = rig.symbol(along(p, 0, 3000), FIGHTER, null, null, "Fighter", rig.ctx.defaultLabel());
    rig.symbol(along(p, 2, 3000), BOMBER, null, null, "Bomber", rig.ctx.defaultLabel());
    UUID plain = rig.camera(kite, "\"depression\": 0"); // no output: U10 gives the one output to the other
    Rig.answer(rig.post("/cameras/" + plain + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(100));
    assertThat(recordSubscriptions(spy)).as("a camera without 3D models makes none").isZero();
    UUID first = start(rig, hawk, "\"depression\": 0, \"models\": true");
    assertThat(recordSubscriptions(spy)).isOne();
    var record = spy.active().stream().filter(s -> s.query.ids().isEmpty()).findFirst().orElseThrow();
    assertThat(record.query.workspaces()).containsExactly(SimulationCopy.WORKSPACE);
    rig.ctx.advance(Duration.ofMillis(100));
    assertThat(ids(lastObjects(rig))).as("the fighter has a model, the bomber none").containsExactly(fighter);
    assertThat(rig.ctx.effectiveStatus().detail()).as("the status counts the record once its snapshot is in").contains("3D models: 1 track in the record");
    Rig.answer(rig.post("/cameras/" + plain + "/stop", "{}"), 200);
    assertThat(recordSubscriptions(spy)).isOne();
    Rig.answer(rig.post("/cameras/" + first + "/stop", "{}"), 200);
    assertThat(recordSubscriptions(spy)).as("stopping the last ends it").isZero();
    assertThat(record.cancelled).isTrue();
    Rig.answer(rig.post("/cameras/" + first + "/start", "{}"), 200);
    assertThat(recordSubscriptions(spy)).as("the next such camera subscribes again").isOne();
  }

  @Test
  @DisplayName("Criterion 38: never the platform; in view at 19 km in, at 21 km out; behind the camera out; a deleted track goes")
  void criterion38Distance() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.symbol(p, HELICOPTER, null, null, "Hawk", rig.ctx.defaultLabel());
    UUID near = tank(rig, along(p, 0, 19_000));
    tank(rig, along(p, 0, 21_000));
    tank(rig, along(p, 180, 5_000));
    start(rig, hawk, "\"depression\": 0, \"models\": true");
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(ids(lastObjects(rig))).doesNotContain(hawk).containsExactly(near);
    rig.delete(near);
    rig.ctx.advance(Duration.ofMillis(80));
    assertThat(lastObjects(rig).values()).as("an empty list, not none").isEmpty();
  }

  @Test
  @DisplayName("Function 22: the near list is made again once a second, so a track that never updates comes in as the camera moves near, and one that moves near comes in too")
  void nearListAgain() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.track(p);
    UUID still = tank(rig, along(p, 0, 21_000));
    UUID moving = tank(rig, along(p, 3, 21_000));
    start(rig, hawk, "\"depression\": 0, \"models\": true");
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(lastObjects(rig).values()).as("both beyond 20 km").isEmpty();
    rig.move(hawk, at(along(p, 0, 2_000), 1000), null, null);
    rig.move(moving, along(p, 3, 19_500), null, null);
    rig.ctx.advance(Duration.ofMillis((long) (TrackChoice.NEAR_EVERY * 1000) + 100));
    assertThat(ids(lastObjects(rig))).as("the still one never updated").containsExactlyInAnyOrder(still, moving);
  }

  @Test
  @DisplayName("Criterion 38: an air track above the ground footprint is in; a ground track whose vertical reaches into the frame is in; a low air track there is not")
  void criterion38Heights() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 2000);
    UUID hawk = rig.track(p);
    // 30° down from 2 000 m: the frame's bottom edge meets the ground about 2 785 m ahead.
    UUID air = rig.symbol(at(along(p, 0, 1732), 1000), HELICOPTER, null, null, "Helicopter", rig.ctx.defaultLabel());
    UUID ground = tank(rig, along(p, 0, 2384)); // its 0 m point 40° down, below the frame
    rig.symbol(at(along(p, 0.2, 2384), 10), HELICOPTER, null, null, "Low", rig.ctx.defaultLabel());
    start(rig, hawk, "\"depression\": 30, \"models\": true");
    rig.ctx.advance(Duration.ofMillis(200));
    JsonArray objects = lastObjects(rig);
    assertThat(ids(objects)).as("nearest first").containsExactly(air, ground);
    assertThat(position((JsonObject) objects.get(0))).hasSize(3).last().isEqualTo(1000.0);
    assertThat(position((JsonObject) objects.get(1))).hasSize(2);
  }

  @Test
  @DisplayName("Criteria 38 and 40: of 40 tracks in view the 32 nearest go and 8 are counted; every pose passes fmv's schema and stays under 64 KiB")
  void criterion38Cap() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.track(p);
    var tanks = new ArrayList<UUID>();
    for (int i = 0; i < 40; i++) {
      tanks.add(tank(rig, along(p, 0, 1000 + 400 * i)));
    }
    UUID id = start(rig, hawk, "\"depression\": 0, \"models\": true");
    rig.ctx.advance(CameraWorker.REPORT);
    List<DeclaredItem> items = sent(rig);
    JsonArray objects = objects(items.getLast());
    assertThat(ids(objects)).containsExactlyElementsOf(tanks.subList(0, 32));
    for (DeclaredItem item : items) {
      JsonArray a = objects(item);
      assertThat(a).isNotNull();
      assertThat(a.size()).isEqualTo(32);
      assertThat(TestJson.write(item.payload()).getBytes(StandardCharsets.UTF_8).length).isLessThan(DeclaredItem.MAX_PAYLOAD_BYTES);
      // What the kit's check leaves out: the id's length and the position's pair (fmv's prefixItems).
      for (JsonValue v : a.values()) {
        assertThat(((JsonObject) v).getString("id")).hasSize(36);
        assertThat(position((JsonObject) v)).hasSize(2);
      }
    }
    JsonObject camera = rig.camera(id);
    assertThat(camera.get("notSent")).as("every pose passes fmv's schema").isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);
    assertThat(camera.getNumber("sent").longValueExact()).isEqualTo(items.size());
    assertThat(camera.getNumber("poseTracks").longValueExact()).isEqualTo(32);
    assertThat(camera.getObject("pose").has("objects")).as("the list's pose leaves the tracks out").isFalse();
    String status = rig.ctx.effectiveStatus().detail();
    Matcher poses = Pattern.compile("last minute: (\\d+) poses").matcher(status);
    Matcher over = Pattern.compile("(\\d+) over the cap").matcher(status);
    assertThat(poses.find() && over.find()).as(status).isTrue();
    assertThat(Long.parseLong(over.group(1))).isEqualTo(8 * Long.parseLong(poses.group(1)));
    assertThat(status).contains("3D models: 40 tracks in the record, 32.0 per pose");
  }

  @Test
  @DisplayName("Criterion 39: extrapolated 400 ms at 10 m/s east about 4 m, longitude first; a tank with an altitude on the ground; a helicopter at its height; the label")
  void criterion39() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.track(p);
    UUID helicopter = rig.symbol(at(along(p, 0, 866), 500), HELICOPTER, null, null, "Helicopter", rig.ctx.defaultLabel());
    start(rig, hawk, "\"depression\": 30, \"models\": true");
    rig.ctx.advance(Duration.ofSeconds(1));
    Position stored = at(along(p, 0, 1732), 300);
    Instant updated = rig.ctx.clock();
    UUID moving = rig.symbol(stored, TANK, 90.0, 10.0, "Tank", RESTRICTED);
    rig.ctx.advance(Duration.ofMillis(400));
    DeclaredItem last = sent(rig).getLast();
    JsonObject tank = null;
    JsonObject heli = null;
    for (JsonValue v : objects(last).values()) {
      JsonObject o = (JsonObject) v;
      if (o.getString("id").equals(moving.toString())) {
        tank = o;
      } else if (o.getString("id").equals(helicopter.toString())) {
        heli = o;
      }
    }
    assertThat(tank).isNotNull();
    assertThat(heli).isNotNull();
    double seconds = Duration.between(updated, Instant.parse(last.payload().getString("time"))).toNanos() / 1e9;
    assertThat(seconds).isBetween(0.36, 0.4);
    List<Double> at = position(tank);
    assertThat(at).as("a tank goes on the ground, whatever its altitude").hasSize(2);
    assertThat(at.get(0)).as("longitude first").isCloseTo(17.3, within(0.01));
    assertThat(at.get(1)).isCloseTo(62.42, within(0.01));
    var leg = Geodesy.inverse(Position.of(stored.longitude(), stored.latitude()), Position.of(at.get(0), at.get(1)));
    assertThat(leg.distanceMetres()).isCloseTo(10 * seconds, within(0.01)).isBetween(3.5, 4.01);
    assertThat(leg.initialAzimuth()).isCloseTo(90, within(0.01));
    assertThat(((JsonNumber) tank.get("heading")).doubleValue()).isEqualTo(90);
    assertThat(tank.getObject("label")).isEqualTo(TestJson.parse("{\"policy\": \"NATO\", \"classification\": \"RESTRICTED\"}"));
    assertThat(tank.getObject("symbol")).isEqualTo(TestJson.parse("{\"standard\": \"APP-6D\", \"sidc\": \"" + TANK + "\"}"));
    assertThat(position(heli)).containsExactly(along(p, 0, 866).longitude(), along(p, 0, 866).latitude(), 500.0);
    assertThat(((JsonNumber) heli.get("heading")).doubleValue()).as("0 without a direction").isZero();
    assertThat(last.label()).as("the item's label stays the platform's").isEqualTo(rig.object(hawk).content().label());
  }

  @Test
  @DisplayName("Criterion 42: off for a new camera, for one stored before it and for one from a file without it; its poses carry no objects and it makes no subscription")
  void criterion42() {
    StoreSpy spy = new StoreSpy();
    Rig rig = rig(spy);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.track(p);
    tank(rig, along(p, 0, 3000));
    UUID id = start(rig, hawk, "\"depression\": 0");
    assertThat(rig.camera(id).getObject("settings").get("models")).isEqualTo(JsonBoolean.FALSE);
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(sent(rig)).isNotEmpty().allSatisfy(item -> assertThat(item.payload().has("objects")).as("no member at all").isFalse());
    assertThat(recordSubscriptions(spy)).isZero();

    // Stored before the checkbox: its settings have no models.
    var stored = new java.util.HashMap<String, JsonObject>(rig.ctx.documents().stored());
    String key = CameraWorker.key(id);
    JsonObject doc = stored.get(key);
    stored.put(key, doc.with("settings", doc.getObject("settings").without("models")));
    Rig again = new Rig(Map.copyOf(stored)).started();
    assertThat(again.camera(id).getObject("settings").get("models")).isEqualTo(JsonBoolean.FALSE);

    // Imported from an older file: its cameras' settings have no models.
    Rig source = rig(null);
    source.camera(source.track(p), "\"models\": true");
    FakeHttpExchange export = source.ctx.call("/cameras/export");
    source.ctx.runUntilIdle();
    JsonObject file = Rig.answer(export, 200);
    JsonObject entry = (JsonObject) ((JsonArray) file.get("cameras")).get(0);
    assertThat(entry.getObject("settings").get("models")).as("the export writes it").isEqualTo(JsonBoolean.TRUE);
    JsonObject older = file.with("cameras", JsonArray.of(entry.with("settings", entry.getObject("settings").without("models"))));
    Rig target = rig(null);
    target.track(p);
    Rig.answer(target.post("/cameras/import", TestJson.write(older)), 200);
    JsonObject imported = (JsonObject) ((JsonArray) target.get().get("cameras")).get(0);
    assertThat(imported.getObject("settings").get("models")).isEqualTo(JsonBoolean.FALSE);
  }

  @Test
  @DisplayName("Criterion 43: switched on while running the next pose carries objects, an empty list without tracks; off again none; refused when not a boolean or without edit; export and import keep it")
  void criterion43() {
    StoreSpy spy = new StoreSpy();
    Rig rig = rig(spy);
    UUID hawk = rig.track(Position.of(17.3, 62.4, 1000));
    UUID id = start(rig, hawk, "\"depression\": 0");
    rig.ctx.advance(Duration.ofMillis(80));
    Rig.answer(rig.post("/cameras/" + id, "{\"models\": true}"), 200);
    assertThat(recordSubscriptions(spy)).isOne();
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(lastObjects(rig).values()).as("an empty list when no track is kept").isEmpty();
    assertThat(rig.camera(id).getString("state")).as("without a restart").isEqualTo("running");
    Rig.answer(rig.post("/cameras/" + id, "{\"models\": false}"), 200);
    assertThat(recordSubscriptions(spy)).isZero();
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(sent(rig).getLast().payload().has("objects")).isFalse();

    JsonObject refused = Rig.answer(rig.post("/cameras/" + id, "{\"models\": \"yes\"}"), 400);
    assertThat(refused.getString("field")).isEqualTo("models");
    FakeHttpExchange viewer = rig.post("/cameras/" + id, "{\"models\": true}", Rig.user(CameraWorker.WORKSPACE_VIEW, CameraWorker.VIEW, CameraWorker.RUN));
    assertThat(viewer.reply().status()).isEqualTo(403);
    assertThat(rig.camera(id).getObject("settings").get("models")).isEqualTo(JsonBoolean.FALSE);

    Rig.answer(rig.post("/cameras/" + id, "{\"models\": true}"), 200);
    FakeHttpExchange export = rig.ctx.call("/cameras/export");
    rig.ctx.runUntilIdle();
    JsonObject file = Rig.answer(export, 200);
    Rig target = rig(null);
    target.track(Position.of(17.3, 62.4, 1000));
    Rig.answer(target.post("/cameras/import", TestJson.write(file)), 200);
    JsonObject imported = (JsonObject) ((JsonArray) target.get().get("cameras")).get(0);
    assertThat(imported.getObject("settings").get("models")).isEqualTo(JsonBoolean.TRUE);
  }

  private static JsonValue softness(Rig rig, UUID camera) {
    return rig.camera(camera).getObject("settings").get("modelSoftness");
  }

  @Test
  @DisplayName("Criterion 45 (AKT A): the model softness is Light for a new camera, saves 0 to 3 and reloads, refuses anything else and goes in the pose with the objects")
  void modelSoftness() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID hawk = rig.track(p);
    UUID id = start(rig, hawk, "\"depression\": 0, \"models\": true");
    assertThat(softness(rig, id)).as("Light by default").isEqualTo(JsonNumber.of(1));
    rig.ctx.advance(Duration.ofMillis(80));
    assertThat(sent(rig).getLast().payload().get("modelSoftness")).isEqualTo(JsonNumber.of(1));

    for (int value = 0; value <= 3; value++) {
      Rig.answer(rig.post("/cameras/" + id, "{\"modelSoftness\": " + value + "}"), 200);
      assertThat(softness(rig, id)).isEqualTo(JsonNumber.of(value));
      rig.ctx.advance(Duration.ofMillis(40));
      assertThat(sent(rig).getLast().payload().get("modelSoftness")).as("the next pose, without a restart").isEqualTo(JsonNumber.of(value));
    }
    Rig.answer(rig.post("/cameras/" + id, "{\"modelSoftness\": 2}"), 200);
    for (String wrong : List.of("4", "-1", "1.5", "\"Light\"", "true", "null")) {
      JsonObject refused = Rig.answer(rig.post("/cameras/" + id, "{\"modelSoftness\": " + wrong + "}"), 400);
      assertThat(refused.getString("field")).as(wrong).isEqualTo("modelSoftness");
    }
    FakeHttpExchange viewer = rig.post("/cameras/" + id, "{\"modelSoftness\": 3}", Rig.user(CameraWorker.WORKSPACE_VIEW, CameraWorker.VIEW, CameraWorker.RUN));
    assertThat(viewer.reply().status()).isEqualTo(403);
    assertThat(softness(rig, id)).isEqualTo(JsonNumber.of(2));

    Rig again = new Rig(Map.copyOf(rig.ctx.documents().stored())).started();
    assertThat(softness(again, id)).as("reloaded").isEqualTo(JsonNumber.of(2));

    // Kept while the models are off, and then not in the pose: it has nothing to soften.
    Rig.answer(rig.post("/cameras/" + id, "{\"models\": false}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(sent(rig).getLast().payload().has("modelSoftness")).isFalse();
    assertThat(softness(rig, id)).isEqualTo(JsonNumber.of(2));
    Rig.answer(rig.post("/cameras/" + id, "{\"models\": true}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(sent(rig).getLast().payload().get("modelSoftness")).isEqualTo(JsonNumber.of(2));
  }

  @Test
  @DisplayName("Criterion 45 (AKT A): a camera stored or exported before the model softness reads as Light; the export writes it and the import keeps it")
  void modelSoftnessOlder() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 1000);
    UUID id = rig.camera(rig.track(p), "\"models\": true, \"modelSoftness\": 3");
    var stored = new java.util.HashMap<String, JsonObject>(rig.ctx.documents().stored());
    String key = CameraWorker.key(id);
    JsonObject doc = stored.get(key);
    stored.put(key, doc.with("settings", doc.getObject("settings").without("modelSoftness")));
    Rig again = new Rig(Map.copyOf(stored)).started();
    assertThat(softness(again, id)).as("stored before it").isEqualTo(JsonNumber.of(1));

    FakeHttpExchange export = rig.ctx.call("/cameras/export");
    rig.ctx.runUntilIdle();
    JsonObject file = Rig.answer(export, 200);
    JsonObject entry = (JsonObject) ((JsonArray) file.get("cameras")).get(0);
    assertThat(entry.getObject("settings").get("modelSoftness")).as("the export writes it").isEqualTo(JsonNumber.of(3));
    Rig kept = rig(null);
    kept.track(p);
    Rig.answer(kept.post("/cameras/import", TestJson.write(file)), 200);
    assertThat(((JsonObject) ((JsonArray) kept.get().get("cameras")).get(0)).getObject("settings").get("modelSoftness")).isEqualTo(JsonNumber.of(3));

    JsonObject older = file.with("cameras", JsonArray.of(entry.with("settings", entry.getObject("settings").without("modelSoftness"))));
    Rig target = rig(null);
    target.track(p);
    Rig.answer(target.post("/cameras/import", TestJson.write(older)), 200);
    assertThat(((JsonObject) ((JsonArray) target.get().get("cameras")).get(0)).getObject("settings").get("modelSoftness"))
        .as("exported before it").isEqualTo(JsonNumber.of(1));
  }

  @Test
  @DisplayName("BEJ A: a climbing helicopter's model goes on at its climb, as the aim at it does, and never above what a pose may carry")
  void aClimbingModel() {
    Rig rig = rig(null);
    Position p = Position.of(17.3, 62.4, 19_000);
    UUID hawk = rig.track(p);
    UUID helicopter = rig.symbol(at(along(p, 0, 2000), 19_990), HELICOPTER, 90.0, 20.0, "Helicopter", rig.ctx.defaultLabel());
    start(rig, hawk, "\"mode\": \"trackObject\", \"target\": \"" + helicopter + "\", \"models\": true");
    rig.ctx.advance(Duration.ofSeconds(1));
    rig.move(helicopter, at(along(along(p, 0, 2000), 90, 20), 19_995), 90.0, 20.0);
    rig.ctx.advance(Duration.ofMillis(520));
    assertThat(position((JsonObject) lastObjects(rig).get(0)).get(2)).isCloseTo(19_997.6, within(0.3));
    rig.ctx.advance(Duration.ofMillis(900));
    assertThat(position((JsonObject) lastObjects(rig).get(0)).get(2)).isEqualTo(20_000);
  }
}
