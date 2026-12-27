package dev.emcc.plugins.uavsimulation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.PluginState;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.testkit.FakePluginContext;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Running cameras: the frames, the poses between updates, the target and the status (brief functions 5 to 10). */
class RunningTest {

  private static final Position AT = Position.of(17.3, 62.4, 500);

  private static JsonObject pose(Rig rig, UUID camera) {
    return rig.camera(camera).getObject("pose");
  }

  private static Position position(JsonObject pose) {
    JsonArray p = (JsonArray) pose.getObject("platform").get("position");
    return Position.of(num(p, 0), num(p, 1), num(p, 2));
  }

  private static double num(JsonArray a, int i) {
    return ((dev.emcc.sdk.json.JsonNumber) a.get(i)).doubleValue();
  }

  private static long poses(Rig rig, UUID camera) {
    return rig.camera(camera).getNumber("poses").longValueExact();
  }

  private static Instant time(JsonObject pose) {
    return Instant.parse(pose.getString("time"));
  }

  @Test
  @DisplayName("Criterion 12: at 25 frames a second one pose every 40 ms, each at its tick's time; at 30 every 33 ms")
  void frames() {
    Rig rig = new Rig().started();
    UUID id = rig.camera(rig.track(AT), "");
    assertThat(rig.camera(id).get("pose")).as("a stopped camera has no pose").isEqualTo(dev.emcc.sdk.json.JsonNull.INSTANCE);
    rig.ctx.advance(Duration.ofSeconds(1));
    assertThat(poses(rig, id)).as("a stopped camera computes nothing").isZero();
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    Instant started = rig.ctx.clock();
    for (int i = 1; i <= 5; i++) {
      rig.ctx.advance(Duration.ofMillis(40));
      assertThat(poses(rig, id)).isEqualTo(i);
      assertThat(time(pose(rig, id))).isEqualTo(started.plusMillis(40L * i));
    }
    Rig.answer(rig.post("/cameras/" + id, "{\"frameRate\": 30}"), 200);
    Instant changed = rig.ctx.clock();
    rig.ctx.advance(Duration.ofMillis(33));
    assertThat(poses(rig, id)).as("a new frame rate restarts the timer").isEqualTo(6);
    assertThat(time(pose(rig, id))).isEqualTo(changed.plusMillis(33));
    rig.ctx.advance(Duration.ofMillis(330));
    assertThat(poses(rig, id)).isEqualTo(16);
    Rig.answer(rig.post("/cameras/" + id + "/stop", "{}"), 200);
    rig.ctx.advance(Duration.ofSeconds(1));
    assertThat(poses(rig, id)).as("stopped").isEqualTo(16);
    assertThat(rig.ctx.activeTimers()).as("only the status timer is left").isEqualTo(1);
  }

  @Test
  @DisplayName("Criterion 6: the pose's height is the platform's altitude, else the Height setting")
  void height() {
    Rig rig = new Rig().started();
    UUID high = rig.camera(rig.track(AT), "");
    UUID flat = rig.camera(rig.track(rig.layer, Position.of(17.3, 62.4), null, null, "Flat"), "\"height\": 1500");
    rig.post("/cameras/" + high + "/start", "{}");
    rig.post("/cameras/" + flat + "/start", "{}");
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(position(pose(rig, high))).isEqualTo(Position.of(17.3, 62.4, 500));
    assertThat(position(pose(rig, flat))).isEqualTo(Position.of(17.3, 62.4, 1500));
  }

  @Test
  @DisplayName("Criterion 11: 50 m/s east: 25 m after 0.5 s, held at 75 m after 1.5 s (counted), and a new update moves the pose at once")
  void betweenUpdates() {
    Rig rig = new Rig().started();
    UUID track = rig.track(rig.layer, AT, 90.0, 50.0, "Hawk 1");
    UUID id = rig.camera(track, "");
    rig.post("/cameras/" + id + "/start", "{}");
    Instant update = rig.ctx.clock();
    rig.ctx.advance(Duration.ofMillis(520)); // 13 frames: 520 ms after the update
    assertThat(Geodesy.inverse(AT, position(pose(rig, id))).distanceMetres()).isCloseTo(26, within(0.1));
    rig.ctx.advance(Duration.ofMillis(2000));
    assertThat(Geodesy.inverse(AT, position(pose(rig, id))).distanceMetres()).isCloseTo(75, within(0.1));
    assertThat(time(pose(rig, id))).isEqualTo(update.plusMillis(2520));
    Position next = Position.of(17.302, 62.4, 500);
    rig.move(track, next, 90.0, 50.0);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(Geodesy.inverse(next, position(pose(rig, id))).distanceMetres()).as("from the new update").isCloseTo(2, within(0.1));
    rig.ctx.advance(Duration.ofMinutes(1));
    assertThat(rig.ctx.effectiveStatus().detail()).containsPattern("last minute: \\d+ poses, 0 sent, [1-9]\\d* held");
  }

  @Test
  @DisplayName("Criterion 16: a stopped route (no more updates) keeps the camera running, still after 1.5 s, the held count growing")
  void stillAfterUpdatesStop() {
    Rig rig = new Rig().started();
    UUID track = rig.track(rig.layer, AT, 0.0, 20.0, "Hawk 1");
    UUID id = rig.camera(track, "");
    rig.post("/cameras/" + id + "/start", "{}");
    rig.ctx.advance(Duration.ofSeconds(2));
    Position held = position(pose(rig, id));
    rig.ctx.advance(Duration.ofSeconds(5));
    assertThat(position(pose(rig, id))).isEqualTo(held);
    assertThat(rig.camera(id).getString("state")).isEqualTo("running");
  }

  @Test
  @DisplayName("Criterion 9: a target moving east at 20 m/s under a still platform; deleted: the last angles, Target gone, the poses go on")
  void trackAnObject() {
    Rig rig = new Rig().started();
    UUID platform = rig.track(rig.layer, Position.of(17.3, 62.4, 1000), null, null, "Hawk 1");
    Position start = Geodesy.direct(Position.of(17.3, 62.4), 270, 100);
    UUID target = rig.track(rig.layer, start, 90.0, 20.0, "Truck");
    UUID id = rig.camera(platform, "\"mode\": \"trackObject\", \"target\": \"" + target + "\"");
    rig.post("/cameras/" + id + "/start", "{}");
    rig.ctx.advance(Duration.ofSeconds(1));
    JsonObject p = pose(rig, id).getObject("pointing");
    // 1 s after its update the target is 80 m west, 1 000 m below: atan(1000 / 80).
    assertThat(p.getNumber("azimuth").doubleValue()).isCloseTo(270, within(0.05));
    assertThat(p.getNumber("depression").doubleValue()).isCloseTo(Math.toDegrees(Math.atan(12.5)), within(0.05));
    rig.delete(target);
    long before = poses(rig, id);
    rig.ctx.advance(Duration.ofMillis(400));
    JsonObject after = pose(rig, id).getObject("pointing");
    assertThat(after).isEqualTo(p);
    assertThat(rig.camera(id).getString("state")).isEqualTo("targetGone");
    assertThat(poses(rig, id)).isEqualTo(before + 10);
    assertThat(rig.ctx.effectiveStatus().detail()).contains("1 target gone");
  }

  @Test
  @DisplayName("Criterion 29 (V1, ACW A finding 1): with the target deleted, a Mission change saves, Target gone and the angles hold; "
      + "another gone target is refused at the field; another mode saves; a new target saves and is tracked")
  void saveWithTheTargetGone() {
    Rig rig = new Rig().started();
    UUID platform = rig.track(rig.layer, Position.of(17.3, 62.4, 1000), null, null, "Hawk 1");
    UUID target = rig.track(rig.layer, Geodesy.direct(Position.of(17.3, 62.4), 270, 100), null, null, "Truck");
    UUID id = rig.camera(platform, "\"mode\": \"trackObject\", \"target\": \"" + target + "\"");
    rig.post("/cameras/" + id + "/start", "{}");
    rig.ctx.advance(Duration.ofMillis(200));
    rig.delete(target);
    rig.ctx.advance(Duration.ofMillis(200));
    JsonObject held = pose(rig, id).getObject("pointing");
    // The form sends every shown value, the kept target with them.
    Rig.answer(rig.post("/cameras/" + id, "{\"mode\": \"trackObject\", \"target\": \"" + target + "\", \"mission\": \"RECCE\"}"), 200);
    rig.ctx.advance(Duration.ofMillis(400));
    JsonObject c = rig.camera(id);
    assertThat(c.getString("state")).isEqualTo("targetGone");
    assertThat(c.getObject("settings").getString("mission")).isEqualTo("RECCE");
    assertThat(pose(rig, id).getObject("pointing")).as("the angles hold").isEqualTo(held);

    UUID other = rig.track(rig.layer, Position.of(17.31, 62.41), null, null, "Car");
    rig.delete(other);
    CamerasTest.assertField(rig.post("/cameras/" + id, "{\"target\": \"" + other + "\"}"), 400, "target");

    Rig.answer(rig.post("/cameras/" + id, "{\"mode\": \"fixed\", \"azimuth\": 10}"), 200);
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(rig.camera(id).getString("state")).isEqualTo("running");
    assertThat(pose(rig, id).getObject("pointing").getNumber("azimuth").doubleValue()).isCloseTo(10, within(0.001));

    UUID east = rig.track(rig.layer, Geodesy.direct(Position.of(17.3, 62.4), 90, 100), null, null, "Truck 2");
    Rig.answer(rig.post("/cameras/" + id, "{\"mode\": \"trackObject\", \"target\": \"" + east + "\"}"), 200);
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(rig.camera(id).getString("state")).isEqualTo("running");
    assertThat(pose(rig, id).getObject("pointing").getNumber("azimuth").doubleValue()).isCloseTo(90, within(0.05));
  }

  @Test
  @DisplayName("Criterion 31 (V4): GET /footprints gives each running camera's corners and centre from its latest pose, "
      + "[longitude, latitude] and cut; none for a stopped one; without view, or without Simulation's, 403")
  void footprints() {
    Rig rig = new Rig().started();
    UUID platform = rig.track(rig.layer, Position.of(17.30, 62.40, 1000), null, null, "Hawk 1");
    UUID id = rig.camera(platform, "\"mode\": \"fixed\", \"azimuth\": 0, \"depression\": 90, \"horizontalFov\": 30");
    UUID still = rig.camera(rig.track(Position.of(17.4, 62.5)), "");
    assertThat(footprints(rig).values()).as("none before a camera runs").isEmpty();
    rig.post("/cameras/" + id + "/start", "{}");
    rig.ctx.advance(Duration.ofMillis(100));
    JsonArray list = footprints(rig);
    assertThat(list.values()).hasSize(1);
    JsonObject f = (JsonObject) list.values().get(0);
    assertThat(f.getString("camera")).isEqualTo(id.toString());
    assertThat(f.get("position")).isEqualTo(dev.emcc.sdk.testkit.TestJson.parse("[17.3, 62.4]"));
    JsonArray corners = (JsonArray) f.get("corners");
    assertThat(corners.values()).hasSize(4);
    // Top left, straight down from 1 000 m with 30° across: about 268 m west and 151 m north (1280 × 720 gives 17.1° up and down).
    JsonArray topLeft = (JsonArray) corners.values().get(0);
    Position corner = Position.of(num(topLeft, 0), num(topLeft, 1));
    var leg = Geodesy.inverse(Position.of(17.30, 62.40), corner);
    double az = Math.toRadians(leg.initialAzimuth());
    assertThat(leg.distanceMetres() * Math.sin(az)).isCloseTo(-267.9, within(1.0));
    assertThat(leg.distanceMetres() * Math.cos(az)).isCloseTo(1000 * 0.5625 * Math.tan(Math.toRadians(15)), within(1.0));
    assertThat(f.get("cut")).isEqualTo(dev.emcc.sdk.testkit.TestJson.parse("[false, false, false, false]"));
    assertThat(num((JsonArray) f.get("centre"), 0)).isCloseTo(17.30, within(1e-6));
    assertThat(num((JsonArray) f.get("centre"), 1)).isCloseTo(62.40, within(1e-6));
    assertThat(f.getBoolean("centreCut")).isFalse();

    // Fixed angles at the horizon: the far corners and the centre are cut.
    rig.post("/cameras/" + id, "{\"depression\": 0}");
    rig.ctx.advance(Duration.ofMillis(100));
    f = (JsonObject) footprints(rig).values().get(0);
    assertThat(f.get("cut")).isEqualTo(dev.emcc.sdk.testkit.TestJson.parse("[true, true, false, false]"));
    assertThat(f.getBoolean("centreCut")).isTrue();

    rig.post("/cameras/" + id + "/stop", "{}");
    assertThat(footprints(rig).values()).as("none after it stops").isEmpty();
    assertThat(still).isNotNull();
    for (dev.emcc.sdk.User user : new dev.emcc.sdk.User[] {Rig.user("plugin.simulator.view"), Rig.user(CameraWorker.VIEW)}) {
      var call = rig.ctx.call("/footprints", user);
      rig.ctx.runUntilIdle();
      assertThat(call.reply().status()).isEqualTo(403);
    }
  }

  private static JsonArray footprints(Rig rig) {
    var call = rig.ctx.call("/footprints");
    rig.ctx.runUntilIdle();
    return (JsonArray) Rig.answer(call, 200).get("footprints");
  }

  @Test
  @DisplayName("Criterion 10: a sweep's azimuth follows the triangle wave from the camera's start")
  void sweep() {
    Rig rig = new Rig().started();
    UUID id = rig.camera(rig.track(AT), "\"mode\": \"sweep\"");
    rig.post("/cameras/" + id + "/start", "{}");
    rig.ctx.advance(Duration.ofMillis(4520)); // 4.52 s: 315 + 45.2 = 0.2°
    assertThat(pose(rig, id).getObject("pointing").getNumber("azimuth").doubleValue()).isCloseTo(0.2, within(0.01));
  }

  @Test
  @DisplayName("Criterion 13: each pose carries its platform's label; a changed label goes out from the next pose")
  void label() {
    Rig rig = new Rig().started();
    UUID track = rig.track(AT);
    UUID id = rig.camera(track, "");
    rig.post("/cameras/" + id + "/start", "{}");
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(rig.camera(id).getString("poseClassification")).isEqualTo(rig.ctx.defaultLabel().classification());
    Position before = position(pose(rig, id));
    SecurityLabel secret = SecurityLabel.of("NATO", "SECRET");
    rig.relabel(track, secret);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(rig.camera(id).getString("poseClassification")).isEqualTo("SECRET");
    assertThat(position(pose(rig, id))).isEqualTo(before);
  }

  @Test
  @DisplayName("Criterion 17: the status lists the cameras, the running ones and the poses per minute")
  void status() {
    Rig rig = new Rig().started();
    FakePluginContext ctx = rig.ctx;
    assertThat(ctx.effectiveStatus().state()).isEqualTo(PluginState.OK);
    UUID a = rig.camera(rig.track(AT), "");
    rig.camera(rig.track(Position.of(17.4, 62.5)), "");
    rig.post("/cameras/" + a + "/start", "{}");
    ctx.advance(Duration.ofMinutes(2));
    assertThat(ctx.effectiveStatus().detail()).startsWith("2 cameras, 1 running").contains("last minute: 1500 poses");
  }

  // ---------------------------------------------------------------- the easing (owner BEJ A)

  /** The latest pose's azimuth, −180 to 180: every platform here has no direction. */
  private static double azimuth(Rig rig, UUID camera) {
    double a = pose(rig, camera).getObject("pointing").getNumber("azimuth").doubleValue();
    return a > 180 ? a - 360 : a;
  }

  private static Position north(double metresEast) {
    Position p = Geodesy.direct(Geodesy.direct(Position.of(17.3, 62.4), 0, 1000), 90, metresEast);
    return Position.of(p.longitude(), p.latitude(), 0.0);
  }

  private static UUID tracking(Rig rig, UUID target) {
    UUID platform = rig.track(rig.layer, Position.of(17.3, 62.4, 1000), null, null, "Hawk 1");
    UUID id = rig.camera(platform, "\"mode\": \"trackObject\", \"target\": \"" + target + "\", \"horizontalFov\": 20");
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(azimuth(rig, id)).as("at the target from the first frame").isCloseTo(0, within(0.01));
    return id;
  }

  @Test
  @DisplayName("BEJ A: a target's small move is eased over a second in the poses; a new frame rate meanwhile goes on from there; a far move is taken at once")
  void aTargetsMoveIsEased() {
    Rig rig = new Rig().started();
    UUID target = rig.track(rig.layer, north(0), null, null, "Truck");
    UUID id = tracking(rig, target);
    rig.move(target, north(15), null, null); // 0.86° in azimuth
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(azimuth(rig, id)).isBetween(0.0, 0.06);
    rig.ctx.advance(Duration.ofMillis(480));
    double half = azimuth(rig, id);
    assertThat(half).isBetween(0.36, 0.54);
    Rig.answer(rig.post("/cameras/" + id, "{\"frameRate\": 30}"), 200);
    rig.ctx.advance(Duration.ofMillis(33));
    assertThat(azimuth(rig, id)).as("no jump at a new frame rate").isBetween(half, half + 0.09);
    rig.ctx.advance(Duration.ofMillis(600));
    assertThat(azimuth(rig, id)).isCloseTo(0.86, within(0.01));

    rig.move(target, north(400), null, null); // 21.8°
    rig.ctx.advance(Duration.ofMillis(33));
    assertThat(azimuth(rig, id)).as("a far move at once").isCloseTo(21.8, within(0.05));
  }

  @Test
  @DisplayName("BEJ A: a new target, another mode, another platform and a new start are taken at once, also while a move is eased")
  void aNewAimIsTakenAtOnce() {
    Rig rig = new Rig().started();
    UUID target = rig.track(rig.layer, north(0), null, null, "Truck");
    UUID other = rig.track(rig.layer, north(10), null, null, "Tank");
    UUID id = tracking(rig, target);

    rig.move(target, north(15), null, null);
    rig.ctx.advance(Duration.ofMillis(80));
    Rig.answer(rig.post("/cameras/" + id, "{\"target\": \"" + other + "\"}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(azimuth(rig, id)).as("a new target").isCloseTo(0.57, within(0.01));

    rig.move(other, north(0), null, null);
    rig.ctx.advance(Duration.ofMillis(80));
    Rig.answer(rig.post("/cameras/" + id, "{\"mode\": \"fixed\", \"azimuth\": 3}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(azimuth(rig, id)).as("another mode").isEqualTo(3);
    Rig.answer(rig.post("/cameras/" + id, "{\"mode\": \"trackObject\", \"target\": \"" + other + "\"}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(azimuth(rig, id)).as("and back").isCloseTo(0, within(0.01));

    rig.move(other, north(15), null, null);
    rig.ctx.advance(Duration.ofMillis(80));
    UUID second = rig.track(rig.layer, Position.of(17.3, 62.4, 900), null, null, "Hawk 2");
    Rig.answer(rig.post("/cameras/" + id, "{\"platform\": \"" + second + "\"}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(azimuth(rig, id)).as("another platform").isCloseTo(0.86, within(0.01));

    rig.move(other, north(0), null, null);
    rig.ctx.advance(Duration.ofMillis(80));
    Rig.answer(rig.post("/cameras/" + id + "/stop", "{}"), 200);
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(azimuth(rig, id)).as("a new start").isCloseTo(0, within(0.01));
  }

  @Test
  @DisplayName("BEJ A: the platform's height goes on at its climb, and another camera's new subscription makes neither its place nor its height hop")
  void aClimbingPlatformThroughANewSubscription() {
    Rig rig = new Rig().started();
    Position start = Position.of(17.3, 62.4, 500);
    UUID track = rig.track(rig.layer, start, 90.0, 50.0, "Hawk 1");
    UUID id = rig.camera(track, "");
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofSeconds(1));
    Position moved = Geodesy.direct(start, 90, 50);
    rig.move(track, Position.of(moved.longitude(), moved.latitude(), 510.0), 90.0, 50.0);
    rig.ctx.advance(Duration.ofMillis(520));
    assertThat(position(pose(rig, id)).altitude()).isCloseTo(515.2, within(0.01));
    rig.camera(rig.track(rig.layer, Position.of(17.4, 62.5, 300), null, null, "Hawk 2"), "");
    rig.ctx.advance(Duration.ofMillis(40));
    assertThat(position(pose(rig, id)).altitude()).as("after the new snapshot").isCloseTo(515.6, within(0.01));
    assertThat(Geodesy.inverse(start, position(pose(rig, id))).distanceMetres()).isCloseTo(78, within(0.1));
  }

  @Test
  @DisplayName("Criterion 57: a platform without a speed that climbs goes on up through another camera's new subscription and is back at its altitude 1.5 s after its last move")
  void aMultirotorTakesOff() {
    Rig rig = new Rig().started();
    UUID track = rig.track(rig.layer, Position.of(17.3, 62.4, 500), null, null, "Quad 1");
    UUID id = rig.camera(track, "");
    Rig.answer(rig.post("/cameras/" + id + "/start", "{}"), 200);
    rig.ctx.advance(Duration.ofSeconds(1));
    rig.move(track, Position.of(17.3, 62.4, 502), null, null);
    rig.ctx.advance(Duration.ofMillis(600));
    rig.camera(rig.track(rig.layer, Position.of(17.4, 62.5, 300), null, null, "Hawk 2"), "");
    rig.ctx.advance(Duration.ofMillis(200));
    assertThat(position(pose(rig, id)).altitude()).as("a new snapshot changes nothing").isCloseTo(503.6, within(0.01));
    rig.move(track, Position.of(17.3, 62.4, 502), null, null);
    rig.ctx.advance(Duration.ofMillis(600));
    assertThat(position(pose(rig, id)).altitude()).as("the same values are no move").isCloseTo(504.8, within(0.01));
    rig.ctx.advance(Duration.ofMillis(120));
    assertThat(position(pose(rig, id))).isEqualTo(Position.of(17.3, 62.4, 502));
  }
}
