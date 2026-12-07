package dev.emcc.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.folder.FolderResult;
import dev.emcc.sdk.folder.GeoTiffRegion;
import dev.emcc.sdk.folder.GeoTiffResult;
import dev.emcc.sdk.folder.LocalFolder;
import dev.emcc.sdk.geo.GeoReference;
import dev.emcc.sdk.model.Extensions;
import dev.emcc.sdk.model.Geometry;
import dev.emcc.sdk.model.MapObject;
import dev.emcc.sdk.model.MapObjectContent;
import dev.emcc.sdk.model.Position;
import dev.emcc.sdk.model.SecurityLabel;
import dev.emcc.sdk.store.ObjectQuery;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** SDK 1.10.0 (CR-0056 parts 3 and 4): the GeoTIFF types and the query by ids. */
class Sdk110TypesTest {

  private static final GeoReference REF = new GeoReference(GeoReference.Crs.EPSG_4326, 2, 1, 17.0, 62.5, 0.1, 0.1, null);

  @Test
  void aRegionIsAWindowWithAStep() {
    var r = new GeoTiffRegion(3, 4, 10, 7, 3);
    assertThat(r.outputWidth()).isEqualTo(4);
    assertThat(r.outputHeight()).isEqualTo(3);
    assertThat(GeoTiffRegion.whole(5, 6)).isEqualTo(new GeoTiffRegion(0, 0, 5, 6, 1));
    assertThatThrownBy(() -> new GeoTiffRegion(-1, 0, 1, 1, 1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoTiffRegion(0, 0, 0, 1, 1)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new GeoTiffRegion(0, 0, 1, 1, 0)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void aRastersSamplesAreLittleEndianPixelInterleaved() {
    var region = GeoTiffRegion.whole(2, 1);
    ByteBuffer b = ByteBuffer.allocate(2 * 2 * 2).order(ByteOrder.LITTLE_ENDIAN);
    b.putShort((short) -5).putShort((short) 300).putShort((short) 32767).putShort((short) -32768);
    var int16 = new GeoTiffResult.Raster("h.tif", region, 2, 1, 2, GeoTiffResult.SampleType.INT16, -32768.0, REF, Bytes.of(b.array()));
    assertThat(int16.sample(0, 0, 0)).isEqualTo(-5);
    assertThat(int16.sample(0, 0, 1)).isEqualTo(300);
    assertThat(int16.sample(1, 0, 1)).isEqualTo(-32768);
    var uint16 = new GeoTiffResult.Raster("h.tif", region, 2, 1, 2, GeoTiffResult.SampleType.UINT16, null, REF, Bytes.of(b.array()));
    assertThat(uint16.sample(1, 0, 1)).as("unsigned").isEqualTo(32768);
    ByteBuffer f = ByteBuffer.allocate(2 * 8).order(ByteOrder.LITTLE_ENDIAN).putDouble(-12.25).putDouble(1e300);
    var float64 = new GeoTiffResult.Raster("h.tif", region, 2, 1, 1, GeoTiffResult.SampleType.FLOAT64, null, REF, Bytes.of(f.array()));
    assertThat(float64.sample(0, 0, 0)).isEqualTo(-12.25);
    assertThat(float64.sample(1, 0, 0)).isEqualTo(1e300);
    ByteBuffer g = ByteBuffer.allocate(2 * 4).order(ByteOrder.LITTLE_ENDIAN).putFloat(2.5f).putInt(-7);
    assertThat(new GeoTiffResult.Raster("h.tif", region, 2, 1, 1, GeoTiffResult.SampleType.FLOAT32, null, REF, Bytes.of(g.array())).sample(0, 0, 0)).isEqualTo(2.5);
    assertThat(new GeoTiffResult.Raster("h.tif", region, 2, 1, 1, GeoTiffResult.SampleType.INT32, null, REF, Bytes.of(g.array())).sample(1, 0, 0)).isEqualTo(-7);
    var uint8 = new GeoTiffResult.Raster("o.tif", region, 2, 1, 1, GeoTiffResult.SampleType.UINT8, null, REF, Bytes.of(new byte[] {(byte) 200, 7}));
    assertThat(uint8.sample(0, 0, 0)).isEqualTo(200);
    assertThatThrownBy(() -> uint8.sample(2, 0, 0)).isInstanceOf(IndexOutOfBoundsException.class);
    assertThatThrownBy(() -> new GeoTiffResult.Raster("o.tif", region, 2, 1, 1, GeoTiffResult.SampleType.UINT16, null, REF, Bytes.of(new byte[3])))
        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("4");
  }

  @Test
  void theReasonsAreTheFoldersAndTheReaders() {
    Set<String> folder = Arrays.stream(FolderResult.Reason.values()).map(Enum::name).collect(Collectors.toSet());
    Set<String> geoTiff = Arrays.stream(GeoTiffResult.Reason.values()).map(Enum::name).collect(Collectors.toSet());
    assertThat(geoTiff).containsAll(folder);
    assertThat(geoTiff).contains("NOT_TIFF", "NOT_GEOTIFF", "UNSUPPORTED", "UNSUPPORTED_CRS", "ROTATED");
    assertThat(LocalFolder.MAX_RASTER_BYTES).isEqualTo(LocalFolder.MAX_READ_BYTES);
    assertThat(LocalFolder.MAX_DECODE_BYTES).isEqualTo(256L << 20);
  }

  @Test
  void theGeoTiffCallsAreAbstractSinceTheFreeze() throws NoSuchMethodException {
    // SDK 1.10.0's freeze (owner AJF A): every LocalFolder, ECore's and the test kit's, has them.
    var info = LocalFolder.class.getMethod("geoTiffInfo", String.class, Duration.class, dev.emcc.sdk.worker.WorkerRef.class, java.util.function.Function.class);
    var window = LocalFolder.class.getMethod("readGeoTiff", String.class, GeoTiffRegion.class, Duration.class, dev.emcc.sdk.worker.WorkerRef.class, java.util.function.Function.class);
    assertThat(info.isDefault()).isFalse();
    assertThat(window.isDefault()).isFalse();
    assertThat(java.lang.reflect.Modifier.isAbstract(info.getModifiers())).isTrue();
    assertThat(java.lang.reflect.Modifier.isAbstract(window.getModifiers())).isTrue();
  }

  @Test
  void aQueryByIdsTakesOneToFiveHundred() {
    Set<UUID> many = IntStream.range(0, ObjectQuery.MAX_IDS).mapToObj(i -> UUID.randomUUID()).collect(Collectors.toSet());
    assertThat(ObjectQuery.all().ids(many).ids()).hasSize(500);
    var tooMany = new HashSet<>(many);
    tooMany.add(UUID.randomUUID());
    assertThatThrownBy(() -> ObjectQuery.all().ids(tooMany)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("500");
    assertThatThrownBy(() -> ObjectQuery.all().ids(Set.of())).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at least one id");
    assertThat(ObjectQuery.all().ids()).as("no filter").isEmpty();
    var old = new ObjectQuery(null, null, null, null, null, null, 10);
    assertThat(old.ids()).isEmpty();
    var withWorkspaces = new ObjectQuery(null, null, null, null, null, null, 10, Set.of("core.view"));
    assertThat(withWorkspaces.ids()).isEmpty();
    UUID one = UUID.randomUUID();
    var query = ObjectQuery.all().inWorkspaces("core.view").ids(Set.of(one)).ofDataType("core.shape").limit(5);
    assertThat(query.ids()).containsExactly(one);
    assertThat(query.workspaces()).containsExactly("core.view");
    assertThat(query.limit()).isEqualTo(5);
  }

  @Test
  void anIdFilterCombinesWithTheOtherCriteria() {
    UUID layer = UUID.randomUUID();
    MapObject a = object(layer);
    MapObject b = object(layer);
    MapObject c = object(UUID.randomUUID());
    var query = ObjectQuery.all().ids(Set.of(a.id(), c.id())).inLayer(layer);
    assertThat(query.matchesAttributes(a)).isTrue();
    assertThat(query.matchesAttributes(b)).as("not named").isFalse();
    assertThat(query.matchesAttributes(c)).as("named, in another layer").isFalse();
    assertThat(ObjectQuery.all().matchesAttributes(b)).isTrue();
  }

  private static final dev.emcc.sdk.model.Meta.Audit AUDIT = new dev.emcc.sdk.model.Meta.Audit(java.time.Instant.EPOCH, dev.emcc.sdk.model.Actor.plugin("t"));

  private static MapObject object(UUID layer) {
    // lon differs from lat, so a swapped order would show
    var content = new MapObjectContent("core.shape", MapObjectContent.GENERAL, MapObjectContent.MANUAL, null, layer,
        new Geometry.Point(Position.of(17.3069, 62.3908)), null, null, null, SecurityLabel.of("NATO", "UNCLASSIFIED"), Extensions.empty());
    return new MapObject(UUID.randomUUID(), 1, content, new dev.emcc.sdk.model.Meta(AUDIT, AUDIT, null));
  }
}
