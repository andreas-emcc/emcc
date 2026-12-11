package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.codec.MavMessage;
import dev.emcc.plugins.mavlink.codec.Messages;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The parameters a vehicle offers: the fewest that QGroundControl 5.1.5 needs to finish loading a PX4
 * vehicle (K1's live check). Values are read only: a {@code PARAM_SET} is answered with the value
 * unchanged. Integers are sent bytewise in the float field, as PX4 does (no {@code
 * PARAM_ENCODE_C_CAST} capability).
 */
final class Params {

  private Params() {}

  /** MAV_PARAM_TYPE. */
  static final int INT32 = 6;
  static final int REAL32 = 9;

  record Param(String id, int type, double value) {}

  /** PX4's airframes: 4001 a generic quadcopter, 2100 a standard plane. */
  static List<Param> of(VehicleConfig config) {
    int airframe = config.kind() == VehicleConfig.Kind.FIXED_WING ? 2100 : 4001;
    // COM_RC_IN_MODE 4: no stick input (no RC, no joystick); RC_MAP_ROLL 0: no RC channel mapped.
    return List.of(new Param("SYS_AUTOSTART", INT32, airframe), new Param("MIS_TAKEOFF_ALT", REAL32, 20.0), new Param("COM_RC_IN_MODE", INT32, 4),
        new Param("RC_MAP_ROLL", INT32, 0));
  }

  static MavMessage value(List<Param> params, int index) {
    Param p = params.get(index);
    double wire = p.type() == INT32 ? Float.intBitsToFloat((int) p.value()) : p.value();
    return MavMessage.of(Messages.PARAM_VALUE).text("param_id", p.id()).set("param_value", wire).set("param_type", p.type())
        .set("param_count", params.size()).set("param_index", index).build();
  }

  /** The index of a parameter asked by index or, with index -1, by name; -1 for none. */
  static int find(List<Param> params, long index, String name) {
    if (index >= 0) {
      return index < params.size() ? (int) index : -1;
    }
    for (int i = 0; i < params.size(); i++) {
      if (params.get(i).id().equals(name)) {
        return i;
      }
    }
    return -1;
  }

  static @Nullable MavMessage read(List<Param> params, long index, String name) {
    int i = find(params, index, name);
    return i < 0 ? null : value(params, i);
  }
}
