package dev.emcc.plugins.fmv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import dev.emcc.plugins.fmv.out.OutLink;
import dev.emcc.plugins.fmv.out.render.Degrader;
import dev.emcc.sdk.json.JsonArray;
import dev.emcc.sdk.json.JsonObject;
import dev.emcc.sdk.json.JsonString;
import dev.emcc.sdk.json.JsonValue;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The Quality presets (M10 F10, brief section 11 function 38, criterion 55): a preset only sets the
 * link's fields in the form, so the server part must read each preset's values as it reads them
 * typed one by one. Read from the manifest itself.
 */
class QualityPresetsTest {

  static List<JsonObject> presets() {
    JsonObject links = Manifest.read().getObject("settings").getObject("properties").getObject("links");
    JsonArray groups = (JsonArray) links.getObject("items").getObject("x-emc2").get("groups");
    for (JsonValue g : groups.values()) {
      JsonObject group = (JsonObject) g;
      if (group.getString("id").equals("quality")) {
        List<JsonObject> out = new ArrayList<>();
        ((JsonArray) group.get("presets")).values().forEach(p -> out.add((JsonObject) p));
        return out;
      }
    }
    throw new AssertionError("no quality group");
  }

  @Test
  void criterion55TheServerPartReadsEachPresetsValuesAsTheFieldsTheySet() {
    List<JsonObject> presets = presets();
    assertThat(presets).extracting(p -> p.getString("id")).containsExactly("low-bandwidth", "standard", "hd");
    for (JsonObject p : presets) {
      JsonObject values = p.getObject("values");
      JsonObject.Builder entry = JsonObject.builder().put("name", JsonString.of("UAV out")).put("direction", JsonString.of("out"))
          .put("port", dev.emcc.sdk.json.JsonNumber.of(15000));
      values.members().forEach(entry::put);
      OutLink link = OutLink.from(entry.build());
      String id = p.getString("id");
      assertThat(link.bitrateMbps()).as(id).isEqualTo(values.getNumber("bitrate").doubleValue());
      assertThat(link.keyframeSeconds()).as(id).isEqualTo(values.getNumber("keyframeSeconds").doubleValue());
      assertThat(link.bilinear()).as(id).isEqualTo(values.getString("sampling").equals("bilinear"));
      assertThat(link.haze()).as(id).isEqualTo(values.getBoolean("haze"));
      JsonObject degraded = values.getObject("degraded");
      if (degraded.getBoolean("enabled")) {
        Degrader.Settings d = link.degraded();
        assertThat(d).as(id).isNotNull();
        assertThat(d.haze()).as(id).isCloseTo(degraded.getNumber("haze").doubleValue() / 100, within(1e-9));
        assertThat(d.noise()).as(id).isCloseTo(degraded.getNumber("noise").doubleValue() / 100, within(1e-9));
      } else {
        assertThat(link.degraded()).as(id).isNull();
      }
    }
  }
}
