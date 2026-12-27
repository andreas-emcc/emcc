package dev.emcc.plugins.mavlink.vehicle;

import dev.emcc.plugins.mavlink.link.LinkConfig;
import dev.emcc.plugins.mavlink.link.VehicleConfig;
import dev.emcc.sdk.PluginContext;
import dev.emcc.sdk.channel.ChannelId;
import dev.emcc.sdk.channel.DeclaredItem;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.SecurityLabel;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A vehicle's video link announced to {@code fmv} (the brief, section 10, functions 31 to 33; M12's
 * M2): which vehicles are announced, and the items of the kind {@code fmv.vehicle-video} whose
 * schema is {@code fmv}'s. Pure: the link worker sends them.
 */
public final class Video {

  /** {@code fmv}'s declared kind (its brief, section 16 function 62). */
  static final String KIND = "fmv.vehicle-video";
  /** The payload's {@code source}: this plugin. */
  static final String SOURCE = "mavlink";
  /** The kind's lowest port (its schema). */
  static final int MIN_PORT = 1024;
  static final int MAX_PORT = 65535;
  /**
   * The channel {@code fmv} offers for the kind (its brief, section 16 function 63). Used only by
   * the plugin's {@code stop}, which must withdraw before the workers go and has no channel list
   * of its own; the link workers send to every channel {@code watch} lists that takes the kind.
   */
  static final ChannelId FMV_CHANNEL = new ChannelId("fmv", "vehicle-video");

  private static final Pattern BARE_PORT = Pattern.compile("[0-9]+");
  /** {@code [scheme://]host:port[/…]}: the host and the port of an address. */
  private static final Pattern HOST_PORT = Pattern.compile("(?:[A-Za-z][A-Za-z0-9+.-]*://)?([^/:?#\\[\\]@]+):([0-9]+)(?:[/?#].*)?");
  private static final Set<String> HERE = Set.of("0.0.0.0", "127.0.0.1", "localhost");

  private Video() {}

  /** Where a vehicle's video goes: a port on this machine, or why it is not announced. */
  sealed interface Target permits Port, NotAnnounced {}

  record Port(int port) implements Target {}

  record NotAnnounced(String why) implements Target {}

  /** What was announced for a vehicle, so a change of name, port or label is sent at once. */
  record Announced(UUID id, String name, int port, SecurityLabel label) {}

  /** Function 31: whether a vehicle is announced, and at which port. */
  static Target of(VehicleConfig v) {
    if (!v.camera()) {
      return new NotAnnounced("camera off");
    }
    String uri = v.videoUri().strip();
    if (uri.isEmpty()) {
      return new NotAnnounced("no videoUri");
    }
    String port;
    if (BARE_PORT.matcher(uri).matches()) {
      port = uri;
    } else {
      Matcher m = HOST_PORT.matcher(uri);
      if (!m.matches()) {
        return new NotAnnounced("no port in videoUri");
      }
      if (!HERE.contains(m.group(1).toLowerCase(Locale.ROOT))) {
        return new NotAnnounced("another host: " + m.group(1));
      }
      port = m.group(2);
    }
    int n;
    try {
      n = Integer.parseInt(port);
    } catch (NumberFormatException e) {
      return new NotAnnounced("not a port: " + port);
    }
    if (n > MAX_PORT) {
      return new NotAnnounced("not a port: " + n);
    }
    if (n < MIN_PORT) {
      return new NotAnnounced("video port " + n + " below " + MIN_PORT + ": not announced");
    }
    return new Port(n);
  }

  /** The vehicle's settings id as the item's id, or {@code null} when it is not a UUID (ECore always fills one). */
  static @Nullable UUID idOf(VehicleConfig v) {
    try {
      return UUID.fromString(v.id());
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** Function 32's item: announced ({@code on}) or withdrawn. */
  static DeclaredItem item(Announced a, boolean on) {
    JsonObject payload = JsonObject.builder()
        .put("source", JsonString.of(SOURCE))
        .put("name", JsonString.of(a.name()))
        .put("port", JsonNumber.of(a.port()))
        .put("on", JsonBoolean.of(on))
        .build();
    return new DeclaredItem(KIND, a.id(), a.label(), payload);
  }

  /** The vehicle's detail in its link's task (function 33). */
  static String detail(Target t, boolean channel) {
    return switch (t) {
      case Port p -> channel ? "announced to fmv at 127.0.0.1:" + p.port() : "not announced (no fmv channel)";
      case NotAnnounced n -> n.why().endsWith(": not announced") ? n.why() : "not announced (" + n.why() + ")";
    };
  }

  /**
   * The plugin's {@code stop} (function 32's withdrawal): every vehicle of an enabled link that is
   * announced is withdrawn on {@code fmv}'s channel, while it is still there. Read from the
   * settings, so it needs no worker. A refusal or a closed channel is no failure: {@code fmv}
   * stops the link 30 s after the last announcement anyway.
   */
  public static void withdrawAll(PluginContext context) {
    if (!(context.settings().get("links") instanceof JsonArray links)) {
      return;
    }
    for (JsonValue item : links.values()) {
      LinkConfig link;
      try {
        link = LinkConfig.from(item instanceof JsonObject o ? o : JsonObject.empty(), context.defaultLabel());
      } catch (IllegalArgumentException e) {
        continue;
      }
      if (!link.enabled()) {
        continue;
      }
      for (VehicleConfig v : link.vehicles()) {
        UUID id = idOf(v);
        if (id != null && of(v) instanceof Port p) {
          try {
            context.channels().send(FMV_CHANNEL, item(new Announced(id, v.name(), p.port(), v.label()), false));
          } catch (IllegalArgumentException | IllegalStateException e) {
            // refused, or the channels are gone: fmv's 30 s end the link
          }
        }
      }
    }
  }
}
