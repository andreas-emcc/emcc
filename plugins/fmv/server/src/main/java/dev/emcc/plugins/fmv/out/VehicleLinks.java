package dev.emcc.plugins.fmv.out;

import dev.emcc.sdk.json.JsonBoolean;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The vehicles announced on the channel {@code vehicle-video} (M12's F5; brief section 16, functions
 * 62 to 65; ADR-0058 point 2 amended): which vehicles are announced, in the order their first items
 * came, and which of them get a vehicle link. Pure: the {@link OutputWorker} makes and stops the
 * links. Nothing here is stored; after a restart the next item makes a vehicle again.
 */
public final class VehicleLinks {

  /** The declared kind (function 62). */
  public static final String KIND = "fmv.vehicle-video";
  /** The channel's link name (function 63): {@code mavlink} withdraws on {@code fmv/vehicle-video}. */
  public static final String CHANNEL = "vehicle-video";
  /** At most this many vehicle links (L2). */
  public static final int MAX_LINKS = 8;
  /**
   * At most this many vehicles are kept, refused ones included (the owner, 2026-12-19, in PCA-fmv's
   * session: {@code mavlink}'s 8 links of 8 vehicles); items for more are dropped and counted.
   */
  public static final int MAX_KEPT = 64;
  /** A vehicle with no item for this long is dropped (function 64). */
  public static final Duration SILENCE = Duration.ofSeconds(30);

  private static final Pattern SOURCE = Pattern.compile("[a-z][a-z0-9]*(-[a-z0-9]+)*");
  /** A channel's name is at most 128 characters; " (vehicle)" takes 10. */
  private static final int NAME_ROOM = 128 - " (vehicle)".length();

  /**
   * An announced vehicle: its settings id (the item's id), the plugin that announced it (L3: only
   * shown), its name, its port on this machine, and when its last item came.
   */
  public record Vehicle(UUID id, String source, String name, int port, Instant last) {

    /** {@code <vehicle name> (vehicle)}: the link's name in the status, the Monitor and the pose channel. */
    public String displayName() {
      return (name.length() > NAME_ROOM ? name.substring(0, NAME_ROOM) : name) + " (vehicle)";
    }

    /** The link's id among the output links: no admin's link has one with a colon (theirs are UUIDs). */
    public String linkId() {
      return "vehicle:" + id;
    }

    /** The pose channel's link name, {@code vehicle-<vehicle id>}: the same across restarts while the vehicle keeps its id. */
    public String channelLink() {
      return "vehicle-" + id;
    }
  }

  /** A vehicle and why it has no link, or {@code null}: it has one. */
  public record Placed(Vehicle vehicle, @Nullable String refusal) {}

  /** What an item did. */
  public enum Change {
    /** A vehicle came, went, or changed its name or port: the links are placed again. */
    CHANGED,
    /** The same vehicle again: only its time. */
    KEPT,
    /** A withdrawal of a vehicle not kept, or an item for more than {@link #MAX_KEPT} vehicles. */
    NONE
  }

  private final Map<UUID, Vehicle> vehicles = new LinkedHashMap<>();
  private long dropped;

  /**
   * An item of the kind: {@code on} true announces the vehicle (or keeps it, its port and name the
   * newest), false withdraws it (L1).
   *
   * @throws IllegalArgumentException when the payload is not the kind's (ECore checks it at {@code send})
   */
  public Change onItem(UUID id, JsonObject payload, Instant t) {
    if (!(payload.get("source") instanceof JsonString source) || !SOURCE.matcher(source.value()).matches() || source.value().length() > 64) {
      throw new IllegalArgumentException("source is a plugin's id");
    }
    if (!(payload.get("name") instanceof JsonString name) || name.value().isEmpty() || name.value().length() > 128) {
      throw new IllegalArgumentException("name is 1 to 128 characters");
    }
    if (!(payload.get("port") instanceof JsonNumber n) || n.doubleValue() != Math.rint(n.doubleValue()) || n.doubleValue() < 1024 || n.doubleValue() > 65535) {
      throw new IllegalArgumentException("port is a whole number from 1024 to 65535");
    }
    if (!(payload.get("on") instanceof JsonBoolean on)) {
      throw new IllegalArgumentException("on is true or false");
    }
    if (!on.value()) {
      return vehicles.remove(id) != null ? Change.CHANGED : Change.NONE;
    }
    Vehicle before = vehicles.get(id);
    if (before == null && vehicles.size() >= MAX_KEPT) {
      dropped++;
      return Change.NONE;
    }
    Vehicle now = new Vehicle(id, source.value(), name.value(), (int) n.doubleValue(), t);
    vehicles.put(id, now); // a vehicle kept keeps its place in the order
    return before != null && before.name().equals(now.name()) && before.port() == now.port() && before.source().equals(now.source())
        ? Change.KEPT : Change.CHANGED;
  }

  /** Drops the vehicles with no item for {@link #SILENCE} (29 s keeps one); the dropped ones. */
  public List<Vehicle> expire(Instant t) {
    List<Vehicle> gone = new ArrayList<>();
    for (var it = vehicles.values().iterator(); it.hasNext(); ) {
      Vehicle v = it.next();
      if (Duration.between(v.last(), t).compareTo(SILENCE) >= 0) {
        gone.add(v);
        it.remove();
      }
    }
    return gone;
  }

  /**
   * Which vehicles get a link (function 65), in the order their first items came: one whose port an
   * admin's link sends to on this machine ({@code taken}: port to the link's name) or an earlier
   * vehicle link takes is refused, and so is any beyond {@link #MAX_LINKS}. The first link keeps a
   * port.
   */
  public List<Placed> place(Map<Integer, String> taken) {
    Map<Integer, String> used = new HashMap<>(taken);
    List<Placed> placed = new ArrayList<>(vehicles.size());
    int made = 0;
    for (Vehicle v : vehicles.values()) {
      String user = used.get(v.port());
      if (user != null) {
        placed.add(new Placed(v, "port " + v.port() + " in use by " + user));
      } else if (made >= MAX_LINKS) {
        placed.add(new Placed(v, "more than " + MAX_LINKS + " vehicle links"));
      } else {
        made++;
        used.put(v.port(), v.displayName());
        placed.add(new Placed(v, null));
      }
    }
    return placed;
  }

  /** The vehicle kept under {@code id}, or {@code null}. */
  public @Nullable Vehicle get(UUID id) {
    return vehicles.get(id);
  }

  /** The vehicles kept. */
  public int size() {
    return vehicles.size();
  }

  /** The items dropped for vehicles beyond {@link #MAX_KEPT}. */
  public long dropped() {
    return dropped;
  }
}
