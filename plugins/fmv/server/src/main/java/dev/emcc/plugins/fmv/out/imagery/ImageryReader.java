package dev.emcc.plugins.fmv.out.imagery;

import dev.emcc.plugins.fmv.out.geo.Sweref99Tm;
import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.worker.WorkerRef;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * The worker's side of the imagery (brief section 10.5 point 16, O4, O6; the owner's B3 and Q4):
 * it lists the declared {@code imagery} folder's sets, reads each {@code imagery.json}, chooses
 * the link's set (its {@code imagerySet}, else the first by folder name that covers the camera),
 * and reads that set's tiles within {@link #RADIUS_METRES} of the camera, nearest first, up to
 * {@link #CAP_PIXELS} luma pixels; again when the camera has moved {@link #MOVE_METRES}. Only
 * through {@code LocalFolder} (ADR-0049). It never blocks; the bytes go on to the compute task.
 *
 * @param <M> the worker's message type
 */
public final class ImageryReader<M extends Message> {

  /** The round the worker reads (O6). */
  public static final double RADIUS_METRES = 10_000;

  /** How far the camera moves before the round is read again (O6). */
  public static final double MOVE_METRES = 5_000;

  /** The most luma pixels a link decodes, about 256 MB (owner, Q4); the tiles beyond are grey and counted. */
  public static final long CAP_PIXELS = 256_000_000L;

  /** The longest {@code imagery.json} read. */
  static final int MAX_JSON_BYTES = JsonText.MAX_CHARS;

  /** Files read at a time. */
  static final int MAX_READS = 2;

  /** What a result gave the worker. */
  public sealed interface Outcome {
    /** The set the link uses from now on: to be posted to the compute task before its tiles. */
    record UseSet(ImagerySet set) implements Outcome {}

    /** One tile's file of the set in use. */
    record Tile(ImagerySet set, ImagerySet.TileSpec spec, Bytes data) implements Outcome {}

    /** A window of one of the set's GeoTIFFs (M10 F8): its 8-bit samples, placed by {@code spec}. */
    record Raster(ImagerySet set, ImagerySet.TileSpec spec, int width, int height, int bands, Bytes samples) implements Outcome {}

    /** A GeoTIFF of a set that cannot be used, and why (named in the Monitor, as a refused set is). */
    record FileRefused(String path, String reason) implements Outcome {}

    /** A tile the camera has left. */
    record DropTile(ImagerySet set, ImagerySet.TileSpec spec) implements Outcome {}

    /** A set that cannot be used, and why (named in the Monitor; ADR-0058 point 4 for a missing source or licence). */
    record Refused(String folder, String reason) implements Outcome {}

    /** A tile or file the folder could not give, and why. */
    record Failed(String path, String reason) implements Outcome {}
  }

  private final LocalFolder folder;
  private final WorkerRef<M> self;
  private final Function<FolderResult, ? extends M> toMessage;
  private final Function<GeoTiffResult, ? extends M> toGeoTiff;
  private final Duration timeout;
  private final @Nullable String wantedSet;
  private final long maxRasterBytes;

  // GeoTIFFs (M10 F8), by their folder-relative path
  /** The files whose info is asked for. */
  private final Set<String> pendingInfo = new HashSet<>();
  /** The files that can be used, with their info. */
  private final Map<String, GeoTiffResult.Info> infos = new HashMap<>();
  /** The window each file of the chosen set should have now. */
  private final Map<String, GeoTiffRegion> windowWanted = new LinkedHashMap<>();
  /** The window each file's raster in the task has. */
  private final Map<String, ImagerySet.TileSpec> windowLoaded = new HashMap<>();
  /** The windows asked for, by file. */
  private final Map<String, GeoTiffRegion> windowReading = new HashMap<>();
  private final Deque<String> windowQueue = new ArrayDeque<>();

  private boolean listing;
  private boolean listed;
  private final Set<String> pendingJson = new HashSet<>();
  private final Map<String, ImagerySet> sets = new TreeMap<>();
  private final Map<String, String> refused = new LinkedHashMap<>();
  private @Nullable ImagerySet chosen;
  /** The tiles of the chosen set the reader holds or reads, by file. */
  private final Map<String, ImagerySet.TileSpec> wanted = new LinkedHashMap<>();
  private final Set<String> loaded = new HashSet<>();
  private final Deque<ImagerySet.TileSpec> queue = new ArrayDeque<>();
  private final Map<String, ImagerySet.TileSpec> reading = new HashMap<>();
  private double aimLon = Double.NaN;
  private double aimLat = Double.NaN;
  private int overCap;
  private long planned;
  private boolean listFailed;

  // What the task holds was read from (owner AJG A: a refresh reads only what changed)
  /** The listing entries of the chosen set's folders, by path ({@code <set>/<file>}). */
  private final Map<String, FolderResult.Entry> stamps = new HashMap<>();
  /** The set's folders being listed for {@link #stamps}. */
  private final Set<String> stampListing = new HashSet<>();
  /** While a {@link #refresh} runs: the entries the loaded files had before it; {@code null} otherwise. */
  private @Nullable Map<String, FolderResult.Entry> before;

  /**
   * @param folder the declared imagery folder
   * @param self the worker that owns this reader
   * @param toMessage wraps a result as the worker's message
   * @param timeout each call's timeout
   * @param wantedSet the link's {@code imagerySet}, or {@code null} for the first that covers the camera
   */
  public ImageryReader(
      LocalFolder folder, WorkerRef<M> self, Function<FolderResult, ? extends M> toMessage, Function<GeoTiffResult, ? extends M> toGeoTiff, Duration timeout,
      @Nullable String wantedSet) {
    this(folder, self, toMessage, toGeoTiff, timeout, wantedSet, LocalFolder.MAX_RASTER_BYTES);
  }

  /** With a smaller answer limit, for the tests of a window read with a step. */
  ImageryReader(
      LocalFolder folder, WorkerRef<M> self, Function<FolderResult, ? extends M> toMessage, Function<GeoTiffResult, ? extends M> toGeoTiff, Duration timeout,
      @Nullable String wantedSet, long maxRasterBytes) {
    this.folder = folder;
    this.self = self;
    this.toMessage = toMessage;
    this.toGeoTiff = toGeoTiff;
    this.timeout = timeout;
    this.wantedSet = wantedSet;
    this.maxRasterBytes = maxRasterBytes;
  }

  /** Whether the camera has moved far enough to read again, or nothing is aimed yet. */
  public boolean shouldAim(double lonDeg, double latDeg) {
    return Double.isNaN(aimLon) || distance(aimLon, aimLat, lonDeg, latDeg) >= MOVE_METRES;
  }

  /** The tiles of the round that the cap left out, at the last aim. */
  public int overCap() {
    return overCap;
  }

  /** The luma pixels of the tiles the last aim planned. */
  public long plannedPixels() {
    return planned;
  }

  /** Whether the sets are known (or the folder could not be listed): only then does the WMS know what the set covers (F2). */
  public boolean ready() {
    return listed || listFailed;
  }

  /** The sets refused, by folder, with the reason. */
  public Map<String, String> refused() {
    return Map.copyOf(refused);
  }

  /** The set in use, or {@code null}. */
  public @Nullable ImagerySet chosen() {
    return chosen;
  }

  /**
   * The set in use with its GeoTIFFs' whole extents as tiles, for what it covers (the WMS skips it,
   * F2), or {@code null}.
   */
  public @Nullable ImagerySet coverage() {
    ImagerySet set = chosen;
    if (set == null || set.geoTiffs().isEmpty()) {
      return set;
    }
    List<ImagerySet.TileSpec> tiles = new ArrayList<>(set.tiles());
    for (String file : set.geoTiffs()) {
      GeoTiffResult.Info info = infos.get(set.path(file));
      if (info != null) {
        tiles.add(extent(file, info.georeference()));
      }
    }
    return new ImagerySet(set.folder(), set.name(), set.source(), set.licence(), set.crs(), tiles, set.geoTiffs());
  }

  /** A georeferenced raster's place as a tile: its outer corners and its size in pixels. */
  static ImagerySet.TileSpec extent(String file, GeoReference g) {
    return new ImagerySet.TileSpec(file, g.originX(), g.originY() - g.height() * g.pixelHeight(), g.originX() + g.width() * g.pixelWidth(), g.originY(),
        g.width(), g.height());
  }

  /** Aims at the camera: lists the sets the first time, then chooses the set and the tiles. */
  public List<Outcome> aim(double lonDeg, double latDeg) {
    aimLon = lonDeg;
    aimLat = latDeg;
    List<Outcome> out = new ArrayList<>();
    if (!listed) {
      if (!listing) {
        listing = true;
        folder.list("", timeout, self, toMessage);
      }
      return out;
    }
    plan(out);
    pump();
    return out;
  }

  /**
   * The folder is looked at again (F1's pause, a camera back on an idle task; owner AJG A): the sets
   * are listed and read again, and the chosen set's folders listed. The task keeps what it holds:
   * a tile or GeoTIFF window is read again only when its file changed (its size or time) or is gone;
   * new files, sets and a changed {@code imagery.json} are taken as at a start. Nothing is planned
   * until it is all back. Before the first listing has ended there is nothing to look at again.
   */
  public void refresh() {
    if (listing || !listed && !listFailed || before != null) {
      return; // a listing is under way: it sees the folders as they are now
    }
    before = new HashMap<>(stamps);
    stamps.clear();
    listed = false;
    listFailed = false;
    listing = true;
    folder.list("", timeout, self, toMessage);
    if (chosen != null) {
      listFolders(chosen);
    }
  }

  /** Lists the set's folders (each tile's and GeoTIFF's), for what each file was read from. */
  private void listFolders(ImagerySet set) {
    Set<String> dirs = new LinkedHashSet<>();
    for (ImagerySet.TileSpec t : set.tiles()) {
      dirs.add(parent(set.path(t)));
    }
    for (String file : set.geoTiffs()) {
      dirs.add(parent(set.path(file)));
    }
    for (String dir : dirs) {
      if (stampListing.add(dir)) {
        folder.list(dir, timeout, self, toMessage);
      }
    }
  }

  private static String parent(String path) {
    return path.substring(0, path.lastIndexOf('/'));
  }

  /**
   * A refresh's end, once the sets and the set's folders are back: the chosen set stays the same
   * object when its {@code imagery.json} says the same (so its tiles stay), and each loaded tile or
   * window whose file's entry changed or is unknown is dropped, to be read again by the plan.
   */
  private void refreshed(List<Outcome> out) {
    Map<String, FolderResult.Entry> old = java.util.Objects.requireNonNull(before);
    before = null;
    ImagerySet set = chosen;
    if (set == null) {
      return;
    }
    ImagerySet now = sets.get(set.folder());
    if (now == null || !now.equals(set)) {
      return; // gone or changed: the plan takes another set, or this one anew
    }
    sets.put(set.folder(), set);
    for (String file : List.copyOf(loaded)) {
      String path = set.path(file);
      FolderResult.Entry was = old.get(path);
      if (was == null || !was.equals(stamps.get(path))) {
        out.add(new Outcome.DropTile(set, java.util.Objects.requireNonNull(wanted.get(file))));
        loaded.remove(file);
        wanted.remove(file);
      }
    }
    for (var it = windowLoaded.entrySet().iterator(); it.hasNext(); ) {
      var e = it.next();
      FolderResult.Entry was = old.get(e.getKey());
      if (was == null || !was.equals(stamps.get(e.getKey()))) {
        out.add(new Outcome.DropTile(set, e.getValue()));
        it.remove();
        windowWanted.remove(e.getKey());
      }
    }
  }

  /** Starts queued reads while there is room; the worker calls it on its tick too. */
  public void pump() {
    while (reading.size() + windowReading.size() < MAX_READS && chosen != null && (!queue.isEmpty() || !windowQueue.isEmpty())) {
      if (!windowQueue.isEmpty()) { // a GeoTIFF's window first: it covers more than a tile
        String path = windowQueue.poll();
        GeoTiffRegion region = windowWanted.get(path);
        if (region == null || windowReading.containsKey(path)) {
          continue;
        }
        windowReading.put(path, region);
        folder.readGeoTiff(path, region, timeout, self, toGeoTiff);
        continue;
      }
      ImagerySet.TileSpec spec = queue.poll();
      String path = chosen.path(spec);
      reading.put(path, spec);
      folder.read(path, 0, LocalFolder.MAX_READ_BYTES, timeout, self, toMessage);
    }
  }

  /** Takes one of the GeoTIFF calls' results (M10 F8). */
  public List<Outcome> onGeoTiff(GeoTiffResult result) {
    List<Outcome> out = new ArrayList<>();
    switch (result) {
      case GeoTiffResult.Info i -> {
        if (pendingInfo.remove(i.path())) {
          String why = refusal(i);
          if (why == null) {
            infos.put(i.path(), i);
          } else {
            refuseFile(i.path(), why, out);
          }
          listedIfDone(out);
        }
      }
      case GeoTiffResult.Raster r -> {
        GeoTiffRegion asked = windowReading.remove(r.path());
        ImagerySet set = chosen;
        if (asked != null && set != null && asked.equals(windowWanted.get(r.path()))) {
          String file = r.path().substring(set.folder().length() + 1);
          ImagerySet.TileSpec spec = extent(file + "@" + asked.x() + "," + asked.y() + "," + asked.width() + "x" + asked.height() + "/" + asked.step(),
              r.georeference());
          out.add(new Outcome.Raster(set, spec, r.width(), r.height(), r.bands(), r.samples()));
          ImagerySet.TileSpec old = windowLoaded.put(r.path(), spec);
          if (old != null && !old.equals(spec)) {
            out.add(new Outcome.DropTile(set, old)); // after the new one: no gap; the same window is not dropped
          }
        } else if (windowWanted.containsKey(r.path()) && !windowQueue.contains(r.path())) {
          windowQueue.add(r.path()); // another window is wanted now
        }
      }
      case GeoTiffResult.Failed f -> {
        if (pendingInfo.remove(f.path())) {
          refuseFile(f.path(), f.reason() + ": " + f.message(), out);
          listedIfDone(out);
        } else {
          GeoTiffRegion asked = windowReading.remove(f.path());
          if (asked != null) {
            // e.g. TOO_LARGE (a window that needs too much decoded), or a timeout: skipped with that reason
            out.add(new Outcome.Failed(f.path(), f.reason() + ": " + f.message()));
            if (asked.equals(windowWanted.get(f.path()))) {
              windowWanted.remove(f.path()); // asked again at the next aim, even for the same window
            } else if (windowWanted.containsKey(f.path()) && !windowQueue.contains(f.path())) {
              windowQueue.add(f.path()); // another window is wanted now: read it
            }
          }
        }
      }
    }
    pump();
    return out;
  }

  /** Why fmv cannot use a GeoTIFF the reader read, or {@code null} (function 35). */
  private @Nullable String refusal(GeoTiffResult.Info i) {
    if (i.sampleType() != GeoTiffResult.SampleType.UINT8 || i.bands() == 2) {
      return "a GeoTIFF of " + i.bands() + " band" + (i.bands() == 1 ? "" : "s") + " of " + i.sampleType() + " samples: fmv draws 8-bit grey (1 band), RGB (3) or RGB with a mask (4)";
    }
    ImagerySet set = sets.get(set(i.path()));
    int code = i.georeference().crs().code();
    if (set != null && set.crs().code() != code) {
      return "the GeoTIFF is in EPSG:" + code + ", its set in " + set.crs().text();
    }
    return null;
  }

  private void refuseFile(String path, String why, List<Outcome> out) {
    refused.put(path, why);
    out.add(new Outcome.FileRefused(path, why));
  }

  /** Takes one of the folder's results. */
  public List<Outcome> onResult(FolderResult result) {
    List<Outcome> out = new ArrayList<>();
    switch (result) {
      case FolderResult.Listing l when stampListing.contains(l.path()) -> {
        stampListing.remove(l.path());
        for (FolderResult.Entry e : l.entries()) {
          if (!e.directory()) {
            stamps.put(l.path() + "/" + e.name(), e);
          }
        }
        listedIfDone(out);
      }
      case FolderResult.Listing l -> {
        if (listing && l.path().isEmpty()) {
          listing = false;
          if (before != null) { // a refresh: the sets are read anew from here (kept until now, in case the listing fails)
            sets.clear();
            refused.clear();
            infos.clear();
          }
          for (FolderResult.Entry e : l.entries()) {
            if (e.directory()) {
              pendingJson.add(e.name());
              folder.read(e.name() + "/imagery.json", 0, MAX_JSON_BYTES, timeout, self, toMessage);
            }
          }
          listedIfDone(out);
        }
      }
      case FolderResult.Read r -> {
        if (r.path().endsWith("/imagery.json") && pendingJson.remove(set(r.path()))) {
          String name = set(r.path());
          try {
            ImagerySet parsed = ImagerySet.parse(name, new String(r.data().toArray(), StandardCharsets.UTF_8));
            sets.put(name, parsed);
            for (String file : parsed.geoTiffs()) { // their place comes from the files: asked for before the sets count as known
              String path = parsed.path(file);
              pendingInfo.add(path);
              folder.geoTiffInfo(path, timeout, self, toGeoTiff);
            }
          } catch (ImagerySet.SetException e) {
            refused.put(name, e.getMessage());
            out.add(new Outcome.Refused(name, e.getMessage()));
          }
          listedIfDone(out);
        } else {
          ImagerySet.TileSpec spec = reading.remove(r.path());
          if (spec != null && chosen != null && wanted.containsKey(spec.file())) {
            loaded.add(spec.file());
            out.add(new Outcome.Tile(chosen, spec, r.data()));
          }
        }
      }
      case FolderResult.Failed f when stampListing.contains(f.path()) -> {
        stampListing.remove(f.path()); // its files' entries stay unknown: a refresh reads them again
        listedIfDone(out);
      }
      case FolderResult.Failed f -> {
        if (listing && f.path().isEmpty() && before != null) {
          listing = false; // a refresh whose listing failed: what the reader had stays, and the next refresh tries again
          java.util.Objects.requireNonNull(before).forEach(stamps::putIfAbsent);
          before = null;
          listed = true;
          out.add(new Outcome.Failed("", f.reason() + ": " + f.message()));
        } else if (listing && f.path().isEmpty()) {
          listing = false;
          listFailed = true;
          out.add(new Outcome.Failed("", f.reason() + ": " + f.message()));
        } else if (pendingJson.remove(set(f.path()))) {
          String name = set(f.path());
          String why = f.reason() == FolderResult.Reason.NOT_FOUND ? "no imagery.json" : f.reason() + ": " + f.message();
          refused.put(name, why);
          out.add(new Outcome.Refused(name, why));
          listedIfDone(out);
        } else if (reading.remove(f.path()) != null) {
          out.add(new Outcome.Failed(f.path(), f.reason() + ": " + f.message()));
        }
      }
    }
    pump();
    return out;
  }

  private void listedIfDone(List<Outcome> out) {
    if (!listing && pendingJson.isEmpty() && pendingInfo.isEmpty() && !listed && (before == null || stampListing.isEmpty())) {
      listed = true;
      if (before != null) {
        refreshed(out);
      }
      if (!Double.isNaN(aimLon)) {
        plan(out);
      }
    }
  }

  /** Chooses the set for the aim and the tiles within the round, nearest first, up to the cap. */
  private void plan(List<Outcome> out) {
    ImagerySet set = choose();
    if (set != chosen) {
      for (String file : loaded) {
        out.add(new Outcome.DropTile(java.util.Objects.requireNonNull(chosen), java.util.Objects.requireNonNull(wanted.get(file))));
      }
      for (ImagerySet.TileSpec window : windowLoaded.values()) {
        out.add(new Outcome.DropTile(java.util.Objects.requireNonNull(chosen), window));
      }
      wanted.clear();
      loaded.clear();
      queue.clear();
      reading.clear();
      windowWanted.clear();
      windowLoaded.clear();
      windowReading.clear();
      windowQueue.clear();
      chosen = set;
      stamps.clear();
      if (set != null) {
        out.add(new Outcome.UseSet(set));
        listFolders(set);
      }
    }
    overCap = 0;
    planned = 0;
    if (set == null) {
      return;
    }
    double[] xy = new double[2];
    project(set, aimLon, aimLat, xy);
    double rx = set.crs() == ImagerySet.Crs.EPSG_3006 ? RADIUS_METRES : RADIUS_METRES / (111_320 * Math.max(0.01, Math.cos(Math.toRadians(aimLat))));
    double ry = set.crs() == ImagerySet.Crs.EPSG_3006 ? RADIUS_METRES : RADIUS_METRES / 110_574;
    record Near(ImagerySet.TileSpec spec, double d) {}
    List<Near> near = new ArrayList<>();
    for (ImagerySet.TileSpec t : set.tiles()) {
      double dx = Math.max(0, Math.max(t.minX() - xy[0], xy[0] - t.maxX())) / rx;
      double dy = Math.max(0, Math.max(t.minY() - xy[1], xy[1] - t.maxY())) / ry;
      double d = Math.hypot(dx, dy);
      if (d <= 1) {
        near.add(new Near(t, d));
      }
    }
    near.sort(Comparator.comparingDouble(Near::d));
    Map<String, ImagerySet.TileSpec> now = new LinkedHashMap<>();
    long pixels = 0;
    for (Near n : near) {
      long p = (long) n.spec().width() * n.spec().height();
      if (pixels + p > CAP_PIXELS) {
        overCap++;
        continue;
      }
      pixels += p;
      now.put(n.spec().file(), n.spec());
    }
    for (var it = wanted.entrySet().iterator(); it.hasNext(); ) {
      var e = it.next();
      if (!now.containsKey(e.getKey())) {
        if (loaded.remove(e.getKey())) {
          out.add(new Outcome.DropTile(set, e.getValue()));
        }
        queue.remove(e.getValue());
        it.remove();
      }
    }
    for (ImagerySet.TileSpec t : now.values()) {
      if (wanted.putIfAbsent(t.file(), t) == null) {
        queue.add(t);
      }
    }
    planned = pixels + planWindows(set, out, CAP_PIXELS - pixels);
  }

  /**
   * The set's GeoTIFF windows within the round (M10 F8, function 35): for each usable file, the part
   * of it within {@link #RADIUS_METRES} of the aim ({@code GeoReference.window}), at the file's own
   * resolution unless the answer would pass {@code LocalFolder.MAX_RASTER_BYTES} or the link's pixel
   * budget left by the tiles: then every {@code step}-th pixel, the smallest step that fits (the
   * owner, 2026-11-24, in PCA-fmv's session). A window already loaded or asked for is not read again.
   *
   * @return the luma pixels the windows plan
   */
  private long planWindows(ImagerySet set, List<Outcome> out, long budget) {
    long pixels = 0;
    double dLat = RADIUS_METRES / 110_574;
    double dLon = RADIUS_METRES / (111_320 * Math.max(0.01, Math.cos(Math.toRadians(aimLat))));
    double west = Math.max(-180, aimLon - dLon);
    double east = Math.min(180, aimLon + dLon);
    double south = Math.max(-90, aimLat - dLat);
    double north = Math.min(90, aimLat + dLat);
    for (String file : set.geoTiffs()) {
      String path = set.path(file);
      GeoTiffResult.Info info = infos.get(path);
      GeoTiffRegion full = info == null ? null : info.georeference().window(west, south, east, north, 1);
      GeoTiffRegion region = full == null ? null : stepped(full, info.bands(), budget - pixels, maxRasterBytes);
      if (full != null && region == null) {
        overCap++;
      }
      if (region == null) {
        windowWanted.remove(path);
        windowQueue.remove(path);
        ImagerySet.TileSpec old = windowLoaded.remove(path);
        if (old != null) {
          out.add(new Outcome.DropTile(set, old));
        }
        continue;
      }
      pixels += (long) region.outputWidth() * region.outputHeight();
      GeoTiffRegion before = windowWanted.put(path, region);
      if (!region.equals(before) && !windowQueue.contains(path)) {
        windowQueue.add(path);
      }
    }
    return pixels;
  }

  /** The window with the smallest step whose answer fits the answer limit and {@code budget} luma pixels, or {@code null}. */
  static @Nullable GeoTiffRegion stepped(GeoTiffRegion full, int bands, long budget, long maxRasterBytes) {
    if (budget <= 0) {
      return null;
    }
    double pixels = (double) full.width() * full.height();
    int step = (int) Math.max(1, Math.ceil(Math.sqrt(Math.max(pixels * bands / maxRasterBytes, pixels / budget))));
    while (true) {
      GeoTiffRegion r = new GeoTiffRegion(full.x(), full.y(), full.width(), full.height(), step);
      long out = (long) r.outputWidth() * r.outputHeight();
      if (out * bands <= maxRasterBytes && out <= budget) {
        return r;
      }
      if (out <= 1) {
        return null;
      }
      step++;
    }
  }

  /** The link's set, or the first by folder name with a tile that covers the camera; {@code null}: none. */
  private @Nullable ImagerySet choose() {
    if (wantedSet != null) {
      return sets.get(wantedSet);
    }
    double[] xy = new double[2];
    for (ImagerySet s : sets.values()) {
      project(s, aimLon, aimLat, xy);
      for (ImagerySet.TileSpec t : s.tiles()) {
        if (xy[0] >= t.minX() && xy[0] <= t.maxX() && xy[1] >= t.minY() && xy[1] <= t.maxY()) {
          return s;
        }
      }
      for (String file : s.geoTiffs()) { // a GeoTIFF covers what its georeference says (M10 F8)
        GeoTiffResult.Info info = infos.get(s.path(file));
        ImagerySet.TileSpec t = info == null ? null : extent(file, info.georeference());
        if (t != null && xy[0] >= t.minX() && xy[0] <= t.maxX() && xy[1] >= t.minY() && xy[1] <= t.maxY()) {
          return s;
        }
      }
    }
    return null;
  }

  private static void project(ImagerySet set, double lon, double lat, double[] xy) {
    if (set.crs() == ImagerySet.Crs.EPSG_3006) {
      Sweref99Tm.forward(lon, lat, xy);
    } else {
      xy[0] = lon;
      xy[1] = lat;
    }
  }

  /** The set's folder of a path {@code <set>/...}. */
  private static String set(String path) {
    int slash = path.indexOf('/');
    return slash < 0 ? path : path.substring(0, slash);
  }

  private static double distance(double lon1, double lat1, double lon2, double lat2) {
    double x = Math.toRadians(lon2 - lon1) * Math.cos(Math.toRadians((lat1 + lat2) / 2));
    double y = Math.toRadians(lat2 - lat1);
    return Math.hypot(x, y) * 6_371_009;
  }
}
