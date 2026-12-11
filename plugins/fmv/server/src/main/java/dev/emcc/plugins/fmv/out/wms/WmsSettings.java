package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The plugin-wide {@code wms} settings (brief section 10.5 point 17): the WMS an admin names, the
 * tile grid, the imagery's source and licence, and the name of an access token. The host comes only
 * from {@code url} (ADR-0030); the token itself is never a setting (ADR-0060).
 *
 * @param url the server's address without parameters, or {@code null}
 * @param token the name of an HTTP credential in the server's configuration, or {@code null}
 * @param requestsAtOnce the most tile requests under way at a time, 1 to {@link #MAX_REQUESTS_AT_ONCE}
 *     (M11, the brief's function 46)
 * @param cacheMegabytes the cache's size in MB of 1 048 576 bytes, at least {@link #MIN_CACHE_MEGABYTES}
 *     and with no upper limit (M11, function 48; the owner's APK B)
 */
public record WmsSettings(
    boolean enabled,
    @Nullable String url,
    @Nullable String layer,
    ImagerySet.Crs crs,
    String format,
    int tilePixels,
    double metresPerPixel,
    @Nullable String source,
    @Nullable String licence,
    @Nullable String token,
    int requestsAtOnce,
    long cacheMegabytes) {

  /** The most requests at a time (W2): the SDK's 16 less 4 for GetCapabilities and {@code fmv}'s other calls. */
  public static final int MAX_REQUESTS_AT_ONCE = 12;

  /** The requests at a time when none are set (function 46; O7's fixed 4 before M11). */
  public static final int DEFAULT_REQUESTS_AT_ONCE = 8;

  /** The smallest cache, in MB (function 48). */
  public static final long MIN_CACHE_MEGABYTES = 10;

  /** The cache's size when none is set, in MB (W4: about M10's 9 000 small JPEG tiles). */
  public static final long DEFAULT_CACHE_MEGABYTES = 250;

  /** The settings when there are none: off, EPSG:3006, JPEG, 256 pixels at 1 m, 8 at a time, 250 MB. */
  public static final WmsSettings OFF = new WmsSettings(false, null, null, ImagerySet.Crs.EPSG_3006, "image/jpeg", 256, 1, null, null, null,
      DEFAULT_REQUESTS_AT_ONCE, DEFAULT_CACHE_MEGABYTES);

  private static final Pattern URL = Pattern.compile("https?://[^\\s?#@]+");
  private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

  /**
   * Reads the plugin's settings' {@code wms} object. A value the form would have refused is left
   * out (its default, or none), so a bad entry never fetches from a host it did not name.
   */
  public static WmsSettings from(JsonObject settings) {
    if (!(settings.get("wms") instanceof JsonObject w)) {
      return OFF;
    }
    boolean enabled = w.get("enabled") instanceof JsonBoolean b && b.value();
    String url = url(text(w, "url", 2048));
    String crsText = text(w, "crs", 16);
    ImagerySet.Crs crs = "EPSG:4326".equals(crsText) ? ImagerySet.Crs.EPSG_4326 : "EPSG:3857".equals(crsText) ? ImagerySet.Crs.EPSG_3857 : ImagerySet.Crs.EPSG_3006;
    String format = "image/png".equals(text(w, "format", 16)) ? "image/png" : "image/jpeg";
    int tilePixels = w.get("tilePixels") instanceof JsonNumber n && n.doubleValue() == 512 ? 512 : 256;
    double mpp = w.get("metresPerPixel") instanceof JsonNumber n && n.doubleValue() >= 0.25 && n.doubleValue() <= 10 ? n.doubleValue() : 1;
    String token = text(w, "token", 64);
    if (token != null && !TOKEN.matcher(token).matches()) {
      token = null;
    }
    int atOnce = w.get("requestsAtOnce") instanceof JsonNumber n && whole(n) && n.doubleValue() >= 1 && n.doubleValue() <= MAX_REQUESTS_AT_ONCE
        ? (int) n.doubleValue() : DEFAULT_REQUESTS_AT_ONCE;
    long megabytes = w.get("cacheMegabytes") instanceof JsonNumber n && whole(n) && n.doubleValue() >= MIN_CACHE_MEGABYTES
        ? (long) Math.min(n.doubleValue(), Long.MAX_VALUE / (1024 * 1024)) : DEFAULT_CACHE_MEGABYTES;
    return new WmsSettings(enabled, url, text(w, "layer", 256), crs, format, tilePixels, mpp, text(w, "source", 256), text(w, "licence", 256), token,
        atOnce, megabytes);
  }

  private static boolean whole(JsonNumber n) {
    double d = n.doubleValue();
    return !Double.isInfinite(d) && d == Math.rint(d);
  }

  /**
   * Whether these settings fetch the same tiles from the same source as another's: all but the
   * requests at a time and the cache's size, which apply without the views planning again (function
   * 46: "to the next request"; function 48: "at once").
   */
  public boolean sameSource(WmsSettings o) {
    return withLimits(o.requestsAtOnce, o.cacheMegabytes).equals(o);
  }

  /** These settings with other limits. */
  public WmsSettings withLimits(int atOnce, long megabytes) {
    return new WmsSettings(enabled, url, layer, crs, format, tilePixels, metresPerPixel, source, licence, token, atOnce, megabytes);
  }

  /** The cache's size in bytes (1 MB = 1 048 576 bytes). */
  public long cacheBytes() {
    return cacheMegabytes * 1024 * 1024;
  }

  /**
   * Why nothing is fetched, or {@code null} when tiles are fetched. A source and a licence are not
   * needed (M10's F2, the brief's function 31): the status says when they are not given.
   */
  public @Nullable String whyNotFetching() {
    if (!enabled) {
      return "off";
    }
    if (url == null) {
      return "no server";
    }
    if (layer == null) {
      return "no layer";
    }
    return null;
  }

  /** The source for the status and the Monitor: its name, or {@code source not given}. */
  public String sourceText() {
    return source != null ? source : "source not given";
  }

  /** The licence for the status and the Monitor: its name, or {@code licence not given}. */
  public String licenceText() {
    return licence != null ? licence : "licence not given";
  }

  /** The tile grid these settings give. */
  public WmsGrid grid() {
    return new WmsGrid(crs, tilePixels, metresPerPixel);
  }

  /** The server's host, for the status; empty without a server. */
  public String host() {
    if (url == null) {
      return "";
    }
    String h = URI.create(url).getHost();
    return h == null ? "" : h.toLowerCase(Locale.ROOT);
  }

  /**
   * The url if it is a plain http or https address that {@link URI} takes, with a host and without
   * user information (a password is never a setting; ADR-0060); else {@code null}, so nothing is fetched.
   */
  static @Nullable String url(@Nullable String url) {
    if (url == null || !URL.matcher(url).matches()) {
      return null;
    }
    try {
      URI uri = new URI(url);
      return uri.getHost() == null || uri.getRawUserInfo() != null ? null : url;
    } catch (URISyntaxException e) {
      return null;
    }
  }

  private static @Nullable String text(JsonObject o, String key, int max) {
    if (o.get(key) instanceof JsonString s && !s.value().isBlank() && s.value().length() <= max) {
      return s.value().strip();
    }
    return null;
  }
}
