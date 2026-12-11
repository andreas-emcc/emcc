package dev.emcc.plugins.fmv.out.wms;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emcc.plugins.fmv.out.imagery.ImagerySet;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.testkit.TestJson;
import org.junit.jupiter.api.Test;

/** The plugin-wide {@code wms} settings: a value the form would refuse never names a host. */
class WmsSettingsTest {

  private static WmsSettings read(String wms) {
    return WmsSettings.from((JsonObject) TestJson.parse("{\"wms\":" + wms + "}"));
  }

  @Test
  void theDefaultsAreOffEpsg3006Jpeg256At1m() {
    assertThat(WmsSettings.from(JsonObject.empty())).isEqualTo(WmsSettings.OFF);
    WmsSettings s = read("{\"enabled\":true}");
    assertThat(s.crs()).isEqualTo(ImagerySet.Crs.EPSG_3006);
    assertThat(s.format()).isEqualTo("image/jpeg");
    assertThat(s.tilePixels()).isEqualTo(256);
    assertThat(s.metresPerPixel()).isEqualTo(1);
    assertThat(s.whyNotFetching()).isEqualTo("no server");
  }

  @Test
  void aUrlThatIsNoPlainAddressIsNoServerSoNothingIsFetched() {
    assertThat(WmsSettings.url("https://wms.example/ows")).isEqualTo("https://wms.example/ows");
    assertThat(WmsSettings.url("http://localhost:8080/geoserver/wms")).isNotNull();
    assertThat(WmsSettings.url("https://wms.example/a|b")).isNull(); // the pattern lets it by, URI does not (review remark 1)
    assertThat(WmsSettings.url("https://wms.example/a\"b")).isNull();
    assertThat(WmsSettings.url("https://user:secret@wms.example/ows")).isNull(); // a password is never a setting
    assertThat(WmsSettings.url("https://wms.example/ows?SERVICE=WMS")).isNull();
    assertThat(WmsSettings.url("ftp://wms.example/ows")).isNull();
    assertThat(WmsSettings.url("https:///ows")).isNull();
    WmsSettings bad = read("{\"enabled\":true,\"url\":\"https://wms.example/a|b\",\"layer\":\"o\",\"source\":\"s\",\"licence\":\"l\"}");
    assertThat(bad.url()).isNull();
    assertThat(bad.whyNotFetching()).isEqualTo("no server");
    assertThat(bad.host()).isEmpty();
  }

  @Test
  void itFetchesWithAServerAndALayerAndASourceAndALicenceMayBeEmpty() {
    String base = "\"enabled\":true,\"url\":\"https://wms.example/ows\",\"layer\":\"ortho\"";
    assertThat(read("{" + base + ",\"source\":\"s\",\"licence\":\"l\"}").whyNotFetching()).isNull();
    // M10's F2 (the brief's function 31): neither is needed, and the status says so
    WmsSettings none = read("{" + base + ",\"source\":\"\",\"licence\":\"\"}");
    assertThat(none.whyNotFetching()).isNull();
    assertThat(none.sourceText()).isEqualTo("source not given");
    assertThat(none.licenceText()).isEqualTo("licence not given");
    assertThat(read("{" + base + ",\"source\":\"s\"}").licenceText()).isEqualTo("licence not given");
    assertThat(read("{" + base + ",\"source\":\"s\"}").sourceText()).isEqualTo("s");
    assertThat(read("{\"enabled\":true,\"url\":\"https://wms.example/ows\"}").whyNotFetching()).isEqualTo("no layer");
    assertThat(read("{\"enabled\":false,\"url\":\"https://wms.example/ows\",\"layer\":\"ortho\",\"source\":\"s\",\"licence\":\"l\"}").whyNotFetching())
        .isEqualTo("off");
    assertThat(read("{" + base + ",\"source\":\"s\",\"licence\":\"l\",\"token\":\"Bearer x\"}").token()).isNull();
    assertThat(read("{" + base + ",\"source\":\"s\",\"licence\":\"l\"}").host()).isEqualTo("wms.example");
  }

  @Test
  void m11TheRequestsAtATimeAre1To12Default8AndTheCacheIsAtLeast10MbDefault250WithNoUpperLimit() {
    assertThat(WmsSettings.OFF.requestsAtOnce()).isEqualTo(8);
    assertThat(WmsSettings.OFF.cacheMegabytes()).isEqualTo(250);
    assertThat(read("{\"requestsAtOnce\":12,\"cacheMegabytes\":102400}").requestsAtOnce()).isEqualTo(12);
    assertThat(read("{\"requestsAtOnce\":1}").requestsAtOnce()).isEqualTo(1);
    assertThat(read("{\"cacheMegabytes\":102400}").cacheMegabytes()).isEqualTo(102_400); // 100 GB
    assertThat(read("{\"cacheMegabytes\":10}").cacheBytes()).isEqualTo(10L * 1_048_576);
    // what the form would refuse is the default
    for (String bad : new String[] {"0", "13", "4.5", "\"8\""}) {
      assertThat(read("{\"requestsAtOnce\":" + bad + "}").requestsAtOnce()).as(bad).isEqualTo(8);
    }
    for (String bad : new String[] {"9", "250.5", "-1", "\"250\""}) {
      assertThat(read("{\"cacheMegabytes\":" + bad + "}").cacheMegabytes()).as(bad).isEqualTo(250);
    }
  }

  @Test
  void m11TheLimitsAreNoOtherSourceSoTheViewsDoNotPlanAgain() {
    String base = "\"enabled\":true,\"url\":\"https://wms.example/ows\",\"layer\":\"ortho\"";
    WmsSettings a = read("{" + base + "}");
    assertThat(read("{" + base + ",\"requestsAtOnce\":12,\"cacheMegabytes\":10}").sameSource(a)).isTrue();
    assertThat(read("{" + base + ",\"metresPerPixel\":2}").sameSource(a)).isFalse();
    assertThat(read("{" + base + ",\"crs\":\"EPSG:4326\"}").sameSource(a)).isFalse();
  }
}
