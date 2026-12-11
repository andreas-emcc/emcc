package dev.emcc.plugins.fmv.out.wms;

import dev.emcc.plugins.fmv.out.geo.WebMercator;
import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One output link's WMS tiles (brief section 10.5 point 17; the owner's 2026-11-17 answer): the
 * grid tiles within {@link #RADIUS_METRES} of where the camera looks, nearest where it will look
 * when they come first (owner, 2026-11-26), that the
 * link's imagery set does not cover, within a budget of pixels; planned again when that point has
 * moved {@link #MOVE_METRES}. Pure: the worker fetches what {@link #aim} adds and drops what it drops.
 */
public final class WmsView {

  /** The round of WMS tiles round the view's centre (owner, 2026-11-17). */
  public static final double RADIUS_METRES = 2_000;

  /** How far the view's centre moves before the round is planned again (owner, 2026-11-17). */
  public static final double MOVE_METRES = 500;

  /**
   * What one plan adds and drops, and every tile it wants in the order to fetch them: nearest the
   * point ahead first (owner, 2026-11-26: fetch ahead of the camera).
   */
  public record Plan(List<WmsGrid.Tile> add, List<WmsGrid.Tile> drop, List<WmsGrid.Tile> order) {}

  private final WmsGrid grid;
  private final Map<String, WmsGrid.Tile> wanted = new LinkedHashMap<>();
  private double aimLon = Double.NaN;
  private double aimLat = Double.NaN;
  private int overCap;
  private boolean outside;

  public WmsView(WmsGrid grid) {
    this.grid = grid;
  }

  public WmsGrid grid() {
    return grid;
  }

  /** Whether the view's centre has moved far enough to plan again, or nothing is planned yet. */
  public boolean shouldAim(double lonDeg, double latDeg) {
    return Double.isNaN(aimLon) || distance(aimLon, aimLat, lonDeg, latDeg) >= MOVE_METRES;
  }

  /** Whether the link wants a tile now. */
  public boolean wants(String key) {
    return wanted.containsKey(key);
  }

  /** The tiles the link wants now. */
  public Collection<WmsGrid.Tile> wanted() {
    return List.copyOf(wanted.values());
  }

  /** The tiles of the last plan that the budget left out. */
  public int overCap() {
    return overCap;
  }

  /**
   * Whether the last plan's centre is beyond EPSG:3857's edge, 85.05112878° north or south (M11,
   * function 47): nothing is fetched, and the WMS line says {@code not fetching (outside EPSG:3857)}.
   */
  public boolean outside() {
    return outside;
  }

  /**
   * Plans the round about a view's centre.
   *
   * @param folder the link's imagery set, whose tiles need no WMS tile, or {@code null}
   * @param budgetPixels the most luma pixels the WMS tiles may take
   */
  public Plan aim(double lonDeg, double latDeg, @Nullable ImagerySet folder, long budgetPixels) {
    return aim(lonDeg, latDeg, lonDeg, latDeg, folder, budgetPixels);
  }

  /**
   * Plans the round about a view's centre, nearest the point where the view will be first ({@code
   * aheadLon}, {@code aheadLat}; owner, 2026-11-26: a server slower than the camera then delivers the
   * tiles where the picture is when they come). The round, and so what is kept, is the same.
   */
  public Plan aim(double lonDeg, double latDeg, double aheadLon, double aheadLat, @Nullable ImagerySet folder, long budgetPixels) {
    aimLon = lonDeg;
    aimLat = latDeg;
    outside = grid.webMercator() && !WebMercator.inside(latDeg);
    WmsGrid round = outside ? grid : grid.at(latDeg); // EPSG:3857: the level of this round's latitude, one level a round (function 47, W6)
    double[] xy = new double[2];
    round.project(lonDeg, latDeg, xy);
    double[] ahead = new double[2];
    round.project(aheadLon, aheadLat, ahead);
    double cos = Math.max(0.01, Math.cos(Math.toRadians(latDeg)));
    double rx = switch (round.crs()) {
      case EPSG_3006 -> RADIUS_METRES;
      case EPSG_4326 -> RADIUS_METRES / (WmsGrid.METRES_PER_DEGREE * cos);
      case EPSG_3857 -> RADIUS_METRES / cos; // the projection's metres grow by 1 / cos φ on both axes
    };
    double ry = switch (round.crs()) {
      case EPSG_3006 -> RADIUS_METRES;
      case EPSG_4326 -> RADIUS_METRES / WmsGrid.METRES_PER_DEGREE;
      case EPSG_3857 -> RADIUS_METRES / cos;
    };
    Coverage coverage = new Coverage(folder, lonDeg, latDeg);
    record Near(WmsGrid.Tile tile, double d, double fromAhead) {}
    List<Near> near = new ArrayList<>();
    int last = round.count() - 1;
    int r0 = outside ? 0 : Math.max(0, Math.min(round.row(xy[1] - ry), round.row(xy[1] + ry)));
    int r1 = outside ? -1 : Math.min(last, Math.max(round.row(xy[1] - ry), round.row(xy[1] + ry))); // EPSG:3857's rows count downwards
    for (int r = r0; r <= r1; r++) {
      for (int c = Math.max(0, round.column(xy[0] - rx)); c <= Math.min(last, round.column(xy[0] + rx)); c++) {
        WmsGrid.Tile t = round.tile(c, r);
        ImagerySet.TileSpec s = t.spec();
        double dx = Math.max(0, Math.max(s.minX() - xy[0], xy[0] - s.maxX())) / rx;
        double dy = Math.max(0, Math.max(s.minY() - xy[1], xy[1] - s.maxY())) / ry;
        double d = Math.hypot(dx, dy);
        if (d <= 1 && !coverage.coversTile(s)) {
          double ax = Math.max(0, Math.max(s.minX() - ahead[0], ahead[0] - s.maxX())) / rx;
          double ay = Math.max(0, Math.max(s.minY() - ahead[1], ahead[1] - s.maxY())) / ry;
          near.add(new Near(t, d, Math.hypot(ax, ay)));
        }
      }
    }
    near.sort(Comparator.comparingDouble(Near::d).thenComparing(n -> n.tile().key())); // the cap keeps those nearest the view now
    long each = (long) round.tilePixels() * round.tilePixels();
    List<Near> kept = new ArrayList<>();
    long pixels = 0;
    overCap = 0;
    for (Near n : near) {
      if (pixels + each > budgetPixels) {
        overCap++;
        continue;
      }
      pixels += each;
      kept.add(n);
    }
    kept.sort(Comparator.comparingDouble(Near::fromAhead).thenComparingDouble(Near::d).thenComparing(n -> n.tile().key())); // then fetched nearest ahead first
    Map<String, WmsGrid.Tile> now = new LinkedHashMap<>();
    for (Near n : kept) {
      now.put(n.tile().key(), n.tile());
    }
    List<WmsGrid.Tile> drop = new ArrayList<>();
    for (var it = wanted.entrySet().iterator(); it.hasNext(); ) {
      var e = it.next();
      if (!now.containsKey(e.getKey())) {
        drop.add(e.getValue());
        it.remove();
      }
    }
    List<WmsGrid.Tile> add = new ArrayList<>();
    for (WmsGrid.Tile t : now.values()) {
      if (wanted.putIfAbsent(t.key(), t) == null) {
        add.add(t);
      }
    }
    return new Plan(add, drop, List.copyOf(now.values()));
  }

  /**
   * The wanted tiles nearest a point first: between plans, the order the camera's movement asks for
   * (owner, 2026-11-26: fetch ahead of the camera).
   */
  public List<WmsGrid.Tile> order(double aheadLon, double aheadLat) {
    double[] ahead = new double[2];
    grid.project(aheadLon, aheadLat, ahead);
    double rx = grid.crs().metres() ? 1 : 1 / Math.max(0.01, Math.cos(Math.toRadians(aheadLat))); // degrees of longitude are shorter
    List<WmsGrid.Tile> tiles = new ArrayList<>(wanted.values());
    tiles.sort(Comparator.comparingDouble((WmsGrid.Tile t) -> {
      ImagerySet.TileSpec s = t.spec();
      double dx = Math.max(0, Math.max(s.minX() - ahead[0], ahead[0] - s.maxX())) / rx;
      double dy = Math.max(0, Math.max(s.minY() - ahead[1], ahead[1] - s.maxY()));
      return Math.hypot(dx, dy);
    }).thenComparing(WmsGrid.Tile::key));
    return tiles;
  }

  /** Drops every tile: the view ends or its grid changed. */
  public List<WmsGrid.Tile> clear() {
    List<WmsGrid.Tile> all = List.copyOf(wanted.values());
    wanted.clear();
    aimLon = Double.NaN;
    aimLat = Double.NaN;
    outside = false;
    return all;
  }

  /** Whether the imagery set covers a WMS tile: its corners and centre all lie in the set's tiles. */
  private final class Coverage {
    private final @Nullable ImagerySet set;
    private final List<ImagerySet.TileSpec> near = new ArrayList<>();
    private final double[] geo = new double[2];
    private final double[] xy = new double[2];

    Coverage(@Nullable ImagerySet set, double lonDeg, double latDeg) {
      this.set = set;
      if (set == null) {
        return;
      }
      // the set's tiles near the round only, found through the round's box in the set's CRS
      double dLat = 1.5 * RADIUS_METRES / 110_574;
      double dLon = 1.5 * RADIUS_METRES / (111_320 * Math.max(0.01, Math.cos(Math.toRadians(latDeg))));
      double minX = Double.POSITIVE_INFINITY;
      double minY = Double.POSITIVE_INFINITY;
      double maxX = Double.NEGATIVE_INFINITY;
      double maxY = Double.NEGATIVE_INFINITY;
      for (double[] p : new double[][] {{lonDeg - dLon, latDeg - dLat}, {lonDeg + dLon, latDeg - dLat}, {lonDeg - dLon, latDeg + dLat}, {lonDeg + dLon, latDeg + dLat}}) {
        toSet(set, p[0], p[1], xy);
        minX = Math.min(minX, xy[0]);
        minY = Math.min(minY, xy[1]);
        maxX = Math.max(maxX, xy[0]);
        maxY = Math.max(maxY, xy[1]);
      }
      for (ImagerySet.TileSpec t : set.tiles()) {
        if (t.maxX() >= minX && t.minX() <= maxX && t.maxY() >= minY && t.minY() <= maxY) {
          near.add(t);
        }
      }
    }

    boolean coversTile(ImagerySet.TileSpec s) {
      if (set == null || near.isEmpty()) {
        return false;
      }
      double cx = (s.minX() + s.maxX()) / 2;
      double cy = (s.minY() + s.maxY()) / 2;
      return covers(s.minX(), s.minY()) && covers(s.maxX(), s.minY()) && covers(s.minX(), s.maxY()) && covers(s.maxX(), s.maxY()) && covers(cx, cy);
    }

    private boolean covers(double gridX, double gridY) {
      grid.unproject(gridX, gridY, geo);
      toSet(java.util.Objects.requireNonNull(set), geo[0], geo[1], xy);
      for (ImagerySet.TileSpec t : near) {
        if (xy[0] >= t.minX() && xy[0] <= t.maxX() && xy[1] >= t.minY() && xy[1] <= t.maxY()) {
          return true;
        }
      }
      return false;
    }
  }

  private static void toSet(ImagerySet set, double lonDeg, double latDeg, double[] out) {
    set.crs().project(lonDeg, latDeg, out);
  }

  private static double distance(double lon1, double lat1, double lon2, double lat2) {
    double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
    double y = Math.toRadians(lat2 - lat1);
    return Math.hypot(x, y) * 6_371_009;
  }
}
