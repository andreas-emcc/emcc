package dev.emcc.plugins.fmv.klv;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.fmv.out.Pose;
import dev.emcc.plugins.fmv.out.geo.Wgs84;
import dev.emcc.plugins.fmv.out.render.Camera;
import dev.emcc.plugins.fmv.out.render.GroundFallback;
import dev.emcc.plugins.fmv.out.render.Renderer;
import dev.emcc.plugins.fmv.out.terrain.Terrain;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * ST 0601's corner tags (brief section 12 function 43; CR-0059 part 5; criterion 62): which tags,
 * their values against exact ray–ellipsoid points at 62.4° N 17.3° E (latitude ≠ longitude), "N/A
 * (Off-Earth)", and the set's order and checksum, read by walking the set by its BER lengths.
 */
class St0601CornersTest {

  private static final double[][] CORNERS = {{-1, 1}, {1, 1}, {1, -1}, {-1, -1}}; // 1 upper left to 4 lower left

  private static Pose pose(double height, double heading, double depression, double hfov, double vfov) {
    return new Pose("0190d7a2-6c2b-7a10-8000-000000000001", Instant.parse("2026-11-28T10:00:00.040Z"), new Pose.Platform(17.3, 62.4, height, heading, 0, 0, "Hawk 1"),
        new Pose.Pointing(0, depression, 0), hfov, vfov, 1280, 720, 25, null);
  }

  private static byte[] set(Pose pose) {
    Terrain none = new Terrain();
    return St0601Writer.write(pose, Renderer.centre(pose, none, GroundFallback.SEA_LEVEL), Renderer.corners(pose, none, GroundFallback.SEA_LEVEL), "Hawk 1", 1,
        "//NATO");
  }

  /** The set's items in order, {tag, value}, walked by their BER lengths as S9's KlvDump does; the order and the checksum checked. */
  private static List<Object[]> walk(byte[] set) {
    long[] length = St0601.ber(set, 16);
    int at = (int) length[1];
    int end = at + (int) length[0];
    assertThat(end).isEqualTo(set.length);
    List<Object[]> items = new ArrayList<>();
    while (at < end) {
      int tag = set[at++] & 0x7F;
      long[] l = St0601.ber(set, at);
      at = (int) l[1];
      items.add(new Object[] {tag, java.util.Arrays.copyOfRange(set, at, at + (int) l[0])});
      at += (int) l[0];
    }
    assertThat(items.getFirst()[0]).as("tag 2 first").isEqualTo(2);
    assertThat(items.getLast()[0]).as("the checksum last").isEqualTo(1);
    int sum = St0601.checksum(set, 0, set.length - 2);
    assertThat(((set[set.length - 2] & 0xFF) << 8) | (set[set.length - 1] & 0xFF)).as("the checksum checks").isEqualTo(sum);
    List<St0601.Result> read = St0601.read(set);
    assertThat(read).singleElement().satisfies(r -> assertThat(r.dropped()).isNull()); // fmv's own reader skips the corner tags
    return items;
  }

  private static Map<Integer, byte[]> byTag(List<Object[]> items) {
    Map<Integer, byte[]> m = new LinkedHashMap<>();
    for (Object[] i : items) {
      m.put((Integer) i[0], (byte[]) i[1]);
    }
    return m;
  }

  private static long unsigned(byte[] v) {
    long r = 0;
    for (byte b : v) {
      r = (r << 8) | (b & 0xFF);
    }
    return r;
  }

  private static double int32(byte[] v, double range) {
    return (int) unsigned(v) * range / Integer.MAX_VALUE;
  }

  private static double int16(byte[] v) {
    return (short) unsigned(v) * St0601Writer.OFFSET_RANGE / 32767;
  }

  /** Where a corner's ray meets the WGS84 ellipsoid, exactly: {lon, lat}, or null when it misses. */
  private static double @Nullable [] exact(Pose pose, double sx, double sy) {
    Pose.Platform p = pose.platform();
    double[] o = new double[3];
    Wgs84.toEcef(p.lon(), p.lat(), p.height(), o);
    double[] enu = new double[3];
    new Camera(pose).ray(sx, sy, enu);
    double sl = Math.sin(Math.toRadians(p.lon()));
    double cl = Math.cos(Math.toRadians(p.lon()));
    double sp = Math.sin(Math.toRadians(p.lat()));
    double cp = Math.cos(Math.toRadians(p.lat()));
    double[] d = {
      -sl * enu[0] - sp * cl * enu[1] + cp * cl * enu[2], cl * enu[0] - sp * sl * enu[1] + cp * sl * enu[2], cp * enu[1] + sp * enu[2]
    };
    double a2 = Wgs84.A * Wgs84.A;
    double b2 = a2 * (1 - Wgs84.E2);
    double qa = (d[0] * d[0] + d[1] * d[1]) / a2 + d[2] * d[2] / b2;
    double qb = 2 * ((o[0] * d[0] + o[1] * d[1]) / a2 + o[2] * d[2] / b2);
    double qc = (o[0] * o[0] + o[1] * o[1]) / a2 + o[2] * o[2] / b2 - 1;
    double disc = qb * qb - 4 * qa * qc;
    if (disc < 0) {
      return null;
    }
    double t = (-qb - Math.sqrt(disc)) / (2 * qa);
    if (t <= 0) {
      return null;
    }
    double[] geo = new double[3];
    Wgs84.fromEcef(o[0] + t * d[0], o[1] + t * d[1], o[2] + t * d[2], geo);
    return geo;
  }

  private static void within1m(double lon, double lat, double[] truth) {
    double north = (lat - truth[1]) * Math.toRadians(Wgs84.meridianRadius(truth[1]));
    double east = (lon - truth[0]) * Math.toRadians(Wgs84.primeVerticalRadius(truth[1]) * Math.cos(Math.toRadians(truth[1])));
    assertThat(Math.hypot(north, east)).as("metres from the exact point").isLessThan(1.0);
  }

  @Test
  void criterion62ACameraLookingDownGivesTheOffsetCornersWithin1MetreOfTheExactPoints() {
    Pose pose = pose(1000, 30, 90, 20, 11.25);
    Map<Integer, byte[]> items = byTag(walk(set(pose)));
    assertThat(items).containsKeys(26, 27, 28, 29, 30, 31, 32, 33).doesNotContainKeys(82, 83, 84, 85, 86, 87, 88, 89);
    double lat0 = int32(items.get(23), 90);
    double lon0 = int32(items.get(24), 180);
    for (int k = 0; k < 4; k++) {
      double[] truth = exact(pose, CORNERS[k][0], CORNERS[k][1]);
      assertThat(truth).isNotNull();
      within1m(lon0 + int16(items.get(27 + 2 * k)), lat0 + int16(items.get(26 + 2 * k)), truth);
    }
    List<Integer> order = walk(set(pose)).stream().map(i -> (Integer) i[0]).toList();
    assertThat(order.indexOf(26)).as("26 to 33 after 25").isGreaterThan(order.indexOf(25)).isLessThan(order.indexOf(48));
  }

  @Test
  void criterion62AnObliqueViewWithAFarCornerBeyondTheRangeGivesTheFullCornersForAllFour() {
    Pose pose = pose(1000, 90, 15, 40, 22.5); // looking east, the far edge about 15 km out: at 62° N, 0.075° of longitude is about 3.9 km
    Map<Integer, byte[]> items = byTag(walk(set(pose)));
    assertThat(items).containsKeys(82, 83, 84, 85, 86, 87, 88, 89).doesNotContainKeys(26, 27, 28, 29, 30, 31, 32, 33);
    for (int k = 0; k < 4; k++) {
      double[] truth = exact(pose, CORNERS[k][0], CORNERS[k][1]);
      assertThat(truth).isNotNull();
      within1m(int32(items.get(83 + 2 * k), 180), int32(items.get(82 + 2 * k), 90), truth);
    }
    List<Integer> order = walk(set(pose)).stream().map(i -> (Integer) i[0]).toList();
    assertThat(order.indexOf(82)).as("82 to 89 after 65").isGreaterThan(order.indexOf(65));
  }

  @Test
  void criterion62UpperCornersAboveTheHorizonAreOffEarthInTheOffsets() {
    Pose pose = pose(100, 0, 1, 2, 2); // 100 m up, 1° down, 2° high: the top edge level, above the horizon's 0.3° dip
    Map<Integer, byte[]> items = byTag(walk(set(pose)));
    assertThat(items).containsKeys(26, 33).doesNotContainKeys(82, 89);
    for (int tag = 26; tag <= 29; tag++) {
      assertThat(unsigned(items.get(tag))).as("tag %d: N/A (Off-Earth)", tag).isEqualTo(0x8000);
    }
    double lat0 = int32(items.get(23), 90);
    double lon0 = int32(items.get(24), 180);
    for (int k = 2; k < 4; k++) {
      double[] truth = exact(pose, CORNERS[k][0], CORNERS[k][1]);
      assertThat(truth).isNotNull();
      within1m(lon0 + int16(items.get(27 + 2 * k)), lat0 + int16(items.get(26 + 2 * k)), truth);
    }
  }

  @Test
  void criterion62AFrameCentreOffTheEarthGivesTheFullCornersWithThoseThatMeetTheGround() {
    Pose pose = pose(100, 0, 0.2, 4, 4); // the centre ray above the 0.3° dip, the lower edge 2.2° down
    Map<Integer, byte[]> items = byTag(walk(set(pose)));
    assertThat(unsigned(items.get(23))).isEqualTo(St0601Writer.FULL_OFF_EARTH);
    assertThat(items).containsKeys(82, 89).doesNotContainKeys(26, 33);
    for (int tag = 82; tag <= 85; tag++) {
      assertThat(unsigned(items.get(tag))).as("tag %d: N/A (Off-Earth)", tag).isEqualTo(St0601Writer.FULL_OFF_EARTH);
    }
    for (int k = 2; k < 4; k++) {
      double[] truth = exact(pose, CORNERS[k][0], CORNERS[k][1]);
      assertThat(truth).isNotNull();
      within1m(int32(items.get(83 + 2 * k), 180), int32(items.get(82 + 2 * k), 90), truth);
    }
  }

  @Test
  void criterion62AViewWhollyAboveTheHorizonGivesAllFourCornersOffEarth() {
    Map<Integer, byte[]> items = byTag(walk(set(pose(1000, 0, -10, 20, 11.25))));
    assertThat(items).doesNotContainKeys(26, 33);
    for (int tag = 82; tag <= 89; tag++) {
      assertThat(unsigned(items.get(tag))).as("tag %d", tag).isEqualTo(St0601Writer.FULL_OFF_EARTH);
    }
  }

  @Test
  void aSetWithoutCornersStaysAsBefore() {
    Pose pose = pose(1000, 30, 90, 20, 11.25);
    byte[] without = St0601Writer.write(pose, Renderer.centre(pose, new Terrain(), GroundFallback.SEA_LEVEL), "Hawk 1", 1, "//NATO");
    assertThat(byTag(walk(without))).doesNotContainKeys(26, 33, 82, 89);
  }
}
