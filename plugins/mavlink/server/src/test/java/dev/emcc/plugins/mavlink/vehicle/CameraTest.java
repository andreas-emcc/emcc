package dev.emcc.plugins.mavlink.vehicle;

import static dev.emcc.plugins.mavlink.vehicle.FlightTest.HOME_LAT;
import static dev.emcc.plugins.mavlink.vehicle.FlightTest.HOME_LON;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The camera's commands and state (the brief, functions 18 and 19; acceptance criteria 20 to 23):
 * Gimbal Protocol v2's pitch and yaw, the point to look at, the zoom, and what the item and the
 * gimbal's status say.
 */
class CameraTest {

  static final Instant T = Instant.parse("2026-12-08T10:15:30.040Z");

  static Vehicle camera() {
    Vehicle v = FlightTest.vehicle(VehicleConfig.Kind.MULTIROTOR);
    v.cameraUp = true;
    return v;
  }

  static int pitchYaw(Vehicle v, double pitch, double yaw, double pitchRate, double yawRate, int flags) {
    return FlightTest.command(v, Mav.CMD_DO_GIMBAL_MANAGER_PITCHYAW, pitch, yaw, pitchRate, yawRate, flags, 0, 0);
  }

  static JsonObject pointing(Vehicle v) {
    return (JsonObject) v.camera.payload(v.config, T).get("pointing");
  }

  static double number(JsonObject o, String member) {
    return ((JsonNumber) o.get(member)).doubleValue();
  }

  static double horizontal(Vehicle v) {
    return number((JsonObject) v.camera.payload(v.config, T).get("fieldOfView"), "horizontal");
  }

  static void step(Vehicle v, double seconds) {
    for (int i = 0; i < Math.round(seconds * 10); i++) {
      Flight.step(v, 0.1);
      v.camera.step(0.1);
    }
  }

  @Test
  void criterion20_pitchAndYawGiveAnglesRelativeToTheVehicleOrToNorth() {
    Vehicle v = camera();
    assertThat(pitchYaw(v, -30, 90, Double.NaN, Double.NaN, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    JsonObject payload = v.camera.payload(v.config, T);
    assertThat(((JsonString) payload.get("time")).value()).isEqualTo("2026-12-08T10:15:30.040Z");
    assertThat(number(pointing(v), "azimuth")).isEqualTo(90);
    assertThat(number(pointing(v), "depression")).isEqualTo(30);
    assertThat(pointing(v).get("relativeTo")).isEqualTo(JsonString.of("vehicle"));
    assertThat(number((JsonObject) payload.get("fieldOfView"), "horizontal")).isEqualTo(60);

    pitchYaw(v, -30, 90, Double.NaN, Double.NaN, Camera.FLAG_YAW_LOCK);
    assertThat(pointing(v).get("relativeTo")).isEqualTo(JsonString.of("north"));
    assertThat(number(pointing(v), "azimuth")).isEqualTo(90);

    // A negative yaw is an azimuth below 360; beyond the limits clamped; NaN keeps an axis.
    pitchYaw(v, 50, -90, Double.NaN, Double.NaN, 0);
    assertThat(number(pointing(v), "azimuth")).isEqualTo(270);
    assertThat(number(pointing(v), "depression")).isEqualTo(-30);
    pitchYaw(v, Double.NaN, 10, Double.NaN, Double.NaN, 0);
    assertThat(number(pointing(v), "depression")).isEqualTo(-30);
    assertThat(number(pointing(v), "azimuth")).isEqualTo(10);

    // Neutral and retract point ahead and level.
    pitchYaw(v, -45, 45, Double.NaN, Double.NaN, Camera.FLAG_NEUTRAL);
    assertThat(number(pointing(v), "azimuth")).isEqualTo(0);
    assertThat(number(pointing(v), "depression")).isEqualTo(0);
    assertThat(pointing(v).get("relativeTo")).isEqualTo(JsonString.of("vehicle"));
  }

  @Test
  void gimbalProtocolsMessageTakesRadiansAndAnswersNothing() {
    Vehicle v = camera();
    MavMessage m = MavMessage.of(Messages.GIMBAL_MANAGER_SET_PITCHYAW).set("target_system", 1).set("target_component", 1)
        .set("pitch", Math.toRadians(-20)).set("yaw", Math.toRadians(30)).set("pitch_rate", Double.NaN).set("yaw_rate", Double.NaN).build();
    Commands.Reply reply = Commands.answer(v, 255, 190, m, 0, 0, 0);
    assertThat(reply.messages()).isEmpty();
    assertThat(reply.counter()).isEqualTo("commands: accepted");
    assertThat(number(pointing(v), "depression")).isCloseTo(20, within(1e-4));
    assertThat(number(pointing(v), "azimuth")).isCloseTo(30, within(1e-4));
  }

  @Test
  void criterion21_ratesTurnTheCameraAtTheWorkersStep() {
    Vehicle v = camera();
    pitchYaw(v, -10, 0, Double.NaN, Double.NaN, 0);
    pitchYaw(v, Double.NaN, Double.NaN, Double.NaN, 10, 0); // yaw at 10°/s
    step(v, 2);
    assertThat(number(pointing(v), "azimuth")).isCloseTo(20, within(0.5));
    assertThat(number(pointing(v), "depression")).isEqualTo(10);
    pitchYaw(v, Double.NaN, Double.NaN, -60, 0, 0); // pitch down fast: stops at the limit
    step(v, 3);
    assertThat(number(pointing(v), "depression")).isEqualTo(90);
    assertThat(number(pointing(v), "azimuth")).isCloseTo(20, within(0.5));
  }

  @Test
  void criterion22_lookAtAPointAndStop() {
    Vehicle v = camera();
    v.height = 1_010; // 1 000 m above home
    assertThat(FlightTest.commandInt(v, Mav.CMD_DO_SET_ROI_LOCATION, Commands.FRAME_GLOBAL_INT, 0, 62.41, 17.31, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    JsonArray lookAt = (JsonArray) v.camera.payload(v.config, T).get("lookAt");
    assertThat(lookAt.values()).extracting(n -> ((JsonNumber) n).doubleValue()).containsExactly(17.31, 62.41, 0.0);
    assertThat(v.camera.payload(v.config, T).get("pointing")).isNull();

    // The gimbal's status: the angles to the point, from the vehicle (latitude ≠ longitude: the point is north-east).
    double[] angles = v.camera.relative(v);
    assertThat(angles[1]).isCloseTo(24.9, within(0.5)); // azimuth to [17.31, 62.41] from [17.30, 62.40]
    assertThat(angles[0]).isCloseTo(-39.5, within(0.3)); // down 1 010 m over about 1.23 km
    MavMessage status = Telemetry.gimbalDeviceAttitudeStatus(v, 0);
    double[] q = {status.real("q", 0), status.real("q", 1), status.real("q", 2), status.real("q", 3)};
    double pitch = Math.toDegrees(Math.asin(2 * (q[0] * q[2] - q[3] * q[1])));
    double yaw = Math.toDegrees(Math.atan2(2 * (q[0] * q[3] + q[1] * q[2]), 1 - 2 * (q[2] * q[2] + q[3] * q[3])));
    assertThat(pitch).isCloseTo(angles[0], within(1e-3));
    assertThat(yaw).isCloseTo(angles[1], within(1e-3));

    // Stop: the angles of that moment, relative to the vehicle.
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_ROI_NONE)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(v.camera.payload(v.config, T).get("lookAt")).isNull();
    assertThat(number(pointing(v), "azimuth")).isCloseTo(angles[1], within(1e-3));
    assertThat(number(pointing(v), "depression")).isCloseTo(-angles[0], within(1e-3));

    // A terrain frame is refused (M7); with no point, too.
    assertThat(FlightTest.commandInt(v, Mav.CMD_DO_SET_ROI_LOCATION, 10, 0, 62.41, 17.31, 0)).isEqualTo(Mav.RESULT_DENIED);
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_ROI_LOCATION)).isEqualTo(Mav.RESULT_DENIED);
  }

  @Test
  void criterion22_aLookAtHeightIsHaeAndDefaultsToTheGround() {
    Vehicle v = camera();
    FlightTest.commandGeoid(v, 25, Mav.CMD_DO_SET_ROI_LOCATION, 0, 0, 0, 0, 62.41, 17.31, 75); // 75 m AMSL
    JsonArray lookAt = (JsonArray) v.camera.payload(v.config, T).get("lookAt");
    assertThat(((JsonNumber) lookAt.values().get(2)).doubleValue()).isEqualTo(100);
    FlightTest.commandInt(v, Mav.CMD_DO_SET_ROI_LOCATION, Commands.FRAME_GLOBAL_RELATIVE_ALT_INT, 0, 62.41, 17.31, Double.NaN);
    lookAt = (JsonArray) v.camera.payload(v.config, T).get("lookAt");
    assertThat(((JsonNumber) lookAt.values().get(2)).doubleValue()).isEqualTo(FlightTest.HOME_H);
    assertThat(((JsonNumber) lookAt.values().get(0)).doubleValue()).isNotEqualTo(HOME_LON);
    assertThat(((JsonNumber) lookAt.values().get(1)).doubleValue()).isNotEqualTo(HOME_LAT);
  }

  @Test
  void criterion23_zoomByEqualRatios() {
    Vehicle v = camera();
    assertThat(FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    assertThat(horizontal(v)).isEqualTo(60);
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 100);
    assertThat(horizontal(v)).isEqualTo(3);
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 50);
    assertThat(horizontal(v)).isCloseTo(Math.sqrt(60 * 3), within(1e-3));

    // Continuous: 20 % a second; a step: 10 %.
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 0);
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_CONTINUOUS, 1);
    step(v, 2);
    assertThat(v.camera.zoom).isCloseTo(40, within(1e-6));
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_CONTINUOUS, 0);
    step(v, 1);
    assertThat(v.camera.zoom).isCloseTo(40, within(1e-6));
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_STEP, -1);
    assertThat(v.camera.zoom).isCloseTo(30, within(1e-6));
    FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 140);
    assertThat(v.camera.zoom).isEqualTo(100);

    // Focal length and field of view: UNSUPPORTED.
    assertThat(FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, 3, 25)).isEqualTo(Mav.RESULT_UNSUPPORTED);
    assertThat(FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, 4, 25)).isEqualTo(Mav.RESULT_UNSUPPORTED);
    assertThat(Telemetry.cameraSettings(v, 0).real("zoomLevel")).isEqualTo(100);
  }

  @Test
  void withoutACameraUnsupportedAndNotHandedOverDenied() {
    Vehicle v = camera();
    v.cameraUp = false;
    assertThat(pitchYaw(v, -30, 90, Double.NaN, Double.NaN, 0)).isEqualTo(Mav.RESULT_UNSUPPORTED);
    assertThat(FlightTest.command(v, Mav.CMD_SET_CAMERA_ZOOM, Mav.ZOOM_TYPE_RANGE, 50)).isEqualTo(Mav.RESULT_UNSUPPORTED);
    assertThat(FlightTest.command(v, Mav.CMD_REQUEST_MESSAGE, Messages.CAMERA_INFORMATION.id())).isEqualTo(Mav.RESULT_UNSUPPORTED);
    v.cameraUp = true;
    v.handedOver = false;
    assertThat(pitchYaw(v, -30, 90, Double.NaN, Double.NaN, 0)).isEqualTo(Mav.RESULT_DENIED);
    assertThat(FlightTest.command(v, Mav.CMD_DO_SET_ROI_NONE)).isEqualTo(Mav.RESULT_DENIED);
    assertThat(v.camera.commanded).isFalse();
    // Requests for messages are still answered.
    assertThat(FlightTest.command(v, Mav.CMD_REQUEST_MESSAGE, Messages.CAMERA_INFORMATION.id())).isEqualTo(Mav.RESULT_ACCEPTED);
  }

  @Test
  void configureTakesAndReleasesPrimaryControl() {
    Vehicle v = camera();
    assertThat(FlightTest.command(v, Mav.CMD_DO_GIMBAL_MANAGER_CONFIGURE, -2, -2, -1, -1, 0, 0, 0)).isEqualTo(Mav.RESULT_ACCEPTED);
    MavMessage status = Telemetry.gimbalManagerStatus(v, 0);
    assertThat(status.integer("primary_control_sysid")).isEqualTo(255);
    assertThat(status.integer("primary_control_compid")).isEqualTo(190);
    assertThat(status.integer("gimbal_device_id")).isEqualTo(Mav.COMP_GIMBAL);
    FlightTest.command(v, Mav.CMD_DO_GIMBAL_MANAGER_CONFIGURE, -3, -3, -1, -1, 0, 0, 0);
    assertThat(Telemetry.gimbalManagerStatus(v, 0).integer("primary_control_sysid")).isZero();
  }

  @Test
  void criterion25_theVideoStreamAndTheCamerasInformation() {
    Vehicle v = camera();
    assertThat(FlightTest.command(v, Mav.CMD_REQUEST_MESSAGE, Messages.VIDEO_STREAM_INFORMATION.id())).isEqualTo(Mav.RESULT_UNSUPPORTED);
    assertThat(Telemetry.cameraInformation(v.config, 0).integer("flags")).isEqualTo(Mav.CAMERA_CAP_HAS_BASIC_ZOOM);

    VehicleConfig c = v.config;
    v.config = new VehicleConfig(c.id(), c.name(), c.systemId(), c.kind(), c.sidc(), c.label(), c.longitude(), c.latitude(), c.height(), true,
        60, 3, "udp://127.0.0.1:5600");
    Commands.Reply reply = Commands.answer(v, 255, 190, MavMessage.of(Messages.COMMAND_LONG).set("target_system", 1).set("target_component", 100)
        .set("command", Mav.CMD_REQUEST_VIDEO_STREAM_INFORMATION).set("param1", 0.0).build(), 0, 0, 0);
    assertThat(reply.component()).isEqualTo(Mav.COMP_CAMERA);
    assertThat(reply.messages()).hasSize(2);
    MavMessage stream = reply.messages().get(1);
    assertThat(stream.text("uri")).isEqualTo("udp://127.0.0.1:5600");
    assertThat(stream.integer("type")).isEqualTo(Mav.VIDEO_STREAM_TYPE_MPEG_TS);
    assertThat(stream.integer("hfov")).isEqualTo(60);
    assertThat(Telemetry.componentOf(stream.id(), Mav.COMP_AUTOPILOT)).isEqualTo(Mav.COMP_CAMERA);
    MavMessage info = Telemetry.cameraInformation(v.config, 0);
    assertThat(info.integer("flags")).isEqualTo(Mav.CAMERA_CAP_HAS_BASIC_ZOOM | Mav.CAMERA_CAP_HAS_VIDEO_STREAM);
    assertThat(info.text("vendor_name")).isEqualTo("emcc");
    assertThat(info.text("model_name")).isEqualTo("Simulated camera");
    assertThat(Telemetry.autopilotVersion(v.config, true).integer("capabilities") & Mav.CAPABILITY_COMPONENT_IMPLEMENTS_GIMBAL_MANAGER).isNotZero();
  }
}
