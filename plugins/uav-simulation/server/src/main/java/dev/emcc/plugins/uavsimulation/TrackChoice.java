package dev.emcc.plugins.uavsimulation;

import dev.emcc.plugins.uavsimulation.pose.Pose;
import dev.emcc.plugins.uavsimulation.pose.View;
import dev.emcc.sdk.geo.Geodesy;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonNumber;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import dev.emcc.sdk.model.Position;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Which tracks a pose carries (brief functions 22 and 23; ADR-0067 point 4; CR-0059 part 3 points 1 to
 * 3), in two steps so that a frame looks at a short list only (part 3 point 6):
 *
 * <ol>
 *   <li>{@link #near}: the tracks of the record within {@link #NEAR_METRES} of the camera on the ground
 *       (the geodesic distance), at most once a {@link #NEAR_EVERY} per camera;
 *   <li>{@link #pick}, per frame: of those, each extrapolated to the frame's time as the platform is,
 *       those in view ({@link View}), not the camera's own platform, nearest first by the straight-line
 *       distance (a ground track at 0 m HAE), at most {@link #MAX_TRACKS}; the rest are counted.
 * </ol>
 */
final class TrackChoice {

  /** A track farther than this from the camera on the ground is not sent, metres. */
  static final double NEAR_METRES = 20_000;

  /** How often each camera's near list is made again, seconds: about the simulator's tick. */
  static final double NEAR_EVERY = 1;

  /** {@code fmv}'s most tracks in a pose ({@code objects}' {@code maxItems}). */
  static final int MAX_TRACKS = 32;

  /** Metres per degree of latitude, a little above the most, for the cheap test before the geodesic one. */
  private static final double METRES_PER_DEGREE = 111_700;

  private TrackChoice() {}

  /**
   * A pose's tracks.
   *
   * @param objects the {@code objects} member, nearest first
   * @param over the tracks in view beyond {@link #MAX_TRACKS}
   */
  record Picked(JsonArray objects, int over) {}

  /** The ids of the record's tracks within {@link #NEAR_METRES} of {@code camera} on the ground. */
  static List<UUID> near(TrackRecord record, Position camera) {
    var near = new ArrayList<UUID>();
    double lat = camera.latitude();
    double cos = Math.cos(Math.toRadians(lat));
    for (TrackRecord.Track t : record.tracks()) {
      Position at = t.fix().position();
      double dLat = Math.abs(at.latitude() - lat) * METRES_PER_DEGREE;
      double dLon = Math.abs(at.longitude() - camera.longitude());
      // The smaller cosine, the shorter parallel: a geodesic bulges poleward, so this never rejects a near track.
      dLon = Math.min(dLon, 360 - dLon) * METRES_PER_DEGREE * Math.min(cos, Math.cos(Math.toRadians(at.latitude())));
      // Far on either axis is far on the ground; the margin covers the ellipsoid.
      if (dLat > NEAR_METRES * 1.01 || dLon > NEAR_METRES * 1.01) {
        continue;
      }
      if (Geodesy.inverse(Position.of(camera.longitude(), lat), Position.of(at.longitude(), at.latitude())).distanceMetres() <= NEAR_METRES) {
        near.add(t.id());
      }
    }
    return near;
  }

  /** The tracks {@code pose} carries, from {@code near}'s ids in {@code record}, not the {@code platform}. */
  static Picked pick(Pose pose, TrackRecord record, List<UUID> near, @Nullable UUID platform) {
    View view = View.of(pose);
    record Candidate(TrackRecord.Track track, Position at, double distance) {}
    var seen = new ArrayList<Candidate>();
    for (UUID id : near) {
      TrackRecord.Track t = id.equals(platform) ? null : record.track(id);
      if (t == null) {
        continue; // the platform, or a track gone since the near list was made
      }
      Position at = t.fix().at(pose.time()).position();
      boolean in;
      double distance;
      if (t.air()) {
        double h = at.altitude() == null ? 0 : at.altitude();
        distance = view.distance(at.longitude(), at.latitude(), h);
        in = view.sees(at.longitude(), at.latitude(), h, t.length());
      } else {
        distance = view.distance(at.longitude(), at.latitude(), 0);
        in = view.seesVertical(at.longitude(), at.latitude(), t.length());
      }
      if (in) {
        seen.add(new Candidate(t, at, distance));
      }
    }
    seen.sort(Comparator.comparingDouble(Candidate::distance));
    var objects = new ArrayList<JsonValue>();
    for (int i = 0; i < Math.min(MAX_TRACKS, seen.size()); i++) {
      Candidate c = seen.get(i);
      objects.add(json(c.track(), c.at()));
    }
    return new Picked(new JsonArray(objects), Math.max(0, seen.size() - MAX_TRACKS));
  }

  /** One {@code objects} item: a ground track as {@code [longitude, latitude]}, an air track with its height. */
  private static JsonObject json(TrackRecord.Track t, Position at) {
    JsonArray position = t.air() && at.altitude() != null
        ? JsonArray.of(JsonNumber.of(at.longitude()), JsonNumber.of(at.latitude()), JsonNumber.of(at.altitude()))
        : JsonArray.of(JsonNumber.of(at.longitude()), JsonNumber.of(at.latitude()));
    return JsonObject.builder()
        .put("id", JsonString.of(t.id().toString()))
        .put("symbol", JsonObject.builder().put("standard", JsonString.of(t.standard())).put("sidc", JsonString.of(t.sidc())).build())
        .put("position", position)
        .put("heading", JsonNumber.of(t.fix().heading()))
        .put("label", JsonObject.builder().put("policy", JsonString.of(t.policy())).put("classification", JsonString.of(t.classification())).build())
        .build();
  }
}
