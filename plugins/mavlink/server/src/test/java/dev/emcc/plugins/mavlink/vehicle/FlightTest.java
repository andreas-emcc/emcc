package dev.emcc.plugins.mavlink.vehicle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The flight model and the flying commands (the brief, functions 11 to 14; acceptance criteria 12 to
 * 16, and criterion 2's reposition), stepped at 10 Hz as the link's worker steps it.
 */
class FlightTest {

  static final double HOME_LON = 17.30;
  static final double HOME_LAT = 62.40;
  static final double HOME_H = 10;

  static Vehicle vehicle(VehicleConfig.Kind kind) {
    Vehicle v = new Vehicle(new VehicleConfig("v-1", "Hawk 1", 1, kind, VehicleConfig.DEFAULT_SIDC, SecurityLabel.of("NATO", "UNCLASSIFIED"),
        HOME_LON, HOME_LAT, HOME_H, true, 60, 3, ""), UUID.randomUUID());
    v.handedOver = true;
    return v;
  }

  /** A {@code COMMAND_LONG} to the vehicle; its {@code COMMAND_ACK}'s result. */
  static int command(Vehicle v, int command, double... params) {
    return commandGeoid(v, 0, command, params);
  }

  static int commandGeoid(Vehicle v, double geoidHeight, int command, double... params) {
    MavMessage.Builder b = MavMessage.of(Messages.COMMAND_LONG).set("target_system", 1).set("target_component", 1).set("command", command);
    for (int i = 0; i < 7; i++) {
      b.set("param" + (i + 1), i < params.length ? params[i] : 0.0);
    }
    return result(Commands.answer(v, 255, 190, b.build(), geoidHeight, 0, 0));
  }

  /** A {@code COMMAND_INT}: x latitude and y longitude in degrees × 10⁷, z in {@code frame}. */
  static int commandInt(Vehicle v, int command, int frame, double param1, double lat, double lon, double z) {
    MavMessage m = MavMessage.of(Messages.COMMAND_INT).set("target_system", 1).set("target_component", 1).set("command", command)
        .set("frame", frame).set("param1", param1).set("x", Math.round(lat * 1e7)).set("y", Math.round(lon * 1e7)).set("z", z).build();
    return result(Commands.answer(v, 255, 190, m, 0, 0, 0));
  }

  static int result(Commands.Reply reply) {
    return (int) reply.messages().getFirst().integer("result");
  }

  /** Steps the vehicle for {@code seconds}, recording each landed state it passes through. */
  static List<Integer> fly(Vehicle v, double seconds) {
    List<Integer> states = new ArrayList<>();
    for (int i = 0; i < Math.round(seconds * 10); i++) {
      Flight.step(v, 0.1);
      if (states.isEmpty() || states.getLast() != v.landedState) {
        states.add(v.landedState);
      }
    }
    return states;
  }

  /** Steps until a condition holds, at most {@code limit} seconds; returns the seconds it took. */
  static double until(Vehicle v, double limit, java.util.function.BooleanSupplier condition) {
    for (int i = 0; i < Math.round(limit * 10); i++) {
      if (condition.getAsBoolean()) {
        return i / 10.0;
      }
      Flight.step(v, 0.1);
    }
    throw new AssertionError("not within " + limit + " s: " + v.mode + " at " + v.height + " m, " + v.landedState);
  }

  static Vehicle airborne(VehicleConfig.Kind kind, double aboveHome) {
    Vehicle v = vehicle(kind);
    assertThat(command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(command(v, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, HOME_H + aboveHome)).isEqualTo(Mav.RESULT_ACCEPTED);
    until(v, 120, () -> v.mode == Vehicle.Mode.HOLD);
    return v;
  }

  @Test
  void criterion12_armAndTakeOffTo50mWithin12s() {
    Vehicle v = vehicle(VehicleConfig.Kind.MULTIROTOR);
    assertThat(command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.armed).isTrue();
    assertThat(command(v, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, HOME_H + 50)).isEqualTo(Mav.RESULT_ACCEPTED);
    List<Integer> states = fly(v, 12);
    assertThat(v.height - HOME_H).isCloseTo(50, within(1.0));
    assertThat(v.mode).isEqualTo(Vehicle.Mode.HOLD); // AUTO.LOITER
    assertThat(Telemetry.heartbeat(v).integer("custom_mode")).isEqualTo(Mav.px4CustomMode(4, 3));
    assertThat(states).containsExactly(Mav.LANDED_TAKEOFF, Mav.LANDED_IN_AIR);
    assertThat(Flight.distance(v, HOME_LON, HOME_LAT)).isLessThan(0.01); // straight up
  }

  @Test
  void takeOffWithoutAnAltitudeClimbs20mAboveHome() {
    Vehicle v = vehicle(VehicleConfig.Kind.MULTIROTOR);
    command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    assertThat(command(v, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, Double.NaN)).isEqualTo(Mav.RESULT_ACCEPTED);
    fly(v, 10);
    assertThat(v.height).isCloseTo(HOME_H + 20, within(0.1));
  }

  @Test
  void criterion13_goToAKilometreNorthArrivesWithin110sAndHovers() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 50);
    Position target = Geodesy.direct(Position.of(HOME_LON, HOME_LAT), 0, 1000);
    assertThat(command(v, Mav.CMD_DO_REPOSITION, 10, 0, 0, Double.NaN, target.latitude(), target.longitude(), Double.NaN))
        .isEqualTo(Mav.RESULT_ACCEPTED);
    double took = until(v, 110, () -> Flight.distance(v, target.longitude(), target.latitude()) < 1 && v.groundSpeed == 0);
    assertThat(took).isLessThanOrEqualTo(110);
    fly(v, 5);
    assertThat(Flight.distance(v, target.longitude(), target.latitude())).isLessThan(1);
    assertThat(v.groundSpeed).isZero(); // hovers
    assertThat(v.height - HOME_H).isCloseTo(50, within(0.1)); // NaN kept the altitude
    assertThat(Flight.wrap(v.heading)).isCloseTo(0, within(1.0));
  }

  @Test
  void criterion13_aFixedWingCirclesItsPointAt80m() {
    Vehicle v = airborne(VehicleConfig.Kind.FIXED_WING, 100);
    Position target = Geodesy.direct(Position.of(HOME_LON, HOME_LAT), 90, 2000);
    assertThat(command(v, Mav.CMD_DO_REPOSITION, -1, 0, 0, Double.NaN, target.latitude(), target.longitude(), Double.NaN))
        .isEqualTo(Mav.RESULT_ACCEPTED);
    fly(v, 240);
    double min = Double.MAX_VALUE;
    double max = 0;
    for (int i = 0; i < 600; i++) { // a minute: about three circles at 15 m/s
      Flight.step(v, 0.1);
      double d = Flight.distance(v, target.longitude(), target.latitude());
      min = Math.min(min, d);
      max = Math.max(max, d);
      assertThat(v.groundSpeed).isCloseTo(Flight.LOITER_SPEED, within(0.01));
    }
    assertThat(min).isGreaterThan(75);
    assertThat(max).isLessThan(85);
    assertThat(v.roll).isGreaterThan(0).isLessThanOrEqualTo(Flight.BANK); // banked into the circle
  }

  @Test
  void criterion14_speedWithinTheKindsLimitsAndAltitudeAt5mps() {
    Vehicle wing = airborne(VehicleConfig.Kind.FIXED_WING, 100);
    assertThat(command(wing, Mav.CMD_DO_CHANGE_SPEED, 0, 40)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(wing.commandedSpeed).isEqualTo(35);
    Vehicle quad = airborne(VehicleConfig.Kind.MULTIROTOR, 50);
    assertThat(command(quad, Mav.CMD_DO_CHANGE_ALTITUDE, HOME_H + 150)).isEqualTo(Mav.RESULT_ACCEPTED);
    fly(quad, 1);
    assertThat(quad.climb).isCloseTo(5, within(0.01));
    fly(quad, 20);
    assertThat(quad.height - HOME_H).isCloseTo(150, within(0.1));
    assertThat(command(quad, Mav.CMD_DO_CHANGE_SPEED, 0, 40)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(quad.commandedSpeed).isEqualTo(15);
  }

  @Test
  void criterion15_returnFliesHomeLandsAndDisarms5sAfterTouching() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 20);
    Position away = Geodesy.direct(Position.of(HOME_LON, HOME_LAT), 45, 300);
    command(v, Mav.CMD_DO_REPOSITION, -1, 0, 0, Double.NaN, away.latitude(), away.longitude(), Double.NaN);
    until(v, 120, () -> Flight.distance(v, away.longitude(), away.latitude()) < 1);
    assertThat(command(v, Mav.CMD_NAV_RETURN_TO_LAUNCH)).isEqualTo(Mav.RESULT_ACCEPTED);
    fly(v, 3);
    assertThat(v.height - HOME_H).isGreaterThan(20); // climbs to 30 m first
    until(v, 200, v::onGround);
    assertThat(Flight.distance(v, HOME_LON, HOME_LAT)).isLessThan(1);
    assertThat(v.height).isEqualTo(HOME_H);
    assertThat(v.armed).isTrue();
    fly(v, 4.8);
    assertThat(v.armed).isTrue();
    fly(v, 0.3);
    assertThat(v.armed).isFalse();
    assertThat(v.mode).isEqualTo(Vehicle.Mode.READY);
  }

  @Test
  void criterion15_landLandsWhereItIsSlowingForTheLast5m() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    assertThat(command(v, Mav.CMD_NAV_LAND)).isEqualTo(Mav.RESULT_ACCEPTED);
    fly(v, 1);
    assertThat(v.climb).isEqualTo(-3);
    assertThat(v.landedState).isEqualTo(Mav.LANDED_LANDING);
    until(v, 30, () -> v.height - HOME_H < 4);
    assertThat(v.climb).isEqualTo(-1);
    until(v, 10, v::onGround);
    assertThat(Flight.distance(v, HOME_LON, HOME_LAT)).isLessThan(0.01);
  }

  @Test
  void aFixedWingTakesOffAheadAndLandsByCirclingDown() {
    Vehicle v = vehicle(VehicleConfig.Kind.FIXED_WING);
    command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    command(v, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, HOME_H + 60);
    until(v, 60, () -> v.mode == Vehicle.Mode.HOLD);
    assertThat(Flight.distance(v, HOME_LON, HOME_LAT)).isGreaterThan(200); // ahead along its heading, north
    assertThat(v.pitch).isGreaterThanOrEqualTo(0);
    assertThat(command(v, Mav.CMD_NAV_LAND)).isEqualTo(Mav.RESULT_ACCEPTED);
    Position point = Position.of(v.targetLongitude, v.targetLatitude);
    until(v, 120, v::onGround);
    assertThat(Flight.distance(v, point.longitude(), point.latitude())).isLessThan(200);
    assertThat(v.groundSpeed).isZero();
  }

  @Test
  void criterion16_refusals() {
    Vehicle v = vehicle(VehicleConfig.Kind.MULTIROTOR);
    assertThat(command(v, Mav.CMD_NAV_LAND)).isEqualTo(Mav.RESULT_DENIED); // on the ground
    assertThat(command(v, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, HOME_H + 0.5)).isEqualTo(Mav.RESULT_DENIED); // not above the ground
    Vehicle flying = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    assertThat(command(flying, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, HOME_H + 80)).isEqualTo(Mav.RESULT_DENIED); // not on the ground
    assertThat(command(flying, Mav.CMD_COMPONENT_ARM_DISARM, 0)).isEqualTo(Mav.RESULT_DENIED);
    assertThat(command(flying, Mav.CMD_COMPONENT_ARM_DISARM, 0, Commands.FORCE)).isEqualTo(Mav.RESULT_DENIED); // forced too (M5)
    assertThat(flying.armed).isTrue();
    assertThat(command(flying, Mav.CMD_DO_SET_MODE, 1, 1, 0)).isEqualTo(Mav.RESULT_DENIED); // manual
    assertThat(command(flying, Mav.CMD_DO_SET_MODE, 1, 6, 0)).isEqualTo(Mav.RESULT_DENIED); // offboard
    assertThat(commandInt(flying, Mav.CMD_DO_REPOSITION, 10, -1, 62.41, 17.31, 50)).isEqualTo(Mav.RESULT_DENIED); // GLOBAL_TERRAIN_ALT (M7)
    assertThat(command(flying, 31_000)).isEqualTo(Mav.RESULT_UNSUPPORTED); // unknown
    assertThat(command(flying, Mav.CMD_SET_MESSAGE_INTERVAL, 33, 1e6)).isEqualTo(Mav.RESULT_UNSUPPORTED); // fixed rates (M6)
    Vehicle kept = vehicle(VehicleConfig.Kind.MULTIROTOR);
    kept.handedOver = false;
    assertThat(command(kept, Mav.CMD_COMPONENT_ARM_DISARM, 1)).isEqualTo(Mav.RESULT_DENIED); // not handed over (function 22)
    assertThat(kept.armed).isFalse();
  }

  @Test
  void modesAreTakenByPx4sNumbers() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    assertThat(command(v, Mav.CMD_DO_SET_MODE, 1, 4, 5)).isEqualTo(Mav.RESULT_ACCEPTED); // AUTO.RTL
    assertThat(v.mode).isEqualTo(Vehicle.Mode.RETURN);
    assertThat(command(v, Mav.CMD_DO_SET_MODE, 1, 4, 3)).isEqualTo(Mav.RESULT_ACCEPTED); // AUTO.LOITER
    assertThat(v.mode).isEqualTo(Vehicle.Mode.HOLD);
    assertThat(command(v, Mav.CMD_DO_SET_MODE, 1, 4, 6)).isEqualTo(Mav.RESULT_ACCEPTED); // AUTO.LAND
    assertThat(v.mode).isEqualTo(Vehicle.Mode.LAND);
    assertThat(command(v, Mav.CMD_DO_SET_MODE, 1, 4, 4)).isEqualTo(Mav.RESULT_DENIED); // AUTO.MISSION: K5
  }

  @Test
  void theOldSetModeMessageAsQGroundControlSendsItForReturn() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    MavMessage setMode = MavMessage.of(Messages.SET_MODE).set("target_system", 1).set("base_mode", 129).set("custom_mode", 0x0504_0000L).build(); // as recorded
    Commands.Reply reply = Commands.answer(v, 255, 190, setMode, 0, 0, 0);
    assertThat(reply.messages()).isEmpty();
    assertThat(reply.counter()).isEqualTo("commands: accepted");
    assertThat(v.mode).isEqualTo(Vehicle.Mode.RETURN);
    v.handedOver = false;
    Commands.answer(v, 255, 190, MavMessage.of(Messages.SET_MODE).set("target_system", 1).set("custom_mode", 0x0304_0000L).build(), 0, 0, 0);
    assertThat(v.mode).isEqualTo(Vehicle.Mode.RETURN); // not handed over: no change
  }

  @Test
  void pauseHoldsAndContinueGoesOn() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    Position target = Geodesy.direct(Position.of(HOME_LON, HOME_LAT), 180, 500);
    command(v, Mav.CMD_DO_REPOSITION, -1, 0, 0, Double.NaN, target.latitude(), target.longitude(), Double.NaN);
    fly(v, 10);
    assertThat(command(v, Mav.CMD_DO_PAUSE_CONTINUE, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    fly(v, 5);
    Position held = Position.of(v.longitude, v.latitude);
    fly(v, 5);
    assertThat(Flight.distance(v, held.longitude(), held.latitude())).isLessThan(0.01);
    assertThat(command(v, Mav.CMD_DO_PAUSE_CONTINUE, 1)).isEqualTo(Mav.RESULT_ACCEPTED);
    until(v, 120, () -> Flight.distance(v, target.longitude(), target.latitude()) < 1);
  }

  @Test
  void criterion2_aRepositionToLatitude62_41Longitude17_31TargetsThatPoint() {
    Vehicle v = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    assertThat(command(v, Mav.CMD_DO_REPOSITION, -1, 0, 0, Double.NaN, 62.41, 17.31, Double.NaN)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.targetLongitude).isCloseTo(17.31, within(1e-5)); // COMMAND_LONG's params are float32: about 0.5 m
    assertThat(v.targetLatitude).isCloseTo(62.41, within(1e-5));
    Vehicle w = airborne(VehicleConfig.Kind.MULTIROTOR, 30);
    assertThat(commandInt(w, Mav.CMD_DO_REPOSITION, Commands.FRAME_GLOBAL_RELATIVE_ALT_INT, -1, 62.41, 17.31, 40)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(w.targetLongitude).isCloseTo(17.31, within(1e-9));
    assertThat(w.targetLatitude).isCloseTo(62.41, within(1e-9));
    assertThat(w.targetHeight).isEqualTo(HOME_H + 40); // above home
  }

  @Test
  void criterion19_takeOffTo75mAmslWithAGeoidOf25ClimbsTo100mHae() {
    Vehicle v = new Vehicle(new VehicleConfig("v-1", "Hawk 1", 1, VehicleConfig.Kind.MULTIROTOR, VehicleConfig.DEFAULT_SIDC,
        SecurityLabel.of("NATO", "UNCLASSIFIED"), HOME_LON, HOME_LAT, 0, true, 60, 3, ""), UUID.randomUUID());
    v.handedOver = true;
    commandGeoid(v, 25, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    assertThat(commandGeoid(v, 25, Mav.CMD_NAV_TAKEOFF, 0, 0, 0, 0, 0, 0, 75)).isEqualTo(Mav.RESULT_ACCEPTED);
    fly(v, 30);
    assertThat(v.height).isCloseTo(100, within(0.1));
    // At 125 m HAE: alt 100 000 mm AMSL, relative_alt 125 000 mm.
    commandGeoid(v, 25, Mav.CMD_DO_CHANGE_ALTITUDE, 100); // AMSL
    fly(v, 10);
    MavMessage gpi = Telemetry.globalPositionInt(v, 25, 0);
    assertThat(gpi.integer("alt")).isEqualTo(100_000);
    assertThat(gpi.integer("relative_alt")).isEqualTo(125_000);
  }

  @Test
  void takeOffDisarmedArmsItselfAsPx4DoesForQGroundControl() {
    Vehicle v = vehicle(VehicleConfig.Kind.MULTIROTOR);
    assertThat(command(v, Mav.CMD_NAV_TAKEOFF, Double.NaN, Double.NaN, 0, Double.NaN, Double.NaN, Double.NaN, HOME_H + 3.048)) // as recorded
        .isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.armed).isTrue();
    fly(v, 10);
    assertThat(v.height).isCloseTo(HOME_H + 3.048, within(0.05));
    assertThat(v.armed).isTrue();
  }

  @Test
  void armedOnTheGroundItDisarmsItselfAfter5s() {
    Vehicle v = vehicle(VehicleConfig.Kind.MULTIROTOR);
    command(v, Mav.CMD_COMPONENT_ARM_DISARM, 1);
    fly(v, 4.9);
    assertThat(v.armed).isTrue();
    fly(v, 0.2);
    assertThat(v.armed).isFalse();
  }
}
