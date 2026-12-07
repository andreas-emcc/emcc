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
   * @param nodes the raster nodes the range needs at that spacing
   * @param notes sentences for the answer: a fallback to a coarser spacing
   */
  record Plan(@Nullable Integer level, String source, double spacingMetres, Viewshed.Params params, List<CellId> cells, List<WindowRequest> windows, long nodes, List<String> notes) {}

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
  private record Candidate(@Nullable DtedCell cell, @Nullable GeoFile file, int step, double spacingMetres, double lonStepDeg, double latStepDeg) {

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
        return "";
      }
      return step == 1 ? f.label() : "every " + ordinal(step) + " pixel of " + f.label() + " (" + GeoFile.spacing(spacingMetres) + ")";
    }

    String source() {
      DtedCell c = cell;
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
    List<Candidate> candidates = candidates(index, request);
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
        return new Planned(planned(index, c, params, nodes, notes, partBytes));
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
  private static List<Candidate> candidates(Index index, Request request) {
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
    all.sort(Comparator.comparingDouble(Candidate::spacingMetres));
    return all;
  }

  // ---------------------------------------------------------------- the sources that are read

  /** A source that may be read: a DTED cell or a GeoTIFF file. */
  private record Source(@Nullable DtedCell cell, @Nullable GeoFile file, double spacingMetres, double west, double south, double east, double north) {

    boolean contains(double lon, double lat) {
      GeoFile f = file;
      if (f != null) {
        return f.contains(lon, lat);
      }
      return lat >= south && lat <= north && lon >= west && lon <= east; // a DTED cell: its square, as the raster sees it
    }
  }

  private static Plan planned(Index index, Candidate chosen, Viewshed.Params params, long nodes, List<String> notes, int partBytes) {
    double[] box = Viewshed.degreeBox(params); // west, east, south, north
    double spacing = chosen.spacingMetres();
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
    sources.sort(Comparator.comparingDouble(Source::spacingMetres));

    // each source is read only if it covers ground that no finer source covers
    List<Source> kept = new ArrayList<>();
    for (Source s : sources) {
      if (isPrimary(s, chosen) || coversNew(s, kept, box)) {
        kept.add(s);
      }
    }
    List<CellId> cells = new ArrayList<>();
    List<WindowRequest> windows = new ArrayList<>();
    for (Source s : kept) {
      DtedCell cell = s.cell();
      GeoFile file = s.file();
      if (cell != null) {
        cells.add(cell.id());
      } else if (file != null) {
        windows.addAll(windowsOf(file, box, (int) Math.max(1, Math.round(spacing / file.spacingMetres())), partBytes));
      }
    }
    return new Plan(chosen.level(), chosen.source(), spacing, params, List.copyOf(cells), List.copyOf(windows), nodes, List.copyOf(notes));
  }

  private static boolean isPrimary(Source s, Candidate chosen) {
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
      double lon = west + (east - west) * (i + 0.5) / COVERAGE_SAMPLES;
      for (int j = 0; j < COVERAGE_SAMPLES; j++) {
        double lat = south + (north - south) * (j + 0.5) / COVERAGE_SAMPLES;
        if (!s.contains(lon, lat)) {
          continue;
        }
        boolean covered = false;
        for (Source k : kept) {
          if (k.contains(lon, lat)) {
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
