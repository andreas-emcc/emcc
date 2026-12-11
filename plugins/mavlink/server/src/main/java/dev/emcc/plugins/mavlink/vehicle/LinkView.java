package dev.emcc.plugins.mavlink.vehicle;

import java.util.List;
import java.util.UUID;

/**
 * What {@code GET vehicles} says of one running link (the brief, section 6), as its worker last saw
 * it: immutable, sent to the manager once a second.
 *
 * @param heard whether the controller was heard within 5 s
 * @param signed whether the link signs (it names a key)
 */
record LinkView(boolean heard, boolean signed, List<VehicleView> vehicles) {

  LinkView {
    vehicles = List.copyOf(vehicles);
  }

  /**
   * One vehicle.
   *
   * @param item its item id in the settings
   * @param object its object id
   * @param mode its mode in words (function 25)
   * @param altitude metres above home
   * @param speed metres a second over the ground
   * @param missionCount its mission's items, 0 without one
   * @param missionCurrent the current item's sequence number, or -1 without a mission
   * @param missionVersion changes with each upload and clear (function 26: the overlay fetches the mission then)
   */
  record VehicleView(String item, UUID object, String name, int systemId, String kind, boolean handedOver, boolean armed, String mode,
      boolean onGround, double altitude, double speed, int missionCount, int missionCurrent, long missionVersion) {

    static VehicleView of(String item, Vehicle v) {
      return new VehicleView(item, v.objectId, v.config.name(), v.config.systemId(),
          v.config.kind() == dev.emcc.plugins.mavlink.link.VehicleConfig.Kind.FIXED_WING ? "fixed-wing" : "multirotor", v.handedOver, v.armed,
          v.mode.words, v.onGround(), v.height - v.config.height(), v.groundSpeed, v.mission.size(), v.mission.isEmpty() ? -1 : v.current,
          v.mission.version());
    }
  }
}
