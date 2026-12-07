package dev.emcc.ecore.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.ecore.runtime.Probe;
import dev.emcc.ecore.runtime.RuntimeConfig;
import dev.emcc.ecore.runtime.WorkerRuntime;
import dev.emcc.sdk.Message;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.GeoTiffResult.Reason;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.GeoTiffTestFiles;
import dev.emcc.sdk.worker.WorkerRef;
import dev.emcc.sdk.worker.WorkerSpec;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * ECore's GeoTIFF calls (SDK 1.10.0, CR-0056 part 3) over the test kit's files in a real folder: what the test kit's
 * {@code GeoTiffFoldersTest} checks of {@code FakeFolders}, and what only ECore does: its I/O threads, the confinement,
 * the call's slot and timeout, and its own stream over the channel (owner, in the CDA's session).
 */
class PluginGeoTiffTest {

  record Got(String what, GeoTiffResult result) implements Message {}

  private static final PluginManifest.Folder IMAGERY = new PluginManifest.Folder("imagery", "/imagery", "Orthophotos and heights.");

  @TempDir Path temp;

  private final WorkerRuntime runtime = WorkerRuntime.start(RuntimeConfig.defaults());
  private final Probe<Got> results = new Probe<>();
  private final AtomicReference<JsonObject> settings = new AtomicReference<>(JsonObject.empty());
  private final HeldIo io = new HeldIo();
  private Path root;
  private PluginLocalFolders folders;
  private WorkerRef<Got> worker;

  /** The runtime's I/O executor, or, while held, a queue that runs only on {@link #release}. */
  private final class HeldIo implements Executor {
    private final List<Runnable> held = new ArrayList<>();
    private boolean holding;

    @Override
    public synchronized void execute(Runnable task) {
      if (holding) {
        held.add(task);
      } else {
        runtime.ioExecutor().execute(task);
      }
    }

    synchronized void hold() {
      holding = true;
    }

    synchronized void release() {
      holding = false;
      held.forEach(runtime.ioExecutor()::execute);
      held.clear();
    }
  }

  @BeforeEach
  void start() throws IOException {
    root = Files.createDirectory(temp.resolve("imagery"));
    GeoTiffTestFiles.writeAll(root);
    Files.createDirectory(root.resolve("tiles"));
    Files.write(temp.resolve("outside.tif"), Files.readAllBytes(root.resolve(GeoTiffTestFiles.ORTHO_4326_RGB)));
    settings.set(JsonObject.builder().put("imagery", JsonString.of(root.toString())).build());
    folders = new PluginLocalFolders("fmv", List.of(IMAGERY), settings::get, runtime, io);
    worker = new PluginWorkers("fmv", runtime.owner("fmv"), new URLClassLoader(new java.net.URL[0], getClass().getClassLoader()))
        .spawn(WorkerSpec.of("fmv", Got.class, () -> (message, ctx) -> results.add(message)).mailbox(1, dev.emcc.sdk.worker.Overflow.dropNewest()));
  }

  @AfterEach
  void stop() {
    io.release();
    runtime.close();
  }

  private LocalFolder imagery() {
    return folders.folder("imagery");
  }

  private GeoTiffResult info(String path) {
    imagery().geoTiffInfo(path, Duration.ofSeconds(5), worker, r -> new Got(path, r));
    return results.next().result();
  }

  private GeoTiffResult read(String path, GeoTiffRegion region) {
    imagery().readGeoTiff(path, region, Duration.ofSeconds(5), worker, r -> new Got(path, r));
    return results.next().result();
  }

  private static Reason reason(GeoTiffResult result) {
    assertThat(result).isInstanceOf(GeoTiffResult.Failed.class);
    return ((GeoTiffResult.Failed) result).reason();
  }

  @Test
  void tellsWhatAFileHoldsInEitherCrs() {
    var ortho = (GeoTiffResult.Info) info(GeoTiffTestFiles.ORTHO_4326_RGB);
    assertThat(List.of(ortho.width(), ortho.height(), ortho.bands())).containsExactly(64, 48, 3);
    assertThat(ortho.sampleType()).isEqualTo(GeoTiffResult.SampleType.UINT8);
    assertThat(ortho.georeference().crs()).isEqualTo(GeoReference.Crs.EPSG_4326);
    Position corner = ortho.georeference().toWgs84(0, 0);
    assertThat(List.of(corner.longitude(), corner.latitude())).as("longitude first, latitude ≠ longitude").containsExactly(17.0, 62.5);

    var heights = (GeoTiffResult.Info) info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    assertThat(heights.georeference().crs()).isEqualTo(GeoReference.Crs.EPSG_3006);
    assertThat(heights.noData()).isEqualTo(-32768.0);
    assertThat(heights.georeference().verticalCrs()).isEqualTo(5613);
  }

  @Test
  void readsAWholeImageAcrossItsStreamsBufferAndARegionWithAStep() {
    var whole = (GeoTiffResult.Raster) read(GeoTiffTestFiles.ORTHO_4326_RGB, GeoTiffRegion.whole(64, 48));
    assertThat(whole.samples().size()).as("more than the stream's 8 KiB buffer").isEqualTo(64 * 48 * 3);
    for (int[] p : new int[][] {{0, 0}, {63, 0}, {0, 47}, {63, 47}, {31, 20}}) {
      assertThat(whole.sample(p[0], p[1], 0)).as("red at %s", Arrays.toString(p)).isEqualTo(p[0]);
      assertThat(whole.sample(p[0], p[1], 1)).isEqualTo(p[1]);
      assertThat(whole.sample(p[0], p[1], 2)).isEqualTo((3 * p[0] + p[1]) & 0xFF);
    }

    var region = new GeoTiffRegion(2, 3, 20, 10, 3);
    var r = (GeoTiffResult.Raster) read(GeoTiffTestFiles.HEIGHTS_3006_INT16, region);
    assertThat(List.of(r.width(), r.height())).containsExactly(7, 4);
    assertThat(r.sample(1, 2, 0)).as("pixel (5, 9) of the Deflate file").isEqualTo(10 * 5 - 9);
    Position here = r.georeference().toWgs84(1.5, 2.5);
    var info = (GeoTiffResult.Info) info(GeoTiffTestFiles.HEIGHTS_3006_INT16);
    Position there = info.georeference().toWgs84(5.5, 9.5);
    assertThat(here.longitude()).isCloseTo(there.longitude(), within(1e-9));
    assertThat(here.latitude()).isCloseTo(there.latitude(), within(1e-9));

    var lzw = (GeoTiffResult.Raster) read(GeoTiffTestFiles.ORTHO_3006_RGB, new GeoTiffRegion(10, 5, 4, 3, 1));
    assertThat(lzw.sample(3, 2, 0)).as("a striped LZW file").isEqualTo(13);
    assertThat(lzw.sample(3, 2, 1)).isEqualTo(7);
  }

  @Test
  void answersTheReadersReasonsAndTheFoldersByTheirNames() throws IOException {
    assertThat(reason(info(GeoTiffTestFiles.PLAIN))).isEqualTo(Reason.NOT_GEOTIFF);
    assertThat(reason(info(GeoTiffTestFiles.ROTATED))).isEqualTo(Reason.ROTATED);
    Files.writeString(root.resolve("readme.tif"), "not a TIFF at all");
    assertThat(reason(info("readme.tif"))).isEqualTo(Reason.NOT_TIFF);
    assertThat(reason(read(GeoTiffTestFiles.HEIGHTS_4326_FLOAT32, new GeoTiffRegion(30, 0, 1, 1, 1)))).as("outside the image").isEqualTo(Reason.OUTSIDE);

    assertThat(reason(info("tiles"))).isEqualTo(Reason.WRONG_KIND);
    assertThat(reason(info("none.tif"))).isEqualTo(Reason.NOT_FOUND);
    var outside = (GeoTiffResult.Failed) info("../outside.tif");
    assertThat(outside.reason()).isEqualTo(Reason.OUTSIDE);
    assertThat(outside.message()).as("no absolute path").doesNotContain(temp.toString());
    assertThat(reason(info("/etc/passwd"))).isEqualTo(Reason.INVALID_PATH);
    settings.set(JsonObject.empty());
    assertThat(reason(info(GeoTiffTestFiles.PLAIN))).isEqualTo(Reason.NOT_SET);
  }

  @Test
  void sharesTheFoldersEightCallsAndHasItsTimeout() {
    io.hold();
    for (int i = 0; i < LocalFolder.MAX_CONCURRENT_CALLS; i++) {
      imagery().readGeoTiff(GeoTiffTestFiles.ORTHO_4326_RGB, GeoTiffRegion.whole(1, 1), Duration.ofMillis(200), worker, r -> new Got("held", r));
    }
    imagery().geoTiffInfo(GeoTiffTestFiles.ORTHO_4326_RGB, Duration.ofSeconds(5), worker, r -> new Got("ninth", r));
    Got busy = results.next();
    assertThat(busy.what()).isEqualTo("ninth");
    assertThat(reason(busy.result())).isEqualTo(Reason.BUSY);
    assertThat(results.next(LocalFolder.MAX_CONCURRENT_CALLS)).allSatisfy(g -> assertThat(reason(g.result())).isEqualTo(Reason.TIMEOUT));
    assertThat(folders.inFlight()).isZero();

    io.release(); // the held work runs late; its results are not delivered a second time
    assertThat(info(GeoTiffTestFiles.ORTHO_4326_RGB)).isInstanceOf(GeoTiffResult.Info.class);
    assertThat(results.drain()).isEmpty();
  }
}
