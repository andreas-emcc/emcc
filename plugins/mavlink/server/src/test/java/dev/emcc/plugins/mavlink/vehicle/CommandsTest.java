package dev.emcc.plugins.mavlink.vehicle;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.mavlink.codec.Mav;
import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.model.SecurityLabel;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The parameter protocol as K1's live check found QGroundControl needs it, and the version it accepts. */
class CommandsTest {

  private static final Vehicle QUAD = new Vehicle(new VehicleConfig("v-1", "Hawk 1", 1, VehicleConfig.Kind.MULTIROTOR, VehicleConfig.DEFAULT_SIDC,
      SecurityLabel.of("NATO", "UNCLASSIFIED"), 17.30, 62.40, 10, true, 60, 3, ""), UUID.randomUUID());

  private static Commands.Reply answer(MavMessage m) {
    return Commands.answer(QUAD, 255, 190, m, 0, 0, 0);
  }

  @Test
  void aParameterIsReadByNameOrIndexAndASetChangesNothing() {
    MavMessage byName = answer(MavMessage.of(Messages.PARAM_REQUEST_READ).set("target_system", 1).set("param_index", -1)
        .text("param_id", "COM_RC_IN_MODE").build()).messages().getFirst();
    assertThat(byName.integer("param_index")).isEqualTo(2);
    assertThat(Float.floatToRawIntBits((float) byName.real("param_value"))).isEqualTo(4);
    assertThat(byName.integer("param_type")).isEqualTo(Params.INT32);
    MavMessage byIndex = answer(MavMessage.of(Messages.PARAM_REQUEST_READ).set("target_system", 1).set("param_index", 0).build()).messages().getFirst();
    assertThat(byIndex.text("param_id")).isEqualTo("SYS_AUTOSTART");
    assertThat(Float.floatToRawIntBits((float) byIndex.real("param_value"))).isEqualTo(4001);
    MavMessage set = answer(MavMessage.of(Messages.PARAM_SET).set("target_system", 1).text("param_id", "MIS_TAKEOFF_ALT")
        .set("param_value", 55.0).set("param_type", Params.REAL32).build()).messages().getFirst();
    assertThat(set.real("param_value")).isEqualTo(20.0);
    // QGroundControl's cache check is not answered: it then asks for the list.
    assertThat(answer(MavMessage.of(Messages.PARAM_REQUEST_READ).set("target_system", 1).set("param_index", -1).text("param_id", "_HASH_CHECK").build())
        .messages()).isEmpty();
  }

  @Test
  void theAutopilotSaysPx4Version1_15() {
    MavMessage version = Telemetry.autopilotVersion(QUAD.config);
    long v = version.integer("flight_sw_version");
    assertThat(v >>> 24).isEqualTo(1);
    assertThat((v >>> 16) & 0xFF).isEqualTo(15);
    assertThat(v & 0xFF).isEqualTo(255); // FIRMWARE_VERSION_TYPE_OFFICIAL
    assertThat(Telemetry.heartbeat(QUAD).integer("autopilot")).isEqualTo(Mav.AUTOPILOT_PX4);
  }
}
