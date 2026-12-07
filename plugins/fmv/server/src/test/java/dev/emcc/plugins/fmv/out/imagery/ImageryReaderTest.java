package dev.emcc.plugins.fmv.out.imagery;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Message;
import dev.emcc.plugins.fmv.out.geo.Sweref99Tm;
import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.testkit.FakeFolders;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.GeoTiffTestFiles;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The worker's imagery reads (brief section 10.5 point 16, O6; the owner's B3 and Q4): only through the declared folder. */
class ImageryReaderTest {

  /** A folder's answer, or a GeoTIFF call's (M10 F8). */
  record Got(@Nullable FolderResult result, @Nullable GeoTiffResult geo) implements Message {}

  @TempDir Path dir;

  private final List<Got> results = new ArrayList<>();
  private FakePluginContext ctx;
  private ImageryReader<Got> reader;

  private void start(@Nullable String wanted) {
    start(wanted, LocalFolder.MAX_RASTER_BYTES);
  }

  private void start(@Nullable String wanted, long maxRasterBytes) {
    ctx = FakePluginContext.builder("fmv").folder("imagery", dir).build();
    WorkerRef<Got> self = ctx.workers().spawn(WorkerSpec.of("imagery", Got.class, () -> (m, c) -> results.add(m)));
    reader = new ImageryReader<>(ctx.folders().folder("imagery"), self, r -> new Got(r, null), r -> new Got(null, r), Duration.ofSeconds(5), wanted,
        maxRasterBytes);
  }

  private List<ImageryReader.Outcome> settle(List<ImageryReader.Outcome> first) {
    List<ImageryReader.Outcome> out = new ArrayList<>(first);
    for (int i = 0; i < 50; i++) {
      ctx.runUntilIdle();
      if (results.isEmpty()) {
        break;
      }
      List<Got> now = List.copyOf(results);
      results.clear();
      now.forEach(g -> out.addAll(g.result() != null ? reader.onResult(g.result()) : reader.onGeoTiff(java.util.Objects.requireNonNull(g.geo()))));
    }
    return out;
  }

  /**
   * A set in EPSG:4326 of {@code n} × 1 tiles 0.02° wide from longitude {@code lon0}, latitude 62.39 to
   * 62.40, each stated {@code pixels} square; the tile files hold a few bytes (the reader does not decode).
   */
  private void set(String folder, double lon0, int n, int pixels, boolean licence) throws Exception {
    StringBuilder tiles = new StringBuilder();
    Files.createDirectories(dir.resolve(folder));
    for (int i = 0; i < n; i++) {
      String file = "t" + i + ".png";
      Files.write(dir.resolve(folder).resolve(file), new byte[] {1, 2, 3});
      tiles.append(i == 0 ? "" : ",").append(String.format(Locale.ROOT, "{\"file\":\"%s\",\"min\":[%.4f,62.39],\"max\":[%.4f,62.40],\"width\":%d,\"height\":%d}",
          file, lon0 + 0.02 * i, lon0 + 0.02 * (i + 1), pixels, pixels));
    }
    String json = "{\"name\":\"" + folder + "\",\"source\":\"tests\"," + (licence ? "\"licence\":\"CC0 1.0\"," : "") + "\"crs\":\"EPSG:4326\",\"tiles\":[" + tiles + "]}";
    Files.writeString(dir.resolve(folder).resolve("imagery.json"), json, StandardCharsets.UTF_8);
  }

  private static List<String> files(List<ImageryReader.Outcome> out, Class<?> kind) {
    return out.stream().filter(kind::isInstance).map(o -> o instanceof ImageryReader.Outcome.Tile t ? t.spec().file()
        : ((ImageryReader.Outcome.DropTile) o).spec().file()).toList();
  }

  @Test
  void ownersB3TheFirstSetByNameThatCoversTheCameraAndASetWithoutALicenceIsRefused() throws Exception {
    set("a-nolicence", 17.29, 2, 1000, false);
    set("b-sundsvall", 17.29, 2, 1000, true);
    set("c-sundsvall", 17.29, 2, 1000, true);
    set("d-elsewhere", 12.0, 1, 1000, true);
    start(null);
    List<ImageryReader.Outcome> out = settle(reader.aim(17.30, 62.395));
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.Refused).singleElement()
        .satisfies(o -> assertThat(((ImageryReader.Outcome.Refused) o).reason()).contains("licence"));
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.UseSet).singleElement()
        .satisfies(o -> assertThat(((ImageryReader.Outcome.UseSet) o).set().folder()).isEqualTo("b-sundsvall"));
    assertThat(files(out, ImageryReader.Outcome.Tile.class)).containsExactly("t0.png", "t1.png"); // the camera's tile first
    assertThat(ctx.folders().calls()).extracting(FakeFolders.Call::folder).containsOnly("imagery");
  }

  @Test
  void theLinksSetIsUsedByItsFolderName() throws Exception {
    set("b-sundsvall", 17.29, 1, 1000, true);
    set("c-sundsvall", 17.29, 1, 1000, true);
    start("c-sundsvall");
    List<ImageryReader.Outcome> out = settle(reader.aim(17.30, 62.395));
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.UseSet).singleElement()
        .satisfies(o -> assertThat(((ImageryReader.Outcome.UseSet) o).set().folder()).isEqualTo("c-sundsvall"));
  }

  @Test
  void ownersQ4AtMost256MillionPixelsNearestFirstTheRestCounted() throws Exception {
    set("b-sundsvall", 17.29, 6, 8192, true); // 67 million pixels a tile: three fit, the other three do not
    start(null);
    List<ImageryReader.Outcome> out = settle(reader.aim(17.295, 62.395));
    assertThat(files(out, ImageryReader.Outcome.Tile.class)).containsExactly("t0.png", "t1.png", "t2.png");
    assertThat(reader.overCap()).isEqualTo(3);
  }

  @Test
  void movingFiveKilometresDropsTheTilesLeftBehindAndReadsTheNewOnes() throws Exception {
    set("b-sundsvall", 17.0, 40, 500, true); // 17.0 to 17.8° E: about 41 km
    start(null);
    List<ImageryReader.Outcome> first = settle(reader.aim(17.05, 62.395));
    List<String> before = files(first, ImageryReader.Outcome.Tile.class);
    assertThat(before).contains("t0.png", "t2.png").doesNotContain("t30.png");
    assertThat(reader.shouldAim(17.1, 62.395)).isFalse(); // about 2.6 km
    assertThat(reader.shouldAim(17.5, 62.395)).isTrue();
    List<ImageryReader.Outcome> second = settle(reader.aim(17.5, 62.395));
    assertThat(files(second, ImageryReader.Outcome.DropTile.class)).contains("t0.png");
    assertThat(files(second, ImageryReader.Outcome.Tile.class)).contains("t25.png").doesNotContainAnyElementsOf(before.stream().filter(f -> !f.equals("t20.png")).toList().subList(0, 2));
  }

  /** As {@link #settle}, but the listing of {@code dir} is handed to the reader only once nothing else is left. */
  private List<ImageryReader.Outcome> settleListingLast(String path) {
    List<ImageryReader.Outcome> out = new ArrayList<>();
    Got held = null;
    boolean released = false;
    for (int i = 0; i < 50; i++) {
      ctx.runUntilIdle();
      if (results.isEmpty()) {
        if (held == null) {
          break;
        }
        results.add(held);
        held = null;
        released = true;
      }
      List<Got> now = List.copyOf(results);
      results.clear();
      for (Got g : now) {
        if (!released && held == null && g.result() instanceof FolderResult.Listing l && l.path().equals(path)) {
          held = g;
          continue;
        }
        out.addAll(g.result() != null ? reader.onResult(g.result()) : reader.onGeoTiff(java.util.Objects.requireNonNull(g.geo())));
      }
    }
    return out;
  }

  private static void touch(Path file) throws Exception {
    Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(java.time.Instant.parse("2030-01-01T00:00:00Z")));
  }

  @Test
  void ajgA1ARefreshKeepsTheLoadedTilesAndReadsOnlyAChangedFileAgain() throws Exception {
    set("b-sundsvall", 17.29, 3, 1000, true);
    start(null);
    List<ImageryReader.Outcome> first = settle(reader.aim(17.30, 62.395));
    assertThat(files(first, ImageryReader.Outcome.Tile.class)).containsExactlyInAnyOrder("t0.png", "t1.png", "t2.png");
    int reads = calls("read").size();

    reader.refresh(); // nothing changed
    List<ImageryReader.Outcome> same = settle(List.of());
    assertThat(same).as("no new set, no tile dropped or read").isEmpty();
    assertThat(calls("read")).as("only the sets' imagery.json again").hasSize(reads + 1);
    assertThat(calls("list")).extracting(FakeFolders.Call::path).contains("", "b-sundsvall");

    touch(dir.resolve("b-sundsvall/t1.png"));
    reader.refresh();
    List<ImageryReader.Outcome> changed = settleListingLast("b-sundsvall"); // the set folder's listing after the sets: the plan waits for it
    assertThat(changed).filteredOn(o -> o instanceof ImageryReader.Outcome.UseSet).isEmpty();
    assertThat(files(changed, ImageryReader.Outcome.DropTile.class)).containsExactly("t1.png");
    assertThat(files(changed, ImageryReader.Outcome.Tile.class)).containsExactly("t1.png");
    assertThat(reader.chosen()).isNotNull();
  }

  @Test
  void ajgA1ARefreshWhoseListingFailsKeepsWhatItHadAndTheNextOneWorks() throws Exception {
    set("b-sundsvall", 17.29, 2, 1000, true);
    start(null);
    settle(reader.aim(17.30, 62.395));

    ctx.folders().setPath("imagery", null); // the folder cannot be listed now
    reader.refresh();
    List<ImageryReader.Outcome> failed = settle(List.of());
    assertThat(failed).singleElement().isInstanceOf(ImageryReader.Outcome.Failed.class); // no tile dropped
    assertThat(reader.chosen()).isNotNull();
    assertThat(reader.ready()).isTrue();

    ctx.folders().setPath("imagery", dir);
    touch(dir.resolve("b-sundsvall/t0.png"));
    reader.refresh();
    List<ImageryReader.Outcome> out = settle(List.of());
    assertThat(files(out, ImageryReader.Outcome.DropTile.class)).containsExactly("t0.png");
    assertThat(files(out, ImageryReader.Outcome.Tile.class)).containsExactly("t0.png");
  }

  @Test
  void ajgA1ARefreshTakesAChangedImageryJsonAndANewSetAsAtAStart() throws Exception {
    set("b-sundsvall", 17.29, 2, 1000, true);
    start(null);
    settle(reader.aim(17.30, 62.395));

    set("b-sundsvall", 17.29, 2, 1200, true); // the same files, a new imagery.json
    reader.refresh();
    List<ImageryReader.Outcome> out = settle(List.of());
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.UseSet).singleElement()
        .satisfies(o -> assertThat(((ImageryReader.Outcome.UseSet) o).set().tiles().getFirst().width()).isEqualTo(1200));
    assertThat(files(out, ImageryReader.Outcome.Tile.class)).containsExactlyInAnyOrder("t0.png", "t1.png");

    set("a-sundsvall", 17.29, 1, 1000, true); // copied in meanwhile, first by name (F1)
    reader.refresh();
    out = settle(List.of());
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.UseSet).singleElement()
        .satisfies(o -> assertThat(((ImageryReader.Outcome.UseSet) o).set().folder()).isEqualTo("a-sundsvall"));
  }

  @Test
  void ajgA1ARefreshKeepsAGeoTiffWindowAndReadsItAgainWhenItsFileChanged() throws Exception {
    geoSet("ortho", "EPSG:3006", GeoTiffTestFiles.ORTHO_3006_RGB);
    start(null);
    double[] centre = lonLat3006(615_200, 6_922_850);
    assertThat(rasters(settle(reader.aim(centre[0], centre[1])))).hasSize(1);

    reader.refresh();
    assertThat(settle(List.of())).as("the same file: the window stays").isEmpty();
    assertThat(calls("readGeoTiff")).hasSize(1);

    touch(dir.resolve("ortho/" + GeoTiffTestFiles.ORTHO_3006_RGB));
    reader.refresh();
    List<ImageryReader.Outcome> out = settle(List.of());
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.DropTile).hasSize(1);
    assertThat(rasters(out)).hasSize(1);
    assertThat(calls("readGeoTiff")).hasSize(2);
  }

  // ------------------------------------------------------------------- GeoTIFFs (M10 F8, function 35, criterion 52)

  /** A set of GeoTIFF entries in {@code crs}, with the test kit's files written into its folder. */
  private void geoSet(String folder, String crs, String... files) throws Exception {
    Path d = Files.createDirectories(dir.resolve(folder));
    GeoTiffTestFiles.writeAll(d);
    StringBuilder tiles = new StringBuilder();
    for (String f : files) {
      tiles.append(tiles.isEmpty() ? "" : ",").append("{\"file\":\"").append(f).append("\"}");
    }
    Files.writeString(d.resolve("imagery.json"), "{\"name\":\"" + folder + "\",\"source\":\"tests\",\"licence\":\"CC0 1.0\",\"crs\":\"" + crs + "\",\"tiles\":[" + tiles + "]}",
        StandardCharsets.UTF_8);
  }

  private static List<ImageryReader.Outcome.Raster> rasters(List<ImageryReader.Outcome> out) {
    return out.stream().filter(o -> o instanceof ImageryReader.Outcome.Raster).map(o -> (ImageryReader.Outcome.Raster) o).toList();
  }

  private List<FakeFolders.Call> calls(String operation) {
    return ctx.folders().calls().stream().filter(c -> c.operation().equals(operation)).toList();
  }

  private static double[] lonLat3006(double e, double n) {
    double[] ll = new double[2];
    Sweref99Tm.inverse(e, n, ll);
    return ll;
  }

  /** The luma fmv gives an RGB pixel (BT.709 limited range, as {@code TilePicture}). */
  private static int luma(int r, int g, int b) {
    return (int) (16 + Math.round(219 * (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255));
  }

  @Test
  void criterion52AnEpsg3006GeoTiffIsPlacedByItsGeoreferenceAndDrawnAsTheSamePixelsAsAPngTile() throws Exception {
    geoSet("ortho", "EPSG:3006", GeoTiffTestFiles.ORTHO_3006_RGB);
    start(null);
    double[] centre = lonLat3006(615_200, 6_922_850);
    List<ImageryReader.Outcome> out = settle(reader.aim(centre[0], centre[1]));
    assertThat(out).filteredOn(o -> o instanceof ImageryReader.Outcome.UseSet).hasSize(1);
    assertThat(calls("geoTiffInfo")).extracting(FakeFolders.Call::path).containsExactly("ortho/" + GeoTiffTestFiles.ORTHO_3006_RGB);
    assertThat(calls("readGeoTiff")).singleElement().satisfies(c -> assertThat(c.region()).isEqualTo(new GeoTiffRegion(0, 0, 40, 30, 1))); // the whole file is within 10 km
    ImageryReader.Outcome.Raster r = rasters(out).get(0);
    assertThat(r.spec()).satisfies(s -> {
      assertThat(s.minX()).isCloseTo(615_000, org.assertj.core.data.Offset.offset(1e-6));
      assertThat(s.maxX()).isCloseTo(615_400, org.assertj.core.data.Offset.offset(1e-6));
      assertThat(s.minY()).isCloseTo(6_922_700, org.assertj.core.data.Offset.offset(1e-6));
      assertThat(s.maxY()).isCloseTo(6_923_000, org.assertj.core.data.Offset.offset(1e-6));
    });
    assertThat(List.of(r.width(), r.height(), r.bands())).containsExactly(40, 30, 3);

    // the same picture as a PNG tile with the same corners: pixel (20, 10) at its own place, a point where latitude ≠ longitude
    Imagery fromTiff = new Imagery(r.set());
    fromTiff.add(r.spec(), TilePicture.ofSamples(r.width(), r.height(), r.bands(), r.samples().toArray()));
    java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(GeoTiffTestFiles.rgb(40, 30), "png", png);
    ImagerySet.TileSpec tile = new ImagerySet.TileSpec("ortho.png", 615_000, 6_922_700, 615_400, 6_923_000, 40, 30);
    Imagery fromPng = new Imagery(r.set());
    fromPng.add(tile, TilePicture.decode(png.toByteArray(), 40, 30));
    double[] at = lonLat3006(615_000 + 20.5 * 10, 6_923_000 - 10.5 * 10);
    assertThat(at[0]).isNotCloseTo(at[1], org.assertj.core.data.Offset.offset(1.0));
    double[] xy = new double[2];
    fromTiff.project(at[0], at[1], xy);
    assertThat(fromTiff.sample(xy[0], xy[1], false, true)).isTrue();
    int tiffLuma = fromTiff.luma();
    int tiffCb = fromTiff.cb();
    fromPng.sample(xy[0], xy[1], false, true);
    assertThat(tiffLuma).isEqualTo(fromPng.luma()).isCloseTo(luma(20, 10, 70), org.assertj.core.data.Offset.offset(1));
    assertThat(tiffCb).isEqualTo(fromPng.cb());
    fromTiff.sample(xy[0] + 10, xy[1], false, true); // one pixel east: pixel (21, 10)
    assertThat(fromTiff.luma()).isCloseTo(luma(21, 10, 73), org.assertj.core.data.Offset.offset(1));
  }

  @Test
  void criterion52AnEpsg4326GeoTiffIsPlacedByItsGeoreferenceToo() throws Exception {
    geoSet("ortho", "EPSG:4326", GeoTiffTestFiles.ORTHO_4326_RGB);
    start(null);
    List<ImageryReader.Outcome> out = settle(reader.aim(17.03, 62.49));
    ImageryReader.Outcome.Raster r = rasters(out).get(0);
    assertThat(r.spec().minX()).isCloseTo(17.0, org.assertj.core.data.Offset.offset(1e-9));
    assertThat(r.spec().maxY()).isCloseTo(62.5, org.assertj.core.data.Offset.offset(1e-9));
    assertThat(r.spec().maxX()).isCloseTo(17.064, org.assertj.core.data.Offset.offset(1e-9));
    assertThat(r.spec().minY()).isCloseTo(62.476, org.assertj.core.data.Offset.offset(1e-9));
    Imagery im = new Imagery(r.set());
    im.add(r.spec(), TilePicture.ofSamples(r.width(), r.height(), r.bands(), r.samples().toArray()));
    // pixel (30, 20)'s centre: 17.0305° E, 62.48975° N
    assertThat(im.sample(17.0 + 30.5 * 0.001, 62.5 - 20.5 * 0.0005, false, false)).isTrue();
    assertThat(im.luma()).isCloseTo(luma(30, 20, 110), org.assertj.core.data.Offset.offset(1));
    assertThat(reader.coverage()).isNotNull().satisfies(c -> assertThat(c.tiles()).singleElement().satisfies(t -> assertThat(t.maxX()).isCloseTo(17.064,
        org.assertj.core.data.Offset.offset(1e-9)))); // what the WMS skips
  }

  /** A 2 000 × 2 000 RGB GeoTIFF of 20 m pixels in EPSG:3006 (40 km square, tiled), centred on E 620 000 N 6 910 000. */
  private void bigSet() throws Exception {
    Path d = Files.createDirectories(dir.resolve("big"));
    GeoTiffTestFiles.write(d.resolve("big.tif"), GeoTiffTestFiles.rgb(2000, 2000), 256, -1, null, GeoTiffTestFiles.keys(1, 1, 3006, null),
        GeoTiffTestFiles.tiepoint(0, 0, 600_000, 6_930_000), GeoTiffTestFiles.scale(20, 20), null, null);
    Files.writeString(d.resolve("imagery.json"), "{\"name\":\"Big\",\"source\":\"tests\",\"licence\":\"CC0 1.0\",\"crs\":\"EPSG:3006\",\"tiles\":[{\"file\":\"big.tif\"}]}",
        StandardCharsets.UTF_8);
  }

  @Test
  void criterion52AWindowIsReadNotTheWholeFileWithAStepWhenItWouldPassTheLimit() throws Exception {
    bigSet();
    start(null, 1_000_000); // a small answer limit: the 10 km round's ~1 000 × 1 000 RGB pixels need a step of 2
    double[] centre = lonLat3006(620_000, 6_910_000);
    List<ImageryReader.Outcome> out = settle(reader.aim(centre[0], centre[1]));
    FakeFolders.Call read = calls("readGeoTiff").get(0);
    GeoTiffRegion region = java.util.Objects.requireNonNull(read.region());
    assertThat(region.step()).isEqualTo(2);
    assertThat(region.width()).isBetween(1000, 1100).isLessThan(2000); // the round, not the file
    assertThat(region.height()).isBetween(1000, 1100);
    assertThat(region.x()).isBetween(440, 510);
    ImageryReader.Outcome.Raster r = rasters(out).get(0);
    assertThat(r.width()).isEqualTo(region.outputWidth());
    assertThat((long) r.width() * r.height() * r.bands()).isLessThanOrEqualTo(1_000_000);
    assertThat(r.spec().maxX() - r.spec().minX()).isCloseTo(region.outputWidth() * 40.0, org.assertj.core.data.Offset.offset(1e-6)); // 40 m pixels now
  }

  @Test
  void movingFiveKilometresReadsANewWindowAndDropsTheOldOneAfterIt() throws Exception {
    bigSet();
    start(null);
    double[] first = lonLat3006(620_000, 6_910_000);
    ImageryReader.Outcome.Raster before = rasters(settle(reader.aim(first[0], first[1]))).get(0);
    double[] east = lonLat3006(626_000, 6_910_000);
    assertThat(reader.shouldAim(east[0], east[1])).isTrue();
    List<ImageryReader.Outcome> out = settle(reader.aim(east[0], east[1]));
    assertThat(out).hasSize(2);
    assertThat(out.get(0)).isInstanceOf(ImageryReader.Outcome.Raster.class); // the new window first: no gap
    assertThat(out.get(1)).isEqualTo(new ImageryReader.Outcome.DropTile(before.set(), before.spec()));
    assertThat(((ImageryReader.Outcome.Raster) out.get(0)).spec().minX()).isGreaterThan(before.spec().minX());
    assertThat(calls("readGeoTiff")).hasSize(2);
    assertThat(calls("geoTiffInfo")).hasSize(1); // once per file
  }

  @Test
  void criterion52RotatedAndPlainAreRefusedWithTheReadersReasonA16BitFileWithFmvsOwnAndAnotherCrsToo() throws Exception {
    geoSet("mixed", "EPSG:4326", GeoTiffTestFiles.ORTHO_4326_RGB, GeoTiffTestFiles.ROTATED, GeoTiffTestFiles.PLAIN, GeoTiffTestFiles.POINT_4326_UINT16,
        GeoTiffTestFiles.ORTHO_3006_RGB);
    start(null);
    List<ImageryReader.Outcome> out = settle(reader.aim(17.03, 62.49));
    java.util.Map<String, String> refused = new java.util.HashMap<>();
    out.stream().filter(o -> o instanceof ImageryReader.Outcome.FileRefused).map(o -> (ImageryReader.Outcome.FileRefused) o)
        .forEach(f -> refused.put(f.path(), f.reason()));
    assertThat(refused.get("mixed/" + GeoTiffTestFiles.ROTATED)).startsWith("ROTATED");
    assertThat(refused.get("mixed/" + GeoTiffTestFiles.PLAIN)).startsWith("NOT_GEOTIFF");
    assertThat(refused.get("mixed/" + GeoTiffTestFiles.POINT_4326_UINT16)).contains("UINT16", "fmv draws 8-bit");
    assertThat(refused.get("mixed/" + GeoTiffTestFiles.ORTHO_3006_RGB)).isEqualTo("the GeoTIFF is in EPSG:3006, its set in EPSG:4326");
    assertThat(reader.refused()).hasSize(4);
    assertThat(rasters(out)).singleElement().satisfies(r -> assertThat(r.spec().file()).startsWith(GeoTiffTestFiles.ORTHO_4326_RGB + "@")); // the good one is drawn
  }

  @Test
  void anAnswerForAWindowNoLongerWantedIsDroppedAndTheWantedOneRead() throws Exception {
    bigSet();
    start(null);
    double[] a = lonLat3006(620_000, 6_910_000);
    settle(reader.aim(a[0], a[1])); // the info, and window A
    int readsBefore = calls("readGeoTiff").size();
    double[] b = lonLat3006(626_000, 6_910_000);
    double[] c = lonLat3006(632_000, 6_910_000);
    ctx.folders().hold();
    List<ImageryReader.Outcome> out = new ArrayList<>(reader.aim(b[0], b[1])); // window B asked, its answer held
    out.addAll(reader.aim(c[0], c[1])); // C wanted while B is read
    ctx.folders().release();
    out = settle(out);
    List<GeoTiffRegion> reads = calls("readGeoTiff").stream().skip(readsBefore).map(FakeFolders.Call::region).toList();
    assertThat(reads).hasSize(2); // B, then C once B's answer came
    assertThat(rasters(out)).singleElement().satisfies(r -> assertThat(r.spec().file()).contains("@" + reads.get(1).x() + ","));
  }

  @Test
  void aWindowThatCannotBeReadIsAskedAgainAtTheNextAimEvenForTheSameWindow() throws Exception {
    bigSet();
    start(null);
    double[] at = lonLat3006(620_000, 6_910_000);
    Path file = dir.resolve("big").resolve("big.tif");
    Path aside = dir.resolve("big.tif.aside");
    assertThat(rasters(settle(reader.aim(at[0], at[1])))).hasSize(1);
    Files.move(file, aside); // gone: the next read fails
    reader.aim(at[0] + 0.2, at[1]); // another window, which cannot be read
    List<ImageryReader.Outcome> failed = settle(List.of());
    assertThat(failed).filteredOn(o -> o instanceof ImageryReader.Outcome.Failed).singleElement()
        .satisfies(o -> assertThat(((ImageryReader.Outcome.Failed) o).reason()).startsWith("NOT_FOUND"));
    Files.move(aside, file); // back
    List<ImageryReader.Outcome> again = settle(reader.aim(at[0] + 0.2, at[1])); // the same aim, the same window: asked again
    assertThat(rasters(again)).hasSize(1);
  }

  @Test
  void theStepIsTheSmallestThatFitsTheAnswerLimitAndThePixelBudget() {
    GeoTiffRegion full = new GeoTiffRegion(10, 20, 1001, 1001, 1);
    assertThat(ImageryReader.stepped(full, 3, Long.MAX_VALUE, 64L * 1024 * 1024)).isEqualTo(full); // fits: the file's own resolution
    // 2 by the square root (1001² × 3 / 752 000 ≈ 4.0), but 501 × 501 × 3 = 753 003 is over 752 000: 3
    assertThat(ImageryReader.stepped(full, 3, Long.MAX_VALUE, 752_000)).isEqualTo(new GeoTiffRegion(10, 20, 1001, 1001, 3));
    assertThat(ImageryReader.stepped(full, 1, 251_001, Long.MAX_VALUE)).isEqualTo(new GeoTiffRegion(10, 20, 1001, 1001, 2)); // 501² pixels left by the tiles
    assertThat(ImageryReader.stepped(full, 1, 0, Long.MAX_VALUE)).isNull(); // none left: over the cap
  }

  @Test
  void aGeoTiffEntryHasNoCornersOrSize() {
    String json = "{\"name\":\"x\",\"source\":\"s\",\"licence\":\"l\",\"crs\":\"EPSG:3006\",\"tiles\":[{\"file\":\"a.tif\",\"min\":[0,0]}]}";
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> ImagerySet.parse("x", json)).hasMessageContaining("come from the file");
  }

  @Test
  void noSetCoversTheCameraAndAnEmptyFolderGivesNothing() throws Exception {
    set("d-elsewhere", 12.0, 1, 1000, true);
    start(null);
    assertThat(settle(reader.aim(17.30, 62.395))).isEmpty();
    assertThat(reader.chosen()).isNull();
  }
}
