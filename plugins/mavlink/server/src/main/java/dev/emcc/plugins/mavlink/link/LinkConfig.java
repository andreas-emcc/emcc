package dev.emcc.plugins.mavlink.link;

import dev.emcc.sdk.ClassificationLimit;
import dev.emcc.sdk.connection.ListenAddress;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.SecurityLabel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * One link of the {@code links} setting (the brief, functions 1 to 4 and section 4). Addresses come
 * only from here, never from received data (ADR-0030).
 *
 * @param id the item's stable id; names the link's plugin document and its vehicles' field
 * @param name the link's name: its layer's, its task's and its vehicles' data source
 * @param enabled whether the plugin runs it
 * @param transport UDP or TCP
 * @param listen UDP: the socket's own address and port; TCP: where it listens. Loopback unless an admin sets another
 * @param host UDP: the controller's address
 * @param port UDP: the controller's port
 * @param signingKey the key's name in the credentials folder, or empty
 * @param signingLinkId the link id in the signatures, 0 to 255
 * @param highest the highest classification the link offers
 * @param geoidHeight the geoid's height above the ellipsoid in metres: AMSL = HAE − it (owner APF A)
 * @param vehicles the link's vehicles
 */
public record LinkConfig(String id, String name, boolean enabled, Transport transport, ListenAddress listen, String host, int port, String signingKey,
    int signingLinkId, ClassificationLimit highest, double geoidHeight, List<VehicleConfig> vehicles) {

  /** The link's transport. */
  public enum Transport {
    UDP, TCP
  }

  /** At most this many links and vehicles a link (M1). */
  public static final int MAX_LINKS = 8;
  public static final int MAX_VEHICLES = 8;

  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");
  private static final Pattern KEY_NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");

  public LinkConfig {
    vehicles = List.copyOf(vehicles);
  }

  /**
   * Reads one item of {@code links}.
   *
   * @throws IllegalArgumentException with a problem an admin can act on
   */
  public static LinkConfig from(JsonObject item, SecurityLabel defaultLabel) {
    String id = item.get("id") instanceof JsonString s ? s.value() : "";
    String name = item.get("name") instanceof JsonString s ? s.value() : "";
    if (!NAME.matcher(name).matches() || name.length() > 64) {
      throw new IllegalArgumentException("a link needs a name of lowercase words joined by hyphens, at most 64 characters");
    }
    if (id.isEmpty()) {
      throw new IllegalArgumentException("link " + name + " has no id");
    }
    try {
      boolean enabled = !(item.get("enabled") instanceof JsonBoolean b) || b.value();
      Transport transport = item.get("transport") instanceof JsonString t && t.value().equals("tcp") ? Transport.TCP : Transport.UDP;
      if (!(item.get("listen") instanceof JsonObject at)) {
        throw new IllegalArgumentException("needs its own port (listen)");
      }
      ListenAddress listen = ListenAddress.from(at);
      String host = item.get("host") instanceof JsonString h && !h.value().isBlank() ? h.value() : "127.0.0.1";
      long port = item.get("port") instanceof JsonNumber n ? n.longValueExact() : 14550;
      if (port < 1 || port > 65_535) {
        throw new IllegalArgumentException("needs a controller port from 1 to 65535");
      }
      String key = item.get("signingKey") instanceof JsonString k ? k.value() : "";
      if (!key.isEmpty() && !KEY_NAME.matcher(key).matches()) {
        throw new IllegalArgumentException("its signing key's name has letters, digits, '.', '_' and '-' only, at most 64");
      }
      long linkId = item.get("signingLinkId") instanceof JsonNumber n ? n.longValueExact() : 0;
      if (linkId < 0 || linkId > 255) {
        throw new IllegalArgumentException("needs a signing link id from 0 to 255");
      }
      ClassificationLimit highest = ClassificationLimit.from(item.get("highestClassification"), defaultLabel);
      double geoid = item.get("geoidHeight") instanceof JsonNumber g ? g.doubleValue() : 0;
      List<VehicleConfig> vehicles = new ArrayList<>();
      if (item.get("vehicles") instanceof JsonArray list) {
        for (JsonValue v : list.values()) {
          vehicles.add(VehicleConfig.from(v instanceof JsonObject o ? o : JsonObject.empty(), defaultLabel));
        }
      }
      if (vehicles.size() > MAX_VEHICLES) {
        throw new IllegalArgumentException("has more than " + MAX_VEHICLES + " vehicles");
      }
      return new LinkConfig(id, name, enabled, transport, listen, host, (int) port, key, (int) linkId, highest, geoid, vehicles);
    } catch (IllegalArgumentException | ArithmeticException e) {
      throw new IllegalArgumentException("link " + name + ": " + e.getMessage(), e);
    }
  }

  /** The first system id two vehicles share, or {@code null}. */
  public @Nullable Integer duplicateSystemId() {
    Set<Integer> seen = new HashSet<>();
    for (VehicleConfig v : vehicles) {
      if (!seen.add(v.systemId())) {
        return v.systemId();
      }
    }
    return null;
  }

  /**
   * Whether every address the link uses is a loopback address (the brief, function 21): then it may
   * run without a signing key. Only {@code localhost}, {@code 127.x.x.x} and {@code ::1} are; any other
   * name is not, as a worker looks no name up.
   */
  public boolean onLoopback() {
    return isLoopback(listen.address()) && (transport == Transport.TCP || isLoopback(host));
  }

  private static final Pattern LOOPBACK_V4 = Pattern.compile("127(\\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}");

  static boolean isLoopback(String address) {
    String a = address.strip().toLowerCase(java.util.Locale.ROOT);
    return a.equals("localhost") || a.equals("::1") || a.equals("[::1]") || LOOPBACK_V4.matcher(a).matches();
  }

  /** The parts that the link's task uses: a change of any of them restarts the task. */
  public Object taskSettings() {
    return List.of(name, transport, listen, host, port, signingKey, signingLinkId);
  }

  /** Where the link is, for the status and the task's detail. */
  public String where() {
    String on = listen.address() + ":" + listen.port();
    return transport == Transport.UDP ? "udp from " + on + " to " + host + ":" + port : "tcp on " + on;
  }
}
