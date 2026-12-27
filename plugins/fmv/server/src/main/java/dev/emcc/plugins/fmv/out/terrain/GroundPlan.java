package dev.emcc.plugins.fmv.out.terrain;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.service.ServiceData;
import dev.emcc.sdk.service.ServiceFailure;
import dev.emcc.sdk.service.ServiceResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * One output link's ground from {@code terrain.heights} (brief section 14, function 51), the worker's
 * side: which tiles it wants, which it asks and when, and which the link's compute task holds. Pure
 * state, no SDK calls: the worker sends the {@link Ask}s and hands each result to {@link #onResult}.
 *
 * <ul>
 *   <li><b>The fine tiles</b> ({@link GroundGrid#FINE}): those within {@link #FINE_RADIUS_METRES} of
 *       where the camera looks, the one nearest the point ahead first, then by distance from it;
 *       planned again when that point has moved {@link #FINE_MOVE_METRES}, as the WMS round is.
 *   <li><b>The coarse ring</b> ({@link GroundGrid#COARSE}; the owner's GQ1 B): every tile that meets
 *       the circle of {@link #COARSE_RADIUS_METRES} round the camera, nearest first (10 to 16 at
 *       62° N: the owner's AWB, 2026-12-19, in place of the brief's "at most 9");
 *       planned again when the camera has moved {@link #COARSE_MOVE_METRES} (O6). Asked after the
 *       fine ones.
 *   <li><b>Asking:</b> at most {@link #MAX_OUTSTANDING} at a time, each with {@link #TIMEOUT}.
 *   <li><b>Held:</b> at most {@link #MAX_HELD} tiles, the least recently used going first, never one
 *       of a current plan (so the coarse ring's current tiles are never dropped for fine ones).
 *   <li><b>The failures</b> (G8): {@code TIMEOUT} and {@code BUSY} asked again after {@link #AGAIN};
 *       {@code NO_PROVIDER} and {@code STOPPED} too, but only while the service is up ({@code
 *       watch}'s {@code Up}; a provider whose worker restarted stays up); {@code REFUSED} not until the
 *       next plan; the build faults ({@code INVALID_REQUEST}, {@code INVALID_ANSWER}, {@code
 *       NOT_DECLARED}, {@code VERSION}, and an answer of the wrong size, {@code bad answer}) not until
 *       {@link #unblock()}: {@code watch} reports the service again, or the settings change.
 *   <li><b>{@code incomplete}:</b> the grid is held and drawn at once, and asked again after {@link
 *       #AGAIN} while it is wanted, until an answer is complete.
 * </ul>
 */
public final class GroundPlan {

  /** The service's id (ADR-0070 point 9). */
  public static final String SERVICE = "terrain.heights";

  public static final double FINE_RADIUS_METRES = 2_000;
  public static final double FINE_MOVE_METRES = 500;
  public static final double COARSE_RADIUS_METRES = 10_000;
  public static final double COARSE_MOVE_METRES = 5_000;

  /** Asks outstanding at a time, per link (G8). */
  public static final int MAX_OUTSTANDING = 4;

  /** Tiles held per link, fine and coarse together (G9: about 16 MiB). */
  public static final int MAX_HELD = 256;

  /** An ask's timeout (G8). */
  public static final Duration TIMEOUT = Duration.ofSeconds(5);

  /** A tile is asked again this long after a timeout, a busy provider or an incomplete answer. */
  public static final Duration AGAIN = Duration.ofSeconds(1);

  /** The most characters of {@code terrain}'s refusal the status shows. */
  public static final int MAX_REASON = 120;

  /** An ask to send: its id comes back with its result. */
  public record Ask(long id, TileKey key, ServiceData request) {}

  /**
   * An answer to give the compute task, and the tiles it drops to keep {@link #MAX_HELD}.
   *
   * @param posts the answer's bytes, {@link GroundTile#BYTES} long
   */
  public record Taken(TileKey key, Bytes posts, List<TileKey> dropped) {}

  private record Held(boolean incomplete, @Nullable Double spacingMetres) {}

  private List<TileKey> fine = List.of();
  private List<TileKey> coarse = List.of();
  private final Set<TileKey> planned = new HashSet<>();
  private double fineLon = Double.NaN;
  private double fineLat = Double.NaN;
  private double coarseLon = Double.NaN;
  private double coarseLat = Double.NaN;
  /** The tiles the task holds, the least recently used first: used is planned, or answered. */
  private final LinkedHashMap<TileKey, Held> held = new LinkedHashMap<>();
  private final Map<Long, TileKey> outstanding = new LinkedHashMap<>();
  private final Map<TileKey, Instant> notBefore = new HashMap<>();
  private final Set<TileKey> refused = new HashSet<>();
  private final Set<TileKey> faulted = new HashSet<>();
  private long nextAsk;
  private @Nullable String refusal;
  private @Nullable String fault;

  // counts
  private long asks;
  private long incomplete;
  private long badAnswers;
  private final EnumMap<ServiceFailure, Long> failures = new EnumMap<>(ServiceFailure.class);

  /**
   * Plans again where needed: the fine tiles when the view point has moved {@link #FINE_MOVE_METRES}
   * (or none are planned), the coarse ring when the camera has moved {@link #COARSE_MOVE_METRES}.
   * A plan lets the refusals of its grid be asked again. Longitude, latitude, degrees.
   *
   * @return whether either grid was planned again
   */
  public boolean aim(double viewLon, double viewLat, double aheadLon, double aheadLat, double cameraLon, double cameraLat) {
    boolean again = false;
    if (Double.isNaN(fineLon) || metres(fineLon, fineLat, viewLon, viewLat) >= FINE_MOVE_METRES) {
      fineLon = viewLon;
      fineLat = viewLat;
      fine = tiles(GroundGrid.FINE, viewLon, viewLat, FINE_RADIUS_METRES, aheadLon, aheadLat);
      refused.removeIf(k -> k.grid() == GroundGrid.FINE);
      fine.forEach(this::touch);
      again = true;
    }
    if (Double.isNaN(coarseLon) || metres(coarseLon, coarseLat, cameraLon, cameraLat) >= COARSE_MOVE_METRES) {
      coarseLon = cameraLon;
      coarseLat = cameraLat;
      coarse = tiles(GroundGrid.COARSE, cameraLon, cameraLat, COARSE_RADIUS_METRES, cameraLon, cameraLat);
      refused.removeIf(k -> k.grid() == GroundGrid.COARSE);
      coarse.forEach(this::touch);
      again = true;
    }
    if (again) {
      planned.clear();
      planned.addAll(fine);
      planned.addAll(coarse);
      if (refused.isEmpty()) {
        refusal = null;
      }
    }
    return again;
  }

  /**
   * The asks to send now: the fine plan's, then the coarse ring's, those neither held complete,
   * outstanding nor held back, up to {@link #MAX_OUTSTANDING} outstanding.
   *
   * @param up whether {@code watch} last said the service is up; nothing is asked while it is down
   */
  public List<Ask> next(Instant now, boolean up) {
    if (!up || outstanding.size() >= MAX_OUTSTANDING) {
      return List.of();
    }
    Set<TileKey> asked = new HashSet<>(outstanding.values());
    List<Ask> out = new ArrayList<>();
    for (List<TileKey> plan : List.of(fine, coarse)) {
      for (TileKey k : plan) {
        if (outstanding.size() >= MAX_OUTSTANDING) {
          return out;
        }
        Held h = held.get(k);
        Instant t = notBefore.get(k);
        if (asked.contains(k) || h != null && !h.incomplete() || refused.contains(k) || faulted.contains(k) || t != null && now.isBefore(t)) {
          continue;
        }
        notBefore.remove(k);
        long id = nextAsk++;
        outstanding.put(id, k);
        asks++;
        out.add(new Ask(id, k, ServiceData.of(request(k))));
      }
    }
    return out;
  }

  /** The request of a tile: its box and 128 × 128 posts. */
  public static JsonObject request(TileKey k) {
    return JsonObject.builder()
        .put("west", JsonNumber.of(k.west()))
        .put("south", JsonNumber.of(k.south()))
        .put("east", JsonNumber.of(k.east()))
        .put("north", JsonNumber.of(k.north()))
        .put("columns", JsonNumber.of(GroundGrid.POSTS))
        .put("rows", JsonNumber.of(GroundGrid.POSTS))
        .build();
  }

  /**
   * An ask's result. An answer of a tile still planned is held and returned for the task; one of a
   * tile no longer wanted, or of an ask from before {@link #reset()}, is dropped.
   */
  public @Nullable Taken onResult(long id, ServiceResult result, Instant now) {
    TileKey k = outstanding.remove(id);
    if (k == null) {
      return null;
    }
    switch (result) {
      case ServiceResult.Answered a -> {
        JsonObject json = a.answer().json();
        Bytes bytes = a.answer().bytes();
        if (bytes.size() != GroundTile.BYTES || !posts(json, "columns") || !posts(json, "rows")) {
          badAnswers++;
          faulted.add(k);
          fault = "bad answer: " + bytes.size() + " bytes, not " + GroundTile.BYTES;
          return null;
        }
        boolean partial = json.has("incomplete") && json.getBoolean("incomplete");
        if (partial) {
          incomplete++;
        }
        if (!planned.contains(k)) {
          return null; // no longer wanted
        }
        held.remove(k); // used: the most recent
        held.put(k, new Held(partial, json.get("spacingMetres") instanceof JsonNumber n ? n.doubleValue() : null));
        if (partial) {
          notBefore.put(k, now.plus(AGAIN));
        } else {
          notBefore.remove(k);
        }
        return new Taken(k, bytes, evict());
      }
      case ServiceResult.Failed f -> {
        failures.merge(f.reason(), 1L, Long::sum);
        if (!planned.contains(k)) {
          return null; // no longer wanted: counted, and nothing held back or shown for it
        }
        switch (f.reason()) {
          case TIMEOUT, BUSY, NO_PROVIDER, STOPPED -> notBefore.put(k, now.plus(AGAIN));
          case REFUSED -> {
            refused.add(k);
            refusal = f.detail().length() > MAX_REASON ? f.detail().substring(0, MAX_REASON) : f.detail();
          }
          default -> { // INVALID_REQUEST, INVALID_ANSWER, NOT_DECLARED, VERSION, or a later reason: a fault of a build
            faulted.add(k);
            fault = f.reason().name() + (f.detail().isEmpty() ? "" : ": " + f.detail());
          }
        }
        return null;
      }
    }
  }

  private static boolean posts(JsonObject json, String name) {
    JsonValue v = json.get(name);
    return v instanceof JsonNumber n && n.doubleValue() == GroundGrid.POSTS;
  }

  /** A held tile planned again: the most recently used. */
  private void touch(TileKey k) {
    Held h = held.remove(k);
    if (h != null) {
      held.put(k, h);
    }
  }

  /** Drops the least recently used tiles beyond {@link #MAX_HELD}, never one of a current plan. */
  private List<TileKey> evict() {
    if (held.size() <= MAX_HELD) {
      return List.of();
    }
    List<TileKey> dropped = new ArrayList<>();
    for (Iterator<TileKey> it = held.keySet().iterator(); it.hasNext() && held.size() > MAX_HELD; ) {
      TileKey k = it.next();
      if (!planned.contains(k)) {
        it.remove();
        notBefore.remove(k);
        dropped.add(k);
      }
    }
    return dropped;
  }

  /**
   * The link's compute task stopped or started clean: it holds nothing, and nothing is planned until
   * the next pose. Asks outstanding stay counted until their results come.
   */
  public void reset() {
    held.clear();
    fine = List.of();
    coarse = List.of();
    planned.clear();
    fineLon = Double.NaN;
    fineLat = Double.NaN;
    coarseLon = Double.NaN;
    coarseLat = Double.NaN;
    notBefore.clear();
    refused.clear();
    refusal = null;
  }

  /**
   * The service went down: the task drops every tile, so the ground is flat until it is up again
   * and the plan's tiles are asked again (criterion 86). Returns the tiles to drop.
   */
  public List<TileKey> dropAll() {
    List<TileKey> all = new ArrayList<>(held.keySet());
    held.clear();
    notBefore.clear();
    return all;
  }

  /** {@code watch} reports the service again, or the settings changed: the faulted tiles may be asked again. */
  public void unblock() {
    faulted.clear();
    fault = null;
  }

  // ------------------------------------------------------------------- the status

  /** Asks outstanding and no tile held yet. */
  public boolean waiting() {
    return !outstanding.isEmpty() && held.isEmpty();
  }

  public int held() {
    return held.size();
  }

  public int outstanding() {
    return outstanding.size();
  }

  public List<TileKey> finePlan() {
    return fine;
  }

  public List<TileKey> coarsePlan() {
    return coarse;
  }

  /** The finest {@code spacingMetres} of the tiles held, or {@code null} if none gave one. */
  public @Nullable Double finestSpacing() {
    Double finest = null;
    for (Held h : held.values()) {
      Double s = h.spacingMetres();
      if (s != null && (finest == null || s < finest)) {
        finest = s;
      }
    }
    return finest;
  }

  public long asks() {
    return asks;
  }

  public long incomplete() {
    return incomplete;
  }

  public long badAnswers() {
    return badAnswers;
  }

  /** The failures by reason, in {@link ServiceFailure}'s order. */
  public Map<ServiceFailure, Long> failures() {
    return new EnumMap<>(failures);
  }

  /** {@code terrain}'s last refusal while a refused tile waits for the next plan, at most {@link #MAX_REASON} characters. */
  public @Nullable String refusal() {
    return refusal;
  }

  /** The last fault of a build while a tile waits for {@link #unblock()}. */
  public @Nullable String fault() {
    return fault;
  }

  // ------------------------------------------------------------------- the tiles round a point

  /**
   * The grid's tiles in range whose box lies within {@code radius} metres of a point, the one nearest
   * {@code (firstLon, firstLat)} first, then by distance from it (ties by their centres').
   */
  static List<TileKey> tiles(GroundGrid grid, double lon, double lat, double radius, double firstLon, double firstLat) {
    double dLat = radius / GroundGrid.METRES_PER_DEGREE;
    double dLon = radius / (GroundGrid.METRES_PER_DEGREE * Math.max(0.01, Math.cos(Math.toRadians(lat))));
    List<TileKey> out = new ArrayList<>();
    for (int r = grid.row(lat - dLat); r <= grid.row(lat + dLat); r++) {
      for (int c = grid.column(lon - dLon); c <= grid.column(lon + dLon); c++) {
        TileKey k = new TileKey(grid, c, r);
        if (k.inRange() && boxMetres(k, lon, lat) <= radius) {
          out.add(k);
        }
      }
    }
    out.sort(Comparator.<TileKey>comparingDouble(k -> boxMetres(k, firstLon, firstLat))
        .thenComparingDouble(k -> metres(firstLon, firstLat, (k.west() + k.east()) / 2, (k.south() + k.north()) / 2)));
    return List.copyOf(out);
  }

  /** The distance from a point to a tile's box, metres; 0 inside it. */
  static double boxMetres(TileKey k, double lon, double lat) {
    double x = Math.max(0, Math.max(k.west() - lon, lon - k.east())) * GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians(lat));
    double y = Math.max(0, Math.max(k.south() - lat, lat - k.north())) * GroundGrid.METRES_PER_DEGREE;
    return Math.hypot(x, y);
  }

  static double metres(double lon1, double lat1, double lon2, double lat2) {
    double x = (lon2 - lon1) * GroundGrid.METRES_PER_DEGREE * Math.cos(Math.toRadians((lat1 + lat2) / 2));
    double y = (lat2 - lat1) * GroundGrid.METRES_PER_DEGREE;
    return Math.hypot(x, y);
  }
}
