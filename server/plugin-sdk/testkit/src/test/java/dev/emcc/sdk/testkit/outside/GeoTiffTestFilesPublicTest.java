package dev.emcc.sdk.testkit.outside;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.sdk.Message;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.testkit.FakePluginContext;
import dev.emcc.sdk.testkit.GeoTiffTestFiles;
import dev.emcc.sdk.worker.WorkerSpec;
import java.awt.image.DataBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * SDK 1.10.0 (PCA-terrain's finding 3, 2026-11-24): a plugin's test, in a package of its own, writes
 * a GeoTIFF of its own size and place with the test kit's public writer.
 */
class GeoTiffTestFilesPublicTest {

  record Got(GeoTiffResult result) implements Message {}

  @TempDir Path dir;

  @Test
  void aPluginWritesAFileOfItsOwnSizeAndPlace() {
    // 120 × 80 float heights near Sundsvall, 10 m pixels; latitude differs from longitude
    GeoTiffTestFiles.write(dir.resolve("hill.tif"), GeoTiffTestFiles.grey(DataBuffer.TYPE_FLOAT, 120, 80, (c, r) -> 400 + c * 0.5 + r * 0.25), 16, -1,
        "Deflate", GeoTiffTestFiles.keys(1, 1, 3006, null), GeoTiffTestFiles.tiepoint(0, 0, 615_000, 6_923_000), GeoTiffTestFiles.scale(10, 10),
        null, "-9999");
    GeoTiffTestFiles.write(dir.resolve("photo.tif"), GeoTiffTestFiles.rgb(32, 16), 0, 8, "LZW", GeoTiffTestFiles.keys(2, 1, 4326, null),
        GeoTiffTestFiles.tiepoint(0, 0, 17.3, 62.4), GeoTiffTestFiles.scale(0.0001, 0.00005), null, null);
    var ctx = FakePluginContext.builder("terrain").folder("heights", dir).build();
    var got = new ArrayList<GeoTiffResult>();
    var w = ctx.workers().spawn(WorkerSpec.of("w", Got.class, () -> (m, c) -> got.add(m.result())));

    ctx.folders().folder("heights").readGeoTiff("hill.tif", new GeoTiffRegion(0, 0, 120, 80, 1), Duration.ofSeconds(5), w, Got::new);
    ctx.folders().folder("heights").geoTiffInfo("photo.tif", Duration.ofSeconds(5), w, Got::new);
    ctx.runUntilIdle();

    var hill = (GeoTiffResult.Raster) got.get(0);
    assertThat(hill.noData()).isEqualTo(-9999.0);
    assertThat(hill.sample(10, 20, 0)).isEqualTo(400 + 5 + 5);
    var photo = (GeoTiffResult.Info) got.get(1);
    assertThat(List.of(photo.width(), photo.height(), photo.bands())).containsExactly(32, 16, 3);
    Position corner = photo.georeference().toWgs84(0, 0);
    assertThat(corner.longitude()).isCloseTo(17.3, within(1e-9));
    assertThat(corner.latitude()).isCloseTo(62.4, within(1e-9));
  }
}
