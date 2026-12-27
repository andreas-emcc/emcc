package dev.emcc.plugins.terrain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * SEC-059: a small capabilities document must not use up the server's memory. The documents of the SRA's report: codes on the top layer and
 * 10 000 layers below it. Each must be read or refused at once, and a layer holds only the codes of the setting and a few others.
 */
class WmsCapabilitiesLimitsTest {

  private static final List<String> WANTED = List.of("EPSG:4326", "EPSG:3006");

  /** The top layer lists {@code codes} codes, the last of them EPSG:4326, and {@code layers} named layers sit below it. */
  private static Bytes document(int codes, int layers, boolean boxes) {
    StringBuilder x = new StringBuilder("<?xml version=\"1.0\"?><WMS_Capabilities version=\"1.3.0\" xmlns=\"http://www.opengis.net/wms\"><Capability>");
    x.append("<Request><GetMap><Format>application/bil32</Format></GetMap></Request><Layer><Title>top</Title><CRS>");
    for (int n = 0; n < codes - 1; n++) {
      x.append("EPSG:").append(100_000 + n).append(' ');
    }
    x.append("EPSG:4326</CRS>");
    if (boxes) {
      for (int n = 0; n < 2_000; n++) {
        x.append("<BoundingBox CRS=\"EPSG:").append(200_000 + n).append("\" minx=\"1\" miny=\"2\" maxx=\"3\" maxy=\"4\"/>");
      }
      x.append("<BoundingBox CRS=\"EPSG:4326\" minx=\"62.2\" miny=\"17.0\" maxx=\"62.6\" maxy=\"17.5\"/>");
    }
    x.append("<EX_GeographicBoundingBox><westBoundLongitude>17</westBoundLongitude><eastBoundLongitude>17.5</eastBoundLongitude>")
        .append("<southBoundLatitude>62.2</southBoundLatitude><northBoundLatitude>62.6</northBoundLatitude></EX_GeographicBoundingBox>");
    for (int n = 0; n < layers; n++) {
      x.append("<Layer><Name>l").append(n).append("</Name><Title>L").append(n).append("</Title></Layer>");
    }
    return Bytes.utf8(x.append("</Layer></Capability></WMS_Capabilities>").toString());
  }

  private static WmsSettings settings() {
    JsonArray codes = new JsonArray(WANTED.stream().<JsonValue>map(JsonString::of).toList());
    return WmsSettings.read(JsonObject.builder().put("wms", JsonObject.builder().put("crsCodes", codes).build()).build());
  }

  private static WmsCapabilities.Parsed parsed(Bytes body) throws WmsCapabilities.Unreadable {
    return WmsCapabilities.parse(body, "1.3.0", WANTED);
  }

  @Test
  void twoThousandCodesAndTenThousandLayersAreReadAtOnceAndEachLayerHoldsFewCodes() throws Exception {
    Bytes body = document(2_000, 10_000, false);
    long start = System.nanoTime();
    WmsCapabilities.Parsed parsed = parsed(body);
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    assertThat(parsed.layers()).hasSize(10_000);
    for (WmsCapabilities.Layer layer : parsed.layers()) {
      assertThat(layer.crs()).as(layer.name()).hasSizeLessThanOrEqualTo(1 + WmsCapabilities.MAX_OTHER_CODES);
    }
    // the setting's code comes first although the document lists it last, and the layers share the parent's list
    assertThat(parsed.layers().get(0).crs().get(0)).isEqualTo("EPSG:4326");
    assertThat(parsed.layers().get(9_999).crs()).isSameAs(parsed.layers().get(0).crs());
    assertThat(WmsCapabilities.usable(parsed.layers().get(5), settings())).isTrue();
  }

  @Test
  void twentyThousandCodesAreReadAtOnceAndHoldLittleMemory() throws Exception {
    Bytes body = document(20_000, 10_000, true);
    Runtime runtime = Runtime.getRuntime();
    System.gc();
    long before = runtime.totalMemory() - runtime.freeMemory();
    long start = System.nanoTime();
    WmsCapabilities.Parsed parsed = parsed(body);
    Duration took = Duration.ofNanos(System.nanoTime() - start);
    System.gc();
    long held = runtime.totalMemory() - runtime.freeMemory() - before;
    assertThat(took).as("the report's 6.9 s").isLessThan(Duration.ofSeconds(5));
    assertThat(held).as("bytes held by the result and the document (the report's 772 MB)").isLessThan(60L * 1024 * 1024);
    assertThat(parsed.layers()).hasSize(10_000);
    assertThat(parsed.layers().get(7_000).crs()).hasSizeLessThanOrEqualTo(1 + WmsCapabilities.MAX_OTHER_CODES);
    // only the boxes of the setting's codes are kept: the 2 000 others are not
    assertThat(parsed.layers().get(7_000).boxes()).containsOnlyKeys("EPSG:4326");
    assertThat(parsed.layers().get(7_000).boxes().get("EPSG:4326")).containsExactly(17.0, 62.2, 17.5, 62.6);
  }

  @Test
  void aHundredThousandCodesAreRefusedQuickly() {
    Bytes body = document(100_000, 10_000, false);
    long start = System.nanoTime();
    assertThatThrownBy(() -> parsed(body)).isInstanceOf(WmsCapabilities.Unreadable.class).hasMessageContaining("more than 20000 CRS codes");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
  }

  @Test
  void manyShortCodesInOneElementAreRefusedByCountToo() {
    StringBuilder codes = new StringBuilder();
    for (int n = 0; n < 20_001; n++) {
      codes.append("A ");
    }
    Bytes body = Bytes.utf8("<WMS_Capabilities version=\"1.3.0\"><Capability><Layer><Name>x</Name><CRS>" + codes + "</CRS></Layer></Capability></WMS_Capabilities>");
    assertThatThrownBy(() -> parsed(body)).isInstanceOf(WmsCapabilities.Unreadable.class).hasMessageContaining("CRS codes");
  }

  @Test
  void aDocumentOverFourMebibytesIsRefusedBeforeItIsParsed() {
    Bytes body = Bytes.of(new byte[WmsCapabilities.MAX_BODY + 1]);
    assertThatThrownBy(() -> parsed(body)).isInstanceOf(WmsCapabilities.Unreadable.class).hasMessageContaining("larger than 4 MiB");
  }

  @Test
  void aLayersOwnCodesAreAddedToTheInheritedOnesWithoutChangingTheParents() throws Exception {
    Bytes body = Bytes.utf8("<WMS_Capabilities version=\"1.3.0\"><Capability><Request><GetMap><Format>application/bil32</Format></GetMap></Request>"
        + "<Layer><Name>parent</Name><CRS>EPSG:4326</CRS><Layer><Name>child</Name><CRS>epsg:3006 EPSG:3857</CRS></Layer><Layer><Name>other</Name></Layer></Layer>"
        + "</Capability></WMS_Capabilities>");
    WmsCapabilities.Parsed parsed = parsed(body);
    assertThat(parsed.layers().get(0).crs()).containsExactly("EPSG:4326");
    assertThat(parsed.layers().get(1).crs()).containsExactly("EPSG:4326", "EPSG:3006", "EPSG:3857");
    assertThat(parsed.layers().get(2).crs()).as("a sibling does not see the child's codes").containsExactly("EPSG:4326");
  }
}
