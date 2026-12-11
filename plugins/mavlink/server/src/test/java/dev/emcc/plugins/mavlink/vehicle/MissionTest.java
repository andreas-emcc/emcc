package dev.emcc.plugins.mavlink.vehicle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Missions (the brief, function 15; acceptance criterion 30): the upload with its item requests and
 * timeouts, the download, the refusals, and the run in the flight model at 10 Hz.
 */
class MissionTest {

  static final int GCS = 255;
  static final int GCS_COMPONENT = 190;
  /** A terrain frame: refused (M7). */
  static final int FRAME_GLOBAL_TERRAIN_ALT_INT = 11;

  private Instant now = Instant.parse("2026-12-08T12:00:00Z");

  /** The controller's message to vehicle 1; the vehicle's answers. */
  private List<MavMessage> send(Vehicle v, MavMessage m) {
    long micros = now.getEpochSecond() * 1_000_000L + now.getNano() / 1_000;
    return Commands.answer(v, GCS, GCS_COMPONENT, m, 0, micros, 0).messages();
  }

  static MavMessage count(int n, int type) {
    return MavMessage.of(Messages.MISSION_COUNT).set("target_system", 1).set("target_component", 1).set("count", n).set("mission_type", type).build();
  }

  static MavMessage item(int seq, int frame, int command, double p1, double p2, double lat, double lon, double z) {
    return MavMessage.of(Messages.MISSION_ITEM_INT).set("target_system", 1).set("target_component", 1).set("seq", seq).set("frame", frame)
        .set("command", command).set("autocontinue", 1).set("param1", p1).set("param2", p2).set("param4", Double.NaN)
        .set("x", Math.round(lat * 1e7)).set("y", Math.round(lon * 1e7)).set("z", z).build();
  }

  /** Criterion 30's mission: take-off to 30 m, three waypoints north-east of home (latitude ≠ longitude), return. */
  static List<MavMessage> fiveItems() {
    int rel = Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;
    return List.of(
        item(0, rel, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 30),
        item(1, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4020, 17.3000, 30),
        item(2, rel, Mav.CMD_NAV_WAYPOINT, 2, 0, 62.4020, 17.3040, 40),
        item(3, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4000, 17.3040, 40),
        item(4, Mav.FRAME_MISSION, Mav.CMD_NAV_RETURN_TO_LAUNCH, 0, 0, 0, 0, 0));
  }

  /** Uploads the items as asked; the sequence numbers asked for and the final MISSION_ACK's result. */
  private List<Integer> upload(Vehicle v, List<MavMessage> items, List<Integer> results) {
    List<Integer> asked = new ArrayList<>();
    List<MavMessage> out = send(v, count(items.size(), 0));
    while (!out.isEmpty() && out.getFirst().id() == Messages.MISSION_REQUEST_INT.id()) {
      int seq = (int) out.getFirst().integer("seq");
      asked.add(seq);
      out = send(v, items.get(seq));
    }
    assertThat(out).hasSize(1);
    assertThat(out.getFirst().id()).isEqualTo(Messages.MISSION_ACK.id());
    assertThat(out.getFirst().integer("target_system")).isEqualTo(GCS);
    results.add((int) out.getFirst().integer("type"));
    return asked;
  }

  private static Vehicle quad() {
    return FlightTest.vehicle(VehicleConfig.Kind.MULTIROTOR);
  }

  /** Steps the mission and the flight at 10 Hz; the items reached, in order. */
  private static List<Integer> run(Vehicle v, double seconds, java.util.function.BooleanSupplier until) {
    List<Integer> reached = new ArrayList<>();
    for (int i = 0; i < Math.round(seconds * 10) && !until.getAsBoolean(); i++) {
      reached.addAll(Missions.run(v, 0.1, 0));
      Flight.step(v, 0.1);
    }
    assertThat(until.getAsBoolean()).as("within " + seconds + " s: " + v.mode + ", item " + v.current).isTrue();
    return reached;
  }

  @Test
  void criterion30_aFiveItemMissionUploadsWithEachItemAskedOnceDownloadsEqualAndRunsHome() {
    Vehicle v = quad();
    List<Integer> results = new ArrayList<>();
    assertThat(upload(v, fiveItems(), results)).containsExactly(0, 1, 2, 3, 4);
    assertThat(results).containsExactly(Mav.MISSION_ACCEPTED);
    assertThat(v.mission.size()).isEqualTo(5);
    assertThat(v.mission.version()).isEqualTo(1);

    // The download gives the same items back.
    List<MavMessage> listed = send(v, MavMessage.of(Messages.MISSION_REQUEST_LIST).set("target_system", 1).set("target_component", 1).build());
    assertThat(listed.getFirst().integer("count")).isEqualTo(5);
    for (int seq = 0; seq < 5; seq++) {
      MavMessage got = send(v, MavMessage.of(Messages.MISSION_REQUEST_INT).set("target_system", 1).set("target_component", 1).set("seq", seq).build()).getFirst();
      MavMessage sent = fiveItems().get(seq);
      for (String field : List.of("seq", "frame", "command", "x", "y")) {
        assertThat(got.integer(field)).as(field + " of item " + seq).isEqualTo(sent.integer(field));
      }
      for (String field : List.of("param1", "param2", "z")) {
        assertThat(got.real(field)).as(field + " of item " + seq).isEqualTo(sent.real(field));
      }
      assertThat(got.real("param4")).isNaN();
    }

    // Run: armed, then MISSION_START; it reaches each item and returns home, where it lands.
    assertThat(FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.mode).isEqualTo(Vehicle.Mode.MISSION);
    assertThat(Missions.state(v)).isEqualTo(Mav.MISSION_STATE_ACTIVE);
    List<Integer> reached = run(v, 400, () -> v.onGround() && v.mode == Vehicle.Mode.LAND);
    assertThat(reached).containsExactly(0, 1, 2, 3, 4);
    assertThat(Flight.distance(v, FlightTest.HOME_LON, FlightTest.HOME_LAT)).isLessThan(1);
    assertThat(v.height).isEqualTo(FlightTest.HOME_H);
    assertThat(Missions.state(v)).isEqualTo(Mav.MISSION_STATE_COMPLETE);
  }

  @Test
  void itFliesThroughEachWaypointAtItsAltitudeAndHoldsForItsHoldTime() {
    Vehicle v = quad();
    upload(v, fiveItems(), new ArrayList<>());
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0);
    run(v, 60, () -> v.current == 2 && v.atItem);
    assertThat(Flight.distance(v, 17.3040, 62.4020)).isLessThanOrEqualTo(Missions.ACCEPTANCE);
    assertThat(v.height - FlightTest.HOME_H).isCloseTo(40, within(Missions.ACCEPTANCE_HEIGHT));
    for (int i = 0; i < 15; i++) {
      Missions.run(v, 0.1, 0);
      Flight.step(v, 0.1);
    }
    assertThat(v.current).as("still holding: item 2's hold time is 2 s").isEqualTo(2);
    run(v, 3, () -> v.current == 3);
  }

  @Test
  void criterion30_aLostItemIsAskedAgainAfterOneAndAHalfSecondsAndTheUploadEndsAfterFiveTries() {
    Vehicle v = quad();
    assertThat(send(v, count(5, 0)).getFirst().integer("seq")).isZero();
    now = now.plusMillis(1_400);
    assertThat(Missions.retry(v, now)).isEmpty();
    now = now.plusMillis(100);
    List<MavMessage> again = Missions.retry(v, now);
    assertThat(again).hasSize(1);
    assertThat(again.getFirst().id()).isEqualTo(Messages.MISSION_REQUEST_INT.id());
    assertThat(again.getFirst().integer("seq")).isZero();
    // Item 0 arrives; item 1 never does.
    assertThat(send(v, fiveItems().get(0)).getFirst().integer("seq")).isEqualTo(1);
    int tries = 0;
    MavMessage last = null;
    for (int i = 0; i < 20 && v.upload != null; i++) {
      now = now.plusMillis(1_500);
      List<MavMessage> out = Missions.retry(v, now);
      last = out.getFirst();
      if (last.id() == Messages.MISSION_REQUEST_INT.id()) {
        assertThat(last.integer("seq")).isEqualTo(1);
        tries++;
      }
    }
    assertThat(tries).isEqualTo(Missions.TRIES);
    assertThat(last.id()).isEqualTo(Messages.MISSION_ACK.id());
    assertThat(last.integer("type")).isEqualTo(Mav.MISSION_OPERATION_CANCELLED);
    assertThat(v.mission.isEmpty()).as("the old mission stays").isTrue();
  }

  @Test
  void criterion30_aHundredAndOneItemsAreNoSpaceAndATerrainItemRefusesTheUploadWhole() {
    Vehicle v = quad();
    upload(v, fiveItems(), new ArrayList<>());
    assertThat(send(v, count(101, 0)).getFirst().integer("type")).isEqualTo(Mav.MISSION_NO_SPACE);

    List<MavMessage> terrain = new ArrayList<>(fiveItems());
    terrain.set(2, item(2, FRAME_GLOBAL_TERRAIN_ALT_INT, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4020, 17.3040, 40));
    List<Integer> results = new ArrayList<>();
    assertThat(upload(v, terrain, results)).containsExactly(0, 1, 2);
    assertThat(results).containsExactly(Mav.MISSION_UNSUPPORTED_FRAME);

    List<MavMessage> servo = new ArrayList<>(fiveItems());
    servo.set(1, item(1, Mav.FRAME_MISSION, 183, 1, 1500, 0, 0, 0)); // DO_SET_SERVO
    results.clear();
    upload(v, servo, results);
    assertThat(results).containsExactly(Mav.MISSION_UNSUPPORTED);
    assertThat(v.mission.size()).as("the first mission stays").isEqualTo(5);
    assertThat(v.mission.version()).isEqualTo(1);
  }

  @Test
  void fenceAndRallyPointsAreNotOfferedAndAClearEmptiesTheMission() {
    Vehicle v = quad();
    upload(v, fiveItems(), new ArrayList<>());
    assertThat(send(v, MavMessage.of(Messages.MISSION_REQUEST_LIST).set("target_system", 1).set("target_component", 1).set("mission_type", 1).build())
        .getFirst().integer("count")).isZero();
    MavMessage fence = send(v, count(3, 1)).getFirst();
    assertThat(fence.integer("type")).isEqualTo(Mav.MISSION_UNSUPPORTED);
    assertThat(fence.integer("mission_type")).isEqualTo(1);
    MavMessage cleared = send(v, MavMessage.of(Messages.MISSION_CLEAR_ALL).set("target_system", 1).set("target_component", 1).build()).getFirst();
    assertThat(cleared.integer("type")).isEqualTo(Mav.MISSION_ACCEPTED);
    assertThat(v.mission.isEmpty()).isTrue();
    assertThat(v.mission.version()).isEqualTo(2);
  }

  @Test
  void aMissionStartsOnlyArmedWithATakeOffFirstOnTheGroundAndHandedOver() {
    Vehicle v = quad();
    assertThat(FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0)).as("no mission").isEqualTo(Mav.RESULT_DENIED);
    upload(v, fiveItems(), new ArrayList<>());
    // Disarmed on the ground it waits in Mission mode and starts once armed, as PX4 does (QGroundControl sets the mode, then arms).
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).isEqualTo(Mav.RESULT_ACCEPTED);
    for (int i = 0; i < 100; i++) {
      Missions.run(v, 0.1, 0);
      Flight.step(v, 0.1);
    }
    assertThat(v.onGround()).as("waits to be armed").isTrue();
    assertThat(v.mode).isEqualTo(Vehicle.Mode.MISSION);
    FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 1); // back to Ready
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    assertThat(FlightTest.command(v, Mav.CMD_MISSION_START, 1, 0)).as("from a waypoint, on the ground").isEqualTo(Mav.RESULT_DENIED);
    v.handedOver = false;
    assertThat(FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0)).as("not handed over").isEqualTo(Mav.RESULT_DENIED);
    v.handedOver = true;
    // The mode AUTO.MISSION starts it too.
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.mode).isEqualTo(Vehicle.Mode.MISSION);
    FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 1);
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 0);
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).as("disarmed: it waits").isEqualTo(Mav.RESULT_ACCEPTED);
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    run(v, 30, () -> v.current == 1);
    // A hold stops it; AUTO.MISSION goes on from the current item.
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 3)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(Missions.state(v)).isEqualTo(Mav.MISSION_STATE_PAUSED);
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.current).isEqualTo(1);
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MISSION_CURRENT, 3)).isEqualTo(Mav.RESULT_UNSUPPORTED); // not in the brief
  }

  @Test
  void criterion40_missionStartWhileDisarmedOnTheGroundIsTakenAndTheVehicleWaitsUntilArmed() {
    Vehicle v = quad();
    upload(v, fiveItems(), new ArrayList<>());
    assertThat(v.armed).isFalse();
    assertThat(FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0)).as("disarmed on the ground, as PX4").isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.mode).isEqualTo(Vehicle.Mode.MISSION);
    assertThat(Missions.state(v)).as("in Mission mode, waiting").isEqualTo(Mav.MISSION_STATE_ACTIVE);
    for (int i = 0; i < 100; i++) {
      assertThat(Missions.run(v, 0.1, 0)).isEmpty();
      Flight.step(v, 0.1);
    }
    assertThat(v.onGround()).as("10 s later: still waiting to be armed").isTrue();
    assertThat(v.current).isZero();
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    List<Integer> reached = run(v, 30, () -> v.current == 1);
    assertThat(reached).as("armed, it takes off").containsExactly(0);
    assertThat(v.onGround()).isFalse();
  }

  @Test
  void criterion40_autoMissionOnTheGroundIsRefusedWithoutATakeOffFirst() {
    Vehicle v = quad();
    int rel = Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;
    upload(v, List.of(
        item(0, Mav.FRAME_MISSION, Mav.CMD_DO_CHANGE_SPEED, 0, 8, 0, 0, 0), // a DO item before it does not count
        item(1, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4020, 17.3000, 30),
        item(2, Mav.FRAME_MISSION, Mav.CMD_NAV_RETURN_TO_LAUNCH, 0, 0, 0, 0, 0)), new ArrayList<>());
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).as("disarmed").isEqualTo(Mav.RESULT_DENIED);
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).as("armed").isEqualTo(Mav.RESULT_DENIED);
    assertThat(v.mode).isNotEqualTo(Vehicle.Mode.MISSION);
    assertThat(v.onGround()).isTrue();
  }

  @Test
  void aFixedWingFliesTheMissionWithoutCirclingAWaypointAndHoldsAtTheLastOne() {
    Vehicle v = FlightTest.vehicle(VehicleConfig.Kind.FIXED_WING);
    int rel = Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;
    List<MavMessage> items = List.of(
        item(0, rel, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 40),
        item(1, Mav.FRAME_MISSION, Mav.CMD_DO_CHANGE_SPEED, 0, 25, 0, 0, 0),
        item(2, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4150, 17.3100, 60),
        item(3, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4150, 17.3400, 60),
        item(4, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4000, 17.3400, 60));
    upload(v, items, new ArrayList<>());
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0);
    List<Integer> reached = run(v, 600, () -> v.mode == Vehicle.Mode.HOLD);
    assertThat(reached).containsExactly(0, 2, 3, 4); // the speed change is no position item
    assertThat(v.commandedSpeed).isEqualTo(25);
    assertThat(Missions.state(v)).isEqualTo(Mav.MISSION_STATE_COMPLETE);
    assertThat(v.targetLatitude).isEqualTo(62.4000, within(1e-9));
    assertThat(v.targetLongitude).isEqualTo(17.3400, within(1e-9));
  }

  @Test
  void theCameraItemsQGroundControlPutsInAPlanAreTaken() {
    // K5's live check: QGroundControl 5.1.5 starts a plan for a vehicle with a camera with SET_CAMERA_MODE, and its
    // gimbal setting is DO_MOUNT_CONTROL (the owner in PCA-mavlink's session, 2026-12-09: taken, with SET_CAMERA_ZOOM).
    Vehicle v = quad();
    v.cameraUp = true;
    int rel = Mav.FRAME_GLOBAL_RELATIVE_ALT_INT;
    List<MavMessage> items = List.of(
        item(0, Mav.FRAME_MISSION, Mav.CMD_SET_CAMERA_MODE, 0, 2, 0, 0, 0),
        mount(1, -79.3, 25),
        item(2, Mav.FRAME_MISSION, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 50, 0, 0, 0),
        item(3, rel, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 30),
        item(4, rel, Mav.CMD_NAV_WAYPOINT, 0, 0, 62.4020, 17.3000, 30));
    List<Integer> results = new ArrayList<>();
    upload(v, items, results);
    assertThat(results).containsExactly(Mav.MISSION_ACCEPTED);
    FlightTest.command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    assertThat(FlightTest.command(v, Mav.CMD_MISSION_START, 0, 0)).as("the take-off is the first position item").isEqualTo(Mav.RESULT_ACCEPTED);
    run(v, 60, () -> v.current == 4);
    assertThat(v.camera.pitch).isEqualTo(-79.3, within(1e-3));
    assertThat(v.camera.yaw).isEqualTo(25, within(1e-3));
    assertThat(v.camera.zoom).isEqualTo(50, within(1e-6));
  }

  /** {@code DO_MOUNT_CONTROL}: pitch {@code param1}, yaw {@code param3}, degrees; QGroundControl puts INT32_MIN in x and y. */
  static MavMessage mount(int seq, double pitch, double yaw) {
    return MavMessage.of(Messages.MISSION_ITEM_INT).set("target_system", 1).set("target_component", 1).set("seq", seq).set("frame", Mav.FRAME_MISSION)
        .set("command", Mav.CMD_DO_MOUNT_CONTROL).set("autocontinue", 1).set("param1", pitch).set("param3", yaw)
        .set("x", Integer.MIN_VALUE).set("y", Integer.MIN_VALUE).set("z", 2).build();
  }

  @Test
  void aMissionKeepsItsItemsAsTheDocumentHoldsThem() {
    Vehicle v = quad();
    upload(v, fiveItems(), new ArrayList<>());
    Mission back = Mission.of(v.mission.json());
    assertThat(back).isNotNull();
    assertThat(back.version()).isEqualTo(1);
    assertThat(back.items()).hasSize(5);
    for (int i = 0; i < 5; i++) {
      Mission.Item a = v.mission.get(i);
      Mission.Item b = back.get(i);
      assertThat(b.frame()).isEqualTo(a.frame());
      assertThat(b.command()).isEqualTo(a.command());
      assertThat(b.x()).isEqualTo(a.x());
      assertThat(b.y()).isEqualTo(a.y());
      assertThat(b.z()).isEqualTo(a.z());
      assertThat(b.param4()).isNaN();
    }
    assertThat(Mission.documentKey("V-1")).isEqualTo("mission.v-1");
    assertThat(Mission.documentKey("a b")).isNull();
  }
}
