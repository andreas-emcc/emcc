package dev.emcc.plugins.terrain;

import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The {@code wms} setting (M12, function 14): where the heights are fetched from, in what form, and how.
 * ECore validates the object against the manifest's schema before it reaches the plugin; a value that
 * is still unusable (a test, or a schema that changed) is replaced by the nearest allowed one, so the
 * plugin never fails on one. The host comes from {@link #url} only (ADR-0030).
 *
 * @param enabled whether tiles are fetched; off, the tiles already kept are still used
 * @param url the server's address, {@code http} or {@code https}, or empty
 * @param version {@code 1.3.0} or {@code 1.1.1}
 * @param layer the layer's name, or empty
 * @param crsCodes EPSG codes in order of preference (1 to 8, no duplicates)
 * @param token the name of an HTTP credential (ADR-0060), or empty
 * @param source what the data is, for the Monitor (at most 256 characters)
 * @param licence the data's licence, for the Monitor (at most 256 characters)
 * @param bigEndian the byte order of the answers
 * @param noData the layer's no-data value
 * @param metresPerPost the finest level's spacing, whole metres, 1 to 1 000
 * @param requestsAtOnce 1 to 8
 * @param timeoutSeconds one call to the server, 1 to 20
 * @param cacheMegabytes the plugin cache's size, at least 10
 */
record WmsSettings(
    boolean enabled, String url, String version, String layer, List<String> crsCodes, String token, String source, String licence, boolean bigEndian, double noData,
    int metresPerPost, int requestsAtOnce, int timeoutSeconds, long cacheMegabytes) {

  static final String V130 = "1.3.0";
  static final String V111 = "1.1.1";
  static final List<String> DEFAULT_CRS = List.of("EPSG:4326", "EPSG:3006");
  private static final Pattern CODE = Pattern.compile("EPSG:[0-9]{1,9}");
  private static final Pattern URL = Pattern.compile("https?://[^\\s?#@\"<>\\\\^`{|}]+");

  WmsSettings {
    crsCodes = List.copyOf(crsCodes);
  }

  /** The settings of an object that holds no {@code wms}: off, with the defaults. */
  static WmsSettings defaults() {
    return read(JsonObject.empty());
  }

  /** The {@code wms} member of the plugin's settings, or the defaults. */
  static WmsSettings read(JsonObject settings) {
    JsonValue member = settings.get("wms");
    JsonObject wms = member instanceof JsonObject o ? o : JsonObject.empty();
    String url = text(wms, "url", "", 2048);
    if (!url.isEmpty() && !usable(url)) {
      url = "";
    }
    String version = text(wms, "version", V130, 8);
    if (!version.equals(V130) && !version.equals(V111)) {
      version = V130;
    }
    return new WmsSettings(
        wms.get("enabled") instanceof JsonBoolean b && b.value(),
        url,
        version,
        text(wms, "layer", "", 256),
        codes(wms.get("crsCodes")),
        text(wms, "token", "", 64),
        text(wms, "source", "", 256),
        text(wms, "licence", "", 256),
        !text(wms, "byteOrder", "big", 8).equals("little"),
        number(wms, "noData", -9999, -1e9, 1e9),
        (int) Math.rint(number(wms, "metresPerPost", 10, 1, 1000)),
        (int) Math.rint(number(wms, "requestsAtOnce", 4, 1, 8)),
        (int) Math.rint(number(wms, "timeoutSeconds", 8, 1, 20)),
        (long) Math.max(10, number(wms, "cacheMegabytes", 512, 10, 1e7)));
  }

  /** Whether an address can be used: the pattern, and a URI the JDK parses with a host (a stray `%` or bracket does not parse). */
  private static boolean usable(String url) {
    if (!URL.matcher(url).matches()) {
      return false;
    }
    try {
      return URI.create(url).getHost() != null;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** The host of {@link #url}, with its port when it has one: what a kept tile is tied to (function 14); empty without a url. */
  String host() {
    if (url.isEmpty()) {
      return "";
    }
    try {
      URI uri = URI.create(url);
      String host = uri.getHost();
      if (host == null) {
        return "";
      }
      return (host + (uri.getPort() >= 0 ? ":" + uri.getPort() : "")).toLowerCase(Locale.ROOT);
    } catch (IllegalArgumentException e) {
      return "";
    }
  }

  /** Whether the server can be asked at all: a url and a layer are set. */
  boolean configured() {
    return !url.isEmpty() && !layer.isEmpty();
  }

  /** What a change of the other settings does to the server's capabilities: the same question, so the same answer. */
  boolean sameServerAs(WmsSettings other) {
    return url.equals(other.url) && version.equals(other.version) && layer.equals(other.layer) && crsCodes.equals(other.crsCodes) && token.equals(other.token);
  }

  /** Whether tiles kept under {@code other} may be used under these: the same host, layer, byte order and no-data value. */
  boolean sameDataAs(WmsSettings other) {
    return host().equals(other.host()) && layer.equals(other.layer) && bigEndian == other.bigEndian && noData == other.noData;
  }

  /** The finest level's spacing and each coarser one, doubled, up to 1 000 m (ADR-0070 point 4). */
  List<Integer> levels() {
    List<Integer> out = new ArrayList<>();
    for (long m = metresPerPost; m <= 1000; m *= 2) {
      out.add((int) m);
    }
    return out;
  }

  private static String text(JsonObject o, String name, String fallback, int max) {
    JsonValue v = o.get(name);
    if (!(v instanceof JsonString s)) {
      return fallback;
    }
    String t = s.value().strip();
    return t.length() > max ? t.substring(0, max) : t;
  }

  private static double number(JsonObject o, String name, double fallback, double min, double max) {
    if (!(o.get(name) instanceof JsonNumber n) || Double.isNaN(n.doubleValue())) {
      return fallback;
    }
    return Math.max(min, Math.min(max, n.doubleValue()));
  }

  private static List<String> codes(@Nullable JsonValue value) {
    List<String> out = new ArrayList<>();
    if (value instanceof JsonArray array) {
      for (JsonValue item : array.values()) {
        if (item instanceof JsonString s) {
          String code = s.value().strip().toUpperCase(Locale.ROOT);
          if (CODE.matcher(code).matches() && !out.contains(code) && out.size() < 8) {
            out.add(code);
          }
        }
      }
    }
    return out.isEmpty() ? DEFAULT_CRS : out;
  }
}
