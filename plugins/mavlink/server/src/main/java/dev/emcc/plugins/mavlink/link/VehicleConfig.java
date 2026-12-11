package dev.emcc.plugins.mavlink.link;

import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.SecurityLabel;
import java.util.regex.Pattern;

/**
 * One vehicle of a link, from its settings (the brief, function 6).
 *
 * @param id the item's stable id (ECore's {@code item.id})
 * @param name the vehicle's name
 * @param systemId its MAVLink system id, 1 to 250
 * @param kind multirotor or fixed-wing
 * @param sidc its APP-6D symbol code
 * @param label its security label
 * @param longitude home, WGS84 degrees east
 * @param latitude home, WGS84 degrees north
 * @param height home's height in metres HAE; the ground is flat at it
 * @param camera whether it has a camera
 * @param widestFieldOfView degrees at zoom 0 %
 * @param narrowestFieldOfView degrees at zoom 100 %
 * @param videoUri the video stream's address it tells the controller, or empty
 */
public record VehicleConfig(String id, String name, int systemId, Kind kind, String sidc, SecurityLabel label, double longitude, double latitude,
    double height, boolean camera, double widestFieldOfView, double narrowestFieldOfView, String videoUri) {

  /** The vehicle's kind (the brief, function 13). */
  public enum Kind {
    MULTIROTOR, FIXED_WING
  }

  /** The default symbol: a friendly UAV, APP-6D Air, entity 110300. */
  public static final String DEFAULT_SIDC = "10030100001103000000";

  private static final Pattern SIDC = Pattern.compile("[0-9]{20}");

  /**
   * Reads one item of a link's {@code vehicles}.
   *
   * @throws IllegalArgumentException with a problem an admin can act on
   */
  static VehicleConfig from(JsonObject item, SecurityLabel defaultLabel) {
    String id = item.get("id") instanceof JsonString s ? s.value() : "";
    String name = item.get("name") instanceof JsonString s && !s.value().isBlank() ? s.value() : null;
    if (name == null || id.isEmpty()) {
      throw new IllegalArgumentException("a vehicle needs a name and an id");
    }
    long systemId = item.get("systemId") instanceof JsonNumber n ? n.longValueExact() : 0;
    if (systemId < 1 || systemId > 250) {
      throw new IllegalArgumentException("vehicle " + name + " needs a system id from 1 to 250");
    }
    Kind kind = item.get("kind") instanceof JsonString k && k.value().equals("fixed-wing") ? Kind.FIXED_WING : Kind.MULTIROTOR;
    String sidc = item.get("symbol") instanceof JsonString s && SIDC.matcher(s.value()).matches() ? s.value() : DEFAULT_SIDC;
    SecurityLabel label = item.get("label") instanceof JsonObject l && l.get("policy") instanceof JsonString p && l.get("classification") instanceof JsonString c
        ? SecurityLabel.of(p.value(), c.value()) : defaultLabel;
    if (!(item.get("home") instanceof JsonObject home) || !(home.get("longitude") instanceof JsonNumber lon) || !(home.get("latitude") instanceof JsonNumber lat)) {
      throw new IllegalArgumentException("vehicle " + name + " needs a home");
    }
    double height = home.get("height") instanceof JsonNumber h ? h.doubleValue() : 0;
    JsonObject camera = item.get("camera") instanceof JsonObject c ? c : JsonObject.empty();
    boolean on = !(camera.get("on") instanceof JsonBoolean b) || b.value();
    double widest = camera.get("widestFieldOfView") instanceof JsonNumber w ? w.doubleValue() : 60;
    double narrowest = camera.get("narrowestFieldOfView") instanceof JsonNumber w ? w.doubleValue() : 3;
    String video = camera.get("videoUri") instanceof JsonString v ? v.value() : "";
    return new VehicleConfig(id, name, (int) systemId, kind, sidc, label, lon.doubleValue(), lat.doubleValue(), height, on, widest, narrowest, video);
  }
}
