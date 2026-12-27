package dev.emcc.plugins.terrain;

import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.geo.GeoReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Which data a viewshed or a height map uses (the brief's functions 7 and 13, A3). The raster is
 * planned at the ground spacing of the finest source that covers the request's point: a DTED level
 * with a cell there, or a GeoTIFF file with the point in its image. When that spacing needs more
 * height cells (raster nodes within the range's bounding box) than the cap, the next coarser spacing
 * that has a source there and fits is used (a GeoTIFF file is also read at every 2nd, 4th, 8th pixel
 * and so on), and the answer says so; when none fits, the request is refused with the cells it needs
 * and the cap.
 *
 * <p>The sources that are read are then all those meeting the raster's box, finest first, each one
 * only if it covers ground that no finer source covers: so a 2 m GeoTIFF over part of a DTED cell
 * gives its heights where it has them and the DTED the rest (the computing takes, at each point, the
 * finest source that has a height there). DTED cells finer than the raster are left out, as a
 * GeoTIFF file is read at the raster's spacing, by a step.
 */
final class Planner {

  /** How many samples in a row and a column the coverage of a source is tested at. */
  private static final int COVERAGE_SAMPLES = 16;

  /** A source finer than this part of the raster's spacing is not read when it is DTED: its cells are too large to read for a coarse raster. */
  private static final double TOO_FINE = 0.6;

  /** The most WMS tiles one request may need (function 14): 2 000 tiles of 256 x 256 posts are 131 million posts. */
  static final int MAX_TILES = 2_000;

  /** The coarsest spacing a GeoTIFF file is stepped to when a finer one does not fit, metres. */
  private static final double COARSEST_STEPPED = 2_000;

  /** The most bytes of samples one window read asks for; a window larger than this is split into parts, by rows. */
  static final int PART_BYTES = LocalFolder.MAX_RASTER_BYTES / 4;

  private Planner() {}

  /** What a viewshed asks for, checked. */
  record Request(double lon, double lat, double observerHeight, double targetHeight, double maxRange) {}

  /** One window of a GeoTIFF file to read: the file and the part of its image, with the step. */
  record WindowRequest(String path, GeoTiffRegion region) {}

  /**
   * The plan.
   *
   * @param level the DTED level the raster is planned at, or {@code null} for a GeoTIFF file
   * @param source what the raster is planned at, for the answer: {@code DTED level 2} or {@code GeoTIFF 2 m}
   * @param spacingMetres the ground spacing of the raster
   * @param params the sweep's parameters for it
   * @param cells the DTED cells to read, of every level that is needed
   * @param windows the GeoTIFF windows to read
   * @param tiles the WMS tiles to read (function 14), of one level: the tiles that overlap the box and the layer's bounds
   * @param nodes the raster nodes the range needs at that spacing
   * @param notes sentences for the answer: a fallback to a coarser spacing
   */
  record Plan(
      @Nullable Integer level, String source, double spacingMetres, Viewshed.Params params, List<CellId> cells, List<WindowRequest> windows, List<WmsGrid.Tile> tiles, long nodes,
      List<String> notes) {}

  /** The result of planning: a plan, or a refusal with its HTTP status and reason. */
  sealed interface Outcome permits Planned, Refused {}

  record Planned(Plan plan) implements Outcome {}

  record Refused(int status, String message) implements Outcome {}

  /** What the plan is for, for the words of a refusal. */
  enum Subject {
    VIEWSHED("viewshed", "the observer's point", "range", "use a shorter range"),
    HEIGHT_MAP("height map", "the circle's centre", "circle", "use a smaller circle");

    final String name;
    final String point;
    final String within;
    final String advice;

    Subject(String name, String point, String within, String advice) {
      this.name = name;
      this.point = point;
      this.within = within;
      this.advice = advice;
    }
  }

  /** A spacing the raster may be planned at. */
  private record Candidate(@Nullable DtedCell cell, @Nullable GeoFile file, int step, double spacingMetres, double lonStepDeg, double latStepDeg, int wmsLevel) {

    Candidate(@Nullable DtedCell cell, @Nullable GeoFile file, int step, double spacingMetres, double lonStepDeg, double latStepDeg) {
      this(cell, file, step, spacingMetres, lonStepDeg, latStepDeg, 0);
    }

    Integer level() {
      DtedCell c = cell;
      return c == null ? null : c.id().level();
    }

    String words() {
      DtedCell c = cell;
      if (c != null) {
        return "level " + c.id().level();
      }
      GeoFile f = file;
      if (f == null) {
        return wmsLevel > 0 ? "the " + wmsLevel + " m WMS" : "";
      }
      return step == 1 ? f.label() : "every " + ordinal(step) + " pixel of " + f.label() + " (" + GeoFile.spacing(spacingMetres) + ")";
    }

    String source() {
      DtedCell c = cell;
      if (wmsLevel > 0) {
        return "WMS " + wmsLevel + " m";
      }
      return c != null ? "DTED level " + c.id().level() : "GeoTIFF " + GeoFile.spacing(spacingMetres);
    }
  }

  private static String ordinal(int n) {
    if (n % 100 >= 11 && n % 100 <= 13) {
      return n + "th";
    }
    return switch (n % 10) {
      case 1 -> n + "st";
      case 2 -> n + "nd";
      case 3 -> n + "rd";
      default -> n + "th";
    };
  }

  private static String capital(String text) {
    return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
  }

  static Outcome plan(Index index, Request request, Limits limits) {
    return plan(index, request, limits, Subject.VIEWSHED, PART_BYTES);
  }

  /** As {@link #plan(Index, Request, Limits)}; a height map (function 10) is planned as a viewshed of its radius. */
  static Outcome plan(Index index, Request request, Limits limits, Subject subject) {
    return plan(index, request, limits, subject, PART_BYTES);
  }

  /** As {@link #plan(Index, Request, Limits, Subject)}, splitting a GeoTIFF window into parts of at most {@code partBytes} (a test makes them small). */
  static Outcome plan(Index index, Request request, Limits limits, Subject subject, int partBytes) {
    return plan(index, null, request, limits, subject, partBytes);
  }

  /** As above, with the WMS where it covers (function 14): its levels are spacings the raster may be planned at, and a source that may be read. */
  static Outcome plan(Index index, WmsSource.@Nullable Info wms, Request request, Limits limits, Subject subject, int partBytes) {
    List<Candidate> candidates = candidates(index, wms, request);
    if (candidates.isEmpty()) {
      return new Refused(404, "there is no height data at " + subject.point);
    }
    Candidate finest = candidates.get(0);
    long finestNodes = -1;
    Candidate last = finest;
    long lastNodes = 0;
    for (Candidate c : candidates) {
      Viewshed.Params params = paramsOf(request, limits, c);
      long nodes = Viewshed.nodesNeeded(params);
      if (c == finest) {
        finestNodes = nodes;
      }
      last = c;
      lastNodes = nodes;
      if (nodes <= limits.maxCells()) {
        List<String> notes = new ArrayList<>();
        if (c != finest) {
          notes.add(capital(c.words()) + " is used: " + finest.words() + " needs " + finestNodes + " height cells within the " + subject.within + ", the cap is " + limits.maxCells() + ".");
        }
        @Nullable Plan plan = planned(index, wms, c, params, nodes, notes, partBytes);
        if (plan == null) {
          continue; // the WMS would need more tiles than a request may
        }
        return new Planned(plan);
      }
    }
    return new Refused(413, "the " + subject.name + " needs " + lastNodes + " height cells within the " + subject.within + " at " + last.words()
        + (last == finest ? "" : last.cell() != null ? ", the coarsest level with data here" : ", the coarsest spacing with data here") + "; the cap is " + limits.maxCells() + ": " + subject.advice);
  }

  private static Viewshed.Params paramsOf(Request request, Limits limits, Candidate c) {
    return new Viewshed.Params(request.lon(), request.lat(), request.observerHeight(), request.targetHeight(), request.maxRange(), limits.refraction(), c.lonStepDeg(), c.latStepDeg());
  }

  // ---------------------------------------------------------------- the spacings the raster may be planned at

  /** The spacings with a source at the request's point, finest first; for a GeoTIFF file also its steps, up to a coarse spacing. */
  private static List<Candidate> candidates(Index index, WmsSource.@Nullable Info wms, Request request) {
    double lon = request.lon();
    double lat = request.lat();
    int lonDeg = (int) Math.floor(lon);
    int latDeg = (int) Math.floor(lat);
    List<Candidate> all = new ArrayList<>();
    for (int level = 2; level >= 0; level--) {
      DtedCell at = index.find(level, lonDeg, latDeg);
      if (at == null && lon == lonDeg) {
        at = index.find(level, lonDeg == -180 ? 179 : lonDeg - 1, latDeg);
      }
      if (at == null && lat == latDeg) {
        at = index.find(level, lonDeg, latDeg - 1);
      }
      if (at != null) {
        all.add(new Candidate(at, null, 1, at.latIntervalTenths() / 36_000.0 * GeoFile.METRES_PER_DEGREE, at.lonIntervalTenths() / 36_000.0, at.latIntervalTenths() / 36_000.0));
      }
    }
    double metresPerLongitudeDegree = GeoFile.METRES_PER_DEGREE * Math.max(1e-3, Math.cos(Math.toRadians(lat)));
    for (GeoFile file : index.tiffs()) {
      if (!file.contains(lon, lat)) {
        continue;
      }
      GeoReference g = file.georeference();
      for (int step = 1; file.spacingMetres() * step <= Math.max(file.spacingMetres(), COARSEST_STEPPED); step *= 2) {
        double latStep;
        double lonStep;
        if (g.crs() == GeoReference.Crs.EPSG_3006) {
          latStep = g.pixelHeight() * step / GeoFile.METRES_PER_DEGREE;
          lonStep = g.pixelWidth() * step / metresPerLongitudeDegree;
        } else {
          latStep = g.pixelHeight() * step;
          lonStep = g.pixelWidth() * step;
        }
        all.add(new Candidate(null, file, step, file.spacingMetres() * step, lonStep, latStep));
      }
    }
    if (wms != null && covers(wms, lon, lat)) {
      double latStep = 1 / GeoFile.METRES_PER_DEGREE;
      double lonStep = 1 / metresPerLongitudeDegree;
      for (int metres : wms.levels()) {
        all.add(new Candidate(null, null, 1, metres, metres * lonStep, metres * latStep, metres));
      }
    }
    // on a tie a local file comes before the WMS (function 16)
    all.sort(Comparator.comparingDouble(Candidate::spacingMetres).thenComparingInt(c -> c.wmsLevel() > 0 ? 1 : 0));
    return all;
  }

  /** Whether a point is inside the layer's bounds, in the layer's CRS. */
  private static boolean covers(WmsSource.Info wms, double lon, double lat) {
    double[] xy = wms.crs().project(lon, lat);
    double[] b = wms.bounds();
    return xy[0] >= b[0] && xy[0] <= b[2] && xy[1] >= b[1] && xy[1] <= b[3];
  }

  // ---------------------------------------------------------------- the sources that are read

  /** A source that may be read: a DTED cell or a GeoTIFF file. */
  private record Source(
      @Nullable DtedCell cell, @Nullable GeoFile file, double spacingMetres, double west, double south, double east, double north, WmsSource.@Nullable Info wms, int wmsLevel) {

    Source(@Nullable DtedCell cell, @Nullable GeoFile file, double spacingMetres, double west, double south, double east, double north) {
      this(cell, file, spacingMetres, west, south, east, north, null, 0);
    }

    boolean contains(double lon, double lat) {
      GeoFile f = file;
      if (f != null) {
        return f.contains(lon, lat);
      }
      WmsSource.Info w = wms;
      if (w != null) {
        return covers(w, lon, lat);
      }
      return lat >= south && lat <= north && lon >= west && lon <= east; // a DTED cell: its square, as the raster sees it
    }
  }

  private static @Nullable Plan planned(Index index, WmsSource.@Nullable Info wms, Candidate chosen, Viewshed.Params params, long nodes, List<String> notes, int partBytes) {
    double[] box = Viewshed.degreeBox(params); // west, east, south, north
    double spacing = chosen.spacingMetres();
    int wmsLevel = 0;
    if (wms != null) {
      wmsLevel = chosen.wmsLevel() > 0 ? chosen.wmsLevel() : levelFor(wms.levels(), spacing);
    }
    Selection selected = select(index, wms, chosen, box, spacing, wmsLevel, partBytes);
    if (selected == null) {
      return null;
    }
    return new Plan(chosen.level(), chosen.source(), spacing, params, selected.cells(), selected.windows(), selected.tiles(), nodes, List.copyOf(notes));
  }

  /** The sources one plan reads. */
  record Selection(List<CellId> cells, List<WindowRequest> windows, List<WmsGrid.Tile> tiles) {}

  /**
   * The sources that are read for a box, {@code {west, east, south, north}} in degrees: all those meeting it, finest first,
   * each one only if it covers ground that no finer local source covers (the WMS may fail to deliver, so the local
   * sources under it stay). {@code null} when the chosen WMS level needs more tiles than a request may.
   */
  private static @Nullable Selection select(Index index, WmsSource.@Nullable Info wms, Candidate chosen, double[] box, double spacing, int wmsLevel, int partBytes) {
    List<Source> sources = new ArrayList<>();
    for (DtedCell cell : index.cells()) {
      double spacingOfCell = cell.latIntervalTenths() / 36_000.0 * GeoFile.METRES_PER_DEGREE;
      if (spacingOfCell < spacing * TOO_FINE) {
        continue; // a finer DTED level than the raster resolves: reading its cells would cost far more than it gives
      }
      int lon = cell.id().lonDeg();
      for (int shift = -360; shift <= 360; shift += 360) {
        if (lon + shift + 1 >= box[0] && lon + shift <= box[1] && cell.id().latDeg() + 1 >= box[2] && cell.id().latDeg() <= box[3]) {
          // the cell as the raster sees it: its longitude not wrapped
          sources.add(new Source(cell, null, spacingOfCell, lon + shift, cell.id().latDeg(), lon + shift + 1, cell.id().latDeg() + 1));
          break;
        }
      }
    }
    for (GeoFile file : index.tiffs()) {
      if (file.east() >= box[0] && file.west() <= box[1] && file.north() >= box[2] && file.south() <= box[3]) {
        sources.add(new Source(null, file, file.spacingMetres(), file.west(), file.south(), file.east(), file.north()));
      }
    }
    if (wms != null && wmsLevel > 0) {
      double[] g = wms.geo();
      if (g[2] >= box[0] && g[0] <= box[1] && g[3] >= box[2] && g[1] <= box[3]) {
        sources.add(new Source(null, null, wmsLevel, g[0], g[1], g[2], g[3], wms, wmsLevel));
      }
    }
    sources.sort(Comparator.comparingDouble(Source::spacingMetres).thenComparingInt(s -> s.wmsLevel() > 0 ? 1 : 0));

    // each source is read only if it covers ground that no finer source covers
    List<Source> kept = new ArrayList<>();
    for (Source s : sources) {
      if (isPrimary(s, chosen) || coversNew(s, kept, box)) {
        kept.add(s);
      }
    }
    List<CellId> cells = new ArrayList<>();
    List<WindowRequest> windows = new ArrayList<>();
    List<WmsGrid.Tile> tiles = List.of();
    for (Source s : kept) {
      DtedCell cell = s.cell();
      GeoFile file = s.file();
      WmsSource.Info w = s.wms();
      if (cell != null) {
        cells.add(cell.id());
      } else if (file != null) {
        windows.addAll(windowsOf(file, box, (int) Math.max(1, Math.round(spacing / file.spacingMetres())), partBytes));
      } else if (w != null) {
        List<WmsGrid.Tile> needed = WmsGrid.tilesFor(w.crs(), s.wmsLevel(), box[0], box[2], box[1], box[3], w.bounds(), MAX_TILES);
        if (needed == null) {
          if (chosen.wmsLevel() > 0) {
            return null; // the raster's own level needs more tiles than a request may: the next spacing is tried
          }
          continue; // a secondary source that is too large is left out
        }
        tiles = needed;
      }
    }
    return new Selection(List.copyOf(cells), List.copyOf(windows), List.copyOf(tiles));
  }

  /** The level a WMS is read at when the raster is planned at another source: the finest that is not much finer than the raster, else the coarsest. */
  private static int levelFor(List<Integer> levels, double rasterSpacing) {
    for (int metres : levels) {
      if (metres >= rasterSpacing * TOO_FINE) {
        return metres;
      }
    }
    return levels.get(levels.size() - 1);
  }

  private static boolean isPrimary(Source s, Candidate chosen) {
    if (s.wmsLevel() > 0) {
      return chosen.wmsLevel() == s.wmsLevel();
    }
    DtedCell cell = s.cell();
    if (cell != null) {
      DtedCell c = chosen.cell();
      return c != null && c.id().key() == cell.id().key();
    }
    GeoFile file = s.file();
    return file != null && chosen.file() != null && file.path().equals(chosen.file().path());
  }

  /** Whether some ground the source covers inside the box is covered by none of the finer sources kept so far. */
  private static boolean coversNew(Source s, List<Source> kept, double[] box) {
    double west = Math.max(s.west(), box[0]);
    double east = Math.min(s.east(), box[1]);
    double south = Math.max(s.south(), box[2]);
    double north = Math.min(s.north(), box[3]);
    if (west > east || south > north) {
      return false;
    }
    for (int i = 0; i < COVERAGE_SAMPLES; i++) {
      double lon = west + (east - west) * i / (COVERAGE_SAMPLES - 1); // the edges and corners too: a post of a service box lies on them
      for (int j = 0; j < COVERAGE_SAMPLES; j++) {
        double lat = south + (north - south) * j / (COVERAGE_SAMPLES - 1);
        if (!s.contains(lon, lat)) {
          continue;
        }
        boolean covered = false;
        for (Source k : kept) {
          // the WMS may fail to deliver its tiles: the local sources under it stay in the plan as the next source (function 16)
          if (k.wmsLevel() == 0 && k.contains(lon, lat)) {
            covered = true;
            break;
          }
        }
        if (!covered) {
          return true;
        }
      }
    }
    return false;
  }

  // ---------------------------------------------------------------- a box of posts (function 15, the service terrain.heights)

  /**
   * What a {@code terrain.heights} call asks for, checked: a box in WGS84 and its posts. Post (i, j) lies at longitude
   * {@code west + i · (east − west) / (columns − 1)} and latitude {@code north − j · (north − south) / (rows − 1)}.
   */
  record BoxRequest(double west, double south, double east, double north, int columns, int rows) {

    /** The posts' spacing in metres of latitude: the box's height divided by {@code rows − 1}. */
    double postSpacingMetres() {
      return (north - south) * WmsGrid.METRES_PER_DEGREE / (rows - 1);
    }
  }

  /**
   * The plan of a box.
   *
   * @param source what the plan is made at, in words: {@code DTED level 2}, {@code GeoTIFF 2 m} or {@code WMS 80 m}
   * @param spacingMetres the finest spacing that fits {@code maxCells} over the box
   * @param nodes the height cells it needs at that spacing
   */
  record BoxPlan(String source, double spacingMetres, List<CellId> cells, List<WindowRequest> windows, List<WmsGrid.Tile> tiles, long nodes) {}

  /** The result of planning a box. */
  sealed interface BoxOutcome permits BoxPlanned, BoxEmpty, BoxRefused {}

  record BoxPlanned(BoxPlan plan) implements BoxOutcome {}

  /** No source meets the box: the answer has no data at any post. */
  record BoxEmpty() implements BoxOutcome {}

  record BoxRefused(String message) implements BoxOutcome {}

  /**
   * The WMS level a call uses and fetches (ADR-0070 point 7, amended AUP A, G11): the coarsest whose spacing is at most the posts'
   * spacing in whole metres, else the finest. {@code levels} are in rising order.
   */
  static int postLevel(List<Integer> levels, double postSpacingMetres) {
    long whole = Math.round(postSpacingMetres);
    int picked = levels.get(0);
    for (int metres : levels) {
      if (metres <= whole) {
        picked = metres;
      }
    }
    return picked;
  }

  /**
   * Plans the sources of a box: the finest spacing that has a source meeting the box and needs no more height cells than {@code maxCells}
   * (as a viewshed's, function 7), the WMS at the level its posts need only ({@link #postLevel}). The sources read are then chosen as for
   * a viewshed's raster.
   */
  static BoxOutcome planBox(Index index, WmsSource.@Nullable Info wms, BoxRequest r, Limits limits, int partBytes) {
    double[] box = {r.west(), r.east(), r.south(), r.north()};
    double metresPerLongitudeDegree = GeoFile.METRES_PER_DEGREE * Math.max(1e-3, Math.cos(Math.toRadians((r.south() + r.north()) / 2)));
    List<Candidate> all = new ArrayList<>();
    for (int level = 2; level >= 0; level--) {
      DtedCell best = null;
      double bestArea = 0;
      for (DtedCell cell : index.cells()) {
        if (cell.id().level() != level) {
          continue;
        }
        double width = Math.min(cell.id().lonDeg() + 1.0, box[1]) - Math.max(cell.id().lonDeg(), box[0]);
        double height = Math.min(cell.id().latDeg() + 1.0, box[3]) - Math.max(cell.id().latDeg(), box[2]);
        if (width > 0 && height > 0 && width * height > bestArea) {
          best = cell;
          bestArea = width * height;
        }
      }
      if (best != null) {
        all.add(new Candidate(best, null, 1, best.latIntervalTenths() / 36_000.0 * GeoFile.METRES_PER_DEGREE, best.lonIntervalTenths() / 36_000.0, best.latIntervalTenths() / 36_000.0));
      }
    }
    for (GeoFile file : index.tiffs()) {
      if (file.east() <= box[0] || file.west() >= box[1] || file.north() <= box[2] || file.south() >= box[3]) {
        continue;
      }
      GeoReference g = file.georeference();
      for (int step = 1; file.spacingMetres() * step <= Math.max(file.spacingMetres(), COARSEST_STEPPED); step *= 2) {
        double latStep;
        double lonStep;
        if (g.crs() == GeoReference.Crs.EPSG_3006) {
          latStep = g.pixelHeight() * step / GeoFile.METRES_PER_DEGREE;
          lonStep = g.pixelWidth() * step / metresPerLongitudeDegree;
        } else {
          latStep = g.pixelHeight() * step;
          lonStep = g.pixelWidth() * step;
        }
        all.add(new Candidate(null, file, step, file.spacingMetres() * step, lonStep, latStep));
      }
    }
    int wmsLevel = 0;
    if (wms != null) {
      double[] g = wms.geo();
      if (g[2] > box[0] && g[0] < box[1] && g[3] > box[2] && g[1] < box[3]) {
        wmsLevel = postLevel(wms.levels(), r.postSpacingMetres());
        all.add(new Candidate(null, null, 1, wmsLevel, wmsLevel / metresPerLongitudeDegree, wmsLevel / GeoFile.METRES_PER_DEGREE, wmsLevel));
      }
    }
    if (all.isEmpty()) {
      return new BoxEmpty();
    }
    // on a tie a local file comes before the WMS (function 16)
    all.sort(Comparator.comparingDouble(Candidate::spacingMetres).thenComparingInt(c -> c.wmsLevel() > 0 ? 1 : 0));
    long lastNodes = 0;
    for (Candidate c : all) {
      double nodes = ((r.east() - r.west()) / c.lonStepDeg() + 5) * ((r.north() - r.south()) / c.latStepDeg() + 5);
      lastNodes = nodes >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) nodes;
      if (lastNodes > limits.maxCells()) {
        continue;
      }
      Selection selected = select(index, wms, c, box, c.spacingMetres(), wmsLevel, partBytes);
      if (selected == null) {
        continue; // the WMS would need more tiles than a request may
      }
      return new BoxPlanned(new BoxPlan(c.source(), c.spacingMetres(), selected.cells(), selected.windows(), selected.tiles(), lastNodes));
    }
    return new BoxRefused("area too large: " + lastNodes + " height cells needed, at most " + limits.maxCells());
  }

  // ---------------------------------------------------------------- the heights at some positions (function 18, GET /heights)

  /** Half the width, in degrees, of the box round a position that its sources are chosen for: about 10 cm, so that a position on a cell's edge reads both cells. */
  private static final double POINT_MARGIN = 1e-6;

  /** The spacing a position's sources are planned at: finer than any source, so that every DTED level is a candidate and a GeoTIFF file is read at its own spacing. */
  private static final double POINT_SPACING = 1;

  /**
   * The sources that give one position its height (function 18): the finest local source that has the position (a DTED cell, a GeoTIFF
   * window) with the sources under it, and, where the WMS covers the position, the tiles of its default level, the finest, that hold the
   * samples round the position (a bilinear height needs four). Never more than the sources of that one position.
   */
  static Selection planPoint(Index index, WmsSource.@Nullable Info wms, double lon, double lat, int partBytes) {
    double[] box = {lon - POINT_MARGIN, lon + POINT_MARGIN, lat - POINT_MARGIN, lat + POINT_MARGIN};
    int wmsLevel = 0;
    Candidate chosen = new Candidate(null, null, 1, POINT_SPACING, 0, 0);
    if (wms != null && covers(wms, lon, lat)) {
      wmsLevel = wms.levels().get(0); // the default level, `metresPerPost`: the finest
      chosen = new Candidate(null, null, 1, wmsLevel, 0, 0, wmsLevel);
    }
    Selection selected = select(index, wms, chosen, box, POINT_SPACING, wmsLevel, partBytes);
    if (selected == null) {
      return new Selection(List.of(), List.of(), List.of()); // not reached: a position needs a handful of tiles at most
    }
    if (wmsLevel > 0 && !selected.tiles().isEmpty() && wms != null) {
      // only the tiles of the two posts a bilinear height takes along each axis: one tile, two where the position's first post is the last of a tile's
      // row or column, four at a corner (the plan of a raster takes a post more on each side)
      List<WmsGrid.Tile> exact = WmsGrid.tilesFor(wms.crs(), wmsLevel, lon, lat, lon, lat, wms.bounds(), MAX_TILES, 0, 1);
      return new Selection(selected.cells(), selected.windows(), exact == null ? selected.tiles() : exact);
    }
    return selected;
  }

  /**
   * The windows of one GeoTIFF file the raster needs: the pixels of the raster's box, a step apart
   * with one more sample on each side, split by rows into parts of at most {@code partBytes}.
   */
  private static List<WindowRequest> windowsOf(GeoFile file, double[] box, int step, int partBytes) {
    GeoTiffRegion region;
    try {
      double west = Math.max(-180, box[0]);
      double east = Math.min(180, box[1]);
      region = file.georeference().window(west, Math.max(-90, box[2]), east, Math.min(90, box[3]), step);
    } catch (IllegalArgumentException outsideTheEarth) {
      return List.of();
    }
    if (region == null) {
      return List.of();
    }
    // one more sample all round, so that the bilinear heights at the box's edge have their neighbours
    int width = file.georeference().width();
    int height = file.georeference().height();
    int x0 = Math.max(0, region.x() - step);
    int y0 = Math.max(0, region.y() - step);
    int x1 = Math.min(width, region.x() + region.width() + step);
    int y1 = Math.min(height, region.y() + region.height() + step);
    GeoTiffRegion padded = new GeoTiffRegion(x0, y0, x1 - x0, y1 - y0, step);
    long bytesPerRow = (long) padded.outputWidth() * file.sampleType().bytes();
    int rowsPerPart = (int) Math.max(1, Math.min(Integer.MAX_VALUE / step - 1, partBytes / bytesPerRow));
    List<WindowRequest> parts = new ArrayList<>();
    for (int y = padded.y(); y < padded.y() + padded.height(); y += rowsPerPart * step) {
      int h = Math.min(rowsPerPart * step, padded.y() + padded.height() - y);
      parts.add(new WindowRequest(file.path(), new GeoTiffRegion(padded.x(), y, padded.width(), h, step)));
    }
    return parts;
  }
}
