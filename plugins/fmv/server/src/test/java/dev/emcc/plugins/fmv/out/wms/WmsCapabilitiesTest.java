package dev.emcc.plugins.fmv.out.wms;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.sdk.Bytes;
import dev.emcc.sdk.http.Headers;
import dev.emcc.sdk.http.HttpResult;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** A WMS server's capabilities for the drawn fields (M10 F9, function 37), read without DTDs or external entities. */
class WmsCapabilitiesTest {

  static final String URL = "https://wms.example/ows";
  static final Instant AT = Instant.parse("2026-11-24T12:00:00Z");

  static WmsCapabilities.Result read(int status, String body) {
    return WmsCapabilities.read(new HttpResult.Response(status, Headers.of("Content-Type", "text/xml"), Bytes.utf8(body)), URL, "lm", AT);
  }

  @Test
  void a111DocumentGivesItsLayersBySrsAndItsFormats() {
    String xml = "<WMT_MS_Capabilities version=\"1.1.1\"><Capability><Request><GetMap><Format>image/jpeg</Format></GetMap></Request>"
        + "<Layer><SRS>EPSG:3006</SRS><Layer><Name>a</Name></Layer></Layer></Capability></WMT_MS_Capabilities>";
    WmsCapabilities.Offer o = ((WmsCapabilities.Result.Ok) read(200, xml)).offer();
    assertThat(o.formats()).containsExactly("image/jpeg");
    assertThat(o.layers()).containsExactly(new WmsCapabilities.Layer("a", "a", java.util.List.of("EPSG:3006"))); // no title: its name
    assertThat(o.url()).isEqualTo(URL);
    assertThat(o.at()).isEqualTo(AT);
  }

  @Test
  void aDocumentNear16MiBIsReadWithinTheWorkersBudgetAndKeepsAtMost2000Layers() {
    StringBuilder xml = new StringBuilder("<WMS_Capabilities version=\"1.3.0\"><Capability><Request><GetMap><Format>image/png</Format></GetMap></Request><Layer>");
    String title = "x".repeat(600);
    for (int i = 0; xml.length() < 15 * 1024 * 1024; i++) {
      xml.append("<Layer><Name>l").append(i).append("</Name><Title>").append(title).append("</Title><CRS>EPSG:3006</CRS></Layer>");
    }
    xml.append("</Layer></Capability></WMS_Capabilities>");
    byte[] bytes = xml.toString().getBytes(StandardCharsets.UTF_8);
    long start = System.nanoTime();
    WmsCapabilities.Result r = WmsCapabilities.parse(bytes, URL, AT);
    long millis = (System.nanoTime() - start) / 1_000_000;
    System.out.println("a " + bytes.length / 1024 + " KiB capabilities document read in " + millis + " ms");
    assertThat(((WmsCapabilities.Result.Ok) r).offer().layers()).hasSize(WmsCapabilities.MAX_LAYERS);
    assertThat(millis).as("well within a worker's 5 s budget").isLessThan(4_000);
  }

  @Test
  void theRequestIsGetCapabilities130OfTheGivenAddress() {
    assertThat(WmsCapabilities.request(URL).toString()).isEqualTo(URL + "?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetCapabilities");
  }

  @Test
  void aDtdIsRefusedAndOtherDocumentsAreNotCapabilities() {
    String dtd = "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"http://evil.example/x\">]><WMS_Capabilities>&x;</WMS_Capabilities>";
    assertThat(read(200, dtd)).isEqualTo(new WmsCapabilities.Result.Failed("not WMS capabilities (XML with a DTD, refused)"));
    // the same in UTF-16: the parser refuses it
    WmsCapabilities.Result utf16 = WmsCapabilities.read(new HttpResult.Response(200, Headers.of("Content-Type", "text/xml"),
        Bytes.of(dtd.replace("<?xml version=\"1.0\"?>", "").getBytes(StandardCharsets.UTF_16))), URL, null, AT);
    assertThat(utf16).isInstanceOf(WmsCapabilities.Result.Failed.class);
    assertThat(read(200, "<html>hello</html>")).isEqualTo(new WmsCapabilities.Result.Failed("not WMS capabilities"));
    assertThat(read(200, "not xml")).isEqualTo(new WmsCapabilities.Result.Failed("not WMS capabilities"));
  }

  @Test
  void theReasonsAreFunction33s() {
    assertThat(read(401, "no")).isEqualTo(new WmsCapabilities.Result.Failed("HTTP 401 (token lm)"));
    assertThat(read(500, "no")).isEqualTo(new WmsCapabilities.Result.Failed("HTTP 500"));
    assertThat(WmsCapabilities.read(new HttpResult.TimedOut(), URL, null, AT)).isEqualTo(new WmsCapabilities.Result.Failed("server not reached"));
    assertThat(WmsCapabilities.read(new HttpResult.Failed("java.net.ConnectException"), URL, null, AT))
        .isEqualTo(new WmsCapabilities.Result.Failed("server not reached"));
    assertThat(WmsCapabilities.read(new HttpResult.Failed("response body larger than 16777216 bytes"), URL, null, AT))
        .isEqualTo(new WmsCapabilities.Result.Failed("capabilities over 16 MiB"));
  }
}
